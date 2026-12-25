package com.qyl.accountgrabber.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DailyConfigRulesTest {
    @Test
    fun defaults_matchSiteTaskTargets() {
        val c = DailyConfig()
        assertEquals(DailyScope.ALL, c.scope)
        assertEquals(3, c.targets.shelf)
        assertEquals(3, c.targets.like)
        assertEquals(3, c.targets.read)
        assertEquals(false, c.targets.includeWatchTask)
        assertEquals(1, c.concurrency)
        assertEquals(false, c.autoRun)
        assertNull(c.validationError())
    }

    @Test
    fun targets_rangeZeroToTen_andNotAllZero() {
        assertNull(DailyConfig(targets = DailyTargets(shelf = 0, like = 0, read = 10)).validationError())
        assertNull(DailyConfig(targets = DailyTargets(shelf = 0, like = 0, read = 1)).validationError())
        assertNotNull(DailyConfig(targets = DailyTargets(shelf = 0, like = 0, read = 0)).validationError())
        assertNotNull(DailyConfig(targets = DailyTargets(shelf = 11, like = 3, read = 3)).validationError())
        assertNotNull(DailyConfig(targets = DailyTargets(shelf = -1, like = 3, read = 3)).validationError())
    }

    @Test
    fun groupsScope_requiresAtLeastOneGroup() {
        assertNotNull(DailyConfig(scope = DailyScope.GROUPS, groupIds = emptyList()).validationError())
        assertNull(DailyConfig(scope = DailyScope.GROUPS, groupIds = listOf(1L)).validationError())
        // ALL 范围忽略残留 groupIds
        assertNull(DailyConfig(scope = DailyScope.ALL, groupIds = emptyList()).validationError())
    }

    @Test
    fun automationModes_areDistinctConstants() {
        assertEquals("claim", AutomationModes.CLAIM)
        assertEquals("daily", AutomationModes.DAILY)
    }

    @Test
    fun dailyRules_userAndLoginRoutes_matchRealSite() {
        val d = DailyRules()
        assertEquals("/pages/index/index", d.homeRoute)
        assertEquals("/pages/user/index", d.userRoute)
        assertEquals("/pages/extents/login", d.loginRoute)
        assertEquals("/pages/my/index", d.myRoute)
    }

    @Test
    fun dailyRules_shelfEditAndDoneSelectors_matchRealSite() {
        val d = DailyRules()
        // 真实书架页：编辑入口是 .m-c-menu 内右侧 .m-c-m-r；容器本身不绑定点击
        assertEquals(".m-c-menu .m-c-m-r", d.shelfMenuSelector)
        assertEquals(".m-c-menu .edit-btn", d.shelfDoneSelector)
        assertEquals(".close-btn", d.shelfDeleteSelector)
    }
}