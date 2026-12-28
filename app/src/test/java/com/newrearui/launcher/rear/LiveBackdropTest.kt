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
    private fun backdrop() = ShellOverlay.CapturedBackdrop(
        android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888),
        android.graphics.RenderNode("test-sharp"), android.graphics.RenderNode("test-blur"),
        floatArrayOf(0.5f), 0.5f,
    )

    @Test fun aFrameThatArrivesBeforeTheRenderThreadWaitsRemainsPendingUntilConsumed() {
        val allowCapture = Semaphore(0)
        val delivered = Semaphore(0)
        val frames = List(2) { backdrop() }
        val calls = AtomicInteger()
        val feed = ShellOverlay.LiveBackdrop({
            allowCapture.acquire()
            frames[calls.getAndIncrement()]
        }, { delivered.release() })
        try {
            assertFalse(feed.advance())
            allowCapture.release()
            assertTrue(delivered.tryAcquire(2, TimeUnit.SECONDS))
            // Simulate arriving at the wait check after the one-shot notification.
            assertTrue(feed.hasPendingFrame)
            assertTrue(feed.advance())
            assertSame(frames[0], feed.current)
            assertFalse(feed.hasPendingFrame)
            allowCapture.release()
            assertTrue(delivered.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(feed.advance())
            assertSame(frames[1], feed.current)
        } finally {
            feed.close()
        }
        assertFalse(feed.hasPendingFrame)
        assertFalse(feed.advance())
    }

    @Test fun failedFrameKeepsTheLastGoodSourceUntilTheNextCapture() {
        val delivered = Semaphore(0)
        val retryStarted = Semaphore(0)
        val allowRetry = Semaphore(0)
        val frames = List(2) { backdrop() }
        val calls = AtomicInteger()
        val feed = ShellOverlay.LiveBackdrop({
            when (calls.incrementAndGet()) {
                1 -> frames[0]
                2 -> error("capture unavailable")
                3 -> {
                    retryStarted.release()
                    allowRetry.acquire()
                    frames[1]
                }
                else -> null
            }
        }, { delivered.release() })
        try {
            assertTrue(delivered.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(feed.advance())
            assertTrue(retryStarted.tryAcquire(2, TimeUnit.SECONDS))
            assertFalse(feed.hasPendingFrame)
            assertFalse(feed.advance())
            assertSame(frames[0], feed.current)
            allowRetry.release()
            assertTrue(delivered.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(feed.advance())
            assertSame(frames[1], feed.current)
        } finally {
            feed.close()
        }
    }

    @Test fun backdropCaptureRunsAtSmoothSixtyFpsCadence() {
        val wakes = Semaphore(0)
        val times = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val frames = List(3) { backdrop() }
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
