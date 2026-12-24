package com.newrearui.launcher.rear

import org.junit.Assert.*
import org.junit.Test

class DualClockOpacityTest {
    @Test fun globalGlassOpacityChangesBothHoursAndMinutesAcrossItsRange() {
        val clear = DualClockOpacity.resolve(0f, 0.3f)
        val middle = DualClockOpacity.resolve(0.5f, 0.3f)
        val solid = DualClockOpacity.resolve(1f, 0.3f)
        assertEquals(0f, clear.hours, 0f)
        assertEquals(0.3f, clear.minutes, 0.0001f)
        assertTrue(middle.hours > clear.hours)
        assertTrue(middle.minutes > clear.minutes)
        assertEquals(1f, solid.hours, 0f)
        assertEquals(1f, solid.minutes, 0f)
    }

    @Test fun minuteSliderStillAffectsMinutesWithoutChangingHours() {
        val low = DualClockOpacity.resolve(0.4f, 0.05f)
        val high = DualClockOpacity.resolve(0.4f, 1f)
        assertEquals(low.hours, high.hours, 0f)
        assertTrue(high.minutes > low.minutes)
        assertTrue(low.minutes >= low.hours)
        assertEquals(1f, high.minutes, 0f)
    }
}
