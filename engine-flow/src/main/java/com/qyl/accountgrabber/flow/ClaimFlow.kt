package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.AccountRepository
import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.LogLevel
import com.qyl.accountgrabber.model.OcrMode
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.TaskState
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.model.UrlRules
import com.qyl.accountgrabber.recognition.DistributionInfo
import com.qyl.accountgrabber.recognition.DomTextRecognizer
import com.qyl.accountgrabber.recognition.FieldAssociator
import com.qyl.accountgrabber.recognition.OcrPort
import com.qyl.accountgrabber.recognition.RecognitionPort
import com.qyl.accountgrabber.recognition.TextMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 单次领取流程（计划书 4.2–4.4）：加载 → 残留登录态预检 → 等待分发 → 登录 → 系统设置 → 改密 → 退出 → 落库。
 * 每步失败重试 retryCount 次；重试耗尽采集证据（截图 + 页面文本）并按失败分类写日志/failed 账号。
 */
class ClaimFlow(
    private val gateway: PageGateway,
    private val accountRepo: AccountRepository,
    private val trace: TraceRecorder,
    private val recognition: RecognitionPort = DomTextRecognizer(),
    private val ocr: OcrPort? = null,
    private val time: TimeSource = SystemTimeSource,
) {

    private class RunState(val ctx: ClaimContext) {
        val rules: Rules get() = ctx.rules
        val config get() = ctx.config
        val machine = ClaimStateMachine(TaskState.IDLE)
        var currentStep: TaskState = TaskState.PREPARE
        var dist: DistributionInfo? = null
        var loginAttempted: Boolean = false
        var accountRowSaved: Boolean = false
    }

    suspend fun run(ctx: ClaimContext): ClaimOutcome {
        val st = RunState(ctx)
        return try {
            setState(st, TaskState.PREPARE)
            // 步骤 0–2：加载 + 残留登录态预检 + 等待分发（失败按重试次数重载重试）
            val dist = RetryPolicy.run(
                retryCount = ctx.config.retryCount,
                onAttemptFailed = { a, t, f -> onAttemptFailed(st, TaskState.PREPARE, a, t, f) },
            ) { _ ->
                doLoad(st)
                awaitDistribution(st)
            }
            st.dist = dist
            trace.log(
                LogLevel.INFO, "AWAIT_DISTRIBUTION",
                "识别到分发信息：账号=${trace.maskAccount(dist.account)}，初始密码=***（长度 ${dist.initPassword?.length ?: 0}）",
                groupId = ctx.group.id, taskId = ctx.task.id, attemptId = ctx.attemptId, slot = ctx.slot,
            )
            // 步骤 3：登录
            runLogin(st)
            // 步骤 4：进入系统设置 → 修改密码
            runOpenSettings(st)
            // 步骤 5：修改密码
            runChangePassword(st)
            // 步骤 6：退出登录
            runLogout(st)
            // 步骤 7：落库（事务：成功账号 + 组满校验）
            setState(st, TaskState.SAVE_SUCCESS)
            val password = ctx.group.groupPassword
            val res = accountRepo.saveSuccess(
                groupId = ctx.group.id,
                username = dist.account!!,
                password = password,
                initPassword = if (ctx.config.keepInitPassword) dist.initPassword else null,
                createdAt = time.now(),
                sourceTaskId = ctx.task.id,
                sourceSlot = ctx.slot,
                attemptId = ctx.attemptId,
            )
            trace.log(
                LogLevel.INFO, "SAVE_SUCCESS",
                "领取成功：账号=${trace.maskAccount(dist.account)}，分组进度 ${res.groupSuccessCount}/${ctx.group.sizeLimit}" +
                    if (res.groupCompleted) "（已满一组）" else "",
                groupId = ctx.group.id, taskId = ctx.task.id, attemptId = ctx.attemptId, slot = ctx.slot,
            )
            ctx.onState(TaskState.SAVE_SUCCESS, "SAVE_SUCCESS")
            ClaimOutcome(
                attemptId = ctx.attemptId,
                result = ClaimResult.SUCCESS,
                account = dist.account,
                initPassword = dist.initPassword,
                groupCompleted = res.groupCompleted,
                groupSuccessCount = res.groupSuccessCount,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (f: StepFailure) {
            handleFailure(st, f)
        } catch (t: Throwable) {
            handleFailure(st, StepFailure(st.currentStep, FailureType.UNKNOWN, t.message ?: t.javaClass.simpleName, t))
        }
    }

    // ---------------- 步骤 0–2 ----------------

    private suspend fun doLoad(st: RunState) {
        val ctx = st.ctx
        val rules = st.rules
        setState(st, TaskState.PREPARE)
        val base = UrlRules.normalizeBase(ctx.config.baseUrl)
        val url = if (base.endsWith("/")) base else "$base/"
        var loadRes = gateway.load(url, ctx.config.pageLoadTimeoutMs)
        if (!loadRes.ok) {
            throw StepFailure(TaskState.PREPARE, FailureClassifier.fromLoadError(loadRes.error), "页面加载失败：${loadRes.error ?: "unknown"}")
        }
        val httpError = loadRes.httpError
        if (httpError != null && httpError >= 400) {
            throw StepFailure(TaskState.PREPARE, FailureType.NETWORK_ERROR, "页面加载 HTTP $httpError")
        }
        var snap = gateway.snapshot()
        var dist = recognition.extractDistribution(snap, rules)
        if (dist.anyFound || !isLoggedIn(snap, rules)) return

        // 步骤 0：异常残留登录态 → 先尝试退出；退出失败则清理槽位会话并重新加载
        trace.log(LogLevel.WARN, "PREPARE", "检测到异常残留登录态，先尝试退出", ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot)
        val logoutBtn = FieldAssociator.findButton(snap, rules.logout.buttons, rules = rules.normalize)
        if (logoutBtn != null) {
            tap(st, logoutBtn.id)
            val ok = waitSnapshot(st, 2000) { s -> isLoggedOut(s, rules) }
            if (ok != null) return
        }
        gateway.clearSession()
        trace.log(LogLevel.WARN, "PREPARE", "退出失败，已清空槽位会话并重新加载", ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot)
        loadRes = gateway.load(url, ctx.config.pageLoadTimeoutMs)
        if (!loadRes.ok) {
            throw StepFailure(TaskState.PREPARE, FailureClassifier.fromLoadError(loadRes.error), "清理会话后重新加载失败：${loadRes.error ?: "unknown"}")
        }
        snap = gateway.snapshot()
        dist = recognition.extractDistribution(snap, rules)
        if (!dist.anyFound && isLoggedIn(snap, rules)) {
            throw StepFailure(TaskState.PREPARE, FailureType.UNKNOWN, "清理槽位会话后仍处于登录态")
        }
    }

    private suspend fun awaitDistribution(st: RunState): DistributionInfo {
        val ctx = st.ctx
        val rules = st.rules
        setState(st, TaskState.AWAIT_DISTRIBUTION)
        val deadline = time.now() + ctx.config.waitAfterLoadMs
        var lastSnap: PageSnapshot? = null
        var lastDist: DistributionInfo? = null
        while (true) {
            val snap = gateway.snapshot()
            lastSnap = snap
            val dist = recognition.extractDistribution(snap, rules)
            lastDist = dist
            if (dist.complete) return dist
            if (time.now() >= deadline) break
            delay(250)
        }
        // OCR 兜底（DOM 取不到时，仅 auto/ocr 模式）
        if (ctx.config.ocrMode != OcrMode.DOM && ocr != null) {
            val shotPath = gateway.screenshot()
            val text = if (shotPath != null) ocr.recognizeText(shotPath) else null
            if (!text.isNullOrBlank()) {
                val ocrDist = recognition.extractDistributionFromText(text, rules)
                val merged = DistributionInfo(
                    account = lastDist?.account ?: ocrDist.account,
                    initPassword = lastDist?.initPassword ?: ocrDist.initPassword,
                    hasMarker = (lastDist?.hasMarker == true) || ocrDist.hasMarker,
                )
                if (merged.complete) {
                    trace.log(LogLevel.INFO, "AWAIT_DISTRIBUTION", "DOM 未取到完整分发信息，OCR 兜底成功", ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot)
                    return merged
                }
                lastDist = merged
            }
        }
        val d = lastDist ?: DistributionInfo()
        val pageText = lastSnap?.pageText ?: ""
        if (d.anyFound || pageText.contains("初始密码") || pageText.contains("分配")) {
            throw StepFailure(TaskState.AWAIT_DISTRIBUTION, FailureType.EXTRACT_FAILED, "页面出现分发信息但未完整提取到账号与初始密码")
        }
        throw StepFailure(TaskState.AWAIT_DISTRIBUTION, FailureType.NO_DISTRIBUTION, "等待窗口内未识别到分发账号")
    }

    // ---------------- 步骤 3：登录 ----------------

    private suspend fun runLogin(st: RunState) {
        val ctx = st.ctx
        val rules = st.rules
        val dist = st.dist!!
        RetryPolicy.run(ctx.config.retryCount, { a, t, f -> onAttemptFailed(st, TaskState.LOGIN, a, t, f) }) { _ ->
            setState(st, TaskState.LOGIN)
            var snap = gateway.snapshot()
            // 上一轮其实已登录成功（标志出现慢）→ 直接通过
            if (isLoggedIn(snap, rules)) return@run
            var acc = FieldAssociator.findInput(snap, rules.login.accountLabels, rules = rules.normalize)
            var pwd = FieldAssociator.findInput(snap, rules.login.passwordLabels, excludeIds = setOfNotNull(acc?.id), rules = rules.normalize)
            if (acc == null || pwd == null) {
                // 节点可能失效：重取一次快照，不计入步骤重试
                snap = gateway.snapshot()
                acc = FieldAssociator.findInput(snap, rules.login.accountLabels, rules = rules.normalize)
                pwd = FieldAssociator.findInput(snap, rules.login.passwordLabels, excludeIds = setOfNotNull(acc?.id), rules = rules.normalize)
            }
            if (acc == null || pwd == null) {
                throw StepFailure(TaskState.LOGIN, FailureType.LOGIN_FAILED, "未找到账号或密码输入框")
            }
            st.loginAttempted = true
            if (!gateway.typeInto(acc.id, dist.account!!)) throw StepFailure(TaskState.LOGIN, FailureType.LOGIN_FAILED, "填写账号失败（输入框失效）")
            if (!gateway.typeInto(pwd.id, dist.initPassword!!)) throw StepFailure(TaskState.LOGIN, FailureType.LOGIN_FAILED, "填写初始密码失败（输入框失效）")
            val btn = FieldAssociator.findButton(snap, rules.login.submitButtons, excludeIds = setOf(acc.id, pwd.id), rules = rules.normalize)
                ?: throw StepFailure(TaskState.LOGIN, FailureType.LOGIN_FAILED, "未找到登录按钮")
            if (!tap(st, btn.id)) throw StepFailure(TaskState.LOGIN, FailureType.LOGIN_FAILED, "点击登录按钮失败")
            val wait = gateway.waitForText(rules.login.successMarkers, ctx.config.stepTimeoutMs)
            if (!wait.matched) throw StepFailure(TaskState.LOGIN, FailureType.LOGIN_FAILED, "点击登录后未出现登录成功标志")
        }
    }

    // ---------------- 步骤 4：系统设置 → 修改密码 ----------------

    private suspend fun runOpenSettings(st: RunState) {
        val ctx = st.ctx
        val rules = st.rules
        RetryPolicy.run(ctx.config.retryCount, { a, t, f -> onAttemptFailed(st, TaskState.OPEN_SETTINGS, a, t, f) }) { _ ->
            setState(st, TaskState.OPEN_SETTINGS)
            var snap = gateway.snapshot()
            if (findOldPasswordInput(snap, rules) != null) return@run
            // 先点「系统设置/设置」
            val entry = FieldAssociator.findButton(snap, rules.settings.entryKeywords, rules = rules.normalize)
            if (entry != null) {
                tap(st, entry.id)
                val next = waitSnapshot(st, ctx.config.stepTimeoutMs) { s ->
                    findOldPasswordInput(s, rules) != null ||
                        TextMatcher.firstMatchedKeyword(s.pageText, rules.settings.changePasswordKeywords, rules.normalize) != null
                }
                if (next != null) snap = next
            }
            if (findOldPasswordInput(snap, rules) == null) {
                val cp = FieldAssociator.findButton(snap, rules.settings.changePasswordKeywords, rules = rules.normalize)
                if (cp != null) {
                    tap(st, cp.id)
                    val next = waitSnapshot(st, ctx.config.stepTimeoutMs) { s -> findOldPasswordInput(s, rules) != null }
                    if (next != null) snap = next
                }
            }
            if (findOldPasswordInput(snap, rules) == null) {
                throw StepFailure(TaskState.OPEN_SETTINGS, FailureType.CHANGE_PASSWORD_FAILED, "未找到「修改密码」入口或原密码输入框")
            }
        }
    }

    private fun findOldPasswordInput(snap: PageSnapshot, rules: Rules) =
        FieldAssociator.findInput(snap, rules.changePassword.oldPasswordLabels, rules = rules.normalize)

    // ---------------- 步骤 5：修改密码 ----------------

    private suspend fun runChangePassword(st: RunState) {
        val ctx = st.ctx
        val rules = st.rules
        val dist = st.dist!!
        RetryPolicy.run(ctx.config.retryCount, { a, t, f -> onAttemptFailed(st, TaskState.CHANGE_PASSWORD, a, t, f) }) { _ ->
            setState(st, TaskState.CHANGE_PASSWORD)
            val newPassword = ctx.group.groupPassword
            if (newPassword.isBlank()) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "分组密码为空，无法修改密码")
            val snap = gateway.snapshot()
            val assigned = FieldAssociator.assignInputs(
                snap,
                listOf(
                    "old" to rules.changePassword.oldPasswordLabels,
                    "new" to rules.changePassword.newPasswordLabels,
                    "confirm" to rules.changePassword.confirmPasswordLabels,
                ),
                rules = rules.normalize,
            )
            val old = assigned["old"]
            val new = assigned["new"]
            val confirm = assigned["confirm"]
            if (old == null || new == null || confirm == null) {
                throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "未找到原密码/新密码/确认密码输入框")
            }
            if (!gateway.typeInto(old.id, dist.initPassword!!)) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "填写原密码失败")
            if (!gateway.typeInto(new.id, newPassword)) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "填写新密码失败")
            if (!gateway.typeInto(confirm.id, newPassword)) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "填写确认密码失败")
            val btn = FieldAssociator.findButton(
                snap, rules.changePassword.submitButtons,
                excludeIds = setOf(old.id, new.id, confirm.id), rules = rules.normalize,
            ) ?: throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "未找到改密提交按钮")
            if (!tap(st, btn.id)) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "点击改密提交按钮失败")
            val wait = gateway.waitForText(rules.changePassword.successMarkers, ctx.config.stepTimeoutMs)
            if (!wait.matched) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "提交改密后未出现成功提示")
        }
    }

    // ---------------- 步骤 6：退出登录 ----------------

    private suspend fun runLogout(st: RunState) {
        val ctx = st.ctx
        val rules = st.rules
        val confirmWords = listOf("确认退出", "确定退出", "是否退出", "确定要退出")
        RetryPolicy.run(ctx.config.retryCount, { a, t, f -> onAttemptFailed(st, TaskState.LOGOUT, a, t, f) }) { _ ->
            setState(st, TaskState.LOGOUT)
            val snap = gateway.snapshot()
            if (isLoggedOut(snap, rules)) return@run
            val btn = FieldAssociator.findButton(snap, rules.logout.buttons, rules = rules.normalize)
                ?: throw StepFailure(TaskState.LOGOUT, FailureType.LOGOUT_FAILED, "未找到退出登录按钮")
            if (!tap(st, btn.id)) throw StepFailure(TaskState.LOGOUT, FailureType.LOGOUT_FAILED, "点击退出登录按钮失败")
            val first = waitSnapshot(st, ctx.config.stepTimeoutMs) { s ->
                isLoggedOut(s, rules) || TextMatcher.firstMatchedKeyword(s.pageText, confirmWords, rules.normalize) != null
            } ?: throw StepFailure(TaskState.LOGOUT, FailureType.LOGOUT_FAILED, "退出后未见未登录标志")
            if (!isLoggedOut(first, rules)) {
                val confirmBtn = FieldAssociator.findButton(first, confirmWords + rules.changePassword.submitButtons, rules = rules.normalize)
                if (confirmBtn != null) tap(st, confirmBtn.id)
                val ok = waitSnapshot(st, ctx.config.stepTimeoutMs) { s -> isLoggedOut(s, rules) }
                if (ok == null) throw StepFailure(TaskState.LOGOUT, FailureType.LOGOUT_FAILED, "确认退出后未见未登录标志")
            }
        }
    }

    // ---------------- 失败处理 ----------------

    private suspend fun handleFailure(st: RunState, f: StepFailure): ClaimOutcome {
        val ctx = st.ctx
        val stepState = f.step ?: st.currentStep
        val failureType = when {
            f.type != FailureType.UNKNOWN -> f.type
            f.cause is com.qyl.accountgrabber.model.ClassifiedFailure ->
                (f.cause as com.qyl.accountgrabber.model.ClassifiedFailure).failureType
            else -> FailureClassifier.forStep(stepState)
        }
        // 状态迁移到 FAILED（非法迁移忽略，保证失败路径不抛二次异常）
        safeSetState(st, TaskState.FAILED)

        // 证据：截图 + 页面文本 + 快照摘要
        var png: ByteArray? = null
        var pageText: String? = null
        var detail: String? = null
        try {
            val shotPath = gateway.screenshot()
            png = readFileBytes(shotPath)
            val snap = gateway.snapshot()
            pageText = snap.pageText
            detail = "step=$stepState,type=$failureType,error=${f.message},url=${snap.finalUrl},title=${snap.title},nodes=${snap.nodes.size}"
        } catch (_: Throwable) {
        }
        val logId = try {
            trace.recordFailure(ctx, stepState, failureType.name, f.message ?: "未知错误", png, pageText, detail)
        } catch (_: Throwable) {
            -1L
        }

        // 尽力退出/确认未登录态，判断是否需要清理槽位会话
        var needReset = false
        if (st.loginAttempted) {
            var loggedOut = false
            try {
                val snap = gateway.snapshot()
                if (isLoggedOut(snap, st.rules)) {
                    loggedOut = true
                } else {
                    val btn = FieldAssociator.findButton(snap, st.rules.logout.buttons, rules = st.rules.normalize)
                    if (btn != null) {
                        tap(st, btn.id)
                        loggedOut = waitSnapshot(st, 2500) { s -> isLoggedOut(s, st.rules) } != null
                    }
                }
            } catch (_: Throwable) {
            }
            needReset = failureType == FailureType.LOGOUT_FAILED || !loggedOut
        }

        val dist = st.dist
        val failedAccount = dist?.account
        // 已拿到账号且失败在登录/改密/退出阶段 → 写 failed 账号供人工补救
        if (failedAccount != null && !st.accountRowSaved &&
            failureType in setOf(FailureType.LOGIN_FAILED, FailureType.CHANGE_PASSWORD_FAILED, FailureType.LOGOUT_FAILED)
        ) {
            try {
                accountRepo.saveFailed(
                    groupId = ctx.group.id,
                    username = failedAccount,
                    initPassword = if (ctx.config.keepInitPassword) dist.initPassword else null,
                    failureStep = stepState.name,
                    lastError = "$failureType: ${(f.message ?: "").take(200)}",
                    createdAt = time.now(),
                    sourceTaskId = ctx.task.id,
                    sourceSlot = ctx.slot,
                    attemptId = ctx.attemptId,
                    evidenceLogId = logId.takeIf { it > 0 },
                )
                st.accountRowSaved = true
            } catch (_: Throwable) {
            }
        }
        try {
            trace.log(
                LogLevel.ERROR, stepState.name,
                "领取失败：$failureType ${f.message ?: ""}（账号=${trace.maskAccount(dist?.account)}）",
                groupId = ctx.group.id, taskId = ctx.task.id, attemptId = ctx.attemptId, slot = ctx.slot,
            )
        } catch (_: Throwable) {
        }
        val result = if (failureType == FailureType.NO_DISTRIBUTION) ClaimResult.NO_DISTRIBUTION else ClaimResult.FAILED
        return ClaimOutcome(
            attemptId = ctx.attemptId,
            result = result,
            failureType = failureType,
            failureStep = stepState.name,
            errorMessage = f.message,
            account = dist?.account,
            initPassword = dist?.initPassword,
            needSessionReset = needReset,
        )
    }

    // ---------------- 辅助 ----------------

    private suspend fun onAttemptFailed(st: RunState, step: TaskState, attempt: Int, total: Int, failure: StepFailure) {
        val ctx = st.ctx
        try {
            trace.log(
                LogLevel.WARN, step.name,
                "步骤 ${step.name} 第 $attempt/$total 次尝试失败：${failure.type} ${failure.message ?: ""}（账号=${trace.maskAccount(st.dist?.account)}）",
                groupId = ctx.group.id, taskId = ctx.task.id, attemptId = ctx.attemptId, slot = ctx.slot,
            )
        } catch (_: Throwable) {
        }
    }

    private fun setState(st: RunState, next: TaskState) {
        st.currentStep = next
        try {
            if (st.machine.state != next) st.machine.transitionTo(next)
        } catch (_: Throwable) {
            // 状态机校验失败不阻断流程，但记录当前步骤
        }
        try {
            st.ctx.onState(next, next.name)
        } catch (_: Throwable) {
        }
    }

    private fun safeSetState(st: RunState, next: TaskState) {
        st.currentStep = next
        try {
            if (st.machine.canTransitionTo(next)) st.machine.transitionTo(next)
        } catch (_: Throwable) {
        }
        try {
            st.ctx.onState(next, next.name)
        } catch (_: Throwable) {
        }
    }

    /** 点击节点：先真实触摸，失败回退原生 click */
    private suspend fun tap(st: RunState, nodeId: Int): Boolean {
        val r = try {
            gateway.tapNode(nodeId, fallbackClick = false)
        } catch (_: Throwable) {
            null
        }
        if (r?.ok == true) return true
        val r2 = try {
            gateway.tapNode(nodeId, fallbackClick = true)
        } catch (_: Throwable) {
            null
        }
        return r2?.ok == true
    }

    /** 轮询快照直到条件成立（超时返回 null） */
    private suspend fun waitSnapshot(st: RunState, timeoutMs: Long, predicate: (PageSnapshot) -> Boolean): PageSnapshot? {
        val deadline = time.now() + timeoutMs.coerceAtLeast(200)
        while (true) {
            val snap = try {
                gateway.snapshot()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            }
            if (snap != null && predicate(snap)) return snap
            if (time.now() >= deadline) return null
            delay(250)
        }
    }

    private fun hasLoginInputs(snap: PageSnapshot, rules: Rules): Boolean {
        val acc = FieldAssociator.findInput(snap, rules.login.accountLabels, rules = rules.normalize)
        val pwd = FieldAssociator.findInput(snap, rules.login.passwordLabels, rules = rules.normalize)
        return acc != null && pwd != null
    }

    /** 已登录：出现登录后标志（系统设置/退出登录等）且页面不是登录表单 */
    private fun isLoggedIn(snap: PageSnapshot, rules: Rules): Boolean {
        val hasMarker = TextMatcher.firstMatchedKeyword(snap.pageText, rules.login.successMarkers, rules.normalize) != null
        if (!hasMarker) return false
        return !hasLoginInputs(snap, rules)
    }

    /** 未登录：不满足已登录条件，且出现登录入口/登录框/未登录标志 */
    private fun isLoggedOut(snap: PageSnapshot, rules: Rules): Boolean {
        if (isLoggedIn(snap, rules)) return false
        if (hasLoginInputs(snap, rules)) return true
        return TextMatcher.firstMatchedKeyword(snap.pageText, rules.logout.loggedOutMarkers, rules.normalize) != null
    }
}