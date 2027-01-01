package com.newrearui.launcher.rear

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaCoverCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val source = File("src/main/res/raw/preview_cover.jpg")

    private class TestScheduler : CoverDecodeScheduler {
        private var now = 0L
        private val delayed = mutableListOf<Pair<Long, Runnable>>()
        override fun schedule(delayMs: Long, task: Runnable) {
            if (delayMs <= 0L) {
                task.run()
            } else {
                delayed.add(now + delayMs to task)
            }
        }
        fun advanceTo(target: Long) {
            now = target
            while (true) {
                val next = delayed.minByOrNull { it.first } ?: return
                if (next.first > now) return
                delayed.remove(next)
                next.second.run()
            }
        }
    }

    @Test fun anUnreadableCoverNeverDisplaysThePreviousTrackAndCanRecover() {
        val scheduler = TestScheduler()
        val cache = MediaCoverCache(scheduler = scheduler)
        val first = cache.read(source.path, 10L)!!
        val next = folder.newFile("next.jpg")
        next.writeText("incomplete")
        assertNull(cache.displayedFor(""))
        assertNull(cache.read(next.path, 20L))
        assertNull(cache.displayedFor(next.path))
        assertFalse(first.isRecycled)
        next.writeBytes(source.readBytes())
        assertNull(cache.read(next.path, 30L))
        scheduler.advanceTo(600L)
        assertNotNull(cache.read(next.path, 550L))
    }

    @Test fun removingTheOldFileDoesNotRemoveAnOutgoingSleeve() {
        val cache = MediaCoverCache(scheduler = TestScheduler())
        val file = source.copyTo(File(folder.root, "old.jpg"))
        val old = cache.read(file.path, 5L)!!
        file.delete()
        assertSame(old, cache.read(file.path, 1_000L))
        assertSame(old, cache.displayedFor(file.path))
        assertNull(cache.displayedFor("different.jpg"))
        assertNull(cache.read(""))
    }

    @Test fun asyncDecodeNotifiesCallbackAndRecyclesSupersededBitmap() {
        val queued = mutableListOf<Runnable>()
        val manualScheduler = CoverDecodeScheduler { _, task -> queued.add(task) }
        var decodedCalls = 0
        val decodedBitmaps = mutableMapOf<String, android.graphics.Bitmap>()
        lateinit var cache: MediaCoverCache
        cache = MediaCoverCache(
            scheduler = manualScheduler,
            decoder = { path, _ ->
                if (path == "/track1.jpg") {
                    // Simulate skipping to track2 while track1 is mid-decode.
                    cache.read("/track2.jpg", 20L)
                }
                android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
                    .also { decodedBitmaps[path] = it }
            },
            onDecoded = { decodedCalls++ },
        )

        assertNull(cache.read("/track1.jpg", 10L))
        assertEquals(1, queued.size)

        // Track1 decode runs, mid-flight switches to track2, then finishes stale -> must recycle and NOT fire onDecoded.
        queued[0].run()
        assertEquals(2, queued.size)
        assertEquals(0, decodedCalls)
        assertTrue(decodedBitmaps["/track1.jpg"]!!.isRecycled)

        // Track2 decode finishes current -> must store and fire onDecoded.
        queued[1].run()
        assertEquals(1, decodedCalls)
        assertFalse(decodedBitmaps["/track2.jpg"]!!.isRecycled)
        assertSame(decodedBitmaps["/track2.jpg"], cache.displayedFor("/track2.jpg"))
    }
}
