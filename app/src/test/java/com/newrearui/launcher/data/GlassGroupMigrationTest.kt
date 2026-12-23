package com.newrearui.launcher.data

import org.junit.Assert.*
import org.junit.Test

class GlassGroupMigrationTest {
    @Test fun `an element from a disabled legacy group can be enabled independently`() {
        val migrated = PanelConfig.DEFAULT.copy(theme = PanelTheme.GLASS, glassOnPortal = false).sanitized()
        assertTrue(migrated.glassOnPortal)
        assertFalse(migrated.isGlassEnabledFor(GlassElementKey.PORTAL_SLIDER, migrated.glassOnPortal))
        val enabled = migrated.copy(glassElements = migrated.glassElements - GlassElementKey.PORTAL_SLIDER).sanitized()
        assertTrue(enabled.isGlassEnabledFor(GlassElementKey.PORTAL_SLIDER, enabled.glassOnPortal))
        assertFalse(enabled.isGlassEnabledFor(GlassElementKey.PORTAL_FRONT, enabled.glassOnPortal))
        assertTrue(enabled.isGlassEnabledFor(GlassElementKey.CLOCK, enabled.glassOnClock))
    }

    @Test fun `legacy migration keeps custom materials and is idempotent`() {
        val custom = GlassElementOverride(custom = true, style = GlassStyle(blur = 21f, refraction = 1.7f))
        val legacy = PanelConfig.DEFAULT.copy(glassOnClock = false, glassElements = mapOf(GlassElementKey.CLOCK to custom))
        val migrated = legacy.sanitized()
        assertEquals(custom.copy(enabled = false), migrated.glassElements[GlassElementKey.CLOCK])
        assertEquals(migrated, migrated.sanitized())
        assertTrue(legacy.glassElements.getValue(GlassElementKey.CLOCK).enabled)
    }
}
