package com.newrearui.launcher.rear

/**
 * THREE FINGERS SWIPED UP THE FRONT SCREEN (the owner, 2026-11-19): a piece of what is on it is
 * to go to the back. Nothing in Android tells an app of a swipe over other apps, so it is read
 * where the camera's tap is read (BandTap): the touchscreen's own events, which the shell may
 * read, fed here a line at a time as `getevent` prints them.
 *
 * It is the swipe, and nothing near it: exactly three fingers, down within a moment of each
 * other, every one of them gone up the screen by [RISE] of its height and more up than across,
 * soon after they landed. A fourth finger, or a slow drift, is not it. Told as it happens, the
 * fingers still down, and once for one putting-down of the hand.
 *
 * The screen is taken as it is made — upright. Held sideways, "up" is across it, and this does
 * not see it.
 */
class ThreeUp(private val maxY: Int) {
    private class Finger(var landed: Long) { var startX = -1; var startY = -1; var x = -1; var y = -1 }

    private val fingers = HashMap<Int, Finger>()
    private var slot = 0
    private var spoiled = false
    private var fired = false

    /** A line of `getevent` at [nowMs]: true as the swipe is seen. */
    fun feed(line: String, nowMs: Long): Boolean {
        val t = line.trim().split(WHITESPACE).takeLast(3)
        if (t.size < 3) return false
        val type = t[0].toIntOrNull(16) ?: return false
        val code = t[1].toIntOrNull(16) ?: return false
        val value = t[2].toLongOrNull(16)?.toInt() ?: return false
        if (type != EV_ABS) return false
        when (code) {
            ABS_MT_SLOT -> slot = value
            ABS_MT_TRACKING_ID -> if (value == -1) {
                fingers.remove(slot)
                // The hand is off: the next putting-down starts clean.
                if (fingers.isEmpty()) { spoiled = false; fired = false }
            } else {
                if (fingers.isEmpty()) { spoiled = false; fired = false }
                fingers[slot] = Finger(nowMs)
                if (fingers.size > 3) spoiled = true
            }
            ABS_MT_POSITION_X -> fingers[slot]?.let { f -> f.x = value; if (f.startX < 0) f.startX = value }
            ABS_MT_POSITION_Y -> fingers[slot]?.let { f ->
                f.y = value
                if (f.startY < 0) f.startY = value
                return seen(nowMs)
            }
        }
        return false
    }

    private fun seen(nowMs: Long): Boolean {
        if (fired || spoiled || fingers.size != 3) return false
        val first = fingers.values.minOf { it.landed }
        val last = fingers.values.maxOf { it.landed }
        if (last - first > TOGETHER_MS) { spoiled = true; return false }
        if (nowMs - last > WITHIN_MS) { spoiled = true; return false }
        for (f in fingers.values) {
            if (f.startY < 0 || f.startX < 0 || f.x < 0) return false
            val up = f.startY - f.y
            if (up < maxY * RISE) return false
            if (kotlin.math.abs(f.x - f.startX) > up) return false
        }
        fired = true
        return true
    }

    companion object {
        /** How far up each finger goes, of the screen's height; how close together they land; how soon after. */
        const val RISE = 0.07f
        const val TOGETHER_MS = 220L
        const val WITHIN_MS = 700L
        private const val EV_ABS = 0x03
        private const val ABS_MT_SLOT = 0x2f
        private const val ABS_MT_POSITION_X = 0x35
        private const val ABS_MT_POSITION_Y = 0x36
        private const val ABS_MT_TRACKING_ID = 0x39
        private val WHITESPACE = Regex("""\s+""")

        /**
         * The front touchscreen in `getevent -pl`'s list — the multi-touch device taller than it
         * is wide (the rear's is wider than tall: BandTap.rearDevice), the largest if there are
         * several: its path and the top of its Y. Null when there is none.
         */
        fun frontDevice(dump: String): Pair<String, Int>? {
            var path: String? = null
            var mx = -1
            var my = -1
            var found: Pair<String, Int>? = null
            fun close() {
                val p = path
                if (p != null && mx > 0 && my > 0 && my > mx && my > (found?.second ?: 0)) found = p to my
            }
            val add = Regex("""^add device \d+: (\S+)""")
            val axis = Regex("""(ABS_MT_POSITION_[XY])\s*:.*\bmax (\d+)""")
            for (line in dump.lineSequence()) {
                add.find(line)?.let { close(); path = it.groupValues[1]; mx = -1; my = -1; return@let }
                axis.find(line)?.let {
                    val max = it.groupValues[2].toInt()
                    if (it.groupValues[1].endsWith("X")) mx = max else my = max
                }
            }
            close()
            return found
        }
    }
}
