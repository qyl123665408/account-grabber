package com.qyl.accountgrabber.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.1.2：Mock 每日站点路由必须对齐真实站点，避免旧 Mock 的首页登录捷径掩盖 LOGIN 路由问题 */
class MockDailySiteRouteTest {

    private val html: String = MockDailySite.PAGE_HTML

    private fun block(startMarker: String, endMarker: String): String {
        val s = html.indexOf(startMarker)
        assertTrue("缺少路由块：$startMarker", s >= 0)
        val e = html.indexOf(endMarker, s + startMarker.length)
        assertTrue("缺少路由块结束标记：$endMarker", e >= 0)
        return html.substring(s, e)
    }

    @Test
    fun tabbar_myPointsToUserCenter_notShelfRoute() {
        assertTrue(html.contains("switchTab({url:\\'/pages/user/index\\'})"))
        assertFalse(html.contains("switchTab({url:\\'/pages/my/index\\'})"))
        assertFalse("旧登录路由应删除", html.contains("/pages/login/login"))
    }

    @Test
    fun loginRoute_isExtentsLogin_withPlaceholderOnlyPasswordForm() {
        val loginBlock = block("if(path==='/pages/extents/login'){", "if(path==='/pages/index/index'){")
        assertTrue(loginBlock.contains("placeholder=\"请输入帐号 / 手机号\""))
        assertTrue(loginBlock.contains("placeholder=\"请输入密码\""))
        assertTrue(loginBlock.contains("type=\"password\""))
        assertFalse("真实登录页没有可见 label", loginBlock.contains("<label>"))
        assertTrue(loginBlock.contains("doLogin()"))
        val doLoginBlock = block("function doLogin(){", "function doLogout(){")
        assertTrue("登录成功应回用户中心 tab", doLoginBlock.contains("uni.switchTab({url:'/pages/user/index'})"))
    }

    @Test
    fun homeGuest_hasNoLoginEntryOrForm() {
        val homeBlock = block("if(path==='/pages/index/index'){", "if(path==='/pages/comic/info'){")
        assertFalse("游客首页不应有请登录入口", homeBlock.contains("请登录"))
        assertFalse("游客首页不应有登录表单", homeBlock.contains("type=\"password\""))
        assertFalse("游客首页不应调用登录页跳转", homeBlock.contains("goLoginPage()"))
    }

    @Test
    fun userCenter_guestShowsPleaseLogin_loggedInShowsBottomLogout() {
        val userBlock = block("if(path==='/pages/user/index'){", "if(path==='/pages/my/index'){")
        assertTrue(userBlock.contains("请登录"))
        assertTrue(userBlock.contains("go(\\'/pages/extents/login\\')"))
        assertTrue(userBlock.contains("login-out-btn"))
        assertTrue(userBlock.contains("doLogout()"))
        assertTrue("退出登录按钮应在长列表底部", userBlock.contains("class=\"spacer\""))
    }

    @Test
    fun shelfPage_isNotTab_andHasNoLogoutEntry() {
        val myBlock = block("if(path==='/pages/my/index'){", "go('/pages/index/index');")
        assertTrue(myBlock.contains("toggleShelfEdit()"))
        assertFalse("书架页不能有退出登录按钮", myBlock.contains("doLogout()"))
        assertFalse("书架页不是 tab 页，不应渲染底部 tabbar", myBlock.contains("tabbar()"))
    }

    @Test
    fun shelfPage_editEntryMatchesRealDom_clickTargetIsRightMenuNode() {
        val myBlock = block("if(path==='/pages/my/index'){", "go('/pages/index/index');")
        assertTrue("标题与编辑入口应在 .m-c-menu 内左右分布", myBlock.contains("<div class=\"m-c-menu\"><div class=\"m-c-m-l\">我的书架 ('+fav.length+')</div>"))
        assertTrue("「编辑」点击事件必须绑在右侧 .m-c-m-r 节点上", myBlock.contains("<div class=\"m-c-m-r\" onclick=\"toggleShelfEdit()\"> 编辑 </div>"))
        assertFalse("外层 .m-c-menu 容器不能绑定点击事件（真实站点点容器无效）", myBlock.contains("<div class=\"m-c-menu\" onclick"))
        assertTrue("编辑态应有“完成”按钮（按文本“完成”点击）", myBlock.contains("<span class=\"edit-btn\" onclick=\"toggleShelfEdit()\">完成</span>"))
        assertTrue("每个书架封面右上角应有 .close-btn 小叉并绑定移除", myBlock.contains("class=\"close-btn\" onclick=\"removeShelf("))
    }

    @Test
    fun logout_returnsToGuestUserCenter() {
        val doLogoutBlock = block("function doLogout(){", "function renderTask(")
        assertTrue(doLogoutBlock.contains("uni.switchTab({url:'/pages/user/index'})"))
        assertTrue("当前已在用户中心时退出后必须主动重绘游客态", doLogoutBlock.contains("render()"))
    }
}