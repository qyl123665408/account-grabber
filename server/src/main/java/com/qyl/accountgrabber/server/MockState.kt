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

    /** Mock 站点页面变体：standard（默认简洁表单） / uni（仿实测 uni-app 站点：页头登录干扰、屏幕外隐藏表单、自定义按钮、我的/系统设置分层导航、JS confirm 退出） */
    @Volatile var variant: String = "standard"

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