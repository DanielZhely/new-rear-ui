package com.newrearui.launcher.ui

import com.newrearui.launcher.data.BackdropKind
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelFont
import com.newrearui.launcher.data.PanelFontFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupRestoreTest {

    @Test fun `restores valid encoded PanelConfig JSON backup`() {
        val original = PanelConfig.DEFAULT.copy(
            rearTimeoutSeconds = 60,
            alwaysOn = true,
            weatherPlace = "Berlin",
            portalOnlySelected = true,
        )
        val raw = PanelConfig.encode(original)
        val result = parseSettingsBackupJson(raw) { false }
        assertTrue("Expected Ok, got $result", result is SettingsBackupResult.Ok)
        val restored = (result as SettingsBackupResult.Ok).config
        assertEquals(60, restored.rearTimeoutSeconds)
        assertEquals(true, restored.alwaysOn)
        assertEquals("Berlin", restored.weatherPlace)
        assertEquals(true, restored.portalOnlySelected)
    }

    @Test fun `rejects empty or unrelated JSON objects`() {
        assertTrue(parseSettingsBackupJson("") is SettingsBackupResult.Error)
        assertTrue(parseSettingsBackupJson("{}") is SettingsBackupResult.Error)
        assertTrue(parseSettingsBackupJson("""{"unrelated": 123}""") is SettingsBackupResult.Error)
        assertTrue(parseSettingsBackupJson("not json") is SettingsBackupResult.Error)
    }

    @Test fun `strips missing local font files across main fitness and widget frames`() {
        val missingFont = PanelFont(
            name = "Missing",
            files = listOf(PanelFontFile(weight = 400, path = "/does/not/exist.ttf")),
        )
        val presentFont = PanelFont(
            name = "Present",
            files = listOf(PanelFontFile(weight = 400, path = "/valid/font.ttf")),
        )
        val original = PanelConfig.DEFAULT.copy(
            backdropKind = BackdropKind.IMAGE,
            font = missingFont,
            fitnessMainScreenFont = missingFont,
            widgets = PanelConfig.DEFAULT.widgets.copy(
                font = presentFont,
                weather = PanelConfig.DEFAULT.widgets.weather.copy(
                    frame = PanelConfig.DEFAULT.widgets.weather.frame.copy(font = missingFont),
                ),
                fitness = PanelConfig.DEFAULT.widgets.fitness.copy(
                    frame = PanelConfig.DEFAULT.widgets.fitness.frame.copy(font = presentFont),
                ),
            ),
        )
        val raw = PanelConfig.encode(original)
        val result = parseSettingsBackupJson(raw) { it == "/valid/font.ttf" }
        val restored = (result as SettingsBackupResult.Ok).config
        assertEquals(BackdropKind.SHADER, restored.backdropKind)
        assertNull(restored.font)
        assertNull(restored.fitnessMainScreenFont)
        assertNotNull(restored.widgets.font)
        assertNull(restored.widgets.weather.frame.font)
        assertNotNull(restored.widgets.fitness.frame.font)
    }
}
