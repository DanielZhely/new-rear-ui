package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrivalTest {

    @Test fun `nothing until FADE_FROM, then linear to all of it so Spring drives motion directly`() {
        assertEquals(0f, Arrival.of(0f), 0f)
        assertEquals(0f, Arrival.of(Arrival.FADE_FROM), 0f)
        val mid = Arrival.FADE_FROM + (1f - Arrival.FADE_FROM) * 0.5f
        assertEquals(0.5f, Arrival.of(mid), 1e-5f)
        assertEquals(1f, Arrival.of(1f), 0f)
        assertEquals(1f, Arrival.of(1.5f), 0f)
        assertEquals(0f, Arrival.of(-1f), 0f)
    }

    @Test fun `it rises the whole way, never back`() {
        val xs = (0..100).map { Arrival.of(it / 100f) }
        assertTrue(xs.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test fun `the offset is SLIDE of the remaining travel until they show, nothing once arrived`() {
        val full = 572f * Arrival.SLIDE * (1f - Arrival.FADE_FROM)
        val mid = Arrival.FADE_FROM + (1f - Arrival.FADE_FROM) * 0.5f
        assertEquals(full, Arrival.offset(0f, 572f), 1e-3f)
        assertEquals(full, Arrival.offset(Arrival.FADE_FROM, 572f), 1e-3f)
        assertEquals(full * 0.5f, Arrival.offset(mid, 572f), 1e-3f)
        assertEquals(0f, Arrival.offset(1f, 572f), 0f)
    }

    @Test fun `each piece grows from GROW_FROM of its size to all of it`() {
        val mid = Arrival.FADE_FROM + (1f - Arrival.FADE_FROM) * 0.5f
        assertEquals(Arrival.GROW_FROM, Arrival.scale(0.05f), 0f)
        assertEquals(1f, Arrival.scale(1f), 0f)
        assertEquals(Arrival.GROW_FROM + (1f - Arrival.GROW_FROM) * 0.5f, Arrival.scale(mid), 1e-5f)
    }
}
