package com.qyl.accountgrabber.scheduler

/** v1.1.0：领取模式与每日任务模式互斥闸门（同进程内单例） */
class AutomationGate {
    @Volatile
    var activeMode: String? = null
        private set

    @Synchronized
    fun tryAcquire(mode: String): Boolean {
        val cur = activeMode
        if (cur != null && cur != mode) return false
        activeMode = mode
        return true
    }

    @Synchronized
    fun release(mode: String) {
        if (activeMode == mode) activeMode = null
    }

    @Synchronized
    fun isOtherActive(mode: String): Boolean {
        val cur = activeMode
        return cur != null && cur != mode
    }
}