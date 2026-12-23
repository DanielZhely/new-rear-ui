package com.newrearui.launcher.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.util.Log
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.rear.RearActivity

/**
 * Watches whatever is playing and tells the panel about it.
 *
 * Costs no new permission. MediaSessionManager will hand an app the active sessions only
 * if it holds notification-listener access — which this app already asks for, to mirror
 * notifications — and the same NotificationRelay component is what authorises it. Without
 * that grant this quietly does nothing, which is the correct behaviour rather than a
 * degraded one: the media row is a bonus on top of a permission granted for something
 * else.
 *
 * The controller is held in the MAIN process because that is where the listener lives.
 * The panel runs in `:rear` and only ever receives text — it has no session, no
 * controller, and no way to send a transport command itself, which is why taps come back
 * the other way as a broadcast.
 */
class MediaWatcher(
    private val context: Context,
    private val io: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor(),
) {

    @Volatile private var stopped = false
    private var manager: MediaSessionManager? = null
    private var controller: MediaController? = null
    private val lyricsLock = Any()
    @Volatile private var lyricsGeneration = 0L
    @Volatile private var lyricsEnabled = false
    private var stopConfigWatch: (() -> Unit)? = null

    private val listener = MediaSessionManager.OnActiveSessionsChangedListener { sessions ->
        adopt(sessions?.firstOrNull())
    }

    /**
     * Metadata and playback state arrive separately and either can change alone — a
     * track advancing sends metadata, a pause sends state — so both push the same
     * update rather than each maintaining half of one.
     */
    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = publish()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onSessionDestroyed() = adopt(null)
    }

    fun start() {
        if (stopped) return
        val config = ConfigStore(context)
        lyricsEnabled = config.load().showLyrics
        if (stopConfigWatch == null) stopConfigWatch = config.listen {
            val enabled = config.load().showLyrics
            if (enabled != lyricsEnabled) {
                lyricsEnabled = enabled
                if (enabled) handler.post { publish() } else disableLyrics()
            }
        }
        val mgr = context.getSystemService(MediaSessionManager::class.java) ?: return
        val relay = ComponentName(context, NotificationRelay::class.java)
        // Throws SecurityException when notification access has not been granted, which
        // is an ordinary state rather than a fault — the feature simply is not available
        // yet, and saying so once is more use than a crash.
        val sessions = try {
            mgr.getActiveSessions(relay).also {
                mgr.addOnActiveSessionsChangedListener(listener, relay)
            }
        } catch (e: SecurityException) {
            Log.i(TAG, "no notification access, so no media controls: ${e.message}")
            return
        }
        manager = mgr
        adopt(sessions.firstOrNull())
    }

    fun stop() {
        stopped = true
        lyricsEnabled = false
        synchronized(lyricsLock) { lyricsGeneration++ }
        handler.removeCallbacksAndMessages(null)
        lyricsPending = null
        pending = null
        artPath?.let { runCatching { java.io.File(it).delete() } }
        artPath = null
        artKey = null
        staleArtFiles.forEach { runCatching { it.delete() } }
        staleArtFiles.clear()
        io.shutdownNow()
        stopConfigWatch?.invoke()
        stopConfigWatch = null
        manager?.removeOnActiveSessionsChangedListener(listener)
        controller?.unregisterCallback(callback)
        controller = null
        manager = null
    }

    /** Send a transport command to whatever is playing, or answer a sync request. */
    fun command(action: String) {
        if (stopped) return
        // Answered even with no controller, and BEFORE the transport is resolved: a
        // panel asking what is playing when nothing is deserves the answer "nothing",
        // which is what tells it to keep the artwork.
        if (action == RearActivity.MEDIA_SYNC) {
            // Re-read rather than trusting what we hold. The listener can be rebound by
            // the system at any time, and a sync is exactly when it is worth paying for
            // a fresh look.
            runCatching {
                // A SYNC WITH NO MANAGER STARTS ONE, rather than giving up.
                //
                // This used to return here, and that made the one command whose whole job
                // is recovery unable to recover from the state most worth recovering from.
                // If start() ran before notification access existed — or threw, or the
                // service came up in an order where the grant was not yet visible — the
                // manager is null for the life of the process, every sync is a no-op, and
                // the panel shows the maker's mark over a playing track until the app is
                // force-stopped. Seen exactly that way: eighty seconds of a recording with
                // no music on it, fixed by killing the app.
                if (manager == null) start()
                val mgr = manager ?: return@runCatching
                adopt(mgr.getActiveSessions(
                    ComponentName(context, NotificationRelay::class.java)).firstOrNull())
            }
            publish()
            return
        }
        val transport = controller?.transportControls ?: return
        // The one command carrying a value — see RearActivity.MEDIA_SEEK.
        if (action.startsWith(RearActivity.MEDIA_SEEK + ":")) {
            val to = action.substringAfter(':').toLongOrNull() ?: return
            // Sent whatever the session advertises. ACTION_SEEK_TO is widely under-declared
            // — players that seek perfectly well leave it out of their action mask — so
            // refusing on the flag would disable scrubbing for apps that support it. A
            // player that genuinely cannot seek ignores this, and the panel's preview
            // falls back to the real position the moment it next reports one.
            transport.seekTo(to.coerceAtLeast(0L))
            // Publish at once so the panel hears the new position from the player rather
            // than sitting on its own guess until something else changes.
            publish()
            return
        }
        when (action) {
            RearActivity.MEDIA_PLAY_PAUSE ->
                if (controller?.playbackState?.state == PlaybackState.STATE_PLAYING) {
                    transport.pause()
                } else {
                    transport.play()
                }
            RearActivity.MEDIA_NEXT -> transport.skipToNext()
            RearActivity.MEDIA_PREVIOUS -> transport.skipToPrevious()
        }
    }

    /**
     * The FIRST session, which the system orders by which is most recently active.
     *
     * Not a merge of all of them. Several apps can hold a session at once — a browser
     * tab, a podcast paused an hour ago — and a row that showed whichever answered first
     * would swap around under the user's hand. Whatever the system considers foremost is
     * the one the buttons should drive.
     */
    private fun adopt(next: MediaController?) {
        if (next?.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(callback)
        controller = next
        next?.registerCallback(callback)
        publish()
    }

    private fun publish() {
        if (stopped) return
        val config = ConfigStore(context).load()
        val c = controller
        val metadata = c?.metadata
        val title = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
        val artist = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM)
        val playback = c?.playbackState
        val state = playback?.state
        val active = config.showMedia && c != null && !title.isNullOrBlank()

        // The cover, which is the one thing here that is not text.
        //
        // Read on this thread — a Bundle lookup — but WRITTEN on another: an album cover
        // arrives at whatever size the app decoded it, often 1000px square, and scaling
        // and re-encoding one is tens of milliseconds. Once per track that would not
        // matter to this service, which has no UI, except that MainActivity shares the
        // process and its panel preview is on this thread too.
        val art = if (active) cover(metadata) else null
        // KEYED ON THE ARTWORK, not on the track.
        //
        // Keying on title and artist put the cover exactly one track behind, every time.
        // Players do not deliver a track in one piece: the title and artist arrive first
        // and the artwork follows a moment later, as two separate metadata callbacks. So
        // the first callback for a new track carries the NEW title and the OLD picture —
        // which got written under the new track's key — and the second callback, the one
        // actually carrying the new picture, was then dismissed as "same track, nothing
        // to do". The panel ended up holding the previous sleeve until the track after
        // that.
        //
        // Identifying the artwork itself has no such staging problem: a different picture
        // is a different key whenever it turns up.
        val key = if (active) title + "\u0000" + artist + "\u0000" + (art?.id ?: "none")
            else null

        // The lyric sheet is identified by the RECORDING, never by the artwork — so it
        // survives the second and third metadata callbacks of a track instead of being
        // re-resolved by each of them, and so a fetch is not spent on a picture arriving.
        val album = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM)
        val durationMs =
            metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        resolveLyrics(
            if (active && config.showLyrics && durationMs > 0L)
                Track(title.orEmpty(), artist.orEmpty(), album, durationMs / 1000L)
            else null,
        )

        val send = { path: String? ->
            context.sendBroadcast(
                Intent(RearActivity.ACTION_MEDIA)
                    .setPackage(context.packageName)
                    .putExtra(RearActivity.EXTRA_MEDIA_ACTIVE, active)
                    .putExtra(RearActivity.EXTRA_MEDIA_TITLE, title.orEmpty())
                    .putExtra(RearActivity.EXTRA_MEDIA_ARTIST, artist.orEmpty())
                    .putExtra(RearActivity.EXTRA_MEDIA_ART, path.orEmpty())
                    .putExtra(
                        RearActivity.EXTRA_MEDIA_DURATION,
                        metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION)
                            ?: 0L,
                    )
                    .putExtra(RearActivity.EXTRA_MEDIA_POSITION, playback?.position ?: 0L)
                    // The clock that reading was taken against, so the panel can carry it
                    // forward. elapsedRealtime, which both processes share.
                    .putExtra(
                        RearActivity.EXTRA_MEDIA_POSITION_AT,
                        playback?.lastPositionUpdateTime ?: 0L,
                    )
                    .putExtra(RearActivity.EXTRA_MEDIA_SPEED, playback?.playbackSpeed ?: 1f)
                    .putExtra(
                        RearActivity.EXTRA_MEDIA_PLAYING,
                        state == PlaybackState.STATE_PLAYING,
                    )
                    // Empty until the sheet for THIS recording has been resolved. The
                    // panel is told which recording it belongs to as well, because a
                    // broadcast that arrives during a track change would otherwise hang
                    // the old song's words on the new song's record — the artwork's bug,
                    // one more time, in a place where it would be far more obvious.
                    .putExtra(RearActivity.EXTRA_MEDIA_LYRICS, lyricsSheet.orEmpty())
                    .putExtra(RearActivity.EXTRA_MEDIA_LYRICS_FOR, lyricsFor.orEmpty()),
            )
        }

        selectedArtKey = key
        if (key == null || art == null) {
            send(null)
            return
        }
        val cachedPath = artPath?.takeIf { java.io.File(it).isFile }
        if (key == artKey && cachedPath != null) {
            send(cachedPath)
            return
        }
        // Metadata and transport state arrive immediately, without a previous cover.
        send(null)
        if (pendingArtKey == key) return
        pendingArtKey = key
        io.execute {
            val path = runCatching {
                val bmp = art.bitmap ?: art.uri?.let { u ->
                    com.newrearui.launcher.data.ArtImport.decodeScaled(context, u, ART_PX * 2)
                }
                if (bmp == null) null else try {
                    writeArt(bmp)
                } finally {
                    if (art.bitmap == null && !bmp.isRecycled) bmp.recycle()
                }
            }.onFailure { Log.w(TAG, "cover write failed: " + it) }.getOrNull()
            handler.post {
                if (pendingArtKey == key) pendingArtKey = null
                if (path == null) return@post
                if (stopped || selectedArtKey != key) {
                    java.io.File(path).delete()
                    return@post
                }
                val previous = artPath
                artPath = path
                artKey = key
                staleArtFiles.forEach { if (it.path != path) it.delete() }
                staleArtFiles.clear()
                if (previous != null && previous != path) java.io.File(previous).delete()
                // Re-read the current state instead of broadcasting the snapshot that
                // happened to start this asynchronous write.
                publish()
            }
        }
    }

    /** A cover and what identifies it — see [cover] and the note on staged metadata. */
    private class Cover(
        val bitmap: android.graphics.Bitmap?,
        val id: String,
        val uri: android.net.Uri? = null,
    )

    /** A recording, as lyrics identify one: not a track, but a particular cut of it. */
    private class Track(
        val title: String,
        val artist: String,
        val album: String?,
        val durationSec: Long,
    ) {
        /** Album is deliberately absent: it sharpens a QUERY but must not split a key,
         *  since the same recording arrives with and without one from different players. */
        val id: String get() = com.newrearui.launcher.data.RecordingKey.of(title, artist, durationSec)
    }

    private var lyricsFor: String? = null
    private var lyricsSheet: String? = null
    private var lyricsPending: String? = null
    private var lyricsRetryFor: String? = null
    private var lyricsRetryAt = 0L

    /**
     * Make sure the sheet on hand belongs to the track on hand.
     *
     * DEBOUNCED, and that is not politeness to the server — it is the staged-metadata
     * problem again. The first callback of a new track routinely carries the new title
     * beside the PREVIOUS track's duration, and the duration is both half the identity of
     * a recording and the thing LRCLIB matches on. Acting on that reading spends a request
     * on a recording that does not exist and then files the disappointing answer under a
     * key nothing will ever ask for again. Waiting for the description to stop changing
     * costs a second at the start of a song and asks exactly once, about the right thing.
     */
    private fun resolveLyrics(want: Track?) {
        if (want == null) {
            // Off, or nothing playing. Drop what is held so the panel is never handed
            // the last song's words over a silent player.
            lyricsPending = null
            if (lyricsFor != null) {
                lyricsFor = null
                lyricsSheet = null
            }
            handler.removeCallbacks(resolve)
            return
        }
        if (want.id != lyricsFor) {
            lyricsFor = null
            lyricsSheet = null
        }
        if (want.id == lyricsRetryFor && android.os.SystemClock.elapsedRealtime() < lyricsRetryAt) return
        if (want.id == lyricsFor || want.id == lyricsPending) return
        lyricsPending = want.id
        handler.removeCallbacks(resolve)
        pending = want
        handler.postDelayed(resolve, SETTLE_MS)
    }

    private var pending: Track? = null

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val resolve = Runnable {
        val t = pending ?: return@Runnable
        val generation = lyricsGeneration
        io.execute {
            val cached = synchronized(lyricsLock) {
                if (generation != lyricsGeneration) null
                else cache.get(t.title, t.artist, t.durationSec)
            }
            handler.post {
                if (stopped || generation != lyricsGeneration || lyricsPending != t.id) return@post
                if (cached != null) {
                    // Already known, including "known to have none" — no request at all.
                    adoptLyrics(t.id, (cached as? com.newrearui.launcher.data.LyricsCache.Entry.Sheet)?.lrc)
                    return@post
                }
                // NOT WHILE THE PANEL IS DARK.
                PanelAwake.whenAwake {
                    handler.post {
                        if (!stopped && lyricsPending == t.id) request(t)
                    }
                }
            }
        }
    }

    /** The part that actually goes to the network. See the deferral in [resolve]. */
    private fun request(t: Track) {
        if (!ConfigStore(context).load().showLyrics) return
        val generation = lyricsGeneration
        io.execute {
            val result = api.lookup(t.title, t.artist, t.album, t.durationSec)
            if (result is com.newrearui.launcher.data.LyricsApi.Lookup.Answer) {
                synchronized(lyricsLock) {
                    if (generation == lyricsGeneration) {
                        cache.put(t.title, t.artist, t.durationSec,
                            result.sheet?.let { com.newrearui.launcher.data.LyricsCache.Entry.Sheet(it) }
                                ?: com.newrearui.launcher.data.LyricsCache.Entry.None)
                    }
                }
            }
            handler.post {
                if (generation != lyricsGeneration || lyricsPending != t.id) return@post
                when (result) {
                    is com.newrearui.launcher.data.LyricsApi.Lookup.Answer -> {
                        lyricsRetryFor = null
                        adoptLyrics(t.id, result.sheet)
                    }
                    com.newrearui.launcher.data.LyricsApi.Lookup.Retry -> {
                        lyricsPending = null
                        lyricsRetryFor = t.id
                        lyricsRetryAt = android.os.SystemClock.elapsedRealtime() + 60_000L
                    }
                }
            }
        }
    }

    private fun disableLyrics() {
        val clearedGen = synchronized(lyricsLock) { ++lyricsGeneration }
        runCatching {
            io.execute {
                synchronized(lyricsLock) {
                    if (lyricsGeneration == clearedGen) cache.clear()
                }
            }
        }
        handler.post {
            lyricsPending = null
            lyricsFor = null
            lyricsSheet = null
            pending = null
            handler.removeCallbacks(resolve)
            publish()
        }
    }

    private fun adoptLyrics(id: String, sheet: String?) {
        lyricsFor = id
        lyricsSheet = sheet
        lyricsPending = null
        // Say so at once. The panel is told about music when something changes, and
        // lyrics arriving is a change nothing else is going to announce.
        publish()
    }

    private val api by lazy { com.newrearui.launcher.data.LyricsApi(okhttp3.OkHttpClient()) }

    private val cache by lazy {
        com.newrearui.launcher.data.LyricsCache(java.io.File(context.filesDir, LYRICS_DIR))
    }

    /**
     * The cover, from whichever of the six places a player might have put it, together
     * with something that identifies THE PICTURE ITSELF.
     *
     * The identity is the whole point and getting it subtly wrong put the cover one
     * album behind twice. Players deliver a track in stages: title and artist first, then
     * artwork. Keying on the track was the first mistake — the early callback wrote the
     * old picture under the new track's name and the later one, carrying the right
     * picture, was dismissed as a repeat.
     *
     * Keying on the ART_URI was the second, and it looks like a fix right up until you
     * notice the URI is metadata too. It updates with the title, in that same first
     * callback, while the bitmap beside it is still the previous track's — so the old
     * picture got written under the NEW uri, and the callback that finally carried the
     * new bitmap matched that key exactly and was skipped. Same bug, one layer down.
     *
     * So the identity describes the bytes being written and nothing else: a bitmap is
     * identified by its own generation id, and a cover decoded from a URI by that URI,
     * because that decode is a function of it. Neither can be fresh while the picture is
     * stale.
     *
     * Network URIs are not fetched. A player pointing at https:// is asking this app to
     * make a request on its behalf, on a metadata callback, for a picture 140 pixels
     * wide — the blank label is the better answer.
     */
    private fun cover(metadata: android.media.MediaMetadata?): Cover? {
        val m = metadata ?: return null
        val bitmap = m.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: m.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART)
            ?: m.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (bitmap != null) return Cover(bitmap, "bmp:" + bitmap.generationId)

        for (key in ART_URI_KEYS) {
            val uri = m.getString(key)?.takeIf { it.isNotBlank() } ?: continue
            val parsed = runCatching { android.net.Uri.parse(uri) }.getOrNull() ?: continue
            if (parsed.scheme !in LOCAL_SCHEMES) continue
            return Cover(null, "uri:" + uri, uri = parsed)
        }
        return null
    }

    /**
     * The cover, scaled down and written where `:rear` can read it.
     *
     * A FILE, not a broadcast extra. A bitmap crossing a process boundary is copied
     * through the binder, which has a hard limit around a megabyte and is shared with
     * every other transaction in flight — the notification path was careful to send a
     * package name rather than an icon for exactly this reason. `:rear` is the same app
     * and reads the same filesDir, so a path costs nothing and the panel's own custom
     * artwork already works this way.
     *
     * Written to a temporary file and renamed, because the panel may be decoding the old
     * one at the moment this replaces it. A rename is atomic; writing in place would let
     * it read half a PNG.
     */
    private fun writeArt(art: android.graphics.Bitmap): String {
        val scaled = android.graphics.Bitmap.createScaledBitmap(art, ART_PX, ART_PX, true)
        val file = java.io.File.createTempFile("media-art-", ".png", context.filesDir)
        try {
            file.outputStream().use {
                if (!scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) {
                    throw java.io.IOException("Cover encoding failed")
                }
            }
            return file.path
        } catch (e: Exception) {
            file.delete()
            throw e
        } finally {
            if (scaled !== art) scaled.recycle()
        }
    }

    private val staleArtFiles = context.filesDir.listFiles().orEmpty().filter {
        it.name == "media-art.png" || (it.name.startsWith("media-art-") && it.name.endsWith(".png"))
    }.toMutableList()
    private var artKey: String? = null
    private var artPath: String? = null
    private var selectedArtKey: String? = null
    private var pendingArtKey: String? = null

    private companion object {
        const val TAG = "NewRearUiMedia"


        /** Where fetched sheets live. Wiped when the feature is switched off. */
        const val LYRICS_DIR = "lyrics"

        /**
         * How long a track's description must hold still before it is worth asking about.
         *
         * Long enough to outlast the staging — a player delivers a track over two or three
         * callbacks a few hundred milliseconds apart — and short enough that the words are
         * up before anybody sings. Most songs do not start on the first second.
         */
        const val SETTLE_MS = 1_200L

        /**
         * How big the cover is stored, against a 70-unit square on the panel.
         *
         * Twice the drawn size. The panel is 904x572 and the view is drawn 1:1 into it,
         * so 140 is genuine oversampling rather than the usual density guess — it gives
         * the scaler something to work with when the burn-in drift puts the square on a
         * half-pixel, and it keeps the file to a few kilobytes.
         */
        const val ART_PX = 140

        /** Where a player may name its cover instead of handing one over. */
        val ART_URI_KEYS = listOf(
            android.media.MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
            android.media.MediaMetadata.METADATA_KEY_ART_URI,
            android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI,
        )

        /** Schemes this will open. Deliberately not http — see cover(). */
        val LOCAL_SCHEMES = setOf("content", "file", "android.resource")
    }
}
