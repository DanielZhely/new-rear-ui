package com.newrearui.launcher.rear

import kotlin.math.abs

/**
 * What a finger means on the control centre the shell holds open over a guest
 * (ShellControlCenter), read off the raw rear touchscreen ([RearTouches]). Decided as the
 * panel's own control centre decides it (RearDialView.controlCenterTouch), so both behave
 * alike, plus the right edge's Back:
 *
 * - [Action.Down] as it lands, with what it landed on ([hit], ControlCenterLayout.hit);
 * - past [EdgeGestures.SLOP], once: up or down on the cell, more than sideways, is the
 *   brightness ([Action.Bright], then [Action.BrightEnd] at the lift); sideways from
 *   Xiaomi's Back band (x ≥ [EdgeGestures.BACK_LEFT]) is a Back candidate; anything else
 *   moves the centre ([Action.Pull], then [Action.Release] with the finger's speed — none if
 *   it had stopped for [STILL_MS] before lifting);
 * - a lift that never moved is a [Action.Tap] on what it landed on, however long it was held;
 * - a Back candidate that travelled left at least [EdgeGestures.BACK_TRAVEL] further than it
 *   travelled vertically is [Action.Back] — the centre shuts, rather than the guest under it
 *   going back — and otherwise [Action.Cancel].
 *
 * Every finger ends in exactly one of Release, BrightEnd, Tap, Back or Cancel. A Down while
 * the previous finger never got its Up (a lost lift) closes that one first, as the panel's
 * ACTION_CANCEL does: a pull is released where it was ([Action.Release.lifted] false — it
 * stays open or shut as it was), anything else cancelled.
 *
 * Distances are in panel units from where the finger landed, down positive.
 */
class ControlCenterFinger(private val hit: (Float, Float) -> Int) {

    sealed interface Action {
        /** A finger landed on [target]: a tile (0 to 3), ControlCenterLayout.AUTO, CELL or NONE. */
        data class Down(val target: Int) : Action
        /** The centre follows the finger, [dy] from where it landed. */
        data class Pull(val dy: Float) : Action
        /**
         * The pull let go after [dy], at [velocity] (panel units a millisecond, down positive).
         * [lifted] false: lost, not lifted — the centre stays as it was.
         */
        data class Release(val dy: Float, val velocity: Float, val lifted: Boolean) : Action
        /** The brightness follows a drag on the cell, [dy] from where it landed. */
        data class Bright(val dy: Float) : Action
        data object BrightEnd : Action
        /** A touch that never moved, lifted, on [target]. */
        data class Tap(val target: Int) : Action
        /** A swipe in from the right edge. */
        data object Back : Action
        /** A horizontal swipe toward the unopened notifications shade ([dir]: -1 left, +1 right). */
        data class Switch(val dir: Float) : Action
        /** A finger that came to nothing. */
        data object Cancel : Action
    }

    /** Horizontal swipe direction (-1 left, +1 right) that switches to notifications, or 0 to disable. */
    @Volatile var switchDir = 0f

    private enum class Mode { NONE, UNDECIDED, PULL, BRIGHT, BACK, SWITCH }

    private var mode = Mode.NONE
    private var target = ControlCenterLayout.NONE
    private var downX = 0f
    private var downY = 0f
    private var dy = 0f
    private val pullSpeed = FingerSpeed()
    private var lastY = 0f
    private var lastX = 0f

    fun feed(e: RearTouches.Event): List<Action> = when (e) {
        is RearTouches.Down -> {
            val stale = when (mode) {
                Mode.PULL -> listOf(Action.Release(dy, 0f, lifted = false))
                Mode.BRIGHT -> listOf(Action.BrightEnd)
                Mode.UNDECIDED, Mode.BACK, Mode.SWITCH -> listOf(Action.Cancel)
                Mode.NONE -> emptyList()
            }
            downX = e.x; downY = e.y; dy = 0f
            lastX = e.x; lastY = e.y
            pullSpeed.start(e.y, e.atMs)
            target = hit(e.x, e.y)
            mode = Mode.UNDECIDED
            stale + Action.Down(target)
        }
        is RearTouches.Move -> move(e)
        is RearTouches.Up -> {
            val wasPull = mode == Mode.PULL
            val preReleaseV = if (wasPull) pullSpeed.release(e.y, e.atMs) else 0f
            val finalMove = if (mode != Mode.NONE && (e.x != lastX || e.y != lastY)) move(e) else emptyList()
            val releaseV = if (wasPull) preReleaseV else if (mode == Mode.PULL) pullSpeed.release(e.y, e.atMs) else 0f
            val out = when (mode) {
                Mode.PULL -> listOf(Action.Release(dy, releaseV, lifted = true))
                Mode.BRIGHT -> listOf(Action.BrightEnd)
                Mode.UNDECIDED -> listOf(Action.Tap(target))
                Mode.BACK -> listOf(if ((downX - e.x) - abs(e.y - downY) >= EdgeGestures.BACK_TRAVEL) Action.Back else Action.Cancel)
                Mode.SWITCH -> listOf(if ((e.x - downX) * switchDir >= 24f) Action.Switch(switchDir) else Action.Cancel)
                Mode.NONE -> emptyList()
            }
            mode = Mode.NONE
            finalMove + out
        }
    }

    private fun move(e: RearTouches.Event): List<Action> {
        lastX = e.x
        // Brightness and undecided touches need their final position too, but the
        // velocity sample below must still see the preceding vertical position.
        val dx = e.x - downX
        val d = e.y - downY
        if (mode == Mode.UNDECIDED && maxOf(abs(dx), abs(d)) >= EdgeGestures.SLOP) {
            mode = when {
                downX >= EdgeGestures.BACK_LEFT && abs(dx) > abs(d) && dx < 0f -> Mode.BACK
                switchDir != 0f && abs(dx) > abs(d) && dx * switchDir > 0f -> Mode.SWITCH
                target == ControlCenterLayout.CELL && abs(d) > abs(dx) -> Mode.BRIGHT
                else -> Mode.PULL
            }
        }
        return when (mode) {
            Mode.PULL -> {
                dy = d
                pullSpeed.move(e.y, e.atMs)
                lastY = e.y
                listOf(Action.Pull(d))
            }
            Mode.BRIGHT -> { lastY = e.y; listOf(Action.Bright(d)) }
            Mode.SWITCH -> if (dx * switchDir >= 36f) {
                mode = Mode.NONE
                listOf(Action.Switch(switchDir))
            } else emptyList()
            else -> emptyList()
        }
    }

    companion object {
        /** A finger still this long before it lifts is not flicking (the panel's 80 ms). */
        const val STILL_MS = 80L
    }
}
