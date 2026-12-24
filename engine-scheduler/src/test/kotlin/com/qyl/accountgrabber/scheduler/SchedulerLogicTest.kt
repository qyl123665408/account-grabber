package com.qyl.accountgrabber.scheduler

import com.qyl.accountgrabber.flow.ClaimOutcome
import com.qyl.accountgrabber.flow.ClaimResult
import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.GroupInfo
import kotlinx.coroutines.runBlocking
import com.qyl.accountgrabber.model.IsolationBackend
import com.qyl.accountgrabber.model.RunMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulerLogicTest {

    private val cfg = AppConfig() // 210 / 30 / 60

    @Test
    fun appConfig_defaults_matchSiteCooldownDesign() {
        val c = AppConfig()
        assertEquals("V1.013：成功后默认不等待", 0, c.successDelaySec)
        assertEquals("210/30/60 仅用于异常/未分发退避", 210, c.intervalInitSec)
        assertEquals(30, c.intervalStepSec)
        assertEquals(60, c.intervalMinSec)
        assertFalse("默认仅未分发才递减等待", c.backoffOnFlowFailure)
    }

    @Test
    fun backoff_noDistribution_decreasesToFloorThenStays() {
        val b = BackoffPolicy()
        var interval = cfg.intervalInitSec
        val expected = listOf(180, 150, 120, 90, 60, 60, 60)
        var now = 1000L
        for (e in expected) {
            val (next, nextAt) = b.onFailure(interval, FailureType.NO_DISTRIBUTION, cfg, now)
            assertEquals(e, next)
            assertEquals(now + e * 1000L, nextAt)
            interval = next
        }
    }

    @Test
    fun backoff_success_defaultsToZeroAndRunsImmediately() {
        val b = BackoffPolicy()
        val now = 5000L
        val (interval, nextAt) = b.onSuccess(cfg, now)
        assertEquals("成功后默认延迟 0 秒", 0, interval)
        assertEquals(now, nextAt)
    }

    @Test
    fun backoff_successDelayConfigurableAndIndependentFromFailureInit() {
        val b = BackoffPolicy()
        val now = 5000L
        val (interval, nextAt) = b.onSuccess(cfg.copy(successDelaySec = 30), now)
        assertEquals(30, interval)
        assertEquals(now + 30_000L, nextAt)
        // 自定义成功后延迟不改变异常/未分发退避的起点 210→180
        val (firstNoDist, _) = b.onFailure(30, FailureType.NO_DISTRIBUTION, cfg.copy(successDelaySec = 30), now)
        assertEquals(180, firstNoDist)
    }

    @Test
    fun backoff_afterSuccessFailureRestartsFromInitThenDecreases() {
        val b = BackoffPolicy()
        val now = 7000L
        val (successInterval, _) = b.onSuccess(cfg, now)
        assertEquals(0, successInterval)
        // 成功后 intervalSec=0，下一次未分发仍必须从 210→180 起步，不能算成 0 或直接 60
        val (first, firstAt) = b.onFailure(successInterval, FailureType.NO_DISTRIBUTION, cfg, now)
        assertEquals(180, first)
        assertEquals(now + 180_000L, firstAt)
        val (second, _) = b.onFailure(first, FailureType.NO_DISTRIBUTION, cfg, now)
        assertEquals(150, second)
        val (flowFailure, flowAt) = b.onFailure(0, FailureType.LOGIN_FAILED, cfg, now)
        assertEquals("默认其他失败不递减，回到异常退避初始值 210", 210, flowFailure)
        assertEquals(now + 210_000L, flowAt)
    }

    @Test
    fun backoff_flowFailure_decreasesOnlyWhenConfigured() {
        val b = BackoffPolicy()
        val on = b.onFailure(210, FailureType.LOGIN_FAILED, cfg.copy(backoffOnFlowFailure = true), 0L)
        assertEquals(180, on.first)
        val off = b.onFailure(210, FailureType.LOGIN_FAILED, cfg.copy(backoffOnFlowFailure = false), 0L)
        assertEquals(210, off.first)
    }

    @Test
    fun cooldownFailureStartsAfterPageCloseCompletionAndSuccessDelayIndependent() {
        // V1.013：成功后 0 秒立即下一轮；未分发 180→150→…→60 从关页完成时刻起算，不提前重开
        val b = BackoffPolicy()
        val closedAt = 123_456L
        val success = b.onSuccess(cfg, closedAt)
        assertEquals(0 to closedAt, success)
        var interval = 0
        val expected = listOf(180, 150, 120, 90, 60, 60)
        for (sec in expected) {
            val (next, nextAt) = b.onFailure(interval, FailureType.NO_DISTRIBUTION, cfg, closedAt)
            assertEquals(sec, next)
            assertEquals("等待应从关页完成时刻起算，而不是关闭前", closedAt + sec * 1000L, nextAt)
            interval = next
        }
    }

    @Test
    fun backoff_initial_respectsFirstRunImmediately() {
        val b = BackoffPolicy()
        assertEquals(210 to 5000L, b.initial(cfg, 5000L))
        assertEquals(210 to (5000L + 210_000L), b.initial(cfg.copy(firstRunImmediately = false), 5000L))
    }

    @Test
    fun settle_successClosesPageWithoutRefreshAndStartsWaitAfterClose() = runBlocking {
        var clock = 10_000L
        val events = mutableListOf<String>()
        val out = ClaimOutcome(attemptId = "a1", result = ClaimResult.SUCCESS)
        val s = AttemptSettlementPolicy.settle(
            outcome = out,
            cfg = cfg,
            taskIntervalSec = 210,
            clearSession = { events += "clear"; true },
            closePage = { events += "close"; clock += 3500; true },
            now = { clock },
        )
        assertEquals("成功退出后只关页，不刷新/不清会话", listOf("close"), events)
        assertTrue(s.success)
        assertEquals(13_500L, s.settledAt)
        assertEquals("V1.013：成功后默认延迟 0 秒", 0, s.intervalSec)
        assertEquals(13_500L, s.nextRunAt)
    }

    @Test
    fun settle_successWithLogoutCleanupFailureClearsSessionAndStillImmediateNextRun() = runBlocking {
        // V1.012：改密成功账号已落库，退出登录失败只作为清理告警；成功分支先清槽位会话兜底；V1.013 成功延迟默认 0
        var clock = 15_000L
        val events = mutableListOf<String>()
        val out = ClaimOutcome(attemptId = "a1b", result = ClaimResult.SUCCESS, needSessionReset = true)
        val s = AttemptSettlementPolicy.settle(
            outcome = out,
            cfg = cfg,
            taskIntervalSec = 210,
            clearSession = { events += "clear"; clock += 2000; true },
            closePage = { events += "close"; true },
            now = { clock },
        )
        assertEquals("退出清理失败应清槽位会话兜底，不再关页", listOf("clear"), events)
        assertTrue(s.success)
        assertTrue(s.needSessionReset)
        assertTrue(s.sessionCleared)
        assertFalse(s.pageClosed)
        assertEquals(17_000L, s.settledAt)
        assertEquals(0, s.intervalSec)
        assertEquals(17_000L, s.nextRunAt)
    }

    @Test
    fun settle_successWithLogoutCleanupFailureFallsBackToClosePageWhenClearFails() = runBlocking {
        var clock = 25_000L
        val events = mutableListOf<String>()
        val out = ClaimOutcome(attemptId = "a1c", result = ClaimResult.SUCCESS, needSessionReset = true)
        val s = AttemptSettlementPolicy.settle(
            outcome = out,
            cfg = cfg,
            taskIntervalSec = 210,
            clearSession = { events += "clear"; false },
            closePage = { events += "close"; clock += 500; true },
            now = { clock },
        )
        assertEquals("清会话失败时按原成功动作关闭页面兜底", listOf("clear", "close"), events)
        assertTrue(s.success)
        assertTrue(s.needSessionReset)
        assertFalse(s.sessionCleared)
        assertTrue(s.pageClosed)
        assertEquals(25_500L, s.settledAt)
        assertEquals(0, s.intervalSec)
        assertEquals(25_500L, s.nextRunAt)
    }

    @Test
    fun settle_successWithLogoutCleanupFailureAndBothFailuresStillKeepsSuccessImmediate() = runBlocking {
        var clock = 26_000L
        val events = mutableListOf<String>()
        val out = ClaimOutcome(attemptId = "a1d", result = ClaimResult.SUCCESS, needSessionReset = true)
        val s = AttemptSettlementPolicy.settle(
            outcome = out,
            cfg = cfg,
            taskIntervalSec = 210,
            clearSession = { events += "clear"; false },
            closePage = { events += "close"; false },
            now = { clock },
        )
        assertEquals(listOf("clear", "close"), events)
        assertTrue("即使清会话/关页均失败，账号仍是成功、成功延迟仍为 0 秒", s.success)
        assertTrue(s.needSessionReset)
        assertFalse(s.sessionCleared)
        assertFalse(s.pageClosed)
        assertEquals(0, s.intervalSec)
        assertEquals(26_000L, s.nextRunAt)
    }

    @Test
    fun settle_noDistributionClosesOnlyAndShortensCooldownFromCloseCompletion() = runBlocking {
        var clock = 20_000L
        val events = mutableListOf<String>()
        val out = ClaimOutcome(
            attemptId = "a2", result = ClaimResult.NO_DISTRIBUTION,
            failureType = FailureType.NO_DISTRIBUTION, failureStep = "AWAIT_DISTRIBUTION",
        )
        val s = AttemptSettlementPolicy.settle(
            outcome = out,
            cfg = cfg,
            taskIntervalSec = 210,
            clearSession = { events += "clear"; true },
            closePage = { events += "close"; clock += 1200; true },
            now = { clock },
        )
        assertEquals("未分发只关页，绝不清会话", listOf("close"), events)
        assertTrue(s.isNoDistribution)
        assertFalse(s.needSessionReset)
        assertTrue(s.pageClosed)
        assertEquals(21_200L, s.settledAt)
        assertEquals(180, s.intervalSec)
        assertEquals(21_200L + 180_000L, s.nextRunAt)
    }

    @Test
    fun settle_failureNeedingResetClearsSessionInsteadOfClosing() = runBlocking {
        var clock = 30_000L
        val events = mutableListOf<String>()
        val out = ClaimOutcome(
            attemptId = "a3", result = ClaimResult.FAILED,
            failureType = FailureType.LOGOUT_FAILED, failureStep = "LOGOUT", needSessionReset = true,
        )
        val s = AttemptSettlementPolicy.settle(
            outcome = out,
            cfg = cfg,
            taskIntervalSec = 210,
            clearSession = { events += "clear"; true },
            closePage = { events += "close"; true },
            now = { clock },
        )
        assertEquals(listOf("clear"), events)
        assertTrue(s.needSessionReset)
        assertTrue(s.sessionCleared)
        assertFalse(s.pageClosed)
        assertEquals(210, s.intervalSec)
        assertEquals(30_000L + 210_000L, s.nextRunAt)
    }

    @Test
    fun groupGate_parallel3_remaining1_onlyOneStarts() {
        val gate = GroupGate()
        val group = GroupInfo(id = 1, sizeLimit = 10, claimed = 9)
        assertTrue(gate.tryReserve(group))
        assertFalse(gate.tryReserve(group))
        assertFalse(gate.tryReserve(group))
        assertEquals(0, gate.available(group))
        // 该任务失败释放名额后其他任务才能占位
        gate.release(group.id)
        assertEquals(1, gate.available(group))
        assertTrue(gate.tryReserve(group))
    }

    @Test
    fun groupGate_fullGroup_neverReserves() {
        val gate = GroupGate()
        val group = GroupInfo(id = 2, sizeLimit = 5, claimed = 5)
        assertFalse(gate.tryReserve(group))
        assertEquals(0, gate.available(group))
    }

    @Test
    fun groupGate_releaseOtherGroup_doesNotAffectReservation() {
        val gate = GroupGate()
        val g1 = GroupInfo(id = 1, sizeLimit = 5, claimed = 4)
        val g2 = GroupInfo(id = 2, sizeLimit = 5, claimed = 0)
        assertTrue(gate.tryReserve(g1))
        gate.release(g2.id)
        assertEquals(1, gate.inFlight(g1.id))
        assertEquals(0, gate.available(g1))
    }

    @Test
    fun slotManager_forcesSerialWhenNoMultiProfileOrIncognitoOff() {
        val c = AppConfig(concurrency = 3, incognito = true)
        assertEquals(3, SlotManager.effectiveConcurrency(c, "profile"))
        assertEquals(RunMode.PARALLEL, SlotManager.effectiveMode(c, "profile"))
        // 旧 WebView / serial 后端 → 强制 1
        assertEquals(1, SlotManager.effectiveConcurrency(c, "serial"))
        assertEquals(RunMode.SERIAL, SlotManager.effectiveMode(c, "serial"))
        // 未开无痕 → 串行
        val noIncognito = c.copy(incognito = false)
        assertEquals(1, SlotManager.effectiveConcurrency(noIncognito, "profile"))
        assertEquals(RunMode.SERIAL, SlotManager.effectiveMode(noIncognito, "profile"))
        // 上限 6
        assertEquals(6, SlotManager.effectiveConcurrency(c.copy(concurrency = 99), "profile"))
    }

    @Test
    fun slotManager_resolveBackend_fallbackFlagOnlyForForcedProfile() {
        assertEquals("serial" to false, SlotManager.resolveBackend(IsolationBackend.SERIAL, true))
        assertEquals("profile" to false, SlotManager.resolveBackend(IsolationBackend.PROFILE, true))
        assertEquals("serial" to true, SlotManager.resolveBackend(IsolationBackend.PROFILE, false))
        assertEquals("profile" to false, SlotManager.resolveBackend(IsolationBackend.AUTO, true))
        assertEquals("serial" to false, SlotManager.resolveBackend(IsolationBackend.AUTO, false))
    }
}