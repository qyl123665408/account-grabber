package com.qyl.accountgrabber.scheduler

import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.GroupInfo
import com.qyl.accountgrabber.model.IsolationBackend
import com.qyl.accountgrabber.model.RunMode
import com.qyl.accountgrabber.model.TaskRecord
import com.qyl.accountgrabber.model.TaskRepository
import com.qyl.accountgrabber.model.TaskState
import com.qyl.accountgrabber.model.TimeSource
import com.qyl.accountgrabber.model.AppConfig

/** 退避与轮询：V1.013 起成功延迟默认 0 秒；未分发/异常退避单独使用 210→180→…→60 序列 */
class BackoffPolicy {

    /**
     * 成功后下一轮延迟（默认 0 秒，立即进入下一轮新页面）。
     * 旧 intervalInitSec 仅用于异常/未分发退避，不再作为成功后的强制等待。
     */
    fun onSuccess(config: AppConfig, now: Long): Pair<Int, Long> {
        val delay = config.successDelaySec.coerceAtLeast(0)
        return delay to now + delay * 1000L
    }

    fun onFailure(currentIntervalSec: Int, type: FailureType, config: AppConfig, now: Long): Pair<Int, Long> {
        // 成功后 intervalSec 会变成成功延迟（默认 0）。异常/未分发退避必须从 intervalInitSec 重新起步，
        // 不能因为成功间隔为 0 就把首次未分发算成 0 秒或直接压到最低 60 秒。
        val base = if (currentIntervalSec < config.intervalMinSec) config.intervalInitSec else currentIntervalSec
        val decrease = type == FailureType.NO_DISTRIBUTION || config.backoffOnFlowFailure
        val next = if (decrease) {
            maxOf(config.intervalMinSec, base - config.intervalStepSec)
        } else {
            base
        }
        return next to now + next * 1000L
    }

    /** 初始间隔与首次执行时间（firstRunImmediately=true 时 nextRunAt=now） */
    fun initial(config: AppConfig, now: Long): Pair<Int, Long> {
        val interval = config.intervalInitSec
        val next = if (config.firstRunImmediately) now else now + interval * 1000L
        return interval to next
    }
}

/** 分组名额预留（计划书 4.6）：并行时先占位再执行，保证成功数不超 sizeLimit */
class GroupGate {
    private var reservedGroupId: Long = -1L
    private var reserved: Int = 0

    @Synchronized
    fun available(group: GroupInfo): Int {
        val used = if (reservedGroupId == group.id) reserved else 0
        return (group.sizeLimit - group.claimed - used).coerceAtLeast(0)
    }

    @Synchronized
    fun tryReserve(group: GroupInfo): Boolean {
        if (available(group) <= 0) return false
        if (reservedGroupId != group.id) {
            reservedGroupId = group.id
            reserved = 0
        }
        reserved += 1
        return true
    }

    @Synchronized
    fun release(groupId: Long) {
        if (reservedGroupId == groupId) reserved = (reserved - 1).coerceAtLeast(0)
    }

    @Synchronized
    fun reset() {
        reservedGroupId = -1L
        reserved = 0
    }

    @Synchronized
    fun inFlight(groupId: Long): Int = if (reservedGroupId == groupId) reserved else 0
}

/** 槽位与隔离后端决策（计划书 1.2 / 8.2）：不支持 MULTI_PROFILE 或未开无痕时强制串行并发 1 */
object SlotManager {
    const val MAX_CONCURRENCY = 6

    fun effectiveConcurrency(config: AppConfig, backend: String): Int {
        if (backend != "profile") return 1
        if (!config.incognito) return 1
        return config.concurrency.coerceIn(1, MAX_CONCURRENCY)
    }

    fun effectiveMode(config: AppConfig, backend: String): RunMode =
        if (effectiveConcurrency(config, backend) > 1) RunMode.PARALLEL else RunMode.SERIAL

    /** 请求 → 实际后端；profile 但环境不支持时回退 serial 并返回回退标记 */
    fun resolveBackend(requested: IsolationBackend, multiProfileSupported: Boolean): Pair<String, Boolean> {
        return when (requested) {
            IsolationBackend.SERIAL -> "serial" to false
            IsolationBackend.PROFILE -> if (multiProfileSupported) "profile" to false else "serial" to true
            IsolationBackend.AUTO -> if (multiProfileSupported) "profile" to false else "serial" to false
        }
    }
}

/** 任务表内存镜像 + 持久化（每个槽位一条 TaskRecord） */
class TaskRegistry(
    private val taskRepo: TaskRepository,
    private val time: TimeSource,
) {
    private val tasks = LinkedHashMap<Int, TaskRecord>()
    private val lock = Any()

    fun all(): List<TaskRecord> = synchronized(lock) { tasks.values.sortedBy { it.slotIndex } }

    fun get(slot: Int): TaskRecord? = synchronized(lock) { tasks[slot] }

    suspend fun restore() {
        val rows = taskRepo.listTasks()
        synchronized(lock) {
            tasks.clear()
            // 同槽位重复行只保留最后一条
            rows.forEach { tasks[it.slotIndex] = it }
        }
    }

    /**
     * 对齐槽位数量：已有槽位保留 interval/nextRunAt（暂停、重启恢复语义），缺失槽位按初始值创建。
     * 重建时整表重写（tasks 表是运行态镜像，不承载历史）。
     */
    suspend fun ensureSlots(mode: RunMode, count: Int, config: AppConfig, now: Long, backoff: BackoffPolicy) {
        val existing = all()
        val fresh = LinkedHashMap<Int, TaskRecord>()
        for (slot in 0 until count) {
            val old = existing.firstOrNull { it.slotIndex == slot }
            fresh[slot] = if (old != null) {
                // 升级 V1.013 时，旧版本“成功后固定等 210 秒”的 nextRunAt 不再沿用：按新的成功延迟（默认 0）立即接上。
                val successDelay = config.successDelaySec.coerceAtLeast(0)
                val oldNextRunAt = old.nextRunAt
                val staleSuccessWait = old.lastResult == "success" && oldNextRunAt != null &&
                    oldNextRunAt > now + successDelay * 1000L
                if (staleSuccessWait) {
                    old.copy(mode = mode, intervalSec = successDelay, nextRunAt = now + successDelay * 1000L)
                } else {
                    old.copy(mode = mode)
                }
            } else {
                val (interval, nextAt) = backoff.initial(config, now)
                TaskRecord(mode = mode, slotIndex = slot, state = TaskState.IDLE, intervalSec = interval, nextRunAt = nextAt, updatedAt = now)
            }
        }
        synchronized(lock) {
            tasks.clear()
            tasks.putAll(fresh)
        }
        taskRepo.deleteAllTasks()
        for (slot in fresh.keys.toList()) {
            val rec = fresh[slot]!!
            val newId = taskRepo.upsertTask(rec.copy(id = 0))
            synchronized(lock) { tasks[slot] = rec.copy(id = newId) }
        }
    }

    fun updateInMemory(slot: Int, transform: (TaskRecord) -> TaskRecord): TaskRecord? = synchronized(lock) {
        val cur = tasks[slot] ?: return null
        val next = transform(cur)
        tasks[slot] = next
        next
    }

    suspend fun persist(slot: Int) {
        val rec = synchronized(lock) { tasks[slot] } ?: return
        if (rec.id <= 0L) {
            val newId = taskRepo.upsertTask(rec.copy(id = 0))
            synchronized(lock) { tasks[slot] = rec.copy(id = newId) }
        } else {
            taskRepo.updateTask(rec)
        }
    }

    suspend fun setAllState(state: TaskState, now: Long) {
        for (t in all()) {
            updateInMemory(t.slotIndex) { it.copy(state = state, updatedAt = now) }
            persist(t.slotIndex)
        }
    }
}