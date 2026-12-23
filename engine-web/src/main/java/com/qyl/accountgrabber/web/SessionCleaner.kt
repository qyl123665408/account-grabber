package com.qyl.accountgrabber.web

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebViewDatabase
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature

/**
 * 槽位会话清理（计划书 4.8）：Profile 后端优先；不支持多 Profile 时清默认 profile。
 * 清空后由 Worker 销毁并重建该槽位 WebView。
 */
object SessionCleaner {

    fun clear(page: WebPage) {
        val wv = page.webView
        try {
            wv.evaluateJavascript(DomScripts.CLEAR_JS, null)
        } catch (_: Throwable) {
        }
        try {
            if (page.useProfile && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                val profile = ProfileStore.getInstance().getOrCreateProfile(page.profileName)
                profile.cookieManager.removeAllCookies(null)
                profile.cookieManager.flush()
                profile.webStorage.deleteAllData()
            } else {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
            }
        } catch (_: Throwable) {
        }
        try {
            wv.clearCache(true)
            wv.clearHistory()
            wv.clearFormData()
        } catch (_: Throwable) {
        }
        try {
            val db = WebViewDatabase.getInstance(wv.context)
            db.clearFormData()
            db.clearHttpAuthUsernamePassword()
        } catch (_: Throwable) {
        }
    }
}