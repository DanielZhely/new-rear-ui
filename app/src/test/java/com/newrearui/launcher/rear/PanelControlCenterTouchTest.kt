package com.newrearui.launcher.rear

import android.content.Context
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.Panel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PanelControlCenterTouchTest {
    @Test fun `the clock panel also honors a pull delivered in the lift frame`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val view = RearDialView(context)
        view.measure(View.MeasureSpec.makeMeasureSpec(Panel.WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(Panel.HEIGHT, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, Panel.WIDTH, Panel.HEIGHT)
        fun touch(action: Int, x: Float, y: Float, at: Long) {
            MotionEvent.obtain(1000L, at, action, x, y, 0).let { event ->
                try { view.onTouchEvent(event) } finally { event.recycle() }
            }
        }
        touch(MotionEvent.ACTION_DOWN, 800f, 10f, 1000L)
        touch(MotionEvent.ACTION_UP, 800f, 260f, 1100L)
        assertTrue(view.controlCenterUp)
    }
}
