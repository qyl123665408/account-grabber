package com.qyl.accountgrabber.scheduler

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.qyl.accountgrabber.model.ClassifiedFailure
import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.worker.WebHostService
import com.qyl.accountgrabber.worker.WorkerProtocol
import com.qyl.accountgrabber.worker.WorkerResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Worker 进程崩溃/超时/协议错误（带 FailureType，流程层可直接使用） */
class WorkerCallException(
    val kind: Kind,
    message: String,
    override val failureType: FailureType,
) : Exception(message), ClassifiedFailure {
    enum class Kind { DISCONNECTED, TIMEOUT, WORKER_ERROR }
}

/**
 * 主进程 → WebHostService（:web 进程）的 Messenger 客户端（计划书 1.2）。
 * 单一绑定、按请求 id 关联应答；超时/断开转为带分类的异常。
 */
class WorkerConnection(private val context: Context) {

    private val pending = ConcurrentHashMap<String, CompletableDeferred<WorkerResponse>>()
    @Volatile
    private var remote: Messenger? = null
    private var connecting: CompletableDeferred<Boolean>? = null
    @Volatile
    private var bound: Boolean = false
    private val seq = AtomicLong(0)

    private val incoming = Handler(Looper.getMainLooper()) { msg ->
        if (msg.what == WorkerProtocol.MSG_RESPONSE) {
            val d = msg.data
            val id = d.getString(WorkerProtocol.KEY_ID)
            if (id != null) {
                val resp = WorkerResponse(
                    id = id,
                    ok = d.getBoolean(WorkerProtocol.KEY_OK, false),
                    error = d.getString(WorkerProtocol.KEY_ERROR),
                    file = d.getString(WorkerProtocol.KEY_FILE),
                    data = d.getString(WorkerProtocol.KEY_DATA),
                )
                pending.remove(id)?.complete(resp)
            }
        }
        true
    }
    private val replyMessenger = Messenger(incoming)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val m = service?.let { Messenger(it) }
            remote = m
            if (m != null) {
                try {
                    val reg = Message.obtain(null, WorkerProtocol.MSG_REGISTER)
                    reg.replyTo = replyMessenger
                    m.send(reg)
                } catch (_: Throwable) {
                }
            }
            connecting?.complete(m != null)
            connecting = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remote = null
            failAllPending("Web Worker 进程已断开")
        }

        override fun onBindingDied(name: ComponentName?) {
            remote = null
            failAllPending("Web Worker 绑定失效")
        }
    }

    private fun failAllPending(reason: String) {
        val keys = pending.keys.toList()
        for (k in keys) {
            pending.remove(k)?.completeExceptionally(
                WorkerCallException(WorkerCallException.Kind.DISCONNECTED, reason, FailureType.WORKER_CRASH)
            )
        }
    }

    fun isConnected(): Boolean = remote != null

    suspend fun ensureConnected(timeoutMs: Long = 6000): Boolean {
        if (remote != null) return true
        return withContext(Dispatchers.Main.immediate) {
            val deferred = CompletableDeferred<Boolean>()
            connecting = deferred
            if (!bound) {
                bound = try {
                    val intent = Intent(context, WebHostService::class.java)
                    context.bindService(intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
                } catch (_: Throwable) {
                    false
                }
            }
            if (!bound) {
                connecting = null
                return@withContext false
            }
            val r = withTimeoutOrNull(timeoutMs) { deferred.await() }
            r == true && remote != null
        }
    }

    suspend fun call(type: String, slot: Int, payload: String, timeoutMs: Long): WorkerResponse {
        if (remote == null) {
            if (!ensureConnected()) {
                throw WorkerCallException(WorkerCallException.Kind.DISCONNECTED, "无法连接 Web Worker 进程", FailureType.WORKER_CRASH)
            }
        }
        val target = remote ?: throw WorkerCallException(WorkerCallException.Kind.DISCONNECTED, "Web Worker 未连接", FailureType.WORKER_CRASH)
        val id = "r${seq.incrementAndGet()}-${UUID.randomUUID().toString().take(8)}"
        val deferred = CompletableDeferred<WorkerResponse>()
        pending[id] = deferred
        try {
            val msg = Message.obtain(null, WorkerProtocol.MSG_REQUEST).apply {
                data = Bundle().apply {
                    putString(WorkerProtocol.KEY_ID, id)
                    putInt(WorkerProtocol.KEY_SLOT, slot)
                    putString(WorkerProtocol.KEY_TYPE, type)
                    putString(WorkerProtocol.KEY_PAYLOAD, payload)
                }
            }
            try {
                target.send(msg)
            } catch (t: Throwable) {
                remote = null
                throw WorkerCallException(WorkerCallException.Kind.DISCONNECTED, "发送 Worker 指令失败：${t.message ?: ""}", FailureType.WORKER_CRASH)
            }
            val resp = withTimeoutOrNull(timeoutMs.coerceAtLeast(1000)) { deferred.await() }
            return resp ?: throw WorkerCallException(
                WorkerCallException.Kind.TIMEOUT, "Worker 响应超时（$type，${timeoutMs}ms）", FailureType.WORKER_TIMEOUT
            )
        } finally {
            pending.remove(id)
        }
    }

    fun unbind() {
        try {
            if (bound) context.unbindService(connection)
        } catch (_: Throwable) {
        }
        bound = false
        remote = null
        failAllPending("Web Worker 已解绑")
    }
}