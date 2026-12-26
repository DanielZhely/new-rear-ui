package com.newrearui.launcher.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pocket mode left the always-on tab for General and works whenever the back is lit, so
 * the field is pocketMode now — stored under the key it always had, aodPocket, so a
 * switch somebody had already turned on is still on after the update.
 */
class PanelConfigPocketTest {
    private val lenient = Json { ignoreUnknownKeys = true }

    @Test fun `on by default, and a config from before it decodes on`() {
        assertTrue(PanelConfig().pocketMode)
        assertTrue(lenient.decodeFromString(PanelConfig.serializer(), "{}").pocketMode)
    }

    @Test fun `an aodPocket already on stays on and legacy off normalizes to on`() {
        assertTrue(lenient.decodeFromString(PanelConfig.serializer(), """{"aodPocket":true}""").pocketMode)
        assertTrue(PanelConfig.decode("""{"aodPocket":true}""").pocketMode)
        assertTrue(PanelConfig.decode("""{"aodPocket":false}""").pocketMode)
    }

    @Test fun `written under the same key, read back the same`() {
        val raw = PanelConfig.encode(PanelConfig(pocketMode = true))
        assertTrue(raw.contains("\"aodPocket\":true"))
        assertEquals(true, PanelConfig.decode(raw).pocketMode)
    }

    @Test fun `showChargeSpeed is always enabled even when legacy config stored false`() {
        assertTrue(PanelConfig().showChargeSpeed)
        assertTrue(PanelConfig.decode("""{"showChargeSpeed":false}""").showChargeSpeed)
        assertTrue(PanelConfig(showChargeSpeed = false).sanitized().showChargeSpeed)
    }

    @Test fun `Flex Mode AON and Flip-to-peek duration normalize cleanly`() {
        assertEquals(10, PanelConfig().flipToPeekSeconds)
        assertEquals(5, PanelConfig.normalizeFlipToPeekSeconds(0))
        assertEquals(5, PanelConfig.normalizeFlipToPeekSeconds(7))
        assertEquals(10, PanelConfig.normalizeFlipToPeekSeconds(8))
        assertEquals(20, PanelConfig.normalizeFlipToPeekSeconds(22))
        assertEquals(25, PanelConfig.normalizeFlipToPeekSeconds(23))
        assertEquals(30, PanelConfig.normalizeFlipToPeekSeconds(99))
        val encoded = PanelConfig.encode(PanelConfig(aodFlexMode = true, flipToPeek = true, flipToPeekSeconds = 25))
        val decoded = PanelConfig.decode(encoded)
        assertTrue(decoded.aodFlexMode)
        assertTrue(decoded.flipToPeek)
        assertEquals(25, decoded.flipToPeekSeconds)
    }
}
