package com.newrearui.launcher.rear

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
        }, { delivered.release() }, refreshMs = 20L)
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
        }, { delivered.release() }, refreshMs = 20L)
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

    @Test fun backdropCaptureIsPacedByTheIdleRefreshNotSixtyFramesASecond() {
        val wakes = Semaphore(0)
        val times = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val feed = ShellOverlay.LiveBackdrop({
            times += System.nanoTime()
            backdrop()
        }, { wakes.release() }, refreshMs = 120L)
        try {
            assertTrue(wakes.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(feed.advance())
            assertTrue(wakes.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(feed.advance())
            assertTrue(wakes.tryAcquire(2, TimeUnit.SECONDS))
            val ms = TimeUnit.NANOSECONDS.toMillis(times[2] - times[0])
            assertTrue("captures must wait for the idle refresh, not run at the frame rate (was $ms ms)", ms >= 200)
        } finally {
            feed.close()
        }
    }

    @Test fun backdropCapturePausesWhileTheOverlayAnimatesAndResumesWhenItSettles() {
        val wakes = Semaphore(0)
        val busy = AtomicBoolean(true)
        val calls = AtomicInteger()
        val feed = ShellOverlay.LiveBackdrop({
            calls.incrementAndGet()
            backdrop()
        }, { wakes.release() }, isBusy = { busy.get() }, refreshMs = 20L)
        try {
            // The first frame is captured even while animating, so glass has a source at once.
            assertTrue(wakes.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(feed.advance())
            assertFalse("no capture while the overlay animates", wakes.tryAcquire(250, TimeUnit.MILLISECONDS))
            assertEquals(1, calls.get())
            busy.set(false)
            assertTrue("capture resumes when the overlay settles", wakes.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(feed.advance())
            assertEquals(2, calls.get())
        } finally {
            feed.close()
        }
    }

    @Test fun defaultCadenceIsOncePerSecondAndNeverWhileBusyOrPending() {
        assertEquals(1_000L, BackdropCadence.REFRESH_MS)
        assertTrue(BackdropCadence.due(false, 0L, 0L, ready = false, busy = false))
        assertFalse(BackdropCadence.due(false, 0L, 0L, ready = false, busy = true))
        assertFalse(BackdropCadence.due(true, 1_000L, 1_999L, ready = false, busy = false))
        assertTrue(BackdropCadence.due(true, 1_000L, 2_000L, ready = false, busy = false))
        assertFalse(BackdropCadence.due(true, 1_000L, 2_500L, ready = true, busy = false))
        assertFalse(BackdropCadence.due(true, 1_000L, 2_500L, ready = false, busy = true))
        assertEquals(0L, BackdropCadence.waitMs(false, 0L, 0L, ready = false, busy = false))
        assertEquals(50L, BackdropCadence.waitMs(true, 1_000L, 1_950L, ready = false, busy = false))
        assertEquals(BackdropCadence.POLL_MS, BackdropCadence.waitMs(true, 1_000L, 1_000L, ready = false, busy = false))
        assertEquals(BackdropCadence.POLL_MS, BackdropCadence.waitMs(true, 1_000L, 2_500L, ready = true, busy = false))
        assertEquals(BackdropCadence.POLL_MS, BackdropCadence.waitMs(true, 1_000L, 2_500L, ready = false, busy = true))
    }
}
