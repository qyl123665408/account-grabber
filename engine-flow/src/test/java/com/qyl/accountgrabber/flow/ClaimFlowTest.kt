package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.AccountInfo
import com.qyl.accountgrabber.model.AccountRepository
import com.qyl.accountgrabber.model.AccountStatus
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.ClaimFlowModes
import com.qyl.accountgrabber.model.DialogAutoConfirm
import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.GroupInfo
import com.qyl.accountgrabber.model.LoadResult
import com.qyl.accountgrabber.model.LogEntry
import com.qyl.accountgrabber.model.LogLevel
import com.qyl.accountgrabber.model.LogRepository
import com.qyl.accountgrabber.model.ManualAddAccountResult
import com.qyl.accountgrabber.model.OcrMode
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageRect
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.SaveSuccessResult
import com.qyl.accountgrabber.model.StorageCleanupResult
import com.qyl.accountgrabber.model.TapResult
import com.qyl.accountgrabber.model.TaskRecord
import com.qyl.accountgrabber.model.TaskState
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.model.WaitResult
import com.qyl.accountgrabber.model.WorkerCapabilities
import com.qyl.accountgrabber.recognition.OcrPort
import com.qyl.accountgrabber.recognition.OcrToken
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** V1.02 自动登录弹窗主流程单测（假网关 + 假仓储，覆盖成功/失败分支/OCR 兜底/残留登录态） */
class ClaimFlowTest {

    private class FakeTime(var t: Long = 1000L) : TimeSource {
        override fun now(): Long = t
    }

    private class FakeGateway(initial: PageSnapshot) : PageGateway {
        var snapshot: PageSnapshot = initial
        /** 可选动态快照（延迟弹窗/我的页首帧抖动等时序用例） */
        var snapshotProvider: (() -> PageSnapshot)? = null
        var loadOk = true
        val loaded = mutableListOf<String>()
        val tapped = mutableListOf<Int>()
        val typed = mutableListOf<Pair<Int, String>>()
        val tapAtCalls = mutableListOf<Triple<Float, Float, Float>>()
        val dialogModes = mutableListOf<String>()
        val softCalls = mutableListOf<String>()
        val storageCleanups = mutableListOf<Pair<List<String>, List<String>>>()
        var storageCleanupResult: StorageCleanupResult? = null
        var snapshotAtStorageCleanup: PageSnapshot? = null
        var scrollResult = true
        var backResult = true
        var screenshotResult: String? = null
        var onLoad: () -> Unit = {}
        var onTap: (Int) -> Unit = {}
        var onTapAt: (Float, Float, Float) -> Unit = { _, _, _ -> }
        var onScroll: () -> Unit = {}
        var onBack: () -> Unit = {}

        override suspend fun ping(): WorkerCapabilities = WorkerCapabilities()
        override suspend fun load(url: String, timeoutMs: Long): LoadResult {
            loaded += url
            onLoad()
            return LoadResult(ok = loadOk, finalUrl = url, error = if (loadOk) null else "load failed")
        }
        override suspend fun snapshot(): PageSnapshot = snapshotProvider?.invoke() ?: snapshot
        override suspend fun waitForText(keywords: List<String>, timeoutMs: Long): WaitResult = WaitResult(matched = false)
        override suspend fun tapNode(nodeId: Int, fallbackClick: Boolean): TapResult {
            if (!fallbackClick) {
                tapped += nodeId
                onTap(nodeId)
            }
            return TapResult(ok = true, method = "touch")
        }
        override suspend fun typeInto(nodeId: Int, value: String): Boolean {
            typed += nodeId to value
            return true
        }
        override suspend fun screenshot(): String? = screenshotResult
        override suspend fun clearSession(): Boolean {
            softCalls += "clearSession"
            return true
        }
        override suspend fun scrollToBottom(): Boolean {
            softCalls += "scrollToBottom"
            if (!scrollResult) return false
            onScroll()
            return true
        }
        override suspend fun goBack(): Boolean {
            softCalls += "goBack"
            if (!backResult) return false
            onBack()
            return true
        }
        override suspend fun setDialogAutoConfirm(mode: String): Boolean {
            dialogModes += mode
            return true
        }
        override suspend fun tapAt(x: Float, y: Float, viewportWidth: Float): Boolean {
            tapAtCalls += Triple(x, y, viewportWidth)
            onTapAt(x, y, viewportWidth)
            return true
        }
        override suspend fun clearStorageKeys(
            localStorageKeys: List<String>,
            sessionStorageKeys: List<String>,
        ): StorageCleanupResult {
            snapshotAtStorageCleanup = snapshot
            storageCleanups += localStorageKeys to sessionStorageKeys
            return storageCleanupResult ?: StorageCleanupResult(ok = true)
        }
    }

    private data class SuccessSave(
        val groupId: Long, val username: String, val password: String, val initPassword: String?,
        val attemptId: String?,
    )

    private data class FailedSave(
        val username: String, val password: String?, val initPassword: String?, val failureStep: String,
        val lastError: String?,
    )

    private class FakeAccountRepo : AccountRepository {
        val success = mutableListOf<SuccessSave>()
        val failed = mutableListOf<FailedSave>()
        /** 模拟改密成功后的落库瞬时失败次数（V1.012 重试测试） */
        var failSuccessTimes = 0
        override suspend fun saveSuccess(
            groupId: Long, username: String, password: String, initPassword: String?, createdAt: Long,
            sourceTaskId: Long?, sourceSlot: Int?, attemptId: String?,
        ): SaveSuccessResult {
            if (failSuccessTimes > 0) {
                failSuccessTimes -= 1
                throw IllegalStateException("模拟数据库写入失败")
            }
            success += SuccessSave(groupId, username, password, initPassword, attemptId)
            return SaveSuccessResult(accountId = success.size.toLong(), groupCompleted = false, groupSuccessCount = success.size)
        }
        override suspend fun saveFailed(
            groupId: Long, username: String, password: String?, initPassword: String?, failureStep: String,
            lastError: String?, createdAt: Long, sourceTaskId: Long?, sourceSlot: Int?, attemptId: String?,
            evidenceLogId: Long?,
        ): Long {
            failed += FailedSave(username, password, initPassword, failureStep, lastError)
            return failed.size.toLong()
        }
        override suspend fun updateFailedEvidence(accountId: Long, evidenceLogId: Long) {}
        override suspend fun listAccounts(
            groupId: Long?, status: AccountStatus?, query: String?, limit: Int, offset: Int,
        ): List<AccountInfo> = emptyList()
        override suspend fun countAccounts(groupId: Long?, status: AccountStatus?): Int = 0
        override suspend fun listForExport(groupIds: List<Long>?): List<AccountInfo> = emptyList()
        override suspend fun insertManualAccount(
            groupId: Long, username: String, password: String, createdAt: Long,
        ): ManualAddAccountResult = ManualAddAccountResult.Rejected("测试假实现不支持手动添加")
        override suspend fun deleteAccount(accountId: Long): Boolean = false
    }

    private class FakeLogRepo : LogRepository {
        val entries = mutableListOf<LogEntry>()
        var onInsert: (LogEntry) -> Unit = {}
        override suspend fun insert(entry: LogEntry): Long {
            val withId = entry.copy(id = entries.size + 1L)
            onInsert(withId)
            entries += withId
            return entries.size.toLong()
        }
        override suspend fun update(entry: LogEntry) {}
        override suspend fun listRecent(limit: Int, groupId: Long?, taskId: Long?, level: LogLevel?): List<LogEntry> = entries
        override suspend fun get(id: Long): LogEntry? = entries.firstOrNull { it.id == id }
    }

    private class FakeOcr(
        var text: String? = null,
        var tokens: List<OcrToken> = emptyList(),
    ) : OcrPort {
        override suspend fun recognizeText(imagePath: String): String? = text
        override suspend fun recognizeTokens(imagePath: String): List<OcrToken> = tokens
    }

    private class Harness(
        initial: PageSnapshot,
        private val config: AppConfig = testConfig(),
        ocr: OcrPort? = null,
        rules: Rules = Rules(),
    ) {
        private val defaultRules: Rules = rules
        val time = FakeTime()
        val gateway = FakeGateway(initial)
        val repo = FakeAccountRepo()
        val logs = FakeLogRepo()
        val trace = TraceRecorder(
            logRepo = logs,
            evidence = { _, _, _, _, _ -> EvidenceFiles() },
            time = time,
        )
        val flow = ClaimFlow(
            gateway = gateway,
            accountRepo = repo,
            trace = trace,
            ocr = ocr,
            time = time,
            pause = { time.t += it },
        )
        val failLogs = mutableListOf<LogEntry>()

        fun run(
            cfg: AppConfig = config,
            rules: Rules = defaultRules,
        ): ClaimOutcome {
            val ctx = ClaimContext(
                group = GroupInfo(id = 1, name = "测试组", groupPassword = "Groups1234", sizeLimit = 10),
                task = TaskRecord(id = 7, slotIndex = 0),
                slot = 0,
                attemptId = "att-001",
                config = cfg,
                rules = rules,
                versionName = "1.0.9",
                versionCode = 10,
            )
            return runBlocking { flow.run(ctx) }
        }
    }

    companion object {
        private fun testConfig(
            mode: String = ClaimFlowModes.AUTO_LOGIN_POPUP,
            ocrMode: OcrMode = OcrMode.AUTO,
            retryCount: Int = 0,
            popupTimeoutMs: Long = 2000,
            closeTimeoutMs: Long = 800,
            stepTimeoutMs: Long = 3000,
            allowFormFallback: Boolean = false,
            closeOcrFallback: Boolean = true,
        ) = AppConfig(
            baseUrl = "http://127.0.0.1:8080/mock/",
            retryCount = retryCount,
            ocrMode = ocrMode,
            pageLoadTimeoutMs = 3000,
            waitAfterLoadMs = 1000,
            stepTimeoutMs = stepTimeoutMs,
            keepInitPassword = true,
            claimFlowMode = mode,
            claimPopupTimeoutMs = popupTimeoutMs,
            claimPopupCloseTimeoutMs = closeTimeoutMs,
            claimPopupCloseOcrFallback = closeOcrFallback,
            claimAllowLoginFormFallback = allowFormFallback,
            claimNormalizeBeforeLogout = true,
        )

        private fun node(
            id: Int,
            text: String = "",
            label: String = "",
            tag: String = "div",
            type: String = "",
            role: String = "",
            className: String = "",
            x: Float = 0f,
            y: Float = 0f,
            w: Float = 800f,
            h: Float = 44f,
            inViewport: Boolean = true,
            inDialog: Boolean = false,
            clickable: Boolean = false,
            editable: Boolean = false,
            inBar: Boolean = false,
            obscured: Boolean = false,
            inputValue: String = "",
        ): PageNode = PageNode(
            id = id, text = text, label = label, tag = tag, type = type, role = role, className = className,
            inDialog = inDialog, clickable = clickable, inBar = inBar, rect = PageRect(x, y, w, h),
            visible = true, enabled = true, editable = editable, inputValue = inputValue,
            inViewport = inViewport, obscured = obscured,
        )

        private fun snap(
            nodes: List<PageNode>,
            pageText: String,
            url: String = "http://mock.local/mock/",
            title: String = "",
        ) = PageSnapshot(
            pageText = pageText, nodes = nodes, finalUrl = url, title = title,
            viewportWidth = 1080f, viewportHeight = 1920f,
        )

        /** V1.013：真实站点退出后出现的无账号公告框（只有备用网址/邮箱/客服，含【账号】关键词） */
        private fun announcementSnap(): PageSnapshot = snap(
            listOf(
                node(301, text = "歪歪漫画", inDialog = true, x = 160f, y = 540f, w = 760f, h = 40f),
                node(302, text = "备用网址：yymh1627.com", inDialog = true, x = 160f, y = 600f, w = 760f, h = 36f),
                node(303, text = "永久邮箱：service@example.com", inDialog = true, x = 160f, y = 650f, w = 760f, h = 36f),
                node(304, text = "在线客服：请点击右下方【账号】-【在线客服】", inDialog = true, x = 160f, y = 700f, w = 760f, h = 36f),
                node(305, text = "我已截图", tag = "button", clickable = true, inDialog = true, x = 180f, y = 780f, w = 700f, h = 52f),
                node(306, text = "", tag = "span", role = "button", className = "popup-close", clickable = true, inDialog = true, x = 880f, y = 515f, w = 40f, h = 40f),
            ),
            "漫画 热门漫画 备用网址 永久邮箱 在线客服 请点击右下方【账号】-【在线客服】 请登录 密码：请登录 我已截图",
            "http://mock.local/mock/popup/guest",
            title = "漫画",
        )

        private fun popupSnap(
            account: String? = "QMJU872",
            pwd: String? = "809954",
            closeMode: String = "icon",
        ): PageSnapshot {
            val nodes = mutableListOf(
                node(1, text = "您已成功注册！", inDialog = true, x = 160f, y = 540f, w = 760f, h = 40f),
                node(2, text = "账号：", inDialog = true, x = 160f, y = 600f, w = 120f),
            )
            if (account != null) nodes += node(3, text = account, inDialog = true, x = 320f, y = 600f, w = 240f)
            nodes += node(4, text = "密码：", inDialog = true, x = 160f, y = 650f, w = 120f)
            if (pwd != null) nodes += node(5, text = pwd, inDialog = true, x = 320f, y = 650f, w = 240f)
            nodes += node(6, text = "请截图保存，防止账号丢失！", inDialog = true, x = 160f, y = 710f, w = 760f, h = 36f)
            nodes += node(7, text = "我已截图", tag = "button", className = "reg-btn", clickable = true, inDialog = true, x = 180f, y = 780f, w = 700f, h = 52f)
            if (closeMode == "icon") {
                nodes += node(10, text = "", tag = "span", role = "button", className = "popup-close", clickable = true, inDialog = true, x = 880f, y = 515f, w = 40f, h = 40f)
                nodes += node(11, text = "", tag = "svg", inDialog = true, x = 891f, y = 526f, w = 18f, h = 18f)
            } else if (closeMode == "aria") {
                nodes += node(10, text = "", label = "关闭", tag = "button", clickable = true, inDialog = true, x = 880f, y = 515f, w = 40f, h = 40f)
            }
            val pwdText = pwd ?: ""
            val accText = account ?: ""
            val pageText = "您已成功注册！ 账号： $accText 密码： $pwdText 请截图保存，防止账号丢失！ 我已截图"
            return snap(nodes, pageText, "http://mock.local/mock/")
        }

        /** 关闭弹窗后真实落点：漫画首页，只有底部首页/我的导航，没有任何登录后标志 */
        private fun comicHomeSnap(): PageSnapshot = snap(
            listOf(
                node(200, text = "首页", tag = "a", clickable = true, x = 0f, y = 1860f, w = 540f, h = 56f, inBar = true),
                node(201, text = "我的", tag = "a", clickable = true, x = 540f, y = 1860f, w = 540f, h = 56f, inBar = true),
            ),
            "漫画 热门漫画 最近更新 首页 我的",
            "http://mock.local/index/index",
            title = "漫画",
        )

        private fun myTopSnap(): PageSnapshot = snap(
            listOf(
                node(100, text = "QMJU872", x = 40f, y = 120f),
                node(1001, text = "密码：******", x = 40f, y = 180f),
                node(101, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
                node(102, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 2300f, w = 920f, h = 52f, inViewport = false),
                node(103, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            "QMJU872 密码：****** 任务中心 系统设置 加入代理 退出登录 首页 我的",
            "http://mock.local/mock/popup/me",
            title = "我的",
        )

        private fun myScrolledSnap(): PageSnapshot = snap(
            listOf(
                node(100, text = "QMJU872", x = 40f, y = 40f),
                node(1001, text = "密码：******", x = 40f, y = 90f),
                node(101, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 200f, w = 1080f, h = 56f),
                node(104, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f),
                node(103, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            "QMJU872 密码：****** 任务中心 系统设置 加入代理 退出登录 首页 我的",
            "http://mock.local/mock/popup/me",
            title = "我的",
        )

        private fun settingsSnap(): PageSnapshot = snap(
            listOf(
                node(30, text = "密码修改 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 120f, w = 1080f, h = 56f),
                node(31, text = "更换帐号 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 200f, w = 1080f, h = 56f),
                node(32, text = "找回帐号 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 280f, w = 1080f, h = 56f),
            ),
            "系统设置 密码修改 绑定手机 更换帐号 找回帐号",
            "http://mock.local/mock/settings",
        )

        private fun changeSnap(toast: Boolean = false): PageSnapshot {
            val nodes = mutableListOf(
                node(50, tag = "input", type = "text", editable = true, label = "账号", inputValue = "QMJU872", x = 80f, y = 220f, w = 900f, h = 52f),
                node(51, tag = "input", type = "password", editable = true, x = 80f, y = 420f, w = 900f, h = 52f),
                node(52, tag = "input", type = "password", editable = true, x = 80f, y = 480f, w = 900f, h = 52f),
                node(60, text = "确认修改", tag = "button", clickable = true, x = 80f, y = 620f, w = 900f, h = 52f),
            )
            if (toast) nodes += node(61, text = "修改成功", className = "toast", x = 420f, y = 900f, w = 240f, h = 60f)
            val text = "修改账户密码 账号 QMJU872 首次修改将使用本机保存的原密码 确认修改" + if (toast) " 修改成功" else ""
            return snap(nodes, text, "http://mock.local/mock/change")
        }

        private fun loggedOutSnap(): PageSnapshot = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(81, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
                node(82, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            "请登录 密码：请登录 任务中心 系统设置 首页 我的",
            "http://mock.local/mock/popup/loggedout",
            title = "我的",
        )

        private fun loginPageSnap(): PageSnapshot = snap(
            listOf(
                node(1, tag = "input", type = "text", editable = true, label = "请输入帐号 / 手机号", x = 80f, y = 400f, w = 900f, h = 52f),
                node(2, tag = "input", type = "password", editable = true, label = "请输入密码", x = 80f, y = 480f, w = 900f, h = 52f),
                node(3, text = "登录", tag = "button", clickable = true, x = 80f, y = 600f, w = 900f, h = 52f),
            ),
            "登录 请输入帐号 / 手机号 请输入密码 切换为手机登录 没有帐号？注册帐号",
            "http://mock.local/mock/",
        )

        /**
         * 把网关接到 popup 变体页面流转：
         * 关闭弹窗 → 漫画首页（无登录标志）→ 点底部「我的」→ 我的页 → 系统设置 → 密码修改 → 提交成功 → 退出
         */
        private fun wirePopupSite(
            h: Harness,
            afterClose: () -> PageSnapshot = { comicHomeSnap() },
            onMineTab: () -> PageSnapshot = { myTopSnap() },
        ) {
            val gw = h.gateway
            var page = "popup"
            gw.snapshot = popupSnap()
            gw.onLoad = {
                gw.snapshot = popupSnap()
                page = "popup"
            }
            gw.onTap = { id ->
                when (id) {
                    10 -> { gw.snapshot = afterClose(); page = "afterClose" }
                    201 -> {
                        if (page == "afterClose") {
                            gw.snapshot = onMineTab()
                            page = if (gw.snapshot.nodes.any { it.text.contains("请登录") }) "loggedOut" else "meTop"
                        }
                    }
                    101 -> { gw.snapshot = settingsSnap(); page = "settings" }
                    30 -> { gw.snapshot = changeSnap(false); page = "change" }
                    60 -> { gw.snapshot = changeSnap(true); page = "changeToast" }
                    104 -> { gw.snapshot = loggedOutSnap(); page = "loggedOut" }
                }
            }
            gw.onScroll = {
                if (page == "meTop") {
                    gw.snapshot = myScrolledSnap()
                    page = "meScrolled"
                }
            }
            gw.onBack = {
                when (page) {
                    "change", "changeToast" -> { gw.snapshot = settingsSnap(); page = "settings" }
                    "settings" -> { gw.snapshot = myTopSnap(); page = "meTop" }
                }
            }
        }
    }

    // ---------------- V1.1.1 OCR 兜底不覆盖完整 OCR 账号 ----------------

    @Test
    fun `popup OCR fallback adopts complete OCR pair instead of wrong DOM account`() {
        val ocrText = "您已成功注册！\n账号：QMJU872\n密码：809954\n请截图保存，防止账号丢失！"
        val h = Harness(loginPageSnap(), ocr = FakeOcr(text = ocrText))
        wirePopupSite(h)
        // 模拟真实 bug 现场：DOM 视觉错序/不完整，只提取到错误账号 809954，缺密码
        val broken = popupSnap(account = "809954", pwd = null)
        h.gateway.snapshot = broken
        h.gateway.onLoad = { h.gateway.snapshot = broken }
        h.gateway.screenshotResult = "mock-shot.png"
        val out = h.run()
        val diag = "type=${out.failureType} step=${out.failureStep} msg=${out.errorMessage}"
        assertEquals(diag, ClaimResult.SUCCESS, out.result)
        assertEquals("QMJU872", out.account)
        assertEquals("809954", out.initPassword)
        assertEquals(1, h.repo.success.size)
        assertEquals("QMJU872", h.repo.success.single().username)
        assertEquals("809954", h.repo.success.single().initPassword)
        assertTrue(
            "OCR 完整时应整对使用 OCR 结果并记录 WARN",
            h.logs.entries.any { it.level == LogLevel.WARN && it.step == "CLAIM_POPUP_EXTRACT" && it.message.contains("采用完整 OCR 账密对") },
        )
        assertTrue(h.logs.entries.any { it.step == "CLAIM_POPUP_EXTRACT" && it.message.contains("OCR 兜底成功") })
    }

    // ---------------- 成功主流程 ----------------

    @Test
    fun `popup flow extracts credentials closes by icon changes password then logs out page level`() {
        val h = Harness(loginPageSnap())
        wirePopupSite(h)
        var successAtLogoutStart = -1
        h.logs.onInsert = { e -> if (e.step == "CLAIM_LOGOUT") successAtLogoutStart = h.repo.success.size }
        val out = h.run()

        val diag = "type=${out.failureType} step=${out.failureStep} msg=${out.errorMessage}"
        assertEquals(diag, ClaimResult.SUCCESS, out.result)
        assertFalse("退出登录成功无需清槽位会话", out.needSessionReset)
        assertEquals("V1.012：改密成功应在退出登录步骤开始前已落库为成功账号", 1, successAtLogoutStart)
        assertEquals("QMJU872", out.account)
        assertEquals("809954", out.initPassword)
        assertEquals(1, h.repo.success.size)
        val saved = h.repo.success.single()
        assertEquals("QMJU872", saved.username)
        assertEquals("Groups1234", saved.password)
        assertEquals("809954", saved.initPassword)
        assertTrue("失败不应写 failed", h.repo.failed.isEmpty())

        // 只填两个无标签密码框（51 新密码、52 确认新密码），不碰只读账号框 50
        assertEquals(listOf(51 to "Groups1234", 52 to "Groups1234"), h.gateway.typed)
        assertFalse("不填写登录表单", h.gateway.typed.any { it.first == 1 || it.first == 2 || it.first == 50 })

        // 关闭弹窗只点右上角图标 10，不点“我已截图”7；退出不用“更换帐号”31
        assertTrue(h.gateway.tapped.contains(10))
        assertTrue("关闭弹窗回漫画首页后应点底部「我的」", h.gateway.tapped.contains(201))
        assertTrue(h.gateway.tapped.contains(101))
        assertTrue(h.gateway.tapped.contains(30))
        assertTrue(h.gateway.tapped.contains(60))
        assertTrue(h.gateway.tapped.contains(104))
        assertFalse("不能误点「我已截图」", h.gateway.tapped.contains(7))
        assertFalse("退出不能走「更换帐号」", h.gateway.tapped.contains(31))
        assertTrue("应回退子页到我的页", h.gateway.softCalls.count { it == "goBack" } >= 2)
        assertTrue("我的页应滚到底找退出登录", h.gateway.softCalls.contains("scrollToBottom"))
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), h.gateway.dialogModes)

        // 关键日志步骤齐全，且日志不能泄露密码明文
        val steps = h.logs.entries.map { it.step }.toSet()
        for (expected in listOf(
            "CLAIM_WAIT_POPUP", "CLAIM_POPUP_EXTRACT", "CLAIM_POPUP_CLOSE", "CLAIM_AUTO_LOGIN_CHECK",
            "CLAIM_OPEN_SETTINGS", "CLAIM_OPEN_CHANGE_PASSWORD", "CLAIM_CHANGE_PASSWORD", "CLAIM_LOGOUT", "SAVE_SUCCESS",
        )) {
            assertTrue("缺少日志步骤 $expected，实际=$steps", steps.contains(expected))
        }
        assertTrue("日志不应包含小组密码明文", h.logs.entries.none { it.message.contains("Groups1234") })
        val stepSeq = h.logs.entries.map { it.step }
        val closeAt = stepSeq.indexOf("CLAIM_POPUP_CLOSE")
        val mineAt = stepSeq.indexOf("CLAIM_OPEN_MINE")
        val checkAt = stepSeq.indexOf("CLAIM_AUTO_LOGIN_CHECK")
        val settingsAt = stepSeq.indexOf("CLAIM_OPEN_SETTINGS")
        assertTrue("日志顺序应为 关闭弹窗→我的→核对登录态→系统设置，实际=$stepSeq",
            closeAt in 0 until mineAt && mineAt < checkAt && checkAt < settingsAt)
    }

    @Test
    fun `popup close lands on comic home without login markers and does not report login error`() {
        val h = Harness(loginPageSnap())
        wirePopupSite(h)
        val out = h.run()
        assertEquals("关闭弹窗后首页无退出登录/系统设置不应报错：type=${out.failureType} msg=${out.errorMessage}",
            ClaimResult.SUCCESS, out.result)
        assertTrue("应继续点底部「我的」进入我的页", h.gateway.tapped.contains(201))
        assertTrue(h.logs.entries.none { it.message.contains("AUTO_LOGIN_NOT_DETECTED") })
        val stepSeq = h.logs.entries.map { it.step }
        assertTrue(stepSeq.indexOf("CLAIM_OPEN_MINE") in 0 until stepSeq.indexOf("CLAIM_AUTO_LOGIN_CHECK"))
        assertTrue(stepSeq.indexOf("CLAIM_AUTO_LOGIN_CHECK") < stepSeq.indexOf("CLAIM_OPEN_SETTINGS"))
    }

    @Test
    fun `popup close falls back to ocr token coordinate tapAt when no dom close icon`() {
        val h = Harness(
            loginPageSnap(),
            ocr = FakeOcr(
                tokens = listOf(
                    OcrToken("×", cx = 420f, cy = 1300f, imageWidth = 2560, imageHeight = 1600), // 左下角干扰项
                    OcrToken("x", cx = 1800f, cy = 420f, imageWidth = 2560, imageHeight = 1600),  // 弹窗右上角小叉
                    OcrToken("账号：", cx = 600f, cy = 700f, imageWidth = 2560, imageHeight = 1600),
                ),
            ),
        )
        // 弹窗没有任何 DOM 关闭候选（关闭图标未进快照/被遮挡），只能 OCR 坐标兜底
        val noClose = popupSnap().let { s ->
            s.copy(nodes = s.nodes.filter { it.id != 10 && it.id != 11 })
        }
        val gw = h.gateway
        var page = "popup"
        gw.screenshotResult = "mock-shot.png"
        gw.snapshot = noClose
        gw.onLoad = {
            gw.snapshot = if (page == "start") noClose else noClose
            page = "popup"
        }
        gw.onTapAt = { x, y, _ ->
            // 应点击右上角那个 x 换算后的 CSS 坐标；关闭后先落漫画首页，再点「我的」
            assertTrue("应选择右上角小叉而不是左下角 ×，实际 x=$x y=$y", x > 500f && y < 700f)
            gw.snapshot = comicHomeSnap()
            page = "afterClose"
        }
        gw.onTap = { id ->
            when (id) {
                201 -> { gw.snapshot = myTopSnap(); page = "meTop" }
                101 -> { gw.snapshot = settingsSnap(); page = "settings" }
                30 -> { gw.snapshot = changeSnap(false); page = "change" }
                60 -> { gw.snapshot = changeSnap(true); page = "changeToast" }
                104 -> { gw.snapshot = loggedOutSnap(); page = "loggedOut" }
            }
        }
        gw.onScroll = { if (page == "meTop") { gw.snapshot = myScrolledSnap(); page = "meScrolled" } }
        gw.onBack = {
            when (page) {
                "change", "changeToast" -> { gw.snapshot = settingsSnap(); page = "settings" }
                "settings" -> { gw.snapshot = myTopSnap(); page = "meTop" }
            }
        }
        val out = h.run()
        assertEquals(ClaimResult.SUCCESS, out.result)
        assertEquals(1, gw.tapAtCalls.size)
        val (x, y, vw) = gw.tapAtCalls.single()
        // 1800/2560*1080 = 759.375；420/1600*1920 = 504
        assertEquals(759.375f, x, 1.5f)
        assertEquals(504f, y, 1.5f)
        assertEquals(1080f, vw, 0.1f)
        assertTrue("没有 DOM 小叉时不应误点「我已截图」", !gw.tapped.contains(7))
        assertTrue(h.logs.entries.any { it.step == "CLAIM_POPUP_CLOSE" && it.message.contains("OCR 兜底") })
    }

    @Test
    fun `popup close uses aria label candidate when pixel icon has no text`() {
        val h = Harness(loginPageSnap())
        wirePopupSite(h)
        h.gateway.onLoad = {
            h.gateway.snapshot = popupSnap(closeMode = "aria")
        }
        h.gateway.snapshot = popupSnap(closeMode = "aria")
        val out = h.run()
        assertEquals(ClaimResult.SUCCESS, out.result)
        assertTrue(h.gateway.tapped.contains(10))
        assertFalse(h.gateway.tapped.contains(7))
    }

    // ---------------- V1.013：退出后存储清理 / 公告框不误判 ----------------

    @Test
    fun `logout success clears isGuest and announcement marker only after logged-out state`() {
        val h = Harness(loginPageSnap())
        wirePopupSite(h)
        val out = h.run()
        assertEquals(ClaimResult.SUCCESS, out.result)
        assertFalse(out.needSessionReset)
        val cleanup = h.gateway.storageCleanups.single()
        assertEquals("退出成功后只清 localStorage.isGuest", listOf("isGuest"), cleanup.first)
        assertEquals("退出成功后清 sessionStorage.announcement:home", listOf("announcement:home"), cleanup.second)
        assertEquals(
            "必须在确认进入未登录页后才清理存储",
            "http://mock.local/mock/popup/loggedout",
            h.gateway.snapshotAtStorageCleanup?.finalUrl,
        )
        assertTrue(
            "清理成功应写可见日志",
            h.logs.entries.any {
                it.step == "CLAIM_LOGOUT_CLEANUP" && it.level == LogLevel.INFO &&
                    it.message.contains("退出后已清 isGuest / 公告会话标记")
            },
        )
        val steps = h.logs.entries.map { it.step }
        assertTrue(
            "清理日志必须在退出登录之后、最终成功之前",
            steps.lastIndexOf("CLAIM_LOGOUT_CLEANUP") > steps.indexOf("CLAIM_LOGOUT"),
        )
    }

    @Test
    fun `storage cleanup failure keeps saved success and requests session reset`() {
        val h = Harness(loginPageSnap())
        wirePopupSite(h)
        h.gateway.storageCleanupResult = StorageCleanupResult(
            ok = false,
            stillLocal = listOf("isGuest"),
            stillSession = listOf("announcement:home"),
            reason = "localStorage.remove:SecurityError",
        )
        val out = h.run()
        assertEquals("清理 isGuest 失败不能让已保存成功账号降级", ClaimResult.SUCCESS, out.result)
        assertTrue("清理失败要通知调度器清槽位会话兜底", out.needSessionReset)
        assertEquals(1, h.repo.success.size)
        assertTrue(h.repo.failed.isEmpty())
        assertTrue(
            "应写可见清理告警（含 isGuest 与原因）",
            h.logs.entries.any {
                it.step == "CLAIM_LOGOUT_CLEANUP" && it.level == LogLevel.WARN &&
                    it.message.contains("localStorage 仍存在=isGuest") &&
                    it.message.contains("SecurityError")
            },
        )
        assertTrue("成功账号日志仍应记录为成功", h.logs.entries.any { it.step == "SAVE_SUCCESS" && it.level == LogLevel.INFO })
    }

    @Test
    fun `announcement popup without credentials waits to timeout and reports NO_DISTRIBUTION`() {
        val cfg = testConfig(popupTimeoutMs = 1500)
        val h = Harness(announcementSnap(), config = cfg)
        h.gateway.snapshot = announcementSnap()
        h.gateway.onLoad = { h.gateway.snapshot = announcementSnap() }
        val out = h.run(cfg)
        assertEquals("无账号公告框不能被当成分发成功或提取失败", ClaimResult.NO_DISTRIBUTION, out.result)
        assertEquals(FailureType.NO_DISTRIBUTION, out.failureType)
        assertEquals("AWAIT_DISTRIBUTION", out.failureStep)
        assertFalse("不得提前报 POPUP_EXTRACT_FAILED", out.errorMessage?.contains("POPUP_EXTRACT_FAILED") == true)
        assertEquals("单次等待窗口只打开一次网站", 1, h.gateway.loaded.size)
        assertTrue("等待公告框期间不点击任何节点", h.gateway.tapped.isEmpty())
        assertTrue(h.repo.success.isEmpty() && h.repo.failed.isEmpty())
        assertEquals("未分发不应触发退出后的存储清理", 0, h.gateway.storageCleanups.size)
        assertTrue(
            "公告框等待日志不得出现已提取账号",
            h.logs.entries.none { it.step == "CLAIM_POPUP_EXTRACT" && it.message.contains("已从注册成功弹窗提取") },
        )
    }

    @Test
    fun `announcement then real popup within wait window is captured and succeeds`() {
        val h = Harness(comicHomeSnap(), config = testConfig(popupTimeoutMs = 4000))
        wirePopupSite(h)
        val gw = h.gateway
        val start = h.time.t
        var switched = false
        gw.snapshotProvider = {
            if (!switched && h.time.t - start >= 1000L) {
                switched = true
                gw.snapshot = popupSnap()
            }
            if (switched) gw.snapshot else announcementSnap()
        }
        val out = h.run()
        assertEquals("type=${out.failureType} step=${out.failureStep} msg=${out.errorMessage}", ClaimResult.SUCCESS, out.result)
        assertEquals("QMJU872", out.account)
        assertTrue("公告框之后出现真实账号弹窗应继续等待并提取", switched)
        assertEquals(1, h.repo.success.size)
        assertEquals(1, h.gateway.storageCleanups.size)
    }

    // ---------------- 失败分支 ----------------

    @Test
    fun `no distribution does not reload in place even when retryCount above zero`() {
        val h = Harness(loginPageSnap(), config = testConfig(retryCount = 2))
        h.gateway.onLoad = { h.gateway.snapshot = loginPageSnap() }
        val out = h.run()
        assertEquals(ClaimResult.NO_DISTRIBUTION, out.result)
        assertEquals(FailureType.NO_DISTRIBUTION, out.failureType)
        assertEquals("未分发应关闭页面交给调度器冷却，而不是原地连续重载", 1, h.gateway.loaded.size)
    }

    @Test
    fun `no popup within timeout is NO_DISTRIBUTION and no account saved`() {
        val h = Harness(loginPageSnap())
        h.gateway.onLoad = { h.gateway.snapshot = loginPageSnap() }
        val out = h.run()
        assertEquals(ClaimResult.NO_DISTRIBUTION, out.result)
        assertEquals(FailureType.NO_DISTRIBUTION, out.failureType)
        assertEquals("AWAIT_DISTRIBUTION", out.failureStep)
        assertTrue("不操作登录页：不填表单不点登录", h.gateway.typed.isEmpty() && h.gateway.tapped.isEmpty())
        assertTrue(h.repo.success.isEmpty())
        assertTrue("无分发账号不写 failed 账号", h.repo.failed.isEmpty())
    }

    @Test
    fun `popup visible but incomplete extraction fails with POPUP_EXTRACT_FAILED and keeps partial account`() {
        val h = Harness(loginPageSnap())
        h.gateway.snapshot = popupSnap(pwd = null)
        h.gateway.onLoad = { h.gateway.snapshot = popupSnap(pwd = null) }
        val out = h.run()
        assertEquals(ClaimResult.FAILED, out.result)
        assertEquals(FailureType.POPUP_EXTRACT_FAILED, out.failureType)
        assertEquals("QMJU872", out.account)
        assertNull(out.initPassword)
        assertTrue("V1.012：改密前失败只写日志/证据，不写账号表", h.repo.success.isEmpty() && h.repo.failed.isEmpty())
        assertTrue("失败日志应保留账号与错误信息",
            h.logs.entries.any { it.step == "AWAIT_DISTRIBUTION" && it.level == LogLevel.ERROR && it.message.contains("POPUP_EXTRACT_FAILED") })
        assertTrue("失败证据应保留完整账号以便人工核对",
            h.logs.entries.any { it.detailJson?.contains("account=QMJU872") == true })
    }

    @Test
    fun `popup close failure reports POPUP_CLOSE_FAILED and resets session without clicking screenshot button`() {
        val cfg = testConfig(ocrMode = OcrMode.DOM, closeOcrFallback = false)
        val h = Harness(popupSnap(closeMode = "none"), config = cfg)
        h.gateway.snapshot = popupSnap(closeMode = "none")
        h.gateway.onLoad = { h.gateway.snapshot = popupSnap(closeMode = "none") }
        h.gateway.backResult = false
        h.gateway.scrollResult = false
        val out = h.run(cfg)
        assertEquals(ClaimResult.FAILED, out.result)
        assertEquals(FailureType.POPUP_CLOSE_FAILED, out.failureType)
        assertTrue("弹窗关不掉且无法退出 → 需要重置槽位会话", out.needSessionReset)
        assertTrue("在没有候选小叉时不能乱点「我已截图」", h.gateway.tapped.isEmpty())
        assertTrue("V1.012：弹窗取到账号但改密前失败，不再写 failed 账号表", h.repo.success.isEmpty() && h.repo.failed.isEmpty())
        assertTrue(h.logs.entries.any { it.step == "CLAIM_POPUP_CLOSE" && it.level == LogLevel.WARN })
    }

    @Test
    fun `mine page still shows login prompt after popup close fails AUTO_LOGIN_NOT_DETECTED at settings stage`() {
        val h = Harness(loginPageSnap())
        wirePopupSite(h, onMineTab = { loggedOutSnap() })
        val out = h.run()
        assertEquals(ClaimResult.FAILED, out.result)
        assertEquals(FailureType.AUTO_LOGIN_NOT_DETECTED, out.failureType)
        assertEquals("步骤应归属进入我的页后的阶段，不是 AWAIT_DISTRIBUTION", "OPEN_SETTINGS", out.failureStep)
        assertTrue("错误文案应写明进入我的页后未检测到已登录态，实际=${out.errorMessage}",
            out.errorMessage?.contains("进入我的页后未检测到已登录态") == true)
        assertTrue("错误文案应带 page=我的，实际=${out.errorMessage}", out.errorMessage?.contains("page=我的") == true)
        assertTrue("默认不回退登录表单，不填登录账号密码", h.gateway.typed.isEmpty())
        assertTrue("应已点击底部「我的」去核对登录态", h.gateway.tapped.contains(201))
        assertFalse("未登录时不应继续点系统设置", h.gateway.tapped.contains(101))
        assertTrue("V1.012：改密前失败不写账号表，只在日志/证据保留", h.repo.success.isEmpty() && h.repo.failed.isEmpty())
        val logSteps = h.logs.entries.map { it.step }
        assertTrue(logSteps.contains("CLAIM_POPUP_CLOSE"))
        assertTrue(logSteps.contains("CLAIM_OPEN_MINE"))
        assertTrue(logSteps.contains("CLAIM_AUTO_LOGIN_CHECK"))
        assertTrue(h.logs.entries.none { it.step == "AWAIT_DISTRIBUTION" && it.message.contains("AUTO_LOGIN_NOT_DETECTED") })
        assertTrue("首次看到请登录不应立刻判死，日志应记录继续等待稳定",
            h.logs.entries.any { it.step == "CLAIM_AUTO_LOGIN_CHECK" && it.message.contains("继续等待页面稳定") })
        assertTrue("失败证据应带 APK 版本与完整账号，实际=${h.logs.entries.map { it.detailJson }}",
            h.logs.entries.any { it.detailJson?.contains("ver=1.0.9(10)") == true } ||
                h.logs.entries.any { it.message.contains("ver=1.0.9(10)") } ||
                h.logs.entries.any { it.detailJson?.contains("account=QMJU872") == true })
        assertTrue("失败证据应记录版本与弹窗等待窗口，实际=${h.logs.entries.map { it.detailJson }}",
            h.logs.entries.any { e ->
                e.detailJson?.contains("versionName=1.0.9") == true &&
                    e.detailJson?.contains("versionCode=10") == true &&
                    e.detailJson?.contains("lastLoadAt=") == true &&
                    e.detailJson?.contains("popupWindowStart=") == true &&
                    e.detailJson?.contains("popupWindowEnd=") == true
            })
    }

    @Test
    fun `password changed success is saved before logout and logout failure keeps success account`() {
        val h = Harness(loginPageSnap())
        wirePopupSite(h)
        var successAtLogoutStart = -1
        h.logs.onInsert = { e -> if (e.step == "CLAIM_LOGOUT") successAtLogoutStart = h.repo.success.size }
        // 我的页退出登录入口永远不出现（滚动不生效），且点“我的”tab 也不产生任何变化 → 退出清理失败
        h.gateway.onScroll = {}
        h.gateway.onBack = {
            // 改密页/设置页能回退到我的页，但我的页本身找不到退出登录
            h.gateway.snapshot = when {
                h.gateway.snapshot.finalUrl.endsWith("/change") -> settingsSnap()
                h.gateway.snapshot.finalUrl.endsWith("/settings") -> myTopSnap()
                else -> myTopSnap()
            }
        }
        val out = h.run()
        assertEquals("退出失败不得把已改密账号降级为失败", ClaimResult.SUCCESS, out.result)
        assertEquals("QMJU872", out.account)
        assertNull(out.failureType)
        assertNull(out.failureStep)
        assertTrue("退出清理失败要通知调度器清槽位会话兜底", out.needSessionReset)
        assertEquals("改密成功应在退出登录开始前已保存成功账号", 1, successAtLogoutStart)
        assertEquals(1, h.repo.success.size)
        val saved = h.repo.success.single()
        assertEquals("QMJU872", saved.username)
        assertEquals("Groups1234", saved.password)
        assertEquals("809954", saved.initPassword)
        assertEquals(1, out.groupSuccessCount)
        assertTrue("V1.012：退出失败不再产生 failed 账号", h.repo.failed.isEmpty())
        assertTrue("应记录退出清理告警",
            h.logs.entries.any { it.step == "CLAIM_LOGOUT_CLEANUP" && it.level == LogLevel.WARN && it.message.contains("退出登录清理失败") })
        val steps = h.logs.entries.map { it.step }
        assertTrue("SAVE_SUCCESS 必须早于 CLAIM_LOGOUT，实际=$steps",
            steps.indexOf("SAVE_SUCCESS") in 0 until steps.indexOf("CLAIM_LOGOUT"))
        assertFalse("账号已成功，不应再出现领取失败日志",
            h.logs.entries.any { it.level == LogLevel.ERROR && it.message.contains("领取失败") })
    }

    @Test
    fun `save success failure retries and logs warning then succeeds`() {
        val h = Harness(loginPageSnap(), config = testConfig(retryCount = 1))
        wirePopupSite(h)
        h.repo.failSuccessTimes = 1
        val out = h.run()
        assertEquals("保存瞬时失败重试后仍应成功", ClaimResult.SUCCESS, out.result)
        assertEquals(1, h.repo.success.size)
        assertEquals("Groups1234", h.repo.success.single().password)
        assertTrue("重试过程应有可见告警日志",
            h.logs.entries.any { it.step == "SAVE_SUCCESS" && it.level == LogLevel.WARN && it.message.contains("第 1/2 次失败") })
        assertTrue(h.repo.failed.isEmpty())
    }

    @Test
    fun `save success failure after retries is not success and leaves account in logs without failed row`() {
        val h = Harness(loginPageSnap(), config = testConfig(retryCount = 1))
        wirePopupSite(h)
        h.repo.failSuccessTimes = 99
        val out = h.run()
        assertEquals("改密成功但保存账号表失败不应被当作成功", ClaimResult.FAILED, out.result)
        assertEquals("SAVE_SUCCESS", out.failureStep)
        assertTrue("确实无法入库时不写成功也不写 failed 账号", h.repo.success.isEmpty() && h.repo.failed.isEmpty())
        assertTrue("失败日志应说明已重试且包含账号",
            h.logs.entries.any { it.step == "SAVE_SUCCESS" && it.level == LogLevel.ERROR && it.message.contains("保存成功账号失败") && it.message.contains("QM***2")})
        assertTrue("失败证据应保留完整账号以便人工补救",
            h.logs.entries.any { it.detailJson?.contains("account=QMJU872") == true })
    }

    @Test
    fun `logged out home with bottom nav times out as NO_DISTRIBUTION without clicking mine or reloading`() {
        // V1.09：未登录首页 + 底部首页/我的（我的可点击）属于正常未分发；完整等待窗口内不得点我的、不得重载
        val h = Harness(comicHomeSnap(), config = testConfig(popupTimeoutMs = 2000))
        h.gateway.onLoad = { h.gateway.snapshot = comicHomeSnap() }
        val out = h.run()
        assertEquals(ClaimResult.NO_DISTRIBUTION, out.result)
        assertEquals(FailureType.NO_DISTRIBUTION, out.failureType)
        assertEquals("AWAIT_DISTRIBUTION", out.failureStep)
        assertEquals("单次冷却只打开一次网站", 1, h.gateway.loaded.size)
        assertTrue("等待窗口内不能点底部「我的」或任何节点，实际点击=${h.gateway.tapped}", h.gateway.tapped.isEmpty())
        assertTrue(h.gateway.typed.isEmpty())
        assertTrue(h.repo.success.isEmpty())
        assertTrue("未分发不写 failed 账号", h.repo.failed.isEmpty())
        val logSteps = h.logs.entries.map { it.step }
        assertTrue(logSteps.contains("CLAIM_WAIT_POPUP"))
        assertFalse("正常等弹窗路径不应进入我的页", logSteps.contains("CLAIM_OPEN_MINE"))
        assertTrue("不应产生 AUTO_LOGIN_NOT_DETECTED", h.logs.entries.none { it.message.contains("AUTO_LOGIN_NOT_DETECTED") })
    }

    @Test
    fun `delayed popup arriving after two point three seconds is captured in full wait window without clicking mine`() {
        // V1.09：弹窗延迟 2.3 秒出现（超过旧版 1.5s 观察窗），完整等待窗口内必须原地等待并捕获
        val h = Harness(comicHomeSnap(), config = testConfig(popupTimeoutMs = 4000))
        wirePopupSite(h)
        val gw = h.gateway
        var loadedAt = 0L
        var delivering = true
        var firstTapAt = -1L
        var firstTapId = -1
        gw.onLoad = {
            loadedAt = h.time.t
            delivering = true
            gw.snapshot = comicHomeSnap()
        }
        gw.snapshotProvider = {
            if (delivering && h.time.t - loadedAt >= 2300L) popupSnap() else gw.snapshot
        }
        val baseOnTap = gw.onTap
        gw.onTap = { id ->
            if (firstTapAt < 0) {
                firstTapAt = h.time.t
                firstTapId = id
            }
            if (id == 10) delivering = false
            baseOnTap(id)
        }
        val out = h.run()
        assertEquals("type=${out.failureType} step=${out.failureStep} msg=${out.errorMessage}", ClaimResult.SUCCESS, out.result)
        assertEquals("QMJU872", out.account)
        assertEquals("延迟弹窗必须由一次打开完成，不得原地重载", 1, gw.loaded.size)
        assertEquals("窗口内第一次点击必须是弹窗关闭图标，不能先点「我的」", 10, firstTapId)
        assertTrue("延迟 2.3 秒出弹窗时，第一次点击不应早于 2.3 秒；loadedAt=$loadedAt firstTapAt=$firstTapAt",
            firstTapAt >= loadedAt + 2300L)
        assertTrue("关闭弹窗后才允许点底部「我的」", gw.tapped.contains(201))
        assertEquals(1, h.repo.success.size)
    }

    @Test
    fun `mine page first snapshot shows login prompt then becomes logged in and succeeds`() {
        // V1.09：点「我的」首帧可能是未登录骨架/请登录占位，随后才渲染已登录；不能首帧判 AUTO_LOGIN_NOT_DETECTED
        val h = Harness(loginPageSnap())
        wirePopupSite(h, onMineTab = { loggedOutSnap() })
        val gw = h.gateway
        var mineTapAt = -1L
        var wobble = false
        val baseOnTap = gw.onTap
        gw.onTap = { id ->
            baseOnTap(id)
            if (id == 201) {
                mineTapAt = h.time.t
                wobble = true
                gw.snapshot = loggedOutSnap()
            }
        }
        gw.snapshotProvider = {
            if (wobble && h.time.t - mineTapAt >= 600L) {
                wobble = false
                gw.snapshot = myTopSnap()
            }
            gw.snapshot
        }
        val out = h.run()
        assertEquals("type=${out.failureType} step=${out.failureStep} msg=${out.errorMessage}", ClaimResult.SUCCESS, out.result)
        assertEquals("QMJU872", out.account)
        assertTrue("首帧请登录后恢复已登录，应继续点击系统设置", gw.tapped.contains(101))
        assertTrue("应记录继续等待我的页稳定",
            h.logs.entries.any { it.step == "CLAIM_AUTO_LOGIN_CHECK" && it.message.contains("继续等待页面稳定") })
        assertTrue("首帧抖动不应产生 AUTO_LOGIN_NOT_DETECTED",
            h.logs.entries.none { it.message.contains("AUTO_LOGIN_NOT_DETECTED") })
        assertEquals(1, h.repo.success.size)
    }
}