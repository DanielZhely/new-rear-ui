package com.newrearui.launcher.rear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedPhotosTest {
    private val aw = 608f
    private val ah = 572f

    @Test fun `at first the whole picture is in its room, in the middle`() {
        val v = SharedPhotos.held(SharedPhotos.View(), 2000, 1000, aw, ah)
        assertEquals(aw / 2000f, v.scale, 1e-4f)
        assertEquals(0.5f, v.cx, 1e-4f)
        assertEquals(0.5f, v.cy, 1e-4f)
    }

    @Test fun `it zooms out no further than the whole picture, and in no further than eight times`() {
        val out = SharedPhotos.held(SharedPhotos.View(scale = 0.0001f), 2000, 1000, aw, ah)
        assertEquals(aw / 2000f, out.scale, 1e-4f)
        val into = SharedPhotos.held(SharedPhotos.View(scale = 999f), 2000, 1000, aw, ah)
        assertEquals(ah / 1000f * SharedPhotos.MAX_ZOOM, into.scale, 1e-3f)
    }

    @Test fun `it cannot be dragged past its own edge`() {
        val v = SharedPhotos.held(SharedPhotos.View(scale = 1f, cx = 0f, cy = 2f), 2000, 2000, aw, ah)
        // Half the room, in the picture's own measure, is as near an edge as its middle goes.
        assertEquals(aw / 2f / 2000f, v.cx, 1e-4f)
        assertEquals(1f - ah / 2f / 2000f, v.cy, 1e-4f)
    }

    @Test fun `narrower than the room, it stands in the middle of it`() {
        val v = SharedPhotos.held(SharedPhotos.View(scale = 0.0001f, cx = 0.9f, cy = 0.1f), 2000, 1000, aw, ah)
        // Zoomed right out it is as wide as the room and shorter than it: up and down it is centred.
        assertEquals(0.5f, v.cy, 1e-4f)
        assertTrue(v.cx in 0.49f..0.51f)
    }

    @Test fun `concurrent shares preserve a complete bounded index`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefix = "parallel-${System.nanoTime()}-"
        val workers = 4
        val each = SharedPhotos.MAX / workers + 2
        val ready = CountDownLatch(workers)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(workers)

        try {
            val tasks = (0 until workers).map { worker ->
                executor.submit {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    repeat(each) { item ->
                        val key = "$prefix$worker-$item"
                        SharedPhotos.add(context, SharedPhotos.Photo(key, "", text = key))
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            tasks.forEach { it.get(30, TimeUnit.SECONDS) }

            val photos = SharedPhotos.load(context).filter { it.key.startsWith(prefix) }
            assertEquals(SharedPhotos.MAX, photos.size)
            assertEquals(photos.size, photos.map { it.key }.toSet().size)
        } finally {
            start.countDown()
            executor.shutdownNow()
            SharedPhotos.load(context).filter { it.key.startsWith(prefix) }
                .forEach { SharedPhotos.remove(context, it.key) }
        }
    }
    @Test fun `shares at the same timestamp have independent keys and files`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val a = SharedPhotos.slot(context, 12345L)
        val b = SharedPhotos.slot(context, 12345L)
        org.junit.Assert.assertNotEquals(a.first, b.first)
        org.junit.Assert.assertNotEquals(a.second.path, b.second.path)
    }

    @Test fun `one damaged index entry does not erase the other shared cards`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val index = java.io.File(context.filesDir, "shared/index.json").apply { parentFile!!.mkdirs() }
        index.writeText("""[{"key":"good-1","path":"","text":"First"},null,{"path":""},{"key":"good-2","path":"","text":"Second"}]""")
        assertEquals(listOf("good-1", "good-2"), SharedPhotos.load(context).map { it.key })
    }

}
