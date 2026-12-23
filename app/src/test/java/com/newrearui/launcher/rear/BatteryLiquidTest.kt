package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryLiquidTest {

    @Test
    fun paletteMatchesRequestedBatteryPercentageTiers() {
        for (p in 0..20) {
            assertEquals("tier for $p%", "red", BatteryLiquidPalette.forPercent(p).tierName)
        }
        for (p in 21..40) {
            assertEquals("tier for $p%", "orange", BatteryLiquidPalette.forPercent(p).tierName)
        }
        for (p in 41..70) {
            assertEquals("tier for $p%", "yellow", BatteryLiquidPalette.forPercent(p).tierName)
        }
        for (p in 71..95) {
            assertEquals("tier for $p%", "blue", BatteryLiquidPalette.forPercent(p).tierName)
        }
        for (p in 96..100) {
            assertEquals("tier for $p%", "green", BatteryLiquidPalette.forPercent(p).tierName)
        }
    }

    @Test
    fun liquidSurfaceWithZeroIdleSettlesCleanlyToSaveBattery() {
        val surface = LiquidSurface(36)
        surface.splash(0.3f, 20f)
        surface.splash(0.7f, -15f)
        assertTrue(surface.totalEnergy() > 5f)
        repeat(450) {
            surface.step(1f / 60f, 0f, -1f, idleStrength = 0f)
        }
        assertTrue("Expected settled liquid energy < 0.14 but was ${surface.totalEnergy()}", surface.totalEnergy() < 0.14f)
    }

    @Test
    fun hyperOsTweenCurvesMatchEndpoints() {
        assertEquals(0f, Tween.hyperOsEaseOut(0f), 1e-4f)
        assertEquals(1f, Tween.hyperOsEaseOut(1f), 1e-4f)
        assertTrue(Tween.hyperOsEaseOut(0.25f) > 0.5f)
        assertEquals(0f, Tween.hyperOsSpring(0f), 1e-4f)
        assertEquals(1f, Tween.hyperOsSpring(1f), 1e-4f)
    }
}
