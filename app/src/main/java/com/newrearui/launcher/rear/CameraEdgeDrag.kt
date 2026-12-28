package com.newrearui.launcher.rear

import com.newrearui.launcher.Panel
import kotlin.math.abs

/**
 * One contact starting on the camera's right edge. The touch reader publishes
 * the latest travel to the compositor without ever waiting on a frame or Back.
 */
internal class CameraEdgeDrag(private val down: RearTouches.Down) {
    @Volatile var travel = 0f
        private set
    @Volatile var released = false
        private set
    var close = false
        private set
    var releaseVelocity = 0f
        private set
    var releasedAtMs = 0L
        private set
    private var moving = false
    private var last: RearTouches.Event = down
    private var vx = 0f
    private var vy = 0f

    /** True once, when this touch first needs the interactive camera layer. */
    fun feed(event: RearTouches.Event): Boolean {
        if (released) return false
        val dx = down.x - event.x
        val dy = abs(down.y - event.y)
        val start = !moving
        if (start) {
            if (maxOf(dx, dy) < EdgeGestures.SLOP) {
                if (event is RearTouches.Up) cancel()
                return false
            }
            if (dx <= dy) {
                cancel()
                return false
            }
            moving = true
        }
        travel = ((dx - EdgeGestures.SLOP) / Panel.WIDTH).coerceIn(0f, 1f)
        val elapsed = event.atMs - last.atMs
        if (elapsed > 80L) {
            vx = 0f
            vy = 0f
        } else if (elapsed > 0 && (event.x != last.x || event.y != last.y)) {
            val horizon = elapsed.coerceAtLeast(4L)
            val speed = (last.x - event.x) * 1000f / horizon
            val weight = if (start || speed * vx <= 0f) 1f else .45f
            vx += (speed - vx) * weight
            vy += ((last.y - event.y) * 1000f / horizon - vy) * weight
        }
        if (event.x != last.x || event.y != last.y) last = event
        if (event is RearTouches.Up) {
            close = CameraMotion.commit(travel, vx, vy)
            releaseVelocity = if (close) (vx / Panel.WIDTH).coerceIn(0f, 4f) else 0f
            releasedAtMs = event.atMs
            released = true
        }
        return start
    }

    fun cancel() {
        close = false
        releaseVelocity = 0f
        released = true
    }
}
