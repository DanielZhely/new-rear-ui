package com.newrearui.launcher.rear

import org.junit.Assert.*
import org.junit.Test

class IdleMotionTest {
    @Test fun preserveRestingPages() {
        assertFalse(IdleMotion.returnHome(false, true, false))
        assertFalse(IdleMotion.returnHome(false, false, true))
        assertTrue(IdleMotion.returnHome(false, false, false))
        assertTrue(IdleMotion.returnHome(true, false, true))
    }

    @Test fun keepTimeoutDeadline() {
        assertEquals(500L, IdleMotion.leadMs(5000L))
        assertEquals(200L, IdleMotion.leadMs(400L))
        assertEquals(0L, IdleMotion.leadMs(0L))
    }

    @Test fun bloomOnlyDuringUnlock() {
        assertEquals(-1f, IdleMotion.bloom(100, 0), 0f)
        assertEquals(0f, IdleMotion.bloom(100, 100), 0f)
        assertEquals(0.2f, IdleMotion.bloom(124, 100), 0f)
        assertTrue(IdleMotion.spread(IdleMotion.bloom(132, 100)) > 0f)
        assertEquals(0.5f, IdleMotion.bloom(256, 100), 0f)
        assertEquals(-1f, IdleMotion.bloom(476, 100), 0f)
    }

    @Test fun bloomStartsAtSliderAndFadesAsItGrows() {
        assertEquals(0f, IdleMotion.spread(-1f), 0f)
        assertEquals(0f, IdleMotion.spread(0f), 0f)
        assertEquals(1f, IdleMotion.opacity(0f), 0f)
        for (frame in 1..100) {
            val t = frame / 100f
            assertTrue(IdleMotion.spread(t) >= IdleMotion.spread(t - 0.01f))
            assertTrue(IdleMotion.opacity(t) <= IdleMotion.opacity(t - 0.01f))
        }
        assertEquals(0f, IdleMotion.opacity(1f), 0f)
    }

    @Test fun edgesLightenAndThickenBeforeExpansion() {
        assertEquals(0f, IdleMotion.light(0f), 0f)
        assertTrue(IdleMotion.light(0.05f) > 0f)
        assertEquals(0f, IdleMotion.density(0.05f), 0f)
        assertTrue(IdleMotion.density(0.2f) > 0.9f)
        assertEquals(0f, IdleMotion.spread(0.2f), 0f)
        assertTrue(IdleMotion.spread(0.3f) > 0f)
        assertEquals(0f, IdleMotion.light(0.8f), 0f)
        assertEquals(0f, IdleMotion.density(0.8f), 0f)
    }
}
