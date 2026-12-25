package com.newrearui.launcher.rear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.Panel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PanelControlCenterTouchTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun panel() = RearDialView(context).apply {
        measure(View.MeasureSpec.makeMeasureSpec(Panel.WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(Panel.HEIGHT, View.MeasureSpec.EXACTLY))
        layout(0, 0, Panel.WIDTH, Panel.HEIGHT)
    }

    private fun touch(view: RearDialView, action: Int, x: Float, y: Float, at: Long = SystemClock.uptimeMillis()) {
        MotionEvent.obtain(at, at, action, x, y, 0).let { event ->
            try { view.onTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun RearDialView.frame() =
        draw(Canvas(Bitmap.createBitmap(Panel.WIDTH, Panel.HEIGHT, Bitmap.Config.ARGB_8888)))

    private fun RearDialView.animating(): Boolean =
        RearDialView::class.java.getDeclaredField("animating").apply { isAccessible = true }.getBoolean(this)

    private fun RearDialView.controlCenterAnimating(): Boolean =
        RearDialView::class.java.getDeclaredMethod("controlCenterAnimating", Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(this, SystemClock.uptimeMillis()) as Boolean

    private fun RearDialView.progress(now: Long = SystemClock.uptimeMillis()): Float =
        RearDialView::class.java.getDeclaredMethod("controlCenterProgress", Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(this, now) as Float

    @Test fun `the clock panel also honors a pull delivered in the lift frame`() {
        val view = panel()
        touch(view, MotionEvent.ACTION_DOWN, 800f, 10f, 1000L)
        touch(view, MotionEvent.ACTION_UP, 800f, 260f, 1100L)
        assertTrue(view.controlCenterUp)
    }

    @Test fun `a quick pull settles open instead of freezing at its last position`() {
        val view = panel()
        touch(view, MotionEvent.ACTION_DOWN, 800f, 10f)
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        touch(view, MotionEvent.ACTION_UP, 800f, 130f)
        // The lift-carried drag must count, not collapse to the release base.
        val released = view.progress()
        assertTrue("release progress should follow the finger, got $released", released > 0.2f)
        view.frame()
        assertTrue("an opening settle must schedule the next frame", view.animating())
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        view.frame()
        assertEquals(1f, view.progress(), 0.001f)
        assertFalse("settled open should stop requesting control-centre frames", view.controlCenterAnimating())
    }

    @Test fun `a drag close settles shut instead of freezing mid-close`() {
        val view = panel()
        view.openControlCenter()
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        view.frame()
        assertEquals(1f, view.progress(), 0.001f)

        touch(view, MotionEvent.ACTION_DOWN, 850f, 520f)
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        touch(view, MotionEvent.ACTION_MOVE, 850f, 470f)
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        touch(view, MotionEvent.ACTION_MOVE, 850f, 200f)
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        touch(view, MotionEvent.ACTION_UP, 850f, 200f)
        view.frame()
        assertTrue("a closing settle must schedule the next frame", view.animating())
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        view.frame()
        assertEquals(0f, view.progress(), 0.001f)
        assertFalse("settled shut should stop requesting control-centre frames", view.controlCenterAnimating())
        assertFalse(view.controlCenterUp)
    }

    @Test fun `tapping while opening resumes the settle rather than sticking it`() {
        val view = panel()
        touch(view, MotionEvent.ACTION_DOWN, 800f, 10f)
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        touch(view, MotionEvent.ACTION_UP, 800f, 130f)
        // Interrupt the opening settle with a tap.
        touch(view, MotionEvent.ACTION_DOWN, 880f, 550f)
        val caught = view.progress()
        assertTrue("expected to catch mid-open, got $caught", caught > 0.1f && caught < 0.95f)
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        touch(view, MotionEvent.ACTION_UP, 880f, 550f)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1_000))
        view.frame()
        assertEquals(1f, view.progress(), 0.001f)
    }
}
