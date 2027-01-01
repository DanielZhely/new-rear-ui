package com.newrearui.launcher.data

import com.newrearui.launcher.Panel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class DataFixes2Test {

    @Test fun `a picked colour equal to a legacy palette entry survives saving`() {
        val picked = 0xFFB5BD68.toInt()
        val encoded = PanelConfig.encode(PanelConfig(titleColor = picked, clockColor = 0xFFE7FF00.toInt()))
        assertTrue(encoded.contains("\"glassAccentVersion\""))
        val decoded = PanelConfig.decode(encoded)
        assertEquals(picked, decoded.titleColor)
        assertEquals(0xFFE7FF00.toInt(), decoded.clockColor)
    }

    @Test fun `a config stored before the palette migration still has legacy colours rewritten`() {
        val legacy = """{"titleColor":${0xFFB5BD68.toInt()},"clockColor":${0xFFE7FF00.toInt()}}"""
        val decoded = PanelConfig.decode(legacy)
        assertEquals(Panel.Palette.WORK, decoded.titleColor)
        assertEquals(0xFFC26BFF.toInt(), decoded.clockColor)
    }

    @Test fun `bends scale and frequency keep the values the sliders offer`() {
        val clean = PanelConfig.DEFAULT.copy(bends = BendsConfig(scale = 5f, frequency = 5f)).sanitized()
        assertEquals(5f, clean.bends.scale, 0.0001f)
        assertEquals(5f, clean.bends.frequency, 0.0001f)
    }

    @Test fun `device detection is immune to the Turkish locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(XiaomiRearModel.XIAOMI_18_PRO_MAX, XiaomiDevice.detect(emptyList(), "", "madrid"))
            assertEquals(XiaomiRearModel.XIAOMI_17_PRO_MAX, XiaomiDevice.detect(emptyList(), "", "popsicle"))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test fun `a BOM followed by whitespace still parses the first lyric line`() {
        val lrc = Lrc.parse("\uFEFF   [00:01.00] Hello\n[00:02.00] World")
        assertEquals(2, lrc.lines.size)
        assertEquals("Hello", lrc.lines.first().text)
        assertEquals(1_000L, lrc.lines.first().atMs)
    }

    @Test fun `a blank reverse path is treated as no reverse copy`() {
        val v = VideoConfig(clipPath = "/x.mp4", reversePath = "  ", playback = VideoPlayMode.YOYO).sanitized()
        assertNull(v.reversePath)
        assertEquals(VideoPlayMode.LINEAR, v.playable)
    }
}
