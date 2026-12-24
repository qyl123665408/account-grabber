package com.qyl.accountgrabber.worker

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * 唯一的 Web Worker 进程（android:process=":web"）：主进程通过绑定本服务下发指令。
 * 本进程不做 UI、不访问数据库、不写业务数据；只持有 WebView 与 Profile。
 */
class WebHostService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var host: WebHost
    private var replyMessenger: Messenger? = null

    private val handler = Handler(Looper.getMainLooper()) { msg ->
        when (msg.what) {
            WorkerProtocol.MSG_REGISTER -> {
                replyMessenger = msg.replyTo
                true
            }
            WorkerProtocol.MSG_REQUEST -> {
                handleRequest(msg)
                true
            }
            else -> false
        }
    }

    private val messenger = Messenger(handler)

    override fun onCreate() {
        super.onCreate()
        val ipcDir = File(filesDir, "ipc")
        host = WebHost(WebSessionRegistry(applicationContext, ipcDir))
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun handleRequest(msg: Message) {
        val data = msg.data
        val req = WorkerRequest(
            id = data.getString(WorkerProtocol.KEY_ID) ?: return,
            slot = data.getInt(WorkerProtocol.KEY_SLOT, 0),
            type = data.getString(WorkerProtocol.KEY_TYPE) ?: return,
            payload = data.getString(WorkerProtocol.KEY_PAYLOAD) ?: "{}",
        )
        val target = replyMessenger ?: msg.replyTo
        scope.launch {
            val resp = host.handle(req)
            val replyData = Bundle().apply {
                putString(WorkerProtocol.KEY_ID, resp.id)
                putBoolean(WorkerProtocol.KEY_OK, resp.ok)
                putString(WorkerProtocol.KEY_ERROR, resp.error)
                putString(WorkerProtocol.KEY_FILE, resp.file)
                putString(WorkerProtocol.KEY_DATA, resp.data)
            }
            val replyMsg = Message.obtain().apply {
                what = WorkerProtocol.MSG_RESPONSE
                this.data = replyData
            }
            try {
                target?.send(replyMsg)
            } catch (t: Throwable) {
                // V1.08：应答 Bundle 发送失败（如快照过大超 Binder 事务限制）时不能静默吞掉，
                // 否则主进程只能等到 IPC 超时才报 WORKER_TIMEOUT；改为立即回一条最小错误应答便于诊断与快速恢复。
                try {
                    val err = ("WORKER_SEND_FAILED:${t.javaClass.simpleName}:${t.message ?: ""}").take(240)
                    val fbData = Bundle().apply {
                        putString(WorkerProtocol.KEY_ID, resp.id)
                        putBoolean(WorkerProtocol.KEY_OK, false)
                        putString(WorkerProtocol.KEY_ERROR, err)
                    }
                    val fbMsg = Message.obtain().apply {
                        what = WorkerProtocol.MSG_RESPONSE
                        this.data = fbData
                    }
                    target?.send(fbMsg)
                } catch (_: Throwable) {
                }
            }
            if (req.type == WorkerProtocol.T_SHUTDOWN) {
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        try {
            host.shutdown()
        } catch (_: Throwable) {
        }
        scope.cancel()
        super.onDestroy()
    }
}