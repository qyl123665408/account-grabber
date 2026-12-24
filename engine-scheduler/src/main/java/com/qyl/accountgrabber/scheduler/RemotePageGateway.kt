package com.qyl.accountgrabber.scheduler

import com.qyl.accountgrabber.model.DailyApiResult
import com.qyl.accountgrabber.model.DailyBootstrapResult
import com.qyl.accountgrabber.model.DailyDomResult
import com.qyl.accountgrabber.model.DailyStorageResult
import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.LoadResult
import com.qyl.accountgrabber.model.ModalConfirmResult
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.PageSnapshot
import com.qyl.accountgrabber.model.StorageCleanupResult
import com.qyl.accountgrabber.model.TapResult
import com.qyl.accountgrabber.model.WaitResult
import com.qyl.accountgrabber.model.WorkerCapabilities
import com.qyl.accountgrabber.worker.ClearStorageKeysPayload
import com.qyl.accountgrabber.worker.DailyApiPayload
import com.qyl.accountgrabber.worker.DailyBootstrapPayload
import com.qyl.accountgrabber.worker.DailyClickPayload
import com.qyl.accountgrabber.worker.DailyNavigatePayload
import com.qyl.accountgrabber.worker.DailyQueryPayload
import com.qyl.accountgrabber.worker.DailyStoragePayload
import com.qyl.accountgrabber.worker.DialogPolicyPayload
import com.qyl.accountgrabber.worker.LoadPayload
import com.qyl.accountgrabber.worker.ScrollNodePayload
import com.qyl.accountgrabber.worker.TapAtPayload
import com.qyl.accountgrabber.worker.TapNodePayload
import com.qyl.accountgrabber.worker.TypeIntoPayload
import com.qyl.accountgrabber.worker.WaitForTextPayload
import com.qyl.accountgrabber.worker.WorkerProtocol
import com.qyl.accountgrabber.worker.WorkerRequest
import com.qyl.accountgrabber.worker.WorkerResponse
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 主进程侧 PageGateway 实现：把每次页面操作翻译成 Worker IPC 指令（固定绑定到一个槽位）。
 * 业务失败（如 STALE_NODE）以结果对象返回；Worker 崩溃/超时抛 WorkerCallException。
 */
class RemotePageGateway(
    val slot: Int,
    private val connection: WorkerConnection,
) : PageGateway {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private suspend fun call(type: String, payload: String, timeoutMs: Long): WorkerResponse {
        val resp = connection.call(type, slot, payload, timeoutMs)
        if (!resp.ok) {
            throw WorkerCallException(
                WorkerCallException.Kind.WORKER_ERROR,
                "Worker 指令失败（$type）：${resp.error ?: "unknown"}",
                FailureType.UNKNOWN,
            )
        }
        return resp
    }

    /** 业务失败（ok=false 应答）不抛异常的场景使用 */
    private suspend fun callSoft(type: String, payload: String, timeoutMs: Long): WorkerResponse? = try {
        call(type, payload, timeoutMs)
    } catch (e: WorkerCallException) {
        if (e.kind == WorkerCallException.Kind.WORKER_ERROR) null else throw e
    }

    override suspend fun ping(): WorkerCapabilities {
        val resp = call(WorkerProtocol.T_PING, "{}", 6000)
        return json.decodeFromString(WorkerCapabilities.serializer(), resp.data ?: "{}")
    }

    override suspend fun load(url: String, timeoutMs: Long): LoadResult {
        val resp = call(WorkerProtocol.T_LOAD, json.encodeToString(LoadPayload(url, timeoutMs)), timeoutMs + 8000)
        return json.decodeFromString(LoadResult.serializer(), resp.data ?: "{}")
    }

    override suspend fun snapshot(): PageSnapshot {
        // V1.08：低端机页面节点多时快照可能短暂耗时；给 20s 余量（Worker 内部 JS 超时 8s 仍会兜底返回）
        val resp = call(WorkerProtocol.T_SNAPSHOT, "{}", 20000)
        return json.decodeFromString(PageSnapshot.serializer(), resp.data ?: "{}")
    }

    override suspend fun waitForText(keywords: List<String>, timeoutMs: Long): WaitResult {
        val resp = call(WorkerProtocol.T_WAIT_FOR_TEXT, json.encodeToString(WaitForTextPayload(keywords, timeoutMs)), timeoutMs + 6000)
        return json.decodeFromString(WaitResult.serializer(), resp.data ?: "{}")
    }

    override suspend fun tapNode(nodeId: Int, fallbackClick: Boolean): TapResult {
        val resp = callSoft(WorkerProtocol.T_TAP_NODE, json.encodeToString(TapNodePayload(nodeId, fallbackClick)), 8000)
            ?: return TapResult(false, error = "WORKER_ERROR")
        return try {
            json.decodeFromString(TapResult.serializer(), resp.data ?: "{}")
        } catch (_: Throwable) {
            TapResult(false, error = "BAD_RESPONSE")
        }
    }

    override suspend fun typeInto(nodeId: Int, value: String): Boolean {
        val resp = callSoft(WorkerProtocol.T_TYPE_INTO, json.encodeToString(TypeIntoPayload(nodeId, value)), 8000) ?: return false
        return resp.data == "true"
    }

    override suspend fun screenshot(): String? {
        val resp = callSoft(WorkerProtocol.T_SCREENSHOT, "{}", 12000) ?: return null
        return resp.file
    }

    override suspend fun clearSession(): Boolean = try {
        call(WorkerProtocol.T_CLEAR_SESSION, "{}", 12000)
        true
    } catch (_: Throwable) {
        false
    }

    override suspend fun refresh(): Boolean {
        val resp = callSoft(WorkerProtocol.T_REFRESH, "{}", 12000) ?: return false
        return resp.data == "true"
    }

    override suspend fun closePage(): Boolean {
        val resp = callSoft(WorkerProtocol.T_CLOSE_PAGE, "{}", 8000) ?: return false
        return resp.data == "true"
    }

    override suspend fun scrollToBottom(): Boolean {
        val resp = callSoft(WorkerProtocol.T_SCROLL_BOTTOM, "{}", 8000) ?: return false
        return resp.data == "true"
    }

    override suspend fun scrollNodeIntoView(nodeId: Int): Boolean {
        val resp = callSoft(WorkerProtocol.T_SCROLL_NODE, json.encodeToString(ScrollNodePayload(nodeId)), 8000) ?: return false
        return resp.data == "true"
    }

    override suspend fun goBack(): Boolean {
        val resp = callSoft(WorkerProtocol.T_GO_BACK, "{}", 8000) ?: return false
        return resp.data == "true"
    }

    override suspend fun setDialogAutoConfirm(mode: String): Boolean {
        val resp = callSoft(WorkerProtocol.T_SET_DIALOG_POLICY, json.encodeToString(DialogPolicyPayload(mode)), 6000) ?: return false
        return resp.data == "true"
    }

    override suspend fun tapAt(x: Float, y: Float, viewportWidth: Float): Boolean {
        val resp = callSoft(
            WorkerProtocol.T_TAP_AT,
            json.encodeToString(TapAtPayload(x, y, viewportWidth)),
            8000,
        ) ?: return false
        return resp.data == "true"
    }

    override suspend fun clickModalConfirm(): ModalConfirmResult {
        val resp = callSoft(WorkerProtocol.T_CLICK_MODAL_CONFIRM, "{}", 10000)
            ?: return ModalConfirmResult(reason = "WORKER_ERROR")
        return try {
            json.decodeFromString(ModalConfirmResult.serializer(), resp.data ?: "{}")
        } catch (t: Throwable) {
            ModalConfirmResult(reason = "BAD_RESPONSE:${t.message ?: ""}".take(120))
        }
    }

    override suspend fun clearStorageKeys(
        localStorageKeys: List<String>,
        sessionStorageKeys: List<String>,
    ): StorageCleanupResult {
        val resp = callSoft(
            WorkerProtocol.T_CLEAR_STORAGE_KEYS,
            json.encodeToString(ClearStorageKeysPayload(localStorageKeys, sessionStorageKeys)),
            8000,
        ) ?: return StorageCleanupResult(ok = false, reason = "WORKER_ERROR")
        return try {
            json.decodeFromString(StorageCleanupResult.serializer(), resp.data ?: "{}")
        } catch (t: Throwable) {
            StorageCleanupResult(ok = false, reason = "BAD_RESPONSE:${t.message ?: ""}".take(120))
        }
    }

    override suspend fun bootstrapDailyGuest(baseUrl: String): DailyBootstrapResult {
        val resp = callSoft(
            WorkerProtocol.T_DAILY_BOOTSTRAP,
            json.encodeToString(DailyBootstrapPayload(baseUrl)),
            38000,
        ) ?: return DailyBootstrapResult(reason = "WORKER_ERROR")
        return try {
            json.decodeFromString(DailyBootstrapResult.serializer(), resp.data ?: "{}")
        } catch (t: Throwable) {
            DailyBootstrapResult(reason = "BAD_RESPONSE:${t.message ?: ""}".take(120))
        }
    }

    override suspend fun dailyNavigate(route: String, switchTab: Boolean): Boolean {
        val resp = callSoft(
            WorkerProtocol.T_DAILY_NAV,
            json.encodeToString(DailyNavigatePayload(route, switchTab)),
            8000,
        ) ?: return false
        return resp.data == "true"
    }

    override suspend fun dailyQuery(selector: String, textEquals: String?, nth: Int): DailyDomResult {
        val resp = callSoft(
            WorkerProtocol.T_DAILY_QUERY,
            json.encodeToString(DailyQueryPayload(selector, textEquals, nth)),
            8000,
        ) ?: return DailyDomResult(reason = "WORKER_ERROR")
        return try {
            json.decodeFromString(DailyDomResult.serializer(), resp.data ?: "{}")
        } catch (t: Throwable) {
            DailyDomResult(reason = "BAD_RESPONSE:${t.message ?: ""}".take(120))
        }
    }

    override suspend fun dailyClick(selector: String, textEquals: String?, nth: Int, all: Boolean): DailyDomResult {
        val resp = callSoft(
            WorkerProtocol.T_DAILY_CLICK,
            json.encodeToString(DailyClickPayload(selector, textEquals, nth, all)),
            8000,
        ) ?: return DailyDomResult(reason = "WORKER_ERROR")
        return try {
            json.decodeFromString(DailyDomResult.serializer(), resp.data ?: "{}")
        } catch (t: Throwable) {
            DailyDomResult(reason = "BAD_RESPONSE:${t.message ?: ""}".take(120))
        }
    }

    override suspend fun dailyReadStorage(scope: String, keys: List<String>): DailyStorageResult {
        val resp = callSoft(
            WorkerProtocol.T_DAILY_STORAGE,
            json.encodeToString(DailyStoragePayload(scope, keys)),
            9000,
        ) ?: return DailyStorageResult(reason = "WORKER_ERROR")
        return try {
            json.decodeFromString(DailyStorageResult.serializer(), resp.data ?: "{}")
        } catch (t: Throwable) {
            DailyStorageResult(reason = "BAD_RESPONSE:${t.message ?: ""}".take(120))
        }
    }

    override suspend fun dailyCallApi(endpoint: String, dataJson: String): DailyApiResult {
        val resp = callSoft(
            WorkerProtocol.T_DAILY_API,
            json.encodeToString(DailyApiPayload(endpoint, dataJson)),
            18000,
        ) ?: return DailyApiResult(error = "WORKER_ERROR")
        return try {
            json.decodeFromString(DailyApiResult.serializer(), resp.data ?: "{}")
        } catch (t: Throwable) {
            DailyApiResult(error = "BAD_RESPONSE:${t.message ?: ""}".take(120))
        }
    }

    companion object {
        /** 构造 WorkerRequest 的辅助（供调试/测试） */
        fun request(id: String, slot: Int, type: String, payload: String = "{}") = WorkerRequest(id, slot, type, payload)
    }
}