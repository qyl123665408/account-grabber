package com.qyl.accountgrabber.server

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Mock 站点状态（计划书 12.1）：每会话独立 sessionId；控制 deny/reset/clear；
 * V1.2 新增更新测试钩子：/mock/update.json 与 /mock/update.apk 的可配置参数。
 */
class MockState {
    data class Session(
        val id: String,
        var loggedIn: Boolean = false,
        var account: String = "",
        var password: String = "",
        var initialPassword: String = "",
        var issued: Boolean = false,
    )

    private val sessions = ConcurrentHashMap<String, Session>()
    private val seq = AtomicInteger(0)

    @Volatile var denyRemaining: Int = 0
    @Volatile var totalVisits: Int = 0

    /** Mock 站点页面变体：standard / uni / popup（计划书 1.02 自动登录+注册成功弹窗） */
    @Volatile var variant: String = "standard"

    // ---- 计划书 1.02 popup 变体控制项（供单测/真机异常场景验收） ----
    /** 弹窗模式：show=立即出现 / delay=延迟 popupDelayMs 出现 / none=不出现（测无弹窗超时） */
    @Volatile var popupMode: String = "show"
    /** 关闭图标：icon=无文字纯图标小叉 / aria=带 aria-label=关闭 / none=不渲染（测关闭失败） */
    @Volatile var popupClose: String = "icon"
    @Volatile var popupDelayMs: Int = 650
    /** 改密成功提示浮层显示时长（毫秒，默认 1000；可设 200 测瞬时提示） */
    @Volatile var successToastMs: Long = 1000
    /** 打开站点是否自动登录（false=只在弹窗给账密，关弹窗后停在登录页） */
    @Volatile var autoLogin: Boolean = true
    /** 我的页是否渲染页面级“退出登录”入口（false=测退出入口缺失） */
    @Volatile var logoutEntry: Boolean = true
    /** 系统设置页改密入口文案（默认“密码修改”；hidden=不渲染，测入口缺失） */
    @Volatile var changePasswordEntry: String = "密码修改"
    /** 我的页是否使用内部滚动容器（模拟真实站点：底部导航固定、window 不可滚动，退出登录在内部列表最下方） */
    @Volatile var nestedScroll: Boolean = false
    /** V1.1.1 弹窗 DOM 结构：flat=值在子<b>里（旧结构）/ real=标签是子元素、值是父节点直接文本（真实站点同节点顺序） */
    @Volatile var popupDom: String = "flat"

    fun resetPopupDefaults() {
        popupMode = "show"
        popupClose = "icon"
        popupDelayMs = 650
        successToastMs = 1000
        autoLogin = true
        logoutEntry = true
        changePasswordEntry = "密码修改"
        nestedScroll = false
        popupDom = "flat"
    }

    // 更新测试钩子（/mock/update.json）
    @Volatile var updateVersionCode: Int = 2
    @Volatile var updateVersionName: String = "1.0.1"
    @Volatile var updateForce: Boolean = false
    @Volatile var updateNotes: String = "Mock 测试更新包"
    @Volatile var updateApkPath: String? = null

    fun session(id: String): Session? = sessions[id]

    fun createSession(id: String): Session {
        val s = Session(id = id, account = "", password = "", initialPassword = "", issued = false)
        assignNewAccount(s)
        sessions[id] = s
        return s
    }

    /** 退出登录后轮换为新账号：同一浏览器会话可继续领取下一个账号（模拟真实站点退出后重新分发） */
    @Synchronized
    fun rotateOnLogout(s: Session) {
        s.loggedIn = false
        s.issued = false
        s.account = ""
        s.password = ""
        s.initialPassword = ""
        assignNewAccount(s)
    }

    private fun assignNewAccount(s: Session) {
        val n = seq.incrementAndGet()
        s.account = "mock_user_%03d".format(n)
        s.initialPassword = "Init@%06d".format(100000 + n * 7919 % 900000)
    }

    /** 未登录访问首页：返回 true 表示本次应分发（未被 deny 抑制） */
    @Synchronized
    fun tryIssue(session: Session): Boolean {
        totalVisits++
        if (session.issued) return true
        if (denyRemaining > 0) {
            denyRemaining -= 1
            return false
        }
        session.issued = true
        session.password = session.initialPassword
        return true
    }

    @Synchronized
    fun reset() {
        sessions.clear()
        denyRemaining = 0
        totalVisits = 0
        seq.set(0)
    }

    @Synchronized
    fun clearSessions() {
        sessions.clear()
    }

    fun summaryJson(): String {
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"sessions\":").append(sessions.size).append(",")
        sb.append("\"denyRemaining\":").append(denyRemaining).append(",")
        sb.append("\"totalVisits\":").append(totalVisits).append(",")
        sb.append("\"variant\":\"").append(variant).append("\",")
        sb.append("\"popupMode\":\"").append(popupMode).append("\",")
        sb.append("\"popupClose\":\"").append(popupClose).append("\",")
        sb.append("\"autoLogin\":").append(autoLogin).append(",")
        sb.append("\"logoutEntry\":").append(logoutEntry).append(",")
        sb.append("\"changePasswordEntry\":\"").append(changePasswordEntry.replace("\"", "\\\"")).append("\",")
        sb.append("\"nestedScroll\":").append(nestedScroll).append(",")
        sb.append("\"popupDom\":\"").append(popupDom).append("\",")
        sb.append("\"successToastMs\":").append(successToastMs).append(",")
        sb.append("\"updateVersionCode\":").append(updateVersionCode).append(",")
        sb.append("\"updateVersionName\":\"").append(updateVersionName).append("\",")
        sb.append("\"updateForce\":").append(updateForce).append(",")
        sb.append("\"updateApkPath\":").append(updateApkPath?.let { "\"${it.replace("\\", "\\\\").replace("\"", "\\\"")}\"" } ?: "null").append(",")
        sb.append("\"sessionList\":[")
        sb.append(sessions.values.joinToString(",") { s ->
            "{\"id\":\"${s.id}\",\"account\":\"${s.account}\",\"loggedIn\":${s.loggedIn},\"issued\":${s.issued}}"
        })
        sb.append("]}")
        return sb.toString()
    }
}