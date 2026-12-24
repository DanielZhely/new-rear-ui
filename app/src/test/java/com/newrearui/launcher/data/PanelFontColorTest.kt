package com.newrearui.launcher.data

import org.junit.Assert.*
import org.junit.Test

class PanelFontColorTest {
    @Test fun arbitraryFontColorsSurviveSavingIncludingLegacyPaletteValues() {
        for (color in listOf(0xFFAABBCC.toInt(), 0xFF28FF85.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0x88556677.toInt())) {
            val loaded = PanelConfig.decode(PanelConfig.encode(PanelConfig(fontColor = color)))
            assertEquals(color, loaded.fontColor)
            assertEquals(color, loaded.infoClockTint)
            assertEquals(color, loaded.infoDateTint)
            assertEquals(color, loaded.infoBatteryTint)
            assertEquals(color, loaded.mediaTitleTint)
            assertEquals(color, loaded.notificationTint)
        }
    }

    @Test fun resettingSharedColorRestoresTheSavedIndividualOverrides() {
        val original = PanelConfig(infoClockColor = 0xFF123456.toInt(), infoDateColor = 0xFF654321.toInt())
        val colored = original.copy(fontColor = 0xFFAA0000.toInt())
        assertEquals(colored.fontColor, colored.infoClockTint)
        assertEquals(colored.fontColor, colored.infoDateTint)
        val reset = colored.copy(fontColor = null)
        assertEquals(original.infoClockTint, reset.infoClockTint)
        assertEquals(original.infoDateTint, reset.infoDateTint)
    }
}
