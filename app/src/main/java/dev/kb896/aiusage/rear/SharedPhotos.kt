package dev.kb896.aiusage.rear

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
    fun slot(context: Context, stamp: Long): Pair<String, File> = "$KEY$stamp" to File(dir(context), "$stamp.jpg")

    fun load(context: Context): List<Photo> = runCatching {
        val a = JSONArray(index(context).readText())
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            Photo(
                o.getString("key"), o.getString("path"), o.optInt("color", 0),
                View(o.optDouble("scale", 0.0).toFloat(), o.optDouble("cx", 0.5).toFloat(), o.optDouble("cy", 0.5).toFloat()),
                o.optString("text", ""), o.optString("from", ""), o.optString("fromName", ""),
            ).takeIf { it.text.isNotEmpty() || File(it.path).isFile }
        }
    }.getOrDefault(emptyList())

    private fun save(context: Context, photos: List<Photo>) {
        val a = JSONArray()
        for (p in photos) a.put(JSONObject().put("key", p.key).put("path", p.path).put("color", p.color)
            .put("scale", p.view.scale.toDouble()).put("cx", p.view.cx.toDouble()).put("cy", p.view.cy.toDouble()).put("text", p.text).put("from", p.from).put("fromName", p.fromName))
        val tmp = File(dir(context), "index.json.tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(index(context))
    }

    /** [photo] first in the list; what falls off its end is deleted. */
    fun add(context: Context, photo: Photo) {
        val all = listOf(photo) + load(context).filterNot { it.key == photo.key }
        for (gone in all.drop(MAX)) if (gone.path.isNotEmpty()) runCatching { File(gone.path).delete() }
        save(context, all.take(MAX))
    }

    fun remove(context: Context, key: String) {
        val all = load(context)
        all.firstOrNull { it.key == key }?.takeIf { it.path.isNotEmpty() }?.let { runCatching { File(it.path).delete() } }
        save(context, all.filterNot { it.key == key })
    }

    fun setView(context: Context, key: String, view: View) {
        save(context, load(context).map { if (it.key == key) it.copy(view = view) else it })
    }
}
