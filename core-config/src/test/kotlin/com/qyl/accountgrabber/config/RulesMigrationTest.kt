package com.qyl.accountgrabber.config

import com.qyl.accountgrabber.model.LogoutRules
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.SettingsRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RulesMigrationTest {

    @Test fun oldPersistedRulesGetCompatKeywordsAndSafeLogoutButtons() {
        val old = Rules(
            settings = SettingsRules(changePasswordKeywords = listOf("修改密码", "更改密码", "重置密码")),
            logout = LogoutRules(buttons = listOf("退出登录", "退出", "注销")),
        )
        val file = Files.createTempFile("rules-old", ".json").toFile()
        try {
            file.writeText(RulesCodec.encode(old), Charsets.UTF_8)
            val loaded = RulesStore(file).load()
            assertTrue(loaded.settings.changePasswordKeywords.contains("密码修改"))
            assertTrue(loaded.settings.changePasswordKeywords.contains("修改帐户密码"))
            assertTrue(loaded.settings.changePasswordKeywords.contains("修改账户密码"))
            // 保留用户已有的自定义词
            assertTrue(loaded.settings.changePasswordKeywords.contains("修改密码"))
            assertEquals(listOf("退出登录", "退出", "注销"), old.logout.buttons) // 原对象不可变
            assertFalse(loaded.logout.buttons.contains("退出"))
            assertFalse(loaded.logout.buttons.contains("注销"))
            assertTrue(loaded.logout.buttons.contains("退出登录"))
            assertTrue(loaded.logout.buttons.contains("退出当前账号"))
            // 迁移结果已写回文件，下次读取得到同样内容
            val reloaded = RulesStore(file).load()
            assertEquals(loaded, reloaded)
        } finally {
            file.delete()
        }
    }

    @Test fun oldSubmitButtonsGetConfirmModifyPrepended() {
        val old = Rules(changePassword = com.qyl.accountgrabber.model.ChangePasswordRules(submitButtons = listOf("确定", "保存")))
        val migrated = RulesCodec.migrate(old)
        assertEquals(listOf("确认修改", "确定", "保存"), migrated.changePassword.submitButtons)
        val already = RulesCodec.migrate(migrated)
        assertEquals(migrated, already)
    }

    @Test fun defaultRulesStayUnchangedAfterMigrate() {
        val def = RulesCodec.defaultRules()
        assertEquals(def, RulesCodec.migrate(def))
    }
}