package com.qyl.accountgrabber.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.qyl.accountgrabber.model.DialogAutoConfirm
import com.qyl.accountgrabber.model.LoadResult
import com.qyl.accountgrabber.model.ModalConfirmResult
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.StorageCleanupResult
import com.qyl.accountgrabber.model.TapResult
import com.qyl.accountgrabber.model.WaitResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume

/**
 * 单个槽位的 WebView 封装（只在 Worker 进程的 :web 内使用）。
 * 创建后立即绑定独立 Profile（WebViewCompat.setProfile 必须在 loadUrl 之前调用）。
 */
@SuppressLint("SetJavaScriptEnabled")
class WebPage(
    context: Context,
    val slot: Int,
    val profileName: String,
    val useProfile: Boolean,
    private val ipcDir: File,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var loadDeferred: CompletableDeferred<LoadResult>? = null
    /** 最近一次主文档 URL/标题缓存：快照超时兜底时不在主线程回调 WebView getter，避免渲染进程卡顿时二次阻塞 */
    @Volatile private var lastUrl: String = ""
    @Volatile private var lastTitle: String = ""

    /** window.confirm 自动确认策略：仅退出/切换流程期间为 LOGOUT_SWITCH，其余一律不确认 */
    @Volatile
    private var dialogAutoConfirmMode: String = DialogAutoConfirm.OFF

    val webView: WebView = WebView(context)

    init {
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        WebView.setWebContentsDebuggingEnabled(debuggable)
        if (useProfile) {
            // 必须在 loadUrl 之前绑定独立 Profile；不支持 MULTI_PROFILE 时由调用方保证 useProfile=false
            WebViewCompat.setProfile(webView, profileName)
        }
        configureSettings()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null) lastUrl = url
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                if (url != null) lastUrl = url
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) lastUrl = url
                lastTitle = view?.title ?: lastTitle
                loadDeferred?.let { if (!it.isCompleted) it.complete(LoadResult(ok = true, finalUrl = url ?: "", title = view?.title ?: "")) }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request != null && request.isForMainFrame) {
                    loadDeferred?.let {
                        if (!it.isCompleted) {
                            it.complete(LoadResult(ok = false, error = "NETWORK_ERROR:${error?.description ?: ""}"))
                        }
                    }
                }
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                if (request != null && request.isForMainFrame) {
                    loadDeferred?.let {
                        if (!it.isCompleted) {
                            it.complete(
                                LoadResult(
                                    ok = true,
                                    httpError = errorResponse?.statusCode ?: 0,
                                    finalUrl = request.url?.toString() ?: "",
                                )
                            )
                        }
                    }
                }
            }
        }
        // 原生 JS confirm：只有退出/切换语境且文案命中白名单才自动确认，其余按取消处理（不弹系统框）
        webView.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (title != null) lastTitle = title
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                return try {
                    if (DialogAutoConfirm.shouldAccept(dialogAutoConfirmMode, message)) {
                        result?.confirm()
                    } else {
                        result?.cancel()
                    }
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }
        // 离屏 WebView 没有窗口尺寸时手动测量布局，保证渲染与截图可用
        webView.measure(
            View.MeasureSpec.makeMeasureSpec(VIEWPORT_W, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(VIEWPORT_H, View.MeasureSpec.EXACTLY),
        )
        webView.layout(0, 0, VIEWPORT_W, VIEWPORT_H)
    }

    private fun configureSettings() {
        webView.setBackgroundColor(Color.WHITE)
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.useWideViewPort = true
        s.loadWithOverviewMode = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        s.setSupportMultipleWindows(false)
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.mediaPlaybackRequiresUserGesture = true
        try {
            if (useProfile && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().getOrCreateProfile(profileName).cookieManager.setAcceptThirdPartyCookies(webView, true)
            } else {
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
            }
        } catch (_: Throwable) {
        }
    }

    suspend fun load(url: String, timeoutMs: Long): LoadResult = withContext(Dispatchers.Main.immediate) {
        val deferred = CompletableDeferred<LoadResult>()
        loadDeferred = deferred
        lastUrl = url
        lastTitle = ""
        try {
            webView.stopLoading()
            webView.loadUrl(url)
        } catch (t: Throwable) {
            loadDeferred = null
            return@withContext LoadResult(ok = false, error = "LOAD_EXCEPTION:${t.message ?: ""}")
        }
        val result = withTimeoutOrNull(timeoutMs.coerceAtLeast(1000)) { deferred.await() }
        loadDeferred = null
        val r = result ?: return@withContext LoadResult(ok = false, error = "TIMEOUT", finalUrl = lastUrl.ifEmpty { url })
        if (!r.ok) return@withContext r
        // 等待 document.readyState=complete 与 DOM 静默
        val deadline = SystemClock.elapsedRealtime() + 1500
        while (SystemClock.elapsedRealtime() < deadline) {
            val ready = evaluateJsString(DomScripts.READY_STATE, 1500)
            if (ready == "complete") break
            delay(100)
        }
        LoadResult(
            ok = true,
            finalUrl = r.finalUrl.ifEmpty { webView.url ?: url },
            title = webView.title ?: r.title,
            httpError = r.httpError,
        )
    }

    /** 刷新当前页并等待 onPageFinished（退出登录确认后刷新页面再关闭用） */
    suspend fun refresh(timeoutMs: Long = 6000): Boolean = withContext(Dispatchers.Main.immediate) {
        if (webView.url.isNullOrEmpty()) return@withContext false
        val deferred = CompletableDeferred<LoadResult>()
        loadDeferred = deferred
        try {
            webView.stopLoading()
            webView.reload()
        } catch (_: Throwable) {
            loadDeferred = null
            return@withContext false
        }
        val result = withTimeoutOrNull(timeoutMs.coerceAtLeast(1000)) { deferred.await() }
        loadDeferred = null
        result?.ok == true
    }

    /** 执行 JS 并返回原始回传字符串（由 Android evaluateJavascript 做 JSON 编码） */
    suspend fun evaluateJsRaw(script: String, timeoutMs: Long = 8000): String? = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<String?> { cont ->
            var finished = false
            val timeoutRunnable = Runnable {
                if (!finished) {
                    finished = true
                    if (cont.isActive) cont.resume(null)
                }
            }
            mainHandler.postDelayed(timeoutRunnable, timeoutMs.coerceAtLeast(200))
            try {
                webView.evaluateJavascript(script, ValueCallback { value ->
                    if (!finished) {
                        finished = true
                        mainHandler.removeCallbacks(timeoutRunnable)
                        if (cont.isActive) cont.resume(value)
                    }
                })
            } catch (_: Throwable) {
                if (!finished) {
                    finished = true
                    mainHandler.removeCallbacks(timeoutRunnable)
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    /** 执行 JS 并把结果按 JSON 字符串解出（返回 JS 字符串值本身） */
    suspend fun evaluateJsString(script: String, timeoutMs: Long = 8000): String? {
        val raw = evaluateJsRaw(script, timeoutMs) ?: return null
        if (raw == "null" || raw.isEmpty()) return null
        return try {
            if (raw.startsWith("\"")) {
                json.parseToJsonElement(raw).jsonPrimitive.contentOrNull
            } else raw
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun snapshot(): PageSnapshot {
        val raw = evaluateJsString(DomScripts.SNAPSHOT, 8000)
        if (!raw.isNullOrEmpty()) {
            try {
                return json.decodeFromString(PageSnapshot.serializer(), raw)
            } catch (_: Throwable) {
            }
        }
        return PageSnapshot(finalUrl = lastUrl, title = lastTitle, takeAt = System.currentTimeMillis())
    }

    suspend fun waitForText(keywords: List<String>, timeoutMs: Long): WaitResult = withContext(Dispatchers.Main.immediate) {
        val normKeywords = keywords.map { TextNormalize.normalize(it) }.filter { it.isNotEmpty() }
        if (normKeywords.isEmpty()) return@withContext WaitResult(matched = false)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(200)
        while (true) {
            val text = evaluateJsString(DomScripts.PAGE_TEXT, 2000) ?: ""
            val normalized = TextNormalize.normalize(text)
            if (normKeywords.any { normalized.contains(it) }) {
                return@withContext WaitResult(matched = true, text = text.take(300))
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                return@withContext WaitResult(matched = false, text = text.take(300))
            }
            delay(120)
        }
        @Suppress("UNREACHABLE_CODE") WaitResult(matched = false)
    }

    /** DOM 级弹层确认兜底（V1.11）：绕过 opacity/visibility 过滤找弹层主按钮并 DOM click */
    suspend fun clickModalConfirm(): ModalConfirmResult {
        val raw = evaluateJsString(DomScripts.CLICK_MODAL_CONFIRM, 6000)
            ?: return ModalConfirmResult(reason = "JS_NO_RESULT")
        return try {
            json.decodeFromString(ModalConfirmResult.serializer(), raw)
        } catch (t: Throwable) {
            ModalConfirmResult(reason = "PARSE_ERROR:${t.message ?: ""}".take(120))
        }
    }

    /** V1.013：退出成功后按白名单清理站点 localStorage/sessionStorage 键并回读验证 */
    suspend fun clearStorageKeys(localStorageKeys: List<String>, sessionStorageKeys: List<String>): StorageCleanupResult {
        if (localStorageKeys.isEmpty() && sessionStorageKeys.isEmpty()) {
            return StorageCleanupResult(ok = true, reason = "NO_KEYS")
        }
        val script = DomScripts.buildClearStorageScript(localStorageKeys, sessionStorageKeys)
        val raw = evaluateJsString(script, 6000)
            ?: return StorageCleanupResult(
                ok = false,
                stillLocal = localStorageKeys,
                stillSession = sessionStorageKeys,
                reason = "JS_NO_RESULT",
            )
        return try {
            json.decodeFromString(StorageCleanupResult.serializer(), raw)
        } catch (t: Throwable) {
            StorageCleanupResult(
                ok = false,
                stillLocal = localStorageKeys,
                stillSession = sessionStorageKeys,
                reason = "PARSE_ERROR:${t.message ?: ""}".take(120),
            )
        }
    }

    /** 按 CSS 坐标点击（OCR 兜底点弹窗图标小叉用） */
    suspend fun tapAt(x: Float, y: Float, viewportWidth: Float): Boolean {
        val ok = withContext(Dispatchers.Main.immediate) { TouchDispatcher.tap(webView, x, y, viewportWidth) }
        if (ok) delay(100)
        return ok
    }

    suspend fun tapNode(nodeId: Int, fallbackClick: Boolean): TapResult {
        if (fallbackClick) return clickFallback(nodeId)
        val raw = evaluateJsString(DomScripts.buildTapScript(nodeId), 5000)
        if (raw.isNullOrEmpty()) return TapResult(false, error = "JS_NO_RESULT")
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.contentOrNull == "true"
            if (!ok) return TapResult(false, error = obj["error"]?.jsonPrimitive?.contentOrNull ?: "TAP_FAILED")
            val x = obj["x"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: 0f
            val y = obj["y"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: 0f
            val innerW = obj["innerWidth"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: 0f
            val dispatched = withContext(Dispatchers.Main.immediate) { TouchDispatcher.tap(webView, x, y, innerW) }
            if (dispatched) TapResult(true, method = "touch") else clickFallback(nodeId)
        } catch (t: Throwable) {
            TapResult(false, error = "PARSE_ERROR:${t.message ?: ""}")
        }
    }

    private suspend fun clickFallback(nodeId: Int): TapResult {
        val res = evaluateJsString(DomScripts.buildClickFallbackScript(nodeId), 5000) ?: return TapResult(false, error = "STALE_NODE")
        return when {
            res.startsWith("CLICK_OK") -> TapResult(true, method = "click")
            res.startsWith("CLICK_EVENT_OK") -> TapResult(true, method = "click-event")
            res == "STALE_NODE" -> TapResult(false, error = "STALE_NODE")
            else -> TapResult(false, error = res.take(120))
        }
    }

    suspend fun typeInto(nodeId: Int, value: String): Boolean {
        val script = DomScripts.buildTypeScript(nodeId, DomScripts.jsonStringLiteral(value))
        val res = evaluateJsString(script, 5000) ?: return false
        return res == "TYPE_OK"
    }

    /** 滚动到页面底部（含页面内层滚动容器，我的页懒加载退出入口）；返回是否执行成功 */
    suspend fun scrollToBottom(): Boolean {
        val res = evaluateJsString(DomScripts.SCROLL_BOTTOM, 3000) ?: return false
        if (!res.startsWith("{")) return false
        delay(350)
        return true
    }

    /** 用原生 scrollIntoView 把指定节点滚到视口中央（直接定位“退出登录”按钮） */
    suspend fun scrollNodeIntoView(nodeId: Int): Boolean {
        val res = evaluateJsString(DomScripts.buildScrollNodeIntoViewScript(nodeId), 3000) ?: return false
        if (!res.startsWith("{")) return false
        delay(400)
        return true
    }

    /** 同站历史回退一次 */
    suspend fun goBack(): Boolean {
        val ok = withContext(Dispatchers.Main.immediate) {
            if (webView.canGoBack()) {
                webView.goBack()
                true
            } else false
        }
        if (ok) delay(500)
        return ok
    }

    /** 设置 JS confirm 自动确认策略，仅接受 DialogAutoConfirm 常量 */
    fun setDialogAutoConfirm(mode: String): Boolean {
        if (mode != DialogAutoConfirm.OFF && mode != DialogAutoConfirm.LOGOUT_SWITCH) return false
        dialogAutoConfirmMode = mode
        return true
    }

    suspend fun screenshot(): String? = withContext(Dispatchers.Main.immediate) {
        try {
            if (webView.width <= 0 || webView.height <= 0) {
                webView.measure(
                    View.MeasureSpec.makeMeasureSpec(VIEWPORT_W, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(VIEWPORT_H, View.MeasureSpec.EXACTLY),
                )
                webView.layout(0, 0, VIEWPORT_W, VIEWPORT_H)
            }
            val w = webView.width
            val h = webView.height
            if (w <= 0 || h <= 0) return@withContext null
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            webView.draw(canvas)
            ipcDir.mkdirs()
            val file = File(ipcDir, "slot${slot}_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            file.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    fun destroy() {
        try {
            webView.stopLoading()
            webView.destroy()
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val VIEWPORT_W = 1080
        const val VIEWPORT_H = 1920
    }
}

/** 文本归一化：trim、折叠空白、去零宽字符（识别与等待共用） */
object TextNormalize {
    private val zeroWidth = Regex("[\\u200b\\u200c\\u200d\\ufeff]")
    private val spaces = Regex("[\\s\\u00a0\\u3000]+")

    fun normalize(text: String): String {
        var s = zeroWidth.replace(text, "")
        s = spaces.replace(s, " ").trim()
        return s
    }

    /** 统一全角/半角冒号并去掉冒号两侧空白，便于规则匹配 */
    fun normalizeColons(text: String): String = normalize(text).replace('：', ':')
}