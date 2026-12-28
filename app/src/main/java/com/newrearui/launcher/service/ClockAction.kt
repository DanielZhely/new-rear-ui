package com.newrearui.launcher.service

/** Recheck the live button label: Clock can reorder actions after the panel drew them. */
internal enum class ClockAction(words: String) {
    PAUSE("pause"),
    RESUME("resume|continue|start"),
    END_TIMER("cancel|dismiss|stop|delete"),
    SNOOZE("snooze|repeat|later"),
    DISMISS_ALARM("dismiss|stop|off|close|cancel");

    private val label = Regex("""\b(?:$words)\b""", RegexOption.IGNORE_CASE)

    fun matches(text: String): Boolean = label.containsMatchIn(text)

    fun index(labels: List<String>, preferred: Int): Int {
        if (preferred in labels.indices && matches(labels[preferred])) return preferred
        return labels.indexOfFirst(::matches)
    }
}
