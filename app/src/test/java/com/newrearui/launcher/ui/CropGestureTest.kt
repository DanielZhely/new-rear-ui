package com.newrearui.launcher.ui

import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CropGestureTest {
    private val region = RectF(0f, 0f, 904f, 572f)

    private fun drag(g: CropGesture, dx: Float, dy: Float) {
        val t = SystemClock.uptimeMillis()
        g.onTouch(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 400f, 300f, 0))
        g.onTouch(MotionEvent.obtain(t, t + 16, MotionEvent.ACTION_MOVE, 400f + dx, 300f + dy, 0))
        g.onTouch(MotionEvent.obtain(t, t + 32, MotionEvent.ACTION_UP, 400f + dx, 300f + dy, 0))
    }

    @Test fun `a drag moves the pan by its share of the hidden part`() {
        var changes = 0
        val g = CropGesture(ApplicationProvider.getApplicationContext(), { region }, { 1080 to 1920 }, { changes++ })
        // 1080x1920 covering 904x572 at zoom 1: 1607 tall, 517.5 hidden above and below.
        drag(g, 0f, 103.5f)
        assertEquals(0.2f, g.panY, 1e-3f)
        assertEquals(0f, g.panX, 1e-6f)          // no slack sideways: nothing to move
        assertEquals(1, changes)
    }

    @Test fun `the pan stops at the edge`() {
        val g = CropGesture(ApplicationProvider.getApplicationContext(), { region }, { 1080 to 1920 }, {})
        drag(g, 0f, 5000f)
        assertEquals(1f, g.panY, 1e-6f)
    }

    @Test fun `with nothing loaded a drag changes nothing`() {
        val g = CropGesture(ApplicationProvider.getApplicationContext(), { region }, { null }, {})
        drag(g, 50f, 50f)
        assertEquals(0f, g.panX, 0f); assertEquals(0f, g.panY, 0f)
    }
    private fun send(g: CropGesture, action: Int, time: Long, vararg points: Pair<Float, Float>, pointerIds: IntArray? = null) {
        val props = Array(points.size) { i -> MotionEvent.PointerProperties().apply { id = pointerIds?.get(i) ?: i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply { x = points[i].first; y = points[i].second; pressure = 1f; size = 1f } }
        val event = MotionEvent.obtain(0, time, action, points.size, props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { g.onTouch(event) } finally { event.recycle() }
    }

    @Test fun `lifting the primary pinch finger does not jump the picture under the remaining finger`() {
        val g = CropGesture(ApplicationProvider.getApplicationContext(), { region }, { 1080 to 1920 }, {})
        send(g, MotionEvent.ACTION_DOWN, 0, 100f to 100f)
        send(g, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 16, 100f to 100f, 500f to 100f)
        send(g, MotionEvent.ACTION_MOVE, 32, 50f to 100f, 550f to 100f)
        send(g, MotionEvent.ACTION_MOVE, 48, 0f to 100f, 600f to 100f)
        org.junit.Assert.assertTrue("test must actually pinch", g.zoom > 1f)
        val pan = g.panX
        send(g, MotionEvent.ACTION_POINTER_UP, 64, 0f to 100f, 600f to 100f)
        send(g, MotionEvent.ACTION_MOVE, 80, 600f to 100f, pointerIds = intArrayOf(1))
        assertEquals(pan, g.panX, 0.0001f)
    }

    @Test fun `a crop drag consumes displacement delivered only at lift`() {
        val g = CropGesture(ApplicationProvider.getApplicationContext(), { region }, { 1080 to 1920 }, {})
        send(g, MotionEvent.ACTION_DOWN, 0, 400f to 300f)
        send(g, MotionEvent.ACTION_UP, 32, 400f to 403.5f)
        assertEquals(0.2f, g.panY, 0.001f)
    }

}
