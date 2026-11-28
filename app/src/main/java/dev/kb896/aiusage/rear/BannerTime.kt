package dev.kb896.aiusage.rear

import kotlin.math.sqrt

/**
 * A notification banner's time on the back: in over [IN_MS], held for as long as the owner set
 * (PanelConfig.noticeBannerSeconds), out over [OUT_MS]. The arithmetic alone, so it can be tested;
 * ShellNotices' banner thread moves the layer by it.
 */
object BannerTime {
    const val IN_MS = 260L
    const val OUT_MS = 220L
    /** One notification taking another's place on a banner that is up: the panel's wheel (RearDialView.WHEEL_MS). */
    const val TURN_MS = 300L

    /** How far that change has gone, 0 to 1, [t] after it began: at one pace, as the panel's wheel turns. */
    fun turn(t: Long): Float = (t.toFloat() / TURN_MS).coerceIn(0f, 1f)
    const val MIN_SECONDS = 3
    const val MAX_SECONDS = 12
    const val DEFAULT_SECONDS = 5
    const val DEFAULT_HOLD_MS = DEFAULT_SECONDS * 1000L

    /** The hold for a stored setting, whatever was stored. */
    fun holdMs(seconds: Int): Long = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS) * 1000L

    /** All of it, from the first frame to the last. */
    fun totalMs(holdMs: Long): Long = IN_MS + holdMs + OUT_MS

    fun over(t: Long, holdMs: Long): Boolean = t >= totalMs(holdMs)

    /** How far in it is, 0 to 1, [t] after it started. */
    fun shown(t: Long, holdMs: Long): Float = when {
        t < 0L -> 0f
        t < IN_MS -> { val p = 1f - t.toFloat() / IN_MS; 1f - p * p * p }
        t < IN_MS + holdMs -> 1f
        t < totalMs(holdMs) -> { val p = (t - IN_MS - holdMs).toFloat() / OUT_MS; 1f - p * p }
        else -> 0f
    }

    /** How long a held banner may sleep: [most], but never past the frame it starts to leave on. */
    fun idle(t: Long, holdMs: Long, most: Long): Long = (IN_MS + holdMs - t).coerceIn(0L, most)

    /**
     * The start time that has a banner [t] into its life leaving from [now], from where it is:
     * fully in, the whole way out; part in, out from that far; already leaving, left alone.
     */
    fun leavingAt(now: Long, t: Long, holdMs: Long): Long {
        if (t >= IN_MS + holdMs) return now - t
        val p = sqrt(1f - shown(t, holdMs))
        return now - IN_MS - holdMs - (p * OUT_MS).toLong()
    }
}
