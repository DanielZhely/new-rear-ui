package com.newrearui.launcher.rear

/**
 * The control centre the shell holds over a guest (ShellControlCenter), as a state: how far
 * it is pulled, the brightness and the figure, the automatic button and the four tiles —
 * driven by the top-edge pull (EdgeGestures' TopPull*), the fingers on it once it is shown
 * (ControlCenterFinger), the brightness as read and the tiles' states as the app reports
 * them. It behaves as the panel's own (RearDialView's control centre: controlCenterTouch,
 * controlCenterProgress, brightShown, autoShownNow, quickShown, brightFigureGrow), on the
 * same numbers (ControlCenter); what the shell must then do comes back as [Effect]s.
 *
 * Pure: every call takes the time ([atMs], [nowMs]: SystemClock.uptimeMillis). Not
 * thread-safe; the shell holds a lock around it.
 */
class ControlCenterModel {

    sealed interface Effect {
        /** Write the rear brightness, 1 to 255 (which puts it on manual). */
        data class Brightness(val value: Int) : Effect
        /** Switch automatic brightness. */
        data class Auto(val on: Boolean) : Effect
        /** Switch a tile, by its name (ControlCenterPainter.QUICK_NAMES) — the app's to do. */
        data class Quick(val which: String, val on: Boolean) : Effect
        /** It is settling shut: at [atMs] it is down, and its layers may go ([isShut] says for sure). */
        data class ShutAt(val atMs: Long) : Effect
        /** A switch the back's lock holds was tapped: the code is to be asked for. */
        data object Locked : Effect
        /** The screenshot tile, or the recording's ([record]): the back captured, or its recording started or stopped. */
        data class Capture(val record: Boolean) : Effect
        /** Brightness drag blocked because automatic brightness is enabled. */
        data object AutoBlocked : Effect
        /** Switch horizontally to the notifications shade ([dir]: -1 left, +1 right). */
        data class SwitchToNotices(val dir: Float) : Effect
    }

    // ---- how far down ----

    /** Open, or settling there. */
    private var open = false
    /** A finger has it (the opening pull, or a drag on it), [dy] from where it landed. */
    private var dragging = false
    private var dragBase = 0f
    private var dy = 0f
    /** A settle: from, to, since when (0: none), for how long. */
    private var from = 0f
    private var to = 0f
    private var settleAt = 0L
    private var settleMs = ControlCenter.SETTLE_MAX_MS
    private var sideAt = 0L
    private var sideDir = 0f
    private var sideIn = false

    /** A finger or settle takes over: an in-flight slide must not reopen or reclose over it. */
    private fun cancelSide() {
        sideAt = 0L
        sideDir = 0f
        sideIn = false
    }

    // ---- the opening pull ----

    private var pulling = false
    private var pullDownY = 0f
    private val pullSpeed = FingerSpeed()
    /** A settle was caught under a finger and has not yet been resumed or replaced. */
    private var caughtSettle = false

    // ---- the brightness ----

    /** The level, 0 to 1; -1 until read. */
    private var level = -1f
    private var unavailable = false
    private var brightDragging = false
    private var brightFrom = 0f
    private var changedAt = 0L
    private var sentAt = 0L
    private var autoStrobeAt = 0L
    /** The pour from the last level shown to a new reading. */
    private var shownFrom = -1f
    private var shownAt = 0L
    /** The figure's growth in and out. */
    private var growFrom = 0f
    private var growTo = 0f
    private var growAt = 0L

    // ---- the button and the tiles ----

    private val auto = Switch()
    private val tiles = Array(4) { Switch() }
    private var reachable = false
    private var pressed = ControlCenterLayout.NONE

    /** On or off, and its colour easing between them over ControlCenter.SWITCH_MS. */
    private class Switch {
        var on = false
            private set
        private var from = 0f
        private var at = 0L
        fun set(value: Boolean, nowMs: Long) {
            if (on == value) return
            from = shown(nowMs); on = value; at = nowMs
        }
        fun shown(nowMs: Long): Float {
            val to = if (on) 1f else 0f
            if (at == 0L) return to
            val t = ((nowMs - at) / ControlCenter.SWITCH_MS).coerceIn(0f, 1f)
            return from + (to - from) * Tween.easeInOut(t)
        }
    }

    /** Under a finger, tracks 1:1 with soft rubber-band past TRAVEL; settle runs a 2nd-order physics spring. */
    private val chase = ControlCenter.Chase()
    private val motionSpring = PhysicsSpring(stiffness = 360f, dampingRatio = 0.72f, restEpsilon = 0.0008f)

    fun progress(nowMs: Long): Float {
        if (dragging) {
            val raw = dragBase + dy / ControlCenter.TRAVEL
            motionSpring.snap(ControlCenter.rubberBand(raw), nowMs)
            return raw.coerceIn(0f, 1f)
        }
        if (sideAt != 0L) {
            val elapsed = nowMs - sideAt
            val t = (elapsed.toFloat() / SIDE_MS).coerceIn(0f, 1f)
            if (t >= 1f) {
                sideAt = 0L
                open = sideIn
                from = if (sideIn) 1f else 0f
                to = from
                motionSpring.snap(to, nowMs)
            }
            return if (sideIn || elapsed < SIDE_HANDOFF_MS) 1f else 0f
        }
        if (settleAt == 0L) return to
        return Spring.at(from, to, settleVelocity, nowMs - settleAt, settleMs)
    }

    /** Tactile motion progress (rubber-band past 1f while dragging, juicy elastic bump on fast open, crisp tuck on close). */
    fun motionProgress(nowMs: Long): Float {
        if (dragging) {
            val m = ControlCenter.rubberBand(dragBase + dy / ControlCenter.TRAVEL)
            motionSpring.snap(m, nowMs)
            return m
        }
        if (sideAt != 0L) return progress(nowMs)
        if (settleAt == 0L && motionSpring.settled) return to
        return motionSpring.step(nowMs)
    }

    private var settleVelocity = 0f

    /** Horizontal slide offset in panel units while switching shades. */
    fun sideOffsetX(nowMs: Long): Float {
        if (sideAt == 0L) return 0f
        val t = ((nowMs - sideAt).toFloat() / SIDE_MS).coerceIn(0f, 1f)
        val eased = 1f - (1f - t) * (1f - t) * (1f - t)
        return if (sideIn) -sideDir * SIDE_TRAVEL * (1f - eased) else sideDir * SIDE_TRAVEL * eased
    }

    /** Horizontal slide alpha (0..1) while switching shades. */
    fun sideAlpha(nowMs: Long): Float {
        if (sideAt == 0L) return 1f
        val t = ((nowMs - sideAt).toFloat() / SIDE_MS).coerceIn(0f, 1f)
        val eased = 1f - (1f - t) * (1f - t) * (1f - t)
        return if (sideIn) eased else 1f - eased
    }

    fun isSideAnimating(nowMs: Long): Boolean = sideAt != 0L && nowMs - sideAt < SIDE_MS
    fun isSideSlidingOut(nowMs: Long): Boolean = sideAt != 0L && !sideIn && nowMs - sideAt < SIDE_MS
    fun sideDimOut(nowMs: Long): Float = (1f - (nowMs - sideAt).toFloat() / SIDE_DIM_FADE_MS).coerceIn(0f, 1f)

    fun slideIn(dir: Float, atMs: Long) {
        caughtSettle = false
        pulling = false; dragging = false; open = true; dy = 0f
        settleAt = 0L; from = 1f; to = 1f
        motionSpring.snap(1f, atMs)
        sideAt = atMs; sideDir = dir; sideIn = true
        pressed = ControlCenterLayout.NONE
    }

    fun slideOut(dir: Float, atMs: Long): List<Effect> {
        caughtSettle = false
        pulling = false; dragging = false; open = false; dy = 0f
        settleAt = 0L; from = 0f; to = 0f
        motionSpring.snap(0f, atMs)
        sideAt = atMs; sideDir = dir; sideIn = false
        pressed = ControlCenterLayout.NONE
        return listOf(Effect.ShutAt(atMs + SIDE_MS))
    }

    /** Whether a finger landing now is the control centre's: it is down at all, or being pulled. */
    fun shown(nowMs: Long): Boolean = pulling || dragging || progress(nowMs) > 0.01f

    /** Shut, settled, and nothing in hand: its layers can go. */
    fun isShut(nowMs: Long): Boolean = !pulling && !dragging && !open && !isSideAnimating(nowMs) && progress(nowMs) <= 0f

    /** Shut at once, nothing in hand (the rear went dark, the service is going). */
    fun reset() {
        cancelSide()
        caughtSettle = false
        open = false; dragging = false; pulling = false; dragBase = 0f; dy = 0f
        from = 0f; to = 0f; settleAt = 0L; settleVelocity = 0f
        chase.reset()
        motionSpring.snap(0f, 0L)
        brightDragging = false
        pressed = ControlCenterLayout.NONE
    }

    // ---- the pull from the top edge, through EdgeGestures ----

    /** A pull from the top edge, landed at [downY], is under way, the finger at [y]. */
    fun beginPull(downY: Float, y: Float, atMs: Long) {
        cancelSide()
        caughtSettle = false
        pulling = true; dragging = true; open = false; dragBase = 0f
        settleAt = 0L; from = 0f; to = 0f
        pullDownY = downY
        dy = y - downY
        chase.snap(dy, atMs)
        motionSpring.snap((dy / ControlCenter.TRAVEL).coerceIn(0f, 1f), atMs)
        pullSpeed.start(y, atMs)
        pressed = ControlCenterLayout.NONE
    }

    fun movePull(y: Float, atMs: Long) {
        if (!pulling) return
        dy = y - pullDownY
        pullSpeed.move(y, atMs)
    }

    /** The pull let go at [y]: open past halfway or on a flick down, else back shut. */
    fun endPull(y: Float, atMs: Long): List<Effect> {
        if (!pulling) return emptyList()
        pulling = false
        dy = y - pullDownY
        val v = pullSpeed.release(y, atMs)
        val at = ControlCenter.progress(false, dy)
        dragging = false
        dragBase = 0f
        return settle(ControlCenter.settleDecision(wasOpen = false, dragDy = dy, progressAt = at, velocity = v, lifted = true), at, v, atMs)
    }

    /** Go [toOpen] from [at], carrying on at [v] (down positive) if it was moving that way. */
    private fun settle(toOpen: Boolean, at: Float, v: Float, atMs: Long): List<Effect> {
        cancelSide()
        caughtSettle = false
        open = toOpen
        from = at
        to = if (toOpen) 1f else 0f
        val toward = if (toOpen) v else -v
        val maxP = ControlCenter.SPEED_MAX / ControlCenter.TRAVEL
        settleVelocity = (v / ControlCenter.TRAVEL).coerceIn(-maxP, maxP)
        settleMs = ControlCenter.settleMs(Math.abs(to - at) * ControlCenter.TRAVEL, toward, closing = !toOpen)
        settleAt = atMs
        val releaseVel = (v * 1000f / ControlCenter.TRAVEL).coerceIn(-16f, 16f)
        motionSpring.stiffness = if (toOpen) 360f else 400f
        motionSpring.dampingRatio = if (toOpen) 0.72f else 0.96f
        val motionAt = if (toOpen && motionSpring.value > at) motionSpring.value else at
        motionSpring.snap(motionAt, atMs)
        motionSpring.retarget(to, atMs, addVelocity = releaseVel)
        return if (toOpen) emptyList() else listOf(Effect.ShutAt(atMs + settleMs))
    }

    // ---- a finger on it, once shown ----

    /** Whether a frame-driven motion (settle, side slide, or elastic spring) is still under way. */
    fun isAnimating(nowMs: Long): Boolean {
        if (dragging) return false
        if (settleAt != 0L && nowMs - settleAt < settleMs) return true
        if (sideAt != 0L && nowMs - sideAt < SIDE_MS) return true
        if (open && !motionSpring.settled) return true
        return false
    }

    /** The back's lock is on (BackLock): Bluetooth, data and Wi-Fi held and faint. Set by its holder. */
    var locked = false

    fun finger(a: ControlCenterFinger.Action, atMs: Long): List<Effect> = when (a) {
        is ControlCenterFinger.Action.Down -> {
            val cur = progress(atMs)
            cancelSide()
            pulling = false
            dragging = false
            dragBase = cur
            dy = 0f
            chase.snap(0f, atMs)
            caughtSettle = false
            // Hold settle seamlessly at [cur] without snapping open or shut.
            if (settleAt != 0L) {
                caughtSettle = atMs - settleAt < settleMs
                open = to > 0.5f
                settleAt = 0L
            }
            from = cur
            to = cur
            motionSpring.snap(cur, atMs)
            pressed = if (a.target == ControlCenterLayout.AUTO || a.target in 0 until ControlCenterLayout.TILES) a.target else ControlCenterLayout.NONE
            emptyList()
        }
        is ControlCenterFinger.Action.Pull -> {
            pressed = ControlCenterLayout.NONE
            if (!dragging) {
                dragBase = progress(atMs)
                cancelSide()
                chase.snap(0f, atMs)
            }
            dragging = true
            dy = a.dy
            emptyList()
        }
        is ControlCenterFinger.Action.Release -> {
            val at = (dragBase + a.dy / ControlCenter.TRAVEL).coerceIn(0f, 1f)
            val toOpen = ControlCenter.settleDecision(
                wasOpen = open,
                dragDy = a.dy,
                progressAt = at,
                velocity = a.velocity,
                lifted = a.lifted,
            )
            dragging = false
            dragBase = 0f
            dy = 0f
            settle(toOpen, at, if (a.lifted) a.velocity else 0f, atMs)
        }
        is ControlCenterFinger.Action.Bright -> bright(a.dy, atMs)
        ControlCenterFinger.Action.BrightEnd -> {
            pressed = ControlCenterLayout.NONE
            val was = brightDragging
            brightDragging = false
            changedAt = atMs
            val effects = if (was && !unavailable && !auto.on && level >= 0f) listOf(Effect.Brightness(ControlCenter.setting(level))) else emptyList()
            if (caughtSettle) effects + settle(open, progress(atMs), 0f, atMs) else effects
        }
        is ControlCenterFinger.Action.Tap -> {
            pressed = ControlCenterLayout.NONE
            if (!open) {
                settle(false, progress(atMs), 0f, atMs)
            } else {
                val effects = if (locked && a.target in 1 until 4) listOf(Effect.Locked) else tap(a.target, atMs)
                val cur = progress(atMs)
                if (caughtSettle || (settleAt == 0L && cur > 0.001f && cur < 0.999f)) {
                    effects + settle(open, cur, 0f, atMs)
                } else {
                    effects
                }
            }
        }
        ControlCenterFinger.Action.Back -> {
            pressed = ControlCenterLayout.NONE
            settle(false, progress(atMs), 0f, atMs)
        }
        is ControlCenterFinger.Action.Switch -> {
            pressed = ControlCenterLayout.NONE
            slideOut(a.dir, atMs) + Effect.SwitchToNotices(a.dir)
        }
        ControlCenterFinger.Action.Cancel -> {
            pressed = ControlCenterLayout.NONE
            val cur = progress(atMs)
            if (!dragging && (caughtSettle || (settleAt == 0L && cur > 0.001f && cur < 0.999f))) {
                settle(open, cur, 0f, atMs)
            } else {
                emptyList()
            }
        }
    }

    private fun bright(d: Float, atMs: Long): List<Effect> {
        pressed = ControlCenterLayout.NONE
        if (auto.on) {
            val first = !brightDragging
            brightDragging = true
            changedAt = atMs
            if (first) autoStrobeAt = atMs
            return if (first) listOf(Effect.AutoBlocked) else emptyList()
        }
        if (!brightDragging) {
            brightDragging = true
            brightFrom = if (level < 0f) 0.5f else level.coerceAtLeast(ControlCenter.MIN_LEVEL)
        }
        changedAt = atMs
        if (unavailable) return emptyList()
        level = ControlCenter.drag(brightFrom, d)
        shownFrom = level; shownAt = 0L
        if (atMs - sentAt < ControlCenter.SEND_MS) return emptyList()
        sentAt = atMs
        return listOf(Effect.Brightness(ControlCenter.setting(level)))
    }

    private fun tap(target: Int, atMs: Long): List<Effect> {
        return when (target) {
            ControlCenterLayout.CELL -> { changedAt = atMs; emptyList() }
            ControlCenterLayout.AUTO -> {
                if (unavailable) emptyList() else {
                    auto.set(!auto.on, atMs)
                    listOf(Effect.Auto(auto.on))
                }
            }
            in 0 until 4 -> {
                // Silent is the app's own; the others need Shizuku.
                if (target != 0 && !reachable) emptyList() else {
                    val on = !tiles[target].on
                    tiles[target].set(on, atMs)
                    listOf(Effect.Quick(ControlCenterPainter.QUICK_NAMES[target], on))
                }
            }
            ControlCenterLayout.SHOT -> listOf(Effect.Capture(record = false))
            ControlCenterLayout.RECORD -> listOf(Effect.Capture(record = true))
            else -> emptyList()
        }
    }

    /** The back is being recorded: the recording tile lit. Set by its holder. */
    var recording = false

    // ---- what the phone says ----

    /** The rear brightness as read, 1 to 255 (anything else: it cannot be), and whether it is automatic. */
    fun reading(value: Int, auto: Boolean, nowMs: Long) {
        if (!brightDragging) this.auto.set(auto, nowMs)
        if (value in 1..255) {
            if (!brightDragging) {
                // From wherever the cell is showing now, to the new reading.
                val now = if (level < 0f) -1f else shownLevel(nowMs)
                level = ControlCenter.level(value)
                if (now >= 0f && Math.abs(now - level) > 0.005f) { shownFrom = now; shownAt = nowMs }
            }
            unavailable = false
        } else {
            unavailable = true
            if (level < 0f) level = 0.5f
        }
    }

    /** The tiles as the app reports them: silent, Bluetooth, mobile data, Wi-Fi; and whether the last three can be switched. */
    fun quickStates(states: BooleanArray, reachable: Boolean, nowMs: Long) {
        this.reachable = reachable
        for (i in 0 until 4) tiles[i].set(states.getOrElse(i) { false }, nowMs)
    }

    // ---- what is drawn ----

    /** The level the cell shows: the finger's while it drags; otherwise pouring to the last reading. */
    private fun shownLevel(nowMs: Long): Float {
        val target = level.coerceAtLeast(ControlCenter.MIN_LEVEL)
        if (brightDragging || shownFrom < 0f) { shownFrom = target; shownAt = 0L; return target }
        if (shownAt == 0L) return target
        val t = ((nowMs - shownAt) / ControlCenter.POUR_MS).coerceIn(0f, 1f)
        if (t >= 1f) { shownFrom = target; shownAt = 0L; return target }
        return shownFrom + (target - shownFrom) * Tween.easeInOut(t)
    }

    /** How far the figure is grown in: in while it changes, out two seconds after. */
    private fun figureGrow(nowMs: Long): Float {
        val want = if (ControlCenter.figureShown(nowMs, changedAt)) 1f else 0f
        val t0 = ((nowMs - growAt) / ChargeOverlay.SLIDE_MS).coerceIn(0f, 1f)
        val current = growFrom + (growTo - growFrom) * Tween.easeInOut(t0)
        if (want != growTo) { growFrom = current; growTo = want; growAt = nowMs }
        val t = ((nowMs - growAt) / ChargeOverlay.SLIDE_MS).coerceIn(0f, 1f)
        return growFrom + (growTo - growFrom) * Tween.easeInOut(t)
    }

    /** The control centre as it is to be drawn at [nowMs]. */
    fun look(nowMs: Long): ControlCenterPainter.Look {
        for (i in 0 until 4) {
            lookTiles[i] = if (i == 0 || reachable) tiles[i].shown(nowMs) else 0f
        }
        return lookOut.update(
            level = shownLevel(nowMs),
            figureGrow = figureGrow(nowMs),
            unavailable = unavailable,
            auto = if (unavailable) 0f else auto.shown(nowMs),
            tiles = lookTiles,
            reachable = reachable,
            pressed = if (locked && pressed in 1 until 4) ControlCenterLayout.NONE else pressed,
            recording = recording,
            locked = locked,
            autoStrobe = ControlCenterPainter.autoStrobe(nowMs, autoStrobeAt),
        )
    }

    private val lookTiles = FloatArray(4)
    private val lookOut = ControlCenterPainter.Look(0f, 0f, false, 0f, lookTiles, false)

    companion object {
        const val SIDE_MS = 220L
        const val SIDE_HANDOFF_MS = 55L
        const val SIDE_DIM_FADE_MS = 45L
        const val SIDE_TRAVEL = 240f
    }
}
