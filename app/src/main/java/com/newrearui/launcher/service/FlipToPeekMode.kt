package com.newrearui.launcher.service

/**
 * Dual-proximity state machine for Flip-to-peek (active only when Always-on display is OFF).
 *
 * Trigger condition:
 *  - Front proximity == 0 (covered / face-down) AND rear proximity > 0 (higher / open).
 *  - Only triggers after observing a non-face-down state ([armed]), so enabling while already
 *    face-down or letting the 5–30s timer expire while remaining face-down never loops.
 *  - Wakes the rear display into the exact AOD look for the configured duration (5–30s).
 *  - Flipping back (front proximity > 0 OR rear proximity <= front / covered) immediately
 *    cancels any active peek and turns the rear display off, re-arming for the next flip.
 *
 * Pure state machine with caller-supplied uptime timestamps for deterministic unit testing.
 */
class FlipToPeekMode(private var settleMs: Long = DEFAULT_SETTLE_MS) {

    fun setSettleMs(ms: Long) {
        settleMs = ms.coerceAtLeast(0L)
    }

    enum class Act {
        NONE,
        /** Phone settled face-down (front == 0, rear > 0): wake rear screen in AOD style. */
        PEEK_START,
        /** Phone flipped back (or rear covered) while peeking: turn rear screen off immediately. */
        PEEK_SLEEP_FLIPPED_BACK,
        /** Configured 5–30s peek duration expired while still face-down: turn rear screen off. */
        PEEK_SLEEP_TIMEOUT,
    }

    private var hasFront = false
    private var hasRear = false
    private var frontValue = 0f
    private var rearValue = 0f

    /** True once a non-face-down reading has been observed and no peek has consumed this flip. */
    var armed: Boolean = false
        private set

    /** True while the rear display is currently showing the AOD-style Flip-to-peek window. */
    var active: Boolean = false
        private set

    private var pendingSinceMs: Long = -1L
    private var activeUntilMs: Long = -1L

    /** Whether current front/rear proximity readings satisfy "front == 0 and rear is higher". */
    val isFaceDown: Boolean
        get() = hasFront && hasRear && isFaceDownCondition(frontValue, rearValue)

    fun readingFront(value: Float, nowMs: Long, durationMs: Long): Act {
        hasFront = true
        frontValue = value
        return evaluate(nowMs, durationMs)
    }

    fun readingRear(value: Float, nowMs: Long, durationMs: Long): Act {
        hasRear = true
        rearValue = value
        return evaluate(nowMs, durationMs)
    }

    private fun evaluate(nowMs: Long, durationMs: Long): Act {
        if (!hasFront || !hasRear) return Act.NONE
        if (!isFaceDownCondition(frontValue, rearValue)) {
            pendingSinceMs = -1L
            armed = true
            if (active) {
                active = false
                activeUntilMs = -1L
                return Act.PEEK_SLEEP_FLIPPED_BACK
            }
            return Act.NONE
        }

        // Currently face-down (front == 0 and rear > front).
        if (active) return Act.NONE
        if (!armed) return Act.NONE
        if (settleMs <= 0L) {
            return activate(nowMs, durationMs)
        }
        if (pendingSinceMs < 0L) {
            pendingSinceMs = nowMs
        }
        return Act.NONE
    }

    /** Next uptime timestamp at which [due] should be called, or -1 if no timer is pending. */
    fun nextDueAt(): Long = when {
        active && activeUntilMs >= 0L -> activeUntilMs
        !active && armed && pendingSinceMs >= 0L -> pendingSinceMs + settleMs
        else -> -1L
    }

    /** Evaluate pending settle or active timeout at [nowMs]. */
    fun due(nowMs: Long, durationMs: Long): Act {
        if (active && activeUntilMs >= 0L && nowMs >= activeUntilMs) {
            active = false
            activeUntilMs = -1L
            // Stay disarmed while remaining face-down until flipped back.
            return Act.PEEK_SLEEP_TIMEOUT
        }
        if (!active && armed && pendingSinceMs >= 0L && nowMs >= pendingSinceMs + settleMs) {
            if (isFaceDown) {
                return activate(nowMs, durationMs)
            }
            pendingSinceMs = -1L
        }
        return Act.NONE
    }

    /**
     * User explicitly unlocked/interacted out of Flip-to-peek AOD into full interactive mode.
     * Cancel our sleep timer so normal rear screen timeout takes over, while keeping disarmed
     * until flipped back.
     */
    fun onUserUnlocked() {
        active = false
        activeUntilMs = -1L
        pendingSinceMs = -1L
    }

    /** Disabled (AOD turned on or toggle switched off): forget readings and cancel timers. */
    fun reset() {
        hasFront = false
        hasRear = false
        frontValue = 0f
        rearValue = 0f
        armed = false
        active = false
        pendingSinceMs = -1L
        activeUntilMs = -1L
    }

    private fun activate(nowMs: Long, durationMs: Long): Act {
        pendingSinceMs = -1L
        armed = false
        active = true
        activeUntilMs = nowMs + durationMs.coerceAtLeast(1_000L)
        return Act.PEEK_START
    }

    companion object {
        /** Brief settle guard so brushing a hand over the front sensor does not false-trigger. */
        const val DEFAULT_SETTLE_MS = 250L
        private const val ZERO_EPSILON = 0.01f

        fun isFaceDownCondition(frontProx: Float, rearProx: Float): Boolean =
            frontProx <= ZERO_EPSILON && rearProx > ZERO_EPSILON && rearProx > frontProx
    }
}
