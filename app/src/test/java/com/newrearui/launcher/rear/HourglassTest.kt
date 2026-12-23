package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HourglassTest {

    @Test fun `the turn starts at rest, goes past half a turn, and ends on it`() {
        assertEquals(0f, Hourglass.turnAt(0f), 0f)
        var peak = 0f
        var t = 0f
        while (t < 2f) { peak = maxOf(peak, Hourglass.turnAt(t)); t += 0.005f }
        val past = Math.toDegrees((peak - Math.PI).toDouble())
        assertTrue("goes past by $past degrees", past > 10 && past < 25)
        assertEquals(Math.PI.toFloat(), Hourglass.turnAt(1.7f), 1e-4f)
        assertEquals(Math.PI.toFloat(), Hourglass.turnAt(Hourglass.LOOP), 1e-4f)
    }

    @Test fun `the sand starts once the full bulb is above the neck, while the glass still turns`() {
        val at = Math.toDegrees(Hourglass.turnAt(Hourglass.POUR_AT).toDouble())
        assertTrue("starts at $at degrees", at > 100 && at < 150)
    }

    @Test fun `the sand's lean is over before the loop is, and never past what it holds`() {
        var most = 0f
        var t = 0f
        while (t < Hourglass.LOOP) { most = maxOf(most, kotlin.math.abs(Hourglass.leanAt(t))); t += 0.01f }
        assertTrue(most > 0.2f && most <= Hourglass.REPOSE)
        assertEquals(0f, Hourglass.leanAt(Hourglass.LOOP), 1e-3f)
    }

    @Test fun `all of the sand runs through, none before it starts`() {
        assertEquals(0f, Hourglass.poured(-0.1f), 0f)
        assertEquals(1f, Hourglass.poured(1f), 1e-5f)
        assertTrue(Hourglass.poured(0.5f) > 0.45f && Hourglass.poured(0.5f) < 0.55f)
    }

    @Test fun `the end of a loop is the picture the next one starts on`() {
        val start = Hourglass.Sand().apply { settle(lower = true, 0f, Hourglass.FULL, 0f, Hourglass.HEAP, 0f) }
        val end = Hourglass.Sand().apply { settle(lower = false, Hourglass.turnAt(Hourglass.LOOP), Hourglass.FULL, 0f, Hourglass.HEAP, 0f) }
        for (x in listOf(-25f, -8f, 0f, 8f, 25f)) assertEquals(start.topAt(x), end.topAt(x), 0.05f)
        // And it is in the bottom bulb, with room over it.
        assertTrue(start.topAt(0f) > 0f && start.topAt(0f) < Hourglass.HH)
    }

    @Test fun `less sand lies lower`() {
        val sand = Hourglass.Sand()
        sand.settle(lower = true, 0f, 0.6f, 0f, 0f, 0f)
        val more = sand.topAt(0f)
        sand.settle(lower = true, 0f, 0.2f, 0f, 0f, 0f)
        assertTrue(sand.topAt(0f) > more)
    }
}
