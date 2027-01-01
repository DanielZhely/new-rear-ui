package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockNotifAvoidanceTest {

    private val safe = ClockNotifAvoidance.Box(left = 310f, top = 16f, right = 890f, bottom = 556f)

    @Test
    fun noOverlapReturnsIdentity() {
        val cornerClock = ClockNotifAvoidance.Box(320f, 30f, 520f, 200f)
        val bottomNotifs = ClockNotifAvoidance.Box(420f, 440f, 780f, 540f)
        val t = ClockNotifAvoidance.resolve(cornerClock, bottomNotifs, safe)
        assertTrue(t.isIdentity)
        assertEquals(1f, t.scale, 0.0001f)
    }

    @Test
    fun movesWithoutContractingWhenSpaceExists() {
        // 180px-tall clock overlapping top notifications (y=16..140); plenty of space below (y=140..556 = 416px).
        val clock = ClockNotifAvoidance.Box(420f, 90f, 780f, 270f)
        val topNotifs = ClockNotifAvoidance.Box(380f, 20f, 820f, 140f)
        val t = ClockNotifAvoidance.resolve(clock, topNotifs, safe)
        assertEquals("Should move without shrinking when space exists", 1f, t.scale, 0.0001f)
        assertEquals(0f, t.dx, 0.01f)
        assertEquals(50f, t.dy, 0.5f)
        val moved = ClockNotifAvoidance.Box(clock.left + t.dx, clock.top + t.dy, clock.right + t.dx, clock.bottom + t.dy)
        assertFalse(moved.intersects(topNotifs))
    }

    @Test
    fun contractsAndMovesWhenClockIsTooTallToFit() {
        // 420px-tall Dual/Vertical clock overlapping large bottom notifications (y=370..556 -> 354px remaining above).
        val tallClock = ClockNotifAvoidance.Box(360f, 70f, 840f, 490f)
        val bigBottomNotifs = ClockNotifAvoidance.Box(320f, 370f, 880f, 556f)
        val t = ClockNotifAvoidance.resolve(tallClock, bigBottomNotifs, safe)
        assertTrue("Expected contraction (< 1f), got ${t.scale}", t.scale < 0.90f)
        val halfH = tallClock.height * 0.5f * t.scale
        val newBottom = tallClock.centerY + t.dy + halfH
        assertTrue("Expected contracted clock bottom ($newBottom) <= notif top (${bigBottomNotifs.top})", newBottom <= bigBottomNotifs.top + 0.5f)
    }

    @Test
    fun aroundCamerasMovesRightWithoutContractingWhenWideSpaceFits() {
        // Narrow clock sitting near camera edge, overlapping camera badges (x=0..380).
        val clock = ClockNotifAvoidance.Box(320f, 180f, 620f, 380f)
        val camNotifs = ClockNotifAvoidance.Box(0f, 0f, 380f, 572f)
        val t = ClockNotifAvoidance.resolve(clock, camNotifs, safe)
        assertEquals(1f, t.scale, 0.0001f)
        assertEquals(60f, t.dx, 0.5f)
        assertEquals(0f, t.dy, 0.01f)
    }

    @Test
    fun halfPixelNarrowCandidateDoesNotThrow() {
        val area = ClockNotifAvoidance.Box(0f, 0f, 1000f, 1000f)
        val notif = ClockNotifAvoidance.Box(0f, 0f, 400f, 1000f)
        val clock = ClockNotifAvoidance.Box(350f, 200f, 950.4f, 300f)
        val t = ClockNotifAvoidance.resolve(clock, notif, area)
        assertEquals(1f, t.scale, 0.0001f)
        assertEquals(50f, t.dx, 0.05f)
    }

    @Test
    fun aroundCamerasContractsWhenWideClockCannotFitToRight() {
        // Wide 560px clock overlapping camera badges (x=0..390 -> only 500px left to x=890).
        val wideClock = ClockNotifAvoidance.Box(315f, 150f, 875f, 410f)
        val camNotifs = ClockNotifAvoidance.Box(0f, 0f, 390f, 572f)
        val t = ClockNotifAvoidance.resolve(wideClock, camNotifs, safe)
        assertTrue("Expected contraction (< 1f), got ${t.scale}", t.scale < 0.95f)
        val halfW = wideClock.width * 0.5f * t.scale
        val newLeft = wideClock.centerX + t.dx - halfW
        assertTrue("Expected contracted left ($newLeft) >= notif right (${camNotifs.right})", newLeft >= camNotifs.right - 0.5f)
    }
}
