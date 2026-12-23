package com.newrearui.launcher.rear

import kotlin.math.abs

/** Tracks a touch that starts on a visible notification banner. */
internal class NoticeBannerTouch {
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
    }

    data class Result(
        val consumed: Boolean,
        val offsetX: Float = 0f,
        val offsetY: Float = 0f,
        val dismiss: Boolean = false,
        val hide: Boolean = false,
    )

    private var downX = 0f
    private var downY = 0f
    private var active = false
    private var axis = Axis.NONE

    val isActive: Boolean get() = synchronized(this) { active }

    @Synchronized
    fun reset() {
        active = false
        axis = Axis.NONE
    }

    @Synchronized
    fun feed(event: RearTouches.Event, bounds: Bounds?): Result {
        return when (event) {
            is RearTouches.Down -> {
                downX = event.x
                downY = event.y
                active = bounds?.contains(event.x, event.y) == true
                axis = Axis.NONE
                Result(active)
            }
            is RearTouches.Move -> {
                if (!active) {
                    Result(false)
                } else {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    chooseAxis(dx, dy)
                    Result(
                        consumed = true,
                        offsetX = if (axis == Axis.HORIZONTAL) dx else 0f,
                        offsetY = if (axis == Axis.VERTICAL) dy else 0f,
                    )
                }
            }
            is RearTouches.Up -> {
                val consumed = active
                val dx = event.x - downX
                val dy = event.y - downY
                chooseAxis(dx, dy)
                val horizontal = axis == Axis.HORIZONTAL && abs(dx) >= SIDEWAYS_DISTANCE
                val upward = axis == Axis.VERTICAL && -dy >= UP_DISTANCE
                active = false
                val offsetX = if (axis == Axis.HORIZONTAL) dx else 0f
                val offsetY = if (axis == Axis.VERTICAL) dy else 0f
                axis = Axis.NONE
                Result(
                    consumed = consumed,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    dismiss = consumed && horizontal,
                    hide = consumed && upward,
                )
            }
        }
    }

    private fun chooseAxis(dx: Float, dy: Float) {
        if (axis != Axis.NONE || maxOf(abs(dx), abs(dy)) < AXIS_LOCK_DISTANCE) return
        axis = if (abs(dx) >= abs(dy)) Axis.HORIZONTAL else Axis.VERTICAL
    }

    private enum class Axis { NONE, HORIZONTAL, VERTICAL }

    private companion object {
        const val AXIS_LOCK_DISTANCE = 8f
        const val SIDEWAYS_DISTANCE = 72f
        const val UP_DISTANCE = 44f
    }
}
