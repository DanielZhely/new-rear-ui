package com.newrearui.launcher.ui

import android.app.AlertDialog
import android.content.Context
import android.text.TextUtils
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnLayout
import com.newrearui.launcher.R
import com.newrearui.launcher.data.PanelFont
import com.newrearui.launcher.data.PanelTheme
import com.newrearui.launcher.rear.PanelType
import com.newrearui.launcher.ui.glass.CardTitle
import com.newrearui.launcher.ui.glass.Ink

/**
 * The panel's font: every face it can be set in, each name written in its own face, the
 * chosen one ticked. Import first, then the theme's own face, the two the app ships,
 * imported ones (a long press removes them) and the phone's families — found in the
 * background, as that means opening every font file on it, with a glass spinner turning meanwhile.
 * They come ten at a time as the list is scrolled (LazyRows), each sliding in from the left as it
 * fades up, and the spinner stays under them until the last page is in.
 */
object FontPicker {

    fun show(
        context: Context,
        theme: PanelTheme,
        current: PanelFont?,
        onPick: (PanelFont?) -> Unit,
        onImport: () -> Unit,
        onRemove: (PanelFont) -> Unit,
        title: String = "Font",
        defaultLabel: String? = null,
        defaultFaceFont: PanelFont? = null,
    ) {
        val res = context.resources
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 8))
        }
        lateinit var dialog: AlertDialog
        // Each row with its face, put back after Modal's sweep sets the app's face on every
        // text in the dialog.
        val faced = mutableListOf<Pair<TextView, PanelType.Face>>()

        fun dress(row: TextView, face: PanelType.Face) {
            PanelType.weigh(row, face.typeface(PanelType.MEDIA), face.variation(PanelType.MEDIA))
        }

        fun row(name: String, font: PanelFont?, face: PanelType.Face, at: Int = box.childCount): TextView {
            val chosen = PanelFonts.sameChoice(font, current)
            val row = TextView(context).apply {
                text = name
                // Keep unusual font metrics from making a row taller than its neighbors.
                textSize = (19f * face.scale / PanelType.GLASS_SCALE).coerceIn(15f, 20f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Ink.primary(0f))
                gravity = Gravity.CENTER_VERTICAL
                includeFontPadding = false
                setPadding(dp(context, 14), 0, dp(context, 14), 0)
                if (chosen) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(context, 14).toFloat()
                        setColor(0x1FFFFFFF)
                    }
                    setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_check, 0)
                    compoundDrawableTintList = android.content.res.ColorStateList.valueOf(Ink.accent(0f))
                }
                setOnClickListener { dialog.dismiss(); onPick(font) }
                if (font != null && PanelFonts.isImported(context, font)) setOnLongClickListener {
                    Modal.show(Modal.builder(context)
                        .setTitle("Remove ${font.name}?")
                        .setMessage("Its files are deleted from the app. The panel goes back to its theme's font if it was set in it.")
                        .setNegativeButton("Keep", null)
                        .setPositiveButton("Remove") { _, _ -> dialog.dismiss(); onRemove(font) },
                        danger = true)
                    true
                }
            }
            dress(row, face)
            faced += row to face
            box.addView(row, at, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 56),
            ).apply { topMargin = dp(context, 2) })
            return row
        }

        fun heading(text: String, at: Int = box.childCount): TextView =
            TextView(context).apply {
                this.text = text
                CardTitle.style(this)
                setPadding(dp(context, 14), dp(context, 14), dp(context, 14), dp(context, 4))
                box.addView(this, at)
            }

        SettingsRows.navigation(box, "Import a font file", icon = R.drawable.ic_upload) { dialog.dismiss(); onImport() }
        val own = PanelType.face(res, theme, defaultFaceFont)
        val resetName = defaultLabel ?: if (theme == PanelTheme.ORIGINAL) PanelType.ANDROID_CLOCK_NAME else "Theme default"
        row(resetName, null, own)
        for (font in PanelFonts.bundled) row(font.name, font, PanelType.face(res, theme, font))
        val imported = PanelFonts.imported(context)
        if (imported.isNotEmpty()) {
            heading("Imported")
            for (font in imported) row(font.name, font, PanelType.face(res, theme, font))
        }
        val phoneHeading = heading("On this phone")
        val looking = com.newrearui.launcher.ui.glass.GlassSpinner(context).also { box.addView(it) }
        // The room kept for the fonts still to come (LazyRows): under the rows and the spinner.
        val filler = android.view.View(context)
        box.addView(filler, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))

        val scroll = com.newrearui.launcher.ui.glass.SoftEdgeScrollView(context).apply { addView(box) }
        dialog = Modal.show(Modal.builder(context)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton("Close", null))
        // The sheet keeps the height it opened at: the phone's fonts arriving scroll inside
        // it rather than stretching it.
        scroll.doOnLayout { scroll.layoutParams = scroll.layoutParams.apply { height = scroll.height } }
        faced.forEach { (row, face) -> dress(row, face) }

        // Finding the families reads each file's name; building a face opens the font for real,
        // so that is what goes ten at a time, on one thread, as the list is scrolled (LazyRows).
        val faces = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "font-faces").apply { isDaemon = true } }
        val lifecycle = lifecycleOwner(context)?.lifecycle
        val destroyObserver = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                faces.shutdownNow()
                if (dialog.isShowing) runCatching { dialog.dismiss() }
                owner.lifecycle.removeObserver(this)
            }
        }
        lifecycle?.addObserver(destroyObserver)
        dialog.setOnDismissListener {
            lifecycle?.removeObserver(destroyObserver)
            faces.shutdownNow()
        }
        fun finish() {
            looking.animate().alpha(0f).setDuration(SPINNER_OUT_MS).withEndAction { box.removeView(looking) }
        }
        faces.execute {
            val found = PanelFonts.system()
                .filterNot { theme == PanelTheme.ORIGINAL && it.name.equals(PanelType.ANDROID_CLOCK_NAME, ignoreCase = true) }
            box.post {
                if (!dialog.isShowing) return@post
                if (found.isEmpty()) { box.removeView(phoneHeading); box.removeView(looking); return@post }
                val paged = Paged(found.size)
                LazyRows.attach(scroll, filler, paged, found.size, isValid = { dialog.isShowing }) { page, done ->
                    val queued = runCatching {
                        faces.execute {
                            val built = page.mapNotNull { idx ->
                                runCatching { found[idx] to PanelType.face(res, theme, found[idx]) }.getOrNull()
                            }
                            box.post {
                                try {
                                    if (!dialog.isShowing) return@post
                                    // The spinner stays under the list until the last page is in.
                                    var at = box.indexOfChild(looking)
                                    built.forEachIndexed { i, (font, face) ->
                                        LazyRows.arrive(row(font.name, font, face, at++), i)
                                    }
                                    if (!paged.hasMore) finish()
                                } finally {
                                    done()
                                }
                            }
                        }
                    }
                    if (queued.isFailure) done()
                }
            }
        }
    }

    private const val SPINNER_OUT_MS = 160L

    private tailrec fun lifecycleOwner(context: Context): androidx.lifecycle.LifecycleOwner? = when (context) {
        is androidx.lifecycle.LifecycleOwner -> context
        is android.content.ContextWrapper -> lifecycleOwner(context.baseContext)
        else -> null
    }

    private fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density).toInt()
}
