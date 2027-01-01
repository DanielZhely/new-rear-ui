package com.newrearui.launcher.service

/**
 * Reads the answer of `cmd statusbar add-tile <component>`.
 *
 * The shell command exits non-zero for the errors it knows about, but not every refusal
 * reaches the exit code: a missing service, an older SystemUI or a shell that swallowed
 * the failure can still leave a message on stdout. Treating "no exception thrown" as
 * success made the settings screen toast "Added" for a tile that was never added and skip
 * the requestAddTileService fallback that would have put it there.
 */
internal object PortalTileAdd {
    private val FAILURE_WORDS = listOf(
        "error", "exception", "invalid", "unknown", "usage", "requires", "not found",
        "failed", "failure", "denied", "denial", "unable", "cannot", "can't", "could not",
        "refused", "unsupported", "unrecognized", "no such",
    )

    fun accepted(exitCode: Int, output: String): Boolean {
        if (exitCode != 0) return false
        val text = output.trim()
        if (text.isEmpty()) return true
        val lower = text.lowercase(java.util.Locale.ROOT)
        return FAILURE_WORDS.none { lower.contains(it) }
    }
}
