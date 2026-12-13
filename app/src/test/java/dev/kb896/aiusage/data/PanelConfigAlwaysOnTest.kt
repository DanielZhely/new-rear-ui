package dev.kb896.aiusage.data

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
}
