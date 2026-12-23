package com.newrearui.launcher.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UberLiveTest {
    @Test fun `only the ride's channel of Uber's is the ride`() {
        assertTrue(UberLive.isRide("com.ubercab", "trip_take_ride_channels"))
        assertFalse(UberLive.isRide("com.ubercab", "location_foreground_service_uber_feature_channels"))
        assertFalse(UberLive.isRide("ee.mtakso.client", "trip_take_ride_channels"))
        assertFalse(UberLive.isRide("com.ubercab", null))
    }

    @Test fun `the progress is the done part of the bar, and none without a bar`() {
        assertEquals(54f / 975f, UberLive.progress(54, 921), 1e-6f)
        assertEquals(0f, UberLive.progress(0, 900), 0f)
        assertEquals(1f, UberLive.progress(900, 0), 0f)
        assertEquals(-1f, UberLive.progress(-1, 921), 0f)
        assertEquals(-1f, UberLive.progress(0, 0), 0f)
    }

    @Test fun `the car is its plate and its name, whichever there is`() {
        assertEquals("B412BKR · White Volkswagen ID.5 Pro", UberLive.car("B412BKR", " White Volkswagen ID.5 Pro "))
        assertEquals("B412BKR", UberLive.car("B412BKR", ""))
        assertEquals("", UberLive.car(null, " "))
    }
}
