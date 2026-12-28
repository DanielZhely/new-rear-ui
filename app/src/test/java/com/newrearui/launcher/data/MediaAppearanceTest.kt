package com.newrearui.launcher.data

import org.junit.Assert.*
import org.junit.Test

class MediaAppearanceTest {
    @Test fun appearanceAndRotationSurvivePersistence() {
        val config = PanelConfig(mediaCoverRounded = true, mediaCoverRadius = 32f,
            mediaCoverFade = true, mediaCoverFadePower = 0.8f,
            portalRotation = mapOf("example.app" to 3))
        val loaded = PanelConfig.decode(PanelConfig.encode(config))
        assertTrue(loaded.mediaCoverRounded)
        assertTrue(loaded.mediaCoverFade)
        assertEquals(32f, loaded.mediaCoverRadius)
        assertEquals(0.8f, loaded.mediaCoverFadePower)
        assertEquals(3, loaded.portalRotation["example.app"])
    }
    @Test fun invalidSettingsAreSanitized() {
        val config = PanelConfig(mediaCoverRadius = Float.NaN,
            mediaCoverFadePower = Float.POSITIVE_INFINITY,
            portalRotation = mapOf("bad" to 4, "" to 1, "ok" to 2)).sanitized()
        assertEquals(16f, config.mediaCoverRadius)
        assertEquals(0.5f, config.mediaCoverFadePower)
        assertEquals(mapOf("ok" to 2), config.portalRotation)
    }
}
