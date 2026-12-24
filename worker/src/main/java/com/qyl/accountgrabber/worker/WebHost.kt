package com.qyl.accountgrabber.worker

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 指令分发（仅在 Worker 进程主线程/主线程协程中执行，WebView 只在主线程创建与操作）。 */
class WebHost(private val registry: WebSessionRegistry) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun handle(req: WorkerRequest): WorkerResponse = try {
        when (req.type) {
            WorkerProtocol.T_PING -> ok(req, data = json.encodeToString(registry.capabilities()))
            WorkerProtocol.T_SET_BACKEND -> {
                val p = json.decodeFromString(BackendPayload.serializer(), req.payload)
                val effective = registry.setBackend(p.backend)
                ok(req, data = json.encodeToString(effective))
            }
            WorkerProtocol.T_LOAD -> {
                val p = json.decodeFromString(LoadPayload.serializer(), req.payload)
                val res = registry.page(req.slot).load(p.url, p.timeoutMs)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_SNAPSHOT -> {
                val res = registry.page(req.slot).snapshot()
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_WAIT_FOR_TEXT -> {
                val p = json.decodeFromString(WaitForTextPayload.serializer(), req.payload)
                val res = registry.page(req.slot).waitForText(p.keywords, p.timeoutMs)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_TAP_NODE -> {
                val p = json.decodeFromString(TapNodePayload.serializer(), req.payload)
                val res = registry.page(req.slot).tapNode(p.nodeId, p.fallbackClick)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_TYPE_INTO -> {
                val p = json.decodeFromString(TypeIntoPayload.serializer(), req.payload)
                val okTyped = registry.page(req.slot).typeInto(p.nodeId, p.value)
                ok(req, data = json.encodeToString(okTyped))
            }
            WorkerProtocol.T_SCREENSHOT -> {
                val path = registry.page(req.slot).screenshot()
                if (path != null) WorkerResponse(req.id, true, file = path) else WorkerResponse(req.id, false, error = "SCREENSHOT_EMPTY")
            }
            WorkerProtocol.T_CLEAR_SESSION -> {
                registry.clearSession(req.slot)
                ok(req)
            }
            WorkerProtocol.T_REFRESH -> {
                val res = registry.page(req.slot).refresh()
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_CLOSE_PAGE -> {
                val res = registry.closePage(req.slot)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_SCROLL_BOTTOM -> {
                val res = registry.page(req.slot).scrollToBottom()
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_SCROLL_NODE -> {
                val p = json.decodeFromString(ScrollNodePayload.serializer(), req.payload)
                val res = registry.page(req.slot).scrollNodeIntoView(p.nodeId)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_GO_BACK -> {
                val res = registry.page(req.slot).goBack()
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_SET_DIALOG_POLICY -> {
                val p = json.decodeFromString(DialogPolicyPayload.serializer(), req.payload)
                val res = registry.page(req.slot).setDialogAutoConfirm(p.mode)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_TAP_AT -> {
                val p = json.decodeFromString(TapAtPayload.serializer(), req.payload)
                val res = registry.page(req.slot).tapAt(p.x, p.y, p.viewportWidth)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_CLICK_MODAL_CONFIRM -> {
                val res = registry.page(req.slot).clickModalConfirm()
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_CLEAR_STORAGE_KEYS -> {
                val p = json.decodeFromString(ClearStorageKeysPayload.serializer(), req.payload)
                val res = registry.page(req.slot).clearStorageKeys(p.localStorageKeys, p.sessionStorageKeys)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_DAILY_BOOTSTRAP -> {
                val p = json.decodeFromString(DailyBootstrapPayload.serializer(), req.payload)
                val res = registry.page(req.slot).bootstrapDailyGuest(p.baseUrl)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_DAILY_NAV -> {
                val p = json.decodeFromString(DailyNavigatePayload.serializer(), req.payload)
                val res = registry.page(req.slot).dailyNavigate(p.route, p.switchTab)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_DAILY_QUERY -> {
                val p = json.decodeFromString(DailyQueryPayload.serializer(), req.payload)
                val res = registry.page(req.slot).dailyQuery(p.selector, p.textEquals, p.nth)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_DAILY_CLICK -> {
                val p = json.decodeFromString(DailyClickPayload.serializer(), req.payload)
                val res = registry.page(req.slot).dailyClick(p.selector, p.textEquals, p.nth, p.all)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_DAILY_STORAGE -> {
                val p = json.decodeFromString(DailyStoragePayload.serializer(), req.payload)
                val res = registry.page(req.slot).dailyReadStorage(p.scope, p.keys)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_DAILY_API -> {
                val p = json.decodeFromString(DailyApiPayload.serializer(), req.payload)
                val res = registry.page(req.slot).dailyCallApi(p.endpoint, p.dataJson)
                ok(req, data = json.encodeToString(res))
            }
            WorkerProtocol.T_SHUTDOWN -> {
                registry.clearAllPages()
                ok(req)
            }
            else -> WorkerResponse(req.id, false, error = "UNKNOWN_TYPE:${req.type}")
        }
    } catch (t: Throwable) {
        WorkerResponse(req.id, false, error = "${t.javaClass.simpleName}:${t.message ?: ""}".take(300))
    }

    private fun ok(req: WorkerRequest, data: String? = null, file: String? = null) =
        WorkerResponse(req.id, true, file = file, data = data)

    fun shutdown() {
        registry.destroyAll()
    }
}