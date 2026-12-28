package com.newrearui.launcher.rear

import com.newrearui.launcher.rear.GuestShape.Bounds
import org.junit.Assert.*
import org.junit.Test

class PortalRotationTest {
    @Test fun allFourDirectionsMapToLogicalDisplay() {
        fun point(turns: Int) = PortalRotation(600, 400, 0, turns).run {
            inputX(20f, 30f) to inputY(20f, 30f)
        }
        assertEquals(20f to 30f, point(0))
        assertEquals(30f to 580f, point(1))
        assertEquals(580f to 370f, point(2))
        assertEquals(370f to 20f, point(3))
    }

    @Test fun touchAndProjectedImageAgreeWithTheBarHiddenOnTheRotatedAxis() {
        for (width in listOf(976, 680, 608, 415)) for (turns in 0..3) {
            val r = PortalRotation(width, 596, 150, turns)
            for (x in listOf(0f, 23f, 299f, width - 1f)) for (y in listOf(0f, 67f, 595f)) {
                val u = r.inputX(x, y)
                val v = r.inputY(x, y)
                assertTrue(u >= 0f && u < r.logicalWidth)
                assertTrue(v >= 150f && v < r.logicalHeight)
                assertEquals(x, r.cos * u - r.sin * v + r.originX, 1f)
                assertEquals(y, r.sin * u + r.cos * v + r.originY, 1f)
            }
        }
    }

    @Test fun cutoutsLetterboxesAndScreenCropsRoundTrip() {
        for (turns in 0..3) {
            val r = PortalRotation(976, 596, 150, turns)
            val full = Bounds(0, 0, 976, 596)
            assertEquals(full, r.physical(r.visible))
            assertEquals(r.visible, r.source(full))
            for (crop in listOf(Bounds(0, 15, 296, 541), Bounds(70, 0, 539, 596), Bounds(11, 0, 17, 596))) {
                assertEquals(crop, r.physical(r.source(crop)))
            }
        }
    }
}
