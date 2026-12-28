package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme
import com.newrearui.launcher.data.PortalGrid
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PortalAppNameColorTest {
    @Test fun changingAppNameInkLeavesButtonsAndDpiControlsIdentical() {
        val layout = PortalSheet.layout(PortalGrid.R3C3, 3, true, Panel.CUTOUT_RIGHT.toFloat())
        fun render(color: Int, scroll: Float): Bitmap {
            val bitmap = Bitmap.createBitmap(Panel.WIDTH, Panel.HEIGHT, Bitmap.Config.ARGB_8888)
            val painter = PortalSheetPainter(PanelTheme.ORIGINAL, PanelType.Face(Typeface.DEFAULT, false, false, 1f))
            painter.ink = Color.WHITE
            painter.appNameInk = color
            painter.draw(Canvas(bitmap), 1f, scroll, layout, 0f, listOf(null, null, null), listOf("First app", "Second app", "Third app"),
                guestOnTop = true, names = true, slider = PortalSheetPainter.SliderLook(0.5f, "300"),
                width = PortalSheetPainter.SliderLook(0.5f, "Full"))
            return bitmap
        }
        fun sameRegion(a: Bitmap, b: Bitmap, box: PortalSheet.Box, dy: Float) {
            for (y in (box.top + dy).toInt().coerceAtLeast(0) until (box.bottom + dy).toInt().coerceAtMost(Panel.HEIGHT)) {
                for (x in box.left.toInt().coerceAtLeast(0) until box.right.toInt().coerceAtMost(Panel.WIDTH)) {
                    assertEquals("control pixel $x $y", a.getPixel(x,y), b.getPixel(x,y))
                }
            }
        }
        val white = render(Color.WHITE, 0f)
        val red = render(Color.RED, 0f)
        assertFalse("app labels must change", white.sameAs(red))
        layout.buttons.forEach { sameRegion(white, red, it, 0f) }
        val whiteDpi = render(Color.WHITE, PortalSheet.STRIP)
        val redDpi = render(Color.RED, PortalSheet.STRIP)
        listOfNotNull(layout.slider?.value, layout.slider?.track, layout.width?.value, layout.width?.track, layout.toggle?.row)
            .plus(layout.rotations)
            .forEach { sameRegion(whiteDpi, redDpi, it, -PortalSheet.STRIP) }
    }

    @Test fun changingRotationOnlyMovesTheSelectionBetweenTheTwoButtons() {
        val layout = PortalSheet.layout(PortalGrid.R3C4, 0, true, Panel.CUTOUT_RIGHT.toFloat())
        val painter = PortalSheetPainter(PanelTheme.MIUIX, PanelType.Face(Typeface.DEFAULT, false, false, 1f))
        fun render(turns: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(Panel.WIDTH, Panel.HEIGHT, Bitmap.Config.ARGB_8888)
            painter.draw(Canvas(bitmap), 1f, PortalSheet.STRIP, layout, 0f, emptyList(), emptyList(),
                guestOnTop = true, slider = PortalSheetPainter.SliderLook(.5f, "300"),
                width = PortalSheetPainter.SliderLook(.5f, "Full"), rotation = turns)
            return bitmap
        }
        val zero = render(0)
        for (i in 1..3) {
            val rotated = render(i)
            val changed = mutableSetOf<Int>()
            for (y in 0 until Panel.HEIGHT) for (x in 0 until Panel.WIDTH) {
                if (zero.getPixel(x, y) != rotated.getPixel(x, y)) {
                    changed += layout.rotations.indexOfFirst { it.contains(x + .5f, y + PortalSheet.STRIP + .5f) }
                }
            }
            assertEquals(setOf(0, i), changed)
        }
    }

    @Test fun sharedFontColorOnlyOverridesTheAppNameSetting() {
        val config = PanelConfig(portalTextColor = Color.WHITE, fontColor = Color.RED)
        assertEquals(Color.RED, config.portalAppNameColor)
        assertEquals(Color.WHITE, config.portalTextColor)
        assertEquals(Color.WHITE, config.copy(fontColor = null).portalAppNameColor)
    }
}
