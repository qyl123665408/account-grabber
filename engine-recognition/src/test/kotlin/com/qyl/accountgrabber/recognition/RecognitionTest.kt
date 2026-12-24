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

class RecognitionTest {

    private val rules = Rules()

    private fun node(
        id: Int,
        text: String = "",
        label: String = "",
        tag: String = "div",
        rect: PageRect = PageRect(0f, 0f, 40f, 30f),
        editable: Boolean = false,
        type: String = "",
    ) = PageNode(id = id, text = text, label = label, tag = tag, rect = rect, editable = editable, type = type)

    // ---------------- 分发提取 ----------------

    @Test
    fun extract_standardChineseColon() {
        val d = TextMatcher.extractDistribution("已为您分配\n账号：user_01\n初始密码：Abcd@1234\n请妥善保存", rules)
        assertTrue(d.complete)
        assertEquals("user_01", d.account)
        assertEquals("Abcd@1234", d.initPassword)
        assertTrue(d.hasMarker)
    }

    @Test
    fun extract_asciiColonAndSpaces() {
        val d = TextMatcher.extractDistribution("账号:  tester.abc  密码 :  P@ssw0rd 结束", rules)
        assertEquals("tester.abc", d.account)
        assertEquals("P@ssw0rd", d.initPassword)
    }

    @Test
    fun extract_newlineBetweenLabelAndValue() {
        val d = TextMatcher.extractDistribution("用户名\nzhang_san\n密码\nInit#2026", rules)
        assertEquals("zhang_san", d.account)
        assertEquals("Init#2026", d.initPassword)
    }

    @Test
    fun extract_noColonWithSpaces() {
        val d = TextMatcher.extractDistribution("登录名 alice01 初始密码 Hello123", rules)
        assertEquals("alice01", d.account)
        assertEquals("Hello123", d.initPassword)
    }

    @Test
    fun extract_initialPassword_notMatchedAsLoginPasswordPrefix() {
        // "初始密码：X" 必须整体命中并取到 X，而不是被"密码"部分截断
        val d = TextMatcher.extractDistribution("账号：u_1001 初始密码：Zx9!kLm2", rules)
        assertEquals("u_1001", d.account)
        assertEquals("Zx9!kLm2", d.initPassword)
    }

    @Test
    fun extract_missingPassword_incomplete() {
        val d = TextMatcher.extractDistribution("账号：user_02 暂无其他信息", rules)
        assertEquals("user_02", d.account)
        assertNull(d.initPassword)
        assertFalse(d.complete)
    }

    @Test
    fun extract_nothingFound() {
        val d = TextMatcher.extractDistribution("欢迎访问本系统，请登录", rules)
        assertFalse(d.anyFound)
        assertFalse(d.complete)
    }

    @Test
    fun domRecognizer_fallsBackToNodesText() {
        val snap = PageSnapshot(
            pageText = "已为您分配",
            nodes = listOf(
                node(0, text = "账号：node_user"),
                node(1, text = "初始密码：NodePass9"),
            ),
        )
        val d = DomTextRecognizer().extractDistribution(snap, rules)
        assertTrue(d.complete)
        assertEquals("node_user", d.account)
        assertEquals("NodePass9", d.initPassword)
    }

    // ---------------- 关键词匹配优先级 ----------------

    @Test
    fun firstMatchedKeyword_respectsListOrder() {
        val text = "退出登录 系统设置"
        val k = TextMatcher.firstMatchedKeyword(text, listOf("系统设置", "退出登录"))
        assertEquals("系统设置", k)
        val k2 = TextMatcher.firstMatchedKeyword(text, listOf("个人中心", "退出登录", "系统设置"))
        assertEquals("退出登录", k2)
        assertNull(TextMatcher.firstMatchedKeyword(text, listOf("不存在")))
    }

    // ---------------- 标签-输入框关联 ----------------

    @Test
    fun associator_matchesLeftLabel_sameRow() {
        val snap = PageSnapshot(
            nodes = listOf(
                node(0, text = "账号", rect = PageRect(0f, 100f, 40f, 30f)),
                node(1, editable = true, tag = "input", rect = PageRect(50f, 95f, 200f, 40f)),
                node(2, text = "密码", rect = PageRect(0f, 200f, 40f, 30f)),
                node(3, editable = true, tag = "input", type = "password", rect = PageRect(50f, 195f, 200f, 40f)),
            ),
        )
        val acc = FieldAssociator.findInput(snap, rules.login.accountLabels, rules = rules.normalize)
        val pwd = FieldAssociator.findInput(snap, rules.login.passwordLabels, excludeIds = setOfNotNull(acc?.id), rules = rules.normalize)
        assertEquals(1, acc?.id)
        assertEquals(3, pwd?.id)
    }

    @Test
    fun associator_matchesPlaceholderAttr_first() {
        val snap = PageSnapshot(
            nodes = listOf(
                node(0, editable = true, tag = "input", label = "请输入登录密码", rect = PageRect(0f, 100f, 200f, 40f)),
            ),
        )
        val pwd = FieldAssociator.findInput(snap, rules.login.passwordLabels, rules = rules.normalize)
        assertEquals(0, pwd?.id)
    }

    @Test
    fun associator_genericPasswordKeyword_doesNotStealOldPasswordInput() {
        val snap = PageSnapshot(
            nodes = listOf(
                node(0, text = "原密码", rect = PageRect(0f, 100f, 60f, 30f)),
                node(1, editable = true, tag = "input", type = "password", rect = PageRect(70f, 95f, 200f, 40f)),
            ),
        )
        // 通用关键词"密码"不能匹配"原密码"输入框
        assertNull(FieldAssociator.findInput(snap, listOf("密码"), rules = rules.normalize))
        // 精确关键词"原密码"可以
        assertEquals(1, FieldAssociator.findInput(snap, rules.changePassword.oldPasswordLabels, rules = rules.normalize)?.id)
    }

    @Test
    fun associator_assignThreePasswordFieldsWithoutReuse() {
        val snap = PageSnapshot(
            nodes = listOf(
                node(0, text = "原密码", rect = PageRect(0f, 100f, 60f, 30f)),
                node(1, editable = true, tag = "input", type = "password", rect = PageRect(70f, 95f, 200f, 40f)),
                node(2, text = "新密码", rect = PageRect(0f, 160f, 60f, 30f)),
                node(3, editable = true, tag = "input", type = "password", rect = PageRect(70f, 155f, 200f, 40f)),
                node(4, text = "确认密码", rect = PageRect(0f, 220f, 70f, 30f)),
                node(5, editable = true, tag = "input", type = "password", rect = PageRect(80f, 215f, 200f, 40f)),
            ),
        )
        val assigned = FieldAssociator.assignInputs(
            snap,
            listOf(
                "old" to rules.changePassword.oldPasswordLabels,
                "new" to rules.changePassword.newPasswordLabels,
                "confirm" to rules.changePassword.confirmPasswordLabels,
            ),
            rules = rules.normalize,
        )
        assertEquals(1, assigned["old"]?.id)
        assertEquals(3, assigned["new"]?.id)
        assertEquals(5, assigned["confirm"]?.id)
    }

    @Test
    fun associator_button_prefersExactTextAndButtonTag() {
        val snap = PageSnapshot(
            nodes = listOf(
                node(0, text = "登录", tag = "h1", rect = PageRect(0f, 0f, 100f, 40f)),
                node(1, text = "立即登录", tag = "button", rect = PageRect(0f, 300f, 200f, 48f)),
                node(2, text = "登录", tag = "button", rect = PageRect(0f, 400f, 200f, 48f)),
            ),
        )
        val btn = FieldAssociator.findButton(snap, rules.login.submitButtons, rules = rules.normalize)
        assertEquals(2, btn?.id)
    }

    @Test
    fun associator_button_passwordMaskedInfoDoesNotMatchChangePasswordEntry() {
        val snap = PageSnapshot(
            nodes = listOf(
                node(0, text = "密码：******", rect = PageRect(0f, 80f, 200f, 40f)),
                node(1, text = "系统设置 ›", tag = "a", rect = PageRect(0f, 600f, 1080f, 56f)),
            ),
        )
        // 账号信息“密码：******”不能作为改密入口；系统设置可以正常找到
        assertNull(FieldAssociator.findActionButton(snap, rules.settings.changePasswordKeywords, rules = rules.normalize))
        assertEquals(1, FieldAssociator.findActionButton(snap, listOf("系统设置", "设置"), rules = rules.normalize)?.id)
        // 截断前缀仍可匹配（“系统设” → “系统设置”），但不能只凭通用前缀“密码”抢匹配
        val truncated = PageSnapshot(nodes = listOf(node(2, text = "系统设", tag = "a", rect = PageRect(0f, 0f, 100f, 40f))))
        assertEquals(2, FieldAssociator.findActionButton(truncated, listOf("系统设置"), rules = rules.normalize)?.id)
    }

    @Test
    fun associator_button_findsLogoutEvenIfEntryAlsoContainsWord() {
        val snap = PageSnapshot(
            nodes = listOf(
                node(0, text = "退出登录", tag = "a", rect = PageRect(0f, 800f, 100f, 40f)),
                node(1, text = "系统设置", tag = "div", rect = PageRect(0f, 700f, 100f, 40f)),
            ),
        )
        val btn = FieldAssociator.findButton(snap, rules.logout.buttons, rules = rules.normalize)
        assertNotNull(btn)
        assertEquals(0, btn?.id)
    }
}