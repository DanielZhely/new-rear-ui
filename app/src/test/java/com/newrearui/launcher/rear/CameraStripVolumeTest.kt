package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraStripVolumeTest {

    @Test
    fun barColorKeepsBrightAndColoredSamples() {
        val white = 0xFFFFFFFF.toInt()
        val blue = 0xFF2D7FF9.toInt()
        assertEquals(white, CameraStripVolume.barColor(white))
        assertEquals(blue, CameraStripVolume.barColor(blue))
    }

    @Test
    fun barColorFallsBackOnPureBlackAndLiftsDarkHue() {
        assertEquals(CameraStripVolume.DARK_FALLBACK_COLOR, CameraStripVolume.barColor(0xFF000000.toInt()))
        val darkBlue = 0xFF081430.toInt()
        val lifted = CameraStripVolume.barColor(darkBlue)
        assertTrue("Expected lifted dark blue to be clearly visible", CameraStripVolume.luminance(lifted) > 0.20f)
        // Blue channel should still dominate red/green to preserve hue.
        val r = (lifted shr 16) and 0xFF
        val g = (lifted shr 8) and 0xFF
        val b = lifted and 0xFF
        assertTrue("Expected blue channel to dominate ($r,$g,$b)", b > g && g > r)
    }

    @Test
    fun formatPercentClampsAndRounds() {
        assertEquals("0%", CameraStripVolume.formatPercent(-0.2f))
        assertEquals("0%", CameraStripVolume.formatPercent(0f))
        assertEquals("50%", CameraStripVolume.formatPercent(0.5f))
        assertEquals("100%", CameraStripVolume.formatPercent(1f))
        assertEquals("100%", CameraStripVolume.formatPercent(1.4f))
    }

    @Test
    fun dragStepMovesUpForUpwardDragAndClamps() {
        assertEquals(15, CameraStripVolume.dragStep(startStep = 7, maxStep = 15, downY = 400f, currentY = 0f))
        assertEquals(0, CameraStripVolume.dragStep(startStep = 7, maxStep = 15, downY = 100f, currentY = 500f))
        assertEquals(11, CameraStripVolume.dragStep(startStep = 7, maxStep = 15, downY = 300f, currentY = 210f))
    }

    @Test
    fun badgeSlotMatchesBetweenCamerasLockButton() {
        val proMax = RearGeometry(widthPx = 976, heightPx = 596, cutoutPx = 296, cornerPx = 97, dpi = 450)
        val slot = CameraStripVolume.badgeSlot(proMax)
        assertEquals(proMax.heightPx * 0.5f, slot.cy, 0.5f)
        assertTrue("Expected badge cx inside camera space near right edge: ${slot.cx}", slot.cx > 220f && slot.cx < proMax.cutoutPx)
    }

    @Test
    fun easeSeedsImmediatelyAndSettles() {
        val ease = CameraStripVolume.Ease()
        assertEquals(0.4f, ease.at(0.4f, 1000L), 0.0001f)
        assertTrue(ease.settled(1000L))
        // Target change starts easing at t=1000L
        assertEquals(0.4f, ease.at(0.8f, 1000L), 0.0001f)
        val mid = ease.at(0.8f, 1000L + CameraStripVolume.EASE_MS / 2)
        assertFalse(ease.settled(1000L + CameraStripVolume.EASE_MS / 2))
        assertTrue("Expected eased midpoint between 0.4 and 0.8, got $mid", mid in 0.41f..0.79f)
        assertEquals(0.8f, ease.at(0.8f, 1000L + CameraStripVolume.EASE_MS + 10L), 0.0001f)
        assertTrue(ease.settled(1000L + CameraStripVolume.EASE_MS + 10L))
    }
}
