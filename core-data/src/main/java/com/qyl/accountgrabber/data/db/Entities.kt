package com.qyl.accountgrabber.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 分组表（5.1） */
@Entity(tableName = "groups")
data class GroupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "group_password_cipher") val groupPasswordCipher: ByteArray,
    @ColumnInfo(name = "size_limit") val sizeLimit: Int,
    val status: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "completed_at") val completedAt: Long? = null,
)

/** 账号表（5.1） */
@Entity(
    tableName = "accounts",
    foreignKeys = [
        ForeignKey(
            entity = GroupEntity::class,
            parentColumns = ["id"],
            childColumns = ["group_id"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [
        Index("group_id", "status"),
        Index("username"),
        Index("attempt_id"),
    ],
)
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "group_id") val groupId: Long,
    val username: String,
    @ColumnInfo(name = "password_cipher") val passwordCipher: ByteArray? = null,
    @ColumnInfo(name = "init_password_cipher") val initPasswordCipher: ByteArray? = null,
    val status: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "source_task_id") val sourceTaskId: Long? = null,
    @ColumnInfo(name = "source_slot") val sourceSlot: Int? = null,
    @ColumnInfo(name = "attempt_id") val attemptId: String? = null,
    @ColumnInfo(name = "failure_step") val failureStep: String? = null,
    @ColumnInfo(name = "last_error") val lastError: String? = null,
    @ColumnInfo(name = "evidence_log_id") val evidenceLogId: Long? = null,
)

/** 任务表（5.1） */
@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mode: String,
    @ColumnInfo(name = "slot_index") val slotIndex: Int,
    val state: String,
    @ColumnInfo(name = "interval_sec") val intervalSec: Int,
    @ColumnInfo(name = "next_run_at") val nextRunAt: Long? = null,
    @ColumnInfo(name = "last_attempt_id") val lastAttemptId: String? = null,
    @ColumnInfo(name = "last_result") val lastResult: String? = null,
    @ColumnInfo(name = "last_result_at") val lastResultAt: Long? = null,
    @ColumnInfo(name = "last_step") val lastStep: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** 配置表（单行 id=1，5.1 / 8.2） */
@Entity(tableName = "configs")
data class ConfigEntity(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(name = "base_url") val baseUrl: String,
    @ColumnInfo(name = "success_delay_sec", defaultValue = "0") val successDelaySec: Int = 0,
    @ColumnInfo(name = "interval_init_sec") val intervalInitSec: Int,
    @ColumnInfo(name = "interval_step_sec") val intervalStepSec: Int,
    @ColumnInfo(name = "interval_min_sec") val intervalMinSec: Int,
    @ColumnInfo(name = "group_size") val groupSize: Int,
    val concurrency: Int,
    val incognito: Boolean,
    @ColumnInfo(name = "retry_count") val retryCount: Int,
    @ColumnInfo(name = "http_port") val httpPort: Int,
    @ColumnInfo(name = "http_bind_lan") val httpBindLan: Boolean,
    @ColumnInfo(name = "api_token_cipher") val apiTokenCipher: ByteArray?,
    @ColumnInfo(name = "ocr_mode") val ocrMode: String,
    @ColumnInfo(name = "page_load_timeout_ms") val pageLoadTimeoutMs: Long,
    @ColumnInfo(name = "wait_after_load_ms") val waitAfterLoadMs: Long,
    @ColumnInfo(name = "step_timeout_ms") val stepTimeoutMs: Long,
    @ColumnInfo(name = "settle_quiet_ms") val settleQuietMs: Long,
    @ColumnInfo(name = "keep_awake") val keepAwake: Boolean,
    @ColumnInfo(name = "auto_resume_on_launch") val autoResumeOnLaunch: Boolean,
    @ColumnInfo(name = "backoff_on_flow_failure") val backoffOnFlowFailure: Boolean,
    @ColumnInfo(name = "first_run_immediately") val firstRunImmediately: Boolean,
    @ColumnInfo(name = "keep_init_password") val keepInitPassword: Boolean,
    @ColumnInfo(name = "clear_slot_on_task_end") val clearSlotOnTaskEnd: Boolean,
    @ColumnInfo(name = "evidence_retention_days") val evidenceRetentionDays: Int,
    @ColumnInfo(name = "default_group_password_cipher") val defaultGroupPasswordCipher: ByteArray?,
    @ColumnInfo(name = "rules_file") val rulesFile: String,
    @ColumnInfo(name = "mock_enabled") val mockEnabled: Boolean,
    @ColumnInfo(name = "isolation_backend") val isolationBackend: String,
    @ColumnInfo(name = "claim_flow_mode", defaultValue = "'autoLoginPopup'") val claimFlowMode: String = "autoLoginPopup",
    @ColumnInfo(name = "claim_popup_timeout_ms", defaultValue = "20000") val claimPopupTimeoutMs: Long = 20000,
    @ColumnInfo(name = "claim_popup_close_timeout_ms", defaultValue = "5000") val claimPopupCloseTimeoutMs: Long = 5000,
    @ColumnInfo(name = "claim_popup_close_ocr_fallback", defaultValue = "1") val claimPopupCloseOcrFallback: Boolean = true,
    @ColumnInfo(name = "claim_allow_login_form_fallback", defaultValue = "0") val claimAllowLoginFormFallback: Boolean = false,
    @ColumnInfo(name = "claim_normalize_before_logout", defaultValue = "1") val claimNormalizeBeforeLogout: Boolean = true,
    @ColumnInfo(name = "claim_persist_popup_draft", defaultValue = "0") val claimPersistPopupDraft: Boolean = false,
    @ColumnInfo(name = "update_check_enabled") val updateCheckEnabled: Boolean,
    @ColumnInfo(name = "update_check_interval_hours") val updateCheckIntervalHours: Int,
    @ColumnInfo(name = "update_last_check_at") val updateLastCheckAt: Long? = null,
    @ColumnInfo(name = "update_skipped_version_code") val updateSkippedVersionCode: Int? = null,
    @ColumnInfo(name = "update_cdn_base_url") val updateCdnBaseUrl: String = "",
    @ColumnInfo(name = "update_manifest_url") val updateManifestUrl: String = "",
    @ColumnInfo(name = "daily_config_json", defaultValue = "''") val dailyConfigJson: String = "",
    @ColumnInfo(name = "last_automation_mode", defaultValue = "'claim'") val lastAutomationMode: String = "claim",
)

/** 日志表（5.1） */
@Entity(
    tableName = "logs",
    indices = [
        Index("time"),
        Index("group_id", "task_id"),
        Index("attempt_id"),
    ],
)
data class LogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val time: Long,
    val level: String,
    @ColumnInfo(name = "group_id") val groupId: Long? = null,
    @ColumnInfo(name = "task_id") val taskId: Long? = null,
    @ColumnInfo(name = "attempt_id") val attemptId: String? = null,
    @ColumnInfo(name = "slot_index") val slotIndex: Int? = null,
    val step: String,
    val message: String,
    @ColumnInfo(name = "screenshot_path") val screenshotPath: String? = null,
    @ColumnInfo(name = "page_text_path") val pageTextPath: String? = null,
    @ColumnInfo(name = "detail_json") val detailJson: String? = null,
    @ColumnInfo(name = "daily_run_id") val dailyRunId: Long? = null,
)

/** v1.1.0 每日任务批次（按设备本地日期唯一） */
@Entity(
    tableName = "daily_batches",
    indices = [Index(value = ["run_date"], unique = true)],
)
data class DailyBatchEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "run_date") val runDate: String,
    val status: String,
    val scope: String,
    @ColumnInfo(name = "group_ids_json") val groupIdsJson: String,
    @ColumnInfo(name = "targets_json") val targetsJson: String,
    @ColumnInfo(name = "config_snapshot_json") val configSnapshotJson: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long? = null,
)

/** v1.1.0 每日任务账号结果（不建到 accounts 的外键，账号删除后历史保留） */
@Entity(
    tableName = "daily_runs",
    indices = [
        Index(value = ["batch_id", "account_id"], unique = true),
        Index(value = ["account_id"]),
    ],
)
data class DailyRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "batch_id") val batchId: Long,
    @ColumnInfo(name = "account_id") val accountId: Long,
    val username: String,
    @ColumnInfo(name = "group_id") val groupId: Long,
    val status: String,
    @ColumnInfo(name = "shelf_count") val shelfCount: Int = 0,
    @ColumnInfo(name = "like_count") val likeCount: Int = 0,
    @ColumnInfo(name = "read_count") val readCount: Int = 0,
    @ColumnInfo(name = "sign_in_done") val signInDone: Boolean = false,
    @ColumnInfo(name = "claim_done") val claimDone: Boolean = false,
    @ColumnInfo(name = "cleanup_done") val cleanupDone: Boolean = false,
    @ColumnInfo(name = "logout_done") val logoutDone: Boolean = false,
    @ColumnInfo(name = "attempt_count") val attemptCount: Int = 0,
    @ColumnInfo(name = "last_step") val lastStep: String = "",
    @ColumnInfo(name = "last_error") val lastError: String? = null,
    @ColumnInfo(name = "source_slot") val sourceSlot: Int = 0,
    @ColumnInfo(name = "evidence_log_id") val evidenceLogId: Long? = null,
    @ColumnInfo(name = "started_at") val startedAt: Long? = null,
    @ColumnInfo(name = "finished_at") val finishedAt: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** 账号 + 分组名联查行 */
data class AccountRow(
    @Embedded val account: AccountEntity,
    @ColumnInfo(name = "group_name") val groupName: String?,
)