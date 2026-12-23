package com.newrearui.launcher.rear

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class LiveBackdropTest {
    @Test fun failedFrameClearsOldSourceAndAllowsNextCapture() {
        val wakes = Semaphore(0)
        val calls = AtomicInteger()
        val feed = ShellOverlay.LiveBackdrop({
            if (calls.incrementAndGet() == 1) error("capture unavailable")
            null
        }, { wakes.release() })
        try {
            assertTrue(wakes.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(feed.advance())
            assertNull(feed.current)
            assertTrue(wakes.tryAcquire(2, TimeUnit.SECONDS))
            assertEquals(2, calls.get())
            assertTrue(feed.advance())
        } finally {
            feed.close()
        }
    }
    @Test fun backdropCaptureRunsAtSmoothSixtyFpsCadence() {
        val wakes = Semaphore(0)
        val times = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val frames = List(3) {
            ShellOverlay.CapturedBackdrop(
                android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888),
                android.graphics.RenderNode("test-sharp"), android.graphics.RenderNode("test-blur"),
                floatArrayOf(0.5f), 0.5f,
            )
        }
        val calls = AtomicInteger()
        val feed = ShellOverlay.LiveBackdrop({
            val i = calls.getAndIncrement()
            if (i < frames.size) { times += System.nanoTime(); frames[i] } else null
        }, { wakes.release() })
        try {
            assertTrue(wakes.tryAcquire(2, TimeUnit.SECONDS))
            feed.advance()
            assertTrue(wakes.tryAcquire(2, TimeUnit.SECONDS))
            feed.advance()
            assertTrue(wakes.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(TimeUnit.NANOSECONDS.toMillis(times[2] - times[0]) <= 150)
        } finally { feed.close() }
    }

}
