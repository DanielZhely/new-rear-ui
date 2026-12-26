package com.newrearui.launcher.rear

/** Selection of a usable hardware refresh mode advertised by a display. */
object AodRefreshRate {
    data class Mode(val id: Int, val refreshRate: Float)

    fun highestModeAtOrBelow(modes: Iterable<Mode>, maxRefreshRate: Float): Mode? =
        modes.filter {
            it.id >= 0 && it.refreshRate.isFinite() && it.refreshRate > 0f &&
                it.refreshRate <= maxRefreshRate + REFRESH_RATE_TOLERANCE
        }.maxByOrNull { it.refreshRate }

    /** Highest valid hardware refresh mode advertised by the display (for active rear panel). */
    fun highestMode(modes: Iterable<Mode>): Mode? =
        modes.filter {
            it.id >= 0 && it.refreshRate.isFinite() && it.refreshRate > 0f
        }.maxByOrNull { it.refreshRate }

    /** Lowest valid hardware refresh mode advertised by the display (for moving AOD). */
    fun lowestMode(modes: Iterable<Mode>): Mode? =
        modes.filter {
            it.id >= 0 && it.refreshRate.isFinite() && it.refreshRate > 0f
        }.minByOrNull { it.refreshRate }

    /**
     * Mode selection for the rear LTPO display:
     * - Idle AOD / Flip-to-peek with something moving -> lowest hardware Hz (e.g. 24 Hz).
     * - Idle AOD / Flip-to-peek static (0 redraws) -> highest mode (120 Hz, ddic_min_fps=1)
     *   so the panel DDIC automatically self-refreshes down to 1 Hz in hardware.
     * - Active / touched / wake slider -> highest mode (120 Hz).
     */
    fun selectMode(modes: Iterable<Mode>, inIdleAod: Boolean, aodMoving: Boolean): Mode? =
        if (inIdleAod && aodMoving) lowestMode(modes) else highestMode(modes)

    private const val REFRESH_RATE_TOLERANCE = 0.01f
}
