package com.newrearui.launcher.rear

import org.junit.Assert.*
import org.junit.Test

class CameraCloseTest {
    @Test fun blurLiftsWithTheCoverAndTakesAtLeastTheMinimumTime() {
        assertEquals(1f, CameraClose.blurAlpha(.7f, .7f, 0L), 0f)
        assertEquals(.5f, CameraClose.blurAlpha(.85f, .7f, 1_000L), .001f)
        assertEquals(0f, CameraClose.blurAlpha(1f, .7f, CameraClose.BLUR_FADE_MS.toLong()), 0f)
        // The cover hides faster than the fade: it keeps fading on time, never before.
        val fast = CameraClose.blurAlpha(1f, .7f, 0L)
        assertEquals(1f, fast, 0f)
        assertEquals(.5f, CameraClose.blurAlpha(1f, .7f, (CameraClose.BLUR_FADE_MS / 2).toLong()), .001f)
        // The cover moves slowly: the fade waits for it rather than finishing early.
        assertEquals(.5f, CameraClose.blurAlpha(.85f, .7f, 10_000L), .001f)
        // A panel that only comes up once the cover is gone fades on time alone.
        assertEquals(1f, CameraClose.blurAlpha(1f, 1f, 0L), 0f)
        assertEquals(.5f, CameraClose.blurAlpha(1f, 1f, (CameraClose.BLUR_FADE_MS / 2).toLong()), .001f)
        assertEquals(0f, CameraClose.blurAlpha(1f, 1f, CameraClose.BLUR_FADE_MS.toLong()), 0f)
    }

    @Test fun smoothIsMonotonicAndPinnedAtTheEnds() {
        assertEquals(0f, CameraClose.smooth(0f), 0f)
        assertEquals(1f, CameraClose.smooth(1f), 0f)
        assertEquals(0f, CameraClose.smooth(-1f), 0f)
        assertEquals(1f, CameraClose.smooth(2f), 0f)
        var last = -1f
        for (i in 0..100) {
            val v = CameraClose.smooth(i / 100f)
            assertTrue(v >= last)
            last = v
        }
    }

    @Test fun cancelFadeStartsOpaqueAndEndsClear() {
        assertEquals(1f, CameraClose.cancelAlpha(0L), 0f)
        assertEquals(0f, CameraClose.cancelAlpha(CameraClose.CANCEL_FADE_MS.toLong()), 0f)
        assertEquals(0f, CameraClose.cancelAlpha(10_000L), 0f)
        assertTrue(CameraClose.cancelAlpha(40L) < 1f)
        assertTrue(CameraClose.cancelAlpha(40L) > CameraClose.cancelAlpha(110L))
    }

    @Test fun revealFadesFromTheCurrentAlphaAndEndsLive() {
        assertEquals(1f, CameraClose.fadeAlpha(1f, 0L), 0f)
        assertEquals(0f, CameraClose.fadeAlpha(1f, CameraClose.REVEAL_MS.toLong()), 0f)
        assertEquals(0f, CameraClose.fadeAlpha(1f, 10_000L), 0f)
        assertTrue(CameraClose.fadeAlpha(1f, 60L) < 1f)
        assertTrue(CameraClose.fadeAlpha(1f, 60L) > CameraClose.fadeAlpha(1f, 200L))
        assertEquals(.5f, CameraClose.fadeAlpha(.5f, 0L), 0f)
        assertEquals(0f, CameraClose.fadeAlpha(.5f, (CameraClose.REVEAL_MS / 2).toLong()), 0f)
        assertEquals(0f, CameraClose.fadeAlpha(0f, 0L), 0f)
    }
}
