package com.newrearui.launcher.rear

import org.junit.Assert.*
import org.junit.Test

class CameraEdgeDragTest {
    private fun edge() = CameraEdgeDrag(RearTouches.Down(897f, 280f, 0L))

    @Test fun shortDragTracksAndReturnsToCamera() = with(edge()) {
        assertFalse(feed(RearTouches.Move(890f, 279f, 20L)))
        assertTrue(feed(RearTouches.Move(680f, 282f, 520L)))
        assertEquals(.22f, travel, .01f)
        assertFalse(feed(RearTouches.Up(695f, 282f, 780L)))
        assertTrue(released)
        assertFalse(close)
    }

    @Test fun longDragCommitsOnceOnRelease() = with(edge()) {
        assertTrue(feed(RearTouches.Move(280f, 284f, 850L)))
        assertFalse(close)
        assertFalse(feed(RearTouches.Up(165f, 286f, 1030L)))
        assertTrue(close)
        assertTrue(released)
        assertFalse(feed(RearTouches.Up(895f, 286f, 1040L)))
        assertTrue(close)
    }

    @Test fun quickHorizontalFlickCanCloseButReversingOrHoldingCancels() {
        for (end in listOf(RearTouches.Up(730f, 280f, 79L), RearTouches.Up(855f, 280f, 79L),
            RearTouches.Up(745f, 280f, 360L))) {
            val drag = edge()
            drag.feed(RearTouches.Move(745f, 280f, 69L))
            drag.feed(end)
            assertEquals(end.x == 730f, drag.close)
            if (drag.close) assertTrue(drag.releaseVelocity > 0f)
            else assertEquals(0f, drag.releaseVelocity, 0f)
        }
    }

    @Test fun verticalMotionAndLostContactCannotCommitEvenAfterLargeMoves() {
        val diagonal = edge()
        assertFalse(diagonal.feed(RearTouches.Move(879f, 180f, 35L)))
        assertFalse(diagonal.feed(RearTouches.Up(100f, 210f, 410L)))
        assertFalse(diagonal.close)
        val dropped = edge()
        dropped.feed(RearTouches.Move(130f, 280f, 420L))
        dropped.cancel()
        assertTrue(dropped.released)
        assertFalse(dropped.close)
    }
}
