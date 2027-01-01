package com.newrearui.launcher.rear

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class CameraSwipeTest {
    @Test fun regionUsesTheRearDisplayAndExcludesThePullDownAndDrawerEdges() {
        for ((w, h) in listOf(904 to 572, 976 to 596)) {
            assertTrue(CameraMotion.inRegion(150f, h / 2f, w, h, 2.8125f))
            assertFalse(CameraMotion.inRegion(150f, 60f, w, h, 2.8125f))
            assertFalse(CameraMotion.inRegion(150f, h - 60f, w, h, 2.8125f))
            assertFalse(CameraMotion.inRegion(w / 2f, h / 2f, w, h, 2.8125f))
            assertEquals(.5f, CameraMotion.travel(200f + w / 2f, 200f, w), .001f)
        }
    }

    @Test fun releaseMatchesDistanceAndHorizontalVelocityBoundaries() {
        assertFalse(CameraMotion.commit(.5f, 1500f, 0f))
        assertTrue(CameraMotion.commit(.501f, 0f, 0f))
        assertTrue(CameraMotion.commit(.05f, 1501f, 10f))
        assertFalse(CameraMotion.commit(.3f, 1600f, -1800f))
        assertFalse(CameraMotion.commit(.3f, -2200f, 10f))
    }

    private class Fixture {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = View(activity).also {
            activity.setContentView(it)
            it.layout(0, 0, 904, 572)
        }
        var launches = 0
        var allowed = true
        val swipe = CameraSwipe(view, activity.window.decorView, { allowed }, { launches++ })
        fun feed(action: Int, x: Float, y: Float, time: Long): Boolean {
            val event = MotionEvent.obtain(100L, time, action, x, y, 0)
            return try { swipe.touch(event) } finally { event.recycle() }
        }
        fun pull() {
            assertFalse(feed(MotionEvent.ACTION_DOWN, 140f, 286f, 100L))
            assertTrue(feed(MotionEvent.ACTION_MOVE, 250f, 286f, 200L))
            assertTrue(feed(MotionEvent.ACTION_MOVE, 830f, 286f, 510L))
        }
        fun finish() = shadowOf(Looper.getMainLooper()).idleFor(850, TimeUnit.MILLISECONDS)
    }

    @Test fun longPullWaitsForFullScreenAndLaunchesExactlyOnce() = with(Fixture()) {
        pull()
        assertTrue(feed(MotionEvent.ACTION_UP, 830f, 286f, 600L))
        assertEquals(0, launches)
        finish()
        assertEquals(1, launches)
        finish()
        assertEquals(1, launches)
        swipe.clear()
    }

    @Test fun verticalGesturesAndTapsStayWithTheLauncher() = with(Fixture()) {
        assertFalse(feed(MotionEvent.ACTION_DOWN, 110f, 286f, 100L))
        assertFalse(feed(MotionEvent.ACTION_UP, 110f, 286f, 120L))
        assertFalse(feed(MotionEvent.ACTION_DOWN, 110f, 286f, 150L))
        assertFalse(feed(MotionEvent.ACTION_MOVE, 160f, 420f, 250L))
        assertFalse(swipe.pending)
        assertEquals(0, launches)
    }

    @Test fun realHomeDispatchCancelsTheOriginalTouchAndLaunchesCamera() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val home = RearDialView(activity)
        activity.setContentView(home)
        home.layout(0, 0, 976, 596)
        var launches = 0
        val swipe = CameraSwipe(home, activity.window.decorView, home::canSwipeToCamera) {
            launches++
        }
        fun dispatch(action: Int, x: Float, time: Long) {
            val event = MotionEvent.obtain(100L, time, action, x, 298f, 0)
            try {
                if (!swipe.touch(event)) home.dispatchTouchEvent(event)
            } finally { event.recycle() }
        }
        assertTrue(home.canSwipeToCamera())
        dispatch(MotionEvent.ACTION_DOWN, 155f, 100L)
        dispatch(MotionEvent.ACTION_MOVE, 190f, 130L)
        dispatch(MotionEvent.ACTION_MOVE, 281f, 180L)
        dispatch(MotionEvent.ACTION_MOVE, 908f, 450L)
        dispatch(MotionEvent.ACTION_UP, 908f, 510L)
        shadowOf(Looper.getMainLooper()).idleFor(850, TimeUnit.MILLISECONDS)
        assertEquals(1, launches)
        swipe.clear()
        activity.finish()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun placeholderFitsTheRearScreenWithTheShutterAndAlbumInTheirOwnCorners() {
        for ((width, height) in listOf(904 to 572, 976 to 596)) {
            val preview = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            CameraPlate(450f / 160f, 97f).draw(Canvas(preview), width.toFloat(), height.toFloat())
            assertEquals(Color.TRANSPARENT, preview.getPixel(0, 0))
            assertEquals(Color.BLACK, preview.getPixel(width / 2, height / 2))
            assertEquals(Color.WHITE, preview.getPixel(width - 97, height - 95))
            assertEquals(Color.WHITE, preview.getPixel(width - 81, 76))
            assertEquals(Color.BLACK, preview.getPixel(width - 97, height / 2))
            preview.recycle()
        }
    }

    @Test fun releaseBelowHalfWayCancelsAndAllowsTheNextSwipe() = with(Fixture()) {
        feed(MotionEvent.ACTION_DOWN, 140f, 286f, 100L)
        feed(MotionEvent.ACTION_MOVE, 255f, 286f, 300L)
        feed(MotionEvent.ACTION_MOVE, 360f, 286f, 600L)
        feed(MotionEvent.ACTION_UP, 360f, 286f, 950L)
        finish()
        assertEquals(0, launches)
        assertFalse(swipe.pending)
        assertFalse(feed(MotionEvent.ACTION_DOWN, 120f, 260f, 1200L))
        assertTrue(swipe.pending)
        swipe.clear()
    }

    @Test fun releasePastHalfStartsTheCameraBeforeThePlateFinishesItsSpring() = with(Fixture()) {
        pull()
        assertTrue(feed(MotionEvent.ACTION_UP, 830f, 286f, 600L))
        shadowOf(Looper.getMainLooper()).idleFor(160, TimeUnit.MILLISECONDS)
        assertEquals(1, launches)
        finish()
        assertEquals(1, launches)
        swipe.clear()
    }

    @Test fun flickCoalescedIntoDownAndUpStillOpensOnce() = with(Fixture()) {
        assertFalse(feed(MotionEvent.ACTION_DOWN, 140f, 286f, 100L))
        assertTrue(feed(MotionEvent.ACTION_UP, 340f, 294f, 160L))
        finish()
        assertEquals(1, launches)
        swipe.clear()
    }

    @Test fun cancelledTouchAndLockDuringLaunchNeverOpenCamera() = with(Fixture()) {
        pull()
        feed(MotionEvent.ACTION_CANCEL, 830f, 286f, 620L)
        finish()
        assertEquals(0, launches)
        view.layout(0, 0, 904, 572)
        pull()
        feed(MotionEvent.ACTION_UP, 830f, 286f, 620L)
        allowed = false
        finish()
        assertFalse(swipe.pending)
        assertEquals(0, launches)
    }
}
