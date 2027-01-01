package com.newrearui.launcher.rear

/**
 * A close that arrives while the camera is still coming up: `am start` hands the rear
 * back to the camera a moment later, so the close reads the panel in focus and takes it
 * for the camera already closed. The launch state was then forgotten and the camera
 * arrived in front with nothing watching it and no way to close it.
 *
 * Waits, bounded, for the camera to take the focus before deciding the panel is back.
 */
internal object CameraLaunchWait {
    const val FOCUS_MS = 2_000L
    const val POLL_MS = 30L

    /** The focus once waited for, and whether the wait ran. */
    data class Focused(val pkg: String?, val task: Int?, val waited: Boolean)

    fun await(
        displayId: Int,
        focused: String?,
        task: Int?,
        panelPkg: String,
        cameraPkg: String,
        waitable: Boolean,
        valid: () -> Boolean,
        now: () -> Long,
        sleep: (Long) -> Unit,
        dump: () -> String,
    ): Focused {
        if (!waitable || focused != panelPkg) return Focused(focused, task, false)
        val deadline = now() + FOCUS_MS
        while (valid() && now() < deadline) {
            sleep(POLL_MS)
            if (!valid()) break
            val latest = dump()
            val pkg = FocusDump.focusedPackage(latest, displayId)
            if (pkg == cameraPkg || (pkg != null && pkg != panelPkg)) {
                return Focused(pkg, FocusDump.focusedTask(latest, displayId), true)
            }
        }
        return Focused(focused, task, true)
    }
}
