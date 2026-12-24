package com.qyl.accountgrabber.recognition

import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageRect
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** V1.02 弹窗/小叉/改密/自动登录识别单测（纯快照驱动） */
class PopupRecognizerTest {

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
        w: Float = 760f,
        h: Float = 40f,
        inViewport: Boolean = true,
        inDialog: Boolean = false,
        clickable: Boolean = false,
        editable: Boolean = false,
        inBar: Boolean = false,
        obscured: Boolean = false,
        visible: Boolean = true,
    ): PageNode = PageNode(
        id = id, text = text, label = label, tag = tag, type = type, role = role, className = className,
        inDialog = inDialog, clickable = clickable, inBar = inBar, rect = PageRect(x, y, w, h),
        visible = visible, enabled = true, editable = editable, inViewport = inViewport, obscured = obscured,
    )

    private fun snap(nodes: List<PageNode>, pageText: String = nodes.joinToString(" ") { "${it.text} ${it.label}".trim() }) =
        PageSnapshot(pageText = pageText, nodes = nodes, finalUrl = "https://demo.example/", viewportWidth = 1080f, viewportHeight = 1920f)

    private fun popupNodes(iconId: Int = 10, includeIcon: Boolean = true, account: String = "QMJU872", pwd: String = "809954"): List<PageNode> = buildList {
        add(node(1, text = "您已成功注册！", inDialog = true, x = 150f, y = 540f))
        add(node(2, text = "账号：", inDialog = true, x = 150f, y = 600f, w = 120f))
        add(node(3, text = account, inDialog = true, x = 300f, y = 600f, w = 220f))
        add(node(4, text = "密码：", inDialog = true, x = 150f, y = 650f, w = 120f))
        add(node(5, text = pwd, inDialog = true, x = 300f, y = 650f, w = 220f))
        add(node(6, text = "请截图保存，防止账号丢失！", inDialog = true, x = 150f, y = 710f))
        add(node(7, text = "我已截图", tag = "button", className = "reg-btn", clickable = true, inDialog = true, x = 180f, y = 780f, w = 700f, h = 52f))
        if (includeIcon) {
            add(node(iconId, text = "", tag = "span", role = "button", className = "popup-close", clickable = true, inDialog = true, x = 880f, y = 515f, w = 40f, h = 40f))
            add(node(iconId + 1, text = "", tag = "svg", inDialog = true, x = 891f, y = 526f, w = 18f, h = 18f))
        }
    }

    @Test
    fun `real site DOM order parent value before child label extracts correct pair via dialogText`() {
        // 真实站点节点顺序：父节点直接文本是值，子元素才是“账号：/密码：”标签
        val nodes = listOf(
            node(1, text = "您已成功注册！", inDialog = true, x = 150f, y = 540f),
            node(2, text = "QMJU872", inDialog = true, x = 150f, y = 600f, w = 760f),
            node(3, text = "账号：", inDialog = true, x = 150f, y = 600f, w = 120f),
            node(4, text = "809954", inDialog = true, x = 150f, y = 650f, w = 760f),
            node(5, text = "密码：", inDialog = true, x = 150f, y = 650f, w = 120f),
            node(6, text = "请截图保存，防止账号丢失！", inDialog = true, x = 150f, y = 710f),
        )
        val pageText = "您已成功注册！ 账号： QMJU872 密码： 809954 请截图保存，防止账号丢失！"
        // 证明旧逻辑按节点顺序平铺会错配：账号被提取成 809954
        val flat = nodes.joinToString("\n") { it.text }
        val rules = Rules()
        val old = TextMatcher.extractByRegexes(flat, rules.claim.popup.accountRegex, rules.claim.popup.passwordRegex)
        assertEquals("809954", old.account)
        assertFalse(old.complete)

        val withVisual = PageSnapshot(
            pageText = pageText,
            dialogText = "您已成功注册！\n账号： QMJU872\n密码： 809954\n请截图保存，防止账号丢失！",
            nodes = nodes, finalUrl = "https://demo.example/", viewportWidth = 1080f, viewportHeight = 1920f,
        )
        assertTrue("视觉顺序 dialogText 可立即识别弹窗", PopupRecognizer.isVisible(withVisual, rules))
        val d1 = PopupRecognizer.extract(withVisual, rules)
        assertTrue(d1.complete)
        assertEquals("QMJU872", d1.account)
        assertEquals("809954", d1.initPassword)
    }

    @Test
    fun `kotlin visual line fallback pairs parent value with child label when dialogText missing`() {
        val nodes = listOf(
            node(1, text = "您已成功注册！", inDialog = true, x = 150f, y = 540f),
            node(2, text = "QMJU872", inDialog = true, x = 150f, y = 600f, w = 760f),
            node(3, text = "账号：", inDialog = true, x = 150f, y = 600f, w = 120f),
            node(4, text = "809954", inDialog = true, x = 150f, y = 650f, w = 760f),
            node(5, text = "密码：", inDialog = true, x = 150f, y = 650f, w = 120f),
            node(6, text = "请截图保存，防止账号丢失！", inDialog = true, x = 150f, y = 710f),
        )
        val snap = PageSnapshot(
            pageText = "您已成功注册！ 账号： QMJU872 密码： 809954 请截图保存，防止账号丢失！",
            nodes = nodes, finalUrl = "https://demo.example/", viewportWidth = 1080f, viewportHeight = 1920f,
        )
        assertTrue(PopupRecognizer.isVisible(snap, Rules()))
        val d = PopupRecognizer.extract(snap, Rules())
        assertTrue(d.complete)
        assertEquals("QMJU872", d.account)
        assertEquals("809954", d.initPassword)
    }

    @Test
    fun `popup extraction is limited to dialog nodes and ignores residual page text`() {
        val snap = snap(
            popupNodes(),
            pageText = "我的 旧账号 old_user_999 密码 OldPass@999 请登录 您已成功注册！ 账号： QMJU872 密码： 809954",
        )
        val info = PopupRecognizer.info(snap, Rules())
        assertTrue(info.visible)
        assertTrue(info.text.contains("您已成功注册！"))
        assertFalse("弹窗文本不应混入弹窗外的旧账号", info.text.contains("old_user_999"))
        val d = PopupRecognizer.extract(snap, Rules())
        assertTrue(d.complete)
        assertEquals("QMJU872", d.account)
        assertEquals("809954", d.initPassword)
    }

    @Test
    fun `announcement dialog without real credentials is not distribution popup`() {
        val nodes = listOf(
            node(1, text = "歪歪漫画", inDialog = true, x = 150f, y = 540f, w = 760f),
            node(2, text = "备用网址：yymh1627.com", inDialog = true, x = 150f, y = 600f, w = 760f),
            node(3, text = "永久邮箱：service@example.com", inDialog = true, x = 150f, y = 650f, w = 760f),
            node(4, text = "在线客服：请点击右下方【账号】-【在线客服】", inDialog = true, x = 150f, y = 700f, w = 760f),
            node(5, text = "我已截图", tag = "button", clickable = true, inDialog = true, x = 180f, y = 780f, w = 700f, h = 52f),
            node(6, text = "", tag = "span", role = "button", className = "popup-close", clickable = true, inDialog = true, x = 880f, y = 515f, w = 40f, h = 40f),
        )
        val snap = snap(
            nodes,
            pageText = "漫画 热门漫画 备用网址 永久邮箱 在线客服 请点击右下方【账号】-【在线客服】 请登录 密码：请登录 我已截图",
        )
        val info = PopupRecognizer.info(snap, Rules())
        assertFalse("V1.013：公告框只有账号关键词/标题、没有真实账密值，不算分发弹窗", info.visible)
        assertFalse(info.complete)
        assertFalse(PopupRecognizer.isVisible(snap, Rules()))
        val d = PopupRecognizer.extract(snap, Rules())
        assertFalse(d.complete)
        assertFalse("不得把公告客服文案当成账号值", d.anyFound)
    }

    @Test
    fun `popup with only account in dialog does not fall back to password outside dialog`() {
        val nodes = listOf(
            node(1, text = "您已成功注册！", inDialog = true, x = 150f, y = 540f),
            node(2, text = "账号：", inDialog = true, x = 150f, y = 600f, w = 120f),
            node(3, text = "QMJU872", inDialog = true, x = 300f, y = 600f, w = 220f),
        )
        val snap = snap(nodes, pageText = "旧页面 密码 OldPass@999 请截图保存")
        val d = PopupRecognizer.extract(snap, Rules())
        assertEquals("QMJU872", d.account)
        assertEquals(null, d.initPassword)
        assertFalse(d.complete)
    }

    @Test
    fun `popup without dialog class is recognized by strong page marker and complete credentials`() {
        val plain = listOf(
            node(1, text = "您已成功注册！", x = 100f, y = 300f),
            node(2, text = "账号： QMJU872", x = 100f, y = 360f),
            node(3, text = "密码： 809954", x = 100f, y = 420f),
            node(4, text = "请截图保存，防止账号丢失！", x = 100f, y = 480f),
        )
        val snap = snap(plain, pageText = "您已成功注册！ 账号： QMJU872 密码： 809954 请截图保存，防止账号丢失！")
        assertTrue(PopupRecognizer.isVisible(snap, Rules()))
        val d = PopupRecognizer.extract(snap, Rules())
        assertTrue(d.complete)
        assertEquals("QMJU872", d.account)
        assertEquals("809954", d.initPassword)
    }

    @Test
    fun `login page with account and password labels but no strong marker is not a popup`() {
        val login = listOf(
            node(1, text = "登录", tag = "div", x = 100f, y = 40f),
            node(2, tag = "input", type = "text", editable = true, label = "请输入帐号 / 手机号", x = 100f, y = 400f, w = 860f, h = 50f),
            node(3, tag = "input", type = "password", editable = true, label = "请输入密码", x = 100f, y = 480f, w = 860f, h = 50f),
            node(4, text = "登录", tag = "button", clickable = true, x = 100f, y = 600f, w = 860f, h = 50f),
        )
        val snap = snap(login, pageText = "登录 请输入帐号 / 手机号 请输入密码 切换为手机登录 没有帐号？注册帐号")
        assertFalse(PopupRecognizer.isVisible(snap, Rules()))
        assertFalse(PopupRecognizer.isAutoLoggedIn(snap, Rules()))
        assertFalse("登录页有账号/密码标签但没有成功注册标记，OCR 也不能当弹窗", PopupRecognizer.textLooksLikePopup(snap.pageText, Rules()))
    }

    @Test
    fun `close candidates prefer top right small icon and never pick long text button`() {
        val snap = snap(popupNodes())
        val picks = PopupRecognizer.closeCandidates(snap, Rules())
        assertTrue(picks.isNotEmpty())
        val top = picks.first()
        assertEquals(10, top.node.id)
        assertEquals("class=popup-close", top.strategy)
        assertFalse("不能把「我已截图」当关闭按钮", picks.any { it.node.id == 7 })
        assertTrue(picks.none { it.node.text.contains("我已截图") })
    }

    @Test
    fun `close candidates prefer aria label and ignore large dialog container`() {
        val nodes = popupNodes(includeIcon = false) + listOf(
            node(20, text = "", label = "关闭", tag = "button", clickable = true, inDialog = true, x = 880f, y = 515f, w = 40f, h = 40f),
            node(21, text = "", tag = "div", className = "popup-box", clickable = true, inDialog = true, x = 100f, y = 480f, w = 880f, h = 420f),
        )
        val picks = PopupRecognizer.closeCandidates(snap(nodes), Rules())
        assertTrue(picks.isNotEmpty())
        assertEquals(20, picks.first().node.id)
        assertTrue(picks.first().strategy.contains("aria/title/alt=关闭"))
        assertFalse("大面积卡片容器不能当关闭按钮", picks.any { it.node.id == 21 })
    }

    @Test
    fun `close candidates ignore occluded or offscreen icons`() {
        val nodes = popupNodes().map {
            if (it.id == 10 || it.id == 11) it.copy(inViewport = false, obscured = true) else it
        }
        val picks = PopupRecognizer.closeCandidates(snap(nodes), Rules())
        assertTrue("被遮挡/视口外的小叉不应作为候选", picks.isEmpty())
    }

    @Test
    fun `ocr popup text extraction and marker check`() {
        val text = "您已成功注册！\n账号：QMJU872\n密码：809954\n请截图保存，防止账号丢失！"
        assertTrue(PopupRecognizer.textLooksLikePopup(text, Rules()))
        val d = PopupRecognizer.extractFromText(text, Rules())
        assertTrue(d.complete)
        assertEquals("QMJU872", d.account)
        assertEquals("809954", d.initPassword)
        assertTrue(d.hasMarker)
        assertFalse(PopupRecognizer.textLooksLikePopup("登录 忘记密码", Rules()))
    }

    @Test
    fun `password inputs sort top to bottom and ignore readonly account and dialog password`() {
        val nodes = listOf(
            node(1, tag = "input", type = "text", editable = true, label = "账号", x = 80f, y = 220f, w = 900f, h = 52f),
            node(2, tag = "input", type = "password", editable = true, x = 80f, y = 420f, w = 900f, h = 52f),
            node(3, tag = "input", type = "password", editable = true, x = 80f, y = 330f, w = 900f, h = 52f),
            node(4, tag = "input", type = "password", editable = true, inDialog = true, x = 80f, y = 500f, w = 900f, h = 52f),
            node(5, tag = "input", type = "password", editable = false, x = 80f, y = 520f, w = 900f, h = 52f),
        )
        val inputs = PopupRecognizer.passwordInputs(snap(nodes))
        assertEquals(listOf(3, 2), inputs.map { it.id })
        assertTrue(PopupRecognizer.isChangePasswordPage(snap(nodes), Rules()))
    }

    @Test
    fun `change password page requires two password inputs or markers with one`() {
        val oneInput = snap(
            listOf(
                node(1, text = "修改账户密码", x = 100f, y = 100f),
                node(2, tag = "input", type = "password", editable = true, x = 80f, y = 420f, w = 900f, h = 52f),
            ),
            pageText = "修改账户密码 首次修改将使用本机保存的原密码",
        )
        assertTrue(PopupRecognizer.isChangePasswordPage(oneInput, Rules()))
        val noInput = snap(
            listOf(node(1, text = "修改账户密码", x = 100f, y = 100f)),
            pageText = "修改账户密码 首次修改将使用本机保存的原密码",
        )
        assertFalse(PopupRecognizer.isChangePasswordPage(noInput, Rules()))
    }

    @Test
    fun `change password success detects transient toast node and page text`() {
        val withToast = snap(
            listOf(
                node(1, text = "修改账户密码", x = 100f, y = 100f),
                node(2, text = "修改成功", className = "toast", x = 420f, y = 700f, w = 240f, h = 60f),
            ),
            pageText = "修改账户密码 确认修改",
        )
        assertTrue(PopupRecognizer.isChangePasswordSuccess(withToast, Rules()))
        val plain = snap(listOf(node(1, text = "修改账户密码")), pageText = "修改账户密码 确认修改")
        assertFalse(PopupRecognizer.isChangePasswordSuccess(plain, Rules()))
    }

    @Test
    fun `auto logged in requires logged in marker and no logged out hint or password input`() {
        val loggedIn = snap(
            listOf(
                node(1, text = "mock_user_001", x = 40f, y = 120f),
                node(2, text = "系统设置 ›", tag = "a", clickable = true, x = 0f, y = 400f, w = 1080f, h = 56f),
                node(3, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 900f, w = 920f, h = 52f),
            ),
            pageText = "mock_user_001 密码：****** 任务中心 系统设置 退出登录 首页 我的",
        )
        assertTrue(PopupRecognizer.isAutoLoggedIn(loggedIn, Rules()))
        assertFalse("已登录我的页不是未登录状态", PopupRecognizer.isLoggedOutOnMine(loggedIn, Rules()))
        val comicHome = snap(
            listOf(
                node(1, text = "首页", tag = "a", clickable = true, inBar = true, x = 0f, y = 1850f, w = 540f, h = 56f),
                node(2, text = "我的", tag = "a", clickable = true, inBar = true, x = 540f, y = 1850f, w = 540f, h = 56f),
            ),
            pageText = "漫画 热门漫画 最近更新 首页 我的",
        )
        assertFalse("漫画首页没有任何登录标志，不能判定已登录", PopupRecognizer.isAutoLoggedIn(comicHome, Rules()))
        assertFalse("漫画首页无登录标志也不能当我的页未登录失败", PopupRecognizer.isLoggedOutOnMine(comicHome, Rules()))
        val loggedOutSameMenu = snap(
            listOf(
                node(1, text = "请登录", x = 40f, y = 120f),
                node(2, text = "系统设置 ›", tag = "a", clickable = true, x = 0f, y = 400f, w = 1080f, h = 56f),
                node(3, text = "我的", tag = "a", clickable = true, inBar = true, x = 900f, y = 1850f, w = 180f, h = 56f),
            ),
            pageText = "请登录 密码：请登录 系统设置 任务中心 首页 我的",
        )
        assertFalse("未登录我的页也带系统设置/任务中心，但有请登录就不算已登录", PopupRecognizer.isAutoLoggedIn(loggedOutSameMenu, Rules()))
        assertTrue(PopupRecognizer.isLoggedOutOnMine(loggedOutSameMenu, Rules()))
        val loggedOutTaskOnly = snap(
            listOf(
                node(1, text = "任务中心", x = 40f, y = 300f),
                node(2, text = "我的", tag = "a", clickable = true, inBar = true, x = 900f, y = 1850f, w = 180f, h = 56f),
            ),
            pageText = "任务中心 首页 我的",
        )
        assertFalse("只有任务中心、没有退出登录，不能判定已登录", PopupRecognizer.isAutoLoggedIn(loggedOutTaskOnly, Rules()))
        val settingsOnly = snap(
            listOf(
                node(1, text = "任务中心", x = 40f, y = 300f),
                node(2, text = "系统设置 ›", tag = "a", clickable = true, x = 0f, y = 400f, w = 1080f, h = 56f),
                node(3, text = "我的", tag = "a", clickable = true, inBar = true, x = 900f, y = 1850f, w = 180f, h = 56f),
            ),
            pageText = "任务中心 系统设置 绑定手机 常见问题 加入代理 首页 我的",
        )
        assertFalse("未登录我的页也显示系统设置/任务中心，没有退出登录不能判定已登录", PopupRecognizer.isAutoLoggedIn(settingsOnly, Rules()))
        val withPwd = snap(
            loggedIn.nodes + node(4, tag = "input", type = "password", editable = true, x = 80f, y = 500f, w = 900f, h = 50f),
            pageText = loggedIn.pageText,
        )
        assertFalse(PopupRecognizer.isAutoLoggedIn(withPwd, Rules()))
    }
}