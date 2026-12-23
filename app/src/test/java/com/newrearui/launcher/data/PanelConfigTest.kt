package com.newrearui.launcher.data

import com.newrearui.launcher.Panel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PanelConfigTest {

    /** The whole safety argument for putting this in a live payload. */
    @Test fun `defaults reproduce what was previously compiled in`() {
        val d = PanelConfig.DEFAULT
        assertEquals("NEW REAR UI", d.title)
        assertEquals(Panel.Palette.BG, d.background)
        assertEquals(Panel.RAMP_STOPS.map { it.second }, d.rampColors)
        // the measured ring geometry, previously constants in RingGeometry
        assertEquals(RingLayout(cx = 150, cyFirst = 144, cySecond = 420, radius = 128, stroke = 25),
            d.ringLayout)
    }

    @Test fun `round trips`() {
        val c = PanelConfig.DEFAULT.copy(
            title = "MY metrics",
            background = 0xFF102030.toInt(),
            ringLayout = RingLayout(cx = 160, cyFirst = 150, cySecond = 430, radius = 120, stroke = 20),
            showClock = true,
        )
        assertEquals(c, PanelConfig.decode(PanelConfig.encode(c)))
    }

    /** A config written by an older build has fewer keys; it must not lose the rest. */
    @Test fun `missing fields take defaults`() {
        val c = PanelConfig.decode("""{"title":"ONLY TITLE"}""")
        assertEquals("ONLY TITLE", c.title)
        assertEquals(PanelConfig.DEFAULT.background, c.background)
        assertEquals(PanelConfig.DEFAULT.ringLayout, c.ringLayout)
    }

    /**
     * A payload from a NEWER build reaches an older :rear process during an install.
     * Throwing there would blank the panel until the next respawn.
     */
    @Test fun `unknown fields are ignored`() {
        val c = PanelConfig.decode("""{"title":"T","somethingFromTheFuture":42}""")
        assertEquals("T", c.title)
    }

    @Test fun `garbage decodes to defaults rather than throwing`() {
        assertEquals(PanelConfig.DEFAULT, PanelConfig.decode("not json"))
        assertEquals(PanelConfig.DEFAULT, PanelConfig.decode(null))
        assertEquals(PanelConfig.DEFAULT, PanelConfig.decode(""))
    }

    @Test fun `a changed field really is different`() {
        assertNotEquals(PanelConfig.DEFAULT, PanelConfig.DEFAULT.copy(title = "X"))
        assertNotEquals(PanelConfig.DEFAULT,
            PanelConfig.DEFAULT.copy(ringLayout = RingLayout(cx = 151)))
    }

    @Test fun `obsolete quota configuration is discarded without losing current settings`() {
        val raw = """{"title":"Mine","rings":[{"metric":"UTILIZATION"}],"barOrder":["session"],"accounts":[{"mascotBody":-12345}],"showWeatherLine":true}"""
        val decoded = PanelConfig.decode(raw)
        assertEquals("Mine", decoded.title)
        assertEquals(-12345, decoded.ambientBodyColor)
        assertEquals(true, decoded.showWeatherLine)
        val encoded = PanelConfig.encode(decoded)
        org.junit.Assert.assertFalse(encoded.contains("accounts"))
        org.junit.Assert.assertFalse(encoded.contains("UTILIZATION"))
        org.junit.Assert.assertFalse(encoded.contains("barOrder"))
    }

    @Test fun `legacy accents upgrade while picked colors stay and the portal frame uses teal`() {
        val raw = PanelConfig.encode(PanelConfig(
            titleColor = 0xFFB5BD68.toInt(), closeColor = 0xFF123456.toInt(), portalFrameColor = 0xFF28FF85.toInt(),
            clockColor = 0xFFE7FF00.toInt(), rampColors = listOf(0xFFB5BD68.toInt(), 0xFF654321.toInt()),
        ))
        val back = PanelConfig.decode(raw.replace(",\"glassAccentVersion\":1", ""))
        assertEquals(com.newrearui.launcher.Panel.Palette.WORK, back.titleColor)
        assertEquals(0xFF123456.toInt(), back.closeColor)
        assertEquals(com.newrearui.launcher.rear.GlassControlColors.WIDTH, back.portalFrameColor)
        assertEquals(0xFFC26BFF.toInt(), back.clockColor)
        assertEquals(listOf(com.newrearui.launcher.Panel.Palette.WORK, 0xFF654321.toInt()), back.rampColors)
    }

    @Test fun `general glass area toggles default on and round trip cleanly`() {
        val d = PanelConfig.DEFAULT
        assertEquals(true, d.glassOnClock)
        assertEquals(true, d.glassOnDateBattery)
        assertEquals(true, d.glassOnNotifications)
        assertEquals(true, d.glassOnControlCenter)
        assertEquals(true, d.glassOnPortal)
        assertEquals(true, d.glassOnWidgets)
        assertEquals(true, d.glassOnMedia)
        assertEquals(true, d.glassOnSliders)
        assertEquals(false, d.glassSeeThrough)

        val legacy = PanelConfig.decode("""{"title":"OLD"}""")
        assertEquals(true, legacy.glassOnClock)
        assertEquals(true, legacy.glassOnDateBattery)
        assertEquals(true, legacy.glassOnNotifications)
        assertEquals(true, legacy.glassOnControlCenter)
        assertEquals(true, legacy.glassOnPortal)
        assertEquals(true, legacy.glassOnWidgets)
        assertEquals(true, legacy.glassOnMedia)
        assertEquals(true, legacy.glassOnSliders)
        assertEquals(false, legacy.glassSeeThrough)

        val edited = d.copy(
            glassOnClock = false,
            glassOnDateBattery = true,
            glassOnNotifications = false,
            glassOnControlCenter = false,
            glassOnPortal = false,
            glassOnWidgets = false,
            glassOnMedia = false,
            glassOnSliders = false,
            glassSeeThrough = true,
            clockGlassTint = 0.72f,
            glassStyle = GlassStyle(intensity = 1.08f, blur = 16f, refraction = 1.8f, dispersion = 1.4f),
        )
        val back = PanelConfig.decode(PanelConfig.encode(edited))
        assertEquals(true, back.glassOnClock)
        assertEquals(true, back.glassOnDateBattery)
        assertEquals(true, back.glassOnNotifications)
        assertEquals(true, back.glassOnControlCenter)
        assertEquals(true, back.glassOnPortal)
        assertEquals(true, back.glassOnWidgets)
        assertEquals(true, back.glassOnMedia)
        assertEquals(true, back.glassOnSliders)
        for (key in listOf(GlassElementKey.CLOCK, GlassElementKey.NOTIF_1, GlassElementKey.QS_BRIGHTNESS,
            GlassElementKey.PORTAL_SLIDER, GlassElementKey.WIDGETS, GlassElementKey.MEDIA_RINGS, GlassElementKey.LOCK_SLIDER)) {
            assertFalse(back.glassElements.getValue(key).enabled)
        }
        assertEquals(true, back.glassSeeThrough)
        assertEquals(0.72f, back.clockGlassTint, 0.001f)
        assertEquals(1.08f, back.glassStyle!!.intensity, 0.001f)
    }

    @Test fun `glass tint and intensity clamp safely in sanitized configs`() {
        assertEquals(0.40f, GlassStyle.DEFAULT.opaqueness, 0.001f)
        val dirty = PanelConfig.DEFAULT.copy(
            clockGlassTint = 2.5f,
            glassStyle = GlassStyle(intensity = 9f, blur = -5f, refraction = 10f, opaqueness = 2f),
        )
        val clean = dirty.sanitized()
        assertEquals(1f, clean.clockGlassTint, 0.001f)
        assertEquals(2f, clean.glassStyle!!.intensity, 0.001f)
        assertEquals(0f, clean.glassStyle!!.blur, 0.001f)
        assertEquals(4f, clean.glassStyle!!.refraction, 0.001f)
        assertEquals(1f, clean.glassStyle!!.opaqueness, 0.001f)
    }

    @Test fun `per-element glass overrides resolve, sanitize, and round trip cleanly`() {
        val d = PanelConfig.DEFAULT
        assertEquals(emptyMap<String, GlassElementOverride>(), d.glassElements)
        assertEquals(true, d.isGlassEnabledFor(GlassElementKey.PORTAL_FRONT, d.glassOnPortal))
        assertEquals(false, d.isGlassEnabledFor(GlassElementKey.PORTAL_FRONT, false))
        assertEquals(d.glassStyle, d.glassStyleFor(GlassElementKey.NOTIF_1))
        assertEquals(d.clockGlassTint, d.glassTintFor(GlassElementKey.NOTIF_1), 0.001f)

        assertEquals(GlassElementKey.QS_TILE_0, GlassElementKey.qsTile(0))
        assertEquals(GlassElementKey.QS_TILE_3, GlassElementKey.qsTile(3))
        assertEquals(GlassElementKey.QS_SHOT, GlassElementKey.qsTile(4))
        assertEquals(GlassElementKey.QS_RECORD, GlassElementKey.qsTile(5))
        assertEquals(GlassElementKey.NOTIF_1, GlassElementKey.notifSlot(0))
        assertEquals(GlassElementKey.NOTIF_4, GlassElementKey.notifSlot(3))
        assertEquals(null, GlassElementKey.notifSlot(4))

        val customStyle = GlassStyle(blur = 99f, refraction = -1f, opaqueness = 0.85f, outline = 1.4f)
        val edited = d.copy(
            glassElements = mapOf(
                GlassElementKey.PORTAL_CLOSE to GlassElementOverride(enabled = false),
                GlassElementKey.NOTIF_2 to GlassElementOverride(
                    enabled = true,
                    custom = true,
                    style = customStyle,
                    tintStrength = 1.8f,
                ),
                GlassElementKey.QS_BRIGHTNESS to GlassElementOverride(
                    enabled = true,
                    custom = false,
                    style = GlassStyle(opaqueness = 0.99f),
                    tintStrength = 0.99f,
                ),
            ),
        )
        val back = PanelConfig.decode(PanelConfig.encode(edited))
        assertEquals(false, back.isGlassEnabledFor(GlassElementKey.PORTAL_CLOSE, back.glassOnPortal))
        assertEquals(true, back.isGlassEnabledFor(GlassElementKey.PORTAL_FRONT, back.glassOnPortal))

        val notif2Style = back.glassStyleFor(GlassElementKey.NOTIF_2)!!
        assertEquals(64f, notif2Style.blur, 0.001f)
        assertEquals(0f, notif2Style.refraction, 0.001f)
        assertEquals(0.85f, notif2Style.opaqueness, 0.001f)
        assertEquals(1.4f, notif2Style.outline, 0.001f)
        assertEquals(1f, back.glassTintFor(GlassElementKey.NOTIF_2), 0.001f)

        // When custom == false, falls back to global style & tint even if style fields differ.
        assertEquals(back.glassStyle, back.glassStyleFor(GlassElementKey.QS_BRIGHTNESS))
        assertEquals(back.clockGlassTint, back.glassTintFor(GlassElementKey.QS_BRIGHTNESS), 0.001f)
    }

    @Test fun `wallpaper auto opaqueness overrides clock battery and camera unless customized or disabled`() {
        val wpColor = 0xFF38BDF8.toInt()
        val cfg = PanelConfig.DEFAULT.copy(
            glassStyle = GlassStyle(opaqueColor = 0xFFFFFFFF.toInt()),
            glassWallpaperAuto = true,
            glassWallpaperOpaqueColor = wpColor,
            glassElements = mapOf(
                GlassElementKey.CAMERA to GlassElementOverride(
                    enabled = true,
                    custom = true,
                    style = GlassStyle(opaqueColor = 0xFFFF5500.toInt()),
                ),
            ),
        )
        val back = PanelConfig.decode(PanelConfig.encode(cfg))
        assertEquals(wpColor, back.glassStyleFor(GlassElementKey.CLOCK)?.opaqueColor)
        assertEquals(wpColor, back.glassStyleFor(GlassElementKey.BATTERY)?.opaqueColor)
        assertEquals(0xFFFF5500.toInt(), back.glassStyleFor(GlassElementKey.CAMERA)?.opaqueColor)
        assertEquals(0xFFFFFFFF.toInt(), back.glassStyleFor(GlassElementKey.NOTIF_1)?.opaqueColor)
        assertEquals(0xFFFFFFFF.toInt(), back.copy(glassWallpaperAuto = false).glassStyleFor(GlassElementKey.CLOCK)?.opaqueColor)
    }
}
