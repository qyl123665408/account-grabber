package com.qyl.accountgrabber.scheduler

import com.qyl.accountgrabber.model.AppConfig
import com.qyl.accountgrabber.model.FailureType
import com.qyl.accountgrabber.model.GroupInfo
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
        assertEquals(210, c.intervalInitSec)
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
    fun backoff_success_resetsToInitInterval() {
        val b = BackoffPolicy()
        val now = 5000L
        val (interval, nextAt) = b.onSuccess(cfg, now)
        assertEquals(210, interval)
        assertEquals(now + 210_000L, nextAt)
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
    fun backoff_initial_respectsFirstRunImmediately() {
        val b = BackoffPolicy()
        assertEquals(210 to 5000L, b.initial(cfg, 5000L))
        assertEquals(210 to (5000L + 210_000L), b.initial(cfg.copy(firstRunImmediately = false), 5000L))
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