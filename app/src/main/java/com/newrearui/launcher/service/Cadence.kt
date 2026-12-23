package com.newrearui.launcher.service

/** Local panel maintenance and weather refresh intervals. */
object Cadence {
    const val FAST_MS = 120_000L
    const val WEATHER_MS = 300_000L
    fun forPanelState(@Suppress("UNUSED_PARAMETER") panelOn: Boolean): Long = FAST_MS
}
