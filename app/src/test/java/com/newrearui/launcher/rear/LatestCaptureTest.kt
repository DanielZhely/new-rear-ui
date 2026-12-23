package com.newrearui.launcher.rear

import org.junit.Assert.*
import org.junit.Test

class LatestCaptureTest {
    @Test fun `binning a new pending screenshot never deletes the previous saved screenshot`() {
        val shots = LatestCapture<String>()
        val first = shots.begin()
        assertFalse(shots.complete(first, "first"))
        val second = shots.begin()
        assertNull(shots.bin())
        assertTrue(shots.complete(second, "second"))
        assertNull(shots.bin())
    }
    @Test fun `a slower older save cannot become the latest screenshot`() {
        val shots = LatestCapture<String>()
        val first = shots.begin()
        val second = shots.begin()
        assertFalse(shots.complete(second, "second"))
        assertFalse(shots.complete(first, "first"))
        assertEquals("second", shots.bin())
    }
    @Test fun `a pending bin stays with its capture when a newer capture starts`() {
        val shots = LatestCapture<String>()
        val first = shots.begin()
        assertNull(shots.bin())
        val second = shots.begin()
        assertTrue(shots.complete(first, "first"))
        assertFalse(shots.complete(second, "second"))
        assertEquals("second", shots.bin())
    }
    @Test fun `a failed save cannot poison a later capture`() {
        val shots = LatestCapture<String>()
        val first = shots.begin()
        shots.bin()
        shots.failed(first)
        val second = shots.begin()
        assertFalse(shots.complete(second, "second"))
        assertEquals("second", shots.bin())
    }
}
