package com.qyl.accountgrabber.worker

import androidx.webkit.WebViewFeature

/** WebView 多 Profile 能力探测与隔离后端选择（计划书 1.2 降级策略）。 */
object ProfileIsolation {

    fun multiProfileSupported(): Boolean = try {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    } catch (_: Throwable) {
        false
    }

    /**
     * 请求值 auto|profile|serial → 实际后端 profile|serial。
     * profile 但环境不支持时回退 serial（由调用方记录告警）。
     */
    fun resolveBackend(requested: String): String {
        if (requested.equals("serial", ignoreCase = true)) return "serial"
        val supported = multiProfileSupported()
        return if (supported) "profile" else "serial"
    }
}