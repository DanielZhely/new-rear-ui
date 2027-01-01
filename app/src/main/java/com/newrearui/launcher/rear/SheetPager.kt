package com.newrearui.launcher.rear

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * How far along the portal sheet's grid of apps is scrolled, and where it is going: a
 * sideways drag on the grid moves the apps with the finger, and let go they glide on at the
 * finger's speed and slow to a stop wherever that is. Pure, as SheetMotion; the service
 * drives it under the sheet's lock.
 *
 * NO PAGES TO STOP ON (the owner, 2026-11-10: "not having breakpoints but rather scroll
 * horizontally, with a smooth scroll"). It was a page at a time: let go, it turned one page or
 * went back. The apps are still laid out a page after a page, each [stride] pixels on from
 * the last (PortalSheet.Layout.pageStride — a page's own width, so the columns run on evenly
 * from one to the next), and [position] is still counted in them: 1.25 is a quarter of the way
 * from the second page to the third. But it rests anywhere between the first and the last.
 *
 * A finger moving left brings the next apps in. Past the first or the last page the apps
 * follow the finger only a third of the way, and come back.
 */
class SheetPager(stride: Float) {

    /** From one page to the next, in pixels. */
    var stride = stride.coerceAtLeast(1f)
        set(value) { field = value.coerceAtLeast(1f) }

    /** How many pages there are; where it stands is held within them. */
    var pages = 1
        set(value) {
            field = value.coerceAtLeast(1)
            if (target > field - 1) { target = (field - 1).toFloat(); rest() }
        }

    /** Where it rests, or is going, in pages. */
    private var target = 0f
    /** Unclamped exponential glide destination so boundary stops preserve release speed. */
    private var glideTo = 0f

    /** The page nearest where it rests or is going. */
    val page: Int get() = target.roundToInt().coerceIn(0, pages - 1)

    /** Moving on its own: [at] moves it on. */
    var settling = false
        private set

    private var held = false
    private var base = 0f
    private var downX = 0f
    private var dx = 0f
    private var from = 0f
    private var startMs = 0L
    /** A glide slowing from the finger's speed, or (0) an eased move of [settleMs]. */
    private var gliding = false
    private var settleMs = 0L
    private val speed = FingerSpeed()

    /** Where the apps stand at [nowMs], in pages. */
    fun position(nowMs: Long): Float = when {
        held -> band(base - dx / stride)
        settling && gliding -> glidePosition(nowMs)
        settling -> {
            val t = if (settleMs <= 0L) 1f else ((nowMs - startMs) / settleMs.toFloat()).coerceIn(0f, 1f)
            from + (target - from) * Spring.unit(t)
        }
        else -> target
    }

    /** [position], and a move that has arrived comes to rest. */
    fun at(nowMs: Long): Float {
        if (settling && gliding) {
            val last = (pages - 1).toFloat()
            val p = glidePosition(nowMs)
            val edge = target
            val crossing = crossingMs()
            val done = if (crossing != null) nowMs - startMs >= crossing + BOUNCE_MS
                else abs(p - glideTo) * stride < REST_PX
            if (done) { target = edge; rest(); return target }
            return p
        }
        val p = position(nowMs)
        if (settling && nowMs - startMs >= settleMs) {
            rest()
            return target
        }
        return p
    }

    /** Exact boundary crossing keeps the rebound independent of the frame interval. */
    private fun crossingMs(): Float? {
        if (glideTo >= 0f && glideTo <= pages - 1f) return null
        val ratio = (target - glideTo) / (from - glideTo)
        return -GLIDE_MS * kotlin.math.ln(ratio.coerceIn(0.000001f, 1f))
    }

    private fun glidePosition(nowMs: Long): Float {
        val elapsed = (nowMs - startMs).coerceAtLeast(0L).toFloat()
        val crossing = crossingMs()
        if (crossing == null || elapsed < crossing) {
            return glideTo + (from - glideTo) * exp(-elapsed / GLIDE_MS)
        }
        val t = (elapsed - crossing).coerceAtLeast(0f)
        if (t >= BOUNCE_MS) return target
        val velocity = ((glideTo - target) / GLIDE_MS).coerceIn(-0.006f, 0.006f)
        // Momentum continues outward, decays, and returns. There is no frame-dependent
        // switch that immediately erases the release velocity at the first edge frame.
        val tail = (1f - t / BOUNCE_MS).let { it * it }
        return target + velocity * t * exp(-t / 85f) * tail
    }

    /** A finger lands at [x] to drag the apps: they stop where they are. */
    fun grab(x: Float, atMs: Long) {
        base = position(atMs)
        settling = false
        held = true
        downX = x
        dx = 0f
        speed.start(x, atMs)
    }

    /** The finger at [x]: where the apps stand now. */
    fun drag(x: Float, atMs: Long): Float {
        if (!held) return position(atMs)
        speed.move(x, atMs)
        dx = x - downX
        return position(atMs)
    }

    /**
     * Let go at [x]: on at the finger's speed, slowing, to wherever that comes to — no further
     * than the first or the last page; from past either end, back to it. The page nearest where
     * it will rest. Not held, the page it is on.
     */
    fun release(x: Float, atMs: Long): Int {
        if (!held) return page
        val v = speed.release(x, atMs)
        dx = x - downX
        val p = position(atMs)
        held = false
        val last = (pages - 1).toFloat()
        from = p
        startMs = atMs
        if (p < 0f || p > last) {
            // Past an end: back to it, eased.
            target = p.coerceIn(0f, last)
            glideTo = target
            gliding = false
            settleMs = ControlCenter.settleMs(abs(target - p) * stride, 0f)
        } else {
            // Preserve unconstrained initial velocity up to 0..last instead of choking when clamped.
            glideTo = p - v * GLIDE_MS / stride
            target = glideTo.coerceIn(0f, last)
            gliding = true
        }
        if (abs(glideTo - p) * stride < REST_PX) rest() else settling = true
        return page
    }

    /** To page [to] from where it stands (a tap on its dot), eased. */
    fun show(to: Int, nowMs: Long) {
        val p = position(nowMs)
        held = false
        target = to.coerceIn(0, pages - 1).toFloat()
        from = p
        if (abs(target - p) < 0.001f) { rest(); return }
        gliding = false
        settleMs = ControlCenter.settleMs(abs(target - p) * stride, 0f)
        startMs = nowMs
        settling = true
    }

    /** Stopped where it stands at [nowMs] (a tap on a glide), within the pages: where that is. */
    fun stop(nowMs: Long): Float {
        target = position(nowMs).coerceIn(0f, (pages - 1).toFloat())
        held = false
        rest()
        return target
    }

    /** Directly at page [to], at rest (for opening the static drawer behind a closing app on another page). */
    fun jump(to: Int) {
        target = to.coerceIn(0, pages - 1).toFloat()
        held = false
        rest()
    }

    /** On the first page, at rest: the sheet has shut. */
    fun reset() {
        target = 0f
        held = false
        rest()
    }

    private fun rest() {
        settling = false
        glideTo = target
        from = target
    }

    /** Past either end the apps give a third as much. */
    private fun band(p: Float): Float {
        val last = (pages - 1).toFloat()
        return when {
            p < 0f -> p / 3f
            p > last -> last + (p - last) / 3f
            else -> p
        }
    }

    companion object {
        /** How long a glide's speed takes to die away (to 1/e), in ms: a flick at speed v carries v × this. */
        const val GLIDE_MS = 250f
        /** A fast flick may spring this far past either drawer end. */
        private const val BOUNCE_MS = 420f
        /** Within this of where it is going, in pixels, a glide has arrived. */
        const val REST_PX = 0.5f
    }
}
