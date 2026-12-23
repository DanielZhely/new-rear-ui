package com.newrearui.launcher.ui.video

import android.content.Context
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrimBarTest {
    @Test fun `the handles consume movement delivered only with the finger lift`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val bar = TrimBar(context)
        fun field(name: String, value: Long) {
            TrimBar::class.java.getDeclaredField(name).apply { isAccessible = true }.setLong(bar, value)
        }
        field("duration", 10000); field("startMs", 0); field("endMs", 5000)
        bar.layout(0, 0, 1000, 100)
        var selected: Pair<Long, Long>? = null
        bar.onRange = { s, e -> selected = s to e }
        fun touch(action: Int, x: Float) {
            val event = MotionEvent.obtain(0, 20, action, x, 50f, 0)
            try { bar.onTouchEvent(event) } finally { event.recycle() }
        }
        // A parent is needed only for the interception request made by a real handle press.
        android.widget.FrameLayout(context).addView(bar)
        touch(MotionEvent.ACTION_DOWN, 6f * context.resources.displayMetrics.density)
        touch(MotionEvent.ACTION_UP, 220f)
        assertNotNull(selected)
        assertTrue("lift must move the selected start", selected!!.first > 1000)
        assertEquals(5000L, selected!!.second)
    }
}
