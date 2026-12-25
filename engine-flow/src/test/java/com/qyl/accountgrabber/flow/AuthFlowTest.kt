package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.DialogAutoConfirm
import com.qyl.accountgrabber.model.LoadResult
import com.qyl.accountgrabber.model.ModalConfirmResult
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageRect
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.TapResult
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.model.WaitResult
import com.qyl.accountgrabber.model.WorkerCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** AuthFlow 状态机单测：假网关驱动，验证调用顺序、JS confirm 策略开关、歧义/挑战/报错不提交 */
class AuthFlowTest {

    private class FakeTime : TimeSource {
        var t = 0L
        override fun now(): Long = t
    }

    private class FakeGateway(initial: PageSnapshot) : PageGateway {
        var snapshot: PageSnapshot = initial
        val tapped = mutableListOf<Int>()
        val fallbackTapped = mutableListOf<Int>()
        val typed = mutableListOf<Pair<Int, String>>()
        val dialogModes = mutableListOf<String>()
        val softCalls = mutableListOf<String>()
        var onTap: (Int) -> Unit = {}
        var onType: (Int, String) -> Unit = { _, _ -> }
        var onFallbackTap: (Int) -> Unit = {}
        var scrollSupported = false
        var scrollNodeSupported = false
        val scrollNodeCalls = mutableListOf<Int>()
        var backSupported = false
        var onScroll: () -> Unit = {}
        var onScrollNode: (Int) -> Unit = {}
        var onBack: () -> Unit = {}
        var modalConfirmResult: ModalConfirmResult = ModalConfirmResult(reason = "UNSUPPORTED")
        var onModalConfirm: () -> Unit = {}
        val modalConfirmCalls = mutableListOf<String>()

        override suspend fun ping(): WorkerCapabilities = WorkerCapabilities()
        override suspend fun load(url: String, timeoutMs: Long): LoadResult = LoadResult(ok = true, finalUrl = url)
        override suspend fun snapshot(): PageSnapshot = snapshot
        override suspend fun waitForText(keywords: List<String>, timeoutMs: Long): WaitResult = WaitResult(matched = false)
        override suspend fun tapNode(nodeId: Int, fallbackClick: Boolean): TapResult {
            if (fallbackClick) {
                fallbackTapped += nodeId
                onFallbackTap(nodeId)
                return TapResult(ok = true, method = "click")
            }
            tapped += nodeId
            onTap(nodeId)
            return TapResult(ok = true, method = "touch")
        }
        override suspend fun typeInto(nodeId: Int, value: String): Boolean {
            typed += nodeId to value
            onType(nodeId, value)
            return true
        }
        override suspend fun screenshot(): String? = null
        override suspend fun clearSession(): Boolean = true
        override suspend fun scrollToBottom(): Boolean {
            softCalls += "scrollToBottom"
            onScroll()
            return scrollSupported
        }
        override suspend fun scrollNodeIntoView(nodeId: Int): Boolean {
            softCalls += "scrollNodeIntoView:$nodeId"
            scrollNodeCalls += nodeId
            onScrollNode(nodeId)
            return scrollNodeSupported
        }
        override suspend fun goBack(): Boolean {
            softCalls += "goBack"
            onBack()
            return backSupported
        }
        override suspend fun setDialogAutoConfirm(mode: String): Boolean {
            dialogModes += mode
            return true
        }
        override suspend fun clickModalConfirm(): ModalConfirmResult {
            modalConfirmCalls += "clickModalConfirm"
            onModalConfirm()
            return modalConfirmResult
        }
    }

    private fun node(
        id: Int,
        text: String = "",
        label: String = "",
        tag: String = "div",
        type: String = "",
        x: Float = 0f,
        y: Float = 0f,
        w: Float = 800f,
        h: Float = 48f,
        inViewport: Boolean = true,
        inBar: Boolean = false,
        inDialog: Boolean = false,
        clickable: Boolean = false,
        editable: Boolean = false,
        checked: Boolean = false,
        className: String = "",
        inputValue: String = "",
        obscured: Boolean = false,
    ): PageNode = PageNode(
        id = id, text = text, label = label, tag = tag, type = type, className = className, checked = checked,
        inDialog = inDialog, clickable = clickable, inBar = inBar, rect = PageRect(x, y, w, h),
        visible = true, enabled = true, editable = editable, inputValue = inputValue, inViewport = inViewport,
        obscured = obscured,
    )

    private fun snap(nodes: List<PageNode>, pageText: String = nodes.joinToString(" ") { it.text }) =
        PageSnapshot(pageText = pageText, nodes = nodes, finalUrl = "https://demo.example/me", viewportWidth = 1080f, viewportHeight = 1920f)

    // ---- 常用快照 ----

    private fun loginFormSnap(accountLabel: String = "请输入帐号 / 手机号", extra: List<PageNode> = emptyList()): PageSnapshot = snap(
        listOf(
            node(1, tag = "input", editable = true, label = accountLabel, x = 100f, y = 400f),
            node(2, tag = "input", type = "password", editable = true, label = "请输入密码", x = 100f, y = 480f),
            node(3, text = "登录", tag = "uni-button", clickable = true, className = "uni-button", x = 60f, y = 620f, w = 960f, h = 52f),
            node(4, text = "切换为手机登录", tag = "a", clickable = true, x = 350f, y = 560f, w = 320f, h = 40f),
            node(5, text = "没有帐号？注册帐号", tag = "a", clickable = true, x = 350f, y = 700f, w = 360f, h = 40f),
        ) + extra,
        pageText = "登录 请输入帐号 / 手机号 请输入密码 切换为手机登录 没有帐号？注册帐号",
    )

    private fun loggedInSnap(): PageSnapshot = snap(
        listOf(
            node(10, text = "mock_user_001", x = 40f, y = 120f),
            node(11, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
            node(12, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1300f, w = 920f, h = 52f),
        ),
        pageText = "mock_user_001 密码 ****** 任务中心 系统设置 退出登录 首页 我的",
    )

    private fun mePageWithOffscreenLogout(): PageSnapshot = snap(
        listOf(
            node(20, text = "mock_user_001", x = 40f, y = 120f),
            node(21, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
            node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 2300f, w = 920f, h = 52f, inViewport = false),
            node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
        ),
        pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 退出登录 首页 我的",
    )

    private fun settingsSnap(): PageSnapshot = snap(
        listOf(
            node(30, text = "密码修改 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 120f, w = 1080f, h = 56f),
            node(31, text = "更换帐号 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 240f, w = 1080f, h = 56f),
            node(32, text = "找回帐号 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 360f, w = 1080f, h = 56f),
        ),
        pageText = "系统设置 密码修改 绑定手机 更换帐号 找回帐号",
    )

    private fun newFlow(gw: FakeGateway, time: FakeTime): AuthFlow =
        AuthFlow(gw, Rules(), time = time, pause = { time.t += it })

    // ---------------- 登录 ----------------

    @Test
    fun `login fills account and password then confirms logged in`() {
        val time = FakeTime()
        val gw = FakeGateway(loginFormSnap())
        val logged = loggedInSnap()
        var submitted = 0
        gw.onTap = { id -> if (id == 3) gw.snapshot = logged }
        val flow = newFlow(gw, time)
        kotlinx.coroutines.runBlocking { flow.login("mock_user_001", "Init@1", 5000) { submitted++ } }
        assertEquals(1, submitted)
        assertEquals(listOf(1 to "mock_user_001", 2 to "Init@1"), gw.typed)
        assertEquals(listOf(3), gw.tapped)
        assertFalse("不应点击页头登录入口之外的链接", gw.tapped.contains(4) || gw.tapped.contains(5))
    }

    @Test
    fun `login clicks header login entry when form is not present yet`() {
        val time = FakeTime()
        val home = snap(
            listOf(
                node(50, text = "首页", x = 40f, y = 20f),
                node(51, text = "登录", tag = "a", clickable = true, x = 900f, y = 20f, w = 90f, h = 44f, inBar = true),
            ),
            pageText = "首页 登录",
        )
        val form = loginFormSnap()
        val logged = loggedInSnap()
        val gw = FakeGateway(home)
        gw.onTap = { id ->
            when (id) {
                51 -> gw.snapshot = form
                3 -> gw.snapshot = logged
            }
        }
        val flow = newFlow(gw, time)
        kotlinx.coroutines.runBlocking { flow.login("mock_user_001", "Init@1", 8000) }
        assertEquals(listOf(51, 3), gw.tapped)
    }

    @Test
    fun `login stops without filling when slider challenge present`() {
        val time = FakeTime()
        val s = loginFormSnap(extra = listOf(node(60, text = "请按住滑块，拖动到最右边", x = 100f, y = 900f)))
        val gw = FakeGateway(s)
        val flow = newFlow(gw, time)
        try {
            kotlinx.coroutines.runBlocking { flow.login("mock_user_001", "Init@1", 5000) }
            fail("应因滑块校验停止")
        } catch (e: AuthException) {
            assertTrue(e.message!!.contains("滑块"))
        }
        assertTrue(gw.typed.isEmpty())
        assertTrue(gw.tapped.isEmpty())
    }

    @Test
    fun `login stops without filling when login button is ambiguous`() {
        val time = FakeTime()
        val form = loginFormSnap(extra = listOf(node(61, text = "登录", tag = "button", clickable = true, x = 100f, y = 800f)))
        val gw = FakeGateway(form)
        val flow = newFlow(gw, time)
        try {
            kotlinx.coroutines.runBlocking { flow.login("mock_user_001", "Init@1", 5000) }
            fail("登录按钮不唯一时应停止")
        } catch (e: AuthException) {
            assertTrue(e.message!!.contains("不唯一"))
        }
        assertTrue(gw.typed.isEmpty())
        assertTrue(gw.tapped.isEmpty())
    }

    @Test
    fun `login reports error text after submit without resubmitting`() {
        val time = FakeTime()
        val gw = FakeGateway(loginFormSnap())
        val failed = loginFormSnap(extra = listOf(node(62, text = "账号或密码错误", x = 100f, y = 220f)))
        gw.onTap = { id -> if (id == 3) gw.snapshot = failed }
        val flow = newFlow(gw, time)
        try {
            kotlinx.coroutines.runBlocking { flow.login("mock_user_001", "wrong", 5000) }
            fail("应识别页面登录报错")
        } catch (e: AuthException) {
            assertTrue(e.message!!.contains("账号或密码错误"))
        }
        assertEquals(listOf(3), gw.tapped)
    }

    @Test
    fun `login does not resubmit while password form stays visible before site redirect`() {
        // v1.1.4 真实站点：登录成功后仍留在登录页约 2 秒（toast 淡出后密码框短暂重新可见）；旧实现会再次填表提交，
        // 第二次点击落在 switchTab 后的新页面同号节点上（实测误点底部“动漫”tab）。
        val time = FakeTime()
        val gw = FakeGateway(loginFormSnap())
        val logged = loggedInSnap()
        var submits = 0
        gw.onTap = { id ->
            if (id == 3) {
                submits++
                gw.snapshot = loginFormSnap()
            }
        }
        val flow = AuthFlow(gw, Rules(), time = time, pause = { ms ->
            time.t += ms
            if (submits > 0 && time.t >= 1500) gw.snapshot = logged
        })
        kotlinx.coroutines.runBlocking { flow.login("mock_user_001", "Init@1", 6000) }
        assertEquals(1, submits)
        assertEquals(listOf(3), gw.tapped)
        assertEquals(listOf(1 to "mock_user_001", 2 to "Init@1"), gw.typed)
    }

    @Test
    fun `login does not tap old button when page changes during fill`() {
        val time = FakeTime()
        val gw = FakeGateway(loginFormSnap())
        val logged = loggedInSnap()
        gw.onType = { id, _ -> if (id == 2) gw.snapshot = logged }
        val flow = newFlow(gw, time)
        kotlinx.coroutines.runBlocking { flow.login("mock_user_001", "Init@1", 5000) }
        assertEquals(listOf(1 to "mock_user_001", 2 to "Init@1"), gw.typed)
        assertTrue("页面已切换时不得再用旧快照按钮点击新页面节点", gw.tapped.isEmpty())
    }

    @Test
    fun `login accepts stored session when site lands on page without login markers`() {
        val time = FakeTime()
        val gw = FakeGateway(loginFormSnap())
        val anime = snap(
            listOf(
                node(70, text = "动漫", x = 40f, y = 20f, w = 200f, h = 60f),
                node(71, text = "搜索动漫", label = "搜索动漫", tag = "input", x = 120f, y = 100f, w = 400f, h = 60f),
                node(72, text = "首页", tag = "a", clickable = true, inBar = true, x = 0f, y = 1860f, w = 180f, h = 56f),
                node(73, text = "动漫", tag = "a", clickable = true, inBar = true, x = 180f, y = 1860f, w = 180f, h = 56f),
                node(74, text = "视频", tag = "a", clickable = true, inBar = true, x = 360f, y = 1860f, w = 180f, h = 56f),
                node(75, text = "短剧", tag = "a", clickable = true, inBar = true, x = 540f, y = 1860f, w = 180f, h = 56f),
                node(76, text = "我的", tag = "a", clickable = true, inBar = true, x = 720f, y = 1860f, w = 180f, h = 56f),
            ),
            pageText = "动漫 搜索动漫 今日更新 【弩级战队HXEROS】 首页 动漫 视频 短剧 我的",
        ).copy(finalUrl = "https://yymh1627.com/#/pages/channels/anime")
        gw.onTap = { id -> if (id == 3) gw.snapshot = anime }
        var probes = 0
        val flow = newFlow(gw, time)
        kotlinx.coroutines.runBlocking {
            flow.login("mock_user_001", "Init@1", 5000, storedLoginCheck = { probes++; true })
        }
        assertTrue(probes >= 1)
        assertEquals(listOf(3), gw.tapped)
        assertEquals(2, gw.typed.size)
    }

    @Test
    fun `login times out after single submit when error toast missed and password form remains`() {
        val time = FakeTime()
        val gw = FakeGateway(loginFormSnap())
        gw.onTap = { id -> if (id == 3) gw.snapshot = loginFormSnap() }
        val flow = newFlow(gw, time)
        try {
            kotlinx.coroutines.runBlocking { flow.login("mock_user_001", "wrong", 2500) }
            fail("未识别登录成功/报错时应超时")
        } catch (e: AuthException) {
            assertTrue(e.message!!.contains("超时"))
        }
        assertEquals("提交一次后不得因密码框仍可见而重复提交", 1, gw.tapped.size)
        assertEquals(2, gw.typed.size)
    }

    // ---------------- 退出 / 切换 ----------------

    @Test
    fun `logout scrolls me page first and clicks page level logout instead of navigating settings`() {
        val time = FakeTime()
        val gw = FakeGateway(mePageWithOffscreenLogout())
        gw.scrollSupported = true
        val revealed = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(21, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 900f, w = 920f, h = 52f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "mock_user_001 密码 ****** 任务中心 系统设置 退出登录 首页 我的",
        )
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", tag = "button", clickable = true, x = 80f, y = 260f, w = 920f, h = 52f),
                node(82, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "帐号 请登录后同步书架与任务进度 请登录 首页 我的",
        )
        gw.onScroll = { gw.snapshot = revealed }
        gw.onTap = { id -> if (id == 22) gw.snapshot = loggedOut }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutOrSwitch(timeoutMs = 8000) }
        assertTrue(ok)
        assertTrue("应先滚当前页找退出入口", gw.softCalls.contains("scrollToBottom"))
        assertEquals("应点用户中心页面级退出登录", listOf(22), gw.tapped)
        assertFalse("不应抢先跳系统设置", gw.tapped.contains(21))
        assertFalse("不应点系统设置里的更换帐号", gw.tapped.contains(31))
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), gw.dialogModes)
    }

    @Test
    fun `logout still falls back to settings and switch account when no page level logout appears after scrolling`() {
        val time = FakeTime()
        val gw = FakeGateway(mePageWithOffscreenLogout())
        gw.scrollSupported = true
        val settings = settingsSnap()
        val login = loginFormSnap()
        gw.onTap = { id ->
            when (id) {
                21 -> gw.snapshot = settings
                31 -> gw.snapshot = login
            }
        }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutOrSwitch(timeoutMs = 8000) }
        assertTrue(ok)
        assertTrue("兜底导航前也应先滚动当前页", gw.softCalls.contains("scrollToBottom"))
        assertEquals(listOf(21, 31), gw.tapped)
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), gw.dialogModes)
    }

    @Test
    fun `logout uses page level button and confirms dom dialog`() {
        val time = FakeTime()
        val gw = FakeGateway(loggedInSnap())
        val dialog = snap(
            listOf(
                node(70, text = "确定退出当前账号吗？", inDialog = true, x = 120f, y = 900f),
                node(71, text = "取消", tag = "button", clickable = true, inDialog = true, x = 100f, y = 1000f, w = 300f),
                node(72, text = "注销账号", tag = "button", clickable = true, inDialog = true, x = 450f, y = 1000f, w = 300f),
                node(73, text = "确定", tag = "button", clickable = true, inDialog = true, x = 700f, y = 1100f, w = 300f),
            ),
            pageText = "确定退出当前账号吗？ 取消 注销账号 确定",
        )
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(81, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
                node(82, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "请登录 密码：请登录 系统设置 首页 我的",
        )
        gw.onTap = { id ->
            when (id) {
                12 -> gw.snapshot = dialog
                73 -> gw.snapshot = loggedOut
            }
        }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutOrSwitch(timeoutMs = 8000, maxNavDepth = 4) }
        assertTrue(ok)
        assertEquals(listOf(12, 73), gw.tapped)
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), gw.dialogModes)
    }

    @Test
    fun `logout already logged out is noop except policy toggle`() {
        val time = FakeTime()
        val login = loginFormSnap()
        val gw = FakeGateway(login)
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutOrSwitch(timeoutMs = 4000) }
        assertTrue(ok)
        assertTrue(gw.tapped.isEmpty())
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), gw.dialogModes)
    }

    @Test
    fun `logout times out with readable message and resets js confirm policy`() {
        val time = FakeTime()
        val stuck = snap(listOf(node(90, text = "任务中心", x = 40f, y = 300f)), pageText = "任务中心")
        val gw = FakeGateway(stuck)
        val flow = newFlow(gw, time)
        try {
            kotlinx.coroutines.runBlocking { flow.logoutOrSwitch(timeoutMs = 3000) }
            fail("找不到退出入口应超时失败")
        } catch (e: AuthException) {
            assertTrue(e.message!!.contains("未找到退出登录或切换账号入口"))
        }
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), gw.dialogModes)
        assertTrue(gw.softCalls.contains("scrollToBottom"))
    }

    @Test
    fun `logout scrolls me page before replaying settings so offscreen logout is found`() {
        // 真机回归（uni 变体）：改密成功页（系统设置）→ 更换帐号 → 被重定向回已登录“我的”页 →
        // v1.1.2 回到“我的”页后先滚到底找页面级退出登录，不再抢先跳回“系统设置”。
        val time = FakeTime()
        val settings = snap(
            listOf(
                node(30, text = "密码修改 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 120f, w = 1080f, h = 56f),
                node(31, text = "更换帐号 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 240f, w = 1080f, h = 56f),
                node(32, text = "找回帐号 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 360f, w = 1080f, h = 56f),
            ),
            pageText = "系统设置 修改成功 密码修改 绑定手机 更换帐号 找回帐号",
        ).copy(finalUrl = "https://demo.example/change")
        val meTop = mePageWithOffscreenLogout().copy(finalUrl = "https://demo.example/me")
        val meScrolled = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(21, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 900f, w = 920f, h = 52f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 退出登录 首页 我的",
        ).copy(finalUrl = "https://demo.example/me")
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(81, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
            ),
            pageText = "请登录 密码：请登录 任务中心 系统设置 首页 我的",
        ).copy(finalUrl = "https://demo.example/me")

        val gw = FakeGateway(settings)
        gw.scrollSupported = true
        gw.backSupported = true
        gw.onTap = { id ->
            when (id) {
                31 -> gw.snapshot = meTop      // 更换帐号 → 已登录我的页
                21 -> gw.snapshot = settings   // 我的页 → 系统设置
                22 -> gw.snapshot = loggedOut  // 点退出登录
            }
        }
        gw.onScroll = {
            // 只有“我的”页滚到底后才看得到退出登录
            if (gw.snapshot.finalUrl.endsWith("/me") && gw.snapshot.nodes.none { it.id == 22 && it.inViewport }) {
                gw.snapshot = meScrolled
            }
        }
        gw.onBack = { gw.snapshot = meTop }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutOrSwitch(timeoutMs = 9000, maxNavDepth = 4) }
        assertTrue("应能退出", ok)
        assertEquals(listOf(31, 22), gw.tapped)
        assertFalse("回到我的页滚到退出入口后不应再跳系统设置", gw.tapped.contains(21))
        assertFalse("找到页面级退出后无需历史回退", gw.softCalls.contains("goBack"))
    }

    // ---------------- 1.02 logoutForClaim（改密后只走页面级退出登录） ----------------

    @Test
    fun `logoutForClaim normalizes subpage to me page scrolls and clicks page level logout not switch account`() {
        val time = FakeTime()
        val gw = FakeGateway(settingsSnap())
        val meTop = mePageWithOffscreenLogout().copy(finalUrl = "https://demo.example/me", pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 首页 我的")
        val meScrolled = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 20f),
                node(21, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 200f, w = 1080f, h = 56f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 900f, w = 920f, h = 52f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 退出登录 首页 我的",
        ).copy(finalUrl = "https://demo.example/me")
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(81, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "请登录 密码：请登录 任务中心 系统设置 首页 我的",
        ).copy(finalUrl = "https://demo.example/me")

        gw.backSupported = true
        gw.scrollSupported = true
        gw.onBack = { gw.snapshot = meTop }
        gw.onScroll = {
            if (gw.snapshot.finalUrl.endsWith("/me")) gw.snapshot = meScrolled
        }
        gw.onTap = { id -> if (id == 22) gw.snapshot = loggedOut }

        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 9000, normalizeBeforeLogout = true) }
        assertTrue(ok)
        assertTrue("无底部导航的设置页应先历史回退到我的页", gw.softCalls.contains("goBack"))
        assertTrue("应滚到底找页面级退出登录", gw.softCalls.contains("scrollToBottom"))
        assertEquals(listOf(22), gw.tapped)
        assertFalse("绝不能点系统设置里的「更换帐号」", gw.tapped.contains(31))
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), gw.dialogModes)
    }

    @Test
    fun `logoutForClaim clicks mine tab before scrolling on non mine page then scrolls inner list to bottom`() {
        // V1.04 回归：真实站点底部导航固定，内容在内部滚动容器里；首页不能直接滚，应先点「我的」，
        // 进入「我的」页后再滚动到底，最后点页面级「退出登录」。
        val time = FakeTime()
        val comic = snap(
            listOf(
                node(10, text = "漫画", x = 40f, y = 40f),
                node(201, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "漫画 热门漫画 最近更新 个人中心 首页 我的",
        ).copy(finalUrl = "https://demo.example/index/index", title = "漫画")
        val meTop = mePageWithOffscreenLogout().copy(
            finalUrl = "https://demo.example/me",
            title = "我的",
            pageText = "mock_user_001 密码 ****** 任务中心 问题反馈 绑定手机 系统设置 加入代理 首页 我的",
        )
        val meScrolled = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 20f),
                node(21, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 200f, w = 1080f, h = 56f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 900f, w = 920f, h = 52f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 退出登录 首页 我的",
        ).copy(finalUrl = "https://demo.example/me", title = "我的")
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(81, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
            ),
            pageText = "请登录 密码：请登录 任务中心 系统设置 首页 我的",
        ).copy(finalUrl = "https://demo.example/me", title = "我的")

        val gw = FakeGateway(comic)
        gw.scrollSupported = true
        var onMine = false
        gw.onTap = { id ->
            when (id) {
                201 -> if (!onMine) { onMine = true; gw.snapshot = meTop }
                22 -> gw.snapshot = loggedOut
            }
        }
        gw.onScroll = {
            assertTrue("未进入「我的」页前不应先在漫画首页滚动", onMine)
            if (gw.snapshot.finalUrl.endsWith("/me")) gw.snapshot = meScrolled
        }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 9000, normalizeBeforeLogout = true) }
        assertTrue("应滚到底并退出成功", ok)
        assertEquals(listOf(201, 22), gw.tapped)
        assertEquals(1, gw.softCalls.count { it == "scrollToBottom" })
    }

    @Test
    fun `logoutForClaim retries scrolling when inner list lazy loads logout only on second scroll`() {
        // V1.04 回归：内部滚动容器懒加载时，第一次滚动可能只把容器滚到底但退出入口尚未加载；
        // 流程应按页面签名允许最多 3 轮滚动，第二次滚动后加载出退出登录并成功退出。
        val time = FakeTime()
        val meTop = mePageWithOffscreenLogout().copy(
            finalUrl = "https://demo.example/me",
            title = "我的",
            pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 首页 我的",
        )
        val meScrolled = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 20f),
                node(21, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 200f, w = 1080f, h = 56f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 900f, w = 920f, h = 52f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 退出登录 首页 我的",
        ).copy(finalUrl = "https://demo.example/me", title = "我的")
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(81, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
            ),
            pageText = "请登录 密码：请登录 任务中心 系统设置 首页 我的",
        ).copy(finalUrl = "https://demo.example/me", title = "我的")

        val gw = FakeGateway(meTop)
        gw.scrollSupported = true
        var scrollCount = 0
        gw.onScroll = {
            scrollCount++
            if (scrollCount >= 2) gw.snapshot = meScrolled
        }
        gw.onTap = { id -> if (id == 22) gw.snapshot = loggedOut }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 12000, normalizeBeforeLogout = true) }
        assertTrue("第一轮滚动未加载出退出入口时应在第二轮继续滚动并成功", ok)
        assertEquals(2, scrollCount)
        assertEquals(listOf(22), gw.tapped)
    }

    @Test
    fun `logoutForClaim scrolls offscreen logout node directly into view instead of guessing scroll container`() {
        // V1.05 回归：真实站点可能多层嵌套滚动/固定底栏，盲滚容器不一定生效；
        // 先从 DOM 里找到“退出登录”节点并原生 scrollIntoView，再点它。
        val time = FakeTime()
        val meTop = mePageWithOffscreenLogout()
        val meScrolled = meTop.copy(
            nodes = meTop.nodes.map {
                if (it.id == 22) it.copy(inViewport = true, rect = it.rect.copy(y = 900f)) else it
            },
        )
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "请登录 密码：请登录 我的",
        ).copy(finalUrl = "https://demo.example/loggedout")
        val gw = FakeGateway(meTop)
        gw.scrollNodeSupported = true
        gw.onScrollNode = { id -> if (id == 22) gw.snapshot = meScrolled }
        gw.onTap = { id -> if (id == 22) gw.snapshot = loggedOut }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 9000, normalizeBeforeLogout = true) }
        assertTrue("直接滚入退出按钮视口后应成功退出", ok)
        assertEquals(listOf(22), gw.scrollNodeCalls)
        assertFalse("直接滚入视口成功时不应再盲滚到底部", gw.softCalls.contains("scrollToBottom"))
        assertEquals(listOf(22), gw.tapped)
    }

    @Test
    fun `logoutForClaim dom-clicks exact logout button that is in viewport but obscured by overlay`() {
        // V1.07 回归：真实站点失败诊断 命中=1 [vp=true,dlg=false,obs=true,clk=true]，退出按钮在视口内
        // 且可点击，但中心点被别的元素盖住。此时不能继续盲滚/空等，直接用 DOM click() 触发退出。
        val time = FakeTime()
        val meTop = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(21, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f)
                    .copy(obscured = true, obscuredBy = "div.uni-mask[pos=fixed,z=999,pe=auto,txt=]"),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1800f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 退出登录 首页 我的",
        ).copy(finalUrl = "https://demo.example/user/index", title = "帐号")
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1800f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "请登录 密码：请登录 我的",
        ).copy(finalUrl = "https://demo.example/loggedout", title = "登录")
        val gw = FakeGateway(meTop)
        gw.onFallbackTap = { id -> if (id == 22) gw.snapshot = loggedOut }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 9000, normalizeBeforeLogout = true) }
        assertTrue("被遮挡的精确退出按钮应通过 DOM click 成功退出", ok)
        assertEquals("应走 DOM click 而不是被遮挡层拦截的触摸坐标", listOf(22), gw.fallbackTapped)
        assertTrue("不应再浪费触摸点击", gw.tapped.isEmpty())
        assertFalse("视口内退出按钮不应先盲滚到底部", gw.softCalls.contains("scrollToBottom"))
    }

    @Test
    fun `logoutForClaim confirms logout modal even when uni-modal confirm button is not marked inDialog`() {
        // V1.10 回归（真实失败证据）：点击退出登录后出现「退出当前帐户？ 取消 确定」uni.showModal 遮罩，
        // 节点里确认按钮 inDialog=false，旧逻辑找不到确认按钮，反复点被 div.uni-mask 盖住的退出登录直到超时。
        val time = FakeTime()
        val meTop = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(21, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1800f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 退出登录 首页 我的",
        ).copy(finalUrl = "https://demo.example/user/index", title = "帐号")
        val confirmModal = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(21, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 600f, w = 1080f, h = 56f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f)
                    .copy(obscured = true, obscuredBy = "div.uni-mask[pos=fixed,z=999,pe=auto,txt=]"),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1800f, w = 180f, h = 56f, inBar = true),
                node(30, text = "退出当前帐户？", x = 180f, y = 760f, w = 720f, h = 60f, inDialog = false),
                node(31, text = "取消", tag = "div", className = "uni-modal__btn uni-modal__btn_default", clickable = false, x = 120f, y = 900f, w = 400f, h = 90f, inDialog = false),
                node(32, text = "确定", tag = "div", className = "uni-modal__btn uni-modal__btn_primary", clickable = false, x = 560f, y = 900f, w = 400f, h = 90f, inDialog = false),
            ),
            pageText = "mock_user_001 密码 ****** 任务中心 系统设置 加入代理 退出登录 主题设置 首页 动漫 我的 提示 退出当前帐户？ 取消 确定",
        ).copy(finalUrl = "https://demo.example/user/index", title = "帐号")
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1800f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "请登录 密码：请登录 我的",
        ).copy(finalUrl = "https://demo.example/loggedout", title = "登录")

        val gw = FakeGateway(meTop)
        gw.onTap = { id ->
            when (id) {
                22 -> gw.snapshot = confirmModal
                32 -> gw.snapshot = loggedOut
            }
        }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 9000, normalizeBeforeLogout = true) }
        assertTrue("未标记 inDialog 的退出确认「确定」也必须点中并退出成功", ok)
        assertEquals("应先点退出登录，再点确认弹层的确定；不能反复点遮罩后的退出入口", listOf(22, 32), gw.tapped)
        assertTrue("不应把「取消」当确认", !gw.tapped.contains(31))
        assertTrue("不应走被遮罩退出按钮的 DOM click 兜底", gw.fallbackTapped.isEmpty())
    }

    @Test
    fun `logoutForClaim uses dom modal confirm when snapshot misses confirm button`() {
        // V1.11 真实主因：uni-fade-enter opacity:0 在离屏 WebView 不推进，SNAPSHOT 的 styleVisible 过滤掉确认按钮，
        // 只剩 pageText 有「退出当前帐户？ 取消 确定」；必须走 DOM 级弹层确认，且不再点遮罩后的退出登录。
        val time = FakeTime()
        val meTop = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f),
            ),
            pageText = "mock_user_001 退出登录 首页 我的",
        ).copy(finalUrl = "https://demo.example/user/index", title = "帐号")
        val modalWithoutConfirmNode = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f)
                    .copy(obscured = true, obscuredBy = "div.uni-mask[pos=fixed,z=999,pe=auto,txt=]"),
                node(30, text = "退出当前帐户？", x = 180f, y = 760f, w = 720f, h = 60f),
                node(31, text = "取消", tag = "div", className = "uni-modal__btn uni-modal__btn_default", x = 120f, y = 900f, w = 400f, h = 90f),
            ),
            pageText = "mock_user_001 退出登录 首页 我的 提示 退出当前帐户？ 取消 确定",
        ).copy(finalUrl = "https://demo.example/user/index", title = "帐号")
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1800f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "请登录 密码：请登录 我的",
        ).copy(finalUrl = "https://demo.example/loggedout", title = "登录")
        val gw = FakeGateway(meTop)
        gw.onTap = { id -> if (id == 22) gw.snapshot = modalWithoutConfirmNode }
        gw.modalConfirmResult = ModalConfirmResult(
            found = true, clicked = true, text = "确定", tag = "div",
            className = "uni-modal__btn uni-modal__btn_primary", container = "div.uni-modal",
            candidates = listOf("确定|div|uni-modal__btn_primary", "取消|div|uni-modal__btn_default"),
            reason = "DOM_CLICKED",
        )
        gw.onModalConfirm = { gw.snapshot = loggedOut }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 9000, normalizeBeforeLogout = true) }
        assertTrue("快照缺失确认按钮时 DOM 级弹层确认应生效并退出成功", ok)
        assertEquals("只点过页面级退出登录一次，弹层打开后不再点背景退出", listOf(22), gw.tapped)
        assertTrue("不应走背景退出按钮的 DOM click 兜底", gw.fallbackTapped.isEmpty())
        assertEquals("应调用一次 DOM 级弹层确认", 1, gw.modalConfirmCalls.size)
    }

    @Test
    fun `logoutForClaim fails with confirm button diagnostics when dom modal confirm cannot click`() {
        val time = FakeTime()
        val meTop = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f),
            ),
            pageText = "mock_user_001 退出登录 首页 我的",
        ).copy(finalUrl = "https://demo.example/user/index", title = "帐号")
        val modalWithoutConfirmNode = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f)
                    .copy(obscured = true, obscuredBy = "div.uni-mask[pos=fixed,z=999,pe=auto,txt=]"),
                node(30, text = "退出当前帐户？", x = 180f, y = 760f, w = 720f, h = 60f),
                node(31, text = "取消", tag = "div", className = "uni-modal__btn uni-modal__btn_default", x = 120f, y = 900f, w = 400f, h = 90f),
            ),
            pageText = "mock_user_001 退出登录 首页 我的 提示 退出当前帐户？ 取消 继续操作",
        ).copy(finalUrl = "https://demo.example/user/index", title = "帐号")
        val gw = FakeGateway(meTop)
        gw.onTap = { id -> if (id == 22) gw.snapshot = modalWithoutConfirmNode }
        gw.modalConfirmResult = ModalConfirmResult(
            found = true, clicked = false, reason = "MODAL_BUTTONS_NOT_FOUND",
            candidates = listOf("取消|div|uni-modal__btn_default", "继续操作|div|uni-modal__btn|rect=560,900,400x90"),
        )
        val flow = newFlow(gw, time)
        var err = ""
        try {
            kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 9000, normalizeBeforeLogout = true) }
            fail("DOM 级确认无法点击时应失败并留证")
        } catch (e: AuthException) {
            err = e.message ?: ""
        }
        assertTrue("失败应明确是确认弹窗/确认按钮问题: $err", err.contains("退出确认弹窗已出现") && err.contains("DOM 级确认按钮"))
        assertTrue("失败诊断应包含候选按钮: $err", err.contains("继续操作") && err.contains("取消"))
        assertFalse("不应误报成未找到页面级退出入口: $err", err.contains("未找到页面级「退出登录」入口"))
        assertEquals("同一 DOM 兜底最多尝试 2 次", 2, gw.modalConfirmCalls.size)
        assertEquals("弹层存在时绝不重复点击背景退出登录", listOf(22), gw.tapped)
        assertTrue("不应通过背景退出按钮 DOM click 兜底", gw.fallbackTapped.isEmpty())
    }

    @Test
    fun `logoutForClaim confirms english OK button and never cancels`() {
        val time = FakeTime()
        val meTop = snap(
            listOf(
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f),
            ),
            pageText = "mock_user_001 退出登录 我的",
        ).copy(finalUrl = "https://demo.example/user/index", title = "帐号")
        val confirmModal = snap(
            listOf(
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 52f)
                    .copy(obscured = true, obscuredBy = "div.uni-mask[pos=fixed,z=999,pe=auto,txt=]"),
                node(30, text = "退出当前帐户？", x = 180f, y = 760f, w = 720f, h = 60f),
                node(31, text = "Cancel", tag = "div", className = "uni-modal__btn uni-modal__btn_default", x = 120f, y = 900f, w = 400f, h = 90f),
                node(32, text = "OK", tag = "div", className = "uni-modal__btn uni-modal__btn_primary", x = 560f, y = 900f, w = 400f, h = 90f),
            ),
            pageText = "mock_user_001 退出登录 提示 退出当前帐户？ Cancel OK 首页 我的",
        ).copy(finalUrl = "https://demo.example/user/index", title = "帐号")
        val loggedOut = snap(
            listOf(node(80, text = "请登录", x = 40f, y = 120f)),
            pageText = "请登录 密码：请登录 我的",
        ).copy(finalUrl = "https://demo.example/loggedout", title = "登录")
        val gw = FakeGateway(meTop)
        gw.onTap = { id ->
            when (id) {
                22 -> gw.snapshot = confirmModal
                32 -> gw.snapshot = loggedOut
            }
        }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 9000, normalizeBeforeLogout = true) }
        assertTrue("英文 OK 确认按钮应识别并退出成功", ok)
        assertEquals(listOf(22, 32), gw.tapped)
        assertFalse("绝不点 Cancel", gw.tapped.contains(31))
        assertTrue("快照能识别确认按钮时无需 DOM 兜底", gw.modalConfirmCalls.isEmpty())
    }

    @Test
    fun `logoutForClaim times out without ever clicking switch account entry`() {
        val time = FakeTime()
        val stuck = snap(
            listOf(
                node(30, text = "密码修改 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 120f, w = 1080f, h = 56f),
                node(31, text = "更换帐号 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 200f, w = 1080f, h = 56f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "系统设置 密码修改 更换帐号 首页 我的",
        )
        val gw = FakeGateway(stuck)
        gw.scrollSupported = true
        val flow = newFlow(gw, time)
        try {
            kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 3000, normalizeBeforeLogout = true) }
            fail("找不到页面级退出登录入口应失败")
        } catch (e: AuthException) {
            assertTrue(e.message!!.contains("不点更换帐号"))
        }
        assertFalse("超时也不能把「更换帐号」当退出登录点", gw.tapped.contains(31))
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), gw.dialogModes)
    }

    @Test
    fun `logoutForClaim does not spam logout clicks while page snapshot keeps changing before navigation commits`() {
        val time = FakeTime()
        val base = mePageWithOffscreenLogout()
        val me = base.copy(
            finalUrl = "https://demo.example/me",
            pageText = "mock_user_001 密码 ****** 退出登录 首页 我的",
            nodes = base.nodes.filter { it.id != 23 }.map { if (it.id == 22) it.copy(inViewport = true) else it },
        )
        val gw = FakeGateway(me)
        var n = 0
        gw.onTap = { id ->
            if (id == 22) {
                n += 1
                // 模拟点击后页面进入提交/过渡态：签名变了但仍看到同一个退出按钮
                gw.snapshot = me.copy(nodes = me.nodes + node(900 + n, text = "正在退出…", x = 10f, y = 10f, w = 120f, h = 20f))
            }
        }
        val flow = newFlow(gw, time)
        try {
            kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 6000, normalizeBeforeLogout = false) }
            fail("一直停在带退出按钮的过渡页应超时")
        } catch (e: AuthException) {
            assertTrue(e.message!!.contains("不点更换帐号"))
        }
        val clicks = gw.tapped.count { it == 22 }
        assertTrue("同一次退出不能连续刷点击（实际 $clicks 次）：${gw.tapped}", clicks in 1..3)
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), gw.dialogModes)
    }

    @Test
    fun `logoutForClaim closes visible registration popup overlay before clicking obscured logout button`() {
        val time = FakeTime()
        val cleanMe = snap(
            listOf(
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1300f, w = 920f, h = 52f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1800f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "mock_user_001 密码 ****** 退出登录 首页 我的",
        ).copy(finalUrl = "https://demo.example/me")
        val popupMe = snap(
            listOf(
                node(40, text = "您已成功注册！", inDialog = true, x = 60f, y = 500f, w = 900f, h = 80f),
                node(41, text = "账号：mock_user_001 密码：Init@123456 请截图保存，防止账号丢失！", inDialog = true, x = 60f, y = 600f, w = 900f, h = 160f),
                node(42, text = "", label = "关闭", className = "popup-close", tag = "span", clickable = true, inDialog = true, x = 940f, y = 480f, w = 60f, h = 60f),
                node(43, text = "我已截图", tag = "button", clickable = true, inDialog = true, x = 80f, y = 1000f, w = 920f, h = 60f),
                node(20, text = "mock_user_001", x = 40f, y = 120f),
                node(22, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1300f, w = 920f, h = 52f, obscured = true),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1800f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "您已成功注册！ 账号：mock_user_001 密码：Init@123456 请截图保存，防止账号丢失！ 我已截图 mock_user_001 退出登录 我的",
        ).copy(finalUrl = "https://demo.example/me")
        val loggedOut = snap(
            listOf(
                node(80, text = "请登录", x = 40f, y = 120f),
                node(23, text = "我的", tag = "a", clickable = true, x = 900f, y = 1800f, w = 180f, h = 56f, inBar = true),
            ),
            pageText = "请登录 密码：请登录 我的",
        ).copy(finalUrl = "https://demo.example/loggedout")
        val gw = FakeGateway(popupMe)
        gw.onTap = { id ->
            when (id) {
                42 -> gw.snapshot = cleanMe
                22 -> gw.snapshot = loggedOut
            }
        }
        val flow = newFlow(gw, time)
        val ok = kotlinx.coroutines.runBlocking { flow.logoutForClaim(timeoutMs = 9000, normalizeBeforeLogout = true) }
        assertTrue(ok)
        assertEquals("应先点弹窗小叉再点未被遮挡的退出登录，不点「我已截图」", listOf(42, 22), gw.tapped)
        assertEquals(listOf(DialogAutoConfirm.LOGOUT_SWITCH, DialogAutoConfirm.OFF), gw.dialogModes)
    }
}