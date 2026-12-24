package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.LogEntry
import com.qyl.accountgrabber.model.LogLevel
import com.qyl.accountgrabber.model.LogRepository
import com.qyl.accountgrabber.model.Masking
import com.qyl.accountgrabber.model.TaskState
import com.qyl.accountgrabber.model.TimeSource

/**
 * 日志与失败留证（计划书 5.3 / 4.9）：所有日志落 Room logs 表；失败时截图 + 页面文本落证据目录。
 * 日志消息按调用方约定脱敏（账号按需打码、绝不写明文密码）。
 */
class TraceRecorder(
    private val logRepo: LogRepository,
    private val evidence: EvidenceWriter,
    private val time: TimeSource,
) {
    suspend fun log(
        level: LogLevel,
        step: String,
        message: String,
        groupId: Long? = null,
        taskId: Long? = null,
        attemptId: String? = null,
        slot: Int? = null,
        screenshotPath: String? = null,
        pageTextPath: String? = null,
        detailJson: String? = null,
        dailyRunId: Long? = null,
    ): Long = logRepo.insert(
        LogEntry(
            time = time.now(),
            level = level,
            groupId = groupId,
            taskId = taskId,
            attemptId = attemptId,
            slotIndex = slot,
            step = step,
            message = message.take(1000),
            screenshotPath = screenshotPath,
            pageTextPath = pageTextPath,
            detailJson = detailJson,
            dailyRunId = dailyRunId,
        )
    )

    /** 失败证据：写入截图与页面文本，并插入一条带证据路径的 ERROR 日志，返回日志 id */
    suspend fun recordFailure(
        ctx: ClaimContext,
        step: TaskState,
        errorType: String,
        message: String,
        screenshotPng: ByteArray?,
        pageText: String?,
        detailJson: String? = null,
    ): Long {
        val ts = time.now()
        val files = try {
            evidence.save(ctx.attemptId, step.name, ts, screenshotPng, pageText)
        } catch (_: Throwable) {
            EvidenceFiles()
        }
        return logRepo.insert(
            LogEntry(
                time = ts,
                level = LogLevel.ERROR,
                groupId = ctx.group.id,
                taskId = ctx.task.id,
                attemptId = ctx.attemptId,
                slotIndex = ctx.slot,
                step = step.name,
                message = "[$errorType] ${message.take(800)}",
                screenshotPath = files.screenshotPath,
                pageTextPath = files.pageTextPath,
                detailJson = detailJson,
            )
        )
    }

    fun maskAccount(account: String?): String = Masking.maskUsername(account ?: "")
}