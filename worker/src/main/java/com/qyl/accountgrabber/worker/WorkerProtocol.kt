package com.qyl.accountgrabber.worker

import kotlinx.serialization.Serializable

/**
 * Worker IPC 协议（计划书 1.2）：主进程 ↔ WebHostService（:web 进程）。
 * 统一信封：请求 {id, slot, type, payload}，应答 {id, ok, error?, file?, data?}。
 */
object WorkerProtocol {
    const val MSG_REGISTER = 10
    const val MSG_REQUEST = 11
    const val MSG_RESPONSE = 12

    const val KEY_ID = "id"
    const val KEY_SLOT = "slot"
    const val KEY_TYPE = "type"
    const val KEY_PAYLOAD = "payload"
    const val KEY_OK = "ok"
    const val KEY_ERROR = "error"
    const val KEY_FILE = "file"
    const val KEY_DATA = "data"

    const val T_PING = "ping"
    const val T_SET_BACKEND = "setBackend"
    const val T_LOAD = "load"
    const val T_SNAPSHOT = "snapshot"
    const val T_WAIT_FOR_TEXT = "waitForText"
    const val T_TAP_NODE = "tapNode"
    const val T_TYPE_INTO = "typeInto"
    const val T_SCREENSHOT = "screenshot"
    const val T_CLEAR_SESSION = "clearSession"
    const val T_REFRESH = "refresh"
    const val T_CLOSE_PAGE = "closePage"

    /** 通用登录/退出/切换适配新增：滚到底部 / 历史回退 / JS confirm 策略 */
    const val T_SCROLL_BOTTOM = "scrollBottom"
    const val T_SCROLL_NODE = "scrollNode"
    const val T_GO_BACK = "goBack"
    const val T_SET_DIALOG_POLICY = "setDialogPolicy"
    const val T_TAP_AT = "tapAt"
    const val T_CLICK_MODAL_CONFIRM = "clickModalConfirm"
    const val T_CLEAR_STORAGE_KEYS = "clearStorageKeys"
    /** v1.1.0 每日任务窄能力 */
    const val T_DAILY_BOOTSTRAP = "dailyBootstrapGuest"
    const val T_DAILY_NAV = "dailyNavigate"
    const val T_DAILY_QUERY = "dailyQuery"
    const val T_DAILY_CLICK = "dailyClick"
    const val T_DAILY_STORAGE = "dailyReadStorage"
    const val T_DAILY_API = "dailyCallApi"
    const val T_SHUTDOWN = "shutdown"
}

data class WorkerRequest(
    val id: String,
    val slot: Int,
    val type: String,
    val payload: String = "{}",
)

data class WorkerResponse(
    val id: String,
    val ok: Boolean,
    val error: String? = null,
    val file: String? = null,
    val data: String? = null,
)

@Serializable
data class LoadPayload(val url: String, val timeoutMs: Long = 20000)

@Serializable
data class WaitForTextPayload(val keywords: List<String> = emptyList(), val timeoutMs: Long = 10000)

@Serializable
data class TapNodePayload(val nodeId: Int, val fallbackClick: Boolean = false)

@Serializable
data class TypeIntoPayload(val nodeId: Int, val value: String)

@Serializable
data class BackendPayload(val backend: String = "auto")

@Serializable
data class DialogPolicyPayload(val mode: String = "off")

@Serializable
data class TapAtPayload(val x: Float, val y: Float, val viewportWidth: Float)

@Serializable
data class ScrollNodePayload(val nodeId: Int)

/** V1.013：退出后按白名单删除站点 localStorage / sessionStorage 键 */
@Serializable
data class ClearStorageKeysPayload(
    val localStorageKeys: List<String> = emptyList(),
    val sessionStorageKeys: List<String> = emptyList(),
)

@Serializable
data class DailyBootstrapPayload(val baseUrl: String)

@Serializable
data class DailyNavigatePayload(val route: String, val switchTab: Boolean = false)

@Serializable
data class DailyQueryPayload(val selector: String, val textEquals: String? = null, val nth: Int = 0)

@Serializable
data class DailyClickPayload(
    val selector: String,
    val textEquals: String? = null,
    val nth: Int = 0,
    val all: Boolean = false,
)

@Serializable
data class DailyStoragePayload(val scope: String, val keys: List<String>)

@Serializable
data class DailyApiPayload(val endpoint: String, val dataJson: String = "{}")