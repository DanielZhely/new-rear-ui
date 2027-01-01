package com.newrearui.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassThemeTest {

    @Test
    fun `glass hyperos control center option is off by default and survives serialization`() {
        assertFalse(PanelConfig.DEFAULT.glassHyperOsControlCenter)
        val saved = PanelConfig.decode(PanelConfig.encode(PanelConfig.DEFAULT.copy(glassHyperOsControlCenter = true)))
        assertTrue(saved.glassHyperOsControlCenter)
    }

    @Test
    fun `a stored hyperos theme migrates to glass and keeps its hyperos control center`() {
        val migrated = PanelConfig.decode("""{"theme":"MIUIX","title":"Mine"}""")
        assertEquals(PanelTheme.GLASS, migrated.theme)
        assertTrue(migrated.glassHyperOsControlCenter)
        assertEquals("Mine", migrated.title)
    }

    @Test
    fun `an explicit hyperos control center choice is kept when migrating`() {
        val migrated = PanelConfig.decode("""{"theme":"MIUIX","glassHyperOsControlCenter":false}""")
        assertEquals(PanelTheme.GLASS, migrated.theme)
        assertFalse(migrated.glassHyperOsControlCenter)
    }
}
