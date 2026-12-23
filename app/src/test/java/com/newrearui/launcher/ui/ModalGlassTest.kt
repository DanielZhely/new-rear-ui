package com.newrearui.launcher.ui

import android.app.Activity
import android.app.AlertDialog
import android.view.ViewGroup
import android.widget.TextView
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme
import com.newrearui.launcher.ui.glass.GlassSheet
import com.newrearui.launcher.ui.glass.GlassSheetDrawable
import com.newrearui.launcher.ui.glass.Ink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModalGlassTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    @After fun reset() { ConfigStore(activity).save(PanelConfig()) }

    private fun panel(dialog: AlertDialog): android.view.View {
        val content = dialog.window!!.decorView.findViewById<ViewGroup>(android.R.id.content)
        return content.getChildAt(0)
    }

    @Test fun `under GLASS the dialog's panel is a glass sheet`() {
        ConfigStore(activity).save(PanelConfig(theme = PanelTheme.GLASS))
        val dialog = Modal.show(Modal.builder(activity).setTitle("t").setMessage("m"))
        val bg = panel(dialog).background
        // Frosted over the activity behind it, or the wallpaper glass where there is none.
        assertTrue(bg is com.newrearui.launcher.ui.glass.FrostDrawable || bg is GlassSheetDrawable)
    }

    @Test fun `under GLASS the confirm keeps its colour after the sheet is painted`() {
        ConfigStore(activity).save(PanelConfig(theme = PanelTheme.GLASS))
        val dialog = Modal.show(
            Modal.builder(activity).setTitle("t").setMessage("m")
                .setPositiveButton("Sign out", null).setNegativeButton("Keep", null),
            danger = true,
        )
        val panel = panel(dialog)
        GlassSheet.paint(dialog, panel, lum = 0.2f, danger = true)
        assertEquals(Panel.Palette.CRIT, dialog.getButton(AlertDialog.BUTTON_POSITIVE).currentTextColor)
        assertEquals(Ink.secondary(0.2f), dialog.getButton(AlertDialog.BUTTON_NEGATIVE).currentTextColor)
        assertEquals(Ink.primary(0.2f), dialog.findViewById<TextView>(android.R.id.message)!!.currentTextColor)
    }
}
