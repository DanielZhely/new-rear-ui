package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Test

class ControlCenterAutoStrobeTest {
    @Test fun `blocked brightness gives two slightly slower auto strobes`() {
        val start = 1_000L
        assertEquals(1f, ControlCenterPainter.autoStrobe(start + 180L, start), 1e-4f)
        assertEquals(0f, ControlCenterPainter.autoStrobe(start + 360L, start), 1e-4f)
        assertEquals(1f, ControlCenterPainter.autoStrobe(start + 540L, start), 1e-4f)
        assertEquals(0f, ControlCenterPainter.autoStrobe(start + 720L, start), 0f)
    }
}
