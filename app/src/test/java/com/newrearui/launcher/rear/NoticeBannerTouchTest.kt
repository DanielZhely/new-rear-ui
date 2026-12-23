package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeBannerTouchTest {
    private val bounds = NoticeBannerTouch.Bounds(300f, 10f, 890f, 150f)

    @Test
    fun `a horizontal swipe on the banner dismisses and consumes the touch`() {
        val touch = NoticeBannerTouch()

        assertTrue(touch.feed(RearTouches.Down(500f, 60f, 0), bounds).consumed)
        val move = touch.feed(RearTouches.Move(590f, 70f, 20), bounds)
        assertEquals(90f, move.offsetX)
        assertEquals(0f, move.offsetY)
        assertFalse(move.dismiss)
        val veering = touch.feed(RearTouches.Move(620f, -200f, 30), bounds)
        assertEquals(120f, veering.offsetX)
        assertEquals(0f, veering.offsetY)
        val up = touch.feed(RearTouches.Up(620f, -200f, 40), bounds)
        assertTrue(up.consumed)
        assertTrue(up.dismiss)
        assertFalse(up.hide)
        assertFalse(touch.isActive)
    }

    @Test
    fun `an upward swipe follows a vertical path and leaves the notification in the shade`() {
        val touch = NoticeBannerTouch()

        assertFalse(touch.feed(RearTouches.Down(250f, 60f, 0), bounds).consumed)
        assertTrue(touch.feed(RearTouches.Down(500f, 60f, 10), bounds).consumed)
        val move = touch.feed(RearTouches.Move(510f, 15f, 20), bounds)
        assertEquals(0f, move.offsetX)
        assertEquals(-45f, move.offsetY)
        val up = touch.feed(RearTouches.Up(510f, 15f, 30), bounds)
        assertTrue(up.consumed)
        assertFalse(up.dismiss)
        assertTrue(up.hide)
    }

    @Test
    fun `vertical swipes down and short horizontal drags do not dismiss`() {
        val touch = NoticeBannerTouch()

        assertTrue(touch.feed(RearTouches.Down(500f, 60f, 0), bounds).consumed)
        assertFalse(touch.feed(RearTouches.Up(510f, 150f, 20), bounds).dismiss)

        assertTrue(touch.feed(RearTouches.Down(500f, 60f, 30), bounds).consumed)
        val short = touch.feed(RearTouches.Up(550f, 60f, 40), bounds)
        assertFalse(short.dismiss)
        assertFalse(short.hide)
    }
}
