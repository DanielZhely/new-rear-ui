package com.newrearui.launcher.rear

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * PHOTOS SHARED TO THE BACK (the owner, 2026-11-19: as the 18 Pro's own does — pick a picture
 * anywhere, Share, and it is on the back). Each is a card on the live activities' panel, the
 * picture filling the room right of the cameras.
 *
 * The pictures are copies, in the app's own files (shared/), with a list beside them: which, in
 * what order, and how each was last left to be looked at ([View]). Kept until closed on the back,
 * through a restart of the app. Read and written by two processes — the one the share lands in and
 * the panel's — whole and seldom, so the file is replaced in one move and read afresh each time.
 */
object SharedPhotos {
    /** A card's key begins with this: not a notification's. */
    const val KEY = "share|"
    /** No more than this are kept: the oldest goes. */
    const val MAX = LiveActivities.MAX

    /**
     * How a picture is looked at: how many of the room's pixels to one of the picture's ([scale];
     * 0 for "the whole of it, as large as the room lets it be" — how it first stands, none of it
     * cut off: the owner, 2026-11-19), and which point of the picture stands in the middle of the
     * room, as fractions of its width and height.
     */
    data class View(val scale: Float = 0f, val cx: Float = 0.5f, val cy: Float = 0.5f)

    /** One thing shared: a picture ([path]), or words ([text], [path] empty). */
    /** [from], [fromName]: the app the words were shared out of — its package and its name; empty for none known (the card is then this app's own). */
    data class Photo(val key: String, val path: String, val color: Int = 0, val view: View = View(), val text: String = "", val from: String = "", val fromName: String = "")

    /** The ground under shared words: the app's own accent (ui.glass.Ink.ACCENT). */
    const val TEXT_COLOR = 0xFFC26BFF.toInt()

    private val processLock = Any()

    /**
     * The scale at which a picture [bw] by [bh] fills a room [aw] by [ah] with none of the room
     * bare, and the one at which the whole of it is in the room: how it first stands, and as far
     * out as the free look goes.
     */
    fun fill(bw: Int, bh: Int, aw: Float, ah: Float): Float = maxOf(aw / bw, ah / bh)
    fun whole(bw: Int, bh: Int, aw: Float, ah: Float): Float = minOf(aw / bw, ah / bh)

    /**
     * [view] kept to what can be shown: no further out than the whole picture, no further in than
     * [MAX_ZOOM] times filling the room, and the picture's edge never inside the room where the
     * picture is the wider of the two (in the middle where it is the narrower).
     */
    fun held(view: View, bw: Int, bh: Int, aw: Float, ah: Float): View {
        val fill = fill(bw, bh, aw, ah)
        val whole = whole(bw, bh, aw, ah)
        val s = (if (view.scale <= 0f) whole else view.scale).coerceIn(whole, fill * MAX_ZOOM)
        fun centre(c: Float, size: Int, room: Float): Float {
            val half = room / s / 2f / size
            return if (half >= 0.5f) 0.5f else c.coerceIn(half, 1f - half)
        }
        return View(s, centre(view.cx, bw, aw), centre(view.cy, bh, ah))
    }
    const val MAX_ZOOM = 8f

    private fun dir(context: Context) = File(context.filesDir, "shared").apply { mkdirs() }
    private fun index(context: Context) = File(dir(context), "index.json")

    /** Where a new picture's copy goes, and its card's key. */
    fun newKey(stamp: Long): String = "$KEY$stamp-${java.util.UUID.randomUUID()}"

    fun slot(context: Context, stamp: Long): Pair<String, File> {
        val key = newKey(stamp)
        return key to File(dir(context), "${key.removePrefix(KEY)}.jpg")
    }

    fun load(context: Context): List<Photo> = withIndexLock(context) { loadUnlocked(context) }

    private fun loadUnlocked(context: Context): List<Photo> = runCatching {
        val a = JSONArray(AtomicFile(index(context)).openRead().bufferedReader().use { it.readText() })
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val key = o.optString("key", "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Photo(
                key, o.optString("path", ""), o.optInt("color", 0),
                View(o.optDouble("scale", 0.0).toFloat(), o.optDouble("cx", 0.5).toFloat(), o.optDouble("cy", 0.5).toFloat()),
                o.optString("text", ""), o.optString("from", ""), o.optString("fromName", ""),
            ).takeIf { it.text.isNotEmpty() || File(it.path).isFile }
        }
    }.getOrDefault(emptyList())

    private fun save(context: Context, photos: List<Photo>) {
        val a = JSONArray()
        for (p in photos) a.put(JSONObject().put("key", p.key).put("path", p.path).put("color", p.color)
            .put("scale", p.view.scale.toDouble()).put("cx", p.view.cx.toDouble()).put("cy", p.view.cy.toDouble()).put("text", p.text).put("from", p.from).put("fromName", p.fromName))
        val atomic = AtomicFile(index(context))
        val output = atomic.startWrite()
        try {
            output.write(a.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (e: IOException) {
            atomic.failWrite(output)
            throw e
        }
    }

    /** [photo] first in the list; what falls off its end is deleted. */
    fun add(context: Context, photo: Photo) {
        withIndexLock(context) {
            val all = listOf(photo) + loadUnlocked(context).filterNot { it.key == photo.key }
            val kept = all.take(MAX)
            save(context, kept)
            for (gone in all.drop(MAX)) if (gone.path.isNotEmpty()) File(gone.path).delete()
        }
    }

    fun remove(context: Context, key: String) {
        withIndexLock(context) {
            val all = loadUnlocked(context)
            val removed = all.filter { it.key == key }
            save(context, all.filterNot { it.key == key })
            removed.filter { it.path.isNotEmpty() }.forEach { File(it.path).delete() }
        }
    }

    fun setView(context: Context, key: String, view: View) {
        withIndexLock(context) {
            save(context, loadUnlocked(context).map { if (it.key == key) it.copy(view = view) else it })
        }
    }

    private fun <T> withIndexLock(context: Context, action: () -> T): T = synchronized(processLock) {
        java.io.RandomAccessFile(File(dir(context), "index.lock"), "rw").use { lockFile ->
            lockFile.channel.lock().use { action() }
        }
    }
}
