package com.newrearui.launcher.data

import com.newrearui.launcher.rear.GlassControlColors
import org.junit.Assert.*
import org.junit.Test

class GlassAccentMigrationTest {
    private val purple = 0xFFC26BFF.toInt()
    private val old = PanelConfig.DEFAULT.copy(theme = PanelTheme.GLASS, glassAccentVersion = 0,
        closeColor = purple, closeInfoColor = purple, mediaPlaybackColor = purple,
        mediaVolumeColor = 0xFF9F7AEA.toInt(), portalFrameColor = 0xFFB14CFF.toInt())

    @Test fun `an installed Glass preset upgrades its saved purple control defaults`() {
        val raw = """{"theme":"GLASS","closeColor":$purple,"closeInfoColor":$purple,"mediaPlaybackColor":$purple,"mediaVolumeColor":${0xFF9F7AEA.toInt()},"portalFrameColor":${0xFFB14CFF.toInt()}}"""
        val migrated = PanelConfig.decode(raw)
        assertEquals(GlassControlColors.ACTION, migrated.closeColor)
        assertEquals(GlassControlColors.INFO, migrated.closeInfoColor)
        assertEquals(GlassControlColors.DPI, migrated.mediaPlaybackColor)
        assertEquals(GlassControlColors.WIDTH, migrated.mediaVolumeColor)
        assertEquals(GlassControlColors.WIDTH, migrated.portalFrameColor)
        assertEquals(migrated, migrated.sanitized())
    }

    @Test fun `other themes and custom control colors are preserved`() {
        assertEquals(purple, old.copy(theme = PanelTheme.ORIGINAL).sanitized().closeColor)
        val custom = old.copy(closeColor = 0xFF123456.toInt(), mediaVolumeColor = 0xFF234567.toInt())
        val migrated = custom.sanitized()
        assertEquals(custom.closeColor, migrated.closeColor)
        assertEquals(custom.mediaVolumeColor, migrated.mediaVolumeColor)
    }
    @Test fun `after upgrading a user can still choose any custom color`() {
        val migrated = old.sanitized()
        assertEquals(1, migrated.glassAccentVersion)
        val chosen = migrated.copy(closeColor = purple, mediaVolumeColor = 0xFF9F7AEA.toInt())
        val saved = PanelConfig.decode(PanelConfig.encode(chosen))
        assertEquals(purple, saved.closeColor)
        assertEquals(chosen.mediaVolumeColor, saved.mediaVolumeColor)
    }

}
