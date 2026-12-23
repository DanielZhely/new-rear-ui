package com.newrearui.launcher.ui

import android.view.ViewGroup
import com.newrearui.launcher.data.PanelState
import com.newrearui.launcher.data.PanelConfig

/**
 * Release build: diagnostics do not exist.
 *
 * Same signature as the debug implementation in `src/debug`, so MainActivity needs no
 * conditional and no BuildConfig check — the variant decides, and the debug-only views,
 * MascotStripView and the JSON dump are simply not compiled into this build.
 */
object Diagnostics {
    fun install(slot: ViewGroup, onReset: () -> Unit = {}) = Unit
    fun render(state: PanelState, config: PanelConfig) = Unit
}
