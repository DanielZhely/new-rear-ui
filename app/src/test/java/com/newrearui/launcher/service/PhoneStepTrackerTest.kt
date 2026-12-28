package com.newrearui.launcher.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.data.ConfigStore
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneStepTrackerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var wall = 1_800_000_000_000L
    private var elapsed = 100_000L
    private var day = "2026-12-21"
    private var boot = 10
    private fun tracker() = PhoneStepTracker(context,
        wallNow = { wall }, elapsedNow = { elapsed }, dayNow = { day }, hourNow = { 12 },
        bootCountNow = { boot }, onStepsUpdated = { _, _ -> })
    private fun steps() = ConfigStore(context).load().fitnessSteps

    @Before fun clear() {
        context.getSharedPreferences("phone_step_tracker", 0).edit().clear().commit()
        context.getSharedPreferences("panel_config", 0).edit().clear().commit()
    }

    @Test fun `clock correction is not a reboot and cannot duplicate the hardware total`() {
        val tracker = tracker()
        tracker.recordSteps(100)
        tracker.recordSteps(110)
        wall += 3_600_000L
        elapsed += 1_000L
        tracker.recordSteps(120)
        assertEquals(20, steps())
    }

    @Test fun `a quick reboot is detected even if the new raw total exceeds the old one`() {
        val tracker = tracker()
        tracker.recordSteps(100)
        tracker.recordSteps(110)
        boot++
        wall += 5_000L
        elapsed = 1_000L
        tracker.recordSteps(200)
        assertEquals(210, steps())
    }

    @Test fun `invalid raw counts cannot replace the last valid baseline`() {
        val tracker = tracker()
        tracker.recordSteps(100)
        tracker.recordSteps(-1)
        tracker.recordSteps(107)
        assertEquals(7, steps())
    }

    @Test fun `backward time zone changes keep the current steps and the next delta`() {
        val tracker = tracker()
        tracker.recordSteps(100)
        tracker.recordSteps(123)
        day = "2026-12-20"
        tracker.refreshDay()
        tracker.recordSteps(125)
        assertEquals(25, steps())
    }

    @Test fun `very large totals saturate rather than wrapping negative after a restart`() {
        val tracker = tracker()
        tracker.recordSteps(0)
        tracker.recordSteps(Int.MAX_VALUE - 10)
        boot++
        tracker.recordSteps(15)
        assertEquals(Int.MAX_VALUE, steps())
        assertEquals(Int.MAX_VALUE, ConfigStore(context).load().fitnessStepBuckets[6])
    }

    @Test fun `the first counter sample of a new day does not import yesterday's unsampled steps`() {
        val tracker = tracker()
        tracker.recordSteps(100)
        day = "2026-12-22"
        tracker.recordSteps(150)
        assertEquals(0, steps())
        tracker.recordSteps(160)
        assertEquals(10, steps())
    }

    @Test fun `starting on another day clears yesterday's display before a new sensor sample`() {
        val tracker = tracker()
        tracker.recordSteps(100)
        tracker.recordSteps(110)
        assertEquals(10, steps())
        day = "2026-12-22"
        tracker.start()
        assertEquals(0, steps())
        assertTrue(ConfigStore(context).load().fitnessStepBuckets.all { it == 0 })
    }
}
