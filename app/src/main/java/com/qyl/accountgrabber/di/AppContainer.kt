package com.qyl.accountgrabber.di

import android.app.Application
import android.content.pm.ApplicationInfo
import com.qyl.accountgrabber.config.RulesStore
import com.qyl.accountgrabber.data.crypto.KeystoreFieldCipher
import com.qyl.accountgrabber.data.db.AppDatabase
import com.qyl.accountgrabber.data.evidence.EvidenceStore
import com.qyl.accountgrabber.data.repo.AccountRepositoryImpl
import com.qyl.accountgrabber.data.repo.ConfigRepositoryImpl
import com.qyl.accountgrabber.data.repo.DailyRepositoryImpl
import com.qyl.accountgrabber.data.repo.GroupRepositoryImpl
import com.qyl.accountgrabber.data.repo.LogRepositoryImpl
import com.qyl.accountgrabber.data.repo.TaskRepositoryImpl
import com.qyl.accountgrabber.flow.ClaimFlow
import com.qyl.accountgrabber.flow.DailyFlow
import com.qyl.accountgrabber.flow.EvidenceFiles
import com.qyl.accountgrabber.flow.EvidenceWriter
import com.qyl.accountgrabber.flow.TraceRecorder
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.AppVersionInfo
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.recognition.DomTextRecognizer
import com.qyl.accountgrabber.recognition.OcrRecognizer
import com.qyl.accountgrabber.scheduler.AutomationGate
import com.qyl.accountgrabber.scheduler.DailyScheduler
import com.qyl.accountgrabber.scheduler.Scheduler
import com.qyl.accountgrabber.scheduler.WorkerConnection
import com.qyl.accountgrabber.server.ApiServer
import com.qyl.accountgrabber.server.MockState
import com.qyl.accountgrabber.update.UpdateManager
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 手写依赖注入容器（计划书第 2 节）：仅在主进程创建；Worker 进程（:web）不构建任何仓库/数据库对象。
 */
class AppContainer(val app: Application) {

    val time = SystemTimeSource
    val db: AppDatabase by lazy { AppDatabase.build(app) }
    val cipher by lazy { KeystoreFieldCipher() }
    val groupRepo by lazy { GroupRepositoryImpl(db, cipher, time) }
    val accountRepo by lazy { AccountRepositoryImpl(db, cipher, time) }
    val taskRepo by lazy { TaskRepositoryImpl(db) }
    val logRepo by lazy { LogRepositoryImpl(db) }
    val configRepo by lazy { ConfigRepositoryImpl(db, cipher) }
    val dailyRepo by lazy { DailyRepositoryImpl(db) }
    val automationGate by lazy { AutomationGate() }
    val rulesStore by lazy { RulesStore(File(app.filesDir, "rules.json")) }
    val evidenceStore by lazy { EvidenceStore(app.filesDir) }
    val ocrRecognizer: OcrRecognizer by lazy { OcrRecognizer() }
    val connection by lazy { WorkerConnection(app) }

    val traceRecorder: TraceRecorder by lazy {
        TraceRecorder(
            logRepo = logRepo,
            evidence = EvidenceWriter { attemptId, step, timestamp, screenshotPng, pageText ->
                val paths = evidenceStore.save(attemptId, step, timestamp, screenshotPng, pageText)
                EvidenceFiles(paths.screenshotPath, paths.pageTextPath)
            },
            time = time,
        )
    }

    val versionInfo: AppVersionInfo by lazy {
        @Suppress("DEPRECATION")
        val pi = app.packageManager.getPackageInfo(app.packageName, 0)
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        AppVersionInfo(pi.versionName ?: "0.0.0", code)
    }

    val isDebugBuild: Boolean
        get() = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    val scheduler: Scheduler by lazy {
        Scheduler(
            context = app,
            groupRepo = groupRepo,
            accountRepo = accountRepo,
            taskRepo = taskRepo,
            configRepo = configRepo,
            trace = traceRecorder,
            connection = connection,
            rulesProvider = { rulesStore.load() },
            flowFactory = { gateway ->
                ClaimFlow(
                    gateway = gateway,
                    accountRepo = accountRepo,
                    trace = traceRecorder,
                    recognition = DomTextRecognizer(),
                    ocr = ocrRecognizer,
                    time = time,
                )
            },
            time = time,
            versionName = versionInfo.versionName,
            versionCode = versionInfo.versionCode,
            gate = automationGate,
        )
    }

    val dailyScheduler: DailyScheduler by lazy {
        DailyScheduler(
            context = app,
            accountRepo = accountRepo,
            dailyRepo = dailyRepo,
            configRepo = configRepo,
            trace = traceRecorder,
            connection = connection,
            gate = automationGate,
            rulesProvider = { rulesStore.load() },
            flowFactory = { gateway ->
                DailyFlow(
                    gateway = gateway,
                    trace = traceRecorder,
                    time = time,
                    appVersion = "${versionInfo.versionName}(${versionInfo.versionCode})",
                )
            },
            time = time,
        )
    }

    val updateManager: UpdateManager by lazy {
        UpdateManager(
            context = app,
            configRepo = configRepo,
            localVersionCode = versionInfo.versionCode,
            localVersionName = versionInfo.versionName,
            isDebugBuild = isDebugBuild,
            time = time,
        )
    }

    // ---------------- HTTP 服务（接口 + Mock 站点） ----------------

    private val mockState = MockState()

    @Volatile private var apiTokenCache: String = ""
    @Volatile private var mockEnabledCache: Boolean = true
    @Volatile private var apiServer: ApiServer? = null
    val serverStatus = MutableStateFlow("HTTP 服务未启动")

    suspend fun refreshServerCaches() {
        try {
            val cfg = configRepo.load()
            apiTokenCache = cfg.apiToken
            mockEnabledCache = cfg.mockEnabled
        } catch (_: Throwable) {
        }
    }

    /** 启动 HTTP 服务（随前台服务/开始领取启动）；端口占用/失败时写入 serverStatus 并返回 false */
    suspend fun ensureHttpServer(): Boolean {
        val cfg = try {
            configRepo.load()
        } catch (_: Throwable) {
            return false
        }
        apiTokenCache = cfg.apiToken
        mockEnabledCache = cfg.mockEnabled
        val current = apiServer
        if (current != null && current.wasStarted()) return true
        stopHttpServer()
        return try {
            val server = ApiServer(
                port = cfg.httpPort,
                hostname = ApiServer.hostFor(cfg.httpBindLan),
                tokenProvider = { apiTokenCache },
                groups = groupRepo,
                accounts = accountRepo,
                scheduler = scheduler,
                versionName = versionInfo.versionName,
                versionCode = versionInfo.versionCode,
                mockEnabled = { mockEnabledCache },
                mockState = mockState,
            )
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            apiServer = server
            serverStatus.value = buildAddressText(cfg)
            true
        } catch (t: Throwable) {
            serverStatus.value = "HTTP 服务启动失败（端口 ${cfg.httpPort} 可能被占用）：${t.message ?: t.javaClass.simpleName}"
            false
        }
    }

    fun stopHttpServer() {
        try {
            apiServer?.stop()
        } catch (_: Throwable) {
        }
        apiServer = null
        serverStatus.value = "HTTP 服务未启动"
    }

    /** 本机回环基址（Mock 测试面板用） */
    fun localBaseUrl(): String {
        val port = try {
            apiServer?.listeningPort?.takeIf { it > 0 } ?: 0
        } catch (_: Throwable) {
            0
        }
        return if (port > 0) "http://127.0.0.1:$port" else ""
    }

    fun mockStateRef(): MockState = mockState

    private fun buildAddressText(cfg: AppConfig): String {
        val port = apiServer?.listeningPort ?: cfg.httpPort
        if (!cfg.httpBindLan) return "仅本机：http://127.0.0.1:$port（局域网不可访问）"
        val ips = lanIpv4Addresses()
        return if (ips.isEmpty()) {
            "已监听 0.0.0.0:$port（未发现局域网 IPv4 地址）"
        } else {
            "局域网地址：" + ips.joinToString("、") { "http://$it:$port" }
        }
    }

    private fun lanIpv4Addresses(): List<String> {
        val out = ArrayList<String>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return out
            for (nif in ifaces) {
                try {
                    if (!nif.isUp || nif.isLoopback) continue
                    for (addr in nif.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            out.add(addr.hostAddress ?: continue)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
        return out.distinct()
    }
}