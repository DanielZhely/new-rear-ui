package com.newrearui.launcher.rear

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Critically-damped spring curve and continuous 2nd-order physics spring for rear UI motion.
 *
 * Unlike ease-out power curves (which jump at 3x–5x speed on frame 1 even from rest), a
 * spring starts at the exact current velocity and settles smoothly, preserving continuous
 * momentum across mid-flight gesture catches and reversals.
 */
object Spring {

    private const val OMEGA = 6.2f
    private const val TAIL_START = 0.84f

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

    /** Instantaneous velocity (units/ms) of [at] at [elapsedMs], for seamless mid-flight retargets. */
    fun velocityAt(from: Float, to: Float, velocity: Float, elapsedMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L || elapsedMs >= durationMs) return 0f
        if (elapsedMs <= 0L) return velocity
        val dt = 1L
        val a = at(from, to, velocity, (elapsedMs - dt).coerceAtLeast(0L), durationMs)
        val b = at(from, to, velocity, (elapsedMs + dt).coerceAtMost(durationMs), durationMs)
        val span = ((elapsedMs + dt).coerceAtMost(durationMs) - (elapsedMs - dt).coerceAtLeast(0L)).coerceAtLeast(1L)
        return (b - a) / span.toFloat()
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

/**
 * Exact analytical 2nd-order damped harmonic oscillator (stiffness k, damping ratio zeta).
 * Conserves exact (value, velocity) across retargets, reversals, and variable refresh rates.
 */
class PhysicsSpring(
    private val stiffness: Float = 380f,
    private val dampingRatio: Float = 0.86f,
    private val restEpsilon: Float = 0.001f,
) {
    var value: Float = 0f
        private set
    var velocity: Float = 0f
        private set
    var target: Float = 0f
        private set
    private var lastMs: Long = 0L

    val settled: Boolean
        get() = kotlin.math.abs(value - target) <= restEpsilon && kotlin.math.abs(velocity) <= restEpsilon * 4f

    fun snap(to: Float, nowMs: Long = 0L) {
        value = to
        target = to
        velocity = 0f
        lastMs = nowMs
    }

    fun retarget(to: Float, nowMs: Long, addVelocity: Float = 0f) {
        if (lastMs > 0L && nowMs > lastMs) step(nowMs)
        target = to
        velocity += addVelocity
        lastMs = nowMs
    }

    fun step(nowMs: Long): Float {
        if (lastMs <= 0L) {
            lastMs = nowMs
            return value
        }
        val dt = ((nowMs - lastMs).coerceIn(0L, 64L)) / 1000f
        lastMs = nowMs
        if (dt <= 0f || settled) {
            if (settled) { value = target; velocity = 0f }
            return value
        }
        val omega = sqrt(stiffness.coerceAtLeast(1f))
        val zeta = dampingRatio.coerceAtLeast(0.05f)
        val x0 = value - target
        val v0 = velocity
        val nx: Float
        val nv: Float
        if (zeta < 0.999f) {
            val wd = omega * sqrt(1f - zeta * zeta)
            val decay = exp(-zeta * omega * dt)
            val c = cos(wd * dt)
            val s = sin(wd * dt)
            val b = (v0 + zeta * omega * x0) / wd
            nx = decay * (x0 * c + b * s)
            nv = decay * ((b * wd - x0 * zeta * omega) * c - (x0 * wd + b * zeta * omega) * s)
        } else {
            val decay = exp(-omega * dt)
            val a = x0
            val b = v0 + omega * x0
            nx = decay * (a + b * dt)
            nv = decay * (b - omega * (a + b * dt))
        }
        value = target + nx
        velocity = nv
        if (settled) {
            value = target
            velocity = 0f
        }
        return value
    }
}
