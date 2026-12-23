package com.newrearui.launcher.rear

internal object IdleMotion {
    fun leadMs(timeout: Long) = (timeout / 2).coerceIn(0L, 500L)

    fun returnHome(overlay: Boolean, main: Boolean, widgets: Boolean) =
        overlay || (!main && !widgets)

    fun bloom(now: Long, start: Long): Float {
        val elapsed = now - start
        if (start <= 0 || elapsed !in 0L until 376L) return -1f
        // Compress the 88 ms buildup into 24 ms, then resume the original outward motion.
        return if (elapsed < 24L) 0.2f * elapsed / 24f else (elapsed + 64L) / 440f
    }

    private fun smooth(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    fun light(progress: Float) = smooth(progress / 0.12f) * (1f - smooth((progress - 0.12f) / 0.36f))

    fun density(progress: Float) = smooth((progress - 0.06f) / 0.16f) * (1f - smooth((progress - 0.22f) / 0.56f))

    fun spread(progress: Float) = smooth((progress - 0.20f) / 0.80f)

    fun opacity(progress: Float) = 1f - smooth((progress - 0.26f) / 0.74f)
}
