package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.view.MotionEvent
import com.newrearui.launcher.Panel
import kotlin.math.abs
import kotlin.math.hypot

/**
 * MAGIC SNAP (the owner, 2026-11-19): what is shared to the back — pictures, words, a piece cut
 * from the front screen — has a panel of its own ABOVE THE CLOCK PAGE: one more swipe down from
 * the clock brings it down over the page, a swipe up puts it away. It was a card among the live
 * activities; it is not one, and does not wait on their switch.
 *
 * On it the things shared stand SIDE BY SIDE, newest first, and a swipe across goes from one to
 * the next. Each has a lock and a cross at the bottom right:
 *
 *  - a PICTURE stands whole in the room right of the cameras; unlocked, one finger moves it and
 *    two pinch it, until it is locked again; a touch on it puts its buttons away and brings
 *    them back;
 *  - WORDS stand on the app's own ground under the icon and name of the app they came out of;
 *    unlocked, a slider comes out left of the buttons that sets how large they are written —
 *    FOR ALL WORDS, and kept ([Host.textSize]; 0 is "as large as they fit", how it begins).
 *
 * Everything is in the panel's own units (904 by 572). The view lends what is its own ([Host]):
 * pictures and icons, its glass, the arrival's show, and what it keeps on disk.
 */
class SnapPanel(private val host: Host) {
    /** One shared photo or pinned note shown in Rear Moments. */
    data class Item(
        val key: String,
        val pkg: String,
        val app: String = "",
        val text: String = "",
        val color: Int = 0,
        val photo: String = "",
        val iconPkg: String = "",
        val showNow: Boolean = false,
        val wasDark: Boolean = false,
    )

    interface Host {
        fun picture(path: String): Bitmap?
        fun icon(pkg: String): Drawable?
        /** A text size in the panel's type scale. */
        fun typed(size: Float): Float
        /** The panel's own type: its face is taken for the words here. */
        val face: Paint
        /** The ink for a ground [light] light: rgb, white to black. */
        fun ink(light: Float): Int
        val glass: Boolean
        /** A round pane of the panel's glass over [source]; false if it could not be drawn. */
        fun pane(canvas: Canvas, rect: RectF, radius: Float, held: Boolean, source: RenderNode): Boolean
        /** The arrival's turn (RearDialView.shareLanding): what to restore to, -1 for none, -2 for "not here yet". */
        fun landing(canvas: Canvas): Int
        fun arrival(canvas: Canvas)
        fun redraw()
        /** How large shared words are written, for all of them; 0 for as large as they fit. Kept. */
        var textSize: Float
        fun closed(key: String)
        fun viewed(key: String, view: SharedPhotos.View)
        /** May it show: not in always-on, not locked. */
        fun on(): Boolean
        /** How much of it may show, 0 to 1: eased away going into always-on, and back coming out. */
        fun may(): Float
        /** The time, as the back's clock writes it. */
        fun clock(): String
    }

    private val w = Panel.WIDTH.toFloat()
    private val h = Panel.HEIGHT.toFloat()
    /** In from the right over the clock page (1) or away (0). */
    private val slide = SideSlide(w)
    private val pager = PanelPager(w, 340f)
    private var items: List<Item> = emptyList()
    private val views = HashMap<String, SharedPhotos.View>()
    /** The thing whose lock is open, or empty. */
    private var free = ""
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var words: TextPaint? = null
    private val room = RectF()
    private val box = RectF()
    private val lockBox = RectF()
    private val closeBox = RectF()
    private val track = RectF()
    private val mark = Path()
    private val probe = LiveGroundProbe(w, h)
    private val node = RenderNode("snap-card")
    private var animating = false
    // The card just dismissed, on its way out (the owner, 2026-11-19): it goes UP, and the one that
    // takes its place comes across at the same time — from the right ([goneWay] 1), or, when it was
    // the last in the row, from the left (-1). The only one there was (0): it stays as it is while
    // the whole panel goes back up to the clock page.
    private var gone: Item? = null
    private var goneAt = 0L
    private var goneWay = 0
    private var zoomKey = ""
    private var zoomFrom = SharedPhotos.View()
    private var zoomTo = SharedPhotos.View()
    private var zoomAt = 0L

    // Its buttons: shown or put away (a picture's, at a touch), and faded between; and not drawn
    // at all until the panel has come to rest.
    private var chromeWanted = true
    private var chrome = 0f
    private var chromeAt = 0L

    // The touch.
    private var gesture = false
    private var axis = NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var span = 0f
    private var moved = false

    val open: Boolean get() = slide.heading
    val hasItems: Boolean get() = items.isNotEmpty()
    val moving: Boolean get() = slide.settling || slide.dragging || pager.animating() || animating
    // (Asked with [SideSlide.at], which lets a settle that has arrived come to rest: put away,
    // the panel is not drawn again, and its slide stood "settling" for good — which told the
    // clock it was still being dragged, and its change of face out of always-on was jumped.)
    fun position(nowMs: Long): Float = slide.at(nowMs)
    /** How far down it shows, 0 to 1: nothing where it may not show. */
    fun shown(nowMs: Long): Float = slide.at(nowMs) * host.may()
    fun has(key: String) = items.any { it.key == key }

    fun view(key: String, view: SharedPhotos.View) { views[key] = view }

    /** [item] is the newest of the things shared. With [now], the panel comes down on it. */
    fun show(item: Item, now: Boolean, nowMs: Long) {
        items = listOf(item) + items.filterNot { it.key == item.key }
        pager.pages = items.size
        if (now) {
            pager.jumpTo(0)
            chromeWanted = true
            free = ""
            if (!slide.heading) slide.show(true, nowMs)
        }
        host.redraw()
    }

    fun remove(key: String) {
        if (!has(key)) return
        items = items.filterNot { it.key == key }
        pager.pages = items.size.coerceAtLeast(1)
        views.remove(key)
        scrolls.remove(key)
        if (zoomKey == key) { zoomAt = 0L; zoomKey = "" }
        if (free == key) free = ""
        host.redraw()
    }

    fun close(nowMs: Long) { if (slide.heading) { slide.show(false, nowMs); free = ""; host.redraw() } }

    /** The view is going: let the ground probe's renderer and thread go. */
    fun release() { probe.close() }

    // ---- brought in from the right on the clock page: the view hands the drag over ----------
    fun grab(x: Float, nowMs: Long) = slide.grab(x, nowMs)
    fun drag(x: Float, nowMs: Long) { slide.drag(x, nowMs) }
    fun release(x: Float, nowMs: Long) = slide.release(x, nowMs)

    private fun here(): Item? = items.getOrNull(pager.page)

    // ---- drawn ------------------------------------------------------------------------------
    // IN TWO PARTS, as the live activities' panel is: its GROUND comes up where it is, through the
    // page's, as far as the panel is in; what stands on it — the CARDS — slides down onto it.

    val sliding: Boolean get() = slide.settling || slide.dragging

    /** How far gone the clock is from the panel's top right, 0 to 1: with a picture's buttons put away, it goes too. */
    fun clockAway(nowMs: Long): Float = if (here()?.photo?.isNotEmpty() == true) 1f - clockKeep else 0f
    private var clockKeep = 1f

    /**
     * HOW LIGHT THE CARD IN FRONT IS between [l] and [r] at [y], 0 to 1 (the owner, 2026-11-20:
     * "white on white shows up as invisible" — the clock and the buttons' marks go by it): a
     * picture by its own pixels where it stands now, moved and looked at closer as it may be, and
     * black beside it; words, and the empty panel, by their ground as it is drawn. Null with
     * nothing to go by yet.
     */
    fun lightAt(l: Float, r: Float, y: Float): Float? {
        val item = here() ?: gone
        if (item != null && item.photo.isNotEmpty()) {
            val bmp = host.picture(item.photo) ?: return 0f
            room.set(Panel.CUTOUT_RIGHT.toFloat(), 0f, w, h)
            val v = SharedPhotos.held(views[item.key] ?: SharedPhotos.View(), bmp.width, bmp.height, room.width(), room.height())
            var sum = 0f
            for (row in -1..1) for (k in 0..4) {
                val bx = ((l + (r - l) * k / 4f - room.centerX()) / v.scale + v.cx * bmp.width).toInt()
                val by = ((y + row * 14f - room.centerY()) / v.scale + v.cy * bmp.height).toInt()
                if (bx !in 0 until bmp.width || by !in 0 until bmp.height) continue
                val c = runCatching { bmp.getPixel(bx, by) }.getOrDefault(0)
                sum += (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f
            }
            return sum / 15f
        }
        var light = 0f; var n = 0
        for (k in 0..2) probe.lightAt(l + (r - l) * k / 2f, y)?.let { light += it; n++ }
        return if (n == 0) null else light / n
    }

    /** The colour for a mark on glass over [b] of the card in front: dark on what is light, white on what is dark. */
    private fun markInk(b: RectF): Int = (lightAt(b.left, b.right, b.centerY())?.let { host.ink(it) } ?: 0xFFFFFF) or (0xFF shl 24)

    /** The ground under the card in front, over the whole panel where it is, as much as the panel is in. */
    fun ground(canvas: Canvas, nowMs: Long) {
        val p = shown(nowMs)
        if (p <= 0.001f) return
        val layer = if (p < 0.999f) canvas.saveLayerAlpha(0f, 0f, w, h, (255 * p).toInt()) else canvas.save()
        paint.shader = null; paint.maskFilter = null; paint.style = Paint.Style.FILL
        paint.color = 0xFF000000.toInt(); paint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, paint)
        val front = here() ?: gone
        // With nothing on it, the same ground in the plain grey the live activities' empty panel has.
        if (front == null) wordsGround(canvas, nowMs, ask = true, color = EMPTY_COLOR)
        else if (front.photo.isEmpty()) wordsGround(canvas, nowMs, ask = true)
        canvas.restoreToCount(layer)
    }

    private fun wordsGround(canvas: Canvas, nowMs: Long, ask: Boolean, color: Int = SharedPhotos.TEXT_COLOR) {
        val seconds = (nowMs % 3_600_000L) / 1000f
        val seed = 4.3f
        val ground = LiveGround.smoothFrame(w, h, color, seconds, seed)
        if (ground != null) {
            canvas.drawRect(0f, 0f, w, h, ground)
            if (ask) probe.ask(color, seconds, seed, nowMs)
            animating = true
        } else {
            paint.shader = null; paint.style = Paint.Style.FILL
            paint.color = if (color == EMPTY_COLOR) 0xFF2A2A2E.toInt() else 0xFF2B1738.toInt()
            canvas.drawRect(0f, 0f, w, h, paint)
        }
    }

    /** What stands on the ground: the things shared, their buttons, the arrival's show — sliding down with the panel. */
    fun cards(canvas: Canvas, nowMs: Long) {
        animating = false
        // Where it may not show (always-on, the slider) it is not drawn, and is as it was after:
        // something just shared is told here a moment before the back has finished waking for it.
        val p = slide.at(nowMs) * host.may()
        if (p <= 0.001f) { chrome = 0f; if (goneWay == 0) gone = null; return }
        // The dismissed card's going: how far along, eased.
        var going = 1f
        gone?.let {
            if (goneWay != 0) {
                val u = (nowMs - goneAt) / DISMISS_MS
                if (u >= 1f) gone = null else { going = 1f - (1f - u) * (1f - u) * (1f - u); animating = true }
            }
        }
        val leaving = gone
        paint.shader = null; paint.maskFilter = null; paint.style = Paint.Style.FILL
        paint.color = 0xFF000000.toInt()
        paint.alpha = 255
        val saved = canvas.save()
        canvas.clipRect(0f, 0f, w, h)
        canvas.translate((1f - p) * w, 0f)
        val landing = host.landing(canvas)
        if (landing == -2) canvas.drawRect(0f, 0f, w, h, paint)
        val off = pager.advance(nowMs)
        // A picture on its way in or out (doubleTap): where it has got to.
        if (zoomAt != 0L) {
            val u = ((nowMs - zoomAt) / ZOOM_MS).coerceIn(0f, 1f)
            val e = 1f - (1f - u) * (1f - u) * (1f - u)
            val k = zoomFrom.scale * Math.pow((zoomTo.scale / zoomFrom.scale).toDouble(), e.toDouble()).toFloat()
            views[zoomKey] = if (u >= 1f) zoomTo else SharedPhotos.View(k, zoomFrom.cx + (zoomTo.cx - zoomFrom.cx) * e, zoomFrom.cy + (zoomTo.cy - zoomFrom.cy) * e)
            if (u >= 1f) zoomAt = 0L else animating = true
        }
        // The clock's keeping with the buttons (clockAway), eased whether or not the panel is at rest.
        val keep = if (chromeWanted) 1f else 0f
        if (clockKeep != keep) {
            val step = if (chromeAt == 0L) 0f else (nowMs - chromeAt) / CHROME_MS
            clockKeep = if (keep > clockKeep) (clockKeep + step).coerceAtMost(1f) else (clockKeep - step).coerceAtLeast(0f)
            animating = true
        }
        val rest = p >= 0.999f && landing == -1 && !pager.animating() && !slide.dragging && leaving == null
        // Alone and still coming down, the card in front leaves its ground to [ground], which is
        // already there under it; across from one to the next, each brings its own.
        val bare = p < 0.999f && !pager.animating() && (leaving == null || goneWay == 0)
        if (landing != -2) {
            if (items.isEmpty()) {
                // The only one there was, dismissed: it is still what the panel shows as it goes.
                if (leaving != null && goneWay == 0) card(canvas, leaving, nowMs, current = false, bare = bare) else if (leaving == null) empty(canvas)
            }
            for ((i, item) in items.withIndex()) {
                // Coming across into the place of the one going up.
                val x = i * w - off + if (leaving != null) goneWay * w * (1f - going) else 0f
                if (x <= -w || x >= w) continue
                canvas.save()
                canvas.translate(x, 0f)
                card(canvas, item, nowMs, current = i == pager.page, bare = bare)
                canvas.restore()
            }
            if (leaving != null && goneWay != 0) {
                canvas.save()
                canvas.translate(0f, -going * h)
                card(canvas, leaving, nowMs, current = false)
                canvas.restore()
            }
            // Its buttons, once it stands still: faded in, and out when put away.
            val want = if (rest && chromeWanted && items.isNotEmpty()) 1f else 0f
            if (chrome != want) {
                val step = if (chromeAt == 0L) 0f else (nowMs - chromeAt) / CHROME_MS
                chrome = if (want > chrome) (chrome + step).coerceAtMost(1f) else if (rest) (chrome - step).coerceAtLeast(0f) else 0f
                animating = true
            }
            here()?.let { if (chrome > 0.01f) buttons(canvas, it, nowMs) }
            // Which of how many, along the bottom.
            if (items.size > 1) {
                val at = off / w
                for (i in items.indices) {
                    val near = (1f - abs(i - at)).coerceIn(0f, 1f)
                    paint.color = 0xFFFFFFFF.toInt()
                    paint.alpha = 70 + (185 * near).toInt()
                    canvas.drawCircle((Panel.CUTOUT_RIGHT + w) / 2f + (i - (items.size - 1) / 2f) * 16f, h - 14f, 3.5f, paint)
                }
                paint.alpha = 255
            }
            host.arrival(canvas)
        }
        chromeAt = nowMs
        if (landing >= 0) canvas.restoreToCount(landing)
        canvas.restoreToCount(saved)
        if (moving) host.redraw()
    }

    private fun wordsPaint(): TextPaint = words ?: TextPaint(host.face).also { it.textAlign = Paint.Align.LEFT; words = it }

    private fun empty(canvas: Canvas) {
        val t = wordsPaint()
        val cx = (Panel.CUTOUT_RIGHT + w) / 2f
        t.textAlign = Paint.Align.CENTER
        // Black or white by the ground under it there.
        var light = 0f; var n = 0
        for (k in 0..2) probe.lightAt(cx - 200f + 200f * k, h / 2f)?.let { light += it; n++ }
        t.color = (if (n == 0) 0xFFFFFF else host.ink(light / n)) or (0xFF shl 24); t.alpha = 0xD0
        t.textSize = host.typed(34f)
        canvas.drawText("Rear Moments", cx, h / 2f - 18f, t)
        t.alpha = 0x90
        t.textSize = host.typed(21f)
        canvas.drawText("Share a photo or text to the back,", cx, h / 2f + 24f, t)
        canvas.drawText("or swipe up with three fingers on the front.", cx, h / 2f + 54f, t)
        t.alpha = 0xFF
        t.textAlign = Paint.Align.LEFT
    }

    private fun card(canvas: Canvas, item: Item, nowMs: Long, current: Boolean, bare: Boolean = false) {
        paint.shader = null; paint.style = Paint.Style.FILL; paint.alpha = 255
        if (item.photo.isNotEmpty()) {
            // Black all the way to the cameras; the picture in its room right of them.
            paint.color = 0xFF000000.toInt()
            if (!bare) canvas.drawRect(0f, 0f, w, h, paint)
            val bmp = host.picture(item.photo) ?: return
            room.set(Panel.CUTOUT_RIGHT.toFloat(), 0f, w, h)
            val v = SharedPhotos.held(views[item.key] ?: SharedPhotos.View(), bmp.width, bmp.height, room.width(), room.height())
            // It is PLACED in the room right of the cameras, and whole it stays there; looked at
            // closer, it runs on under the cameras too, not cut off at a black band (the owner, 2026-11-19).
            canvas.save()
            canvas.clipRect(0f, 0f, w, h)
            canvas.translate(room.centerX(), room.centerY())
            canvas.scale(v.scale, v.scale)
            canvas.translate(-v.cx * bmp.width, -v.cy * bmp.height)
            canvas.drawBitmap(bmp, 0f, 0f, paint)
            canvas.restore()
            return
        }
        // Words: the app's own ground, flowing, as the live cards have theirs.
        if (!bare) wordsGround(canvas, nowMs, ask = current)
        val left = Panel.CUTOUT_RIGHT + PAD
        val right = w - PAD - 14f
        fun inkAt(l: Float, r: Float, y: Float): Int {
            var light = 0f; var n = 0
            for (k in 0..2) probe.lightAt(l + (r - l) * k / 2f, y)?.let { light += it; n++ }
            return (if (n == 0) 0xFFFFFF else host.ink(light / n)) or (0xFF shl 24)
        }
        val t = wordsPaint()
        // NOT A LIVE ACTIVITY'S CARD, AND NOT TO BE TAKEN FOR ONE (the owner, 2026-11-19): no app's
        // icon and name across the top. It is a NOTE —
        // the words beside a bar down their left as a thing quoted, and where they came from
        // small at the bottom left, by the buttons.
        // (No name of the panel at the top left: tried, and it looked odd there — the owner.)
        // Where it came from: a small icon and name, level with the buttons — out of the way of
        // the size's slider while that is out.
        if (free != item.key) {
            val chipY = h - 26f - BUTTON / 2f
            val side = 34f
            val iconOf = item.iconPkg.ifEmpty { item.pkg }
            host.icon(iconOf)?.let { icon ->
                icon.setBounds(left.toInt(), (chipY - side / 2f).toInt(), (left + side).toInt(), (chipY + side / 2f).toInt())
                icon.alpha = 255
                icon.draw(canvas)
            }
            t.textSize = host.typed(24f)
            t.color = inkAt(left + side, left + 300f, chipY); t.alpha = 0xC8
            val name = item.app.ifEmpty { "TergoUI" }
            val room = w - 30f - BUTTON * 2f - 14f - 30f - (left + side + 12f)
            val keep = t.breakText(name, true, room, null)
            canvas.drawText(if (keep < name.length) name.substring(0, maxOf(0, keep - 1)) + "…" else name, left + side + 12f, chipY + 9f, t)
            t.alpha = 0xFF
        }
        // The words: at the size set for all of them, or as large as they fit — and ALL of them:
        // too many for the room, they are not cut short with dots but run on below, and a finger
        // moves them (the owner, 2026-11-19).
        val top = TOP + ICON + 6f
        val bottom = h - 26f - BUTTON - 16f
        val textLeft = left + BAR_ROOM
        val wide = right - textLeft
        val setting = host.textSize
        val key = WrapKey(item.text, setting, host.typed(1f), wide)
        val cached = wrapped[key]
        val size: Float
        val lines: List<String>
        if (cached != null) {
            size = cached.size
            lines = cached.lines
            t.textSize = host.typed(size)
        } else {
            var chosen = setting
            var wrappedLines: List<String> = emptyList()
            if (chosen <= 0f) {
                chosen = TEXT_MAX
                while (true) {
                    t.textSize = host.typed(chosen)
                    val fit = ((bottom - top) / (chosen * LINE)).toInt().coerceAtLeast(1)
                    wrappedLines = wrap(item.text, t, wide, 400)
                    if (wrappedLines.size <= fit || chosen <= TEXT_MIN) break
                    chosen = (chosen - 4f).coerceAtLeast(TEXT_MIN)
                }
            } else {
                t.textSize = host.typed(chosen)
                wrappedLines = wrap(item.text, t, wide, 400)
            }
            size = chosen
            lines = wrappedLines
            wrapped[key] = Wrapped(size, lines)
        }
        val step = size * LINE
        val tall = lines.size * step
        val over = (tall - (bottom - top)).coerceAtLeast(0f)
        val at = (scrolls[item.key] ?: 0f).coerceIn(0f, over)
        if (current) { shownSize = size; scrollMax = over; scrollNow = at }
        var y = top + ((bottom - top - tall) / 2f).coerceAtLeast(0f) - at
        t.color = inkAt(left, right, h / 2f)
        // The bar: as tall as the words that show, in the app's pale accent.
        val shownTop = maxOf(top, y + step * 0.1f)
        val shownBottom = minOf(bottom, y + tall + step * 0.1f)
        paint.shader = null; paint.style = Paint.Style.FILL
        paint.color = 0xFFE7C2FF.toInt(); paint.alpha = 0xD0
        canvas.drawRoundRect(left, shownTop, left + 6f, shownBottom, 3f, 3f, paint)
        paint.alpha = 255
        canvas.save()
        canvas.clipRect(textLeft - 4f, top - 6f, w, bottom + 10f)
        for (line in lines) {
            y += step
            if (y > top - step && y < bottom + step * 1.5f) canvas.drawText(line, textLeft, y - step * 0.24f, t)
        }
        canvas.restore()
        // More above, or below: a soft mark at that end of the room.
        if (over > 0f) {
            paint.shader = null; paint.style = Paint.Style.FILL
            paint.color = t.color
            val bar = (bottom - top) * ((bottom - top) / tall).coerceIn(0.12f, 1f)
            val by = top + (bottom - top - bar) * (at / over)
            paint.alpha = 0x70
            canvas.drawRoundRect(w - 12f, by, w - 7f, by + bar, 2.5f, 2.5f, paint)
            paint.alpha = 255
        }
    }

    /** How far down each card's words have been moved, by key; and, for the card in front, how far they can be and are. */
    private val scrolls = HashMap<String, Float>()
    private data class WrapKey(val text: String, val textSize: Float, val scale: Float, val wide: Float)
    private data class Wrapped(val size: Float, val lines: List<String>)
    /** Wrapped words by text, size setting, type scale and width, so the card does not re-measure every frame. */
    private val wrapped = object : LinkedHashMap<WrapKey, Wrapped>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<WrapKey, Wrapped>?): Boolean = size > 8
    }
    private var scrollMax = 0f
    private var scrollNow = 0f

    /** The size the words on the card in front are written at now: where the slider's knob stands when none is set. */
    private var shownSize = TEXT_MAX

    /** [text] in lines [wide] wide in [t]: its own breaks kept, long lines broken at spaces; no more than [max], the last cut short. */
    private fun wrap(text: String, t: TextPaint, wide: Float, max: Int): List<String> {
        val out = ArrayList<String>()
        fun clip(s: String): String {
            if (t.measureText(s) <= wide) return s
            val n = t.breakText(s, true, wide - t.measureText("…"), null)
            return s.substring(0, n.coerceAtLeast(0)).trimEnd() + "…"
        }
        for (para in text.trim().split('\n')) {
            var rest = para.trim()
            if (rest.isEmpty()) continue
            while (rest.isNotEmpty()) {
                if (out.size == max - 1) { out += clip(rest); return out }
                val n = t.breakText(rest, true, wide, null)
                if (n >= rest.length) { out += rest; break }
                val cut = rest.lastIndexOf(' ', n).takeIf { it > n / 2 } ?: n
                out += rest.substring(0, cut).trim()
                rest = rest.substring(cut).trim()
            }
            if (out.size >= max) return out
        }
        return out
    }

    /** The lock and the cross of [item], bottom right; for words unlocked, the size's slider left of them. */
    private fun buttons(canvas: Canvas, item: Item, nowMs: Long) {
        val d = BUTTON
        val by = h - 26f - d
        closeBox.set(w - 30f - d, by, w - 30f, by + d)
        lockBox.set(closeBox.left - 14f - d, by, closeBox.left - 14f, by + d)
        val open = free == item.key
        val isWords = item.photo.isEmpty()
        if (isWords && open) track.set(Panel.CUTOUT_RIGHT + PAD + 6f, by, lockBox.left - 22f, by + d) else track.setEmpty()
        val layer = if (chrome < 0.99f) canvas.saveLayerAlpha(0f, 0f, w, h, (255 * chrome).toInt()) else canvas.save()
        // In glass they are the panel's panes, bending the card under them: the card again, by itself, for them to bend.
        var source: RenderNode? = null
        // (All through their fade too: flat discs for its length made an open lock white as it went.)
        if (host.glass && canvas is android.graphics.RecordingCanvas) {
            node.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
            val rc = node.beginRecording(Panel.WIDTH, Panel.HEIGHT)
            try { card(rc, item, nowMs, current = false) } finally { node.endRecording() }
            source = node
        }
        fun disc(b: RectF, lit: Boolean): Boolean {
            val paned = source != null && host.pane(canvas, b, d / 2f, lit, source)
            paint.shader = null
            if (!paned) {
                paint.style = Paint.Style.FILL
                paint.color = if (lit) 0xF2FFFFFF.toInt() else 0x99000000.toInt()
                canvas.drawOval(b, paint)
            }
            return paned
        }
        // The slider: a track in the same glass, and its knob.
        if (!track.isEmpty) {
            val paned = source != null && host.pane(canvas, track, d / 2f, false, source)
            paint.shader = null
            if (!paned) { paint.style = Paint.Style.FILL; paint.color = 0x99000000.toInt(); canvas.drawRoundRect(track, d / 2f, d / 2f, paint) }
            val at = ((sizeNow() - SIZE_MIN) / (SIZE_MAX - SIZE_MIN)).coerceIn(0f, 1f)
            val kx = track.left + d / 2f + (track.width() - d) * at
            // A small "A" and a large one at its ends.
            val t = wordsPaint()
            val sliderInk = if (paned) markInk(track) else 0xFFFFFFFF.toInt()
            t.color = sliderInk; t.alpha = 0xB0
            t.textAlign = Paint.Align.CENTER
            t.textSize = host.typed(18f); canvas.drawText("A", track.left + 24f, track.centerY() + 7f, t)
            t.textSize = host.typed(30f); canvas.drawText("A", track.right - 26f, track.centerY() + 11f, t)
            t.textAlign = Paint.Align.LEFT; t.alpha = 0xFF
            paint.style = Paint.Style.FILL
            paint.color = sliderInk
            canvas.drawCircle(kx, track.centerY(), d * 0.36f, paint)
        }
        // (The clock at the top right is the page's own, carried over by the view; with a
        // picture's buttons put away it goes too: clockAway.)
        val lockPaned = disc(lockBox, open)
        // On glass the marks go by what is under them: white on a white picture was not to be seen.
        val ink = if (lockPaned) markInk(lockBox) else if (open) 0xFF101010.toInt() else 0xFFFFFFFF.toInt()
        // The lock: its body, and a shackle that stands open while the thing is free.
        paint.color = ink
        paint.style = Paint.Style.FILL
        val cx = lockBox.centerX(); val cy = lockBox.centerY()
        box.set(cx - 11f, cy - 2f, cx + 11f, cy + 13f)
        canvas.drawRoundRect(box, 4f, 4f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3.6f
        paint.strokeCap = Paint.Cap.ROUND
        mark.rewind()
        if (open) { mark.moveTo(cx - 7f, cy - 2f); mark.lineTo(cx - 7f, cy - 8f); mark.cubicTo(cx - 7f, cy - 17f, cx + 7f, cy - 17f, cx + 7f, cy - 10f) }
        else { mark.moveTo(cx - 7f, cy - 2f); mark.lineTo(cx - 7f, cy - 7f); mark.cubicTo(cx - 7f, cy - 16f, cx + 7f, cy - 16f, cx + 7f, cy - 7f); mark.lineTo(cx + 7f, cy - 2f) }
        canvas.drawPath(mark, paint)
        paint.color = if (disc(closeBox, false)) markInk(closeBox) else 0xFFFFFFFF.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        canvas.drawLine(closeBox.centerX() - 9f, closeBox.centerY() - 9f, closeBox.centerX() + 9f, closeBox.centerY() + 9f, paint)
        canvas.drawLine(closeBox.centerX() + 9f, closeBox.centerY() - 9f, closeBox.centerX() - 9f, closeBox.centerY() + 9f, paint)
        paint.style = Paint.Style.FILL
        canvas.restoreToCount(layer)
    }

    private fun sizeNow(): Float = host.textSize.takeIf { it > 0f } ?: shownSize

    // ---- touched ----------------------------------------------------------------------------
    /** The panel's share of the touches while it is down: true when they are its own. */
    fun touch(event: MotionEvent, nowMs: Long): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            gesture = host.on() && slide.position(nowMs) > 0.5f && !slide.dragging
            if (!gesture) return false
            axis = NONE; moved = false; span = 0f
            downX = event.x; downY = event.y; lastX = event.x; lastY = event.y
            pager.onDown(event.x, nowMs)
            val item = here()
            val shown = chrome > 0.5f
            val onButton = shown && (near(lockBox, event.x, event.y) || near(closeBox, event.x, event.y))
            if (item != null && free == item.key && !onButton) {
                if (item.photo.isEmpty()) { if (shown && near(track, event.x, event.y)) { axis = SIZE; size(event.x) } }
                else axis = FREE
            }
            return true
        }
        if (!gesture) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> if (axis == FREE) {
                // Another finger down, or one up: measured afresh, so nothing jumps.
                span = 0f
                val keep = (if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.actionIndex == 0) 1 else 0).coerceAtMost(event.pointerCount - 1)
                lastX = event.getX(keep); lastY = event.getY(keep)
                moved = true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.x - downX); val dy = abs(event.y - downY)
                when (axis) {
                    FREE -> look(event)
                    SIZE -> size(event.x)
                    NONE -> if (maxOf(dx, dy) >= SLOP) {
                        moved = true
                        // LONG WORDS ARE MOVED UP AND DOWN; swiping right on the first moment
                        // puts Rear Moments away back to the clock screen.
                        val item = here()
                        val scrolls = item != null && item.photo.isEmpty() && scrollMax > 0f && downX > Panel.CUTOUT_RIGHT
                        val up = event.y < downY
                        val right = event.x > downX
                        axis = when {
                            dx > dy && right && pager.page == 0 -> { slide.grab(downX, nowMs); AWAY }
                            dx > dy -> ACROSS
                            scrolls && (if (up) scrollNow < scrollMax - 1f else scrollNow > 1f) -> { lastY = event.y; SCROLL }
                            else -> HELD
                        }
                    }
                    SCROLL -> here()?.let { item ->
                        scrolls[item.key] = (scrollNow - (event.y - lastY)).coerceIn(0f, scrollMax)
                        scrollNow = scrolls[item.key] ?: 0f
                        lastY = event.y
                    }
                    else -> Unit
                }
                if (axis == ACROSS && pager.enabled()) pager.onMove(event.x, nowMs)
                if (axis == AWAY) slide.drag(event.x, nowMs)
                host.redraw()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val up = event.actionMasked == MotionEvent.ACTION_UP
                when (axis) {
                    AWAY -> { slide.release(event.x, nowMs); if (!slide.heading) free = "" }
                    FREE -> {
                        here()?.let { item -> views[item.key]?.let { host.viewed(item.key, it) } }
                        if (!moved && up) tap(event.x, event.y, nowMs)
                    }
                    SIZE -> Unit
                    NONE -> if (up) tap(event.x, event.y, nowMs)
                    else -> Unit
                }
                pager.onUp(nowMs)
                gesture = false
                host.redraw()
            }
        }
        return true
    }

    /**
     * TWO QUICK TOUCHES ON A PICTURE LOOK CLOSER, OR BACK OUT (the owner, 2026-11-19) — not the
     * back's sleep: in to where they landed, or, already in, out to the whole of it. Only with
     * its lock open. True when it was a picture's.
     */
    fun doubleTap(x: Float, y: Float, nowMs: Long): Boolean {
        if (!host.on() || slide.position(nowMs) < 0.99f) return false
        val item = here()?.takeIf { it.photo.isNotEmpty() } ?: return false
        // Only while its lock is open: locked, a picture is not moved by anything, and two
        // touches are the back's own (its sleep), as anywhere.
        if (free != item.key) return false
        if (chrome > 0.5f && (near(lockBox, x, y) || near(closeBox, x, y))) return true
        val bmp = host.picture(item.photo) ?: return false
        val a = room
        if (a.isEmpty || !a.contains(x, y)) return true
        val v = SharedPhotos.held(views[item.key] ?: SharedPhotos.View(), bmp.width, bmp.height, a.width(), a.height())
        val whole = SharedPhotos.whole(bmp.width, bmp.height, a.width(), a.height())
        val next = if (v.scale > whole * 1.05f) SharedPhotos.View() else {
            val s = maxOf(SharedPhotos.fill(bmp.width, bmp.height, a.width(), a.height()), whole * ZOOM)
            // What was under the finger comes to the middle.
            SharedPhotos.View(s, v.cx + (x - a.centerX()) / v.scale / bmp.width, v.cy + (y - a.centerY()) / v.scale / bmp.height)
        }
        val held = SharedPhotos.held(next, bmp.width, bmp.height, a.width(), a.height())
        // EASED THERE, as a gallery's does, not jumped (the owner, 2026-11-19).
        zoomKey = item.key; zoomFrom = v; zoomTo = held; zoomAt = nowMs
        host.viewed(item.key, held)
        // The two touches each turned its buttons over: as they were.
        host.redraw()
        return true
    }

    private fun near(b: RectF, x: Float, y: Float) = !b.isEmpty && x >= b.left - 10f && x <= b.right + 10f && y >= b.top - 10f && y <= b.bottom + 10f

    private fun size(x: Float) {
        if (track.isEmpty) return
        val at = ((x - track.left - BUTTON / 2f) / (track.width() - BUTTON)).coerceIn(0f, 1f)
        host.textSize = SIZE_MIN + (SIZE_MAX - SIZE_MIN) * at
        host.redraw()
    }

    /** A free picture under the fingers: one moves it, two pinch it about the point between them. */
    private fun look(event: MotionEvent) {
        zoomAt = 0L
        val item = here() ?: return
        val bmp = host.picture(item.photo) ?: return
        val a = room
        var v = SharedPhotos.held(views[item.key] ?: SharedPhotos.View(), bmp.width, bmp.height, a.width(), a.height())
        if (event.pointerCount >= 2) {
            val mx = (event.getX(0) + event.getX(1)) / 2f; val my = (event.getY(0) + event.getY(1)) / 2f
            val s = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
            if (span > 0f && s > 0f) {
                val px = v.cx * bmp.width + (mx - a.centerX()) / v.scale
                val py = v.cy * bmp.height + (my - a.centerY()) / v.scale
                val held = SharedPhotos.held(v.copy(scale = v.scale * s / span), bmp.width, bmp.height, a.width(), a.height()).scale
                v = SharedPhotos.View(held, (px - (mx - a.centerX()) / held) / bmp.width, (py - (my - a.centerY()) / held) / bmp.height)
            }
            span = s
            lastX = event.getX(0); lastY = event.getY(0)
            moved = true
        } else {
            if (abs(event.x - downX) + abs(event.y - downY) > SLOP) moved = true
            v = v.copy(cx = v.cx - (event.x - lastX) / v.scale / bmp.width, cy = v.cy - (event.y - lastY) / v.scale / bmp.height)
            lastX = event.x; lastY = event.y
        }
        views[item.key] = SharedPhotos.held(v, bmp.width, bmp.height, a.width(), a.height())
    }

    private fun tap(x: Float, y: Float, nowMs: Long) {
        val item = here() ?: return
        if (slide.settling || pager.animating() || gone != null) return
        val shown = chrome > 0.5f
        when {
            shown && near(lockBox, x, y) -> free = if (free == item.key) "" else item.key
            shown && near(closeBox, x, y) -> {
                val i = pager.page
                host.closed(item.key)
                remove(item.key)
                gone = item; goneAt = nowMs
                goneWay = if (items.isEmpty()) 0 else if (i < items.size) 1 else -1
                if (goneWay == 0) slide.show(false, nowMs) else pager.jumpTo(i.coerceAtMost(items.size - 1))
                chrome = 0f
            }
            // A touch on a picture puts its buttons away, and brings them back.
            item.photo.isNotEmpty() -> chromeWanted = !chromeWanted
            else -> chromeWanted = true
        }
    }

    companion object {
        const val NONE = 0
        const val ACROSS = 1
        const val AWAY = 2
        const val FREE = 3
        const val SIZE = 4
        const val HELD = 5
        const val SCROLL = 6
        const val SLOP = 16f
        const val PAD = 30f
        const val TOP = 34f
        const val ICON = 64f
        const val NAME = 44f
        const val BUTTON = 56f
        /** The quote's bar and the gap after it, left of the words. */
        const val BAR_ROOM = 26f
        /** The empty panel's ground: the live activities' plain grey (RearDialView.LIVE_GROUND_PLAIN). */
        const val EMPTY_COLOR = 0xFFEEEEEE.toInt()
        const val CHROME_MS = 220f
        const val TEXT_MAX = 64f
        const val TEXT_MIN = 26f
        const val LINE = 1.22f
        /** The slider's ends. */
        const val SIZE_MIN = 22f
        const val SIZE_MAX = 120f
        /** How much closer two quick touches look, over the whole picture. */
        const val ZOOM = 2.5f
        const val ZOOM_MS = 280f
        const val DISMISS_MS = 380f
    }
}
