package com.newrearui.launcher.rear

import com.newrearui.launcher.Panel

/**
 * The rear touchscreen's first finger, from `getevent <device>` lines, as down, move and
 * up in panel pixels — the shell service cannot otherwise see a guest app's touches
 * (see EdgeGestures).
 *
 * Multitouch protocol B, as [BandTap] reads it: a tracking id starts a contact, -1 ends
 * it, positions arrive between SYN_REPORTs. Events are emitted on the SYN that closes a
 * frame, so a down carries its first position rather than none; a contact that lands and
 * lifts within one frame (a very light tap) is a down and then an up.
 *
 * Other fingers are ignored until the first lifts; a finger still down then is not
 * promoted, the next landing is the new first. The last position is kept across lifts, as
 * the kernel only re-sends an axis that changed, so a landing at the same X or Y as the
 * last contact arrives without it.
 */
class RearTouches(private val maxX: Int, private val maxY: Int) {

    sealed interface Event { val x: Float; val y: Float; val atMs: Long }
    data class Down(override val x: Float, override val y: Float, override val atMs: Long) : Event
    data class Move(override val x: Float, override val y: Float, override val atMs: Long) : Event
    data class Up(override val x: Float, override val y: Float, override val atMs: Long) : Event

    private var slot = 0
    private var primary = -1
    private var landed = false
    private var lifted = false
    private var moved = false
    private var rawX = -1
    private var rawY = -1

    private val tokens = LongArray(3)

    /** The events this line completes, in order: none for most lines. */
    fun feed(line: String, nowMs: Long): List<Event> {
        if (!lastHexTriple(line, tokens)) return emptyList()
        val type = tokens[0].toInt()
        val code = tokens[1].toInt()
        val value = tokens[2].toInt()
        if (type == EV_SYN && code == SYN_REPORT) return frame(nowMs)
        if (type != EV_ABS) return emptyList()
        when (code) {
            ABS_MT_SLOT -> slot = value
            ABS_MT_TRACKING_ID -> if (value == -1) {
                if (slot == primary) lifted = true
            } else if (primary < 0) {
                primary = slot; landed = true
            }
            ABS_MT_POSITION_X -> if (slot == primary) { rawX = value; moved = true }
            ABS_MT_POSITION_Y -> if (slot == primary) { rawY = value; moved = true }
        }
        return emptyList()
    }

    private fun frame(nowMs: Long): List<Event> {
        if (rawX < 0 || rawY < 0) {
            // Only before the very first position: nothing to report, but never stay stuck.
            if (lifted) primary = -1
            landed = false; lifted = false; moved = false
            return emptyList()
        }
        val x = rawX * Panel.WIDTH / (maxX + 1f)
        val y = rawY * Panel.HEIGHT / (maxY + 1f)
        val e: List<Event> = when {
            landed && lifted -> listOf(Down(x, y, nowMs), Up(x, y, nowMs))
            landed -> listOf(Down(x, y, nowMs))
            lifted -> listOf(Up(x, y, nowMs))
            moved && primary >= 0 -> listOf(Move(x, y, nowMs))
            else -> emptyList()
        }
        if (lifted) primary = -1
        landed = false; lifted = false; moved = false
        return e
    }

    private companion object {
        const val EV_SYN = 0x00
        const val SYN_REPORT = 0x00
        const val EV_ABS = 0x03
        const val ABS_MT_SLOT = 0x2f
        const val ABS_MT_POSITION_X = 0x35
        const val ABS_MT_POSITION_Y = 0x36
        const val ABS_MT_TRACKING_ID = 0x39
    }
}

/**
 * Tracks secondary multitouch fingers (slots other than [RearTouches]'s primary slot) so rapid
 * two-/multi-finger icon drumming on the App Drawer (Vivo OriginOS style) emits a [Tap] even when
 * the first finger hasn't lifted yet or lifts in the opposite order.
 */
internal class MultiTapTracker(private val maxX: Int, private val maxY: Int) {

    data class Tap(val x: Float, val y: Float, val atMs: Long)

    private class Slot {
        var active = false
        var primary = false
        var downX = -1f
        var downY = -1f
        var lastX = -1f
        var lastY = -1f
        var rawX = -1
        var rawY = -1
        var downAt = 0L
        var moved = false
        var landed = false
        var lifted = false
    }

    private val slots = Array(MAX_SLOTS) { Slot() }
    private var slot = 0
    private var primarySlot = -1
    private val tokens = LongArray(3)

    fun feed(line: String, nowMs: Long): List<Tap> {
        if (!lastHexTriple(line, tokens)) return emptyList()
        val type = tokens[0].toInt()
        val code = tokens[1].toInt()
        val value = tokens[2].toInt()
        if (type == EV_SYN && code == SYN_REPORT) return flush(nowMs)
        if (type != EV_ABS) return emptyList()
        when (code) {
            ABS_MT_SLOT -> slot = value
            ABS_MT_TRACKING_ID -> if (slot in 0 until MAX_SLOTS) {
                val s = slots[slot]
                if (value == -1) {
                    if (s.active) s.lifted = true
                } else if (!s.active) {
                    s.active = true
                    s.landed = true
                    s.lifted = false
                    s.moved = false
                    s.downAt = nowMs
                    if (primarySlot < 0) {
                        primarySlot = slot
                        s.primary = true
                    } else {
                        s.primary = false
                    }
                }
            }
            ABS_MT_POSITION_X -> if (slot in 0 until MAX_SLOTS) slots[slot].rawX = value
            ABS_MT_POSITION_Y -> if (slot in 0 until MAX_SLOTS) slots[slot].rawY = value
        }
        return emptyList()
    }

    private fun flush(nowMs: Long): List<Tap> {
        var out: MutableList<Tap>? = null
        for (i in 0 until MAX_SLOTS) {
            val s = slots[i]
            if (!s.active && !s.lifted) continue
            val hasPos = s.rawX >= 0 && s.rawY >= 0
            val x = if (hasPos) s.rawX * Panel.WIDTH / (maxX + 1f) else s.lastX
            val y = if (hasPos) s.rawY * Panel.HEIGHT / (maxY + 1f) else s.lastY
            if (s.landed && hasPos) {
                s.downX = x
                s.downY = y
                s.lastX = x
                s.lastY = y
                s.landed = false
            } else if (hasPos) {
                s.lastX = x
                s.lastY = y
                if (s.downX >= 0f &&
                    (kotlin.math.abs(x - s.downX) >= EdgeGestures.SLOP ||
                        kotlin.math.abs(y - s.downY) >= EdgeGestures.SLOP)
                ) {
                    s.moved = true
                }
            }
            if (s.lifted) {
                val isSecondaryTap = !s.primary && !s.moved && s.downX >= 0f && s.downY >= 0f &&
                    nowMs - s.downAt <= EdgeGestures.TAP_MS
                if (isSecondaryTap) {
                    if (out == null) out = ArrayList(2)
                    out.add(Tap(s.downX, s.downY, nowMs))
                }
                if (i == primarySlot) primarySlot = -1
                s.active = false
                s.primary = false
                s.landed = false
                s.lifted = false
                s.moved = false
            }
        }
        return out ?: emptyList()
    }

    private companion object {
        const val MAX_SLOTS = 10
        const val EV_SYN = 0x00
        const val SYN_REPORT = 0x00
        const val EV_ABS = 0x03
        const val ABS_MT_SLOT = 0x2f
        const val ABS_MT_POSITION_X = 0x35
        const val ABS_MT_POSITION_Y = 0x36
        const val ABS_MT_TRACKING_ID = 0x39
    }
}

/**
 * Reads the last three whitespace-separated tokens of a `getevent` line as hex into [out],
 * without splitting the line: the reader calls this for every event of every touch frame.
 */
internal fun lastHexTriple(line: String, out: LongArray): Boolean {
    var i = line.length - 1
    var parsed = 0
    while (parsed < 3) {
        while (i >= 0 && line[i].isWhitespace()) i--
        if (i < 0) return false
        val end = i + 1
        while (i >= 0 && !line[i].isWhitespace()) i--
        val start = i + 1
        var value = 0L
        for (j in start until end) {
            val c = line[j]
            val d = when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> return false
            }
            value = (value shl 4) or d.toLong()
        }
        out[2 - parsed] = value
        parsed++
    }
    return true
}
