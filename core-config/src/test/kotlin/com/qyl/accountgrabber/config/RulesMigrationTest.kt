package com.qyl.accountgrabber.config

import com.qyl.accountgrabber.model.DailyRules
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
            // V1.013：旧规则未带清理键时补默认白名单
            assertEquals(listOf("isGuest"), loaded.logout.clearLocalStorageKeys)
            assertEquals(listOf("announcement:home"), loaded.logout.clearSessionStorageKeys)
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

    @Test fun oldTaskCenterMarkerIsRemovedAndCustomMarkersPreserved() {
        val old = Rules(claim = com.qyl.accountgrabber.model.ClaimRules(
            autoLogin = com.qyl.accountgrabber.model.ClaimAutoLoginRules(
                loggedInMarkers = listOf("任务中心", "我的安全中心", "退出登录"),
                loggedOutMarkers = listOf("请登录", "密码登录", "账号登录"),
            ),
        ))
        val migrated = RulesCodec.migrate(old)
        assertEquals(listOf("我的安全中心", "退出登录"), migrated.claim.autoLogin.loggedInMarkers)
        assertEquals(listOf("请登录", "密码：请登录", "密码登录", "账号登录"), migrated.claim.autoLogin.loggedOutMarkers)
        // 写回文件后再次加载不再变化
        val file = Files.createTempFile("rules-auto-login", ".json").toFile()
        try {
            file.writeText(RulesCodec.encode(old), Charsets.UTF_8)
            val loaded = RulesStore(file).load()
            assertEquals(listOf("我的安全中心", "退出登录"), loaded.claim.autoLogin.loggedInMarkers)
            assertEquals(loaded, RulesStore(file).load())
        } finally {
            file.delete()
        }
    }

    @Test fun taskCenterOnlyLoggedInMarkersFallsBackToDefaultMarkers() {
        val old = Rules(claim = com.qyl.accountgrabber.model.ClaimRules(
            autoLogin = com.qyl.accountgrabber.model.ClaimAutoLoginRules(
                loggedInMarkers = listOf("任务中心"),
            ),
        ))
        val migrated = RulesCodec.migrate(old)
        assertEquals(listOf("退出登录"), migrated.claim.autoLogin.loggedInMarkers)
        assertFalse(migrated.claim.autoLogin.loggedInMarkers.contains("任务中心"))
    }

    @Test fun systemSettingsMarkerIsRemovedAndExistingDefaultMigratesToLogoutOnly() {
        val oldDefault = Rules(claim = com.qyl.accountgrabber.model.ClaimRules(
            autoLogin = com.qyl.accountgrabber.model.ClaimAutoLoginRules(
                loggedInMarkers = listOf("退出登录", "系统设置"),
            ),
        ))
        val migrated = RulesCodec.migrate(oldDefault)
        assertEquals(listOf("退出登录"), migrated.claim.autoLogin.loggedInMarkers)
        val custom = Rules(claim = com.qyl.accountgrabber.model.ClaimRules(
            autoLogin = com.qyl.accountgrabber.model.ClaimAutoLoginRules(
                loggedInMarkers = listOf("系统设置", "我的安全中心", "退出登录"),
            ),
        ))
        assertEquals(
            listOf("我的安全中心", "退出登录"),
            RulesCodec.migrate(custom).claim.autoLogin.loggedInMarkers,
        )
        val onlySettings = Rules(claim = com.qyl.accountgrabber.model.ClaimRules(
            autoLogin = com.qyl.accountgrabber.model.ClaimAutoLoginRules(
                loggedInMarkers = listOf("系统设置"),
            ),
        ))
        assertEquals(listOf("退出登录"), RulesCodec.migrate(onlySettings).claim.autoLogin.loggedInMarkers)
    }

    @Test fun defaultAutoLoginMarkersExcludeTaskCenterAndSystemSettings() {
        val def = RulesCodec.defaultRules()
        assertEquals(listOf("退出登录"), def.claim.autoLogin.loggedInMarkers)
        assertEquals(listOf("请登录", "密码：请登录", "密码登录", "账号登录"), def.claim.autoLogin.loggedOutMarkers)
        assertFalse(def.claim.autoLogin.loggedInMarkers.contains("任务中心"))
        assertFalse(def.claim.autoLogin.loggedInMarkers.contains("系统设置"))
    }

    @Test fun defaultRulesStayUnchangedAfterMigrate() {
        val def = RulesCodec.defaultRules()
        assertEquals(def, RulesCodec.migrate(def))
    }

    @Test fun oldShelfMenuSelectorMigratesToClickableRightNode() {
        val old = Rules(daily = DailyRules(shelfMenuSelector = ".m-c-menu"))
        val migrated = RulesCodec.migrate(old)
        assertEquals(".m-c-menu .m-c-m-r", migrated.daily.shelfMenuSelector)
        assertEquals(".m-c-menu .edit-btn", migrated.daily.shelfDoneSelector)
        // 保留用户的非默认自定义选择器
        val custom = Rules(daily = DailyRules(shelfMenuSelector = ".my-shelf-edit"))
        assertEquals(".my-shelf-edit", RulesCodec.migrate(custom).daily.shelfMenuSelector)
        // 幂等
        assertEquals(migrated, RulesCodec.migrate(migrated))
    }
}