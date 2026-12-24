package com.newrearui.launcher.rear

/** The active Glass style controls the body, with additional opacity for the minutes. */
internal object DualClockOpacity {
    data class Values(val hours: Float, val minutes: Float)

    fun resolve(glass: Float, minuteExtra: Float): Values {
        val base = if (glass.isFinite()) glass.coerceIn(0f, 1f) else 0.4f
        val extra = if (minuteExtra.isFinite()) minuteExtra.coerceIn(0.05f, 1f) else 0.3f
        return Values(base, base + (1f - base) * extra)
    }
}
