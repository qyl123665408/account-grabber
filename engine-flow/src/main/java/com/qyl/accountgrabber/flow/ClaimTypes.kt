package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.GroupInfo
import com.qyl.accountgrabber.model.Rules
import com.qyl.accountgrabber.model.TaskRecord
import com.qyl.accountgrabber.model.TaskState
import java.io.File

enum class ClaimResult { SUCCESS, FAILED, NO_DISTRIBUTION }

/** 一次领取尝试的上下文 */
data class ClaimContext(
    val group: GroupInfo,
    val task: TaskRecord,
    val slot: Int,
    val attemptId: String,
    val config: AppConfig,
    val rules: Rules,
    /** 失败卡片/证据里的 APK 版本，用于排除设备仍运行旧包（V1.09） */
    val versionName: String = "",
    val versionCode: Long = 0,
    /** 状态变化回调（任务状态/当前步骤） */
    val onState: (TaskState, String) -> Unit = { _, _ -> },
)

data class ClaimOutcome(
    val attemptId: String,
    val result: ClaimResult,
    val failureType: FailureType? = null,
    val failureStep: String? = null,
    val errorMessage: String? = null,
    val account: String? = null,
    val initPassword: String? = null,
    val groupCompleted: Boolean = false,
    val groupSuccessCount: Int = 0,
    /** 流程中途失败且可能残留登录态 → 调度层需要清理并重建该槽位会话 */
    val needSessionReset: Boolean = false,
)

/** 步骤级失败（携带失败步骤与分类），由 RetryPolicy 决定是否重试；step 为 null 表示未知阶段 */
class StepFailure(
    val step: TaskState?,
    val type: FailureType,
    message: String,
    override val cause: Throwable? = null,
) : Exception(message, cause)

/** 证据文件写入接口（core-data 的 EvidenceStore 适配；flow 不直接依赖 core-data） */
fun interface EvidenceWriter {
    fun save(attemptId: String, step: String, timestamp: Long, screenshotPng: ByteArray?, pageText: String?): EvidenceFiles
}

data class EvidenceFiles(val screenshotPath: String? = null, val pageTextPath: String? = null)

/** 读取 Worker 产出的截图文件（同 UID 共享 files/ipc 目录） */
fun readFileBytes(path: String?): ByteArray? {
    if (path.isNullOrBlank()) return null
    return try {
        val f = File(path)
        if (f.exists() && f.length() > 0) f.readBytes() else null
    } catch (_: Throwable) {
        null
    }
}