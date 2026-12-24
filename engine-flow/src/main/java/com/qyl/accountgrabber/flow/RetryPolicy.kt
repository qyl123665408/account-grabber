package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.TaskState
import kotlinx.coroutines.CancellationException

/** 失败分类（计划书 4.9）：步骤 → 失败类型；加载失败错误串 → 分类 */
object FailureClassifier {

    fun forStep(step: TaskState): FailureType = when (step) {
        TaskState.PREPARE -> FailureType.NETWORK_ERROR
        TaskState.AWAIT_DISTRIBUTION -> FailureType.NO_DISTRIBUTION
        TaskState.LOGIN -> FailureType.LOGIN_FAILED
        TaskState.OPEN_SETTINGS, TaskState.CHANGE_PASSWORD -> FailureType.CHANGE_PASSWORD_FAILED
        TaskState.LOGOUT -> FailureType.LOGOUT_FAILED
        else -> FailureType.UNKNOWN
    }

    fun fromLoadError(error: String?): FailureType {
        val e = error ?: ""
        return when {
            e.startsWith("NETWORK_ERROR") || e.contains("ERR_", ignoreCase = true) || e == "TIMEOUT" -> FailureType.NETWORK_ERROR
            else -> FailureType.NETWORK_ERROR
        }
    }

    /** 结果字符串（TaskRecord.lastResult / /status lastResult） */
    fun resultLabel(outcome: ClaimOutcome): String = when (outcome.result) {
        ClaimResult.SUCCESS -> "success"
        ClaimResult.NO_DISTRIBUTION -> "no_distribution"
        ClaimResult.FAILED -> "failed"
    }
}

/** 重试策略（计划书 4.4）：每步总尝试次数 = retryCount + 1；只重试 StepFailure，取消直接抛出 */
object RetryPolicy {

    suspend fun <T> run(
        retryCount: Int,
        onAttemptFailed: suspend (attempt: Int, total: Int, failure: StepFailure) -> Unit = { _, _, _ -> },
        /** 返回 false 表示该失败不原地重试，直接交给上层（如未分发：关闭页面后等待下一次冷却再打开） */
        shouldRetry: (StepFailure) -> Boolean = { true },
        block: suspend (attempt: Int) -> T,
    ): T {
        val total = retryCount.coerceAtLeast(0) + 1
        var last: StepFailure? = null
        for (attempt in 1..total) {
            try {
                return block(attempt)
            } catch (c: CancellationException) {
                throw c
            } catch (f: StepFailure) {
                last = f
                if (!shouldRetry(f)) throw f
                onAttemptFailed(attempt, total, f)
            } catch (t: Throwable) {
                val type = (t as? com.qyl.accountgrabber.model.ClassifiedFailure)?.failureType ?: FailureType.UNKNOWN
                val wrapped = StepFailure(null, type, t.message ?: t.javaClass.simpleName, t)
                last = wrapped
                if (!shouldRetry(wrapped)) throw wrapped
                onAttemptFailed(attempt, total, wrapped)
            }
        }
        throw last ?: StepFailure(null, FailureType.UNKNOWN, "retry exhausted")
    }
}