package com.qyl.accountgrabber.worker

import android.content.Context
import android.os.Process
import android.webkit.WebView
import com.qyl.accountgrabber.model.WorkerCapabilities
import com.qyl.accountgrabber.web.SessionCleaner
import com.qyl.accountgrabber.web.WebPage
import java.io.File

/**
 * Worker 进程内的槽位会话注册表：每槽位一个隐藏 WebView + 独立 Profile（slot-<index>）。
 * backend=serial 时所有请求落到槽位 0 的默认 profile WebView。
 */
class WebSessionRegistry(
    private val context: Context,
    private val ipcDir: File,
) {
    @Volatile
    var backend: String = if (ProfileIsolation.multiProfileSupported()) "profile" else "serial"

    private val pages = HashMap<Int, WebPage>()

    fun setBackend(requested: String): String {
        backend = ProfileIsolation.resolveBackend(requested)
        return backend
    }

    private fun effectiveSlot(slot: Int): Int = if (backend == "profile") slot.coerceIn(0, MAX_SLOTS - 1) else 0

    fun page(slot: Int): WebPage {
        val key = effectiveSlot(slot)
        pages[key]?.let { return it }
        val useProfile = backend == "profile"
        val page = WebPage(
            context = context,
            slot = key,
            profileName = "slot-$key",
            useProfile = useProfile,
            ipcDir = ipcDir,
        )
        pages[key] = page
        return page
    }

    fun clearSession(slot: Int) {
        val key = effectiveSlot(slot)
        pages.remove(key)?.let { page ->
            try {
                SessionCleaner.clear(page)
            } finally {
                page.destroy()
            }
        }
    }

    /** 仅关闭并销毁槽位 WebView，不清 Cookie/存储；下次 load 会按同一 Profile 重新创建页面 */
    fun closePage(slot: Int): Boolean {
        val key = effectiveSlot(slot)
        val page = pages.remove(key) ?: return true
        return try {
            page.destroy()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun clearAllPages() {
        val snapshot = pages.values.toList()
        pages.clear()
        snapshot.forEach { page ->
            try {
                SessionCleaner.clear(page)
            } catch (_: Throwable) {
            } finally {
                page.destroy()
            }
        }
    }

    fun destroyAll() {
        pages.values.forEach { it.destroy() }
        pages.clear()
    }

    fun capabilities(): WorkerCapabilities {
        val version = try {
            WebView.getCurrentWebViewPackage()?.versionName ?: ""
        } catch (_: Throwable) {
            ""
        }
        return WorkerCapabilities(
            pid = Process.myPid(),
            webViewVersion = version,
            profileSupported = ProfileIsolation.multiProfileSupported(),
            backend = backend,
        )
    }

    companion object {
        const val MAX_SLOTS = 6
    }
}