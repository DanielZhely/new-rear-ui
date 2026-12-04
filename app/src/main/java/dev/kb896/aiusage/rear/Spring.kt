package dev.kb896.aiusage.rear

import kotlin.math.exp

/**
 * Critically-damped spring curve for rear UI motion.
 *
 * Unlike ease-out power curves (which jump at 3x–5x speed on frame 1 even from rest), a
 * critically-damped spring starts at the exact current velocity (zero when tapped or
 * released from a stop) and settles smoothly with zero overshoot.
 */
object Spring {

    private const val OMEGA = 4.8f
    private const val TAIL_START = 0.78f

    /**
     * Value at [elapsedMs] moving from [from] to [to] with initial [velocity] (in the same
     * units per millisecond as [from] and [to]), over a settle window of [durationMs].
     */
    fun at(from: Float, to: Float, velocity: Float, elapsedMs: Long, durationMs: Long): Float {
        if (elapsedMs <= 0L) return from
        if (durationMs <= 0L || elapsedMs >= durationMs) return to
        val t = elapsedMs.toFloat() / durationMs.toFloat()
        val x0 = from - to
        val rawV0 = velocity * durationMs.toFloat()
        // Cap inward velocity at OMEGA * |x0| so a fast slam from near the target never overshoots.
        val v0 = when {
            x0 < 0f && rawV0 > 0f -> minOf(rawV0, OMEGA * (-x0))
            x0 > 0f && rawV0 < 0f -> maxOf(rawV0, -OMEGA * x0)
            else -> rawV0
        }
        val decay = exp(-OMEGA * t)
        val x = (x0 + (v0 + OMEGA * x0) * t) * decay
        val tail = ((t - TAIL_START) / (1f - TAIL_START)).coerceIn(0f, 1f)
        val tailSmooth = tail * tail * (3f - 2f * tail)
        return to + x * (1f - tailSmooth)
    }

    /** Normalized 0..1 spring curve from rest (zero initial velocity). */
    fun unit(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        if (u <= 0f) return 0f
        if (u >= 1f) return 1f
        val decay = exp(-OMEGA * u)
        val tail = ((u - TAIL_START) / (1f - TAIL_START)).coerceIn(0f, 1f)
        val tailSmooth = tail * tail * (3f - 2f * tail)
        return 1f - (1f + OMEGA * u) * decay * (1f - tailSmooth)
    }
}
