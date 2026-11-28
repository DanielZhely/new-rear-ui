package dev.kb896.aiusage.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedPhotosTest {
    private val aw = 608f
    private val ah = 572f

    @Test fun `at first the whole picture is in its room, in the middle`() {
        val v = SharedPhotos.held(SharedPhotos.View(), 2000, 1000, aw, ah)
        assertEquals(aw / 2000f, v.scale, 1e-4f)
        assertEquals(0.5f, v.cx, 1e-4f)
        assertEquals(0.5f, v.cy, 1e-4f)
    }

    @Test fun `it zooms out no further than the whole picture, and in no further than eight times`() {
        val out = SharedPhotos.held(SharedPhotos.View(scale = 0.0001f), 2000, 1000, aw, ah)
        assertEquals(aw / 2000f, out.scale, 1e-4f)
        val into = SharedPhotos.held(SharedPhotos.View(scale = 999f), 2000, 1000, aw, ah)
        assertEquals(ah / 1000f * SharedPhotos.MAX_ZOOM, into.scale, 1e-3f)
    }

    @Test fun `it cannot be dragged past its own edge`() {
        val v = SharedPhotos.held(SharedPhotos.View(scale = 1f, cx = 0f, cy = 2f), 2000, 2000, aw, ah)
        // Half the room, in the picture's own measure, is as near an edge as its middle goes.
        assertEquals(aw / 2f / 2000f, v.cx, 1e-4f)
        assertEquals(1f - ah / 2f / 2000f, v.cy, 1e-4f)
    }

    @Test fun `narrower than the room, it stands in the middle of it`() {
        val v = SharedPhotos.held(SharedPhotos.View(scale = 0.0001f, cx = 0.9f, cy = 0.1f), 2000, 1000, aw, ah)
        // Zoomed right out it is as wide as the room and shorter than it: up and down it is centred.
        assertEquals(0.5f, v.cy, 1e-4f)
        assertTrue(v.cx in 0.49f..0.51f)
    }
}
