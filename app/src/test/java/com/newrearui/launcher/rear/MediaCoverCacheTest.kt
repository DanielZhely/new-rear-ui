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

    @Test fun anUnreadableCoverNeverDisplaysThePreviousTrackAndCanRecover() {
        val cache = MediaCoverCache()
        val first = cache.read(source.path, 10L)!!
        val next = folder.newFile("next.jpg")
        next.writeText("incomplete")
        assertNull(cache.displayedFor(""))
        assertNull(cache.read(next.path, 20L))
        assertNull(cache.displayedFor(next.path))
        assertFalse(first.isRecycled)
        next.writeBytes(source.readBytes())
        assertNull(cache.read(next.path, 30L))
        assertNotNull(cache.read(next.path, 550L))
    }

    @Test fun removingTheOldFileDoesNotRemoveAnOutgoingSleeve() {
        val cache = MediaCoverCache()
        val file = source.copyTo(File(folder.root, "old.jpg"))
        val old = cache.read(file.path, 5L)!!
        file.delete()
        assertSame(old, cache.read(file.path, 1_000L))
        assertSame(old, cache.displayedFor(file.path))
        assertNull(cache.displayedFor("different.jpg"))
        assertNull(cache.read(""))
    }
}
