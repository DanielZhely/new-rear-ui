package com.newrearui.launcher.rear

import com.newrearui.launcher.Panel
import kotlin.math.abs

/**
 * The notifications as a pull-down list, over a guest or the panel: pulled from the top edge's left half, as
 * the control centre is from its left (ControlCenter). Swiped sideways, a row is dismissed: it fades
 * as it goes, and the rows under it rise into its place under the finger already. Dragged up, the
 * list scrolls and, once it can't, shuts; from the bottom edge it shuts at once, however long the
 * list; a tap beside the rows shuts it too.
 *
 * Pure: times are handed in, and what it means is said by [Effect]s. In panel units. Not
 * thread-safe: ShellNotices holds the lock.
 *
 * @param left where the usable area starts (RearGeometry.cutoutUnits): the rows stand right of it.
 */
class NoticeShade(private val left: Float) {

    data class Item(val key: String, val pkg: String, val app: String, val title: String, val text: String)

    sealed interface Effect {
        data class Dismissed(val key: String) : Effect
        /** It will be settled shut at [atMs]. */
        data class ShutAt(val atMs: Long) : Effect
        /** The row of [key] tapped. */
        data class Tapped(val key: String) : Effect
        /** All of [keys] dismissed at once, by the clear button; the last of them gone at [doneAtMs]. */
        data class ClearedAll(val keys: List<String>, val doneAtMs: Long) : Effect
        /** Switch horizontally to the control centre ([dir]: -1 left, +1 right). */
        data class SwitchToControlCenter(val dir: Float) : Effect
    }

    /** The clear button as it stands: a circle of [size] at [cx], [cy]. */
    class Clear(val cx: Float, val cy: Float, val size: Float, val alpha: Float)

    /** One row as it stands now. */
    class Row(val item: Item, val top: Float, val height: Float, val dx: Float, val alpha: Float, val index: Int = 0)

    /** On its way out: swiped, flying sideways from [fromDx]; or [up], cleared, sliding off to the right from [atMs] in its turn. */
    private class Leaving(val fromDx: Float, val dir: Float, val atMs: Long, val up: Boolean = false)

    private var items: List<Item> = emptyList()
    private val leaving = HashMap<String, Leaving>()

    private var pulling = false
    private var pullFrom = 0f
    private var pullAt = 0f
    private val pullSpeed = FingerSpeed()

    private var settleFrom = 0f
    private var settleTo = 0f
    private var settleAt = 0L

    private var scroll = 0f
    private var flingStart = 0f
    private var flingTo = 0f
    private var flingAt = 0L
    private var flinging = false
    /** How far a drag up past the list's end has taken it towards shut. */
    private var closing = 0f

    var swapTopPulls = false

    private enum class Finger { NONE, UNDECIDED, SWIPE, VERTICAL, SWITCH }
    private var finger = Finger.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var lastX = 0f
    private var lastMs = 0L
    private val verticalSpeed = FingerSpeed()
    private var fingerRow: String? = null
    /** The finger landed on the bottom edge: dragged up, it shuts the list rather than scroll it. */
    private var fromBottom = false
    /** Whether dragging up past the list's end may close the shade on this gesture (already at end or started from bottom). */
    private var closeAllowed = false
    /** The finger landed on the clear button. */
    private var onClear = false
    /** When the clear button was last pressed, 0 for not since it opened: the button and the empty line stay away after. */
    private var clearedAt = 0L
    private var swipeKey: String? = null
    private var swipeDx = 0f
    private var springKey: String? = null
    private var springFrom = 0f
    private var springAt = 0L
    private var sideAt = 0L
    private var sideDir = 0f
    private var sideIn = false

    /** A drag or settle takes over: an in-flight slide must not override it when it ends. */
    private fun cancelSide() {
        sideAt = 0L
        sideDir = 0f
        sideIn = false
    }

    /** The list as the app has it now. A row on its way out stays where it was until it has gone. */
    fun items(next: List<Item>) {
        val out = items.withIndex().filter { it.value.key in leaving }
        val merged = next.filter { it.key !in leaving }.toMutableList()
        for ((i, item) in out) merged.add(i.coerceAtMost(merged.size), item)
        items = merged
        if (next.any { it.key !in leaving }) clearedAt = 0L
        if (swipeKey != null && merged.none { it.key == swipeKey }) { swipeKey = null; swipeDx = 0f }
        if (fingerRow != null && merged.none { it.key == fingerRow }) fingerRow = null
        scroll = scroll.coerceIn(0f, maxScroll())
    }

    val count: Int get() = items.count { it.key !in leaving }

    /** Direct 1:1 finger tracking while dragging, plus 2nd-order physics spring on release. */
    private val pullChase = ControlCenter.Chase()
    private val closeChase = ControlCenter.Chase()
    private val motionSpring = PhysicsSpring(stiffness = 360f, dampingRatio = 0.72f, restEpsilon = 0.0008f)

    /** The drag back up as shown: direct 1:1 under the finger. */
    private fun shownClosing(now: Long): Float = closing

    fun beginPull(downY: Float, y: Float, now: Long) {
        cancelSide()
        pulling = true
        pullFrom = downY
        pullAt = y
        pullChase.snap(y - downY, now)
        motionSpring.snap(ControlCenter.progress(false, y - downY), now)
        pullSpeed.start(y, now)
        settleTo = 0f
        settleAt = 0L
        scroll = 0f
        flinging = false
        closing = 0f
        closeChase.reset()
        springKey = null
        swipeKey = null
        swipeDx = 0f
        finger = Finger.NONE
    }

    fun movePull(y: Float, now: Long) {
        if (!pulling) return
        pullAt = y
        motionSpring.snap(ControlCenter.rubberBand((pullAt - pullFrom) / ControlCenter.TRAVEL), now)
        pullSpeed.move(y, now)
    }

    fun endPull(y: Float, now: Long): List<Effect> {
        if (!pulling) return emptyList()
        // A lift at the last position must let a stationary hold expire cleanly.
        val v = pullSpeed.release(y, now)
        pullAt = y
        pulling = false
        val from = ControlCenter.progress(false, pullAt - pullFrom)
        return settle(from, ControlCenter.release(false, pullAt - pullFrom, v), now, v)
    }

    /** Shut, by its settle. */
    fun close(now: Long): List<Effect> = settle(progress(now), false, now)

    fun reset() {
        cancelSide()
        pulling = false
        settleFrom = 0f; settleTo = 0f; settleAt = 0L; settleVelocity = 0f
        motionSpring.snap(0f, 0L)
        scroll = 0f; flinging = false; closing = 0f; closeChase.reset()
        finger = Finger.NONE
        fromBottom = false; closeAllowed = false
        fingerRow = null; swipeKey = null; swipeDx = 0f; springKey = null; springAt = 0L
        onClear = false; clearedAt = 0L
        items = items.filter { it.key !in leaving }
        leaving.clear()
    }

    private var settleVelocity = 0f
    private var settleMs = SETTLE_MS

    private fun settle(from: Float, open: Boolean, now: Long, velocity: Float = 0f): List<Effect> {
        cancelSide()
        settleFrom = from
        settleTo = if (open) 1f else 0f
        settleAt = now
        val maxP = ControlCenter.SPEED_MAX / ControlCenter.TRAVEL
        settleVelocity = (velocity / ControlCenter.TRAVEL).coerceIn(-maxP, maxP)
        val toward = if (open) velocity else -velocity
        settleMs = ControlCenter.settleMs(kotlin.math.abs(settleTo - from) * ControlCenter.TRAVEL, toward)
        val releaseVel = (velocity * 1000f / ControlCenter.TRAVEL).coerceIn(-16f, 16f)
        motionSpring.stiffness = if (open) 360f else 400f
        motionSpring.dampingRatio = if (open) 0.72f else 0.96f
        val motionFrom = if (open && motionSpring.value > from) motionSpring.value else from
        motionSpring.snap(motionFrom, now)
        motionSpring.retarget(settleTo, now, addVelocity = releaseVel)
        closing = 0f
        closeChase.reset()
        return if (open) emptyList() else listOf(Effect.ShutAt(now + settleMs))
    }

    /** How far open, 0 to 1. */
    fun progress(now: Long): Float {
        if (sideAt != 0L) {
            val elapsed = now - sideAt
            val t = (elapsed.toFloat() / SIDE_MS).coerceIn(0f, 1f)
            if (t >= 1f) {
                sideAt = 0L
                settleFrom = if (sideIn) 1f else 0f
                settleTo = settleFrom
                settleAt = 0L
                motionSpring.snap(settleTo, now)
            }
            return if (sideIn || elapsed < ControlCenterModel.SIDE_HANDOFF_MS) 1f else 0f
        }
        if (pulling) {
            val raw = (pullAt - pullFrom) / ControlCenter.TRAVEL
            motionSpring.snap(ControlCenter.rubberBand(raw), now)
            return raw.coerceIn(0f, 1f)
        }
        if (closing > 0f) {
            val p = ControlCenter.progress(true, -closing)
            motionSpring.snap(p, now)
            return p
        }
        if (settleAt == 0L) return settleTo
        return Spring.at(settleFrom, settleTo, settleVelocity, now - settleAt, settleMs)
    }

    /** Tactile motion progress (rubber-band past 1f while dragging, juicy elastic bump on fast open, crisp tuck on close). */
    fun motionProgress(now: Long): Float {
        if (sideAt != 0L) return progress(now)
        if (pulling) {
            val m = ControlCenter.rubberBand((pullAt - pullFrom) / ControlCenter.TRAVEL)
            motionSpring.snap(m, now)
            return m
        }
        if (closing > 0f) {
            val p = ControlCenter.progress(true, -closing)
            motionSpring.snap(p, now)
            return p
        }
        if (settleAt == 0L && motionSpring.settled) return settleTo
        return motionSpring.step(now)
    }

    fun isMotionAnimating(): Boolean = !motionSpring.settled

    fun sideOffsetX(now: Long): Float {
        if (sideAt == 0L) return 0f
        val t = ((now - sideAt).toFloat() / SIDE_MS).coerceIn(0f, 1f)
        val eased = Spring.unit(t)
        return if (sideIn) -sideDir * SIDE_TRAVEL * (1f - eased) else sideDir * SIDE_TRAVEL * eased
    }

    fun sideAlpha(now: Long): Float {
        if (sideAt == 0L) return 1f
        val t = ((now - sideAt).toFloat() / SIDE_MS).coerceIn(0f, 1f)
        val eased = Spring.unit(t)
        return if (sideIn) eased else 1f - eased
    }

    fun isSideAnimating(now: Long): Boolean = sideAt != 0L && now - sideAt < SIDE_MS
    fun isSideSlidingOut(now: Long): Boolean = sideAt != 0L && !sideIn && now - sideAt < SIDE_MS
    fun sideDimOut(now: Long): Float = (1f - (now - sideAt).toFloat() / ControlCenterModel.SIDE_DIM_FADE_MS).coerceIn(0f, 1f)

    fun slideIn(dir: Float, now: Long) {
        pulling = false; finger = Finger.NONE
        closing = 0f; closeChase.reset(); flinging = false
        settleFrom = 1f; settleTo = 1f; settleAt = 0L
        motionSpring.snap(1f, now)
        sideAt = now; sideDir = dir; sideIn = true
    }

    fun slideOut(dir: Float, now: Long): List<Effect> {
        pulling = false; finger = Finger.NONE
        closing = 0f; closeChase.reset(); flinging = false
        settleFrom = 0f; settleTo = 0f; settleAt = 0L
        motionSpring.snap(0f, now)
        sideAt = now; sideDir = dir; sideIn = false
        return listOf(Effect.ShutAt(now + SIDE_MS))
    }

    /**
     * Open or being pulled: a finger landing now is its own. Not while it settles shut: a finger
     * held through that would still be down when it got there, and the check that takes the
     * layers away would find it not shut yet and never look again, leaving the blocker over a
     * panel nobody could then touch.
     */
    fun shown(now: Long): Boolean = pulling || (settleTo > 0f && progress(now) > 0f)

    fun isShut(now: Long): Boolean = !pulling && finger == Finger.NONE && !isSideAnimating(now) && progress(now) <= 0f

    /** Exponential glide matching the App Drawer's SheetPager deceleration curve. */
    private fun currentScroll(now: Long): Float {
        val max = maxScroll(now)
        if (flinging) {
            val elapsed = (now - flingAt).coerceAtLeast(0L)
            val raw = flingTo + (flingStart - flingTo) * kotlin.math.exp(-elapsed / SheetPager.GLIDE_MS)
            scroll = raw.coerceIn(0f, max)
            if (raw <= 0f || raw >= max || abs(raw - flingTo) < SheetPager.REST_PX) {
                flinging = false
            }
        }
        scroll = scroll.coerceIn(0f, max)
        return scroll
    }

    fun moving(now: Long): Boolean =
        pulling || isSideAnimating(now) || (settleAt != 0L && now - settleAt < settleMs) || leaving.isNotEmpty() ||
            flinging ||
            (springKey != null && now - springAt < SPRING_MS)

    fun fingerDown(x: Float, y: Float, now: Long) {
        cancelSide()
        closing = 0f
        swipeKey = null
        swipeDx = 0f
        currentScroll(now)
        flinging = false
        finger = Finger.UNDECIDED
        closeChase.snap(0f, now)
        downX = x; downY = y; lastX = x; lastY = y; lastMs = now
        verticalSpeed.start(y, now)
        onClear = clear(now)?.let { c ->
            val r = c.size / 2f + CLEAR_SLOP
            (x - c.cx) * (x - c.cx) + (y - c.cy) * (y - c.cy) <= r * r
        } ?: false
        fromBottom = !onClear && y >= Panel.HEIGHT - BOTTOM_EDGE
        closeAllowed = fromBottom || scroll >= maxScroll(now) - 0.5f
        fingerRow = if (fromBottom || onClear) null else rows(now).firstOrNull { x >= rowLeft && x <= RIGHT && y >= it.top && y <= it.top + it.height }?.item?.key
    }

    fun fingerMove(x: Float, y: Float, now: Long): List<Effect> {
        if (finger == Finger.UNDECIDED) {
            val dx = abs(x - downX)
            val dy = abs(y - downY)
            if (maxOf(dx, dy) < EdgeGestures.SLOP) return emptyList()
            val switchDir = if (swapTopPulls) 1f else -1f
            val onEdge = (switchDir < 0f && downX >= RIGHT - SWITCH_EDGE) || (switchDir > 0f && downX <= left + SWITCH_EDGE)
            finger = when {
                dx > dy && (x - downX) * switchDir > 0f && ((fingerRow == null && !onClear) || onEdge) -> Finger.SWITCH
                dx > dy && fingerRow != null -> Finger.SWIPE
                else -> Finger.VERTICAL
            }
            if (finger == Finger.SWIPE) { swipeKey = fingerRow; springKey = null }
        }
        when (finger) {
            Finger.SWIPE -> {
                val raw = x - downX
                val biasMag = minOf(EdgeGestures.SLOP, abs(raw))
                val ramp = ((abs(raw) - EdgeGestures.SLOP) / SWIPE_BLEND_PX).coerceIn(0f, 1f)
                swipeDx = raw - kotlin.math.sign(raw) * biasMag * (1f - ramp)
            }
            Finger.SWITCH -> {
                val switchDir = if (swapTopPulls) 1f else -1f
                if ((x - downX) * switchDir >= 36f) {
                    finger = Finger.NONE
                    return slideOut(switchDir, now) + Effect.SwitchToControlCenter(switchDir)
                }
            }
            Finger.VERTICAL -> {
                verticalSpeed.move(y, now)
                drag(y - lastY, now)
            }
            else -> Unit
        }
        lastX = x
        lastY = y
        lastMs = now
        return emptyList()
    }

    /** [d] down positive: scrolls the list, closing only if [fromBottom] or the gesture started at the end. */
    private fun drag(d: Float, now: Long) {
        if (fromBottom) {
            closing = (closing - d).coerceAtLeast(0f)
            return
        }
        if (d < 0f) {
            val room = (maxScroll(now) - scroll).coerceAtLeast(0f)
            val into = minOf(-d, room)
            scroll += into
            if (closeAllowed) {
                closing += (-d - into)
            }
        } else {
            val back = minOf(d, closing)
            closing -= back
            scroll = (scroll - (d - back)).coerceAtLeast(0f)
            if (closing <= 0f && scroll < maxScroll(now) - 0.5f) {
                closeAllowed = false
            }
        }
    }

    fun fingerUp(x: Float, y: Float, now: Long): List<Effect> {
        val vRelease = if (finger == Finger.VERTICAL) verticalSpeed.release(y, now) else 0f
        // The raw touchscreen may report its final coordinates in the lift frame.
        val finalMove = if (finger != Finger.NONE && (x != lastX || y != lastY)) {
            fingerMove(x, y, now)
        } else emptyList()
        val was = finger
        finger = Finger.NONE
        return finalMove + when (was) {
            Finger.SWIPE -> {
                val key = swipeKey
                val dx = swipeDx
                swipeKey = null
                swipeDx = 0f
                if (key == null) {
                    emptyList()
                } else if (abs(dx) >= DISMISS_DX) {
                    leaving[key] = Leaving(dx, if (dx < 0f) -1f else 1f, now)
                    listOf(Effect.Dismissed(key))
                } else {
                    springKey = key; springFrom = dx; springAt = now
                    emptyList()
                }
            }
            Finger.SWITCH -> {
                val switchDir = if (swapTopPulls) 1f else -1f
                if ((x - downX) * switchDir >= 24f) {
                    slideOut(switchDir, now) + Effect.SwitchToControlCenter(switchDir)
                } else emptyList()
            }
            Finger.VERTICAL -> if (closing > 0f) {
                val from = progress(now)
                val stayOpen = when {
                    vRelease > ControlCenter.FLING -> true
                    vRelease < -ControlCenter.FLING -> false
                    else -> closing < ROW_H
                }
                settle(from, stayOpen, now, vRelease)
            } else {
                closeChase.snap(0f, now)
                val scrollVel = -vRelease
                val max = maxScroll(now)
                if (abs(scrollVel) > 0.08f && max > 0f) {
                    // Use the App Drawer's exponential coasting physics so stopping feels identical everywhere.
                    flingStart = scroll
                    flingTo = scroll + scrollVel * SheetPager.GLIDE_MS
                    flingAt = now
                    flinging = true
                }
                emptyList()
            }
            Finger.UNDECIDED -> when {
                onClear -> clearAll(now)
                fingerRow == null -> close(now)
                else -> fingerRow?.let { listOf(Effect.Tapped(it)) } ?: emptyList()
            }
            Finger.NONE -> emptyList()
        }
    }

    /**
     * The rows as they stand: those gone past their way out are let go here. A row's way out is
     * one measure, how far it has gone of [travel]: it fades by it, and its place closes by it,
     * so the rows under it rise as the finger takes it and go on rising as it flies.
     */
    fun rows(now: Long, visibleOnly: Boolean = false): List<Row> {
        if (leaving.isNotEmpty()) {
            var gone: ArrayList<String>? = null
            val entries = leaving.entries.iterator()
            while (entries.hasNext()) {
                val entry = entries.next()
                val l = entry.value
                if (now - l.atMs >= (if (l.up) RISE_MS else FLY_MS)) {
                    entries.remove()
                    val g = gone ?: ArrayList<String>().also { gone = it }
                    g.add(entry.key)
                }
            }
            val g = gone
            if (g != null) {
                val kept = ArrayList<Item>(items.size)
                for (i in items.indices) {
                    val item = items[i]
                    if (item.key !in g) kept.add(item)
                }
                items = kept
            }
        }
        val out = ArrayList<Row>(if (visibleOnly) 7 else items.size)
        var y = TOP - currentScroll(now)
        for (index in items.indices) {
            if (visibleOnly && y >= Panel.HEIGHT + 200f) break
            val item = items[index]
            val visible = !visibleOnly || y + ROW_H > -200f
            val l = leaving[item.key]
            val dx = rowDx(item.key, now)
            if (l != null && l.up) {
                // Cleared: sliding off to the right in its turn, fading as a swiped one does; its place kept.
                val t = ((now - l.atMs).toFloat() / RISE_MS).coerceIn(0f, 1f)
                val slid = travel * t * t * (3f - 2f * t)
                if (visible) out += Row(item, y, ROW_H, slid, 1f - slid / travel, index)
                y += ROW_H + GAP
                continue
            }
            val gone = (abs(dx) / travel).coerceIn(0f, 1f)
            val alpha = 1f - gone
            val scale = 1f - gone
            val h = ROW_H * scale
            if (visible) out += Row(item, y, h, dx, alpha, index)
            y += h + GAP * scale
        }
        return out
    }

    /**
     * Every row dismissed, by the clear button: they slide off to the right one after another,
     * [CHAIN_MS] apart, the bottom one on screen first and up from there. Those off screen go at
     * once, unseen.
     */
    private fun clearAll(now: Long): List<Effect> {
        val shown = rows(now).filter { it.item.key !in leaving }
        if (shown.isEmpty()) return emptyList()
        clearedAt = now
        swipeKey = null; springKey = null
        var k = 0
        var last = now
        for (r in shown.asReversed()) {
            val seen = r.top < Panel.HEIGHT && r.top + r.height > 0f
            val at = if (seen) now + CHAIN_MS * k++ else now
            leaving[r.item.key] = Leaving(0f, 0f, at, up = true)
            last = maxOf(last, at)
        }
        return listOf(Effect.ClearedAll(shown.map { it.item.key }, last + RISE_MS))
    }

    /**
     * The clear button, at the bottom of the screen however few rows there are, over them when
     * the list runs that far. Null with nothing to clear; it fades away once pressed.
     */
    fun clear(now: Long): Clear? {
        val fade = if (clearedAt == 0L) 1f else 1f - ((now - clearedAt).toFloat() / CLEAR_FADE_MS).coerceIn(0f, 1f)
        if (fade <= 0f) return null
        var any = clearedAt != 0L && items.isNotEmpty()
        if (!any && clearedAt == 0L) {
            for (i in items.indices) {
                if (items[i].key !in leaving) { any = true; break }
            }
        }
        if (!any) return null
        val top = Panel.HEIGHT - BOTTOM - CLEAR_D
        return Clear((rowLeft + RIGHT) / 2f, top + CLEAR_D / 2f, CLEAR_D, fade)
    }

    /** "No notifications" shows: none left, and not because they were all just cleared. */
    fun showsEmpty(): Boolean = items.isEmpty() && clearedAt == 0L

    private val rowLeft: Float get() = left + MARGIN
    /** How far a row goes to be gone: off the right edge, from where it stands. */
    private val travel: Float get() = Panel.WIDTH - rowLeft
    val rowsLeft: Float get() = rowLeft
    private fun rowDx(key: String, now: Long): Float {
        val leavingRow = leaving[key]
        if (leavingRow != null && !leavingRow.up) {
            val t = ((now - leavingRow.atMs).toFloat() / FLY_MS).coerceIn(0f, 1f)
            val eased = 1f - (1f - t) * (1f - t)
            return leavingRow.fromDx + (leavingRow.dir * travel - leavingRow.fromDx) * eased
        }
        return when (key) {
            swipeKey -> swipeDx
            springKey -> {
                val t = ((now - springAt).toFloat() / SPRING_MS).coerceIn(0f, 1f)
                springFrom * (1f - t) * (1f - t)
            }
            else -> 0f
        }
    }

    private fun maxScroll(now: Long? = null): Float {
        var height = 0f
        for (i in items.indices) {
            val item = items[i]
            val scale = if (now == null || leaving[item.key]?.up == true) 1f
                else 1f - (abs(rowDx(item.key, now)) / travel).coerceIn(0f, 1f)
            height += (ROW_H + GAP) * scale
        }
        return (TOP + height + CLEAR_D + BOTTOM - Panel.HEIGHT).coerceAtLeast(0f)
    }

    companion object {
        /** A finger at [x], [y] starts the pull: the top edge's left half of the usable area right of [left] (or right half when [swapped]), separated from Control Center at the center. */
        fun startsPull(x: Float, y: Float, left: Float, swapped: Boolean = false): Boolean {
            val mid = left + (Panel.WIDTH - left) / 2f
            return y <= ControlCenter.EDGE && (if (swapped) x >= mid + ControlCenter.CENTER_GAP else x >= left && x <= mid - ControlCenter.CENTER_GAP)
        }

        const val MARGIN = 16f
        /** The first row at the glass's margin (GlassCard.MIN), so its corner meets the display's. */
        const val TOP = 14f
        const val BOTTOM = 22f
        /** The panel's own notification height (RearDialView.NOTICE_H): a quarter of it. */
        const val ROW_H = 143f
        const val GAP = 10f
        val RIGHT: Float get() = Panel.WIDTH - MARGIN
        const val DISMISS_DX = 150f
        const val SETTLE_MS = ControlCenter.SETTLE_MAX_MS
        const val SIDE_MS = ControlCenterModel.SIDE_MS
        const val SIDE_TRAVEL = 240f
        const val SPRING_MS = 150L
        const val FLY_MS = 190L
        private const val SWITCH_EDGE = 28f
        private const val SWIPE_BLEND_PX = 36f
        /** The clear button: its size, and how far round it a finger still lands on it. */
        const val CLEAR_D = 56f
        const val CLEAR_SLOP = 8f
        const val CLEAR_FADE_MS = 120L
        /** Cleared, each row slides off to the right over this, the next one up this long after. */
        const val RISE_MS = 220L
        const val CHAIN_MS = 60L
        /**
         * Where a drag up shuts the list rather than scroll it: as the control centre's top edge
         * was before it was widened for cases — widened here too, that much more of the list
         * would no longer scroll.
         */
        const val BOTTOM_EDGE = 48f
    }
}
