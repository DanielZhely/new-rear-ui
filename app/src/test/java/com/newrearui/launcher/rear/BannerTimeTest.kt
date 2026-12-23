package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BannerTimeTest {
    private val hold = 5_000L

    @Test fun `comes in, holds for what was set, goes out`() {
        assertEquals(0f, BannerTime.shown(0L, hold), 0.001f)
        assertTrue(BannerTime.shown(130L, hold) in 0.5f..0.99f)
        assertEquals(1f, BannerTime.shown(BannerTime.IN_MS, hold), 0.001f)
        assertEquals(1f, BannerTime.shown(BannerTime.IN_MS + hold - 1, hold), 0.001f)
        assertTrue(BannerTime.shown(BannerTime.IN_MS + hold + 110, hold) in 0.5f..0.99f)
        assertFalse(BannerTime.over(BannerTime.totalMs(hold) - 1, hold))
        assertTrue(BannerTime.over(BannerTime.totalMs(hold), hold))
    }

    @Test fun `the setting is kept between three and twelve seconds`() {
        assertEquals(3_000L, BannerTime.holdMs(0))
        assertEquals(7_000L, BannerTime.holdMs(7))
        assertEquals(12_000L, BannerTime.holdMs(99))
    }

    @Test fun `held, it never sleeps past the frame it leaves on`() {
        assertEquals(100L, BannerTime.idle(BannerTime.IN_MS + 1_000, hold, 100L))
        assertEquals(30L, BannerTime.idle(BannerTime.IN_MS + hold - 30, hold, 100L))
        assertEquals(0L, BannerTime.idle(BannerTime.IN_MS + hold + 5, hold, 100L))
    }

    @Test fun `sent away while held, it goes out from fully in`() {
        val now = 100_000L
        val at = BannerTime.leavingAt(now, BannerTime.IN_MS + 2_000, hold)
        assertEquals(1f, BannerTime.shown(now - at, hold), 0.001f)
        assertTrue(BannerTime.over(now + BannerTime.OUT_MS - at, hold))
    }

    @Test fun `sent away part way in, it goes out from where it is`() {
        val now = 100_000L
        val was = BannerTime.shown(100L, hold)
        val at = BannerTime.leavingAt(now, 100L, hold)
        assertEquals(was, BannerTime.shown(now - at, hold), 0.03f)
    }

    @Test fun `already leaving, it is left to`() {
        val t = BannerTime.IN_MS + hold + 100
        assertEquals(50_000L - t, BannerTime.leavingAt(50_000L, t, hold))
    }

    @Test fun `one taking another's place turns over the wheel's time`() {
        assertEquals(0f, BannerTime.turn(0L), 0.001f)
        assertEquals(0.5f, BannerTime.turn(BannerTime.TURN_MS / 2), 0.001f)
        assertEquals(1f, BannerTime.turn(BannerTime.TURN_MS + 50), 0.001f)
    }
}
