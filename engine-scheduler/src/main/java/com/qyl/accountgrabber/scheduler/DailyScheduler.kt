package com.qyl.accountgrabber.scheduler

import android.content.Context
import com.qyl.accountgrabber.flow.DailyFlow
import com.qyl.accountgrabber.flow.TraceRecorder
import com.qyl.accountgrabber.model.AccountInfo
import com.qyl.accountgrabber.model.AccountRepository
import com.qyl.accountgrabber.model.AccountStatus
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.AutomationModes
import com.qyl.accountgrabber.model.ConfigRepository
import com.qyl.accountgrabber.model.DailyBatchInfo
import com.qyl.accountgrabber.model.DailyBatchStatus
import com.qyl.accountgrabber.model.DailyConfig
import com.qyl.accountgrabber.model.DailyRepository
import com.qyl.accountgrabber.model.DailyRunInfo
import com.qyl.accountgrabber.model.DailyRunStatus
import com.qyl.accountgrabber.model.DailyScope
import com.qyl.accountgrabber.model.DailySnapshot
import com.qyl.accountgrabber.model.DailyTargets
import com.qyl.accountgrabber.model.LogLevel
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate

/**
 * v1.1.0 每日任务调度（1.0 固定手动开始/停止 + 串行 + 槽位 0）：
 * - 独立批次/账号结果；不改变 accounts/groups/领取进度
 * - 与领取 Scheduler 通过 AutomationGate 互斥
 * - 每个账号开始/结束/异常都清槽位 Profile；正常成功立即下一个，无冷却等待
 */
class DailyScheduler(
    @Suppress("unused") private val context: Context,
    private val accountRepo: AccountRepository,
    private val dailyRepo: DailyRepository,
    private val configRepo: ConfigRepository,
    private val trace: TraceRecorder,
    private val connection: WorkerConnection,
    private val gate: AutomationGate,
    private val rulesProvider: () -> Rules,
    private val flowFactory: (PageGateway) -> DailyFlow,
    private val time: TimeSource = SystemTimeSource,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _snapshot = MutableStateFlow(DailySnapshot())
    val snapshot: StateFlow<DailySnapshot> = _snapshot.asStateFlow()

    private val control = Mutex()
    private var scope: CoroutineScope? = null
    private var job: Job? = null
    @Volatile private var stopping = false
    private val slot = 0

    fun isRunning(): Boolean = _snapshot.value.running

    /** App 启动恢复：上次每日批次若为 RUNNING 视为中断，标记 STOPPED/中断失败并清每日槽位 Profile；不自动恢复领取 */
    suspend fun recoverOnLaunch() {
        try {
            val cfg = configRepo.load()
            val latest = dailyRepo.latestBatch()
            if (latest != null && latest.status == DailyBatchStatus.RUNNING) {
                val now = time.now()
                for (r in dailyRepo.listRuns(latest.id)) {
                    if (r.status == DailyRunStatus.RUNNING || r.status == DailyRunStatus.PENDING) {
                        dailyRepo.updateRun(
                            r.copy(
                                status = DailyRunStatus.FAILED,
                                lastError = "INTERRUPTED_BY_APP_KILL",
                                lastStep = r.lastStep.ifBlank { "PREPARE" },
                                finishedAt = now,
                                updatedAt = now,
                            ),
                        )
                    }
                }
                dailyRepo.updateBatch(latest.copy(status = DailyBatchStatus.STOPPED, finishedAt = now))
                trace.log(LogLevel.WARN, "DAILY_SCHEDULER", "启动恢复：上次每日批次 ${latest.runDate} 在运行中被中断，已标记停止并清理槽位 Profile")
            }
            // 无论上次批次是否进行中，只要上次模式为每日任务且当前不在运行，清理一次每日槽位，避免残留 isGuest/任务库存影响领取
            if (cfg.lastAutomationMode == AutomationModes.DAILY) {
                clearSlotQuietly()
            }
            refreshSnapshotFromDb(cfg.dailyConfig)
        } catch (_: Throwable) {
        }
    }

    suspend fun start(): SchedulerOpResult = control.withLock {
        if (isRunning()) return SchedulerOpResult(false, "每日任务正在运行")
        if (gate.isOtherActive(AutomationModes.DAILY)) {
            return SchedulerOpResult(false, "账号领取模式正在运行/暂停，请先停止领取再开始每日任务")
        }
        val cfg = configRepo.load()
        val dc = cfg.dailyConfig
        dc.validationError()?.let { return SchedulerOpResult(false, it) }
        if (cfg.baseUrl.trim().isEmpty()) return SchedulerOpResult(false, "请先在设置中填写站点地址")
        if (!connection.ensureConnected(6000)) return SchedulerOpResult(false, "无法连接 Web Worker 进程（:web）")
        if (!gate.tryAcquire(AutomationModes.DAILY)) return SchedulerOpResult(false, "账号领取模式正在运行/暂停，请先停止领取再开始每日任务")

        val now = time.now()
        val runDate = LocalDate.now().toString()
        var batch = dailyRepo.getBatchByDate(runDate)
        if (batch == null) {
            val id = dailyRepo.createBatch(
                DailyBatchInfo(
                    runDate = runDate,
                    status = DailyBatchStatus.RUNNING,
                    scope = dc.scope,
                    groupIdsJson = json.encodeToString(dc.groupIds),
                    targetsJson = json.encodeToString(dc.targets),
                    configSnapshotJson = json.encodeToString(dc),
                    createdAt = now,
                    startedAt = now,
                ),
            )
            batch = dailyRepo.getBatchById(id) ?: run {
                gate.release(AutomationModes.DAILY)
                return SchedulerOpResult(false, "创建每日批次失败")
            }
        } else {
            // 已有同日批次：先不改成 RUNNING，等确认确有 PENDING 待执行账号后再更新，
            // 避免全部成功/无可执行账号被跳过时把已完成批次误标为 RUNNING。
        }
        val batchCfg = decodeBatchConfig(batch, dc)
        val accounts = selectAccounts(batch, dc)
        val existing = dailyRepo.listRuns(batch.id).associateBy { it.accountId }
        val pendingIds = mutableListOf<Long>()
        for (a in accounts) {
            if (a.password.isNullOrBlank()) continue
            val existingRun = existing[a.id]
            if (existingRun == null) {
                val rid = dailyRepo.insertRun(
                    DailyRunInfo(
                        batchId = batch.id,
                        accountId = a.id,
                        username = a.username,
                        groupId = a.groupId,
                        status = DailyRunStatus.PENDING,
                        sourceSlot = slot,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                pendingIds += rid
            } else if (existingRun.status == DailyRunStatus.PENDING) {
                pendingIds += existingRun.id
            } else if (existingRun.status == DailyRunStatus.RUNNING) {
                dailyRepo.updateRun(existingRun.copy(status = DailyRunStatus.PENDING, updatedAt = now))
                pendingIds += existingRun.id
            }
        }
        val allRuns = dailyRepo.listRuns(batch.id)
        if (pendingIds.isEmpty() && allRuns.none { it.status == DailyRunStatus.PENDING }) {
            val msg = if (allRuns.isNotEmpty() && allRuns.all { it.status == DailyRunStatus.SUCCESS }) {
                "今日全部账号已完成，已跳过"
            } else {
                "没有可执行的账号（需要成功且有密码；失败账号请点「重试失败」）"
            }
            if (allRuns.isEmpty()) {
                dailyRepo.updateBatch(batch.copy(status = DailyBatchStatus.COMPLETED, finishedAt = time.now()))
            }
            gate.release(AutomationModes.DAILY)
            refreshSnapshotFromDb(dc)
            return SchedulerOpResult(false, msg)
        }
        if (batch.status != DailyBatchStatus.RUNNING || batch.finishedAt != null) {
            batch = batch.copy(status = DailyBatchStatus.RUNNING, startedAt = batch.startedAt.takeIf { it > 0 } ?: now, finishedAt = null)
            dailyRepo.updateBatch(batch)
        }
        try {
            configRepo.save(cfg.copy(lastAutomationMode = AutomationModes.DAILY))
        } catch (_: Throwable) {
        }
        trace.log(LogLevel.INFO, "DAILY_SCHEDULER", "每日任务开始：批次 $runDate，待执行 ${pendingIds.size} 个账号（串行，无等待）")
        stopping = false
        _snapshot.value = DailySnapshot(
            running = true,
            batchId = batch.id,
            runDate = batch.runDate,
            status = DailyBatchStatus.RUNNING,
            runs = dailyRepo.listRuns(batch.id),
            targets = batchCfg.targets,
            config = batchCfg,
            message = "每日任务运行中",
        )
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = sc
        job = sc.launch { runLoop(batch.id, batchCfg) }
        SchedulerOpResult(true)
    }

    suspend fun stop(): SchedulerOpResult = control.withLock {
        if (!isRunning()) return SchedulerOpResult(false, "每日任务当前未在运行")
        stopping = true
        val sc = scope
        scope = null
        job?.cancel()
        job = null
        if (sc != null) withTimeoutOrNull(2000) { sc.coroutineContext[Job]?.join() }
        val now = time.now()
        val batchId = _snapshot.value.batchId
        if (batchId != null) {
            val batch = dailyRepo.getBatchById(batchId)
            if (batch != null) dailyRepo.updateBatch(batch.copy(status = DailyBatchStatus.STOPPED, finishedAt = now))
        }
        try {
            trace.log(LogLevel.WARN, "DAILY_SCHEDULER", "每日任务已停止：清理每日槽位 Profile；不自动恢复领取")
        } catch (_: Throwable) {
        }
        clearSlotQuietly(true)
        gate.release(AutomationModes.DAILY)
        refreshSnapshotFromDb()
        SchedulerOpResult(true)
    }

    /** 手动重试失败/部分成功账号（使用当前账号密码；账号已删除则跳过） */
    suspend fun retryFailed(): SchedulerOpResult = control.withLock {
        if (isRunning()) return SchedulerOpResult(false, "每日任务运行中")
        if (gate.isOtherActive(AutomationModes.DAILY)) return SchedulerOpResult(false, "账号领取模式正在运行/暂停，请先停止领取")
        val cfg = configRepo.load()
        val dc = cfg.dailyConfig
        val batch = dailyRepo.latestBatch() ?: return SchedulerOpResult(false, "没有可重试的每日批次")
        if (batch.runDate != LocalDate.now().toString()) return SchedulerOpResult(false, "最近批次不是今日，无法重试历史批次")
        val runs = dailyRepo.listRuns(batch.id)
        val targets = runs.filter { it.status == DailyRunStatus.FAILED || it.status == DailyRunStatus.PARTIAL }
        if (targets.isEmpty()) return SchedulerOpResult(false, "没有失败或部分成功的账号需要重试")
        if (!connection.ensureConnected(6000)) return SchedulerOpResult(false, "无法连接 Web Worker 进程（:web）")
        if (!gate.tryAcquire(AutomationModes.DAILY)) return SchedulerOpResult(false, "账号领取模式正在运行/暂停，请先停止领取")
        val now = time.now()
        for (r in targets) {
            dailyRepo.updateRun(r.copy(status = DailyRunStatus.PENDING, lastError = null, finishedAt = null, updatedAt = now))
        }
        dailyRepo.updateBatch(batch.copy(status = DailyBatchStatus.RUNNING, finishedAt = null))
        val batchCfg = decodeBatchConfig(batch, dc)
        try {
            configRepo.save(cfg.copy(lastAutomationMode = AutomationModes.DAILY))
        } catch (_: Throwable) {
        }
        trace.log(LogLevel.INFO, "DAILY_SCHEDULER", "重试失败账号 ${targets.size} 个（${targets.joinToString("、") { it.username }}）")
        stopping = false
        _snapshot.value = DailySnapshot(
            running = true,
            batchId = batch.id,
            runDate = batch.runDate,
            status = DailyBatchStatus.RUNNING,
            runs = dailyRepo.listRuns(batch.id),
            targets = batchCfg.targets,
            config = batchCfg,
            message = "每日任务重试中",
        )
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = sc
        job = sc.launch { runLoop(batch.id, batchCfg) }
        SchedulerOpResult(true)
    }

    // ---------------- 内部执行 ----------------

    private suspend fun runLoop(batchId: Long, batchCfg: DailyConfig) {
        val cfg = configRepo.load()
        var fatal: String? = null
        try {
            while (!stopping) {
                val next = dailyRepo.listRuns(batchId).firstOrNull { it.status == DailyRunStatus.PENDING } ?: break
                val account = accountRepo.listAccounts(next.groupId, AccountStatus.SUCCESS, null, 500, 0)
                    .firstOrNull { it.id == next.accountId && !it.password.isNullOrBlank() }
                if (account == null) {
                    val now = time.now()
                    dailyRepo.updateRun(
                        next.copy(
                            status = DailyRunStatus.FAILED,
                            lastStep = "PREPARE",
                            lastError = "账号不存在或缺少密码",
                            finishedAt = now,
                            updatedAt = now,
                        ),
                    )
                    publish(batchId, batchCfg, currentAccount = null, message = "跳过已删除账号")
                    continue
                }
                runOne(batchId, next, account, cfg, batchCfg)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            fatal = t.message ?: t.javaClass.simpleName
            try {
                trace.log(LogLevel.ERROR, "DAILY_SCHEDULER", "每日任务循环异常：$fatal")
            } catch (_: Throwable) {
            }
        } finally {
            clearSlotQuietly()
            gate.release(AutomationModes.DAILY)
            // 先清空运行句柄，publish 才能计算 running=false（避免批次完成后 UI 仍显示“正在执行/运行中”）
            scope = null
            job = null
            val batch = dailyRepo.getBatchById(batchId)
            val now = time.now()
            if (batch != null) {
                val stopped = stopping || fatal != null
                val newStatus = if (stopped) DailyBatchStatus.STOPPED else DailyBatchStatus.COMPLETED
                dailyRepo.updateBatch(batch.copy(status = newStatus, finishedAt = now))
            }
            publish(batchId, batchCfg, currentAccount = null, message = if (fatal != null) "每日任务异常：$fatal" else "每日任务结束")
            stopping = false
        }
    }

    private suspend fun runOne(
        batchId: Long,
        run: DailyRunInfo,
        account: AccountInfo,
        cfg: AppConfig,
        batchCfg: DailyConfig,
    ) {
        val started = time.now()
        var cur = run.copy(
            status = DailyRunStatus.RUNNING,
            attemptCount = run.attemptCount + 1,
            lastStep = "PREPARE",
            lastError = null,
            sourceSlot = slot,
            startedAt = started,
            finishedAt = null,
            updatedAt = started,
        )
        dailyRepo.updateRun(cur)
        publish(batchId, batchCfg, currentAccount = account.id, message = "正在执行 ${account.username}")

        val gateway = RemotePageGateway(slot, connection)
        val rules = rulesProvider()
        val flow = flowFactory(gateway)
        val execCfg = cfg.copy(dailyConfig = batchCfg)
        var resultMissing = false
        try {
            val res = flow.run(
                account = account,
                config = execCfg,
                rules = rules,
                dailyRunId = cur.id,
                onStep = { step ->
                    cur = cur.copy(lastStep = step, updatedAt = time.now())
                    dailyRepo.updateRun(cur)
                    publish(batchId, batchCfg, currentAccount = account.id, message = "正在执行 ${account.username} · $step")
                },
                onCounts = { shelf, like, read ->
                    cur = cur.copy(shelfCount = shelf, likeCount = like, readCount = read, updatedAt = time.now())
                    dailyRepo.updateRun(cur)
                    publish(batchId, batchCfg, currentAccount = account.id, message = "正在执行 ${account.username} · ${cur.lastStep}")
                },
                onFlags = { sign, claim, cleanup, logout ->
                    cur = cur.copy(signInDone = sign, claimDone = claim, cleanupDone = cleanup, logoutDone = logout, updatedAt = time.now())
                    dailyRepo.updateRun(cur)
                },
            )
            val finished = time.now()
            cur = cur.copy(
                status = res.status,
                shelfCount = res.shelfCount,
                likeCount = res.likeCount,
                readCount = res.readCount,
                signInDone = res.signInDone,
                claimDone = res.claimDone,
                cleanupDone = res.cleanupDone,
                logoutDone = res.logoutDone,
                lastStep = res.lastStep.ifBlank { cur.lastStep },
                lastError = res.lastError,
                evidenceLogId = res.evidenceLogId ?: cur.evidenceLogId,
                finishedAt = finished,
                updatedAt = finished,
            )
            dailyRepo.updateRun(cur)
            try {
                trace.log(
                    if (res.status == DailyRunStatus.SUCCESS) LogLevel.INFO else LogLevel.WARN,
                    "DAILY_SCHEDULER",
                    "账号 ${account.username} 每日任务结束：${res.status.name}（收藏 ${res.shelfCount}/${batchCfg.targets.shelf}，点赞 ${res.likeCount}/${batchCfg.targets.like}，阅读 ${res.readCount}/${batchCfg.targets.read}，签到=${res.signInDone}，领奖=${res.claimDone}，书架=${res.cleanupDone}，退出=${res.logoutDone}）${res.lastError?.let { "；$it" } ?: ""}",
                    slot = slot,
                    dailyRunId = cur.id,
                )
            } catch (_: Throwable) {
            }
        } catch (c: CancellationException) {
            val now = time.now()
            cur = cur.copy(status = DailyRunStatus.FAILED, lastError = "STOPPED_BY_USER", finishedAt = now, updatedAt = now)
            try { dailyRepo.updateRun(cur) } catch (_: Throwable) {}
            throw c
        } catch (t: Throwable) {
            resultMissing = true
            val now = time.now()
            cur = cur.copy(
                status = DailyRunStatus.FAILED,
                lastError = "${t.javaClass.simpleName}:${t.message ?: ""}".take(500),
                finishedAt = now,
                updatedAt = now,
            )
            dailyRepo.updateRun(cur)
            try {
                trace.log(LogLevel.ERROR, "DAILY_SCHEDULER", "账号 ${account.username} 每日任务异常：${cur.lastError}", slot = slot, dailyRunId = cur.id)
            } catch (_: Throwable) {
            }
        } finally {
            // 每个账号结束后立即清空槽位 Profile（无论成功/失败/停止；无等待直接下一个）
            clearSlotQuietly()
            try {
                if (resultMissing) {
                    trace.log(LogLevel.WARN, "DAILY_SCHEDULER", "账号 ${account.username} 异常结束，槽位已清理")
                }
            } catch (_: Throwable) {
            }
            publish(batchId, batchCfg, currentAccount = null, message = "账号 ${account.username} 结束：${cur.status.name}")
        }
    }

    private suspend fun publish(batchId: Long, batchCfg: DailyConfig, currentAccount: Long?, message: String) {
        try {
            val batch = dailyRepo.getBatchById(batchId)
            val runs = dailyRepo.listRuns(batchId)
            _snapshot.value = DailySnapshot(
                running = !stopping && scope != null && job?.isActive == true,
                batchId = batchId,
                runDate = batch?.runDate ?: LocalDate.now().toString(),
                status = batch?.status,
                currentAccountId = currentAccount,
                currentUsername = runs.firstOrNull { it.accountId == currentAccount }?.username ?: "",
                currentStep = runs.firstOrNull { it.accountId == currentAccount }?.lastStep ?: "",
                message = message,
                runs = runs,
                targets = batchCfg.targets,
                config = batchCfg,
            )
        } catch (_: Throwable) {
        }
    }

    private suspend fun refreshSnapshotFromDb(dailyConfig: DailyConfig? = null) {
        try {
            val cfg = dailyConfig ?: configRepo.load().dailyConfig
            val batch = dailyRepo.latestBatch()
            val runs = batch?.let { dailyRepo.listRuns(it.id) } ?: emptyList()
            val batchCfg = batch?.let { decodeBatchConfig(it, cfg) } ?: cfg
            _snapshot.value = DailySnapshot(
                running = false,
                batchId = batch?.id,
                runDate = batch?.runDate ?: "",
                status = batch?.status,
                runs = runs,
                targets = batchCfg.targets,
                config = batchCfg,
                message = "",
            )
        } catch (_: Throwable) {
        }
    }

    private suspend fun clearSlotQuietly(logIt: Boolean = false) {
        try {
            val gw = RemotePageGateway(slot, connection)
            gw.clearSession()
            if (logIt) trace.log(LogLevel.INFO, "DAILY_SCHEDULER", "已清空每日槽位 $slot 的 Profile/Cookie/本地存储")
        } catch (_: Throwable) {
        }
    }

    private fun decodeBatchConfig(batch: DailyBatchInfo, fallback: DailyConfig): DailyConfig {
        return try {
            val base = json.decodeFromString(DailyConfig.serializer(), batch.configSnapshotJson)
            base
        } catch (_: Throwable) {
            fallback
        }
    }

    private suspend fun selectAccounts(batch: DailyBatchInfo, fallbackCfg: DailyConfig): List<AccountInfo> {
        val dc = decodeBatchConfig(batch, fallbackCfg)
        val all = accountRepo.listAccounts(null, AccountStatus.SUCCESS, null, 500, 0)
        return when (dc.scope) {
            DailyScope.ALL -> all
            DailyScope.GROUPS -> all.filter { it.groupId in dc.groupIds }
        }.filter { !it.password.isNullOrBlank() }
    }
}