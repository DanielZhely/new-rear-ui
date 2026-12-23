package com.newrearui.launcher.rear

import com.newrearui.launcher.Panel
import org.junit.Assert.*
import org.junit.Test

class AodBadgePlacementTest {
    @Test fun placementSurvivesSavingAndInvalidValuesFallBackToCameras() {
        for (style in listOf("cameras", "top", "bottom", "above_clock")) {
            val config = com.newrearui.launcher.data.PanelConfig(aodNoticePlacement = style)
            assertEquals(style, com.newrearui.launcher.data.PanelConfig.decode(com.newrearui.launcher.data.PanelConfig.encode(config)).aodNoticePlacement)
        }
        assertEquals("cameras", com.newrearui.launcher.data.PanelConfig(aodNoticePlacement = "unknown").sanitized().aodNoticePlacement)
        assertEquals("cameras", com.newrearui.launcher.data.PanelConfig(aodNoticePlacement = "side").sanitized().aodNoticePlacement)
    }
    @Test fun allSizesAndOffsetsKeepFullIconCellsApartAndInsideDisplay() {
        for (style in listOf("top", "bottom", "above_clock")) {
            for (size in 0..2) for (offset in listOf(-600f, 0f, 600f)) for (count in 0..8) for (clockTop in listOf(-100f, 0f, 120f, 350f, 600f)) {
                val cells = AodBadgePlacement.cells(style, count, 304f, clockTop, size, offset, offset)
                assertEquals(count, cells.size)
                cells.forEach { cell ->
                    assertTrue("$style left", cell.left >= 304f)
                    assertTrue("$style right", cell.right <= Panel.WIDTH)
                    assertTrue("$style top", cell.top >= 0f)
                    assertTrue("$style unlock", cell.bottom <= Panel.HEIGHT)
                }
                for (i in cells.indices) for (j in 0 until i) {
                    val b = cells[j]
                    assertFalse("$style $count cells $i/$j", cells[i].overlaps(b.left, b.top, b.right, b.bottom))
                }
            }
        }
    }
}
