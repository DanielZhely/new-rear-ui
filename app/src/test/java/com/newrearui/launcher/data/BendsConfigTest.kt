package com.newrearui.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class BendsConfigTest {

    @Test
    fun `selected Color Bends color matches clock battery and date only when enabled`() {
        val color = 0xFF123456.toInt()
        val bends = BendsConfig(color = color, matchClockBatteryDateColor = true)

        listOf("clock", "clock:info", "battery", "battery:info", "charge", "date", "date:info")
            .forEach { assertEquals(color, bends.matchingTextColor("bends", it)) }
        assertNull(bends.matchingTextColor("bends", "weather"))
        assertNull(bends.matchingTextColor("silk", "clock"))
        assertFalse(BendsConfig().matchClockBatteryDateColor)
        assertNull(BendsConfig().matchingTextColor("bends", "clock"))
    }
}
