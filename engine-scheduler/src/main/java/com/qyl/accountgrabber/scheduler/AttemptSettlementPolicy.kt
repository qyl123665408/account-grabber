package com.qyl.accountgrabber.scheduler

import com.qyl.accountgrabber.flow.ClaimOutcome
import com.qyl.accountgrabber.flow.ClaimResult
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.FailureType

/** 一次领取尝试结束后的页面清理/计时结果（V1.09：等待时间统一从清理完成时刻起算） */
internal data class AttemptSettlement(
    val success: Boolean,
    val isNoDistribution: Boolean,
    val needSessionReset: Boolean,
    val sessionCleared: Boolean,
    val pageClosed: Boolean,
    val settledAt: Long,
    val intervalSec: Int,
    val nextRunAt: Long,
)

internal object AttemptSettlementPolicy {
    /**
     * V1.09 关页/计时顺序（V1.013 成功延迟默认 0）：
     * - 成功：关闭页面（不刷新/不重开），或按配置清理槽位会话；从完成时刻按成功延迟进入下一轮（默认立即）；
     * - 未分发：只关闭页面（绝不清会话），从关页完成时刻按 180→150→…→60 递减；
     * - 其他失败：需要清会话则清会话，否则关闭页面；从完成时刻计算下一次。
     */
    suspend fun settle(
        outcome: ClaimOutcome,
        cfg: AppConfig,
        taskIntervalSec: Int,
        clearSession: suspend () -> Boolean,
        closePage: suspend () -> Boolean,
        now: () -> Long,
        backoff: BackoffPolicy = BackoffPolicy(),
    ): AttemptSettlement {
        if (outcome.result == ClaimResult.SUCCESS) {
            // V1.012：改密成功即账号成功。退出登录清理失败（needSessionReset）时先清槽位会话兜底；
            // 清会话失败才关闭页面（保留 Profile/Cookie）；V1.013 成功延迟默认 0，从清理/关页完成时刻起算。
            val needResetOnSuccess = outcome.needSessionReset
            val clearOnEnd = cfg.clearSlotOnTaskEnd || needResetOnSuccess
            val cleared = if (clearOnEnd) {
                try {
                    clearSession()
                } catch (_: Throwable) {
                    false
                }
            } else {
                false
            }
            val shouldClose = !clearOnEnd || (needResetOnSuccess && !cleared)
            val closed = if (shouldClose) {
                try {
                    closePage()
                } catch (_: Throwable) {
                    false
                }
            } else {
                false
            }
            val settledAt = now()
            val (interval, nextAt) = backoff.onSuccess(cfg, settledAt)
            return AttemptSettlement(
                success = true,
                isNoDistribution = false,
                needSessionReset = needResetOnSuccess,
                sessionCleared = cleared,
                pageClosed = closed,
                settledAt = settledAt,
                intervalSec = interval,
                nextRunAt = nextAt,
            )
        }
        val type = outcome.failureType ?: FailureType.UNKNOWN
        val isNoDistribution = outcome.result == ClaimResult.NO_DISTRIBUTION
        val needReset = outcome.needSessionReset && !isNoDistribution
        val cleared = if (needReset) {
            try {
                clearSession()
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }
        val closed = if (!needReset) {
            try {
                closePage()
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }
        val settledAt = now()
        val (interval, nextAt) = backoff.onFailure(taskIntervalSec, type, cfg, settledAt)
        return AttemptSettlement(
            success = false,
            isNoDistribution = isNoDistribution,
            needSessionReset = needReset,
            sessionCleared = cleared,
            pageClosed = closed,
            settledAt = settledAt,
            intervalSec = interval,
            nextRunAt = nextAt,
        )
    }
}