package com.qyl.accountgrabber

import android.app.Application
import android.os.Build
import android.os.Process
import com.qyl.accountgrabber.di.AppContainer

class App : Application() {

    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        // Worker 进程（:web）只承载 WebView，不初始化数据库/调度/更新等主进程组件
        val isWebProcess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && Process.myProcessName().endsWith(":web")
        if (isWebProcess) return
        container.rulesStore.ensureExists()
    }
}