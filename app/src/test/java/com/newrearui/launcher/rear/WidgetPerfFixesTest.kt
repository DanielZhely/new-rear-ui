package com.newrearui.launcher.rear

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetPerfFixesTest {
    private class ManualScheduler : CoverDecodeScheduler {
        val tasks = mutableListOf<Pair<Long, Runnable>>()
        var now = 0L
        override fun schedule(delayMs: Long, task: Runnable) {
            tasks.add(now + delayMs to task)
        }
        fun runNext(): Boolean {
            val next = tasks.minByOrNull { it.first } ?: return false
            tasks.remove(next)
            now = next.first
            next.second.run()
            return true
        }
        fun runDue(limit: Long): Int {
            var ran = 0
            while (true) {
                val next = tasks.filter { it.first <= limit }.minByOrNull { it.first } ?: return ran
                tasks.remove(next)
                now = next.first
                next.second.run()
                ran++
            }
        }
    }

    private fun bitmap(): Bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)

    @Test fun coverDecodeIsDeferredAndPublishedWhenWorkerCompletes() {
        val scheduler = ManualScheduler()
        val expected = bitmap()
        val cache = MediaCoverCache(scheduler = scheduler, decoder = { _, _ -> expected })
        assertNull(cache.read("cover.jpg", 0L))
        assertEquals(1, scheduler.tasks.size)
        assertTrue(scheduler.runNext())
        assertSame(expected, cache.read("cover.jpg", 10L))
        assertSame(expected, cache.displayedFor("cover.jpg"))
        assertTrue(scheduler.tasks.isEmpty())
    }

    @Test fun staleDecodeIsNotPublishedAfterSourceChanges() {
        val scheduler = ManualScheduler()
        val oldBitmap = bitmap()
        val newBitmap = bitmap()
        val cache = MediaCoverCache(scheduler = scheduler, decoder = { source, _ ->
            if (source == "old.jpg") oldBitmap else newBitmap
        })
        assertNull(cache.read("old.jpg", 0L))
        assertNull(cache.read("new.jpg", 10L))
        assertEquals(2, scheduler.tasks.size)
        assertEquals(2, scheduler.runDue(1_000L))
        assertNull(cache.displayedFor("old.jpg"))
        assertSame(newBitmap, cache.displayedFor("new.jpg"))
        assertSame(newBitmap, cache.read("new.jpg", 20L))
    }

    @Test fun failedCoverSchedulesRetryOnWorkerWithoutRetryingOnEveryRead() {
        val scheduler = ManualScheduler()
        val expected = bitmap()
        var attempts = 0
        val cache = MediaCoverCache(scheduler = scheduler, decoder = { _, _ ->
            attempts++
            if (attempts == 1) null else expected
        })
        assertNull(cache.read("cover.jpg", 0L))
        assertEquals(1, scheduler.tasks.size)
        assertTrue(scheduler.runNext())
        assertEquals(1, attempts)
        assertEquals(1, scheduler.tasks.size)
        val retryDue = scheduler.tasks.single().first
        assertEquals(500L, retryDue)
        assertNull(cache.read("cover.jpg", 100L))
        assertNull(cache.read("cover.jpg", 400L))
        assertEquals(1, attempts)
        assertEquals(1, scheduler.tasks.size)
        assertEquals(1, scheduler.runDue(retryDue))
        assertEquals(2, attempts)
        assertSame(expected, cache.read("cover.jpg", 501L))
    }
}
