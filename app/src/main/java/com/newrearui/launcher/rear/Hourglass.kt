package com.newrearui.launcher.rear

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

/**
 * THE HOURGLASS ON A COUNTDOWN'S CARD (the owner, 2026-11-16: a snoozed alarm's, and the clock's
 * timer's). Not a real timer: the figures beside it count; this only says "running down".
 *
 * ONE LOOP of [LOOP] seconds, and its end is the same picture as its start. It opens with the
 * turn: half a turn on a spring, past upright and back. The sand starts as soon as the full bulb
 * is above the neck, while the glass is still leaning, so the first grains meet the wall and run
 * down it; it leans and slides with the turn, hollows towards the neck as it runs low, and the
 * last grains fall into a small mound — which is the mound the next loop's turn tips over.
 *
 * Pure: the motion, and where the sand lies. In units of its own, the glass upright about the
 * origin, y down; [BOX] of them across leaves it room to turn. HourglassPainter draws it.
 */
object Hourglass {
    const val LOOP = 5f
    /** The sand starts, lasts, and has all left the top bulb, seconds into the loop. */
    const val POUR_AT = 0.24f
    const val POUR = 4.1f
    const val POUR_END = POUR_AT + POUR
    /** How long a grain is on its way down, about: the bottom bulb fills that much behind. */
    const val FALL = 0.2f
    const val GRAVITY = 1800f

    /** The glass: half its width, half its height, half its neck. Boxy: straight walls, a short shoulder. */
    const val HW = 30f
    const val HH = 46f
    const val NECK = 4.5f
    /** The square it turns in. */
    const val BOX = 140f

    /** How much of a bulb the sand fills when it is all in one. */
    const val FULL = 0.8f
    /** The mound the sand is left in, and the steepest slope it holds while the glass turns (radians). */
    const val HEAP = 5f
    const val REPOSE = 0.48f

    fun smooth(v: Float): Float { val x = v.coerceIn(0f, 1f); return x * x * (3f - 2f * x) }

    /** The glass's angle [t] seconds into the loop, radians: 0 to half a turn, some 17 degrees past it on the way. */
    fun turnAt(t: Float): Float {
        if (t <= 0f) return 0f
        val z = 0.6f; val w = 7.2f; val wd = w * sqrt(1f - z * z)
        val swing = exp(-z * w * t) * (cos(wd * t) + z * w / wd * sin(wd * t))
        return Math.PI.toFloat() * (1f - swing * (1f - smooth((t - 1f) / 0.7f)))
    }

    /** How far the sand's top leans, radians: the glass carries it round, and it keeps running back to level. */
    fun leanAt(t: Float): Float {
        val from = maxOf(0f, t - 0.8f)
        val n = 28
        val h = (t - from) / n
        if (h <= 0f) return 0f
        var sum = 0f
        for (i in 0 until n) {
            val s = from + (i + 0.5f) * h
            sum += (turnAt(s + h / 2f) - turnAt(s - h / 2f)) * exp(-8f * (t - s))
        }
        return REPOSE * tanh(sum / REPOSE)
    }

    /** The share of the sand that has run through, [u] of the way through the pour. */
    fun poured(u: Float): Float {
        val x = u.coerceIn(0f, 1f)
        return x - 0.45f * sin(2f * Math.PI.toFloat() * x) / (2f * Math.PI.toFloat())
    }

    /** How hard it is running, 0..1: it starts and ends as a thinner thread. */
    fun flow(u: Float): Float = if (u <= 0f || u >= 1f) 0f else (1f - 0.45f * cos(2f * Math.PI.toFloat() * u)) / 1.45f

    fun mound(x: Float): Float { val v = 1f - (x / 20f) * (x / 20f); return if (v > 0f) v * v else 0f }

    /** A grain's own number, 0..1, the same every loop. */
    fun rnd(k: Float): Float { val v = sin(k * 127.1 + 311.7) * 43758.5453; return (v - floor(v)).toFloat() }

    /** The top bulb's outline; the bottom one is it turned half round. */
    val bulbX: FloatArray
    val bulbY: FloatArray
    val points: Int

    init {
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        fun at(x: Float, y: Float) { xs += x; ys += y }
        fun cubic(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float, drop: Int) {
            val n = 18
            for (i in 1..n - drop) {
                val t = i / n.toFloat(); val m = 1f - t
                at(m * m * m * x0 + 3f * m * m * t * x1 + 3f * m * t * t * x2 + t * t * t * x3,
                    m * m * m * y0 + 3f * m * m * t * y1 + 3f * m * t * t * y2 + t * t * t * y3)
            }
        }
        at(-HW, -HH); at(HW, -HH)
        cubic(HW, -HH, HW, -HH * 0.1f, NECK + 9f, -HH * 0.14f, NECK, 0f, 0)
        at(-NECK, 0f)
        cubic(-NECK, 0f, -NECK - 9f, -HH * 0.14f, -HW, -HH * 0.1f, -HW, -HH, 1)
        bulbX = xs.toFloatArray(); bulbY = ys.toFloatArray(); points = xs.size
    }

    /**
     * The sand in one bulb, however the glass is turned: everything in the bulb under a top that
     * leans, mounds and hollows as [settle] is told, set at the height that leaves as much sand
     * in the bulb as there should be. Keeps its own room: one of these per bulb, used every frame.
     */
    class Sand {
        /** The bulb as it is turned now. */
        val x = FloatArray(points)
        val y = FloatArray(points)
        var present = false
            private set
        private var level = 0f
        private var lean = 0f
        private var heap = 0f
        private var hollow = 0f
        // The bulb in upright strips a unit wide: where each enters and leaves the glass.
        private val cuts = FloatArray(STRIPS * CUTS)
        private val count = IntArray(STRIPS)
        private val lift = FloatArray(STRIPS)

        private fun shape(at: Float) = lean * at - heap * mound(at) + hollow * exp(-at * at / 81f)

        /** Where the sand's top is at [at] across. */
        fun topAt(at: Float) = level + shape(at)

        /**
         * [lower]: the bulb that is at the bottom when the glass stands at 0. [amount] of a bulb,
         * its top leaning by [lean] (a slope), under a mound [heap] high and a hollow [hollow] deep.
         */
        fun settle(lower: Boolean, angle: Float, amount: Float, lean: Float, heap: Float, hollow: Float) {
            val c = cos(angle); val s = sin(angle); val sign = if (lower) -1f else 1f
            for (i in 0 until points) {
                val bx = sign * bulbX[i]; val by = sign * bulbY[i]
                x[i] = bx * c - by * s; y[i] = bx * s + by * c
            }
            this.lean = lean; this.heap = heap; this.hollow = hollow
            present = amount > 0.002f
            if (!present) return
            for (j in 0 until STRIPS) {
                val at = FIRST + j + 0.5f
                var n = 0
                for (i in 0 until points) {
                    val k = (i + 1) % points
                    if ((x[i] <= at) != (x[k] <= at) && n < CUTS) {
                        val v = y[i] + (y[k] - y[i]) * (at - x[i]) / (x[k] - x[i])
                        var p = n
                        while (p > 0 && cuts[j * CUTS + p - 1] > v) { cuts[j * CUTS + p] = cuts[j * CUTS + p - 1]; p-- }
                        cuts[j * CUTS + p] = v
                        n++
                    }
                }
                count[j] = n
                lift[j] = shape(at)
            }
            val want = amount * under(-1e4f)
            var a = -160f; var b = 160f
            repeat(26) { val mid = (a + b) / 2f; if (under(mid) > want) a = mid else b = mid }
            level = (a + b) / 2f
        }

        private fun under(level: Float): Float {
            var sum = 0f
            for (j in 0 until STRIPS) {
                val top = level + lift[j]
                var k = 0
                while (k + 1 < count[j]) {
                    val lo = cuts[j * CUTS + k + 1]
                    if (lo > top) sum += lo - maxOf(cuts[j * CUTS + k], top)
                    k += 2
                }
            }
            return sum
        }

        private companion object {
            const val FIRST = -64f
            const val STRIPS = 128
            const val CUTS = 6
        }
    }
}

/** Draws [Hourglass]. One of these for a view; nothing is made new in a frame but a gradient when the colours change. */
class HourglassPainter {
    private val from = Hourglass.Sand()
    private val into = Hourglass.Sand()
    private val glass = Path()
    private val work = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var grad: LinearGradient? = null
    private var gradHot = 0
    private var gradBase = 0
    // The way a grain goes from the neck, and how far along it each corner is.
    private val wayX = FloatArray(Hourglass.points + 4)
    private val wayY = FloatArray(Hourglass.points + 4)
    private val wayAt = FloatArray(Hourglass.points + 4)
    private var way = 0

    init {
        val w = Hourglass.HW; val h = Hourglass.HH; val n = Hourglass.NECK
        glass.moveTo(-w, -h); glass.lineTo(w, -h)
        glass.cubicTo(w, -h * 0.1f, n + 9f, -h * 0.14f, n, 0f)
        glass.cubicTo(n + 9f, h * 0.14f, w, h * 0.1f, w, h)
        glass.lineTo(-w, h)
        glass.cubicTo(-w, h * 0.1f, -n - 9f, h * 0.14f, -n, 0f)
        glass.cubicTo(-n - 9f, -h * 0.14f, -w, -h * 0.1f, -w, -h)
        glass.close()
    }

    /**
     * In a square [box] across about ([cx], [cy]), [t] seconds into its loop. [line]: its edge
     * and caps (with its own alpha). The sand goes from [hot] at the top to [base] at the bottom.
     */
    fun draw(canvas: Canvas, cx: Float, cy: Float, box: Float, t: Float, line: Int, hot: Int, base: Int) {
        val angle = Hourglass.turnAt(t)
        val deg = Math.toDegrees(angle.toDouble()).toFloat()
        val lean = tan(Hourglass.leanAt(t))
        val u = (t - Hourglass.POUR_AT) / Hourglass.POUR
        val gone = Hourglass.poured(u)
        val landed = Hourglass.poured((t - Hourglass.POUR_AT - Hourglass.FALL) / Hourglass.POUR)
        // The mound left from the last loop slumps as the glass tips; the bulb that is emptying
        // hollows towards the neck, more as it runs low; the one that is filling grows a new mound.
        val slump = Hourglass.HEAP * (1f - Hourglass.smooth(t / 0.35f))
        val hollow = Hourglass.smooth((t - Hourglass.POUR_AT) / 0.6f) * (3f + 10f * gone.pow(1.3f))
        val heap = Hourglass.HEAP * Hourglass.smooth(landed / 0.12f)
        // The loop opens with all the sand in the bulb at the bottom, which the turn carries to
        // the top; it ends with all of it in the other, now at the bottom, under the same mound.
        from.settle(lower = true, angle, Hourglass.FULL * (1f - gone), lean, slump, hollow)
        into.settle(lower = false, angle, Hourglass.FULL * landed, lean, heap, 0f)

        if (hot != gradHot || base != gradBase || grad == null) {
            grad = LinearGradient(0f, -Hourglass.HH, 0f, Hourglass.HH, hot, base, Shader.TileMode.CLAMP)
            gradHot = hot; gradBase = base
        }
        val s = box / Hourglass.BOX
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(s, s)

        // The glass's body.
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = (line and 0xFFFFFF) or (0x12 shl 24)
        canvas.save(); canvas.rotate(deg); canvas.drawPath(glass, paint); canvas.restore()

        // The sand, laid out against the card, not the glass, and kept inside the glass.
        canvas.save()
        canvas.rotate(deg); canvas.clipPath(glass); canvas.rotate(-deg)
        paint.color = 0xFFFFFFFF.toInt()
        paint.shader = grad
        pour(canvas, from)
        pour(canvas, into)
        paint.shader = null
        paint.color = hot
        thread(canvas, t, u)
        canvas.restore()

        // The glass's edge and its two caps: these turn with it.
        canvas.rotate(deg)
        paint.color = line
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(glass, paint)
        paint.style = Paint.Style.FILL
        paint.color = line or (0xFF shl 24)
        val w = Hourglass.HW + 6f
        canvas.drawRoundRect(-w, -Hourglass.HH - 9f, w, -Hourglass.HH - 1f, 2.5f, 2.5f, paint)
        canvas.drawRoundRect(-w, Hourglass.HH + 1f, w, Hourglass.HH + 9f, 2.5f, 2.5f, paint)
        canvas.restore()
    }

    /** Everything under the sand's top, kept inside its own bulb. */
    private fun pour(canvas: Canvas, sand: Hourglass.Sand) {
        if (!sand.present) return
        canvas.save()
        work.rewind()
        work.moveTo(sand.x[0], sand.y[0])
        for (i in 1 until Hourglass.points) work.lineTo(sand.x[i], sand.y[i])
        work.close()
        canvas.clipPath(work)
        work.rewind()
        work.moveTo(-66f, sand.topAt(-66f))
        var at = -64f
        while (at <= 66f) { work.lineTo(at, sand.topAt(at)); at += 2f }
        work.lineTo(66f, 120f); work.lineTo(-66f, 120f); work.close()
        canvas.drawPath(work, paint)
        canvas.restore()
    }

    /**
     * The way a grain goes from the neck: straight down until it meets the sand or the glass,
     * and if it is the glass (as while the glass is still leaning), down along the wall from
     * there, a little inside it. False: the bulb it would fall into is not under the neck yet.
     */
    private fun layWay(): Boolean {
        val n = Hourglass.points
        val x = into.x; val y = into.y
        var hit = Float.MAX_VALUE; var edge = -1
        var mx = 0f; var my = 0f
        for (i in 0 until n) {
            val k = (i + 1) % n
            mx += x[i] / n; my += y[i] / n
            if ((x[i] <= 0f) != (x[k] <= 0f)) {
                val v = y[i] - (y[k] - y[i]) * x[i] / (x[k] - x[i])
                if (v > 1f && v < hit) { hit = v; edge = i }
            }
        }
        if (edge < 0) return false
        way = 0
        fun add(ax: Float, ay: Float, inside: Boolean) {
            var px = ax; var py = ay
            if (inside) {
                val dx = mx - ax; val dy = my - ay
                val d = hypot(dx, dy).takeIf { it > 0f } ?: 1f
                px += dx / d * 2.8f; py += dy / d * 2.8f
            }
            wayAt[way] = if (way == 0) 0f else wayAt[way - 1] + hypot(px - wayX[way - 1], py - wayY[way - 1])
            wayX[way] = px; wayY[way] = py; way++
        }
        add(0f, 0f, false)
        val top = if (into.present) into.topAt(0f) else Float.MAX_VALUE
        if (top <= hit) { add(0f, maxOf(0.5f, top + 1f), false); return true }
        add(0f, hit, true)
        var cx = 0f; var cy = hit
        val k0 = (edge + 1) % n
        val step = if (y[k0] > y[edge]) 1 else -1
        var i = if (step > 0) k0 else edge
        for (turn in 0 until n) {
            if (y[i] <= cy + 0.01f || way >= wayX.size) break
            if (into.present && y[i] >= into.topAt(x[i])) {
                val f0 = cy - into.topAt(cx); val f1 = y[i] - into.topAt(x[i])
                val denom = f0 - f1
                val r = if (kotlin.math.abs(denom) <= 1e-6f) 0f else (f0 / denom).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
                add(cx + (x[i] - cx) * r, cy + (y[i] - cy) * r, true)
                break
            }
            add(x[i], y[i], true)
            cx = x[i]; cy = y[i]
            i = (i + step + n) % n
        }
        return true
    }

    /**
     * The falling sand: a short taper at the neck that breaks up into separate grains, each
     * with its own small drift, speeding up as they fall.
     */
    private fun thread(canvas: Canvas, t: Float, u: Float) {
        if (t <= Hourglass.POUR_AT || t > Hourglass.POUR_END + 0.6f || !layWay()) return
        val total = wayAt[way - 1]
        if (!total.isFinite() || total <= 0f) return
        if (t < Hourglass.POUR_END) {
            val wide = 1.2f + 1.8f * Hourglass.flow(u) * Hourglass.smooth((Hourglass.POUR_END - t) / 0.2f)
            val since = t - Hourglass.POUR_AT
            val reach = minOf(14f, wayAt[1], 0.5f * Hourglass.GRAVITY * since * since)
            work.rewind()
            work.moveTo(-wide / 2f, -0.5f); work.lineTo(wide / 2f, -0.5f); work.lineTo(0.4f, reach); work.lineTo(-0.4f, reach); work.close()
            canvas.drawPath(work, paint)
        }
        val every = 0.011f
        val longest = sqrt(2f * total / Hourglass.GRAVITY)
        val first = maxOf(0, kotlin.math.ceil((t - longest - Hourglass.POUR_AT) / every).toInt())
        val last = minOf(floor((t - Hourglass.POUR_AT) / every).toInt(), floor(Hourglass.POUR / every).toInt())
        for (k in first..last) {
            val born = Hourglass.POUR_AT + k * every
            val fell = 0.5f * Hourglass.GRAVITY * (t - born) * (t - born)
            if (fell >= total || Hourglass.rnd(k * 1.7f) > 0.4f + 0.6f * Hourglass.flow((born - Hourglass.POUR_AT) / Hourglass.POUR)) continue
            var i = 1
            while (i < way - 1 && wayAt[i] < fell) i++
            val span = (wayAt[i] - wayAt[i - 1]).takeIf { it > 0f } ?: 1f
            val f = (fell - wayAt[i - 1]) / span
            val gx = wayX[i - 1] + (wayX[i] - wayX[i - 1]) * f + (Hourglass.rnd(k.toFloat()) - 0.5f) * (0.7f + fell * 0.05f)
            val gy = wayY[i - 1] + (wayY[i] - wayY[i - 1]) * f
            canvas.drawCircle(gx, gy, 0.75f + 0.55f * Hourglass.rnd(k + 0.5f), paint)
        }
    }
}
