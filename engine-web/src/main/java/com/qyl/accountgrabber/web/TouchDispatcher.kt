package com.qyl.accountgrabber.web

import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView

/** 真实触摸事件派发：按当前 WebView 宽度 / CSS 视口宽度换算缩放，不硬编码 density 或固定坐标。 */
object TouchDispatcher {
    fun tap(webView: WebView, cssX: Float, cssY: Float, cssViewportWidth: Float): Boolean {
        return try {
            val vw = webView.width.coerceAtLeast(1).toFloat()
            val vh = webView.height.coerceAtLeast(1).toFloat()
            val scale = if (cssViewportWidth > 1f) vw / cssViewportWidth else 1f
            val px = (cssX * scale).coerceIn(1f, vw - 1f)
            val py = (cssY * scale).coerceIn(1f, vh - 1f)
            val now = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, px, py, 0)
            val up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, px, py, 0)
            val r1 = webView.dispatchTouchEvent(down)
            val r2 = webView.dispatchTouchEvent(up)
            down.recycle()
            up.recycle()
            r1 || r2
        } catch (_: Throwable) {
            false
        }
    }
}