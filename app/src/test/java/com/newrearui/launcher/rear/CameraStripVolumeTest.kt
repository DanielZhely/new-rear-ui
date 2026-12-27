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
    fun badgeSlotShiftsLeftInsideCameraCutout() {
        val proMax = RearGeometry(widthPx = 976, heightPx = 596, cutoutPx = 296, cornerPx = 97, dpi = 450)
        val slot = CameraStripVolume.badgeSlot(proMax)
        val lockBtnCx = PortalSheet.lockCloseButton(proMax.cutoutUnits, proMax.fitY / proMax.fitX).centerX * proMax.fitX
        assertEquals(proMax.heightPx * 0.5f, slot.cy, 0.5f)
        assertTrue("Expected badge cx (${slot.cx}) shifted left of camera button ($lockBtnCx)", slot.cx < lockBtnCx - 15f)
        assertTrue("Expected badge cx inside camera space: ${slot.cx}", slot.cx > 180f && slot.cx < proMax.cutoutPx)
    }

    @Test
    fun easeTracksImmediatelyWhileDraggingAndSettlesWhenStepped() {
        val ease = CameraStripVolume.Ease()
        assertEquals(0.4f, ease.at(0.4f, 1000L), 0.0001f)
        assertTrue(ease.settled(1000L))
        // Immediate drag jumps 1:1 with zero easing lag
        assertEquals(0.75f, ease.at(0.75f, 1016L, immediate = true), 0.0001f)
        assertTrue(ease.settled(1016L))
        // Discrete target change eases smoothly
        assertEquals(0.75f, ease.at(0.25f, 1100L), 0.0001f)
        val mid = ease.at(0.25f, 1100L + CameraStripVolume.EASE_MS / 2)
        assertFalse(ease.settled(1100L + CameraStripVolume.EASE_MS / 2))
        assertTrue("Expected eased midpoint between 0.25 and 0.75, got $mid", mid in 0.26f..0.74f)
        assertEquals(0.25f, ease.at(0.25f, 1100L + CameraStripVolume.EASE_MS + 10L), 0.0001f)
        assertTrue(ease.settled(1100L + CameraStripVolume.EASE_MS + 10L))
    }
}
