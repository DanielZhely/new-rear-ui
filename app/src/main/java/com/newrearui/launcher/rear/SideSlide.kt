package com.newrearui.launcher.rear

import kotlin.math.abs

/**
 * Horizontal drawer slide physics (0 shut, 1 all the way in). Used by [SnapPanel] (Rear Moments).
 * A finger drags it by as much as it moves across the panel ([width]); let go, it settles in or
 * out by flick velocity or proximity. Pure: times are uptime ms.
 */
class SideSlide(private val width: Float) {
    private var from = 0f
    private var to = 0f
    private var startMs = 0L
    private var lengthMs = 0L
    private var settleVelocity = 0f
    private var held = false
    private var base = 0f
    private var downX = 0f
    private var dx = 0f
    private val speed = FingerSpeed()

    /** In, or on its way in. */
    val heading: Boolean get() = to > 0.5f

    /** Moving by itself: [at] moves it on. */
    var settling = false
        private set

    val dragging: Boolean get() = held

    fun position(nowMs: Long): Float = when {
        held -> (base - dx / width).coerceIn(0f, 1f)
        settling -> Spring.at(from, to, settleVelocity, (nowMs - startMs).coerceAtLeast(0L), lengthMs)
        else -> to
    }

    /** [position], and a settle that has arrived comes to rest. */
    fun at(nowMs: Long): Float {
        val p = position(nowMs)
        if (settling && nowMs - startMs >= lengthMs) settling = false
        return p
    }

    /** A finger that landed at [x] drags it from where it stands. */
    fun grab(x: Float, atMs: Long) {
        base = position(atMs)
        settling = false
        held = true
        downX = x
        dx = 0f
        speed.start(x, atMs)
    }

    fun drag(x: Float, atMs: Long): Float {
        if (!held) return position(atMs)
        speed.move(x, atMs)
        dx = x - downX
        return position(atMs)
    }

    /** Let go: in or out. A finger moving left brings it in. */
    fun release(x: Float, atMs: Long) {
        if (!held) return
        val v = speed.release(x, atMs)
        dx = x - downX
        val p = position(atMs)
        held = false
        val target = when {
            v < -ControlCenter.FLING -> 1f
            v > ControlCenter.FLING -> 0f
            else -> if (p >= 0.5f) 1f else 0f
        }
        val toward = if (target > p) -v else v
        go(target, atMs, p, if (toward > 0f) toward else 0f)
    }

    /** In or out from where it stands, by itself. */
    fun show(on: Boolean, nowMs: Long) = go(if (on) 1f else 0f, nowMs, position(nowMs), 0f)

    /** Shut, now. */
    fun reset() { held = false; settling = false; from = 0f; to = 0f; settleVelocity = 0f }

    private fun go(target: Float, nowMs: Long, p: Float, speedPx: Float) {
        from = p; to = target
        if (abs(target - p) < 0.001f) { settling = false; settleVelocity = 0f; return }
        val way = abs(target - p)
        val capped = minOf(speedPx.coerceAtLeast(0f), ControlCenter.SPEED_MAX)
        lengthMs = ControlCenter.settleMs(way * width, capped)
        val dir = if (target > p) 1f else -1f
        settleVelocity = dir * (capped / width)
        startMs = nowMs
        settling = true
    }
}
