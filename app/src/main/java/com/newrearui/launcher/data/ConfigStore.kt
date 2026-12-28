package com.newrearui.launcher.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Persists [PanelConfig] as one JSON blob.
 *
 * One blob rather than a preference per field, as a single document: the
 * config is written whole on every edit, and a growing key set would be worse to migrate
 * and clean up than to re-serialise.
 *
 * Deliberately holds no logic. Everything that could be wrong lives in PanelConfig's
 * codec, which is pure and JVM-testable; this project has no Robolectric, so anything
 * needing a Context is untested by construction and must therefore be trivial enough not
 * to need testing.
 */
class ConfigStore(private val context: Context) {

    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): PanelConfig = PanelConfig.decode(prefs.getString(KEY, null))

    /** The stored blob itself, undecoded — what UiTheme compares to know it may skip one. */
    fun raw(): String? = prefs.getString(KEY, null)

    fun save(config: PanelConfig) = synchronized(LOCK) {
        prefs.edit().putString(KEY, PanelConfig.encode(config)).apply()
    }

    /** Atomically reads, transforms, and persists [PanelConfig] across concurrent threads. */
    fun update(transform: (PanelConfig) -> PanelConfig): PanelConfig = synchronized(LOCK) {
        val current = load()
        val next = transform(current).sanitized()
        if (next != current) {
            // All writers share LOCK and readers see apply() immediately. The rear gets
            // the new state over the bridge, so a sensor event needn't fsync on the UI thread.
            prefs.edit().putString(KEY, PanelConfig.encode(next)).apply()
        }
        next
    }

    /**
     * Calls [onChange] whenever the stored config is written, by anyone in this process —
     * the settings screen's own rows, or the service settling something the panel decided.
     * Returns the way to stop. The listener is held by the returned function, since
     * SharedPreferences keeps its listeners only weakly.
     */
    fun listen(onChange: () -> Unit): () -> Unit {
        val p = prefs
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == KEY) onChange() }
        p.registerOnSharedPreferenceChangeListener(listener)
        return { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private companion object {
        const val PREFS = "panel_config"
        const val KEY = "config"
        val LOCK = Any()
    }
}
