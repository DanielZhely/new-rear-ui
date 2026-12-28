package com.newrearui.launcher.service

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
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
    @After fun close() { watchers.forEach { it.stop() }; sessions.forEach { it.release() }; MediaNoticeArt.clear() }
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

    @Test fun `late media notification supplies art only for the current session and track`() {
        val session = MediaSession(context, "test").also { sessions += it }
        val controller = session.controller
        shadowOf(controller).setPackageName(context.packageName)
        shadowOf(controller).setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, "Now playing")
            .putString(MediaMetadata.METADATA_KEY_ART_URI, "content://missing.cover/12")
            .build())
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(controller)
        MediaWatcher(context, worker).also { watchers += it }.start()
        fun post(title: String, source: MediaSession) {
            val n = android.app.Notification.Builder(context, "media")
                .setContentTitle(title)
                .setStyle(android.app.Notification.MediaStyle().setMediaSession(source.sessionToken))
                .setLargeIcon(Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
                .build()
            val sbn = android.service.notification.StatusBarNotification(context.packageName, context.packageName,
                1, null, 1000, 0, 0, n, android.os.Process.myUserHandle(), 0L)
            MediaNoticeArt.post(sbn)
            shadowOf(Looper.getMainLooper()).idle()
            worker.runAll()
            shadowOf(Looper.getMainLooper()).idle()
        }
        post("Other song", session)
        assertTrue(lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_ART).isNullOrEmpty())
        post("Now playing", MediaSession(context, "other").also { sessions += it })
        assertTrue(lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_ART).isNullOrEmpty())
        post("Now playing", session)
        assertEquals("Now playing", lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_TITLE))
        val path = lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_ART)!!
        assertTrue(java.io.File(path).isFile)
        assertNotNull(android.graphics.BitmapFactory.decodeFile(path))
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

    @Test fun `stopping between cover encoding and main thread delivery leaves no orphan file`() {
        val session = MediaSession(context, "cover").also { sessions += it }
        shadowOf(session.controller).setMetadata(metadata("Last", true))
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(session.controller)
        val watcher = MediaWatcher(context, worker).also { watchers += it }
        watcher.start()
        worker.runAll()
        watcher.stop()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(context.filesDir.listFiles().orEmpty().none { it.name.startsWith("media-art-") })
    }

    @Test fun `playing session wins over a paused entry ahead of it`() {
        val manager = context.getSystemService(MediaSessionManager::class.java)
        for (i in 0..1) {
            val session = MediaSession(context, "player-$i").also { sessions += it }
            shadowOf(manager).addController(session.controller)
        }
        val ordered = manager.getActiveSessions(android.content.ComponentName(context, NotificationRelay::class.java))
        assertEquals(2, ordered.size)
        ordered.forEachIndexed { index, controller ->
            shadowOf(controller).setMetadata(metadata(if (index == 0) "Paused" else "Live", false))
            val state = if (index == 0) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
            shadowOf(controller).setPlaybackState(PlaybackState.Builder().setState(state, 0, 1f).build())
        }
        val watcher = MediaWatcher(context, worker).also { watchers += it }
        watcher.start()
        assertEquals("Live", lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_TITLE))
        watcher.command(RearActivity.MEDIA_SYNC)
        assertTrue(lastMedia().getBooleanExtra(RearActivity.EXTRA_MEDIA_PLAYING, false))
    }

    @Test fun `display-only metadata preserves subtitle instead of substituting album`() {
        val session = MediaSession(context, "display").also { sessions += it }
        shadowOf(session.controller).setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, "Song")
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, "Performer")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "Album")
            .build())
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(session.controller)
        MediaWatcher(context, worker).also { watchers += it }.start()
        assertEquals("Performer", lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_ARTIST))
    }

    @Test fun `media switch clears pending artwork and restores the current session without a sync request`() {
        val session = MediaSession(context, "test").also { sessions += it }
        shadowOf(session.controller).setMetadata(metadata("First", true))
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(session.controller)
        MediaWatcher(context, worker).also { watchers += it }.start()
        ConfigStore(context).update { it.copy(showMedia = false) }
        shadowOf(Looper.getMainLooper()).idle()
        worker.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(!lastMedia().getBooleanExtra(RearActivity.EXTRA_MEDIA_ACTIVE, true))
        assertTrue(lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_TITLE).isNullOrEmpty())
        assertTrue(lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_ART).isNullOrEmpty())
        ConfigStore(context).update { it.copy(showMedia = true) }
        shadowOf(Looper.getMainLooper()).idle()
        worker.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(lastMedia().getBooleanExtra(RearActivity.EXTRA_MEDIA_ACTIVE, false))
        assertTrue(java.io.File(lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_ART)!!).isFile)
    }

    @Test fun `a newer track with its own artwork wins while both writes are queued`() {
        val session = MediaSession(context, "test").also { sessions += it }
        shadowOf(session.controller).setMetadata(metadata("First", true))
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(session.controller)
        MediaWatcher(context, worker).also { watchers += it }.start()
        val second = metadata("Second", true)
        shadowOf(session.controller).setMetadata(second)
        shadowOf(session.controller).executeOnMetadataChanged(second)
        shadowOf(Looper.getMainLooper()).idle()
        worker.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Second", lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_TITLE))
        assertTrue(java.io.File(lastMedia().getStringExtra(RearActivity.EXTRA_MEDIA_ART)!!).isFile)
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
