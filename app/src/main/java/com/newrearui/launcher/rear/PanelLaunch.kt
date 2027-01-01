package com.newrearui.launcher.rear

/**
 * Whether a launch intent for the exported rear panel comes from a caller that may hand it
 * state: the shell that places the panel, or this app itself. Any other app starting the
 * activity (cold, or a new intent onto its singleTask) must not be able to set config or
 * flip the wake guard.
 */
object PanelLaunch {
    const val SHELL_UID = 2000
    const val SHELL_PACKAGE = "com.android.shell"

    fun trusted(
        launchedFromUid: Int,
        launchedFromPackage: String?,
        selfUid: Int,
        selfPackage: String,
    ): Boolean = launchedFromUid == selfUid ||
        launchedFromUid == SHELL_UID ||
        launchedFromPackage == SHELL_PACKAGE ||
        launchedFromPackage == selfPackage
}
