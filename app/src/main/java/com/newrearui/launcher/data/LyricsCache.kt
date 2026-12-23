package com.newrearui.launcher.data

import java.io.File
import java.util.Locale

/**
 * Lyric sheets already fetched, kept on the phone.
 *
 * This is a privacy mechanism first and a speed one second. Without it, a song on repeat
 * asks a third party about itself every time it comes round; with it, each recording is
 * asked about once, ever. That is also why a MISS is stored: "this track has no lyrics"
 * is an answer worth keeping, and the alternative is re-asking about every instrumental
 * on the album on every play — the tracks with nothing to show generating the most
 * traffic, which is the worst possible shape for this to have.
 *
 * A plain directory of files rather than a database. The whole store is a string per
 * recording, it is disposable by construction, and clearing it is `rm -r` — which is what
 * a user turning the feature off deserves to have happen. See [clear].
 */
class LyricsCache(private val dir: File, private val limit: Int = DEFAULT_LIMIT) {

    /** What is stored against a track: a sheet, or the fact that there is not one. */
    sealed class Entry {
        class Sheet(val lrc: String) : Entry()
        object None : Entry()
    }

    private val lock: Any by lazy {
        val canonical = runCatching { dir.canonicalFile }.getOrDefault(dir.absoluteFile)
        locks.computeIfAbsent(canonical) { Any() }
    }

    /**
     * The name a recording is filed under.
     *
     * Hashed, and that is not for tidiness. A cache directory whose file names spell out
     * what someone has been listening to is a listening history written in the clear on
     * the filesystem — the same data the network request was careful about, left lying
     * around. The hash is one-way, so a lookup still works and a browse says nothing.
     *
     * The DURATION is part of the key alongside title and artist, for the same reason it
     * is part of the query: two recordings of one song by one artist are told apart by
     * how long they run, and filing them together would serve a live version's timings
     * for the studio cut.
     */
    private fun key(title: String, artist: String, durationSec: Long): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val raw = RecordingKey.of(
            title.trim().lowercase(Locale.ROOT),
            artist.trim().lowercase(Locale.ROOT),
            durationSec,
        )
        return digest.digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    /** What is stored for this recording, or null if it has never been looked up. */
    fun get(title: String, artist: String, durationSec: Long): Entry? = synchronized(lock) {
        val f = File(dir, key(title, artist, durationSec))
        if (!f.isFile) return null
        return runCatching {
            val text = f.readText()
            if (text.isBlank()) {
                f.delete()
                return@runCatching null
            }
            // Touched on every hit, so [trim] evicts what has not been played rather than
            // what happens to be oldest — a favourite fetched a year ago should outlive
            // something skipped through once last week.
            f.setLastModified(System.currentTimeMillis())
            when (text) {
                // Older clients also stored network failures as misses. Re-check those once.
                LEGACY_MISS -> { f.delete(); null }
                MISS -> Entry.None
                else -> Entry.Sheet(text)
            }
        }.getOrNull()
    }

    /** Store a sheet, or [Entry.None] to record that this track has none. */
    fun put(title: String, artist: String, durationSec: Long, entry: Entry) {
        synchronized(lock) {
            if (limit <= 0) return
            runCatching {
                dir.mkdirs()
                val body = when (entry) {
                    is Entry.Sheet -> entry.lrc.ifBlank { MISS }
                    Entry.None -> MISS
                }
                val fileName = key(title, artist, durationSec)
                AtomicFiles.write(File(dir, fileName)) { it.write(body.toByteArray(Charsets.UTF_8)) }
                trim(keepName = fileName)
            }
        }
    }

    /**
     * Keep the directory to [limit] entries, dropping least-recently-played first.
     *
     * A bound rather than an expiry. Lyrics do not go stale — a sheet correct today is
     * correct in a year — so there is nothing to gain by re-asking on a timer, and a
     * timer would mean the network cost came back on its own for no benefit at all.
     */
    private fun trim(keepName: String) {
        val cap = limit.coerceAtLeast(1)
        val files = dir.listFiles()?.filter { it.isFile && CACHE_NAME.matches(it.name) } ?: return
        if (files.size <= cap) return
        files.filter { it.name != keepName }
            .sortedBy { it.lastModified() }
            .take(files.size - cap)
            .forEach { runCatching { it.delete() } }
    }

    /**
     * Forget everything.
     *
     * Called when the feature is switched off, and that is the point of it: turning off a
     * thing that gathered data should not leave the data behind. Off means gone.
     */
    fun clear() = synchronized(lock) {
        runCatching { dir.listFiles()?.forEach { it.delete() } }
    }

    private companion object {
        private val locks = java.util.concurrent.ConcurrentHashMap<File, Any>()
        /** Not an empty file: empty is indistinguishable from a failed write. */
        const val MISS = "\u0000none-v2"
        const val LEGACY_MISS = "\u0000none"
        val CACHE_NAME = Regex("[0-9a-f]{64}")
        const val DEFAULT_LIMIT = 500
    }
}
