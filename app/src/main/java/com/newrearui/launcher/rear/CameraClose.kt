package com.newrearui.launcher.rear

/** Timing and easing of the close gesture, mirroring the opening's spring and blurred backdrop. */
internal object CameraClose {
    /** The shortest the blur takes to lift once the live panel is behind the cover. */
    const val BLUR_FADE_MS = 180f
    /** How long the frozen preview takes to dissolve into the live one when a drag cancels. */
    const val CANCEL_FADE_MS = 150f
    /** How long the blurred snapshot takes to dissolve into the live panel after the camera goes. */
    const val REVEAL_MS = 260f

    fun smooth(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    /**
     * The backdrop's alpha while the live panel comes in under the cover: 1 until [progress]
     * moves past [fromProgress] and the fade has begun, 0 once the cover is hidden (and at
     * least [BLUR_FADE_MS] has passed). The opening's blur ramp, reversed.
     */
    fun blurAlpha(progress: Float, fromProgress: Float, elapsedMs: Long): Float {
        val from = fromProgress.coerceIn(0f, 1f)
        val p = progress.coerceIn(0f, 1f)
        val byProgress = if (from >= 1f) 1f else ((p - from) / (1f - from)).coerceIn(0f, 1f)
        val byTime = (elapsedMs / BLUR_FADE_MS).coerceIn(0f, 1f)
        return 1f - minOf(byProgress, byTime)
    }

    /** The frozen preview's alpha as the cancel spring settles: 1 at rest, 0 once back on the camera. */
    fun cancelAlpha(elapsedMs: Long): Float = 1f - smooth(elapsedMs / CANCEL_FADE_MS)

    /** [from] fading to 0 over a proportionally shorter smooth fade (the late-reveal fallback). */
    fun fadeAlpha(from: Float, elapsedMs: Long): Float {
        val start = from.coerceIn(0f, 1f)
        if (start <= 0f) return 0f
        return start * (1f - smooth(elapsedMs / (REVEAL_MS * start)))
    }
}
