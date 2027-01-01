package com.newrearui.launcher.data

import org.junit.Assert.*
import org.junit.Test

class StatePayloadTest {
    private val state = PanelState(1786693843000L)

    @Test fun `round trips the local timestamp`() {
        assertEquals(state, StatePayload.decode(StatePayload.encode(state)).state)
    }

    @Test fun `obsolete account data is ignored and never written back`() {
        val old = """{"fetchedAt":42,"accounts":[{"id":"personal","state":"ok","plan":"OLD","windows":[{"kind":"session","utilization":0.9}]}]}"""
        val decoded = StatePayload.decode(old)
        assertEquals(PanelState(42L), decoded.state)
        val encoded = StatePayload.encode(decoded.state, decoded.config)
        assertFalse(encoded.contains("accounts"))
        assertFalse(encoded.contains("utilization"))
        assertFalse(encoded.contains("OLD"))
    }

    @Test fun `decoding garbage yields an empty state and default config`() {
        for (raw in listOf("nonsense", "", "[]", "null")) {
            val back = StatePayload.decode(raw)
            assertEquals(PanelState.EMPTY, back.state)
            assertEquals(PanelConfig.DEFAULT, back.config)
        }
    }

    @Test fun `carries the config alongside the local state`() {
        val config = PanelConfig.DEFAULT.copy(
            title = "PANEL", showClock = true,
            ringLayout = RingLayout(cx = 161, cyFirst = 150, cySecond = 430, radius = 120, stroke = 20),
            temperatureUnit = TemperatureUnit.CELSIUS,
        )
        val back = StatePayload.decode(StatePayload.encode(state, config))
        assertEquals(config, back.config)
        assertEquals(state, back.state)
    }

    @Test fun `a payload with no config yields defaults`() {
        assertEquals(PanelConfig.DEFAULT, StatePayload.decode("""{"fetchedAt":42}""").config)
    }

    @Test fun `only a payload carrying a config key is treated as carrying one`() {
        assertFalse(StatePayload.carriesConfig("""{"fetchedAt":42}"""))
        assertFalse(StatePayload.carriesConfig(""))
        assertFalse(StatePayload.carriesConfig("{}"))
        assertFalse(StatePayload.carriesConfig("nonsense"))
        assertTrue(StatePayload.carriesConfig(StatePayload.encode(state)))
    }
}
