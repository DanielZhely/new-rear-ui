package com.newrearui.launcher.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelConfigClockFaceTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun `an old config keeps the digital clock`() {
        val old = json.decodeFromString(PanelConfig.serializer(), "{}")
        assertEquals(PanelConfig.FACE_DIGITAL, old.clockFace)
        assertFalse(old.analogClock)
    }

    @Test fun `dial round-trips through the saved file`() {
        val saved = json.encodeToString(PanelConfig.serializer(), PanelConfig(clockFace = PanelConfig.FACE_DIAL))
        assertTrue(json.decodeFromString(PanelConfig.serializer(), saved).analogClock)
    }

    @Test fun `an unknown face reads as digital`() {
        assertFalse(PanelConfig(clockFace = "sundial").analogClock)
    }

    @Test fun `removed legacy faces migrate cleanly on sanitize`() {
        assertEquals(PanelConfig.FACE_DIAL, PanelConfig(clockFace = "analog").sanitized().clockFace)
        assertEquals(PanelConfig.FACE_DUAL, PanelConfig(clockFace = "tall_stack").sanitized().clockFace)
        assertEquals(PanelConfig.FACE_DUAL, PanelConfig(clockFace = "poster").sanitized().clockFace)
        assertEquals(PanelConfig.FACE_DIGITAL, PanelConfig(clockFace = "classic").sanitized().clockFace)
        assertEquals(PanelConfig.FACE_DIAL, PanelConfig(aodClockFace = "analog").sanitized().aodClockFace)
        assertEquals(PanelConfig.FACE_DUAL, PanelConfig(aodClockFace = "tall_stack").sanitized().aodClockFace)
        assertEquals(0.30f, PanelConfig(clockDualGlassOpacity = 0.20f, dualGlassOpacityVersion = 0).sanitized().clockDualGlassOpacity, 0.0001f)
        assertEquals(0.30f, PanelConfig.decode("""{"clockFace":"dual","clockDualGlassOpacity":0.2}""").clockDualGlassOpacity, 0.0001f)
        assertEquals(0.20f, PanelConfig(clockDualGlassOpacity = 0.20f, dualGlassOpacityVersion = 3).sanitized().clockDualGlassOpacity, 0.0001f)
    }

    @Test fun `dual upgrades the previous ten percent but preserves subsequent custom choices`() {
        assertEquals(0.30f, PanelConfig(clockDualGlassOpacity = 0.10f, dualGlassOpacityVersion = 2).sanitized().clockDualGlassOpacity, 0.0001f)
        assertEquals(0.30f, PanelConfig.decode("""{"clockFace":"dual","clockDualGlassOpacity":0.1,"dualGlassOpacityVersion":2}""").clockDualGlassOpacity, 0.0001f)
        assertEquals(0.10f, PanelConfig(clockDualGlassOpacity = 0.10f, dualGlassOpacityVersion = 3).sanitized().clockDualGlassOpacity, 0.0001f)
    }

    @Test fun `always-on shows the clock page's face until given its own`() {
        assertFalse(PanelConfig().aodAnalogClock)
        assertTrue(PanelConfig(clockFace = PanelConfig.FACE_DIAL).aodAnalogClock)
        assertFalse(PanelConfig(clockFace = PanelConfig.FACE_DIAL, aodClockFace = PanelConfig.FACE_DIGITAL).aodAnalogClock)
        assertTrue(PanelConfig(aodClockFace = PanelConfig.FACE_DIAL).aodAnalogClock)
        val saved = json.encodeToString(PanelConfig.serializer(), PanelConfig(aodClockFace = PanelConfig.FACE_DIAL))
        assertTrue(json.decodeFromString(PanelConfig.serializer(), saved).aodAnalogClock)
        assertEquals(null, json.decodeFromString(PanelConfig.serializer(), "{}").aodClockFace)
    }

    @Test fun `the digital clock lies across until stood on end`() {
        assertFalse(json.decodeFromString(PanelConfig.serializer(), "{}").clockVertical)
        val saved = json.encodeToString(PanelConfig.serializer(), PanelConfig(clockVertical = true))
        assertTrue(json.decodeFromString(PanelConfig.serializer(), saved).clockVertical)
    }

    @Test fun `twelve or twenty-four hours follows the phone until picked`() {
        val old = json.decodeFromString(PanelConfig.serializer(), "{}")
        assertEquals(null, old.clock12h)
        assertTrue(old.twelveHour(phoneIs24h = false))
        assertFalse(old.twelveHour(phoneIs24h = true))
        assertFalse(PanelConfig(clock12h = false).twelveHour(phoneIs24h = false))
        assertTrue(PanelConfig(clock12h = true).twelveHour(phoneIs24h = true))
    }

    @Test fun `the clock's glass keeps its tint until made clearer`() {
        assertEquals(PanelConfig.CLOCK_GLASS_TINT, json.decodeFromString(PanelConfig.serializer(), "{}").clockGlassTint, 0.0001f)
        val saved = json.encodeToString(PanelConfig.serializer(), PanelConfig(clockGlassTint = 0.25f))
        assertEquals(0.25f, json.decodeFromString(PanelConfig.serializer(), saved).clockGlassTint, 0.0001f)
    }

    @Test fun `hyperos clock faces round-trip and preserve digital vs dial layout`() {
        for (face in PanelConfig.CLOCK_FACES) {
            val saved = json.encodeToString(PanelConfig.serializer(), PanelConfig(clockFace = face))
            val decoded = json.decodeFromString(PanelConfig.serializer(), saved)
            assertEquals(face, decoded.clockFace)
        }
        assertTrue(PanelConfig(clockFace = PanelConfig.FACE_DIAL).analogClock)
        assertFalse(PanelConfig(clockFace = PanelConfig.FACE_MAGAZINE).analogClock)
        assertFalse(PanelConfig(clockFace = PanelConfig.FACE_BOLD_STACK).analogClock)
        assertFalse(PanelConfig(clockFace = PanelConfig.FACE_DUAL).analogClock)
        assertEquals(0.30f, PanelConfig().clockDualGlassOpacity, 0.0001f)
        assertEquals(0.05f, PanelConfig(clockDualGlassOpacity = 0f).sanitized().clockDualGlassOpacity, 0.0001f)
        assertEquals(1.0f, PanelConfig(clockDualGlassOpacity = 2f).sanitized().clockDualGlassOpacity, 0.0001f)
    }

    @Test fun `clock size, placement offset dp, and degree rotation round-trip and sanitize bounds`() {
        val c = PanelConfig(
            clockScale = 1.25f,
            clockOffsetX = -32f,
            clockOffsetY = 24f,
            clockRotation = -45f,
        )
        val decoded = PanelConfig.decode(PanelConfig.encode(c))
        assertEquals(1.25f, decoded.clockScale, 0.001f)
        assertEquals(-32f, decoded.clockOffsetX, 0.001f)
        assertEquals(24f, decoded.clockOffsetY, 0.001f)
        assertEquals(-45f, decoded.clockRotation, 0.001f)

        val clamped = PanelConfig(
            clockScale = 4f,
            clockOffsetX = -500f,
            clockOffsetY = 500f,
            clockRotation = 180f,
            dateScale = 4f,
            dateOffsetY = 500f,
            batteryScale = 0.2f,
            batteryOffsetX = -500f,
            batteryOffsetY = 500f,
            batteryPctScale = 4f,
            batteryPctOffsetX = -500f,
            cameraScale = 4f,
            cameraOffsetX = -500f,
            cameraOffsetY = -500f,
        ).sanitized()
        assertEquals(2.0f, clamped.clockScale, 0.001f)
        assertEquals(PanelConfig.CLOCK_OFFSET_X_MIN, clamped.clockOffsetX, 0.001f)
        assertEquals(PanelConfig.CLOCK_OFFSET_Y_MAX, clamped.clockOffsetY, 0.001f)
        assertEquals(90f, clamped.clockRotation, 0.001f)
        assertEquals(2.0f, clamped.dateScale, 0.001f)
        assertEquals(PanelConfig.DATE_OFFSET_Y_MAX, clamped.dateOffsetY, 0.001f)
        assertEquals(0.65f, clamped.batteryScale, 0.001f)
        assertEquals(PanelConfig.BATTERY_OFFSET_X_MIN, clamped.batteryOffsetX, 0.001f)
        assertEquals(PanelConfig.BATTERY_OFFSET_Y_MAX, clamped.batteryOffsetY, 0.001f)
        assertEquals(2.0f, clamped.batteryPctScale, 0.001f)
        assertEquals(PanelConfig.BATTERY_PCT_OFFSET_X_MIN, clamped.batteryPctOffsetX, 0.001f)
        assertEquals(2.0f, clamped.cameraScale, 0.001f)
        assertEquals(PanelConfig.CAMERA_OFFSET_X_MIN, clamped.cameraOffsetX, 0.001f)
        assertEquals(PanelConfig.CAMERA_OFFSET_Y_MIN, clamped.cameraOffsetY, 0.001f)
    }
}
