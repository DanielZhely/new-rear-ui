package com.newrearui.launcher.rear

import com.newrearui.launcher.data.GlassReactivity
import com.newrearui.launcher.data.GlassStyle

/**
 * A piece of glass's tint under a chosen [GlassStyle]: its tint, adjusted for the
 * brightness behind the piece ([local]) or behind the whole panel ([mean]) — or for
 * neither — as GlassLuminance.reactive adjusts the built-in ones.
 */
object GlassTint {
    fun of(style: GlassStyle, local: Float, mean: Float): Int = when (style.reactivity) {
        GlassReactivity.NONE -> style.tint()
        GlassReactivity.GLOBAL -> GlassLuminance.reactive(style.tint(), mean)
        GlassReactivity.SHARD -> GlassLuminance.reactive(style.tint(), local)
    }
}
