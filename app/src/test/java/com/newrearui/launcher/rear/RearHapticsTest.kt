package com.newrearui.launcher.rear

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RearHapticsTest {

    @Test
    fun `step tracker primes on first sample and only fires when crossing into a new bucket`() {
        val tracker = RearHaptics.StepTracker()
        assertFalse(tracker.crossedFraction(0.10f, steps = 10))
        assertFalse(tracker.crossedFraction(0.12f, steps = 10))
        assertTrue(tracker.crossedFraction(0.21f, steps = 10))
        assertFalse(tracker.crossedFraction(0.23f, steps = 10))
        tracker.reset()
        assertFalse(tracker.crossedFraction(0.23f, steps = 10))
    }

    @Test
    fun `threshold latch fires once above arm threshold and uses hysteresis before re-arming`() {
        val latch = RearHaptics.ThresholdLatch(armAt = 1.0f, disarmBelow = 0.78f)
        assertFalse(latch.update(0.50f))
        assertFalse(latch.update(0.99f))
        assertTrue(latch.update(1.00f))
        assertFalse(latch.update(1.05f))
        // Oscillating above disarmBelow must not double-fire.
        assertFalse(latch.update(0.82f))
        assertFalse(latch.update(1.02f))
        // Dropping cleanly below disarmBelow re-arms for a new pull.
        assertFalse(latch.update(0.70f))
        assertTrue(latch.update(1.01f))
    }
}
