package com.qyl.accountgrabber.recognition

import com.qyl.accountgrabber.model.PageNode
import com.qyl.accountgrabber.model.PageRect
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 通用登录/退出/切换识别单元测试（对照《登录与账号切换通用适配参考》§5/§6） */
class AuthRecognitionTest {

    private val rules = Rules()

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
        disabled: Boolean = false,
        clipped: Boolean = false,
        obscured: Boolean = false,
        className: String = "",
        role: String = "",
        inputValue: String = "",
    ): PageNode = PageNode(
        id = id, text = text, label = label, tag = tag, type = type,
        className = className, role = role, checked = checked, inDialog = inDialog,
        clickable = clickable, clipped = clipped, obscured = obscured, inBar = inBar,
        rect = PageRect(x, y, w, h), visible = true, enabled = !disabled,
        editable = editable, inputValue = inputValue, inViewport = inViewport,
    )

    private fun pwdNode(id: Int, y: Float = 500f, x: Float = 100f, inViewport: Boolean = true) =
        node(id, tag = "input", type = "password", editable = true, x = x, y = y, inViewport = inViewport)

    private fun snap(nodes: List<PageNode>, pageText: String = nodes.joinToString(" ") { it.text }, vh: Float = 1920f) =
        PageSnapshot(pageText = pageText, nodes = nodes, finalUrl = "https://demo.example/me", viewportWidth = 1080f, viewportHeight = vh)

    // ---------------- 密码框 / 账号框 ----------------

    @Test
    fun `password input filters offscreen hidden form`() {
        val visible = pwdNode(1, y = 500f)
        val hidden = pwdNode(2, y = 500f, x = -9999f, inViewport = false)
        val pick = AuthRecognizer.findPasswordInput(snap(listOf(hidden, visible)))
        assertTrue(pick.ok)
        assertEquals(1, pick.node!!.id)
    }

    @Test
    fun `only offscreen password input is treated as missing`() {
        val hidden = pwdNode(1, x = -9999f, inViewport = false)
        val pick = AuthRecognizer.findPasswordInput(snap(listOf(hidden)))
        assertFalse(pick.ok)
        assertEquals("PASSWORD_OFFSCREEN", pick.reason)
    }

    @Test
    fun `two visible password inputs are ambiguous`() {
        val pick = AuthRecognizer.findPasswordInput(snap(listOf(pwdNode(1, y = 500f), pwdNode(2, y = 600f))))
        assertFalse(pick.ok)
        assertTrue(pick.ambiguous)
    }

    @Test
    fun `account input prefers account word near password over plain input`() {
        val pwd = pwdNode(10, y = 500f)
        val plain = node(1, tag = "input", editable = true, x = 100f, y = 760f) // 密码框下方、无关键词
        val account = node(2, tag = "input", editable = true, label = "请输入帐号 / 手机号", x = 100f, y = 420f)
        val pick = AuthRecognizer.findAccountInput(snap(listOf(pwd, plain, account)), rules, pwd)
        assertTrue(pick.ok)
        assertEquals(2, pick.node!!.id)
    }

    @Test
    fun `account input prefers the candidate closer to password`() {
        val pwd = pwdNode(10, y = 500f)
        val farAccount = node(1, tag = "input", editable = true, label = "请输入帐号", x = 100f, y = 120f) // 距密码框 332px，不在同组
        val nearAccount = node(2, tag = "input", editable = true, label = "用户名", x = 100f, y = 420f)
        val pick = AuthRecognizer.findAccountInput(snap(listOf(pwd, farAccount, nearAccount)), rules, pwd)
        assertTrue(pick.ok)
        assertEquals(2, pick.node!!.id)
    }

    @Test
    fun `two identical account inputs are ambiguous`() {
        val pwd = pwdNode(10, y = 500f)
        val a = node(1, tag = "input", editable = true, label = "请输入帐号", x = 100f, y = 420f)
        val b = node(2, tag = "input", editable = true, label = "请输入帐号", x = 100f, y = 420f)
        val pick = AuthRecognizer.findAccountInput(snap(listOf(pwd, a, b)), rules, pwd)
        assertFalse(pick.ok)
        assertTrue(pick.ambiguous)
    }

    @Test
    fun `verify code input is not picked as account input`() {
        val pwd = pwdNode(10, y = 500f)
        val code = node(1, tag = "input", editable = true, label = "请输入验证码", x = 100f, y = 580f)
        val pick = AuthRecognizer.findAccountInput(snap(listOf(pwd, code)), rules, pwd)
        assertFalse(pick.ok)
    }

    // ---------------- 登录按钮 ----------------

    @Test
    fun `login button excludes header login switch-to-phone link and register link`() {
        val pwd = pwdNode(10, y = 500f)
        val headerLogin = node(1, text = "登录", tag = "a", clickable = true, x = 900f, y = 20f, w = 80f, h = 40f, inBar = true)
        val switchPhone = node(2, text = "切换为手机登录", tag = "a", clickable = true, x = 350f, y = 620f, w = 320f, h = 40f)
        val register = node(3, text = "没有帐号？注册帐号", tag = "a", clickable = true, x = 350f, y = 780f, w = 360f, h = 40f)
        val submit = node(4, text = "登录", tag = "button", clickable = true, x = 100f, y = 680f, w = 800f, h = 50f)
        val pick = AuthRecognizer.findLoginButton(snap(listOf(pwd, headerLogin, switchPhone, register, submit)), rules, pwd)
        assertTrue(pick.ok)
        assertEquals(4, pick.node!!.id)
    }

    @Test
    fun `login button recognizes uni-button below the fold via loose pool`() {
        val pwd = pwdNode(10, y = 300f)
        val uniBtn = node(1, text = "登录", tag = "uni-button", className = "uni-button", clickable = true, x = 60f, y = 1500f, w = 960f, h = 52f, inViewport = false)
        val pick = AuthRecognizer.findLoginButton(snap(listOf(pwd, uniBtn), vh = 1200f), rules, pwd)
        assertTrue("期望折叠下方的 uni-button 仍被识别，实际 ${pick.reason}", pick.ok)
        assertEquals(1, pick.node!!.id)
    }

    @Test
    fun `placeholder-labelled inputs in strict pool must not block loose uni-button fallback`() {
        // 真机回归：账号/密码输入框带 placeholder（label 非空）会进入严格池但得分为 -1000，
        // 修复前严格池非空 => 不回退 loose 池 => 报 NO_LOGIN_BUTTON
        val acc = node(9, label = "请输入帐号 / 手机号", tag = "input", type = "text", editable = true, clickable = true, x = 24f, y = 340f, w = 384f, h = 44f)
        val pwd = node(10, label = "请输入密码", tag = "input", type = "password", editable = true, clickable = true, x = 24f, y = 393f, w = 384f, h = 44f)
        val hiddenBtn = node(17, text = "登录", tag = "button", type = "submit", clickable = true, x = -9999f, y = 118f, w = 320f, h = 47f, inViewport = false)
        val uniBtn = node(12, text = "登录", tag = "uni-button", className = "uni-button", clickable = true, x = 24f, y = 1396f, w = 384f, h = 50f, inViewport = false)
        val pick = AuthRecognizer.findLoginButton(snap(listOf(acc, pwd, hiddenBtn, uniBtn), vh = 768f), rules, pwd)
        assertTrue("期望选中折叠下方 uni-button，实际 ${pick.reason}", pick.ok)
        assertEquals(12, pick.node!!.id)
    }

    @Test
    fun `only inputs with placeholders and no login button returns NO_LOGIN_BUTTON`() {
        val acc = node(9, label = "请输入帐号 / 手机号", tag = "input", type = "text", editable = true, clickable = true, x = 24f, y = 340f, w = 384f, h = 44f)
        val pwd = node(10, label = "请输入密码", tag = "input", type = "password", editable = true, clickable = true, x = 24f, y = 393f, w = 384f, h = 44f)
        val pick = AuthRecognizer.findLoginButton(snap(listOf(acc, pwd)), rules, pwd)
        assertFalse(pick.ok)
        assertEquals("NO_LOGIN_BUTTON", pick.reason)
    }

    @Test
    fun `action button ignores tip text containing earlier keyword and picks clickable submit`() {
        // 真机回归：uni 改密页提示“首次修改将使用本机保存的原密码”含“保存”，
        // 旧 findButton 按关键词顺序会选中提示文字而点空，必须选到“确认修改”按钮
        val title = node(1, text = "修改帐户密码", tag = "span")
        val note = node(5, text = "首次修改将使用本机保存的原密码", tag = "div")
        val submit = node(6, text = "确认修改", tag = "button", className = "uni-button", clickable = true, x = 24f, y = 500f, w = 380f, h = 50f)
        val submitWords = listOf("确定", "保存", "修改", "提交")
        val s = snap(listOf(title, note, submit))
        assertEquals(5, FieldAssociator.findButton(s, submitWords, rules = rules.normalize)!!.id) // 旧行为：提示文字抢走
        val picked = FieldAssociator.findActionButton(s, submitWords, rules = rules.normalize)
        assertNotNull(picked)
        assertEquals(6, picked!!.id)
    }

    @Test
    fun `two equal login buttons are ambiguous`() {
        val pwd = pwdNode(10, y = 300f)
        val b1 = node(1, text = "登录", tag = "button", clickable = true, x = 100f, y = 700f, w = 800f, h = 50f)
        val b2 = node(2, text = "登录", tag = "button", clickable = true, x = 100f, y = 700f, w = 800f, h = 50f)
        val pick = AuthRecognizer.findLoginButton(snap(listOf(pwd, b1, b2)), rules, pwd)
        assertFalse(pick.ok)
        assertTrue(pick.ambiguous)
    }

    @Test
    fun `input submit login button gets recognized`() {
        val pwd = pwdNode(10, y = 300f)
        val submit = node(1, text = "", inputValue = "登 录", tag = "input", type = "submit", clickable = true, x = 100f, y = 700f, w = 800f, h = 50f)
        val pick = AuthRecognizer.findLoginButton(snap(listOf(pwd, submit)), rules, pwd)
        assertTrue(pick.ok)
        assertEquals(1, pick.node!!.id)
    }

    // ---------------- 退出 / 弹层 / 分层导航 ----------------

    @Test
    fun `page logout ignores bare quit and danger words and prefers logout text`() {
        val bareQuit = node(1, text = "退出", tag = "button", clickable = true, x = 100f, y = 700f)
        val danger = node(2, text = "注销账号", tag = "button", clickable = true, x = 100f, y = 800f)
        val real = node(3, text = "退出登录", tag = "button", clickable = true, x = 100f, y = 1500f)
        val pick = AuthRecognizer.findPageLogout(snap(listOf(bareQuit, danger, real)), rules)
        assertNotNull(pick)
        assertEquals(3, pick!!.id)
        // 仅裸“退出/注销”时不得命中
        assertNull(AuthRecognizer.findPageLogout(snap(listOf(bareQuit, node(4, text = "注销", clickable = true, y = 900f))), rules))
    }

    @Test
    fun `offscreen logout button is not treated as page-level candidate until scrolled`() {
        val off = node(1, text = "退出登录", tag = "button", clickable = true, x = 100f, y = 2300f, inViewport = false)
        assertNull(AuthRecognizer.findPageLogout(snap(listOf(off)), rules))
    }

    @Test
    fun `page logout accepts clickable exact button inside misclassified dialog but rejects dialog title text`() {
        // 整页被误判 inDialog 时，可点击的精确“退出登录”按钮仍然可以点；同文案标题（不可点击）不能当按钮
        val title = node(1, text = "退出登录", inDialog = true, x = 100f, y = 500f)
        val button = node(2, text = "退出登录", tag = "uni-button", clickable = true, inDialog = true, x = 80f, y = 1500f, w = 920f, h = 56f)
        val pick = AuthRecognizer.findPageLogout(snap(listOf(title, button)), rules)
        assertNotNull(pick)
        assertEquals(2, pick!!.id)
        assertNull(AuthRecognizer.findPageLogout(snap(listOf(title)), rules))
    }

    @Test
    fun `page logout accepts exact clickable obscured button in viewport`() {
        // V1.07 回归：真实站点退出按钮命中=1，vp=true/clk=true 但 obs=true；应返回节点交给 DOM click 兜底
        val masked = node(7, text = "退出登录", tag = "uni-button", clickable = true, x = 80f, y = 1200f, w = 920f, h = 56f)
            .copy(obscured = true, obscuredBy = "div.uni-mask[pos=fixed,z=999,pe=auto,txt=]")
        val pick = AuthRecognizer.findPageLogout(snap(listOf(masked)), rules)
        assertNotNull(pick)
        assertEquals(7, pick!!.id)
        assertTrue(pick.obscured)
        // 不可点击的文字 / 视口外节点即使被遮挡也不能作为页面级退出
        assertNull(AuthRecognizer.findPageLogout(snap(listOf(masked.copy(clickable = false, tag = "div"))), rules))
        assertNull(AuthRecognizer.findPageLogout(snap(listOf(masked.copy(inViewport = false))), rules))
    }

    @Test
    fun `logout target anywhere finds offscreen clickable logout and never picks switch account`() {
        val switchCell = node(1, text = "更换帐号 ›", tag = "a", clickable = true, x = 0f, y = 300f, w = 1080f, h = 56f)
        val offscreen = node(2, text = "退出登录", tag = "uni-button", clickable = true, x = 80f, y = 2300f, w = 920f, h = 56f, inViewport = false)
        val pick = AuthRecognizer.findLogoutTargetAnywhere(snap(listOf(switchCell, offscreen)), rules)
        assertNotNull(pick)
        assertEquals(2, pick!!.id)
        assertNull(AuthRecognizer.findLogoutTargetAnywhere(snap(listOf(switchCell)), rules))
    }

    @Test
    fun `dialog confirm only accepts in-dialog confirm in logout context and rejects danger`() {
        val cancel = node(1, text = "取消", tag = "button", clickable = true, inDialog = true, x = 100f, y = 1000f, w = 300f)
        val delete = node(2, text = "注销账号", tag = "button", clickable = true, inDialog = true, x = 500f, y = 1000f, w = 300f)
        val okBtn = node(3, text = "确定", tag = "button", clickable = true, inDialog = true, x = 500f, y = 1100f, w = 300f)
        val pageBtn = node(4, text = "退出登录", tag = "button", clickable = true, x = 100f, y = 700f, w = 800f)
        val dialogText = node(5, text = "确定退出当前账号吗？", inDialog = true, x = 120f, y = 900f, w = 800f)
        val pick = AuthRecognizer.dialogConfirmButton(snap(listOf(cancel, delete, okBtn, pageBtn, dialogText)), rules)
        assertTrue(pick.ok)
        assertEquals(3, pick.node!!.id)
    }

    @Test
    fun `dialog without logout context is ignored`() {
        val dialogText = node(5, text = "发现新版本，是否立即更新？", inDialog = true, y = 900f)
        val okBtn = node(3, text = "确定", tag = "button", clickable = true, inDialog = true, y = 1000f)
        val pick = AuthRecognizer.dialogConfirmButton(snap(listOf(dialogText, okBtn)), rules)
        assertFalse(pick.ok)
        assertEquals("DIALOG_NOT_LOGOUT_CONTEXT", pick.reason)
    }

    @Test
    fun `dialog confirm text fallback finds uni-modal ok button when nodes are not marked inDialog`() {
        // 真实站点 uni.showModal 节点 inDialog=false，页面文本为「退出当前帐户？ 取消 确定」
        val pageLogout = node(1, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 920f)
        val title = node(2, text = "退出当前帐户？", x = 180f, y = 760f, w = 720f)
        val cancel = node(3, text = "取消", tag = "div", className = "uni-modal__btn uni-modal__btn_default", clickable = false, x = 120f, y = 900f, w = 400f)
        val okBtn = node(4, text = "确定", tag = "div", className = "uni-modal__btn uni-modal__btn_primary", clickable = false, x = 560f, y = 900f, w = 400f)
        val s = PageSnapshot(
            pageText = "提示 退出当前帐户？ 取消 确定 mock_user 退出登录 首页 我的",
            nodes = listOf(pageLogout, title, cancel, okBtn),
            finalUrl = "https://demo.example/user/index",
            title = "帐号",
        )
        val pick = AuthRecognizer.dialogConfirmButton(s, rules)
        assertTrue("应识别未标记 inDialog 的确定按钮", pick.ok)
        assertEquals(4, pick.node!!.id)
        assertEquals("OK_TEXT_MODAL", pick.reason)
    }

    @Test
    fun `dialog confirm text fallback ignores unrelated cancel-ok modal`() {
        val okBtn = node(4, text = "确定", tag = "div", clickable = false, x = 560f, y = 900f, w = 400f)
        val s = PageSnapshot(
            pageText = "发现新版本 是否立即更新？ 取消 确定",
            nodes = listOf(okBtn),
            finalUrl = "https://demo.example/me",
            title = "我的",
        )
        val pick = AuthRecognizer.dialogConfirmButton(s, rules)
        assertFalse(pick.ok)
        assertEquals("DIALOG_NOT_LOGOUT_CONTEXT", pick.reason)
    }

    @Test
    fun `dialog confirm supports traditional english and custom labels without inDialog`() {
        listOf("確定", "OK", "确认退出", "退出当前帐户").forEach { label ->
            val pageLogout = node(1, text = "退出登录", tag = "button", clickable = true, obscured = true, x = 80f, y = 1200f, w = 920f)
            val cancel = node(2, text = "取消", tag = "div", className = "uni-modal__btn uni-modal__btn_default", x = 120f, y = 900f, w = 400f)
            val okBtn = node(3, text = label, tag = "div", className = "uni-modal__btn uni-modal__btn_primary", x = 560f, y = 900f, w = 400f)
            val s = PageSnapshot(
                pageText = "提示 退出当前帐户？ 取消 $label 退出登录 首页 我的",
                nodes = listOf(pageLogout, cancel, okBtn),
                finalUrl = "https://demo.example/user/index",
                title = "帐号",
            )
            val pick = AuthRecognizer.dialogConfirmButton(s, rules)
            assertTrue("$label 应识别为确认按钮", pick.ok)
            assertEquals("$label 应选确认按钮而不是取消/背景退出入口", 3, pick.node!!.id)
            assertEquals("OK_TEXT_MODAL", pick.reason)
        }
    }

    @Test
    fun `dialog confirm structural fallback picks rightmost non cancel button with unknown label`() {
        val title = node(5, text = "退出当前帐户？", inDialog = true, x = 120f, y = 800f)
        val cancel = node(1, text = "取消", inDialog = true, clickable = true, x = 120f, y = 900f, w = 300f)
        val left = node(2, text = "再想想", inDialog = true, clickable = true, x = 460f, y = 900f, w = 300f)
        val right = node(3, text = "立即处理", inDialog = true, clickable = true, x = 760f, y = 900f, w = 300f)
        val pick = AuthRecognizer.dialogConfirmButton(snap(listOf(title, cancel, left, right)), rules)
        assertTrue(pick.ok)
        assertEquals("未知文案时排除取消并选同一行最右侧主按钮", 3, pick.node!!.id)
    }

    @Test
    fun `dialog confirm accepts clipped confirm button and never picks cancel close`() {
        val close = node(1, text = "关闭", inDialog = true, clickable = true, x = 100f, y = 900f)
        val cancel = node(2, text = "Cancel", inDialog = true, clickable = true, x = 240f, y = 900f)
        val okBtn = node(3, text = "確定", inDialog = true, clickable = true, clipped = true, x = 560f, y = 900f)
        val title = node(4, text = "退出当前帳號？", inDialog = true, y = 760f)
        val pick = AuthRecognizer.dialogConfirmButton(snap(listOf(close, cancel, okBtn, title)), rules)
        assertTrue(pick.ok)
        assertEquals(3, pick.node!!.id)
        assertEquals("OK", pick.reason)
    }

    @Test
    fun `dialog confirm detects logout context from obscured logout plus cancel and confirm words`() {
        val pageLogout = node(1, text = "退出登录", tag = "button", clickable = true, obscured = true, x = 80f, y = 1200f, w = 920f)
            .copy(obscuredBy = "div.uni-mask[pos=fixed,z=999,pe=auto,txt=]")
        val cancel = node(2, text = "取消", className = "uni-modal__btn uni-modal__btn_default", x = 120f, y = 900f, w = 400f)
        val okBtn = node(3, text = "OK", className = "uni-modal__btn uni-modal__btn_primary", x = 560f, y = 900f, w = 400f)
        val s = PageSnapshot(
            pageText = "退出登录 首页 我的 取消 OK",
            nodes = listOf(pageLogout, cancel, okBtn),
            finalUrl = "https://demo.example/user/index",
            title = "帐号",
        )
        assertTrue(AuthRecognizer.isLogoutConfirmContext(s))
        val pick = AuthRecognizer.dialogConfirmButton(s, rules)
        assertTrue(pick.ok)
        assertEquals(3, pick.node!!.id)
    }

    @Test
    fun `dialog failure diagnostic lists context mask text and button candidates`() {
        val pageLogout = node(1, text = "退出登录", tag = "button", clickable = true, obscured = true, x = 80f, y = 1200f)
            .copy(obscuredBy = "div.uni-mask[pos=fixed,z=999,pe=auto,txt=]")
        val cancel = node(2, text = "取消", inDialog = true, clickable = true, x = 120f, y = 900f)
        val custom = node(3, text = "继续操作", inDialog = true, clickable = true, x = 560f, y = 900f)
        val s = PageSnapshot(
            pageText = "提示 退出当前帐户？ 取消 继续操作 退出登录 首页 我的",
            nodes = listOf(pageLogout, cancel, custom),
            finalUrl = "https://demo.example/user/index",
            title = "帐号",
        )
        val diag = AuthRecognizer.dialogFailureDiagnostic(s)
        assertTrue("应包含弹层语境: $diag", diag.contains("弹层语境=true"))
        assertTrue("应包含遮罩信息: $diag", diag.contains("uni-mask"))
        assertTrue("应包含页面文本片段: $diag", diag.contains("退出当前帐户"))
        assertTrue("应包含候选按钮: $diag", diag.contains("取消") && diag.contains("继续操作") && diag.contains("rect="))
    }

    @Test
    fun `nav action picks settings on me page then switch account on settings page`() {
        val settingsEntry = node(1, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 360f, w = 1080f, h = 56f)
        val task = node(2, text = "任务中心 ›", className = "cell", x = 0f, y = 150f, w = 1080f, h = 56f)
        val mePage = AuthRecognizer.findNavAction(snap(listOf(task, settingsEntry)), rules)
        assertTrue(mePage.ok)
        assertEquals("settings", mePage.reason)
        assertEquals(1, mePage.node!!.id)

        val pwdChange = node(10, text = "密码修改 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 120f, w = 1080f, h = 56f)
        val switchCell = node(11, text = "更换帐号 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 240f, w = 1080f, h = 56f)
        val findBack = node(12, text = "找回帐号 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 360f, w = 1080f, h = 56f)
        val settingsPage = snap(listOf(pwdChange, switchCell, findBack))
        val nav = AuthRecognizer.findNavAction(settingsPage, rules)
        assertTrue(nav.ok)
        assertEquals("switch", nav.reason)
        assertEquals(11, nav.node!!.id)
        // 已点过的类别不再重复点
        val afterVisited = AuthRecognizer.findNavAction(settingsPage, rules, visitedKinds = setOf("switch"))
        assertFalse("更换帐号已访问后，密码修改/找回帐号不应被当成退出或切换入口", afterVisited.ok)
    }

    @Test
    fun `nav action respects priority security before settings`() {
        val security = node(1, text = "账号与安全", tag = "a", clickable = true, x = 0f, y = 500f)
        val settings = node(2, text = "系统设置", tag = "a", clickable = true, x = 0f, y = 800f)
        val nav = AuthRecognizer.findNavAction(snap(listOf(settings, security)), rules)
        assertTrue(nav.ok)
        assertEquals("security", nav.reason)
        assertEquals(1, nav.node!!.id)
    }

    @Test
    fun `nav action ambiguous when two same-kind candidates tie`() {
        val s1 = node(1, text = "系统设置", tag = "a", clickable = true, x = 0f, y = 500f)
        val s2 = node(2, text = "设置", tag = "a", clickable = true, x = 0f, y = 500f)
        val nav = AuthRecognizer.findNavAction(snap(listOf(s1, s2)), rules)
        assertFalse(nav.ok)
        assertTrue(nav.ambiguous)
    }

    // ---------------- 挑战 / 报错 / 登录态 ----------------

    @Test
    fun `challenge detects slider code input sms and unchecked agreement`() {
        val slider = AuthRecognizer.challengeReason(snap(listOf(node(1, text = "请按住滑块，拖动到最右边"))), rules)
        assertTrue(slider != null && slider.startsWith("滑块验证"))

        val codeInput = node(2, tag = "input", editable = true, label = "请输入验证码", x = 100f, y = 600f)
        assertEquals("图形验证码", AuthRecognizer.challengeReason(snap(listOf(codeInput)), rules))

        val smsInput = node(3, tag = "input", editable = true, label = "请输入短信验证码", x = 100f, y = 600f)
        assertEquals("短信二次验证", AuthRecognizer.challengeReason(snap(listOf(smsInput)), rules))

        val agreeText = node(4, text = "我已阅读并同意《用户协议》和《隐私政策》", x = 60f, y = 900f)
        val unchecked = node(5, tag = "input", type = "checkbox", editable = true, checked = false, x = 30f, y = 900f, w = 20f, h = 20f)
        assertEquals("未勾选协议", AuthRecognizer.challengeReason(snap(listOf(agreeText, unchecked)), rules))
    }

    @Test
    fun `login error text is detected in viewport`() {
        val err = node(1, text = "账号或密码错误", x = 100f, y = 300f)
        assertEquals("账号或密码错误", AuthRecognizer.loginErrorText(snap(listOf(err)), rules))
    }

    @Test
    fun `login error text falls back to toast at page text tail when node filtered`() {
        val plain = node(1, text = "登录", tag = "uni-button", clickable = true, x = 100f, y = 500f)
        val s = snap(listOf(plain), "登录 请输入帐号 请输入密码 帐号或密码错误")
        assertEquals("帐号或密码错误", AuthRecognizer.loginErrorText(s, rules))
    }

    @Test
    fun `logged-out me page with settings menu and logout hint is not logged in`() {
        val nodes = listOf(
            node(1, text = "请登录", x = 40f, y = 120f),
            node(2, text = "密码：请登录", x = 40f, y = 170f),
            node(3, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 560f, w = 1080f, h = 56f),
            node(4, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true),
        )
        val s = snap(nodes, "请登录 密码：请登录 任务中心 系统设置 加入代理 首页 我的")
        assertFalse(AuthRecognizer.isLoggedIn(s, rules))
        assertTrue(AuthRecognizer.isLoggedOut(s, rules))
    }

    @Test
    fun `logged-in me page is logged in and not logged out`() {
        val nodes = listOf(
            node(1, text = "mock_user_001", x = 40f, y = 120f),
            node(2, text = "密码：******", x = 40f, y = 170f),
            node(3, text = "系统设置 ›", tag = "a", className = "cell", clickable = true, x = 0f, y = 560f, w = 1080f, h = 56f),
            node(4, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1300f, w = 920f, h = 52f),
        )
        val s = snap(nodes, "mock_user_001 密码 ****** 任务中心 系统设置 退出登录 首页 我的")
        assertTrue(AuthRecognizer.isLoggedIn(s, rules))
        assertFalse(AuthRecognizer.isLoggedOut(s, rules))
    }

    @Test
    fun `login page with real password form is logged out`() {
        val nodes = listOf(
            pwdNode(1, y = 500f),
            node(2, tag = "input", editable = true, label = "请输入帐号 / 手机号", x = 100f, y = 420f),
            node(3, text = "登录", tag = "uni-button", clickable = true, x = 60f, y = 700f, w = 960f, h = 52f),
            node(4, text = "切换为手机登录", tag = "a", clickable = true, x = 350f, y = 600f, w = 320f, h = 40f),
        )
        val s = snap(nodes, "登录 请输入帐号 / 手机号 请输入密码 切换为手机登录 没有帐号？注册帐号")
        assertTrue(AuthRecognizer.isLoggedOut(s, rules))
        assertFalse(AuthRecognizer.isLoggedIn(s, rules))
    }

    @Test
    fun `me tab and login entry are recognized`() {
        val me = node(1, text = "我的", tag = "a", clickable = true, x = 900f, y = 1860f, w = 180f, h = 56f, inBar = true)
        assertEquals(1, AuthRecognizer.findMeTab(snap(listOf(me)))!!.id)
        val entry = node(2, text = "请登录", tag = "a", clickable = true, x = 40f, y = 110f, w = 160f, h = 44f)
        assertEquals(2, AuthRecognizer.findLoginEntry(snap(listOf(entry)))!!.id)
        // “退出登录 / 登录其他账号”等不得当成登录入口
        val logout = node(3, text = "退出登录", tag = "button", clickable = true, x = 80f, y = 1200f, w = 900f, h = 50f)
        val other = node(4, text = "登录其他账号", tag = "a", clickable = true, x = 80f, y = 1300f, w = 300f, h = 50f)
        assertNull(AuthRecognizer.findLoginEntry(snap(listOf(logout, other))))
    }

    @Test
    fun `text normalize collapses full-width space and compact removes spaces`() {
        assertEquals("登 录", TextMatcher.normalize("登\u3000录"))
        assertEquals("登录", AuthTexts.compact("登 \u3000 录"))
    }
}