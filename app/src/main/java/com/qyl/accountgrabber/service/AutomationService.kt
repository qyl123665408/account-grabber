package com.qyl.accountgrabber.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.qyl.accountgrabber.App
import com.qyl.accountgrabber.MainActivity
import com.qyl.accountgrabber.R
import com.qyl.accountgrabber.model.SchedulerSnapshot
import com.qyl.accountgrabber.model.SchedulerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 前台服务（specialUse，计划书 9.3）：常驻通知显示模式/分组进度/各任务倒计时/状态，提供暂停·继续/停止按钮；
 * 运行期持有 PARTIAL_WAKE_LOCK（keepAwake=true）；随服务生命周期启停 HTTP 服务。
 */
class AutomationService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var observing = false
    private var lastNotifyAt = 0L
    private var lastNotifyKey = ""

    private val container get() = (application as App).container

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START, null -> startUp()
            ACTION_PAUSE -> scope.launch { container.scheduler.pause() }
            ACTION_RESUME -> scope.launch { container.scheduler.resume() }
            ACTION_RUN_NOW -> scope.launch { container.scheduler.runImmediately() }
            ACTION_STOP -> scope.launch {
                container.scheduler.stop()
                container.stopHttpServer()
                releaseWake()
                stopForegroundCompat()
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun startUp() {
        startForeground(NOTIFICATION_ID, buildNotification(container.scheduler.snapshot.value))
        if (!observing) {
            observing = true
            scope.launch {
                val cfg = runCatching { container.configRepo.load() }.getOrNull()
                acquireWakeIfNeeded(cfg?.keepAwake ?: true)
                container.ensureHttpServer()
                container.scheduler.restoreIfNeeded()
            }
            scope.launch {
                container.scheduler.snapshot.collect { s -> maybeNotify(s) }
            }
        }
    }

    private fun acquireWakeIfNeeded(keepAwake: Boolean) {
        if (!keepAwake) return
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AccountGrabber:automation").apply {
                setReferenceCounted(false)
                acquire(12 * 3600 * 1000L)
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseWake() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    private fun maybeNotify(s: SchedulerSnapshot) {
        val now = System.currentTimeMillis()
        val key = "${s.state}|${s.currentGroup?.id}|${s.currentGroup?.claimed}|${s.mode}|${s.tasks.joinToString(",") { "${it.slot}:${it.state}:${it.countdownSec}" }}"
        if (key == lastNotifyKey && now - lastNotifyAt < 1000) return
        lastNotifyAt = now
        lastNotifyKey = key
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(s))
        // 停止后自动退出前台
        if (s.state == SchedulerState.STOPPED || s.state == SchedulerState.IDLE) {
            container.stopHttpServer()
            releaseWake()
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun buildNotification(s: SchedulerSnapshot): Notification {
        val stateText = when (s.state) {
            SchedulerState.IDLE -> "未运行"
            SchedulerState.RUNNING -> "运行中"
            SchedulerState.PAUSED -> "已暂停"
            SchedulerState.STAGNATED -> "已满一组，等待继续"
            SchedulerState.STOPPED -> "已停止"
        }
        val modeText = if (s.mode.name == "PARALLEL") "无痕并行 ×${s.concurrency}" else "串行"
        val groupText = s.currentGroup?.let { "｜${it.name} ${it.claimed}/${it.sizeLimit}" } ?: ""
        val first = "${stateText}｜$modeText$groupText"
        val countdown = s.tasks.filter { it.nextRunAt != null }.minOfOrNull { it.countdownSec }
        val second = if (countdown != null && s.state == SchedulerState.RUNNING) {
            "最近任务 ${countdown}s 后执行｜" + s.tasks.joinToString(" ") { "槽${it.slot}:${it.countdownSec}s/${it.intervalSec}s" }
        } else {
            s.tasks.joinToString(" ") { "槽${it.slot}:${it.state}/${it.intervalSec}s" }
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val contentIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(first)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$first\n$second"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
        when (s.state) {
            SchedulerState.RUNNING -> {
                builder.addAction(0, "暂停", servicePendingIntent(ACTION_PAUSE, 1, flags))
                builder.addAction(0, "立即执行", servicePendingIntent(ACTION_RUN_NOW, 3, flags))
            }
            SchedulerState.PAUSED -> builder.addAction(0, "继续", servicePendingIntent(ACTION_RESUME, 2, flags))
            else -> {}
        }
        if (s.state != SchedulerState.IDLE && s.state != SchedulerState.STOPPED) {
            builder.addAction(0, "停止", servicePendingIntent(ACTION_STOP, 4, flags))
        }
        return builder.build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int, flags: Int): PendingIntent =
        PendingIntent.getService(this, requestCode, Intent(this, AutomationService::class.java).setAction(action), flags)

    private fun stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        } catch (_: Throwable) {
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(CHANNEL_ID, "自动化运行状态", NotificationManager.IMPORTANCE_LOW)
                ch.description = "显示领取进度与倒计时，提供暂停/继续/停止操作"
                ch.setShowBadge(false)
                nm.createNotificationChannel(ch)
            }
        }
    }

    override fun onDestroy() {
        releaseWake()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "automation"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.qyl.accountgrabber.action.START"
        const val ACTION_PAUSE = "com.qyl.accountgrabber.action.PAUSE"
        const val ACTION_RESUME = "com.qyl.accountgrabber.action.RESUME"
        const val ACTION_RUN_NOW = "com.qyl.accountgrabber.action.RUN_NOW"
        const val ACTION_STOP = "com.qyl.accountgrabber.action.STOP"

        fun start(context: Context) {
            try {
                val intent = Intent(context, AutomationService::class.java).setAction(ACTION_START)
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
            }
        }

        fun stopService(context: Context) {
            try {
                val intent = Intent(context, AutomationService::class.java).setAction(ACTION_STOP)
                context.startService(intent)
            } catch (_: Throwable) {
                try {
                    context.stopService(Intent(context, AutomationService::class.java))
                } catch (_: Throwable) {
                }
            }
        }
    }
}