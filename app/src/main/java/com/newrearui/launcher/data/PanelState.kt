package com.newrearui.launcher.data

/** Last local panel refresh. Screen data is supplied by its own device data source. */
data class PanelState(val fetchedAt: Long) {
    companion object { val EMPTY = PanelState(0L) }
}
