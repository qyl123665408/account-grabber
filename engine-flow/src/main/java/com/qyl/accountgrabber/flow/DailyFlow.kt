package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.AccountInfo
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.DailyApiResult
import com.qyl.accountgrabber.model.DailyDomResult
import com.qyl.accountgrabber.model.DailyRunResult
import com.qyl.accountgrabber.model.DailyRunStatus
import com.qyl.accountgrabber.model.DailyTargets
import com.qyl.accountgrabber.model.LogLevel
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.recognition.AuthRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * v1.1.0 单账号每日任务流程：
 * 清 Profile → 同源启动页写 isGuest → 校验未自动注册 → AuthFlow 登录并核对目标账号 →
 * 任务中心自动签到校验 → 3 本漫画收藏/点赞/阅读 → 领奖 UI → 书架清理(navigateTo onHide + API 兜底) →
 * 退出登录（不删 isGuest；槽位 Profile 清理由 DailyScheduler 负责）。
 */
class DailyFlow(
    private val gateway: PageGateway,
    private val trace: TraceRecorder,
    private val time: TimeSource = SystemTimeSource,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    /** 诊断用版本标识（如 1.1.2(18)），失败日志带上以便区分旧包 */
    private val appVersion: String = "",
) {
    private val json = Json { ignoreUnknownKeys = true }

    private class DailyFailure(val step: String, override val message: String) : Exception(message)

    private data class TaskItem(val taskNo: Int, val trigger: Int, val ext: Boolean)

    private class State(val account: AccountInfo, val rules: Rules, val targets: DailyTargets, val dailyRunId: Long?) {
        var step: String = "PREPARE"
        var shelfCount = 0
        var likeCount = 0
        var readCount = 0
        var signInDone = false
        var claimDone = false
        var cleanupDone = false
        var logoutDone = false
        var userId: String = ""
    }

    suspend fun run(
        account: AccountInfo,
        config: AppConfig,
        rules: Rules,
        dailyRunId: Long? = null,
        onStep: suspend (String) -> Unit = {},
        onCounts: suspend (Int, Int, Int) -> Unit = { _, _, _ -> },
        onFlags: suspend (sign: Boolean, claim: Boolean, cleanup: Boolean, logout: Boolean) -> Unit = { _, _, _, _ -> },
    ): DailyRunResult {
        val password = account.password?.takeIf { it.isNotBlank() }
        if (password == null) {
            return DailyRunResult(
                status = DailyRunStatus.FAILED,
                lastStep = "PREPARE",
                lastError = "账号缺少可用密码，跳过每日任务",
            )
        }
        val st = State(account, rules, config.dailyConfig.targets, dailyRunId)
        val auth = AuthFlow(
            gateway = gateway,
            rules = rules,
            time = time,
            pause = pause,
            log = { tag, msg -> safeLog(st, LogLevel.INFO, tag, msg) },
        )
        try {
            setStep(st, "PREPARE", onStep)
            prepareAndLogin(st, auth, config, password, onStep)
            setStep(st, "TASK_CENTER", onStep)
            signIn(st, config, onStep)
            val tasks = fetchTaskList(st, config)
            val claimedBefore = tasks.associate { it.taskNo to it.ext }
            val allDoneBefore = listOf(rules.daily.taskNoRead, rules.daily.taskNoLike, rules.daily.taskNoShelf).all { no ->
                val target = targetForTask(st, no)
                target == 0 || claimedBefore[no] == true
            }
            if (!allDoneBefore) {
                setStep(st, "TASKS", onStep)
                performComicTasks(st, config, tasks, claimedBefore, onStep, onCounts)
                setStep(st, "CLAIM", onStep)
                claimRewards(st, config, tasks, onStep)
            } else {
                st.claimDone = true
                trace.log(
                    LogLevel.INFO, "DAILY_CLAIM",
                    "任务 2/4/6 今日已领取，跳过漫画动作与领奖",
                    slot = 0, dailyRunId = st.dailyRunId,
                )
            }
            onFlags(st.signInDone, st.claimDone, st.cleanupDone, st.logoutDone)
            setStep(st, "CLEANUP", onStep)
            cleanupShelf(st, config, onStep)
            onFlags(st.signInDone, st.claimDone, st.cleanupDone, st.logoutDone)
            setStep(st, "LOGOUT", onStep)
            logout(st, auth, config, onStep)
            onFlags(st.signInDone, st.claimDone, st.cleanupDone, st.logoutDone)
            val ok = st.claimDone && st.cleanupDone && st.logoutDone
            val status = if (ok) DailyRunStatus.SUCCESS else DailyRunStatus.PARTIAL
            val err = when {
                ok -> null
                !st.cleanupDone && !st.logoutDone -> "CLEANUP_AND_LOGOUT_FAILED"
                !st.cleanupDone -> "CLEANUP_FAILED"
                !st.logoutDone -> "LOGOUT_FAILED"
                else -> "CLAIM_NOT_DONE"
            }
            return DailyRunResult(
                status = status,
                shelfCount = st.shelfCount,
                likeCount = st.likeCount,
                readCount = st.readCount,
                signInDone = st.signInDone,
                claimDone = st.claimDone,
                cleanupDone = st.cleanupDone,
                logoutDone = st.logoutDone,
                lastStep = if (ok) "SAVE" else st.step,
                lastError = err,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (f: DailyFailure) {
            val status = if (st.claimDone && st.cleanupDone) DailyRunStatus.PARTIAL else DailyRunStatus.FAILED
            val logId = recordFailure(st, f.step, f.message)
            return resultFromState(st, status, f.step, f.message, logId)
        } catch (t: Throwable) {
            val status = if (st.claimDone && st.cleanupDone) DailyRunStatus.PARTIAL else DailyRunStatus.FAILED
            val msg = "${t.javaClass.simpleName}:${t.message ?: ""}".take(500)
            val logId = recordFailure(st, st.step, msg)
            return resultFromState(st, status, st.step, msg, logId)
        }
    }

    private fun resultFromState(st: State, status: DailyRunStatus, step: String, error: String?, logId: Long?): DailyRunResult =
        DailyRunResult(
            status = status,
            shelfCount = st.shelfCount,
            likeCount = st.likeCount,
            readCount = st.readCount,
            signInDone = st.signInDone,
            claimDone = st.claimDone,
            cleanupDone = st.cleanupDone,
            logoutDone = st.logoutDone,
            lastStep = step,
            lastError = error,
            evidenceLogId = logId,
        )

    private suspend fun fail(st: State, step: String, msg: String): Nothing {
        st.step = step
        throw DailyFailure(step, msg)
    }

    private suspend fun setStep(st: State, step: String, onStep: suspend (String) -> Unit) {
        st.step = step
        onStep(step)
        trace.log(LogLevel.INFO, "DAILY_$step", "步骤：$step", slot = 0, dailyRunId = st.dailyRunId)
    }

    private suspend fun safeLog(st: State, level: LogLevel, step: String, message: String) {
        try {
            trace.log(level, step, message, slot = 0, dailyRunId = st.dailyRunId)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
        }
    }

    private suspend fun recordFailure(st: State, step: String, message: String): Long? {
        return try {
            val ss = try { gateway.screenshot() } catch (_: Throwable) { null }
            trace.log(LogLevel.ERROR, "DAILY_$step", "[$message]", slot = 0, screenshotPath = ss, dailyRunId = st.dailyRunId)
        } catch (_: Throwable) {
            null
        }
    }

    // ---------------- PREPARE / LOGIN ----------------

    private suspend fun prepareAndLogin(
        st: State,
        auth: AuthFlow,
        config: AppConfig,
        password: String,
        onStep: suspend (String) -> Unit,
    ) {
        val baseUrl = config.baseUrl.trim()
        if (baseUrl.isEmpty()) fail(st, "PREPARE", "未配置站点地址")
        val d = st.rules.daily
        gateway.clearSession()
        val boot = gateway.bootstrapDailyGuest(baseUrl)
        if (!boot.ok) {
            fail(st, "PREPARE", "游客启动页失败（${boot.reason.ifEmpty { "未写入 isGuest 或站点自动生成了 userInfo" }}）")
        }
        // 等待页面 JS 初始化，再次确认没有自动注册生成 userInfo
        pause(800)
        val local = readLocal(st, listOf(d.localGuestKey, d.localUserInfoKey, d.localMemberSessionKey))
        if (local[d.localGuestKey].isNullOrBlank() && !boot.hasGuestFlag) {
            fail(st, "PREPARE", "同源启动页未保留 isGuest 标记")
        }
        if (!local[d.localUserInfoKey].isNullOrBlank() || !local[d.localMemberSessionKey].isNullOrBlank()) {
            fail(st, "PREPARE", "AUTO_REGISTERED：站点在游客态自动生成了 userInfo/memberSession，已中止，避免误注册")
        }
        safeLog(st, LogLevel.INFO, "DAILY_PREPARE", "游客启动成功：已写入 isGuest 且未自动注册")
        setStep(st, "LOGIN", onStep)

        // v1.1.2：真实站点首页没有登录表单，必须先 navigateTo 独立登录页 /pages/extents/login；
        // 直接进入失败/登录表单迟迟不出现时，回退到 tab 用户中心 /pages/user/index 点「请登录」。
        val directNav = gateway.dailyNavigate(d.loginRoute, switchTab = false)
        val formReady = directNav && waitForLoginForm(config.stepTimeoutMs.coerceAtLeast(6000).coerceAtMost(12000))
        if (formReady) {
            safeLog(
                st, LogLevel.INFO, "DAILY_LOGIN",
                "已通过 navigateTo 进入独立登录页 ${d.loginRoute}，页面已出现密码输入框：${snapshotDiag(st)}",
            )
        }
        if (!formReady) {
            safeLog(
                st, LogLevel.WARN, "DAILY_LOGIN",
                "直接进入登录页未就绪（navigate=$directNav route=${d.loginRoute}，${snapshotDiag(st)}），回退用户中心「请登录」入口",
            )
            val userNav = gateway.dailyNavigate(d.userRoute, switchTab = true)
            if (!userNav) {
                fail(st, "LOGIN", "无法进入登录页或用户中心（${d.loginRoute} / ${d.userRoute}）：${snapshotDiag(st)}")
            }
            safeLog(
                st, LogLevel.INFO, "DAILY_LOGIN",
                "已 switchTab 回退用户中心（${d.userRoute}），准备点击页面级「请登录」入口：${snapshotDiag(st)}",
            )
            pause(900)
        }
        try {
            auth.login(
                st.account.username,
                password,
                config.stepTimeoutMs.coerceAtLeast(12000) * 2,
                storedLoginCheck = {
                    // v1.1.4：若站点登录成功已写入 userInfo/memberSession，但页面停在无「退出登录」标志的页（或用户中心尚未刷新），
                    // 只要当前页已离开登录表单即可按本地登录态确认成功；随后仍会校验 userInfo 必须匹配目标账号。
                    val probe = readLocal(st, listOf(d.localUserInfoKey, d.localMemberSessionKey))
                    val ui = probe[d.localUserInfoKey].orEmpty()
                    val session = probe[d.localMemberSessionKey].orEmpty()
                    ui.contains(st.account.username) && session.isNotBlank()
                },
            )
        } catch (e: AuthException) {
            val diag = snapshotDiag(st)
            safeLog(st, LogLevel.ERROR, "DAILY_LOGIN", "登录失败诊断：$diag")
            fail(st, "LOGIN", "${e.message ?: "登录失败"}｜$diag")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            fail(st, "LOGIN", "登录异常：${e.message ?: e.javaClass.simpleName}｜${snapshotDiag(st)}")
        }
        pause(700)
        val verify = readUserInfo(st)
        if (verify == null) {
            fail(st, "LOGIN", "登录后未找到 userInfo，无法确认目标账号｜${snapshotDiag(st)}")
        }
        val raw = verify.toString()
        if (!raw.contains(st.account.username)) {
            if (raw.contains("mock_auto_") || local[d.localGuestKey].isNullOrBlank()) {
                fail(st, "LOGIN", "AUTO_REGISTERED_ACCOUNT：登录后 userInfo 与目标账号不一致，已中止｜${snapshotDiag(st)}")
            }
            fail(st, "LOGIN", "登录后 userInfo 未匹配目标账号（期望 ${mask(st.account.username)}）｜${snapshotDiag(st)}")
        }
        st.userId = extractUserId(verify)
        safeLog(st, LogLevel.INFO, "DAILY_LOGIN", "已登录目标账号 ${mask(st.account.username)}，userId=${st.userId.take(8)}…")
    }

    // ---------------- 签到 / 任务列表 ----------------

    private suspend fun signIn(st: State, config: AppConfig, onStep: suspend (String) -> Unit) {
        val d = st.rules.daily
        if (!gateway.dailyNavigate(d.taskRoute, switchTab = false)) {
            fail(st, "TASK_CENTER", "无法进入任务中心（${d.taskRoute}）")
        }
        waitForSelector(st, d.taskRowSelector, config.stepTimeoutMs.coerceAtLeast(6000))
        pause(700)
        var sign = querySignFromApi(st, config)
        if (sign == true) {
            st.signInDone = true
        } else {
            // 页面已自动 checkSign，但未签上：用白名单 API 兜底一次
            val api = callApi(st, d.apiCheckSign, mapOf("userId" to st.userId))
            safeLog(
                st,
                if (api.ok) LogLevel.INFO else LogLevel.WARN,
                "DAILY_SIGN",
                "页面未确认签到，调用 ${d.apiCheckSign} 兜底：ok=${api.ok} err=${api.error}",
            )
            pause(700)
            sign = querySignFromApi(st, config)
            if (sign == true) st.signInDone = true
        }
        if (!st.signInDone) {
            // 部分页面用 .b-mask 显示已签到，作为辅助判据
            val mask = gateway.dailyQuery(d.signDoneSelector, null, 0)
            if (mask.ok && mask.found) st.signInDone = true
        }
        if (!st.signInDone) fail(st, "TASK_CENTER", "SIGN_IN_FAILED：未确认签到成功")
        safeLog(st, LogLevel.INFO, "DAILY_SIGN", "签到状态已确认")
    }

    private suspend fun querySignFromApi(st: State, config: AppConfig): Boolean? {
        val d = st.rules.daily
        val api = callApi(st, d.apiUserInfo, mapOf("userId" to st.userId))
        if (!api.ok) return null
        val el = parseJson(api.raw) ?: return null
        return findBoolByKey(el, "sign")
    }

    private suspend fun fetchTaskList(st: State, config: AppConfig): List<TaskItem> {
        val d = st.rules.daily
        val api = callApi(st, d.apiTaskList, mapOf("userId" to st.userId))
        if (!api.ok) fail(st, "TASK_CENTER", "TASK_LIST_FAILED：${api.error}")
        val el = parseJson(api.raw) ?: fail(st, "TASK_CENTER", "TASK_LIST_PARSE_FAILED")
        val items = findObjectsWithKey(el, "taskNo").mapNotNull { obj ->
            val no = obj["taskNo"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            val trigger = obj["triggerValue"]?.jsonPrimitive?.intOrNull ?: 0
            val extRaw = obj["ext"]?.jsonPrimitive
            val ext = extRaw?.intOrNull == 1 || extRaw?.booleanOrNull == true || extRaw?.contentOrNull == "1"
            TaskItem(no, trigger, ext)
        }.distinctBy { it.taskNo }
        if (items.isEmpty()) fail(st, "TASK_CENTER", "TASK_LIST_EMPTY：未读取到 taskNo 列表")
        return items
    }

    private fun targetForTask(st: State, taskNo: Int): Int = when (taskNo) {
        st.rules.daily.taskNoRead -> st.targets.read
        st.rules.daily.taskNoLike -> st.targets.like
        st.rules.daily.taskNoShelf -> st.targets.shelf
        else -> 0
    }

    // ---------------- 3 本漫画动作 ----------------

    private suspend fun performComicTasks(
        st: State,
        config: AppConfig,
        tasks: List<TaskItem>,
        claimedBefore: Map<Int, Boolean>,
        onStep: suspend (String) -> Unit,
        onCounts: suspend (Int, Int, Int) -> Unit,
    ) {
        val d = st.rules.daily
        val noRead = d.taskNoRead
        val noLike = d.taskNoLike
        val noShelf = d.taskNoShelf
        val targetShelf = if (claimedBefore[noShelf] == true) 0 else st.targets.shelf
        val targetLike = if (claimedBefore[noLike] == true) 0 else st.targets.like
        val targetRead = if (claimedBefore[noRead] == true) 0 else st.targets.read
        val needBooks = maxOf(targetShelf, targetLike, targetRead)
        if (needBooks <= 0) return
        safeLog(
            st, LogLevel.INFO, "DAILY_TASKS",
            "开始漫画任务：目标 收藏=$targetShelf 点赞=$targetLike 阅读=$targetRead，候选需 $needBooks 本",
        )
        val seen = mutableSetOf<String>()
        var processed = 0
        var shelfDone = 0
        var likeDone = 0
        var readDone = 0
        if (!gateway.dailyNavigate(d.homeRoute, switchTab = true)) {
            fail(st, "TASKS", "无法回到首页（${d.homeRoute}）")
        }
        waitForSelector(st, d.cardSelector, config.stepTimeoutMs.coerceAtLeast(6000))
        var candidateIndex = 0
        while (processed < needBooks && candidateIndex < needBooks + 6) {
            val card = gateway.dailyClick(d.cardSelector, null, nth = candidateIndex, all = false)
            candidateIndex++
            if (!card.ok || !card.found) continue
            pause(900)
            val detailReady = waitForSelector(st, d.readBtnSelector, config.stepTimeoutMs.coerceAtLeast(6000), optional = true)
            val infoQuery = gateway.dailyQuery(d.readBtnSelector, null, 0)
            val url = infoQuery.url.ifBlank { card.url }
            val comicId = Regex("[?&]id=([^&#]+)").find(url)?.groupValues?.getOrNull(1) ?: "idx_$candidateIndex"
            if (comicId in seen) {
                safeLog(st, LogLevel.WARN, "DAILY_TASKS", "候选漫画重复（$comicId），尝试下一张")
                navigateHome(st, config)
                continue
            }
            if (!detailReady && !infoQuery.found) {
                safeLog(st, LogLevel.WARN, "DAILY_TASKS", "卡片 $candidateIndex 进入详情失败，换下一张")
                navigateHome(st, config)
                continue
            }
            seen += comicId
            safeLog(st, LogLevel.INFO, "DAILY_TASKS", "第 ${processed + 1}/$needBooks 本漫画：$comicId")

            if (shelfDone < targetShelf) {
                if (clickAndConfirm(st, d.shelfBtnSelector, "加入书架", config, confirm = {
                    val fav = readStringArray(st, d.localFavKey)
                    comicId in fav || gateway.dailyQuery(d.shelfBtnSelector, "已收藏", 0).found
                })) {
                    shelfDone++
                } else {
                    safeLog(st, LogLevel.WARN, "DAILY_TASKS", "收藏未确认：$comicId")
                }
            }
            if (likeDone < targetLike) {
                val already = gateway.dailyQuery(d.likeDoneSelector, null, 0)
                if (already.ok && already.found) {
                    safeLog(st, LogLevel.INFO, "DAILY_TASKS", "漫画已点赞，跳过：$comicId")
                } else if (clickAndConfirm(st, d.likeBtnSelector, null, config, confirm = {
                    val praise = readStringArray(st, d.localPraiseKey)
                    comicId in praise || gateway.dailyQuery(d.likeDoneSelector, null, 0).found
                })) {
                    likeDone++
                } else {
                    safeLog(st, LogLevel.WARN, "DAILY_TASKS", "点赞未确认：$comicId")
                }
            }
            if (readDone < targetRead) {
                val click = gateway.dailyClick(d.readBtnSelector, "立即阅读", 0, false)
                if (!click.ok && !click.found) {
                    // 选择器已是 .m-btn2，文本可能带图标，fallback 无文本过滤
                    gateway.dailyClick(d.readBtnSelector, null, 0, false)
                }
                val readReady = waitForUrlContains(st, d.contentRoute, config.stepTimeoutMs.coerceAtLeast(6000))
                if (readReady) {
                    pause(800)
                    readDone++
                } else {
                    safeLog(st, LogLevel.WARN, "DAILY_TASKS", "阅读页未打开：$comicId")
                }
            }
            st.shelfCount = shelfDone
            st.likeCount = likeDone
            st.readCount = readDone
            onCounts(shelfDone, likeDone, readDone)

            // 回到首页准备下一本（内容页/详情页均用 switchTab 回首页）
            navigateHome(st, config)
            processed++
        }
        safeLog(
            st, LogLevel.INFO, "DAILY_TASKS",
            "漫画动作结束：实际处理 $processed 本，确认 收藏=$shelfDone 点赞=$likeDone 阅读=$readDone",
        )
        st.shelfCount = shelfDone
        st.likeCount = likeDone
        st.readCount = readDone
        onCounts(shelfDone, likeDone, readDone)
        val missing = buildList {
            if (shelfDone < targetShelf) add("收藏 $shelfDone/$targetShelf")
            if (likeDone < targetLike) add("点赞 $likeDone/$targetLike")
            if (readDone < targetRead) add("阅读 $readDone/$targetRead")
        }
        if (missing.isNotEmpty()) {
            val reason = if (processed < needBooks) "NO_CANDIDATE：候选不足" else "TARGET_NOT_MET"
            fail(st, "TASKS", "$reason（${missing.joinToString("，")}）")
        }
    }

    private suspend fun clickAndConfirm(
        st: State,
        selector: String,
        text: String?,
        config: AppConfig,
        confirm: suspend () -> Boolean,
    ): Boolean {
        val click = gateway.dailyClick(selector, text, 0, false)
        if (!click.ok || click.clicked <= 0) {
            if (text != null) {
                val retry = gateway.dailyClick(selector, null, 0, false)
                if (!retry.ok || retry.clicked <= 0) return false
            } else return false
        }
        val deadline = time.now() + config.stepTimeoutMs.coerceAtLeast(3000)
        while (true) {
            if (confirm()) return true
            if (time.now() >= deadline) return false
            pause(300)
        }
    }

    private suspend fun navigateHome(st: State, config: AppConfig) {
        val d = st.rules.daily
        if (gateway.dailyNavigate(d.homeRoute, switchTab = true)) {
            waitForSelector(st, d.cardSelector, config.stepTimeoutMs.coerceAtLeast(4000), optional = true)
        }
        pause(350)
    }

    // ---------------- 领奖 ----------------

    private suspend fun claimRewards(
        st: State,
        config: AppConfig,
        tasksBefore: List<TaskItem>,
        onStep: suspend (String) -> Unit,
    ) {
        val d = st.rules.daily
        if (!gateway.dailyNavigate(d.taskRoute, switchTab = false)) {
            fail(st, "CLAIM", "无法进入任务中心领取奖励")
        }
        waitForSelector(st, d.taskRowSelector, config.stepTimeoutMs.coerceAtLeast(6000))
        pause(600)
        var clicks = 0
        while (clicks < 12) {
            val btn = gateway.dailyQuery(d.rewardBtnSelector, null, 0)
            if (!btn.ok || !btn.found) break
            val r = gateway.dailyClick(d.rewardBtnSelector, null, 0, false)
            if (!r.ok || r.clicked <= 0) break
            clicks++
            pause(900)
        }
        val after = runCatching { fetchTaskList(st, config) }.getOrNull()
        if (after == null) {
            fail(st, "CLAIM", "领奖后复查 getTaskList 失败")
        }
        val byNo = after.associateBy { it.taskNo }
        val required = listOf(d.taskNoRead, d.taskNoLike, d.taskNoShelf).filter { no ->
            when (no) {
                d.taskNoRead -> st.targets.read > 0
                d.taskNoLike -> st.targets.like > 0
                d.taskNoShelf -> st.targets.shelf > 0
                else -> false
            }
        }
        val notClaimed = required.filter { byNo[it]?.ext != true }
        if (notClaimed.isNotEmpty()) {
            fail(st, "CLAIM", "CLAIM_FAILED：任务 ${notClaimed.joinToString(",")} 未确认领取")
        }
        st.claimDone = true
        safeLog(st, LogLevel.INFO, "DAILY_CLAIM", "领奖完成：点击 $clicks 次，复查任务 ${required.joinToString(",")} 均为已领取")
    }

    // ---------------- 书架清理 ----------------

    private suspend fun cleanupShelf(st: State, config: AppConfig, onStep: suspend (String) -> Unit) {
        val d = st.rules.daily
        // 先检查服务端书架；已为空且本地无待清理时可跳过编辑
        val beforeFav = readFavDataFromApi(st, config)
        val localFav = readStringArray(st, d.localFavKey)
        if (localFav.isEmpty() && (beforeFav == null || beforeFav.isEmpty())) {
            st.cleanupDone = true
            safeLog(st, LogLevel.INFO, "DAILY_CLEANUP", "书架已为空，无需清理")
            return
        }
        if (!gateway.dailyNavigate(d.myRoute, switchTab = false)) {
            fail(st, "CLEANUP", "无法进入我的书架（${d.myRoute}）")
        }
        pause(900)
        if (localFav.isNotEmpty()) {
            // v1.1.3：真实书架页「编辑」是 .m-c-menu 容器内右侧的 .m-c-m-r（文本恰为“编辑”），
            // 容器本身不绑定点击；不能再点 .m-c-menu 或假设有 <span>。
            val edit = gateway.dailyClick(d.shelfMenuSelector, "编辑", 0, false)
            var closeShown = waitForSelector(st, d.shelfDeleteSelector, 2200, optional = true)
            if (!closeShown) {
                // 兼容自定义规则只写到菜单容器：退化为无文本点击一次
                gateway.dailyClick(d.shelfMenuSelector, null, 0, false)
                closeShown = waitForSelector(st, d.shelfDeleteSelector, 2000, optional = true)
            }
            if (!closeShown) {
                safeLog(
                    st, LogLevel.WARN, "DAILY_CLEANUP",
                    "点击「编辑」后未出现删除小叉（selector=${d.shelfMenuSelector} ok=${edit.ok} clicked=${edit.clicked} text=${edit.text}）：${snapshotDiag(st)}",
                )
            }
            var deleted = 0
            val maxDelete = localFav.size + 3
            while (deleted < maxDelete) {
                val del = gateway.dailyClick(d.shelfDeleteSelector, null, 0, all = false)
                if (!del.ok || del.clicked <= 0) break
                deleted++
                pause(450)
            }
            safeLog(
                st,
                if (deleted > 0) LogLevel.INFO else LogLevel.WARN,
                "DAILY_CLEANUP",
                "书架编辑删除：逐项点击 $deleted 次（本地删除前 ${localFav.size} 本）",
            )
            pause(500)
            // 可选完成编辑：真实站点编辑态有“清空/完成”两个 .edit-btn，必须按文本点“完成”，不能点空或点清空
            gateway.dailyClick(d.shelfDoneSelector, "完成", 0, false)
            // 必须用 uni.navigateTo 离开书架页，触发站点 onHide 同步
            val leaveId = localFav.firstOrNull() ?: "c1"
            if (!gateway.dailyNavigate("${d.infoRoute}?id=$leaveId", switchTab = false)) {
                fail(st, "CLEANUP", "无法通过 uni.navigateTo 离开书架页以触发 onHide 同步")
            }
            pause(1000)
        }
        var serverFav = readFavDataFromApi(st, config)
        if (serverFav == null || serverFav.isNotEmpty()) {
            // 兜底：页面上下文 API 直接清空服务端书架
            val api = callApi(st, d.apiUpdateFav, mapOf("userId" to st.userId, "msg" to "[]"))
            safeLog(
                st,
                if (api.ok) LogLevel.WARN else LogLevel.ERROR,
                "DAILY_CLEANUP",
                "onHide 后服务端书架未空（${serverFav?.size ?: -1}），调用 ${d.apiUpdateFav} 兜底：ok=${api.ok} err=${api.error}",
            )
            pause(700)
            serverFav = readFavDataFromApi(st, config)
        }
        val localAfter = readStringArray(st, d.localFavKey)
        if (serverFav != null && serverFav.isEmpty() && localAfter.isEmpty()) {
            st.cleanupDone = true
            safeLog(st, LogLevel.INFO, "DAILY_CLEANUP", "书架清理完成：本地与服务端 favData 均为空")
        } else {
            st.cleanupDone = false
            val msg = "CLEANUP_FAILED：local=${localAfter.size} server=${serverFav?.size ?: -1}"
            safeLog(st, LogLevel.ERROR, "DAILY_CLEANUP", msg)
            throw DailyFailure("CLEANUP", msg)
        }
    }

    private suspend fun readFavDataFromApi(st: State, config: AppConfig): List<String>? {
        val d = st.rules.daily
        val api = callApi(st, d.apiUserInfo, mapOf("userId" to st.userId))
        if (!api.ok) return null
        val el = parseJson(api.raw) ?: return null
        val favEl = findElementByKey(el, "favData") ?: return null
        return when (favEl) {
            is JsonArray -> favEl.mapNotNull { it.jsonPrimitive.contentOrNull }
            is JsonPrimitive -> {
                val s = favEl.contentOrNull?.trim().orEmpty()
                if (s.isEmpty()) return null
                val parsed = runCatching { json.parseToJsonElement(s) }.getOrNull()
                if (parsed is JsonArray) parsed.mapNotNull { it.jsonPrimitive.contentOrNull } else null
            }
            else -> null
        }
    }

    // ---------------- 退出 ----------------

    private suspend fun logout(st: State, auth: AuthFlow, config: AppConfig, onStep: suspend (String) -> Unit) {
        val d = st.rules.daily
        // v1.1.2：每日退出固定从底部 tab 用户中心 /pages/user/index 走页面级「退出登录」，
        // 不调用通用 logoutOrSwitch()，不进入系统设置、绝不点「更换帐号」。
        val nav = gateway.dailyNavigate(d.userRoute, switchTab = true)
        pause(900)
        safeLog(
            st,
            if (nav) LogLevel.INFO else LogLevel.ERROR,
            "DAILY_LOGOUT",
            "每日退出：switchTab 用户中心 ${d.userRoute}（ok=$nav）：${snapshotDiag(st)}",
        )
        if (!nav) {
            st.logoutDone = false
            safeLog(
                st, LogLevel.ERROR, "DAILY_LOGOUT",
                "LOGOUT_FAILED：无法切换到用户中心（${d.userRoute}），未尝试系统设置/更换帐号｜${snapshotDiag(st)}",
            )
            return
        }
        val ok = try {
            auth.logoutForClaim(config.stepTimeoutMs.coerceAtLeast(8000) * 2)
        } catch (e: AuthException) {
            safeLog(st, LogLevel.WARN, "DAILY_LOGOUT", "退出登录未确认：${e.message}｜${snapshotDiag(st)}")
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            safeLog(st, LogLevel.WARN, "DAILY_LOGOUT", "退出登录异常：${e.message}｜${snapshotDiag(st)}")
            false
        }
        st.logoutDone = ok
        if (!ok) {
            safeLog(
                st, LogLevel.ERROR, "DAILY_LOGOUT",
                "LOGOUT_FAILED：用户中心退出登录未确认（不点更换帐号；槽位 Profile 仍会由调度清理）｜${snapshotDiag(st)}",
            )
        } else {
            safeLog(st, LogLevel.INFO, "DAILY_LOGOUT", "退出登录已确认（不删 isGuest）")
        }
    }

    // ---------------- 桥/存储/JSON 辅助 ----------------

    private suspend fun readLocal(st: State, keys: List<String>): Map<String, String?> {
        val res = gateway.dailyReadStorage("local", keys)
        if (!res.ok) return emptyMap()
        return parseStringMap(res.json)
    }

    private suspend fun readUserInfo(st: State): JsonElement? {
        val raw = readLocal(st, listOf(st.rules.daily.localUserInfoKey))[st.rules.daily.localUserInfoKey] ?: return null
        return unwrapStorage(raw)
    }

    private suspend fun readStringArray(st: State, key: String): List<String> {
        val raw = readLocal(st, listOf(key))[key] ?: return emptyList()
        val el = unwrapStorage(raw) ?: return emptyList()
        return if (el is JsonArray) el.mapNotNull { it.jsonPrimitive.contentOrNull } else emptyList()
    }

    private fun unwrapStorage(raw: String): JsonElement? {
        val el = parseJson(raw) ?: return null
        if (el is JsonObject && "data" in el && "type" in el) return el["data"]
        return el
    }

    private fun parseStringMap(raw: String): Map<String, String?> = try {
        val obj = json.parseToJsonElement(raw).jsonObject
        obj.mapValues { (_, v) ->
            if (v is JsonNull) null else v.jsonPrimitive.contentOrNull
        }
    } catch (_: Throwable) {
        emptyMap()
    }

    private fun parseJson(raw: String): JsonElement? = try {
        val t = raw.trim()
        if (t.isEmpty() || t == "null" || t == "undefined") null else json.parseToJsonElement(t)
    } catch (_: Throwable) {
        null
    }

    private suspend fun callApi(st: State, endpoint: String, data: Map<String, String>): DailyApiResult {
        val d = st.rules.daily
        val allowed = setOf(d.apiUserInfo, d.apiTaskList, d.apiCheckSign, d.apiUpdateFav)
        if (endpoint !in allowed) return DailyApiResult(ok = false, error = "ENDPOINT_NOT_ALLOWED")
        val obj = JsonObject(data.mapValues { (_, v) -> JsonPrimitive(v) })
        return gateway.dailyCallApi(endpoint, obj.toString())
    }

    private fun findBoolByKey(el: JsonElement, key: String): Boolean? {
        val f = findElementByKey(el, key) ?: return null
        return when (f) {
            is JsonPrimitive -> f.booleanOrNull ?: (f.contentOrNull == "1") || (f.contentOrNull == "true")
            else -> null
        }
    }

    private fun findElementByKey(el: JsonElement, key: String): JsonElement? {
        return when (el) {
            is JsonObject -> {
                el[key]?.let { return it }
                for ((k, v) in el) {
                    if (k == key) return v
                    val found = findElementByKey(v, key)
                    if (found != null && found !is JsonNull) return found
                }
                null
            }
            is JsonArray -> {
                for (v in el) {
                    val found = findElementByKey(v, key)
                    if (found != null && found !is JsonNull) return found
                }
                null
            }
            else -> null
        }
    }

    private fun findObjectsWithKey(el: JsonElement, key: String): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> {
                    if (e.containsKey(key)) out += e
                    e.values.forEach { walk(it) }
                }
                is JsonArray -> e.forEach { walk(it) }
                else -> {}
            }
        }
        walk(el)
        return out
    }

    private fun extractUserId(el: JsonElement): String {
        val keys = listOf("userId", "id", "uid")
        for (k in keys) {
            val v = findElementByKey(el, k)
            if (v is JsonPrimitive && !v.contentOrNull.isNullOrBlank()) return v.contentOrNull!!
        }
        return ""
    }

    private suspend fun waitForSelector(
        st: State,
        selector: String,
        timeoutMs: Long,
        optional: Boolean = false,
    ): Boolean {
        val deadline = time.now() + timeoutMs.coerceAtLeast(800)
        while (true) {
            val q = gateway.dailyQuery(selector, null, 0)
            if (q.ok && q.found) return true
            if (time.now() >= deadline) {
                if (optional) return false
                fail(st, st.step, "WAIT_SELECTOR_TIMEOUT：未出现 $selector")
            }
            pause(300)
        }
    }

    private suspend fun waitForUrlContains(st: State, fragment: String, timeoutMs: Long): Boolean {
        val deadline = time.now() + timeoutMs.coerceAtLeast(800)
        while (true) {
            val q = gateway.dailyQuery("body", null, 0)
            if (q.url.contains(fragment)) return true
            if (time.now() >= deadline) return false
            pause(250)
        }
    }

    /** 等待当前页出现密码输入框（独立登录页就绪判据） */
    private suspend fun waitForLoginForm(timeoutMs: Long): Boolean {
        val deadline = time.now() + timeoutMs.coerceAtLeast(1200)
        while (true) {
            val snap = try {
                gateway.snapshot()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            }
            if (snap != null && AuthRecognizer.hasPasswordForm(snap)) return true
            if (time.now() >= deadline) return false
            pause(300)
        }
    }

    /** 失败诊断：当前 URL、页面标题/文本、当前软件版本 */
    private suspend fun snapshotDiag(st: State): String {
        val snap = try {
            gateway.snapshot()
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
        val ver = if (appVersion.isBlank()) "" else " app=$appVersion"
        if (snap == null) return "url=未读取 page=未读取 text=未读取$ver"
        val text = snap.pageText.replace(Regex("\\s+"), " ").trim().take(180)
        return "url=${snap.finalUrl} page=${snap.title.ifBlank { "-" }} text=$text$ver"
    }

    private fun mask(s: String): String = when {
        s.length <= 2 -> "*".repeat(s.length)
        else -> s.take(2) + "*".repeat((s.length - 2).coerceAtMost(6))
    }
}