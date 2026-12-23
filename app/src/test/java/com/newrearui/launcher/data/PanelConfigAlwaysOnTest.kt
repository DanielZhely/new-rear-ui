package com.newrearui.launcher.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PanelConfigAlwaysOnTest {
    @Test
    fun `always-on is off by default, and a config written before it still decodes`() {
        assertFalse(PanelConfig().alwaysOn)
        assertFalse(PanelConfig().skipWakeSlider)
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(PanelConfig.serializer(), "{}")
        assertFalse(old.alwaysOn)
        assertFalse(old.skipWakeSlider)
        val on = Json.decodeFromString(PanelConfig.serializer(), Json.encodeToString(PanelConfig.serializer(), PanelConfig(alwaysOn = true)))
        assertEquals(true, on.alwaysOn)
    }

    @Test
    fun `wake slider preference survives config serialization`() {
        val saved = Json.encodeToString(PanelConfig.serializer(), PanelConfig(skipWakeSlider = true))
        val restored = Json.decodeFromString(PanelConfig.serializer(), saved)
        assertEquals(true, restored.skipWakeSlider)
    }

    @Test
    fun `rear timeout defaults to 15s and includes never option`() {
        assertEquals(15, PanelConfig().rearTimeoutSeconds)
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(PanelConfig.serializer(), "{}")
        assertEquals(15, old.rearTimeoutSeconds)
        assertEquals(listOf(5, 10, 15, 30, 60, 120, 180, 300, 600, 0), RearTimeout.OPTIONS)
        assertEquals(15_000L, RearTimeout.ms(15))
        assertEquals(-1L, RearTimeout.ms(RearTimeout.NEVER))
    }

    @Test
    fun `power schedule handles overnight window, low battery, and dnd`() {
        assertEquals(true, PowerSchedule.inWindow(minuteOfDay = 23 * 60 + 30, startMin = 23 * 60, endMin = 7 * 60))
        assertEquals(true, PowerSchedule.inWindow(minuteOfDay = 6 * 60, startMin = 23 * 60, endMin = 7 * 60))
        assertEquals(false, PowerSchedule.inWindow(minuteOfDay = 12 * 60, startMin = 23 * 60, endMin = 7 * 60))
        assertEquals(
            PowerSchedule.PauseReason.LOW_BATTERY,
            PowerSchedule.pauseReason(true, 20, 15, charging = false, pauseOnDnd = false, dndActive = false, scheduleEnabled = false, minuteOfDay = 12 * 60, startMin = 0, endMin = 0),
        )
        assertEquals(
            PowerSchedule.PauseReason.NONE,
            PowerSchedule.pauseReason(true, 20, 15, charging = true, pauseOnDnd = false, dndActive = false, scheduleEnabled = false, minuteOfDay = 12 * 60, startMin = 0, endMin = 0),
        )
        assertEquals(
            10_000L,
            PowerSchedule.effectiveTimeoutMs(60_000L, lowBatteryCutoff = 20, batteryPercent = 15, charging = false),
        )
    }

    @Test
    fun `config sanitization clamps out-of-range values`() {
        val clean = PanelConfig(
            rearTimeoutSeconds = 999,
            domeScale = 9.0f,
            lowBatteryAodCutoff = 99,
            primaryQuickTile = "invalid",
        ).sanitized()
        assertEquals(15, clean.rearTimeoutSeconds)
        assertEquals(PanelConfig.DOME_SCALE_MAX, clean.domeScale, 0.001f)
        assertEquals(50, clean.lowBatteryAodCutoff)
        assertEquals(PanelConfig.QUICK_TILE_SILENT, clean.primaryQuickTile)
    }
}
