package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerPolicyTest {

    @Test fun `a different effective timeout is a change - battery cutoff or charger`() {
        assertTrue(SleepTimerPolicy.timeoutChanged(30_000L, 10_000L))
        assertTrue(SleepTimerPolicy.timeoutChanged(10_000L, 30_000L))
        assertTrue(SleepTimerPolicy.timeoutChanged(-1L, 10_000L))
        assertFalse(SleepTimerPolicy.timeoutChanged(10_000L, 10_000L))
    }

    @Test fun `an unarmed timer starts with the full effective timeout`() {
        assertEquals(10_000L, SleepTimerPolicy.remainingMs(0L, 50_000L, 10_000L))
        assertEquals(30_000L, SleepTimerPolicy.remainingMs(-1L, 50_000L, 30_000L))
    }

    @Test fun `a timer whose timeout grew keeps the time already served`() {
        // armed for 10 s at t=1 s, timeout becomes 30 s at t=5 s: 26 s left, not 30
        assertEquals(26_000L, SleepTimerPolicy.remainingMs(1_000L, 5_000L, 30_000L))
    }

    @Test fun `a timer whose timeout shrank is due at once if it already outlived it`() {
        // armed for 30 s at t=1 s, timeout becomes 10 s at t=21 s
        assertEquals(0L, SleepTimerPolicy.remainingMs(1_000L, 21_000L, 10_000L))
        // or has the rest of the shorter timeout if not yet
        assertEquals(5_000L, SleepTimerPolicy.remainingMs(1_000L, 6_000L, 10_000L))
    }

    @Test fun `never means never and a due timer has nothing left`() {
        assertEquals(0L, SleepTimerPolicy.remainingMs(1_000L, 5_000L, -1L))
        assertEquals(0L, SleepTimerPolicy.remainingMs(1_000L, 11_000L, 10_000L))
        assertEquals(0L, SleepTimerPolicy.remainingMs(1_000L, 16_000L, 10_000L))
    }
}
