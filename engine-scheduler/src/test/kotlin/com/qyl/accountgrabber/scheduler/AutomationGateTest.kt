package com.qyl.accountgrabber.scheduler

import com.qyl.accountgrabber.model.AutomationModes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationGateTest {
    @Test
    fun claimAndDailyAreMutuallyExclusive() {
        val gate = AutomationGate()
        assertTrue(gate.tryAcquire(AutomationModes.CLAIM))
        assertTrue(gate.isOtherActive(AutomationModes.DAILY))
        assertFalse(gate.tryAcquire(AutomationModes.DAILY))
        assertEquals(AutomationModes.CLAIM, gate.activeMode)
        gate.release(AutomationModes.DAILY) // 不能释放对方持有的模式
        assertEquals(AutomationModes.CLAIM, gate.activeMode)
        gate.release(AutomationModes.CLAIM)
        assertNull(gate.activeMode)
        assertTrue(gate.tryAcquire(AutomationModes.DAILY))
        assertTrue(gate.isOtherActive(AutomationModes.CLAIM))
        assertFalse(gate.tryAcquire(AutomationModes.CLAIM))
        gate.release(AutomationModes.DAILY)
        assertFalse(gate.isOtherActive(AutomationModes.CLAIM))
    }

    @Test
    fun sameModeReacquireIsAllowed() {
        val gate = AutomationGate()
        assertTrue(gate.tryAcquire(AutomationModes.DAILY))
        assertTrue(gate.tryAcquire(AutomationModes.DAILY))
        gate.release(AutomationModes.DAILY)
        assertNull(gate.activeMode)
    }
}