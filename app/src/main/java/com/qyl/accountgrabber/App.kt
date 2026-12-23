package com.qyl.accountgrabber

import android.app.Application
import android.os.Build
import com.qyl.accountgrabber.di.AppContainer

class App : Application() {

    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        // Worker 进程（:web）只承载 WebView，不初始化数据库/调度/更新等主进程组件
        if (currentProcessName().endsWith(":web")) return
        container.rulesStore.ensureExists()
    }

    /** Application.getProcessName() 自 API 28 起可用；更低版本读 /proc/self/cmdline */
    private fun currentProcessName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return getProcessName()
        return try {
            java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
        } catch (_: Throwable) {
            packageName
        }
    }
}