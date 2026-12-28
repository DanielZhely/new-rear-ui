package com.newrearui.launcher.rear

import kotlin.math.roundToInt

/** Find the strongest *group* of similar hues, ignoring transparent padding and isolated highlights. */
internal object MediaArtworkColor {
    private const val HUES = 24
    private const val FALLBACK = -0xcfcfc8 // #303038

    fun dominant(pixels: IntArray): Int {
        val votes = LongArray(HUES)
        val red = LongArray(HUES)
        val green = LongArray(HUES)
        val blue = LongArray(HUES)
        val count = IntArray(HUES)
        var opaque = 0
        var gray = 0L
        for (pixel in pixels) {
            if ((pixel ushr 24) < 128) continue
            val r = (pixel ushr 16) and 255
            val g = (pixel ushr 8) and 255
            val b = pixel and 255
            val top = maxOf(r, g, b)
            val chroma = top - minOf(r, g, b)
            opaque++
            gray += (r + 2 * g + b) / 4
            if (chroma < 20 || top < 35 || chroma * 6 < top) continue
            val hue = when (top) {
                r -> (g - b).toFloat() / chroma
                g -> 2f + (b - r).toFloat() / chroma
                else -> 4f + (r - g).toFloat() / chroma
            }
            val key = ((hue * (HUES / 6)).roundToInt() + HUES) % HUES
            val weight = 24L + chroma
            count[key]++
            votes[key] += weight
            red[key] += weight * r
            green[key] += weight * g
            blue[key] += weight * b
        }
        if (opaque == 0) return FALLBACK
        // Smooth over the hue wheel seam so adjacent reds in a photograph vote together.
        fun score(i: Int) = votes[i] * 2 + votes[(i + 1) % HUES] + votes[(i + HUES - 1) % HUES]
        val best = votes.indices.maxBy { score(it) }
        val left = (best + HUES - 1) % HUES
        val right = (best + 1) % HUES
        val weight = score(best)
        if (weight == 0L || (count[left] + count[best] + count[right]) * 25 < opaque) {
            return 0xff000000.toInt() or ((gray / opaque).toInt() * 0x010101)
        }
        fun channel(values: LongArray) = ((2 * values[best] + values[left] + values[right]) / weight).toInt()
        return 0xff000000.toInt() or (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }
}
