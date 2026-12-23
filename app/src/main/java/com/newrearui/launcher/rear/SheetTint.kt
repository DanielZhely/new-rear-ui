package com.newrearui.launcher.rear

import com.newrearui.launcher.data.GlassStyle

/**
 * The tint of the shell sheet's clear glass, as the panel tints its own: Glass settings'
 * style when one is chosen (GlassTint), else the clear glass (GlassLuminance.clearTint) —
 * the panel's styledTint and clearReactive, over a middling ground. The shell sheet has no
 * picture of what is behind it to react to — SurfaceFlinger blurs the live rear under it,
 * and no picture of it ever reaches this process — so every pane takes the same tint.
 */
object SheetTint {

    /**
     * A clear pane's body: [style]'s when one is chosen, else under [glass] clear glass,
     * else the built-in DISC_TINT, as the panel's clearReactive under ORIGINAL.
     */
    fun of(glass: Boolean, style: GlassStyle?): Int {
        if (style != null) return GlassTint.of(style, MIDDLING, MIDDLING)
        if (!glass) return Glass.DISC_TINT
        return GlassLuminance.clearTint(MIDDLING)
    }

    /**
     * Visible dynamic surface glass tint for cards, tiles, notification bubbles, and
     * sheet buttons: adapts to [local]/[mean] backdrop luminance and never drops to 0 alpha.
     */
    fun surfaceOf(
        glass: Boolean,
        style: GlassStyle?,
        local: Float = 0.28f,
        mean: Float = 0.28f,
        baseTint: Int = Glass.TINT,
    ): Int {
        if (style != null) return GlassTint.of(style, local, mean)
        if (!glass) return GlassLuminance.reactive(baseTint, local)
        val reactive = GlassLuminance.reactive(baseTint, local)
        val a = (reactive ushr 24) and 0xFF
        val minA = if (local > 0.55f) 0x24 else 0x1E
        return if (a >= minA) reactive else (reactive and 0x00FFFFFF) or (minA shl 24)
    }

    /** The brightness assumed behind the sheet: neither end, so nothing reacts. */
    const val MIDDLING = 0.5f
}
