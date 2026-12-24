package com.qyl.accountgrabber.scheduler

import android.content.Context
import com.qyl.accountgrabber.config.AppConfigValidator
import com.qyl.accountgrabber.flow.ClaimContext
import com.qyl.accountgrabber.flow.ClaimFlow
import com.qyl.accountgrabber.flow.ClaimResult
import com.qyl.accountgrabber.flow.FailureClassifier
import com.qyl.accountgrabber.flow.TraceRecorder
import com.qyl.accountgrabber.model.AccountRepository
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.ClassifiedFailure
import com.qyl.accountgrabber.model.ConfigRepository
import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.GroupProgress
import com.qyl.accountgrabber.model.GroupRepository
import com.qyl.accountgrabber.model.GroupStatus
import com.qyl.accountgrabber.model.LogLevel
import com.qyl.accountgrabber.model.PageGateway
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.RunMode
import com.qyl.accountgrabber.model.SchedulerSnapshot
import com.qyl.accountgrabber.model.SchedulerState
import com.qyl.accountgrabber.model.SystemTimeSource
import com.qyl.accountgrabber.model.TaskRecord
import com.qyl.accountgrabber.model.TaskRepository
import com.qyl.accountgrabber.model.TaskSnapshot
import com.qyl.accountgrabber.model.TaskState
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.model.WorkerCapabilities
import com.qyl.accountgrabber.worker.BackendPayload
import com.qyl.accountgrabber.worker.WorkerProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicLong

data class SchedulerOpResult(val ok: Boolean, val message: String = "")

/**
 * 调度器（计划书 4.1–4.8）：串联分组名额、槽位任务、退避、重试、暂停/继续/立即执行/停止/继续下一组。
 * 终态变更通过 [snapshot] StateFlow 暴露给 UI 与 HTTP 接口。
 */
class Scheduler(
    @Suppress("unused") private val context: Context,
    private val groupRepo: GroupRepository,
    private val accountRepo: AccountRepository,
    private val taskRepo: TaskRepository,
    private val configRepo: ConfigRepository,
    private val trace: TraceRecorder,
    private val connection: WorkerConnection,
    private val rulesProvider: () -> Rules,
    private val flowFactory: (PageGateway) -> ClaimFlow,
    private val time: TimeSource = SystemTimeSource,
    private val versionName: String = "",
    private val versionCode: Long = 0,
    private val gate: AutomationGate = AutomationGate(),
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _snapshot = MutableStateFlow(SchedulerSnapshot(serverTime = time.now()))
    val snapshot: StateFlow<SchedulerSnapshot> = _snapshot.asStateFlow()

    private val control = Mutex()
    private val groupGate = GroupGate()
    private val registry = TaskRegistry(taskRepo, time)
    private val backoff = BackoffPolicy()
    private val attemptSeq = AtomicLong(0)

    private var runScope: CoroutineScope? = null
    private val slotJobs = HashMap<Int, Job>()
    private var pausedRemainingMs: Map<Int, Long> = emptyMap()

    @Volatile private var config: AppConfig = AppConfig()
    @Volatile private var backend: String = "serial"
    @Volatile private var concurrency: Int = 1
    @Volatile private var mode: RunMode = RunMode.SERIAL
    @Volatile private var capabilities: WorkerCapabilities? = null

    fun currentCapabilities(): WorkerCapabilities? = capabilities

    // ---------------- 生命周期 ----------------

    /** 开始：校验 → 连接 Worker → 选隔离后端/并发 → 恢复或新建分组 → 建任务 → 运行 */
    suspend fun start(): SchedulerOpResult = control.withLock {
        val state = _snapshot.value.state
        if (state == SchedulerState.RUNNING || state == SchedulerState.PAUSED || state == SchedulerState.STAGNATED) {
            return SchedulerOpResult(false, "调度已在运行、暂停或停滞中")
        }
        if (gate.isOtherActive(com.qyl.accountgrabber.model.AutomationModes.DAILY)) {
            return SchedulerOpResult(false, "每日任务模式正在运行，请先停止每日任务再开始领取")
        }
        val cfg = configRepo.load()
        val errors = AppConfigValidator.validateForStart(cfg)
        if (errors.isNotEmpty()) return SchedulerOpResult(false, errors.joinToString("；"))
        config = cfg

        if (!connection.ensureConnected(6000)) return SchedulerOpResult(false, "无法连接 Web Worker 进程（:web）")
        val caps = try {
            pingWorker()
        } catch (e: Throwable) {
            return SchedulerOpResult(false, "Web Worker 未就绪：${e.message ?: e.javaClass.simpleName}")
        }
        val requested = when (cfg.isolationBackend) {
            com.qyl.accountgrabber.model.IsolationBackend.SERIAL -> "serial"
            com.qyl.accountgrabber.model.IsolationBackend.PROFILE -> "profile"
            com.qyl.accountgrabber.model.IsolationBackend.AUTO -> "auto"
        }
        backend = try {
            setBackend(requested)
        } catch (_: Throwable) {
            caps.backend
        }
        capabilities = caps.copy(backend = backend)
        val resolved = SlotManager.resolveBackend(cfg.isolationBackend, caps.profileSupported)
        if (resolved.second) {
            trace.log(LogLevel.WARN, "SCHEDULER", "WebView 不支持 MULTI_PROFILE（当前 ${caps.webViewVersion}），isolationBackend=profile 已回退为 serial")
        }
        concurrency = SlotManager.effectiveConcurrency(cfg, backend)
        mode = SlotManager.effectiveMode(cfg, backend)

        // 恢复当前组；没有则新建
        var group = groupRepo.activeGroup()
        if (group == null) {
            val pwd = cfg.defaultGroupPassword
            if (pwd.isBlank()) return SchedulerOpResult(false, "请先在设置中填写默认小组密码（新建分组需要）")
            val name = nextGroupName()
            val id = groupRepo.createGroup(name, pwd, cfg.groupSize)
            group = groupRepo.getGroup(id) ?: return SchedulerOpResult(false, "创建分组失败")
            trace.log(LogLevel.INFO, "SCHEDULER", "已创建分组「$name」（N=${cfg.groupSize}）", groupId = id)
        }
        if (group.status == GroupStatus.PAUSED) {
            groupRepo.setGroupStatus(group.id, GroupStatus.ACTIVE)
            group = groupRepo.getGroup(group.id) ?: group
        }
        if (!gate.tryAcquire(com.qyl.accountgrabber.model.AutomationModes.CLAIM)) {
            return SchedulerOpResult(false, "每日任务模式正在运行，请先停止每日任务再开始领取")
        }
        val modeCfg = cfg.copy(lastAutomationMode = com.qyl.accountgrabber.model.AutomationModes.CLAIM)
        config = modeCfg
        try {
            configRepo.save(modeCfg)
        } catch (_: Throwable) {
        }

        registry.restore()
        val now = time.now()
        registry.ensureSlots(mode, concurrency, cfg, now, backoff)

        val full = group.claimed >= group.sizeLimit
        _snapshot.value = SchedulerSnapshot(
            state = if (full) SchedulerState.STAGNATED else SchedulerState.RUNNING,
            mode = mode,
            isolationBackend = backend,
            effectiveConcurrency = concurrency,
            incognito = cfg.incognito,
            running = !full,
            stagnated = full,
            currentGroup = GroupProgress(group.id, group.name, group.claimed, group.sizeLimit),
            concurrency = concurrency,
            tasks = emptyList(),
            serverTime = now,
        )
        trace.log(LogLevel.INFO, "SCHEDULER", "调度启动：模式=${mode.name}（$concurrency 槽位），隔离后端=$backend，WebView=${caps.webViewVersion}")
        launchLoops()
        refreshSnapshot()
        SchedulerOpResult(true)
    }

    /** 暂停：取消槽位循环并记录剩余毫秒数，下一次继续按剩余时间恢复 */
    suspend fun pause(): SchedulerOpResult = control.withLock {
        if (_snapshot.value.state != SchedulerState.RUNNING) return SchedulerOpResult(false, "当前不在运行中")
        _snapshot.value = _snapshot.value.copy(state = SchedulerState.PAUSED, running = false)
        val scope = runScope
        runScope = null
        slotJobs.values.forEach { it.cancel() }
        slotJobs.clear()
        if (scope != null) withTimeoutOrNull(2000) { scope.coroutineContext[Job]?.join() }

        val now = time.now()
        val remaining = HashMap<Int, Long>()
        for (t in registry.all()) {
            val rem = ((t.nextRunAt ?: now) - now).coerceAtLeast(0)
            remaining[t.slotIndex] = rem
            registry.updateInMemory(t.slotIndex) { it.copy(state = TaskState.WAITING, nextRunAt = now + rem, updatedAt = now) }
            registry.persist(t.slotIndex)
        }
        pausedRemainingMs = remaining
        groupRepo.activeGroup()?.let { g -> if (g.status == GroupStatus.ACTIVE) groupRepo.setGroupStatus(g.id, GroupStatus.PAUSED) }
        trace.log(LogLevel.INFO, "SCHEDULER", "调度已暂停（保留各任务剩余时间）")
        refreshSnapshot()
        SchedulerOpResult(true)
    }

    /** 继续：按暂停时剩余时间恢复各任务 */
    suspend fun resume(): SchedulerOpResult = control.withLock {
        if (_snapshot.value.state != SchedulerState.PAUSED) return SchedulerOpResult(false, "当前不在暂停状态")
        if (!connection.ensureConnected(6000)) return SchedulerOpResult(false, "无法连接 Web Worker 进程（:web）")
        val cfg = configRepo.load()
        config = cfg
        // 暂停期间可能修改了并发/无痕开关：按新配置对齐槽位（保留已有 interval）
        val newConc = SlotManager.effectiveConcurrency(cfg, backend)
        concurrency = newConc
        mode = SlotManager.effectiveMode(cfg, backend)
        val now = time.now()
        val oldTasks = registry.all()
        if (oldTasks.size != newConc || oldTasks.any { it.mode != mode }) {
            registry.ensureSlots(mode, concurrency, cfg, now, backoff)
            // ensureSlots 补齐的新槽位按初始值；已有槽位保留原 nextRunAt
        }
        for (t in registry.all()) {
            val rem = pausedRemainingMs[t.slotIndex]
            val nextAt = if (rem != null) now + rem else (t.nextRunAt ?: now)
            registry.updateInMemory(t.slotIndex) { it.copy(state = TaskState.WAITING, nextRunAt = nextAt, mode = mode, updatedAt = now) }
            registry.persist(t.slotIndex)
        }
        pausedRemainingMs = emptyMap()
        groupRepo.activeGroup()?.let { g -> if (g.status == GroupStatus.PAUSED) groupRepo.setGroupStatus(g.id, GroupStatus.ACTIVE) }
        _snapshot.value = _snapshot.value.copy(state = SchedulerState.RUNNING, running = true, stagnated = false)
        trace.log(LogLevel.INFO, "SCHEDULER", "调度继续：模式=${mode.name}（$concurrency 槽位）")
        launchLoops()
        refreshSnapshot()
        SchedulerOpResult(true)
    }

    /** 立即执行一次：所有任务 nextRunAt = now 并唤醒调度 */
    suspend fun runImmediately(): SchedulerOpResult = control.withLock {
        val st = _snapshot.value.state
        if (st != SchedulerState.RUNNING && st != SchedulerState.PAUSED) return SchedulerOpResult(false, "当前不可立即执行（需运行中或暂停中）")
        val now = time.now()
        for (t in registry.all()) {
            registry.updateInMemory(t.slotIndex) { it.copy(nextRunAt = now, updatedAt = now) }
            registry.persist(t.slotIndex)
        }
        if (st == SchedulerState.PAUSED) pausedRemainingMs = pausedRemainingMs.mapValues { 0L }
        trace.log(LogLevel.INFO, "SCHEDULER", "已设置立即执行一次")
        refreshSnapshot()
        SchedulerOpResult(true)
    }

    /** 继续下一组：仅停滞状态可用；新建 ACTIVE 组（快照当前 N 与默认小组密码），任务 interval 重置为初始值、立即执行 */
    suspend fun continueNextGroup(): SchedulerOpResult = control.withLock {
        if (_snapshot.value.state != SchedulerState.STAGNATED) return SchedulerOpResult(false, "当前不在停滞状态，无需继续下一组")
        val cfg = configRepo.load()
        if (cfg.defaultGroupPassword.isBlank()) return SchedulerOpResult(false, "请先在设置中填写默认小组密码")
        if (!connection.ensureConnected(6000)) return SchedulerOpResult(false, "无法连接 Web Worker 进程（:web）")
        config = cfg
        val name = nextGroupName()
        val id = groupRepo.createGroup(name, cfg.defaultGroupPassword, cfg.groupSize)
        val newGroup = groupRepo.getGroup(id) ?: return SchedulerOpResult(false, "创建下一组失败")
        val now = time.now()
        for (t in registry.all()) {
            registry.updateInMemory(t.slotIndex) {
                it.copy(state = TaskState.WAITING, intervalSec = cfg.intervalInitSec, nextRunAt = now, lastResult = null, lastResultAt = null, lastStep = null, updatedAt = now)
            }
            registry.persist(t.slotIndex)
        }
        groupGate.reset()
        _snapshot.value = _snapshot.value.copy(
            state = SchedulerState.RUNNING, running = true, stagnated = false,
            currentGroup = GroupProgress(newGroup.id, newGroup.name, 0, newGroup.sizeLimit),
        )
        trace.log(LogLevel.INFO, "SCHEDULER", "继续下一组：${newGroup.name}（N=${newGroup.sizeLimit}）", groupId = newGroup.id)
        ensureLoops()
        refreshSnapshot()
        SchedulerOpResult(true)
    }

    /** 停止服务：取消协程 → 清理各槽位会话 → 结束 Worker 进程 → 关闭 HTTP 由调用方处理；数据保留 */
    suspend fun stop(): SchedulerOpResult = control.withLock {
        val st = _snapshot.value.state
        if (st == SchedulerState.IDLE || st == SchedulerState.STOPPED) return SchedulerOpResult(false, "当前未在运行")
        val scope = runScope
        runScope = null
        slotJobs.values.forEach { it.cancel() }
        slotJobs.clear()
        if (scope != null) withTimeoutOrNull(2000) { scope.coroutineContext[Job]?.join() }

        val now = time.now()
        val slots = registry.all().map { it.slotIndex }
        for (t in registry.all()) {
            registry.updateInMemory(t.slotIndex) { it.copy(state = TaskState.STOPPED, updatedAt = now) }
            registry.persist(t.slotIndex)
        }
        // 清空各槽位 Profile/存储并结束 Worker（计划书 4.8）
        for (s in slots) {
            try {
                RemotePageGateway(s, connection).clearSession()
            } catch (_: Throwable) {
            }
        }
        try {
            connection.call(WorkerProtocol.T_SHUTDOWN, 0, "{}", 4000)
        } catch (_: Throwable) {
        }
        connection.unbind()
        groupGate.reset()
        pausedRemainingMs = emptyMap()

        val g = groupRepo.activeGroup() ?: _snapshot.value.currentGroup?.let { cur -> groupRepo.getGroup(cur.id) }
        _snapshot.value = SchedulerSnapshot(
            state = SchedulerState.STOPPED,
            mode = mode,
            isolationBackend = backend,
            effectiveConcurrency = concurrency,
            incognito = config.incognito,
            running = false,
            stagnated = false,
            currentGroup = g?.let { GroupProgress(it.id, it.name, it.claimed, it.sizeLimit) },
            concurrency = concurrency,
            tasks = registry.all().filter { it.slotIndex < concurrency }.map { t -> toTaskSnapshot(t, now) },
            serverTime = now,
        )
        trace.log(LogLevel.INFO, "SCHEDULER", "服务已停止：槽位会话已清理，Worker 已结束；分组与数据保留")
        gate.release(com.qyl.accountgrabber.model.AutomationModes.CLAIM)
        SchedulerOpResult(true)
    }

    /** App/服务启动恢复：autoResumeOnLaunch 且有进行中分组时自动进入运行/停滞 */
    suspend fun restoreIfNeeded(): SchedulerOpResult {
        val cfg = try {
            configRepo.load()
        } catch (_: Throwable) {
            return SchedulerOpResult(false, "读取配置失败")
        }
        if (!cfg.autoResumeOnLaunch) return SchedulerOpResult(false, "未开启启动自动恢复")
        if (cfg.lastAutomationMode == com.qyl.accountgrabber.model.AutomationModes.DAILY) {
            return SchedulerOpResult(false, "上次自动化模式为每日任务，不自动恢复领取模式；请手动开始领取")
        }
        if (gate.isOtherActive(com.qyl.accountgrabber.model.AutomationModes.CLAIM)) {
            return SchedulerOpResult(false, "每日任务正在运行，不自动恢复领取")
        }
        val st = _snapshot.value.state
        if (st == SchedulerState.RUNNING || st == SchedulerState.PAUSED || st == SchedulerState.STAGNATED) {
            return SchedulerOpResult(false, "调度已处于活动状态")
        }
        val active = try {
            groupRepo.activeGroup()
        } catch (_: Throwable) {
            null
        } ?: return SchedulerOpResult(false, "没有进行中的分组")
        trace.log(LogLevel.INFO, "SCHEDULER", "启动恢复：发现进行中分组「${active.name}」（${active.claimed}/${active.sizeLimit}）")
        return start()
    }

    /** 刷新快照（UI 定时调用可选；槽位循环本身也会刷新） */
    suspend fun refresh() {
        try {
            refreshSnapshot()
        } catch (_: Throwable) {
        }
    }

    // ---------------- 槽位循环 ----------------

    private fun launchLoops() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        runScope = scope
        slotJobs.clear()
        for (slot in 0 until concurrency) {
            slotJobs[slot] = scope.launch { slotLoop(slot) }
        }
    }

    private fun ensureLoops() {
        val scope = runScope
        if (scope == null || slotJobs.isEmpty() || slotJobs.values.any { !it.isActive }) launchLoops()
    }

    private suspend fun slotLoop(slot: Int) {
        while (currentCoroutineContext().isActive) {
            try {
                val st = _snapshot.value.state
                if (st != SchedulerState.RUNNING) {
                    delay(300)
                    refreshSnapshot()
                    continue
                }
                val task = registry.get(slot) ?: break
                val now = time.now()
                val next = task.nextRunAt ?: now
                if (next > now) {
                    delay(minOf(next - now, 400).coerceAtLeast(50))
                    refreshSnapshot()
                    continue
                }
                executeAttempt(slot)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                try {
                    trace.log(LogLevel.ERROR, "SCHEDULER", "槽位 $slot 循环异常：${t.message ?: t.javaClass.simpleName}")
                } catch (_: Throwable) {
                }
                delay(1000)
            }
        }
    }

    private suspend fun executeAttempt(slot: Int) {
        val cfg = configRepo.load().also { config = it }
        val group = groupRepo.activeGroup() ?: return
        if (group.sizeLimit - group.claimed <= 0) {
            enterStagnated(group)
            return
        }
        if (!groupGate.tryReserve(group)) {
            // 名额被其他槽位占用，等待释放
            delay(300)
            return
        }
        val task = registry.get(slot)
        if (task == null) {
            groupGate.release(group.id)
            return
        }
        val now = time.now()
        val attemptId = "att-$now-s$slot-${attemptSeq.incrementAndGet()}"
        registry.updateInMemory(slot) { it.copy(state = TaskState.PREPARE, lastAttemptId = attemptId, lastStep = "PREPARE", updatedAt = now) }
        refreshSnapshot()
        val gateway = RemotePageGateway(slot, connection)
        try {
            val rules = rulesProvider()
            val flow = flowFactory(gateway)
            val ctx = ClaimContext(
                group = group,
                task = task,
                slot = slot,
                attemptId = attemptId,
                config = cfg,
                rules = rules,
                versionName = versionName,
                versionCode = versionCode,
                onState = { state, step ->
                    registry.updateInMemory(slot) { cur -> cur.copy(state = state, lastStep = step, updatedAt = time.now()) }
                },
            )
            val outcome = flow.run(ctx)
            // V1.09：统一定序——退出成功/失败先关闭页面（或按配置清会话），等待时间从清理完成时刻起算
            val settlement = AttemptSettlementPolicy.settle(
                outcome = outcome,
                cfg = cfg,
                taskIntervalSec = task.intervalSec,
                clearSession = { gateway.clearSession() },
                closePage = { gateway.closePage() },
                now = { time.now() },
                backoff = backoff,
            )
            val settledAt = settlement.settledAt
            val interval = settlement.intervalSec
            val nextAt = settlement.nextRunAt
            val successWaitText = if (interval <= 0) "成功后延迟 0 秒，立即进入下一轮新页面" else "等待 ${interval} 秒后重新打开网站检查分发"
            val successText = "$successWaitText（closedAt=$settledAt，nextRunAt=$nextAt）"
            if (settlement.success) {
                if (settlement.needSessionReset) {
                    // V1.012：改密成功已落库，退出登录清理失败只算清理告警；V1.013 等待按成功延迟（默认 0）
                    val (level, detail) = when {
                        settlement.sessionCleared ->
                            LogLevel.WARN to "退出登录清理失败，已清空槽位会话兜底=成功"
                        settlement.pageClosed ->
                            LogLevel.WARN to "退出登录清理失败，且清空槽位会话失败；已关闭槽位页面（保留 Profile/Cookie）"
                        else ->
                            LogLevel.ERROR to "退出登录清理失败，且清空槽位会话与关闭槽位页面均未确认（高风险告警）"
                    }
                    try {
                        trace.log(
                            level, "SCHEDULER",
                            "领取成功（改密成功已落库，账号保持成功）：$detail；$successText",
                            groupId = group.id, taskId = task.id, attemptId = attemptId, slot = slot,
                        )
                    } catch (_: Throwable) {
                    }
                } else {
                    val afterAction = if (cfg.clearSlotOnTaskEnd) {
                        "清理槽位会话=${if (settlement.sessionCleared) "成功" else "失败"}"
                    } else {
                        "关闭槽位页面（不刷新）=${if (settlement.pageClosed) "成功" else "未确认"}"
                    }
                    try {
                        trace.log(
                            LogLevel.INFO, "SCHEDULER",
                            "领取成功：退出登录后已$afterAction；$successText",
                            groupId = group.id, taskId = task.id, attemptId = attemptId, slot = slot,
                        )
                    } catch (_: Throwable) {
                    }
                }
                registry.updateInMemory(slot) {
                    it.copy(
                        state = TaskState.WAITING, intervalSec = interval, nextRunAt = nextAt,
                        lastResult = "success", lastResultAt = settledAt, lastStep = "SAVE_SUCCESS", updatedAt = settledAt,
                    )
                }
                registry.persist(slot)
                if (outcome.groupCompleted) enterStagnated(group)
            } else {
                val type = outcome.failureType ?: FailureType.UNKNOWN
                if (settlement.needSessionReset) {
                    try {
                        trace.log(
                            LogLevel.WARN, "SESSION",
                            "槽位 $slot 流程中途失败可能残留登录态：清理槽位会话=${if (settlement.sessionCleared) "成功" else "失败"}；closedAt=$settledAt，等待 ${interval} 秒后重新打开（nextRunAt=$nextAt）",
                            groupId = group.id, taskId = task.id, attemptId = attemptId, slot = slot,
                        )
                    } catch (_: Throwable) {
                    }
                } else if (settlement.isNoDistribution) {
                    try {
                        trace.log(
                            LogLevel.INFO, "SCHEDULER",
                            "未分发：已关闭槽位页面${if (settlement.pageClosed) "" else "（关闭指令未确认）"}；closedAt=$settledAt，等待 ${interval} 秒后重新打开网站检查分发（nextRunAt=$nextAt）",
                            groupId = group.id, taskId = task.id, attemptId = attemptId, slot = slot,
                        )
                    } catch (_: Throwable) {
                    }
                } else if (settlement.pageClosed) {
                    try {
                        trace.log(
                            LogLevel.INFO, "SCHEDULER",
                            "流程失败（$type）：已关闭槽位页面；closedAt=$settledAt，等待 ${interval} 秒后重新打开（nextRunAt=$nextAt）",
                            groupId = group.id, taskId = task.id, attemptId = attemptId, slot = slot,
                        )
                    } catch (_: Throwable) {
                    }
                } else {
                    try {
                        trace.log(
                            LogLevel.WARN, "SCHEDULER",
                            "流程失败后关闭槽位页面指令未确认；closedAt=$settledAt，等待 ${interval} 秒后重新打开（nextRunAt=$nextAt）",
                            groupId = group.id, taskId = task.id, attemptId = attemptId, slot = slot,
                        )
                    } catch (_: Throwable) {
                    }
                }
                registry.updateInMemory(slot) {
                    it.copy(
                        state = TaskState.WAITING, intervalSec = interval, nextRunAt = nextAt,
                        lastResult = FailureClassifier.resultLabel(outcome), lastResultAt = settledAt,
                        lastStep = outcome.failureStep, updatedAt = settledAt,
                    )
                }
                registry.persist(slot)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (w: WorkerCallException) {
            val endNow = time.now()
            val type = w.failureType
            val (interval, nextAt) = backoff.onFailure(task.intervalSec, type, cfg, endNow)
            registry.updateInMemory(slot) {
                it.copy(
                    state = TaskState.WAITING, intervalSec = interval, nextRunAt = nextAt,
                    lastResult = "failed", lastResultAt = endNow, lastStep = type.name, updatedAt = endNow,
                )
            }
            try {
                registry.persist(slot)
            } catch (_: Throwable) {
            }
            try {
                trace.log(LogLevel.ERROR, "WORKER", "槽位 $slot Worker 调用失败（$type）：${w.message}", groupId = group.id, taskId = task.id, attemptId = attemptId, slot = slot)
            } catch (_: Throwable) {
            }
            if (w.kind == WorkerCallException.Kind.DISCONNECTED) {
                try {
                    connection.ensureConnected(4000)
                } catch (_: Throwable) {
                }
            }
        } catch (t: Throwable) {
            val endNow = time.now()
            val type = (t as? ClassifiedFailure)?.failureType ?: FailureType.UNKNOWN
            val (interval, nextAt) = backoff.onFailure(task.intervalSec, type, cfg, endNow)
            registry.updateInMemory(slot) {
                it.copy(
                    state = TaskState.WAITING, intervalSec = interval, nextRunAt = nextAt,
                    lastResult = "failed", lastResultAt = endNow, lastStep = type.name, updatedAt = endNow,
                )
            }
            try {
                registry.persist(slot)
                trace.log(LogLevel.ERROR, "SCHEDULER", "槽位 $slot 尝试异常：${t.message ?: t.javaClass.simpleName}", groupId = group.id, taskId = task.id, attemptId = attemptId, slot = slot)
            } catch (_: Throwable) {
            }
        } finally {
            groupGate.release(group.id)
            try {
                refreshSnapshot()
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun enterStagnated(group: com.qyl.accountgrabber.model.GroupInfo) {
        if (_snapshot.value.state == SchedulerState.STAGNATED) return
        _snapshot.value = _snapshot.value.copy(state = SchedulerState.STAGNATED, stagnated = true, running = false)
        try {
            trace.log(LogLevel.WARN, "STAGNATED", "分组「${group.name}」已满一组（${group.sizeLimit}），等待继续下一组", groupId = group.id)
        } catch (_: Throwable) {
        }
    }

    // ---------------- 快照与辅助 ----------------

    private suspend fun refreshSnapshot() {
        val now = time.now()
        val state = _snapshot.value.state
        val active = try {
            // 分组刚满即转为 COMPLETED：回退读取快照所记分组的真实进度，避免停滞文案仍显示旧进度
            groupRepo.activeGroup() ?: _snapshot.value.currentGroup?.let { cur -> groupRepo.getGroup(cur.id) }
        } catch (_: Throwable) {
            null
        }
        val taskSnaps = registry.all().filter { it.slotIndex < concurrency }.map { toTaskSnapshot(it, now) }
        _snapshot.value = _snapshot.value.copy(
            state = state,
            mode = mode,
            isolationBackend = backend,
            effectiveConcurrency = concurrency,
            concurrency = concurrency,
            incognito = config.incognito,
            running = state == SchedulerState.RUNNING,
            stagnated = state == SchedulerState.STAGNATED,
            currentGroup = active?.let { GroupProgress(it.id, it.name, it.claimed, it.sizeLimit) } ?: _snapshot.value.currentGroup,
            tasks = taskSnaps,
            serverTime = now,
        )
    }

    private fun toTaskSnapshot(t: TaskRecord, now: Long): TaskSnapshot {
        val next = t.nextRunAt
        val countdown = if (next != null) ((next - now).coerceAtLeast(0) / 1000).toInt() else 0
        return TaskSnapshot(
            taskId = t.id,
            slot = t.slotIndex,
            state = t.state,
            intervalSec = t.intervalSec,
            nextRunAt = next,
            countdownSec = countdown,
            lastResult = t.lastResult,
        )
    }

    private suspend fun nextGroupName(): String {
        val count = try {
            groupRepo.listGroups().size
        } catch (_: Throwable) {
            0
        }
        return "分组 ${count + 1}"
    }

    private suspend fun pingWorker(): WorkerCapabilities {
        val resp = connection.call(WorkerProtocol.T_PING, 0, "{}", 6000)
        if (!resp.ok) throw IllegalStateException("ping 失败：${resp.error ?: ""}")
        return json.decodeFromString(WorkerCapabilities.serializer(), resp.data ?: "{}")
    }

    private suspend fun setBackend(requested: String): String {
        val resp = connection.call(WorkerProtocol.T_SET_BACKEND, 0, json.encodeToString(BackendPayload(requested)), 6000)
        if (!resp.ok) return capabilities?.backend ?: "serial"
        return resp.data?.trim('"') ?: "serial"
    }
}