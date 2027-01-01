package com.newrearui.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigAuditTest {

    @Test fun `clock profile layouts sanitize non-finite floats before encoding`() {
        val dirty = PanelConfig.DEFAULT.copy(
            clockProfiles = ClockProfiles(
                0,
                listOf(
                    ClockProfile("Active"),
                    ClockProfile(
                        "Bedside",
                        layout = ClockLayout(
                            clockScale = Float.NaN,
                            clockOffsetX = Float.POSITIVE_INFINITY,
                            verticalClockX = Float.NEGATIVE_INFINITY,
                        ),
                    ),
                ),
            ),
        )
        val clean = dirty.sanitized()
        val layout = clean.clockProfiles.entries[1].layout!!
        assertEquals(1f, layout.clockScale, 0f)
        assertEquals(0f, layout.clockOffsetX, 0f)
        assertEquals(0.5f, layout.verticalClockX, 0f)
        val decoded = PanelConfig.decode(PanelConfig.encode(dirty))
        val decodedLayout = decoded.clockProfiles.entries[1].layout!!
        assertTrue(
            decodedLayout.clockScale.isFinite() &&
                decodedLayout.clockOffsetX.isFinite() &&
                decodedLayout.verticalClockX.isFinite(),
        )
    }

    @Test fun `oversized strings and package maps are bounded by sanitized`() {
        val huge = "x".repeat(5000)
        val clean = PanelConfig.DEFAULT.copy(
            title = huge,
            weatherPlace = huge,
            weatherPlaceLabel = huge,
            font = PanelFont(
                huge,
                bundled = huge,
                files = listOf(PanelFontFile(huge, index = -5, weight = 9000, revision = -1L)),
            ),
            fitnessMainScreenFont = PanelFont(huge),
            widgets = WidgetsConfig(
                font = PanelFont(huge),
                note = NoteWidgetConfig(frame = WidgetFrame(font = PanelFont(huge))),
            ),
            portalApps = listOf(huge, "com.ok"),
            portalRotation = mapOf(huge to 1, "com.ok" to 2),
            portalDpi = mapOf(huge to 300, "com.ok" to 300),
            portalWidth = mapOf(huge to 100, "com.ok" to 100),
            portalConfined = setOf(huge, "com.ok"),
            mutedNotificationPackages = setOf(huge, "com.ok"),
            privateNotificationPackages = setOf(huge, "com.ok"),
            glassElements = mapOf(
                huge to GlassElementOverride(enabled = false),
                GlassElementKey.CLOCK to GlassElementOverride(enabled = false),
            ),
        ).sanitized()
        assertTrue(clean.title.length <= 64)
        assertTrue(clean.weatherPlace.length <= 40)
        assertTrue(clean.weatherPlaceLabel.length <= 120)
        assertTrue(clean.font!!.name.length <= 64)
        assertTrue(clean.font!!.bundled!!.length <= 32)
        assertTrue(clean.font!!.files.single().path.length <= 1024)
        assertEquals(0, clean.font!!.files.single().index)
        assertEquals(1000, clean.font!!.files.single().weight)
        assertEquals(0L, clean.font!!.files.single().revision)
        assertEquals(listOf("com.ok"), clean.portalApps)
        assertEquals(mapOf("com.ok" to 2), clean.portalRotation)
        assertEquals(mapOf("com.ok" to 300), clean.portalDpi)
        assertEquals(mapOf("com.ok" to 100), clean.portalWidth)
        assertEquals(setOf("com.ok"), clean.portalConfined)
        assertEquals(setOf("com.ok"), clean.mutedNotificationPackages)
        assertEquals(setOf("com.ok"), clean.privateNotificationPackages)
        assertEquals(setOf(GlassElementKey.CLOCK), clean.glassElements.keys)
        assertTrue(clean.fitnessMainScreenFont!!.name.length <= 64)
        assertTrue(clean.widgets.font!!.name.length <= 64)
        assertTrue(clean.widgets.note.frame.font!!.name.length <= 64)
    }

    @Test fun `non-finite glass intensity falls back to the default tint`() {
        val tint = GlassStyle(color = 0xFF112233.toInt(), intensity = Float.NaN).tint()
        assertEquals(0x26112233, tint)
        assertEquals(38, (tint ushr 24) and 0xFF)
    }

    @Test fun `flip to peek snapping does not overflow`() {
        assertEquals(30, PanelConfig.normalizeFlipToPeekSeconds(Int.MAX_VALUE))
        assertEquals(5, PanelConfig.normalizeFlipToPeekSeconds(Int.MIN_VALUE))
        assertEquals(10, PanelConfig.normalizeFlipToPeekSeconds(8))
        assertEquals(30, PanelConfig.normalizeFlipToPeekSeconds(30))
    }

    @Test fun `partial config recovery skips many unknown keys`() {
        val unknown = (0 until 300).joinToString(",") { "\"future$it\":\"${"z".repeat(200)}\"" }
        val decoded = PanelConfig.decode("""{"title":"CUSTOM","widgets":"broken",$unknown}""")
        assertEquals("CUSTOM", decoded.title)
    }

    @Test fun `blank art paths normalize to null`() {
        assertNull(ArtConfig(imagePath = "   ").sanitized().imagePath)
        assertEquals("/x/art.png", ArtConfig(imagePath = "/x/art.png").sanitized().imagePath)
    }

    @Test fun `previous listener trims whitespace around components`() {
        val pkg = "com.newrearui.launcher"
        val old = "$pkg/.old.NotificationRelay"
        val current = "$pkg/.service.NotificationRelay"
        assertEquals(old, UpgradeIdentity.previousListener(" other.app/.Listener : $old ", pkg, current))
    }
}
