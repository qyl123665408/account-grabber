package com.qyl.accountgrabber.model

import kotlinx.serialization.Serializable

/** 自动化模式（每日任务与账号领取互斥，记录上次模式供启动恢复约束） */
object AutomationModes {
    const val CLAIM = "claim"
    const val DAILY = "daily"
}

@Serializable
enum class DailyScope { ALL, GROUPS }

@Serializable
enum class DailyBatchStatus { RUNNING, COMPLETED, STOPPED }

@Serializable
enum class DailyRunStatus { PENDING, RUNNING, SUCCESS, PARTIAL, FAILED }

/** 每日任务目标（默认与站点当前任务要求一致：收藏 3 / 点赞 3 / 阅读 3） */
@Serializable
data class DailyTargets(
    val shelf: Int = 3,
    val like: Int = 3,
    val read: Int = 3,
    val includeWatchTask: Boolean = false,
)

/** 每日任务配置（存 configs.daily_config_json，开始批次时快照） */
@Serializable
data class DailyConfig(
    val scope: DailyScope = DailyScope.ALL,
    val groupIds: List<Long> = emptyList(),
    val targets: DailyTargets = DailyTargets(),
    /** 1.0 固定 1 / false，保留字段供后续扩展 */
    val concurrency: Int = 1,
    val autoRun: Boolean = false,
) {
    /** 0=跳过该任务；1..10 正常；三项不能全为 0 */
    fun validationError(): String? {
        val t = targets
        if (t.shelf !in 0..10 || t.like !in 0..10 || t.read !in 0..10) return "收藏/点赞/阅读目标必须在 0–10 之间"
        if (t.shelf == 0 && t.like == 0 && t.read == 0) return "收藏/点赞/阅读目标不能全为 0"
        if (scope == DailyScope.GROUPS && groupIds.isEmpty()) return "指定分组范围时至少选择一个分组"
        return null
    }
}

data class DailyBatchInfo(
    val id: Long = 0,
    val runDate: String,
    val status: DailyBatchStatus = DailyBatchStatus.RUNNING,
    val scope: DailyScope = DailyScope.ALL,
    val groupIdsJson: String = "[]",
    val targetsJson: String = "{}",
    val configSnapshotJson: String = "{}",
    val createdAt: Long = 0,
    val startedAt: Long = 0,
    val finishedAt: Long? = null,
)

data class DailyRunInfo(
    val id: Long = 0,
    val batchId: Long,
    val accountId: Long,
    val username: String,
    val groupId: Long,
    val status: DailyRunStatus = DailyRunStatus.PENDING,
    val shelfCount: Int = 0,
    val likeCount: Int = 0,
    val readCount: Int = 0,
    val signInDone: Boolean = false,
    val claimDone: Boolean = false,
    val cleanupDone: Boolean = false,
    val logoutDone: Boolean = false,
    val attemptCount: Int = 0,
    val lastStep: String = "",
    val lastError: String? = null,
    val sourceSlot: Int = 0,
    val evidenceLogId: Long? = null,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

/** 每日调度对外状态（UI 展示） */
data class DailySnapshot(
    val running: Boolean = false,
    val batchId: Long? = null,
    val runDate: String = "",
    val status: DailyBatchStatus? = null,
    val currentAccountId: Long? = null,
    val currentUsername: String = "",
    val currentStep: String = "",
    val message: String = "",
    val runs: List<DailyRunInfo> = emptyList(),
    val targets: DailyTargets = DailyTargets(),
    val config: DailyConfig = DailyConfig(),
)

/** 每日任务单账号结果 */
data class DailyRunResult(
    val status: DailyRunStatus,
    val shelfCount: Int = 0,
    val likeCount: Int = 0,
    val readCount: Int = 0,
    val signInDone: Boolean = false,
    val claimDone: Boolean = false,
    val cleanupDone: Boolean = false,
    val logoutDone: Boolean = false,
    val lastStep: String = "",
    val lastError: String? = null,
    val evidenceLogId: Long? = null,
)