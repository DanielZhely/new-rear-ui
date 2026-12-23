package com.newrearui.launcher.service

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.rear.RearActivity
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class MediaWatcherTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val worker = QueuedExecutor()
    private val watchers = mutableListOf<MediaWatcher>()
    private val sessions = mutableListOf<MediaSession>()
    @After fun close() { watchers.forEach { it.stop() }; sessions.forEach { it.release() } }
    private fun metadata(title: String, cover: Boolean) = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
        .putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist")
        .putLong(MediaMetadata.METADATA_KEY_DURATION, 120000)
        .apply { if (cover) putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)) }
        .build()
    private fun lastMedia() = shadowOf(context.applicationContext as android.app.Application)
        .broadcastIntents.last { it.action == RearActivity.ACTION_MEDIA }

    @Before fun configure() {
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).clearControllers()
        ConfigStore(context).save(PanelConfig(showMedia = true, showLyrics = false))
        java.io.File(context.filesDir, "media-art.png").writeText("previous track")
    }

    @Test fun `an old artwork write cannot publish the previous track over a newer one`() {
        val session = MediaSession(context, "test").also { sessions += it }
        shadowOf(session.controller).setMetadata(metadata("First", true))
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(session.controller)
        val watcher = MediaWatcher(context, worker).also { watchers += it }
        watcher.start()
        val second = metadata("Second", false)
        shadowOf(session.controller).setMetadata(second)
        shadowOf(session.controller).executeOnMetadataChanged(second)
        shadowOf(Looper.getMainLooper()).idle()
        worker.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Second", lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_TITLE))
        assertTrue(lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_ART).isNullOrEmpty())
        watcher.stop()
        session.release()
    }

    @Test fun `an update while artwork is pending never reuses the previous file`() {
        val session = MediaSession(context, "test").also { sessions += it }
        shadowOf(session.controller).setMetadata(metadata("First", true))
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(session.controller)
        val watcher = MediaWatcher(context, worker).also { watchers += it }
        watcher.start()
        watcher.command(RearActivity.MEDIA_SYNC)
        assertEquals("First", lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_TITLE))
        assertTrue(lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_ART).isNullOrEmpty())
        watcher.stop()
        session.release()
    }

    @Test fun `stopping the watcher drops pending work and later sync requests`() {
        val session = MediaSession(context, "test").also { sessions += it }
        shadowOf(session.controller).setMetadata(metadata("First", true))
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(session.controller)
        val watcher = MediaWatcher(context, worker).also { watchers += it }
        watcher.start()
        watcher.stop()
        val count = shadowOf(context.applicationContext as android.app.Application).broadcastIntents.size
        watcher.command(RearActivity.MEDIA_SYNC)
        worker.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(count, shadowOf(context.applicationContext as android.app.Application).broadcastIntents.size)
        assertTrue(worker.isShutdown)
    }

    private class QueuedExecutor : AbstractExecutorService() {
        private val queue = ArrayDeque<Runnable>()
        private var stopped = false
        override fun execute(command: Runnable) { check(!stopped); queue.add(command) }
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> { stopped = true; return queue.toMutableList().also { queue.clear() } }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && queue.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }
}
