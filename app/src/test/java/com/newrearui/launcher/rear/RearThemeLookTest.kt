package com.newrearui.launcher.rear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.data.ArtConfig
import com.newrearui.launcher.data.BackdropKind
import com.newrearui.launcher.data.BendsConfig
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RearThemeLookTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `a wallpaper file replaced in place gets a new seed cache stamp`() {
        val file = java.io.File.createTempFile("wallpaper", ".png")
        try {
            file.writeBytes(ByteArray(16))
            val before = RearThemeLook.fileStamp(file.absolutePath)
            file.writeBytes(ByteArray(32))
            file.setLastModified(file.lastModified() + 2000L)
            val after = RearThemeLook.fileStamp(file.absolutePath)
            org.junit.Assert.assertNotEquals(before, after)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `changing Material You colors keeps the selected image wallpaper`() {
        val backdrop = ArtConfig(imagePath = "wallpaper.jpg", panX = 0.3f, zoom = 1.4f)
        val original = PanelConfig(
            theme = PanelTheme.MATERIAL_YOU,
            backdropKind = BackdropKind.IMAGE,
            backdrop = backdrop,
        )

        val changed = RearThemeLook.applyThemePreset(
            context, original, PanelTheme.MATERIAL_YOU, "ocean",
        )

        assertEquals(BackdropKind.IMAGE, changed.effectiveBackdrop)
        assertEquals(backdrop, changed.backdrop)
        assertEquals(MaterialYouPalette.OCEAN.surface, changed.background)
        assertEquals(MaterialYouPalette.OCEAN.clockColor, changed.clockColor)
    }

    @Test
    fun `changing Material You colors recolors the current shader without replacing it`() {
        val original = PanelConfig(
            theme = PanelTheme.MATERIAL_YOU,
            backdropKind = BackdropKind.SHADER,
            shader = "bends",
            bends = BendsConfig(color = 0xFF123456.toInt(), rotation = 220),
        )

        val changed = RearThemeLook.applyThemePreset(
            context, original, PanelTheme.MATERIAL_YOU, "ocean",
        )

        assertEquals(BackdropKind.SHADER, changed.effectiveBackdrop)
        assertEquals("bends", changed.shader)
        assertEquals(MaterialYouPalette.OCEAN.primary, changed.bends.color)
        assertEquals(220, changed.bends.rotation)
        assertEquals(MaterialYouPalette.OCEAN.clockColor, changed.clockColor)
    }

    @Test
    fun `Material You colors update every shader so switching does not restore stale colors`() {
        val original = PanelConfig(
            theme = PanelTheme.MATERIAL_YOU,
            backdropKind = BackdropKind.SHADER,
            shader = "silk",
            shaderColor = 0xFF123456.toInt(),
            shaderColor2 = 0xFF654321.toInt(),
            bends = BendsConfig(color = 0xFF123456.toInt()),
            stock = com.newrearui.launcher.data.StockConfig(preset = "orange"),
            metal = com.newrearui.launcher.data.MetalConfig(preset = "silver", repetition = 4f),
        )

        val changed = RearThemeLook.applyThemePreset(
            context, original, PanelTheme.MATERIAL_YOU, "ocean",
        )
        val palette = MaterialYouPalette.OCEAN

        assertEquals("silk", changed.shader)
        assertEquals(palette.wallpaperPrimary, changed.shaderColor)
        assertEquals(palette.wallpaperSecondary, changed.shaderColor2)
        assertEquals(palette.primary, changed.bends.color)
        assertEquals("tint", changed.stock.preset)
        assertEquals(palette.wallpaperPrimary, changed.stock.tint)
        assertEquals("tint", changed.metal.preset)
        assertEquals(
            (palette.primary and 0x00FFFFFF) or 0xCC000000.toInt(),
            changed.metal.tint,
        )
        assertEquals(4f, changed.metal.repetition, 0f)
    }
}
