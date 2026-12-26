package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SideSlideTest {
    private val w = 904f

    @Test fun `the panel follows a finger moving left, and comes in past half way`() {
        val s = SideSlide(w)
        s.grab(800f, 0)
        assertEquals(0.25f, s.drag(800f - w / 4, 300), 1e-3f)
        s.drag(800f - w * 0.6f, 600)
        s.release(800f - w * 0.6f, 600 + SheetMotion.STILL_MS + 50)
        assertTrue(s.heading)
        assertEquals(1f, s.at(100_000), 1e-3f)
        assertFalse(s.settling)
    }

    @Test fun `short of half way it goes back, unless it was flicked`() {
        val s = SideSlide(w)
        s.grab(800f, 0)
        s.drag(800f - w * 0.3f, 600)
        s.release(800f - w * 0.3f, 600 + SheetMotion.STILL_MS + 50)
        assertFalse(s.heading)
        assertEquals(0f, s.at(100_000), 1e-3f)
        val f = SideSlide(w)
        f.grab(800f, 0); f.drag(780f, 10); f.drag(740f, 20)
        f.release(740f, 25)
        assertTrue(f.heading)
    }

    @Test fun `in, a finger moving right takes it out again`() {
        val s = SideSlide(w)
        s.show(true, 0); s.at(100_000)
        s.grab(200f, 100_000)
        assertEquals(0.5f, s.drag(200f + w / 2, 100_300), 1e-3f)
        s.drag(200f + w * 0.7f, 100_600)
        s.release(200f + w * 0.7f, 100_600 + SheetMotion.STILL_MS + 50)
        assertFalse(s.heading)
    }
}
