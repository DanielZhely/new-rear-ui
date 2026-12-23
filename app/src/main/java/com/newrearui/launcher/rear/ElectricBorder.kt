package com.newrearui.launcher.rear

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * The portal frame's line: vue-bits' Electric Border
 * (https://vue-bits.dev/animations/electric-border), ported. A shape's outline, sampled
 * every [STEP] px, each point pushed off it by octaved value noise that moves with time.
 *
 * TRIMMED FROM THE ORIGINAL, ON PURPOSE. The literal port (tools/spikes/PortalFrameSpike)
 * ran ten octaves on a sine hash at a point every 2 px and managed 16 fps on the rear;
 * the budget is a frame under 8 ms. Six octaves carry nearly all of the visible jitter
 * (the rest sum to under 12% of the amplitude), and a point every 4 px is still under a
 * line's width apart once blurred.
 *
 * Pure — flat x,y arrays — so it is tested on the JVM; PortalFrame makes Paths of them.
 */
object ElectricBorder {

    sealed interface Shape {
        /** Outline length in px. */
        val length: Float
        /** The point a fraction [t] (0..1) of the way round, clockwise from the top. */
        fun at(t: Float, out: FloatArray, index: Int)

        data class Circle(val cx: Float, val cy: Float, val r: Float) : Shape {
            override val length get() = (2 * PI * r).toFloat()
            override fun at(t: Float, out: FloatArray, index: Int) {
                val a = t * 2 * PI - PI / 2
                out[index] = cx + r * cos(a).toFloat()
                out[index + 1] = cy + r * sin(a).toFloat()
            }
        }

        /**
         * A rectangle with its right corners rounded by [r] and its left ones by [leftR] —
         * the same unless said otherwise. The rear's usable screen is square on its left,
         * where it meets the lens strip, and round on its right, where the glass is.
         */
        data class Rounded(
            val left: Float, val top: Float, val right: Float, val bottom: Float, val r: Float,
            val leftR: Float = r,
        ) : Shape {
            private val sw get() = (right - left - r - leftR).coerceAtLeast(0f)
            private val shRight get() = (bottom - top - 2 * r).coerceAtLeast(0f)
            private val shLeft get() = (bottom - top - 2 * leftR).coerceAtLeast(0f)
            private val arc get() = if (r > 0f) (PI * r / 2).toFloat() else 0f
            private val arcLeft get() = if (leftR > 0f) (PI * leftR / 2).toFloat() else 0f
            override val length get() = 2 * sw + shRight + shLeft + 2 * arc + 2 * arcLeft
            override fun at(t: Float, out: FloatArray, index: Int) {
                var d = t * length
                fun put(x: Float, y: Float) { out[index] = x; out[index + 1] = y }
                fun corner(cx: Float, cy: Float, radius: Float, start: Double, p: Float) {
                    val a = start + p.coerceIn(0f, 1f) * PI / 2
                    put(cx + radius * cos(a).toFloat(), cy + radius * sin(a).toFloat())
                }
                if (d <= sw) return put(left + leftR + d, top); d -= sw
                if (arc > 0f && d <= arc) return corner(right - r, top + r, r, -PI / 2, d / arc); d -= arc
                if (d <= shRight) return put(right, top + r + d); d -= shRight
                if (arc > 0f && d <= arc) return corner(right - r, bottom - r, r, 0.0, d / arc); d -= arc
                if (d <= sw) return put(right - r - d, bottom); d -= sw
                if (arcLeft > 0f && d <= arcLeft) return corner(left + leftR, bottom - leftR, leftR, PI / 2, d / arcLeft); d -= arcLeft
                if (d <= shLeft) return put(left, bottom - leftR - d); d -= shLeft
                if (arcLeft <= 0f) return put(left, top)
                corner(left + leftR, top + leftR, leftR, PI, d / arcLeft)
            }
        }
    }

    /** Between outline points, in px. */
    const val STEP = 4f
    /** The original's 0.12, its "chaos". */
    private const val AMPLITUDE = 0.12f
    private const val OCTAVES = 6
    const val REACH = 22f

    private fun count(shape: Shape) = maxOf(2, (shape.length / STEP).toInt() + 1)

    fun outline(shape: Shape): FloatArray {
        val n = count(shape)
        val out = FloatArray(n * 2)
        for (i in 0 until n) shape.at(i / (n - 1f), out, i * 2)
        return out
    }

    /** Returns a reusable-buffer-friendly point array; reuses [reuse] if its size matches. */
    fun bolt(shape: Shape, time: Float, reuse: FloatArray? = null): FloatArray {
        val n = count(shape)
        val out = if (reuse != null && reuse.size == n * 2) reuse else FloatArray(n * 2)
        for (i in 0 until n) shape.at(i / (n - 1f), out, i * 2)
        val peak = peak()
        for (i in 0 until n) {
            val t = i / (n - 1f)
            out[i * 2] += octaved(t * 8f, time, 0) / peak * REACH
            out[i * 2 + 1] += octaved(t * 8f, time, 1) / peak * REACH
        }
        return out
    }

    /** The noise sum's largest possible size, so [REACH] is a true bound. */
    private fun peak(): Float {
        var a = AMPLITUDE; var sum = 0f
        for (i in 0 until OCTAVES) { if (i > 0) sum += a; a *= 0.7f }
        return sum
    }

    private fun octaved(x: Float, time: Float, seed: Int): Float {
        var y = 0f
        var amplitude = AMPLITUDE
        var frequency = 10f
        for (i in 0 until OCTAVES) {
            // The original's baseFlatness 0: the first, broadest octave is flat.
            if (i > 0) y += amplitude * noise(frequency * x + seed * 100, time * frequency * 0.3f)
            frequency *= 1.6f
            amplitude *= 0.7f
        }
        return y
    }

    /** Value noise in -1..1 with smoothstep between lattice points. */
    private fun noise(x: Float, y: Float): Float {
        val i = floor(x); val j = floor(y)
        val fx = x - i; val fy = y - j
        val a = hash(i, j); val b = hash(i + 1, j); val c = hash(i, j + 1); val d = hash(i + 1, j + 1)
        val ux = fx * fx * (3 - 2 * fx); val uy = fy * fy * (3 - 2 * fy)
        return a * (1 - ux) * (1 - uy) + b * ux * (1 - uy) + c * (1 - ux) * uy + d * ux * uy
    }

    /** An integer hash of a lattice point, -1..1: no sine, the original's one cost. */
    private fun hash(x: Float, y: Float): Float {
        var h = x.toInt() * 374761393 + y.toInt() * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 32767.5f - 1f
    }
}
