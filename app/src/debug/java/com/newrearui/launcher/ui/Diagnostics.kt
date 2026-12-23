package com.newrearui.launcher.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.newrearui.launcher.Panel
import com.newrearui.launcher.R
import com.newrearui.launcher.data.PanelState
import com.newrearui.launcher.data.ArtImport
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.StatePayload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * Developer diagnostics: the payload the panel receives, and every mascot state animating
 * at once.
 *
 * This is the DEBUG implementation. `src/release` holds a no-op with the same signature,
 * so a release build contains neither these views nor MascotStripView nor this JSON
 * dump — they are absent, not hidden. Hiding was tried and is worse: a hidden
 * MascotStripView is still attached, and it posts a redraw every 40ms for as long as it
 * is, so a release build would animate five mascots nobody can see, forever.
 */
object Diagnostics {

    private val pretty = Json { prettyPrint = true }
    private var preview = java.lang.ref.WeakReference<TextView>(null)

    /**
     * @param onReset run after a reset, to rebuild the settings rows and repaint the
     *   preview — the stored values changed underneath them and every seeded control is
     *   now showing something that is no longer true.
     */
    fun install(slot: ViewGroup, onReset: () -> Unit = {}) {
        LayoutInflater.from(slot.context).inflate(R.layout.debug_panel, slot, true)
        preview = java.lang.ref.WeakReference(slot.findViewById<TextView>(R.id.preview_text))
        // The debug panel styles its own views: MainActivity cannot, because these ids
        // do not exist in a release build.
        slot.findViewById<TextView>(R.id.preview_label).setTextColor(Panel.Palette.DIM)
        preview.get()?.setTextColor(Panel.Palette.FG)
        slot.findViewById<View>(R.id.rule_3).setBackgroundColor(Panel.Palette.RULE)
        // Same typeface as everything else. The panel is drawn in Departure Mono and a
        // diagnostics block in the system sans would read as a different application.
        // The only way back to the built-in mark, and deliberately debug-only: the mark
        // is a third party's, shipped for fidelity rather than as a choice on offer, so
        // "use the ACRNM mark" is not a button to put in front of a user.
        slot.findViewById<android.widget.Button>(R.id.debug_reset_art).setOnClickListener {
            val store = ConfigStore(slot.context)
            ArtImport.clear(slot.context)
            store.save(store.load().copy(art = com.newrearui.launcher.data.ArtConfig()))
            onReset()
        }

        // Shut until asked for, at the foot of General: a switch at the card's top opens it.
        val body = slot.findViewById<View>(R.id.debug_body)
        slot.findViewById<View>(R.id.debug_heading).visibility = View.GONE
        val opener = android.widget.LinearLayout(slot.context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        (body.parent as ViewGroup).addView(opener, 0)
        SettingsRows.toggle(opener, "Debug", false) { on ->
            body.visibility = if (on) View.VISIBLE else View.GONE
        }

        // In the front's face, not the old monospaced one.
        for (id in intArrayOf(R.id.debug_heading, R.id.preview_label, R.id.preview_text,
                R.id.mascot_heading)) {
            UiType.dress(slot.findViewById<TextView>(id))
        }
        // The card's title, as every other card's: see CardTitle.
        com.newrearui.launcher.ui.glass.CardTitle.style(slot.findViewById(R.id.debug_heading))
    }

    /** Renders the payload exactly as the panel receives it, config included. */
    fun render(state: PanelState, config: PanelConfig) {
        val view = preview.get() ?: return
        val raw = StatePayload.encode(state, config)
        view.text = try {
            pretty.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(raw))
        } catch (_: Exception) {
            raw
        }
    }

}
