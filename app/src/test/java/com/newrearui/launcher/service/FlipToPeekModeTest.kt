package com.newrearui.launcher.service

import com.newrearui.launcher.service.FlipToPeekMode.Act
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlipToPeekModeTest {

    @Test fun `front 0 and rear higher after upright triggers AOD peek after settle`() {
        val m = FlipToPeekMode(settleMs = 250L)
        assertEquals(Act.NONE, m.readingFront(5f, nowMs = 0L, durationMs = 10_000L))
        assertEquals(Act.NONE, m.readingRear(5f, nowMs = 0L, durationMs = 10_000L))
        assertTrue(m.armed)

        // Flipped face-down: front=0, rear=5
        assertEquals(Act.NONE, m.readingFront(0f, nowMs = 1_000L, durationMs = 10_000L))
        assertEquals(1_250L, m.nextDueAt())
        assertEquals(Act.NONE, m.due(nowMs = 1_249L, durationMs = 10_000L))
        assertEquals(Act.PEEK_START, m.due(nowMs = 1_250L, durationMs = 10_000L))
        assertTrue(m.active)
        assertFalse(m.armed)
        assertEquals(11_250L, m.nextDueAt())
    }

    @Test fun `expires after configured duration and stays off until flipped back`() {
        val m = FlipToPeekMode(settleMs = 0L)
        m.readingFront(5f, 0L, 15_000L)
        m.readingRear(5f, 0L, 15_000L)

        assertEquals(Act.PEEK_START, m.readingFront(0f, 1_000L, 15_000L))
        assertEquals(16_000L, m.nextDueAt())
        assertEquals(Act.NONE, m.due(15_999L, 15_000L))
        assertEquals(Act.PEEK_SLEEP_TIMEOUT, m.due(16_000L, 15_000L))
        assertFalse(m.active)
        assertFalse(m.armed)

        // Still face-down: repeated readings must NOT re-trigger.
        assertEquals(Act.NONE, m.readingFront(0f, 20_000L, 15_000L))
        assertEquals(Act.NONE, m.readingRear(5f, 21_000L, 15_000L))
        assertFalse(m.active)

        // Flip back up -> re-arms, no sleep broadcast since already off.
        assertEquals(Act.NONE, m.readingFront(5f, 25_000L, 15_000L))
        assertTrue(m.armed)

        // Flip face-down again -> triggers fresh peek!
        assertEquals(Act.PEEK_START, m.readingFront(0f, 30_000L, 15_000L))
        assertTrue(m.active)
    }

    @Test fun `flipping back while peeking turns screen off immediately`() {
        val m = FlipToPeekMode(settleMs = 0L)
        m.readingFront(5f, 0L, 30_000L)
        m.readingRear(5f, 0L, 30_000L)

        assertEquals(Act.PEEK_START, m.readingFront(0f, 1_000L, 30_000L))
        assertTrue(m.active)

        // Picked back up after 3s (front prox goes > 0) -> immediate off & re-armed.
        assertEquals(Act.PEEK_SLEEP_FLIPPED_BACK, m.readingFront(5f, 4_000L, 30_000L))
        assertFalse(m.active)
        assertTrue(m.armed)
        assertEquals(-1L, m.nextDueAt())
    }

    @Test fun `covering rear sensor while peeking turns screen off immediately`() {
        val m = FlipToPeekMode(settleMs = 0L)
        m.readingFront(5f, 0L, 20_000L)
        m.readingRear(5f, 0L, 20_000L)

        assertEquals(Act.PEEK_START, m.readingFront(0f, 1_000L, 20_000L))
        assertEquals(Act.PEEK_SLEEP_FLIPPED_BACK, m.readingRear(0f, 3_000L, 20_000L))
        assertFalse(m.active)
        assertTrue(m.armed)
    }

    @Test fun `pocket (both sensors 0) and face-up (front 5, rear 0) never trigger`() {
        val m = FlipToPeekMode(settleMs = 0L)
        m.readingFront(5f, 0L, 10_000L)
        m.readingRear(5f, 0L, 10_000L)

        // Face-up on desk: rear=0, front=5
        assertEquals(Act.NONE, m.readingRear(0f, 1_000L, 10_000L))
        assertFalse(m.active)

        // Put into pocket: front=0, rear=0
        assertEquals(Act.NONE, m.readingFront(0f, 2_000L, 10_000L))
        assertFalse(m.active)
    }

    @Test fun `brief hand wave over front sensor shorter than settle does not trigger`() {
        val m = FlipToPeekMode(settleMs = 250L)
        m.readingFront(5f, 0L, 10_000L)
        m.readingRear(5f, 0L, 10_000L)

        assertEquals(Act.NONE, m.readingFront(0f, 1_000L, 10_000L))
        assertEquals(Act.NONE, m.readingFront(5f, 1_150L, 10_000L))
        assertEquals(-1L, m.nextDueAt())
        assertEquals(Act.NONE, m.due(1_300L, 10_000L))
        assertFalse(m.active)
    }

    @Test fun `already face-down when enabled does not fire until flipped back first`() {
        val m = FlipToPeekMode(settleMs = 0L)
        assertEquals(Act.NONE, m.readingFront(0f, 0L, 10_000L))
        assertEquals(Act.NONE, m.readingRear(5f, 10L, 10_000L))
        assertFalse(m.active)
        assertFalse(m.armed)

        assertEquals(Act.NONE, m.readingFront(5f, 1_000L, 10_000L))
        assertTrue(m.armed)
        assertEquals(Act.PEEK_START, m.readingFront(0f, 2_000L, 10_000L))
        assertTrue(m.active)
    }

    @Test fun `user unlock cancels auto-sleep timer without re-arming while face-down`() {
        val m = FlipToPeekMode(settleMs = 0L)
        m.readingFront(5f, 0L, 10_000L)
        m.readingRear(5f, 0L, 10_000L)
        assertEquals(Act.PEEK_START, m.readingFront(0f, 1_000L, 10_000L))

        m.onUserUnlocked()
        assertFalse(m.active)
        assertFalse(m.armed)
        assertEquals(-1L, m.nextDueAt())
        assertEquals(Act.NONE, m.due(15_000L, 10_000L))
    }
}
