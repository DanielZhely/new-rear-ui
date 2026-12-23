package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import com.newrearui.launcher.Panel
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The back blurring and dimming away while one app gives way to another there, and clearing
 * again over the new one (the owner, 2026-11-10: "the screen looks like it's frozen for half a
 * second … a blur transition with blur in, blur out and fade").
 *
 * WHAT IT COVERS. Starting an app on the back, or bringing the front's over, takes the system
 * some hundreds of milliseconds in which nothing on the rear changes — the old app sits there,
 * still — and then the new one slides in. The curtain comes up as that work begins
 * ([rise]): the rear, whatever is on it, blurs and darkens under it (ShellOverlay's live blur,
 * and a dim of its own over that). It is held while the work is done, a moment more for the
 * new app's first picture, and then it clears ([fall]) — over the new app, already in place.
 *
 * ITS OWN SHELL OVERLAY, under the portal's sheet (ShellLayer.Z_PANES), with nothing drawn on
 * it but the dim. Like every overlay it stops fingers reaching the app under it while it is up.
 *
 * NEVER LEFT UP: [fall] always follows [rise] (the caller's finally), and a curtain nobody
 * lets fall comes down by itself after [HOLD_MAX_MS].
 */
class GuestCurtain(layerStack: Int, rear: RearGeometry) : ShellOverlay.Content {

    private val overlay = ShellOverlay(layerStack, rear, "guest-curtain", "guest curtain", this, z = ShellLayer.Z_PANES, blurMax = BLUR)
    /** Where the loader turns: the middle of the glass right of the lenses. */
    private val middleX = (rear.cutoutUnits + Panel.WIDTH) / 2f
    private val clock = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "guest-curtain-clock").apply { isDaemon = true } }
    private val lock = Any()
    private var from = 0f
    private var to = 0f
    private var startMs = 0L
    private var lengthMs = 1L
    private var pending: ScheduledFuture<*>? = null
    /** How many [rise]s are waiting for their [fall]: it clears when the last has. */
    private var holds = 0

    // Icon-to-screen-edges launch morph state (guarded by [lock]).
    private var morphActive = false
    private val morphFrom = RectF()
    private val morphTo = RectF()
    private var morphIcon: Bitmap? = null
    private var morphColor = 0xFF16161A.toInt()
    private var morphStartMs = 0L

    private fun now() = android.os.SystemClock.uptimeMillis()

    private fun at(nowMs: Long): Float = synchronized(lock) {
        val t = ((nowMs - startMs) / lengthMs.toFloat()).coerceIn(0f, 1f)
        from + (to - from) * (t * t * (3f - 2f * t))
    }

    /** Up it comes, from wherever it is. Any thread. */
    fun rise() {
        val wasMorph: Boolean
        synchronized(lock) {
            wasMorph = morphActive && holds > 0
            if (!wasMorph) {
                morphActive = false
                morphIcon = null
                val n = now()
                from = at(n); to = 1f; startMs = n; lengthMs = IN_MS
            }
            holds++
            pending?.cancel(false)
            // Let fall by itself if nobody does.
            pending = clock.schedule({ synchronized(lock) { holds = 0 }; clear() }, HOLD_MAX_MS, TimeUnit.MILLISECONDS)
        }
        if (!wasMorph) {
            if (!overlay.begin()) Log.i(TAG, "guest curtain: no layer for it — the change shows as it is")
            overlay.changed()
        }
    }

    /**
     * HyperOS / iOS-style launch transition: expands smoothly from [iconRect] to [targetRect]
     * in panel coordinates, carrying [icon] before fading into the launched app.
     * [startBlur] seeds the blur from the active sheet's blur (e.g. 64/200 = 0.32f) so there
     * is zero unblurred flash when handing off from the app drawer.
     */
    fun riseFromIcon(iconRect: RectF, targetRect: RectF, icon: Bitmap?, startBlur: Float = 0.32f) {
        val bg = sampleIconBg(icon)
        synchronized(lock) {
            morphActive = true
            morphFrom.set(iconRect)
            morphTo.set(targetRect)
            morphIcon = icon
            morphColor = bg
            holds++
            pending?.cancel(false)
            val n = now()
            morphStartMs = n
            from = startBlur.coerceIn(0f, 1f); to = 1f; startMs = n; lengthMs = MORPH_BLUR_IN_MS
            pending = clock.schedule({ synchronized(lock) { holds = 0 }; clear() }, HOLD_MAX_MS, TimeUnit.MILLISECONDS)
        }
        if (!overlay.begin()) Log.i(TAG, "guest curtain: no layer for it — the change shows as it is")
        overlay.changed()
    }

    /** The work is done: a moment for the new app's picture, and it clears. Any thread. */
    fun fall() {
        synchronized(lock) {
            holds = (holds - 1).coerceAtLeast(0)
            if (holds > 0) return
            pending?.cancel(false)
            val delay = if (morphActive) {
                maxOf(MORPH_SETTLE_MS, (morphStartMs + MORPH_IN_MS) - now())
            } else {
                SETTLE_MS
            }
            pending = clock.schedule({ clear() }, delay, TimeUnit.MILLISECONDS)
        }
    }

    private fun clear() {
        synchronized(lock) {
            val n = now()
            from = at(n); to = 0f; startMs = n; lengthMs = if (morphActive) MORPH_OUT_MS else OUT_MS
            pending = clock.schedule({
                // Still on its way down (not risen again since): the layers go.
                val gone = synchronized(lock) { to == 0f && holds == 0 }
                if (gone) {
                    synchronized(lock) { morphActive = false; morphIcon = null }
                    overlay.end()
                }
            }, lengthMs + 40L, TimeUnit.MILLISECONDS)
        }
        overlay.changed()
    }

    override fun frame(): Float = at(now())

    override fun painter() = object : ShellOverlay.Painter {
        private val dim = Paint()
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val cardRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val box = RectF()
        private val iconBox = RectF()

        override fun draw(canvas: Canvas, progress: Float): Boolean {
            val isMorph: Boolean
            val fLeft: Float; val fTop: Float; val fRight: Float; val fBottom: Float
            val tLeft: Float; val tTop: Float; val tRight: Float; val tBottom: Float
            val icon: Bitmap?
            val bgColor: Int
            val mStart: Long
            val animEnd: Long
            synchronized(lock) {
                isMorph = morphActive
                fLeft = morphFrom.left; fTop = morphFrom.top; fRight = morphFrom.right; fBottom = morphFrom.bottom
                tLeft = morphTo.left; tTop = morphTo.top; tRight = morphTo.right; tBottom = morphTo.bottom
                icon = morphIcon
                bgColor = morphColor
                mStart = morphStartMs
                animEnd = startMs + lengthMs
            }
            val n = now()
            if (isMorph) {
                val raw = ((n - mStart) / MORPH_IN_MS.toFloat()).coerceIn(0f, 1f)
                val e = Spring.unit(raw)
                val l = fLeft + (tLeft - fLeft) * e
                val t = fTop + (tTop - fTop) * e
                val r = fRight + (tRight - fRight) * e
                val b = fBottom + (tBottom - fBottom) * e
                box.set(l, t, r, b)
                val startRad = minOf(fRight - fLeft, fBottom - fTop) * 0.22f
                val endRad = 28f
                val rad = startRad + (endRad - startRad) * e
                val cardIn = (raw / 0.14f).coerceIn(0f, 1f)
                val cardFade = if (progress < 0.999f && raw >= 0.99f) progress else cardIn * (0.45f + 0.55f * progress)
                val cardAlpha = Math.round(255f * cardFade).coerceIn(0, 255)
                cardPaint.color = (bgColor and 0x00FFFFFF) or (cardAlpha shl 24)
                canvas.drawRoundRect(box, rad, rad, cardPaint)
                val rimAlpha = Math.round(56f * cardFade).coerceIn(0, 255)
                if (rimAlpha > 0) {
                    cardRim.color = 0xFFFFFF or (rimAlpha shl 24)
                    canvas.drawRoundRect(box, rad, rad, cardRim)
                }
                if (icon != null) {
                    val iconFade = (1f - ((e - 0.45f) / 0.50f).coerceIn(0f, 1f)) * cardFade
                    val ia = Math.round(255f * iconFade).coerceIn(0, 255)
                    if (ia > 0) {
                        val baseSize = minOf(fRight - fLeft, fBottom - fTop)
                        val curSize = baseSize * (1f + 0.65f * e)
                        val cx = box.centerX()
                        val cy = box.centerY()
                        iconBox.set(cx - curSize / 2f, cy - curSize / 2f, cx + curSize / 2f, cy + curSize / 2f)
                        iconPaint.alpha = ia
                        canvas.drawBitmap(icon, null, iconBox, iconPaint)
                        iconPaint.alpha = 255
                    }
                }
                return progress > 0.004f || n <= animEnd + 32L
            }
            // Over the overlay's own light dim: darker, so the change under it is not seen through the blur.
            dim.color = (Math.round(255 * DIM * progress).coerceIn(0, 255)) shl 24
            canvas.drawRect(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), dim)
            // THE LOADER: something is happening, while the rear itself shows nothing of it. A
            // faint ring, and an arc of light going round it, breathing longer and shorter as it
            // goes; in and out with the curtain.
            val t = n / 1000f
            val cy = Panel.HEIGHT / 2f
            box.set(middleX - LOADER_R, cy - LOADER_R, middleX + LOADER_R, cy + LOADER_R)
            ring.strokeWidth = LOADER_W
            ring.color = 0xFFFFFF or (Math.round(255 * 0.18f * progress) shl 24)
            canvas.drawOval(box, ring)
            val sweep = 90f + 60f * Math.sin(t * 3.1).toFloat()
            ring.color = 0xFFFFFF or (Math.round(255 * 0.95f * progress) shl 24)
            canvas.drawArc(box, (t * 300f) % 360f, sweep, false, ring)
            // Moving of itself for as long as it shows: the loader turns.
            return progress > 0.004f || n <= animEnd + 32L
        }
    }

    private fun sampleIconBg(icon: Bitmap?): Int {
        if (icon == null || icon.width <= 0 || icon.height <= 0) return 0xFF16161A.toInt()
        var r = 0L; var g = 0L; var b = 0L; var count = 0
        val w = icon.width; val h = icon.height
        val stepX = maxOf(1, w / 6); val stepY = maxOf(1, h / 6)
        for (y in stepY until h step stepY) {
            for (x in stepX until w step stepX) {
                val px = icon.getPixel(x, y)
                if (Color.alpha(px) > 128) {
                    r += Color.red(px)
                    g += Color.green(px)
                    b += Color.blue(px)
                    count++
                }
            }
        }
        if (count == 0) return 0xFF16161A.toInt()
        // Keep the icon's colour rich rather than near-black so the expanding container feels like the app.
        val dr = ((r / count) * 0.85f).toInt().coerceIn(30, 230)
        val dg = ((g / count) * 0.85f).toInt().coerceIn(30, 230)
        val db = ((b / count) * 0.85f).toInt().coerceIn(34, 230)
        return Color.rgb(dr, dg, db)
    }

    private companion object {
        const val TAG = "NewRearUiRear"
        /** Up, the wait for the new app's first picture, and clear again. */
        const val IN_MS = 70L
        const val SETTLE_MS = 25L
        const val OUT_MS = 100L
        const val MORPH_BLUR_IN_MS = 110L
        const val MORPH_IN_MS = 290L
        const val MORPH_SETTLE_MS = 35L
        const val MORPH_OUT_MS = 180L
        /** A curtain nobody lets fall comes down after this. */
        const val HOLD_MAX_MS = 6_000L
        /** Its own dim at full, over the overlay's. */
        const val DIM = 0.42f
        /** How much the rear is blurred under it, in SurfaceFlinger px: enough that what moves under it is not made out. */
        const val BLUR = 200
        /** The loader: its ring's radius and width, in panel units. */
        const val LOADER_R = 26f
        const val LOADER_W = 5f
    }
}
