package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.AccountRepository
import com.qyl.accountgrabber.model.ClaimFlowModes
import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.LogLevel
import com.qyl.accountgrabber.model.OcrMode
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.SaveSuccessResult
import com.qyl.accountgrabber.model.StorageCleanupResult
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.TaskState
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.model.UrlRules
import com.qyl.accountgrabber.recognition.AuthRecognizer
import com.qyl.accountgrabber.recognition.DistributionInfo
import com.qyl.accountgrabber.recognition.DomTextRecognizer
import com.qyl.accountgrabber.recognition.FieldAssociator
import com.qyl.accountgrabber.recognition.OcrPort
import com.qyl.accountgrabber.recognition.OcrToken
import com.qyl.accountgrabber.recognition.PopupRecognizer
import com.qyl.accountgrabber.recognition.RecognitionPort
import com.qyl.accountgrabber.recognition.TextMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 单次领取流程（计划书 4.2–4.4 + 1.02 自动登录弹窗改造）：
 *
 * 默认 claimFlowMode=autoLoginPopup：
 *   加载（登录页不操作）→ 等注册成功弹窗（账号/密码）→ 提取 → 点击右上角图标小叉关闭（OCR 兜底）
 *   → 核对自动登录态 → 我的 → 系统设置 → 密码修改 → 填新密码/确认新密码（小组密码）→ 确认修改
 *   → 检测到“修改成功”提示后立即退出登录（我的 → 滚到底 → 退出登录，不用更换帐号）→ 落库。
 *
 * claimFlowMode=formLogin：保留旧版「分发信息 + 登录表单」流程，兼容旧站点与 1.03 后续扩展。
 * 每步失败重试 retryCount 次；重试耗尽采集证据并写日志/failed 账号。
 */
class ClaimFlow(
    private val gateway: PageGateway,
    private val accountRepo: AccountRepository,
    private val trace: TraceRecorder,
    private val recognition: RecognitionPort = DomTextRecognizer(),
    private val ocr: OcrPort? = null,
    private val time: TimeSource = SystemTimeSource,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {

    private class RunState(val ctx: ClaimContext, val auth: AuthFlow) {
        val rules: Rules get() = ctx.rules
        val config get() = ctx.config
        val machine = ClaimStateMachine(TaskState.IDLE)
        var currentStep: TaskState = TaskState.PREPARE
        var dist: DistributionInfo? = null
        var loginAttempted: Boolean = false
        /** V1.012：改密确认成功后立即落库的结果；一旦非空，后续退出失败/异常都不得把本次降级为失败 */
        var savedResult: SaveSuccessResult? = null
        var passwordChanged: Boolean = false
        /** V1.012：改密成功已保存，但退出登录清理失败 → 由调度器成功分支清槽位会话兜底 */
        var logoutCleanupFailed: Boolean = false
        /** V1.09 诊断时间戳：最近一次加载完成、弹窗等待窗口起止（失败证据/卡片用） */
        var lastLoadAt: Long = 0L
        var popupWindowStart: Long = 0L
        var popupWindowEnd: Long = 0L
        val popupMode: Boolean get() = ctx.config.claimFlowMode != ClaimFlowModes.FORM_LOGIN
    }

    suspend fun run(ctx: ClaimContext): ClaimOutcome {
        val auth = AuthFlow(
            gateway = gateway,
            rules = ctx.rules,
            time = time,
            pause = pause,
            log = { tag, msg ->
                try {
                    trace.log(LogLevel.INFO, tag, msg, ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot)
                } catch (_: Throwable) {
                }
            },
        )
        val st = RunState(ctx, auth)
        return try {
            setState(st, TaskState.PREPARE)
            if (st.popupMode) runPopupClaim(st) else runFormClaim(st)
        } catch (c: CancellationException) {
            throw c
        } catch (f: StepFailure) {
            if (st.savedResult != null) finishSavedSuccessAfterPostSaveFailure(st, f.message ?: f.javaClass.simpleName)
            else handleFailure(st, f)
        } catch (t: Throwable) {
            if (st.savedResult != null) {
                finishSavedSuccessAfterPostSaveFailure(st, t.message ?: t.javaClass.simpleName)
            } else {
                handleFailure(st, StepFailure(st.currentStep, FailureType.UNKNOWN, t.message ?: t.javaClass.simpleName, t))
            }
        }
    }

    // ---------------- 旧版表单登录流程（claimFlowMode=formLogin，保持兼容） ----------------

    private suspend fun runFormClaim(st: RunState): ClaimOutcome {
        val ctx = st.ctx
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
        runLogin(st)
        runOpenSettings(st)
        runChangePassword(st)
        runLogout(st)
        return saveClaimSuccess(st, dist)
    }

    // ---------------- 1.02 默认流程：自动登录弹窗 ----------------

    private suspend fun runPopupClaim(st: RunState): ClaimOutcome {
        val ctx = st.ctx
        val dist = RetryPolicy.run(
            retryCount = ctx.config.retryCount,
            onAttemptFailed = { a, t, f -> onAttemptFailed(st, TaskState.AWAIT_DISTRIBUTION, a, t, f) },
            // 未分发不原地重载重试：关闭页面交给调度器按 3.5 分钟→3 分钟→…→1 分钟冷却后再打开
            shouldRetry = { it.type != FailureType.NO_DISTRIBUTION },
        ) { _ ->
            doLoadPopup(st)
            awaitPopup(st)
        }
        st.dist = dist
        // 分发成功即自动登录（不再填写登录表单）；失败时清理阶段需要按已登录处理
        st.loginAttempted = true
        // V1.03：关闭弹窗后可能回到漫画首页（无登录标志），此时不判断登录态；
        // 先进入「我的」页，在 runPopupOpenSettings 中点击「我的」并等到我的页后再核对登录态
        closePopup(st)
        runPopupOpenSettings(st)
        // V1.012：确认「修改成功」后在改密页立即把账号保存为 SUCCESS，然后才尝试退出登录
        runPopupChangePassword(st)
        runPopupLogout(st)
        return finishPopupSuccess(st, dist)
    }

    /** V1.012：改密确认成功后立即保存成功账号（失败重试并写可见日志；仍失败则由 handleFailure 记为失败、不写 accounts） */
    private suspend fun persistPopupSuccess(st: RunState, dist: DistributionInfo) {
        val ctx = st.ctx
        val account = dist.account ?: throw StepFailure(
            TaskState.SAVE_SUCCESS, FailureType.UNKNOWN, "改密成功但分发账号为空，无法保存成功账号",
        )
        val password = ctx.group.groupPassword
        val attempts = ctx.config.retryCount.coerceAtLeast(0) + 1
        var last: Throwable? = null
        setState(st, TaskState.SAVE_SUCCESS)
        for (attempt in 1..attempts) {
            try {
                val res = accountRepo.saveSuccess(
                    groupId = ctx.group.id,
                    username = account,
                    password = password,
                    initPassword = if (ctx.config.keepInitPassword) dist.initPassword else null,
                    createdAt = time.now(),
                    sourceTaskId = ctx.task.id,
                    sourceSlot = ctx.slot,
                    attemptId = ctx.attemptId,
                )
                st.savedResult = res
                trace.log(
                    LogLevel.INFO, "SAVE_SUCCESS",
                    "改密成功提示已确认，立即保存成功账号：账号=${trace.maskAccount(account)}，分组进度 ${res.groupSuccessCount}/${ctx.group.sizeLimit}" +
                        if (res.groupCompleted) "（已满一组）" else "",
                    groupId = ctx.group.id, taskId = ctx.task.id, attemptId = ctx.attemptId, slot = ctx.slot,
                )
                ctx.onState(TaskState.SAVE_SUCCESS, "SAVE_SUCCESS")
                return
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                last = t
                try {
                    trace.log(
                        LogLevel.WARN, "SAVE_SUCCESS",
                        "改密成功但保存成功账号第 $attempt/$attempts 次失败：${t.message ?: t.javaClass.simpleName}（账号=${trace.maskAccount(account)}）",
                        groupId = ctx.group.id, taskId = ctx.task.id, attemptId = ctx.attemptId, slot = ctx.slot,
                    )
                } catch (_: Throwable) {
                }
                if (attempt < attempts) {
                    try {
                        pause(300L * attempt)
                    } catch (c: CancellationException) {
                        throw c
                    }
                }
            }
        }
        throw StepFailure(
            TaskState.SAVE_SUCCESS, FailureType.UNKNOWN,
            "改密成功但保存成功账号失败（已重试 $attempts 次）：${last?.message ?: last?.javaClass?.simpleName ?: "未知错误"}",
            last,
        )
    }

    private fun successOutcome(st: RunState): ClaimOutcome {
        val ctx = st.ctx
        val res = st.savedResult
        val dist = st.dist
        return ClaimOutcome(
            attemptId = ctx.attemptId,
            result = ClaimResult.SUCCESS,
            account = dist?.account,
            initPassword = dist?.initPassword,
            groupCompleted = res?.groupCompleted ?: false,
            groupSuccessCount = res?.groupSuccessCount ?: 0,
            needSessionReset = st.logoutCleanupFailed,
        )
    }

    /** V1.012：退出登录成功或失败都返回成功结果；退出失败只作为清理告警，由调度器清槽位会话兜底 */
    private suspend fun finishPopupSuccess(st: RunState, dist: DistributionInfo): ClaimOutcome {
        val ctx = st.ctx
        val res = st.savedResult ?: throw IllegalStateException("改密成功但成功账号尚未保存")
        setState(st, TaskState.SAVE_SUCCESS)
        trace.log(
            LogLevel.INFO, "SAVE_SUCCESS",
            "领取成功：账号=${trace.maskAccount(dist.account)}，分组进度 ${res.groupSuccessCount}/${ctx.group.sizeLimit}" +
                (if (res.groupCompleted) "（已满一组）" else "") +
                (if (st.logoutCleanupFailed) "；退出登录清理未确认，账号保持成功，交由调度器清空槽位会话兜底" else "；退出登录清理完成"),
            groupId = ctx.group.id, taskId = ctx.task.id, attemptId = ctx.attemptId, slot = ctx.slot,
        )
        ctx.onState(TaskState.SAVE_SUCCESS, "SAVE_SUCCESS")
        return successOutcome(st)
    }

    /** V1.012：改密成功已落库后，后续步骤出现任何异常都不得降级为失败，只记录清理告警并保留成功 */
    private suspend fun finishSavedSuccessAfterPostSaveFailure(st: RunState, reason: String): ClaimOutcome {
        val ctx = st.ctx
        st.logoutCleanupFailed = true
        safeSetState(st, TaskState.SAVE_SUCCESS)
        try {
            trace.log(
                LogLevel.WARN, "CLAIM_LOGOUT_CLEANUP",
                "改密成功账号已保存；后续退出清理出现异常：$reason；账号保持成功，交由调度器清空槽位会话兜底（账号=${trace.maskAccount(st.dist?.account)}）",
                groupId = ctx.group.id, taskId = ctx.task.id, attemptId = ctx.attemptId, slot = ctx.slot,
            )
        } catch (_: Throwable) {
        }
        try {
            ctx.onState(TaskState.SAVE_SUCCESS, "SAVE_SUCCESS")
        } catch (_: Throwable) {
        }
        return successOutcome(st)
    }

    private suspend fun saveClaimSuccess(st: RunState, dist: DistributionInfo): ClaimOutcome {
        val ctx = st.ctx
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
        return ClaimOutcome(
            attemptId = ctx.attemptId,
            result = ClaimResult.SUCCESS,
            account = dist.account,
            initPassword = dist.initPassword,
            groupCompleted = res.groupCompleted,
            groupSuccessCount = res.groupSuccessCount,
        )
    }

    // ---------------- 弹窗流程：步骤 0–2 加载 / 残留登录态 / 等弹窗 / 提取 ----------------

    private suspend fun loadUrlOrThrow(st: RunState, url: String, prefix: String) {
        val ctx = st.ctx
        val loadRes = gateway.load(url, ctx.config.pageLoadTimeoutMs)
        if (!loadRes.ok) {
            throw StepFailure(TaskState.PREPARE, FailureClassifier.fromLoadError(loadRes.error), "$prefix：${loadRes.error ?: "unknown"}")
        }
        val httpError = loadRes.httpError
        if (httpError != null && httpError >= 400) {
            throw StepFailure(TaskState.PREPARE, FailureType.NETWORK_ERROR, "$prefix HTTP $httpError")
        }
    }

    private suspend fun doLoadPopup(st: RunState) {
        val ctx = st.ctx
        setState(st, TaskState.PREPARE)
        val base = UrlRules.normalizeBase(ctx.config.baseUrl)
        val url = if (base.endsWith("/")) base else "$base/"
        // V1.09：单次冷却周期只完整打开一次网站；等待窗口内不点「我的」、不跳转、不刷新、不原地重载。
        // 站点退出后要么弹注册成功弹窗，要么停在未登录页；未出现弹窗由 awaitPopup 超时判 NO_DISTRIBUTION，
        // 交给调度器关闭页面并进入 3 分钟→…→1 分钟冷却。残留登录态只在失败清理路径处理。
        loadUrlOrThrow(st, url, "页面加载失败")
        st.lastLoadAt = time.now()
    }

    private suspend fun awaitPopup(st: RunState): DistributionInfo {
        val ctx = st.ctx
        val rules = st.rules
        setState(st, TaskState.AWAIT_DISTRIBUTION)
        st.popupWindowStart = time.now()
        trace.log(
            LogLevel.INFO, "CLAIM_WAIT_POPUP",
            "等待注册成功弹窗（当前落地页等待不操作，超时 ${ctx.config.claimPopupTimeoutMs}ms）",
            ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
        )
        val deadline = st.popupWindowStart + ctx.config.claimPopupTimeoutMs.coerceAtLeast(1000)
        var lastSnap: PageSnapshot = gateway.snapshot()
        while (!PopupRecognizer.isVisible(lastSnap, rules)) {
            if (time.now() >= deadline) break
            pause(250)
            lastSnap = gateway.snapshot()
        }
        st.popupWindowEnd = time.now()

        val info = PopupRecognizer.info(lastSnap, rules)
        var ext = PopupRecognizer.extract(lastSnap, rules)

        // DOM 提取不完整 → OCR 兜底（仅 auto/ocr 模式）
        if (!ext.complete && ctx.config.ocrMode != OcrMode.DOM && ocr != null) {
            val shotPath = try {
                gateway.screenshot()
            } catch (_: Throwable) {
                null
            }
            val text = if (shotPath != null) ocr.recognizeText(shotPath) else null
            if (!text.isNullOrBlank()) {
                val ocrDist = PopupRecognizer.extractFromText(text, rules)
                if (ocrDist.complete && (info.visible || PopupRecognizer.textLooksLikePopup(text, rules))) {
                    // V1.1.1：OCR 完整时整对采用 OCR 账号+密码，禁止用不完整 DOM 里错误的账号去覆盖 OCR 的正确账号
                    val conflict = ext.anyFound && (ext.account != ocrDist.account || ext.initPassword != ocrDist.initPassword)
                    if (conflict) {
                        trace.log(
                            LogLevel.WARN, "CLAIM_POPUP_EXTRACT",
                            "DOM 弹窗账密不完整且与 OCR 不一致，采用完整 OCR 账密对（DOM账号=${trace.maskAccount(ext.account)}，OCR账号=${trace.maskAccount(ocrDist.account)}）",
                            ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                        )
                    }
                    ext = DistributionInfo(
                        account = ocrDist.account,
                        initPassword = ocrDist.initPassword,
                        hasMarker = true,
                    )
                    trace.log(
                        LogLevel.INFO, "CLAIM_POPUP_EXTRACT", "DOM 未取到完整弹窗账密，OCR 兜底成功",
                        ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                    )
                } else if (ext.anyFound) {
                    ext = DistributionInfo(
                        account = ext.account ?: ocrDist.account,
                        initPassword = ext.initPassword ?: ocrDist.initPassword,
                        hasMarker = ext.hasMarker || ocrDist.hasMarker,
                    )
                }
            }
        }

        if (!ext.complete) {
            if (ext.anyFound) st.dist = ext
            // V1.013：只有真实分发弹窗（强标记或已提取到部分账密）才是 EXTRACT_FAILED；
            // 无账号公告框只有关键词/标题，等待超时后必须按 NO_DISTRIBUTION 处理。
            val strongHit = info.hasStrongMarker || ext.anyFound
            if (strongHit) {
                throw StepFailure(
                    TaskState.AWAIT_DISTRIBUTION, FailureType.POPUP_EXTRACT_FAILED,
                    "注册成功弹窗已出现，但未完整提取到账号与初始密码（弹窗文本长度=${info.text.length}，page=${lastSnap.title}）",
                )
            }
            throw StepFailure(TaskState.AWAIT_DISTRIBUTION, FailureType.NO_DISTRIBUTION, "等待窗口内未出现注册成功弹窗（未识别到分发账号）")
        }
        st.dist = ext
        trace.log(
            LogLevel.INFO, "CLAIM_POPUP_EXTRACT",
            "已从注册成功弹窗提取：账号=${trace.maskAccount(ext.account)}，初始密码=***（长度 ${ext.initPassword?.length ?: 0}）",
            ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
        )
        return ext
    }

    // ---------------- 弹窗关闭（图标小叉 → OCR 坐标兜底） ----------------

    private suspend fun waitPopupGone(st: RunState, timeoutMs: Long): Boolean {
        val rules = st.rules
        val deadline = time.now() + timeoutMs.coerceAtLeast(300)
        while (true) {
            val s = try {
                gateway.snapshot()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            }
            if (s != null && !PopupRecognizer.isVisible(s, rules)) return true
            if (time.now() >= deadline) return false
            pause(150)
        }
    }

    private suspend fun closePopup(st: RunState) {
        val ctx = st.ctx
        val rules = st.rules
        val snap = gateway.snapshot()
        val picks = PopupRecognizer.closeCandidates(snap, rules)
        if (picks.isEmpty()) {
            trace.log(
                LogLevel.WARN, "CLAIM_POPUP_CLOSE",
                "未找到弹窗关闭图标候选（iconMode=${rules.claim.popup.close.iconMode}），将尝试 OCR 兜底",
                ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
            )
        } else {
            trace.log(
                LogLevel.INFO, "CLAIM_POPUP_CLOSE",
                "关闭弹窗候选：" + picks.take(3).joinToString("；") { "${it.strategy}(id=${it.node.id},score=${it.score})" },
                ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
            )
        }
        var closed = false
        var lastStrategy = "无"
        val tried = mutableSetOf<Int>()
        for (pick in picks.take(4)) {
            if (!tried.add(pick.node.id)) continue
            lastStrategy = pick.strategy
            if (!tap(st, pick.node.id)) continue
            if (waitPopupGone(st, ctx.config.claimPopupCloseTimeoutMs)) {
                closed = true
                trace.log(
                    LogLevel.INFO, "CLAIM_POPUP_CLOSE",
                    "弹窗已关闭：策略=${pick.strategy}，id=${pick.node.id}，score=${pick.score}",
                    ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                )
                break
            }
        }
        if (!closed && rules.claim.popup.close.ocrFallback && ctx.config.claimPopupCloseOcrFallback &&
            ctx.config.ocrMode != OcrMode.DOM && ocr != null
        ) {
            val before = try {
                gateway.snapshot()
            } catch (_: Throwable) {
                snap
            }
            val shot = try {
                gateway.screenshot()
            } catch (_: Throwable) {
                null
            }
            if (shot != null) {
                val tokens = try {
                    ocr.recognizeTokens(shot)
                } catch (_: Throwable) {
                    emptyList()
                }
                val ocrTokens = (rules.claim.popup.close.ocrTokens + listOf("×", "✕", "✖", "x", "X"))
                    .map { PopupRecognizer.compact(it).lowercase() }.filter { it.isNotEmpty() }.toSet()
                val candidates = tokens.filter { t ->
                    val c = PopupRecognizer.compact(t.text).lowercase()
                    c.isNotEmpty() && c.length <= 2 && c in ocrTokens
                }.sortedWith(
                    compareByDescending<OcrToken> { t ->
                        val nx = t.cx / t.imageWidth.coerceAtLeast(1)
                        val ny = t.cy / t.imageHeight.coerceAtLeast(1)
                        nx - ny
                    }
                )
                val token = candidates.firstOrNull()
                if (token != null) {
                    val vw = before.viewportWidth.takeIf { it > 0f } ?: 1080f
                    val vh = before.viewportHeight.takeIf { it > 0f } ?: 1920f
                    val cssX = token.cx / token.imageWidth.coerceAtLeast(1) * vw
                    val cssY = token.cy / token.imageHeight.coerceAtLeast(1) * vh
                    val tapped = try {
                        gateway.tapAt(cssX, cssY, vw)
                    } catch (_: Throwable) {
                        false
                    }
                    if (tapped && waitPopupGone(st, ctx.config.claimPopupCloseTimeoutMs)) {
                        closed = true
                        lastStrategy = "OCR:${token.text}"
                        trace.log(
                            LogLevel.INFO, "CLAIM_POPUP_CLOSE",
                            "弹窗已关闭（OCR 兜底）：识别到「${token.text}」像素(${token.cx.toInt()},${token.cy.toInt()}) → 点击 CSS(${cssX.toInt()},${cssY.toInt()})",
                            ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                        )
                    } else {
                        trace.log(
                            LogLevel.WARN, "CLAIM_POPUP_CLOSE",
                            "OCR 兜底识别到「${token.text}」但点击后弹窗未消失",
                            ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                        )
                    }
                } else {
                    trace.log(
                        LogLevel.WARN, "CLAIM_POPUP_CLOSE",
                        "OCR 未识别到关闭小叉（文本块数=${tokens.size}）",
                        ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                    )
                }
            }
        }
        if (!closed) {
            throw StepFailure(
                TaskState.AWAIT_DISTRIBUTION, FailureType.POPUP_CLOSE_FAILED,
                "点击弹窗关闭图标后弹窗未消失（DOM候选=${picks.size}，最后策略=$lastStrategy）",
            )
        }
        pause(150)
    }

    // ---------------- 自动登录态核对（只在「我的」页，不填登录表单） ----------------

    private suspend fun verifyAutoLoginOnMine(st: RunState, initial: PageSnapshot): PageSnapshot {
        val ctx = st.ctx
        val rules = st.rules
        trace.log(
            LogLevel.INFO, "CLAIM_AUTO_LOGIN_CHECK", "在「我的」页检查自动登录态（不填写登录表单）",
            ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
        )
        val deadline = time.now() + minOf(ctx.config.stepTimeoutMs, 8000L).coerceAtLeast(1500L)
        var snap = initial
        var sawLoggedOut = false
        while (true) {
            if (PopupRecognizer.isAutoLoggedIn(snap, rules)) {
                trace.log(
                    LogLevel.INFO, "CLAIM_AUTO_LOGIN_CHECK", "已在我的页确认自动登录成功（无需填写登录表单）",
                    ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                )
                return snap
            }
            if (PopupRecognizer.isLoggedOutOnMine(snap, rules)) {
                // V1.09：点「我的」后页面可能先渲染未登录骨架/请登录占位再变已登录，首帧不判死，轮询到超时仍为未登录才失败
                if (!sawLoggedOut) {
                    sawLoggedOut = true
                    trace.log(
                        LogLevel.INFO, "CLAIM_AUTO_LOGIN_CHECK",
                        "我的页首次快照显示「请登录」/登录态未就绪，继续等待页面稳定（不立即判定失败）",
                        ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                    )
                }
            }
            if (time.now() >= deadline) break
            pause(250)
            snap = gateway.snapshot()
        }
        throw StepFailure(
            TaskState.OPEN_SETTINGS, FailureType.AUTO_LOGIN_NOT_DETECTED,
            "进入我的页后未检测到已登录态（我的页缺少「退出登录」强标志或仍显示「请登录」，page=我的, title=${snap.title}, url=${snap.finalUrl}, nodes=${snap.nodes.size}, sawLoggedOut=$sawLoggedOut）",
        )
    }

    /**
     * V1.09：判断当前是否已在「我的」页。只认我的页强标志/页面标题/URL/我的页专属列表项，
     * 不再把任何页面偶发出现的「系统设置」「密码修改」当成我的页。
     */
    private fun isOnMinePage(snap: PageSnapshot, rules: Rules): Boolean {
        if (PopupRecognizer.isAutoLoggedIn(snap, rules) || PopupRecognizer.isLoggedOutOnMine(snap, rules)) return true
        val title = snap.title.trim()
        if (title.contains("我的") || title.contains("个人中心")) return true
        val url = snap.finalUrl.lowercase()
        if (url.contains("/popup/me") || url.contains("pages-user") || url.contains("/mine") || url.contains("/personal")) return true
        val text = snap.pageText.replace(" ", "")
        return text.contains("绑定手机") && text.contains("加入代理")
    }

    // ---------------- 弹窗流程：步骤 OPEN_MINE → 我的页登录态 → OPEN_SETTINGS → 改密页 ----------------

    private suspend fun runPopupOpenSettings(st: RunState) {
        val ctx = st.ctx
        val rules = st.rules
        val settingsWords = (rules.claim.navigation.settingsEntry + rules.settings.entryKeywords).distinct()
        val cpWords = (
            rules.claim.changePasswordForm.entry +
                rules.settings.changePasswordKeywords +
                rules.claim.navigation.changePasswordEntry
            ).distinct()
        RetryPolicy.run(ctx.config.retryCount, { a, t, f -> onAttemptFailed(st, TaskState.OPEN_SETTINGS, a, t, f) }) { _ ->
            setState(st, TaskState.OPEN_SETTINGS)
            var snap = gateway.snapshot()
            if (PopupRecognizer.isChangePasswordPage(snap, rules)) return@run

            // V1.09：关闭弹窗后通常落在漫画首页；只按我的页强标志/标题/URL/我的页列表判断是否已在「我的」页，
            // 不再把任何页面偶发出现的「系统设置/密码修改」入口当成我的页。
            var onMine = isOnMinePage(snap, rules)
            if (!onMine) {
                var meTab = AuthRecognizer.findBottomTab(snap, rules.claim.navigation.mineTab)
                if (meTab == null) {
                    // 页面可能仍在加载，短暂等底部「我的」入口或我的页标志出现
                    snap = waitSnapshot(st, minOf(ctx.config.stepTimeoutMs, 3000L).coerceAtLeast(800L)) { s ->
                        AuthRecognizer.findBottomTab(s, rules.claim.navigation.mineTab) != null ||
                            isOnMinePage(s, rules) ||
                            PopupRecognizer.isChangePasswordPage(s, rules)
                    } ?: gateway.snapshot()
                    meTab = AuthRecognizer.findBottomTab(snap, rules.claim.navigation.mineTab)
                    onMine = isOnMinePage(snap, rules)
                }
                if (!onMine && meTab != null) {
                    trace.log(
                        LogLevel.INFO, "CLAIM_OPEN_MINE",
                        "点击底部「${AuthRecognizer.safeTextOf(meTab)}」进入我的页",
                        ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                    )
                    tap(st, meTab.id)
                    snap = waitSnapshot(st, ctx.config.stepTimeoutMs) { s ->
                        isOnMinePage(s, rules) || PopupRecognizer.isChangePasswordPage(s, rules)
                    } ?: gateway.snapshot()
                } else if (!onMine) {
                    throw StepFailure(
                        TaskState.OPEN_SETTINGS, FailureType.AUTO_LOGIN_NOT_DETECTED,
                        "进入我的页后未检测到已登录态（当前页没有底部「我的」入口，page=我的, title=${snap.title}, url=${snap.finalUrl}）",
                    )
                }
            }
            if (onMine) {
                trace.log(
                    LogLevel.INFO, "CLAIM_OPEN_MINE",
                    "当前已在「我的」页，直接核对登录态（page=${snap.title}）",
                    ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                )
            }

            // 只在「我的」页判断登录态；我的页显示请登录/登录表单持续到超时才判定自动登录失败
            snap = verifyAutoLoginOnMine(st, snap)
            if (PopupRecognizer.isChangePasswordPage(snap, rules)) return@run
            var settingsNode = FieldAssociator.findActionButton(snap, settingsWords, rules = rules.normalize)
            var cpNode = FieldAssociator.findActionButton(snap, cpWords, rules = rules.normalize)

            // 2) 优先点「系统设置」进入设置页（我的页账号卡片“密码：******”可能被误判成改密入口，
            //    且真实站点“密码修改”位于系统设置二级页）；只有没有系统设置入口时才直接点改密入口
            if (settingsNode != null && !PopupRecognizer.isChangePasswordPage(snap, rules)) {
                trace.log(
                    LogLevel.INFO, "CLAIM_OPEN_SETTINGS",
                    "点击「系统设置」入口：${AuthRecognizer.safeTextOf(settingsNode)}",
                    ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                )
                tap(st, settingsNode.id)
                snap = waitSnapshot(st, ctx.config.stepTimeoutMs) { s ->
                    FieldAssociator.findActionButton(s, cpWords, rules = rules.normalize) != null ||
                        PopupRecognizer.isChangePasswordPage(s, rules)
                } ?: gateway.snapshot()
                cpNode = FieldAssociator.findActionButton(snap, cpWords, rules = rules.normalize)
            }

            // 3) 在系统设置页点「密码修改」
            if (!PopupRecognizer.isChangePasswordPage(snap, rules)) {
                if (cpNode == null) {
                    throw StepFailure(
                        TaskState.OPEN_SETTINGS, FailureType.CHANGE_PASSWORD_FAILED,
                        "未找到「系统设置/密码修改」入口（page=${snap.title}, url=${snap.finalUrl}）",
                    )
                }
                trace.log(
                    LogLevel.INFO, "CLAIM_OPEN_CHANGE_PASSWORD",
                    "点击「密码修改」入口：${AuthRecognizer.safeTextOf(cpNode)}",
                    ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                )
                tap(st, cpNode.id)
                snap = waitSnapshot(st, ctx.config.stepTimeoutMs) { s ->
                    PopupRecognizer.isChangePasswordPage(s, rules)
                } ?: gateway.snapshot()
            }
            if (!PopupRecognizer.isChangePasswordPage(snap, rules)) {
                throw StepFailure(
                    TaskState.OPEN_SETTINGS, FailureType.CHANGE_PASSWORD_FAILED,
                    "未找到「密码修改」入口或改密表单（page=${snap.title}, url=${snap.finalUrl}）",
                )
            }
        }
    }

    // ---------------- 弹窗流程：改密（仅两个密码框 + 确认修改 + 瞬时成功提示） ----------------

    private suspend fun runPopupChangePassword(st: RunState) {
        val ctx = st.ctx
        val rules = st.rules
        RetryPolicy.run(ctx.config.retryCount, { a, t, f -> onAttemptFailed(st, TaskState.CHANGE_PASSWORD, a, t, f) }) { _ ->
            setState(st, TaskState.CHANGE_PASSWORD)
            val groupPwd = ctx.group.groupPassword
            if (groupPwd.isBlank()) {
                throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "分组密码为空，无法修改密码")
            }
            var snap = gateway.snapshot()
            if (!PopupRecognizer.isChangePasswordPage(snap, rules)) {
                throw StepFailure(
                    TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED,
                    "当前不在修改账户密码页（page=${snap.title}, url=${snap.finalUrl}）",
                )
            }
            val roles = rules.claim.changePasswordForm.passwordFieldRoles
            if (roles.size != 2) {
                throw StepFailure(
                    TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED,
                    "规则 claim.changePasswordForm.passwordFieldRoles 必须固定为 [new, confirm]，当前=$roles",
                )
            }
            val inputs = PopupRecognizer.passwordInputs(snap)
            if (inputs.size < 2) {
                throw StepFailure(
                    TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED,
                    "改密页密码输入框数量不足（需要 2 个：新密码+确认新密码，实际 ${inputs.size} 个）",
                )
            }
            val newInput = inputs[0]
            val confirmInput = inputs[1]
            if (inputs.size > 2) {
                trace.log(
                    LogLevel.WARN, "CLAIM_CHANGE_PASSWORD",
                    "改密页检测到 ${inputs.size} 个密码输入框，按规则只填写前两个（new/confirm），账号框与其余框不动",
                    ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                )
            }
            if (!gateway.typeInto(newInput.id, groupPwd)) {
                throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "填写新密码失败")
            }
            if (!gateway.typeInto(confirmInput.id, groupPwd)) {
                throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "填写确认新密码失败")
            }
            trace.log(
                LogLevel.INFO, "CLAIM_CHANGE_PASSWORD",
                "已填写新密码与确认新密码（均为小组密码，长度 ${groupPwd.length}），只读账号框保持不动",
                ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
            )
            val btn = FieldAssociator.findActionButton(
                snap,
                rules.claim.changePasswordForm.submitButtons,
                excludeIds = setOf(newInput.id, confirmInput.id),
                rules = rules.normalize,
            ) ?: throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "未找到改密提交按钮（确认修改）")
            trace.log(
                LogLevel.INFO, "CLAIM_CHANGE_PASSWORD",
                "点击提交按钮：${AuthRecognizer.safeTextOf(btn)}",
                ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
            )
            if (!tap(st, btn.id)) {
                throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "点击改密提交按钮失败")
            }
            // 成功提示可能是 200ms 瞬时浮层：提交后立即轮询快照（120ms），避免等到浮层消失
            val deadline = time.now() + ctx.config.stepTimeoutMs.coerceAtLeast(500L)
            var ok = PopupRecognizer.isChangePasswordSuccess(gateway.snapshot(), rules)
            while (!ok && time.now() < deadline) {
                pause(120)
                val s = gateway.snapshot()
                if (PopupRecognizer.isChangePasswordSuccess(s, rules)) {
                    ok = true
                    break
                }
            }
            if (!ok) {
                val wait = try {
                    gateway.waitForText(rules.claim.changePasswordForm.successMarkers, 600)
                } catch (_: Throwable) {
                    null
                }
                ok = wait?.matched == true
            }
            if (!ok) {
                throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "提交改密后未出现「修改成功」提示")
            }
            st.passwordChanged = true
            trace.log(
                LogLevel.INFO, "CLAIM_CHANGE_PASSWORD", "已确认改密成功提示「修改成功」，密码已改为小组密码",
                ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
            )
            // V1.012：改密成功即账号成功——退出登录之前立刻落库，之后退出失败也不会丢失/降级
            persistPopupSuccess(st, st.dist ?: DistributionInfo())
        }
    }

    // ---------------- 弹窗流程：改密成功已保存后退出（我的 → 滚到底 → 退出登录，不用更换帐号） ----------------

    /**
     * V1.013：退出登录已确认成功后，清理站点阻断下一轮分发的本地标记：
     * - localStorage.isGuest（站点退出后写入 1，下一轮访问会被当成游客，不再分发账密）
     * - sessionStorage.announcement:home（公告每会话只弹一次，同会话 reload 会抑制账号弹窗）
     * 清理失败只记清理告警，由调度器清空槽位会话兜底；不影响已保存账号的成功状态。
     */
    private suspend fun clearLogoutSiteState(st: RunState): Boolean {
        val ctx = st.ctx
        val rules = st.rules
        val localKeys = rules.logout.clearLocalStorageKeys.distinct()
        val sessionKeys = rules.logout.clearSessionStorageKeys.distinct()
        if (localKeys.isEmpty() && sessionKeys.isEmpty()) return true
        val result = try {
            gateway.clearStorageKeys(localKeys, sessionKeys)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            StorageCleanupResult(
                ok = false,
                stillLocal = localKeys,
                stillSession = sessionKeys,
                reason = e.message ?: e.javaClass.simpleName,
            )
        }
        if (result.ok) {
            try {
                trace.log(
                    LogLevel.INFO, "CLAIM_LOGOUT_CLEANUP",
                    "退出后已清 isGuest / 公告会话标记（localStorage=${localKeys.joinToString()}, " +
                        "sessionStorage=${sessionKeys.joinToString()}）",
                    ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                )
            } catch (_: Throwable) {
            }
            return true
        }
        st.logoutCleanupFailed = true
        try {
            trace.log(
                LogLevel.WARN, "CLAIM_LOGOUT_CLEANUP",
                "退出后清理站点存储标记失败（清理告警）：localStorage 仍存在=${result.stillLocal.joinToString()}，" +
                    "sessionStorage 仍存在=${result.stillSession.joinToString()}，reason=${result.reason.take(160)}；" +
                    "账号已保存为成功、不回退成功数，将由调度器清空槽位会话兜底",
                ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
            )
        } catch (_: Throwable) {
        }
        return false
    }

    private suspend fun runPopupLogout(st: RunState) {
        val ctx = st.ctx
        setState(st, TaskState.LOGOUT)
        trace.log(
            LogLevel.INFO, "CLAIM_LOGOUT",
            "改密成功且已保存成功账号，立即退出登录（我的 → 退出登录；不点击更换帐号）",
            ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
        )
        var loggedOut = false
        try {
            loggedOut = st.auth.logoutForClaim(
                timeoutMs = ctx.config.stepTimeoutMs.coerceAtLeast(15000L),
                normalizeBeforeLogout = ctx.config.claimNormalizeBeforeLogout,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (e: Throwable) {
            // V1.012：退出只是下一轮的清理步骤；失败不改账号状态、不抛 StepFailure，只记清理告警并让调度器清槽位会话兜底
            st.logoutCleanupFailed = true
            val pageDiag = try {
                val snap = gateway.snapshot()
                "page=${snap.title}, url=${snap.finalUrl}, nodes=${snap.nodes.size}"
            } catch (_: Throwable) {
                "page=未知"
            }
            try {
                trace.log(
                    LogLevel.WARN, "CLAIM_LOGOUT_CLEANUP",
                    "退出登录清理失败（清理告警）：${e.message ?: e.javaClass.simpleName}；账号已保存为成功、不回退成功数，将由调度器清空槽位会话兜底（$pageDiag）",
                    ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                )
            } catch (_: Throwable) {
            }
            return
        }
        if (!loggedOut) {
            st.logoutCleanupFailed = true
            try {
                trace.log(
                    LogLevel.WARN, "CLAIM_LOGOUT_CLEANUP",
                    "退出登录未确认进入未登录态（清理告警）；账号已保存为成功、不回退成功数，将由调度器清空槽位会话兜底",
                    ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                )
            } catch (_: Throwable) {
            }
            return
        }
        // 仅在确认已退出（未登录态）后清理；清理失败置 logoutCleanupFailed，由成功分支清槽位会话兜底
        clearLogoutSiteState(st)
    }

    // ---------------- 旧版表单流程步骤（claimFlowMode=formLogin） ----------------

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
        st.lastLoadAt = time.now()
        var snap = gateway.snapshot()
        var dist = recognition.extractDistribution(snap, rules)
        if (dist.anyFound || !AuthRecognizer.isLoggedIn(snap, rules)) return

        // 步骤 0：异常残留登录态 → 用通用退出/切换助手处理；失败则清理槽位会话并重新加载
        trace.log(LogLevel.WARN, "PREPARE", "检测到异常残留登录态，先尝试退出/切换", ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot)
        val loggedOut = try {
            st.auth.logoutOrSwitch(timeoutMs = 3500, maxNavDepth = 1)
        } catch (_: Throwable) {
            false
        }
        if (loggedOut) return
        gateway.clearSession()
        trace.log(LogLevel.WARN, "PREPARE", "退出失败，已清空槽位会话并重新加载", ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot)
        loadRes = gateway.load(url, ctx.config.pageLoadTimeoutMs)
        if (!loadRes.ok) {
            throw StepFailure(TaskState.PREPARE, FailureClassifier.fromLoadError(loadRes.error), "清理会话后重新加载失败：${loadRes.error ?: "unknown"}")
        }
        snap = gateway.snapshot()
        dist = recognition.extractDistribution(snap, rules)
        if (!dist.anyFound && AuthRecognizer.isLoggedIn(snap, rules)) {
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
            pause(250)
        }
        // OCR 兜底（DOM 取不到时，仅 auto/ocr 模式）
        if (ctx.config.ocrMode != OcrMode.DOM && ocr != null) {
            val shotPath = gateway.screenshot()
            val text = if (shotPath != null) ocr.recognizeText(shotPath) else null
            if (!text.isNullOrBlank()) {
                val ocrDist = recognition.extractDistributionFromText(text, rules)
                val domDist = lastDist
                if (ocrDist.complete) {
                    // V1.1.1：OCR 完整时整对采用 OCR，避免不完整 DOM 的错误账号覆盖 OCR 正确账号
                    if (domDist?.anyFound == true && (domDist.account != ocrDist.account || domDist.initPassword != ocrDist.initPassword)) {
                        trace.log(
                            LogLevel.WARN, "AWAIT_DISTRIBUTION",
                            "DOM 分发信息不完整且与 OCR 不一致，采用完整 OCR 账密对（DOM账号=${trace.maskAccount(domDist.account)}，OCR账号=${trace.maskAccount(ocrDist.account)}）",
                            ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot,
                        )
                    }
                    val merged = DistributionInfo(
                        account = ocrDist.account,
                        initPassword = ocrDist.initPassword,
                        hasMarker = (domDist?.hasMarker == true) || ocrDist.hasMarker,
                    )
                    trace.log(LogLevel.INFO, "AWAIT_DISTRIBUTION", "DOM 未取到完整分发信息，OCR 兜底成功", ctx.group.id, ctx.task.id, ctx.attemptId, ctx.slot)
                    return merged
                }
                lastDist = DistributionInfo(
                    account = domDist?.account ?: ocrDist.account,
                    initPassword = domDist?.initPassword ?: ocrDist.initPassword,
                    hasMarker = (domDist?.hasMarker == true) || ocrDist.hasMarker,
                )
            }
        }
        val d = lastDist ?: DistributionInfo()
        val pageText = lastSnap?.pageText ?: ""
        if (d.anyFound || pageText.contains("初始密码") || pageText.contains("分配")) {
            throw StepFailure(TaskState.AWAIT_DISTRIBUTION, FailureType.EXTRACT_FAILED, "页面出现分发信息但未完整提取到账号与初始密码")
        }
        throw StepFailure(TaskState.AWAIT_DISTRIBUTION, FailureType.NO_DISTRIBUTION, "等待窗口内未识别到分发账号")
    }

    private suspend fun runLogin(st: RunState) {
        val ctx = st.ctx
        val dist = st.dist!!
        RetryPolicy.run(ctx.config.retryCount, { a, t, f -> onAttemptFailed(st, TaskState.LOGIN, a, t, f) }) { _ ->
            setState(st, TaskState.LOGIN)
            try {
                st.auth.login(
                    account = dist.account!!,
                    password = dist.initPassword!!,
                    timeoutMs = ctx.config.stepTimeoutMs,
                    onBeforeSubmit = { st.loginAttempted = true },
                )
            } catch (e: AuthException) {
                throw StepFailure(TaskState.LOGIN, FailureType.LOGIN_FAILED, e.message ?: "登录失败")
            }
        }
    }

    private suspend fun runOpenSettings(st: RunState) {
        val ctx = st.ctx
        val rules = st.rules
        RetryPolicy.run(ctx.config.retryCount, { a, t, f -> onAttemptFailed(st, TaskState.OPEN_SETTINGS, a, t, f) }) { _ ->
            setState(st, TaskState.OPEN_SETTINGS)
            var snap = gateway.snapshot()
            if (findNewPasswordInput(snap, rules) != null) return@run
            // 先点「系统设置/设置」
            val entry = FieldAssociator.findActionButton(snap, rules.settings.entryKeywords, rules = rules.normalize)
            if (entry != null) {
                tap(st, entry.id)
                val next = waitSnapshot(st, ctx.config.stepTimeoutMs) { s ->
                    findNewPasswordInput(s, rules) != null ||
                        TextMatcher.firstMatchedKeyword(s.pageText, rules.settings.changePasswordKeywords, rules.normalize) != null
                }
                if (next != null) snap = next
            }
            if (findNewPasswordInput(snap, rules) == null) {
                val cp = FieldAssociator.findActionButton(snap, rules.settings.changePasswordKeywords, rules = rules.normalize)
                if (cp != null) {
                    tap(st, cp.id)
                    val next = waitSnapshot(st, ctx.config.stepTimeoutMs) { s -> findNewPasswordInput(s, rules) != null }
                    if (next != null) snap = next
                }
            }
            if (findNewPasswordInput(snap, rules) == null) {
                throw StepFailure(TaskState.OPEN_SETTINGS, FailureType.CHANGE_PASSWORD_FAILED, "未找到「修改密码」入口或新密码输入框")
            }
        }
    }

    private fun findOldPasswordInput(snap: PageSnapshot, rules: Rules) =
        FieldAssociator.findInput(snap, rules.changePassword.oldPasswordLabels, rules = rules.normalize)

    private fun findNewPasswordInput(snap: PageSnapshot, rules: Rules) =
        FieldAssociator.findInput(snap, rules.changePassword.newPasswordLabels, rules = rules.normalize)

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
            if (new == null || confirm == null) {
                throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "未找到新密码/确认密码输入框")
            }
            if (old == null) {
                // 实测站点改密页只有“请输入新密码 / 请确认新密码”，并提示“首次修改将使用本机保存的原密码”
                val savedHint = snap.pageText.contains("本机保存的原密码") || snap.pageText.contains("使用本机保存")
                if (!savedHint) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "未找到原密码输入框")
            }
            if (old != null && !gateway.typeInto(old.id, dist.initPassword!!)) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "填写原密码失败")
            if (!gateway.typeInto(new.id, newPassword)) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "填写新密码失败")
            if (!gateway.typeInto(confirm.id, newPassword)) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "填写确认密码失败")
            val btn = FieldAssociator.findActionButton(
                snap, rules.changePassword.submitButtons,
                excludeIds = setOfNotNull(old?.id, new.id, confirm.id), rules = rules.normalize,
            ) ?: throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "未找到改密提交按钮")
            if (!tap(st, btn.id)) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "点击改密提交按钮失败")
            val wait = gateway.waitForText(rules.changePassword.successMarkers, ctx.config.stepTimeoutMs)
            if (!wait.matched) throw StepFailure(TaskState.CHANGE_PASSWORD, FailureType.CHANGE_PASSWORD_FAILED, "提交改密后未出现成功提示")
            st.passwordChanged = true
        }
    }

    private suspend fun runLogout(st: RunState) {
        val ctx = st.ctx
        RetryPolicy.run(ctx.config.retryCount, { a, t, f -> onAttemptFailed(st, TaskState.LOGOUT, a, t, f) }) { _ ->
            setState(st, TaskState.LOGOUT)
            try {
                st.auth.logoutOrSwitch(timeoutMs = ctx.config.stepTimeoutMs.coerceAtLeast(10000), maxNavDepth = 4)
            } catch (e: AuthException) {
                throw StepFailure(TaskState.LOGOUT, FailureType.LOGOUT_FAILED, e.message ?: "退出登录失败")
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

        // 证据：截图 + 页面文本 + 快照摘要（V1.09 追加 APK 版本与加载/弹窗等待窗口时间，便于核对设备包版本与节奏）
        var png: ByteArray? = null
        var pageText: String? = null
        var detail: String? = "step=$stepState,type=$failureType,error=${f.message},versionName=${ctx.versionName},versionCode=${ctx.versionCode}," +
            "lastLoadAt=${st.lastLoadAt},popupWindowStart=${st.popupWindowStart},popupWindowEnd=${st.popupWindowEnd}"
        try {
            val shotPath = gateway.screenshot()
            png = readFileBytes(shotPath)
            val snap = gateway.snapshot()
            pageText = snap.pageText
            detail = (detail ?: "") + ",url=${snap.finalUrl},title=${snap.title},nodes=${snap.nodes.size},passwordChanged=${st.passwordChanged}" +
                (st.dist?.account?.let { ",account=$it" } ?: "")
        } catch (_: Throwable) {
        }
        try {
            trace.recordFailure(ctx, stepState, failureType.name, f.message ?: "未知错误", png, pageText, detail)
        } catch (_: Throwable) {
        }

        // 尽力退出/确认未登录态，判断是否需要清理槽位会话
        var needReset = false
        if (st.loginAttempted || st.passwordChanged) {
            var loggedOut = false
            try {
                val snap = gateway.snapshot()
                if (AuthRecognizer.isLoggedOut(snap, st.rules)) {
                    loggedOut = true
                } else if (st.popupMode) {
                    loggedOut = st.auth.logoutForClaim(timeoutMs = 3000, normalizeBeforeLogout = true)
                } else {
                    loggedOut = st.auth.logoutOrSwitch(timeoutMs = 2500, maxNavDepth = 1)
                }
            } catch (_: Throwable) {
            }
            needReset = failureType == FailureType.LOGOUT_FAILED || !loggedOut
        }

        val dist = st.dist
        // V1.012：失败只写日志/证据，不再写入账号表；账号表与账号页只保留改密成功的 SUCCESS 账号
        try {
            trace.log(
                LogLevel.ERROR, stepState.name,
                "领取失败：$failureType ${f.message ?: ""}（账号=${trace.maskAccount(dist?.account)}，改密成功=${st.passwordChanged}）",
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
                "步骤 $step.name 第 $attempt/$total 次尝试失败：${failure.type} ${failure.message ?: ""}（账号=${trace.maskAccount(st.dist?.account)}）",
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
            pause(250)
        }
    }

    private fun hasLoginInputs(snap: PageSnapshot, rules: Rules): Boolean {
        val acc = FieldAssociator.findInput(snap, rules.login.accountLabels, rules = rules.normalize)
        val pwd = FieldAssociator.findInput(snap, rules.login.passwordLabels, rules = rules.normalize)
        return acc != null && pwd != null
    }

    /** 已登录（委托通用识别，含兜底） */
    private fun isLoggedIn(snap: PageSnapshot, rules: Rules): Boolean = AuthRecognizer.isLoggedIn(snap, rules)

    /** 未登录（委托通用识别，含兜底） */
    private fun isLoggedOut(snap: PageSnapshot, rules: Rules): Boolean = AuthRecognizer.isLoggedOut(snap, rules)
}