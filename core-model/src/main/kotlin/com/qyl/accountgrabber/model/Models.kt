package com.qyl.accountgrabber.model

import kotlinx.serialization.Serializable

/** 分组（对外视图，密码已解密） */
@Serializable
data class GroupInfo(
    val id: Long = 0,
    val name: String = "",
    val groupPassword: String = "",
    val sizeLimit: Int = 10,
    val status: GroupStatus = GroupStatus.ACTIVE,
    val claimed: Int = 0,
    val createdAt: Long = 0,
    val completedAt: Long? = null,
)

/** 账号（对外视图，密码已解密） */
@Serializable
data class AccountInfo(
    val id: Long = 0,
    val groupId: Long = 0,
    val groupName: String = "",
    val username: String = "",
    val password: String? = null,
    val initPassword: String? = null,
    val status: AccountStatus = AccountStatus.SUCCESS,
    val createdAt: Long = 0,
    val sourceTaskId: Long? = null,
    val sourceSlot: Int? = null,
    val attemptId: String? = null,
    val failureStep: String? = null,
    val lastError: String? = null,
    val evidenceLogId: Long? = null,
)

/** 单任务记录（持久化行，cipher 字段在 core-data 映射） */
data class TaskRecord(
    val id: Long = 0,
    val mode: RunMode = RunMode.SERIAL,
    val slotIndex: Int = 0,
    val state: TaskState = TaskState.IDLE,
    val intervalSec: Int = 210,
    val nextRunAt: Long? = null,
    val lastAttemptId: String? = null,
    val lastResult: String? = null,
    val lastResultAt: Long? = null,
    val lastStep: String? = null,
    val updatedAt: Long = 0,
)

data class LogEntry(
    val id: Long = 0,
    val time: Long = 0,
    val level: LogLevel = LogLevel.INFO,
    val groupId: Long? = null,
    val taskId: Long? = null,
    val attemptId: String? = null,
    val slotIndex: Int? = null,
    val step: String = "",
    val message: String = "",
    val screenshotPath: String? = null,
    val pageTextPath: String? = null,
    val detailJson: String? = null,
    /** v1.1.0：每日任务日志关联到 daily_runs.id */
    val dailyRunId: Long? = null,
)

/** 当前运行中的调度快照（供 UI / HTTP /status 使用） */
@Serializable
data class SchedulerSnapshot(
    val state: SchedulerState = SchedulerState.IDLE,
    val mode: RunMode = RunMode.SERIAL,
    val isolationBackend: String = "serial",
    val effectiveConcurrency: Int = 1,
    val incognito: Boolean = false,
    val running: Boolean = false,
    val stagnated: Boolean = false,
    val currentGroup: GroupProgress? = null,
    val concurrency: Int = 1,
    val tasks: List<TaskSnapshot> = emptyList(),
    val serverTime: Long = 0,
)

@Serializable
data class GroupProgress(
    val id: Long = 0,
    val name: String = "",
    val claimed: Int = 0,
    val sizeLimit: Int = 0,
)

@Serializable
data class TaskSnapshot(
    val taskId: Long = 0,
    val slot: Int = 0,
    val state: TaskState = TaskState.IDLE,
    val intervalSec: Int = 210,
    val nextRunAt: Long? = null,
    val countdownSec: Int = 0,
    val lastResult: String? = null,
)

/** 应用版本信息（/health 与检查更新使用） */
data class AppVersionInfo(val versionName: String, val versionCode: Long)