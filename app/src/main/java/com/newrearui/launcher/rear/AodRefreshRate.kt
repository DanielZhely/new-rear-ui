package com.newrearui.launcher.rear

/** Selection of a usable hardware refresh mode advertised by a display. */
object AodRefreshRate {
    data class Mode(val id: Int, val refreshRate: Float)

    fun highestModeAtOrBelow(modes: Iterable<Mode>, maxRefreshRate: Float): Mode? =
        modes.filter {
            it.id >= 0 && it.refreshRate.isFinite() && it.refreshRate > 0f &&
                it.refreshRate <= maxRefreshRate + REFRESH_RATE_TOLERANCE
        }.maxByOrNull { it.refreshRate }

    private const val REFRESH_RATE_TOLERANCE = 0.01f
}
