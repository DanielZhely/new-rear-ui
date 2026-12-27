package com.newrearui.launcher.rear

/**
 * Pure parser for `getevent -pl` volume-key device discovery and raw `getevent` EV_KEY lines.
 * Used by [RearUserService] to keep hardware Volume Up / Volume Down working and displaying on
 * the rear camera strip even when the front screen is off or locked.
 */
object VolumeKeyParser {

    private const val EV_KEY = 0x0001
    private const val CODE_VOLUME_DOWN = 0x0072
    private const val CODE_VOLUME_UP = 0x0073

    private val WHITESPACE = Regex("\\s+")
    private val ADD_DEVICE = Regex("""^add device \d+:\s*(\S+)""")

    /** Returns every input device path in `getevent -pl` that reports KEY_VOLUMEUP or KEY_VOLUMEDOWN. */
    fun devices(dump: String): List<String> {
        val out = LinkedHashSet<String>()
        var currentPath: String? = null
        var hasVolumeKey = false
        fun flush() {
            val p = currentPath
            if (p != null && hasVolumeKey) out.add(p)
        }
        for (line in dump.lineSequence()) {
            ADD_DEVICE.find(line)?.let {
                flush()
                currentPath = it.groupValues[1]
                hasVolumeKey = false
                return@let
            }
            if (currentPath != null && (line.contains("KEY_VOLUMEUP") || line.contains("KEY_VOLUMEDOWN") ||
                    line.contains("0073") || line.contains("0072"))
            ) {
                hasVolumeKey = true
            }
        }
        flush()
        return out.toList()
    }

    /**
     * Parses a single `getevent` line and returns:
     * - `+1` for Volume Up press/repeat (`value` 1 or 2)
     * - `-1` for Volume Down press/repeat (`value` 1 or 2)
     * - `0` for release / unrelated events.
     */
    fun parseDirection(line: String): Int {
        val tokens = line.trim().split(WHITESPACE).takeLast(3)
        if (tokens.size < 3) return 0
        val type = tokens[0].toIntOrNull(16) ?: return 0
        val code = tokens[1].toIntOrNull(16) ?: return 0
        val value = tokens[2].toLongOrNull(16)?.toInt() ?: return 0
        if (type != EV_KEY || (value != 1 && value != 2)) return 0
        return when (code) {
            CODE_VOLUME_UP -> 1
            CODE_VOLUME_DOWN -> -1
            else -> 0
        }
    }
}
