package com.newrearui.launcher.ui.glass

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UiThemeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun reset() {
        ConfigStore(context).save(PanelConfig())
    }

    @Test
    fun `the settings UI stays glass regardless of the panel theme`() {
        val store = ConfigStore(context)
        store.save(PanelConfig(theme = PanelTheme.MATERIAL_YOU))
        assertTrue(UiTheme.isGlass(context))

        store.save(PanelConfig(theme = PanelTheme.GLASS))
        assertTrue(UiTheme.isGlass(context))
    }

    @Test
    fun `the panel glass state follows saved theme changes`() {
        val store = ConfigStore(context)
        store.save(PanelConfig(theme = PanelTheme.MATERIAL_YOU))
        assertFalse(UiTheme.panelIsGlass(context))

        store.save(PanelConfig(theme = PanelTheme.GLASS))
        assertTrue(UiTheme.panelIsGlass(context))

        store.save(PanelConfig(theme = PanelTheme.MATERIAL_YOU))
        assertFalse(UiTheme.panelIsGlass(context))
    }

    @Test
    fun `a legacy Classic config migrates to Glass`() {
        val legacyConfig = """{"theme":"ORIGINAL"}"""

        assertEquals(PanelTheme.GLASS, PanelConfig.decode(legacyConfig).theme)
    }
}
