package com.newrearui.launcher.rear

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import kotlin.math.roundToInt

/** Blur the reduced camera backdrop once, then blend it over the sharp frame during the swipe. */
internal object CameraBackdrop {
    fun blurred(frame: Bitmap, density: Float): Bitmap {
        val width = frame.width
        val height = frame.height
        val input = IntArray(width * height)
        val scratch = IntArray(input.size)
        frame.getPixels(input, 0, width, 0, 0, width, height)
        // The launcher snapshot is one third the display's size in each direction.
        val radius = (CameraMotion.BLUR_DP * density / 4f).roundToInt().coerceIn(2, 32)
        repeat(2) {
            pass(input, scratch, width, height, radius)
            pass(scratch, input, height, width, radius, transposed = true)
        }
        return createBitmap(width, height).apply { setPixels(input, 0, width, 0, 0, width, height) }
    }

    private fun pass(
        input: IntArray, output: IntArray, length: Int, lines: Int, radius: Int, transposed: Boolean = false,
    ) {
        val step = if (transposed) lines else 1
        val count = 2 * radius + 1
        for (line in 0 until lines) {
            val base = if (transposed) line else line * length
            fun sample(index: Int) = input[base + index.coerceIn(0, length - 1) * step]
            var red = 0
            var green = 0
            var blue = 0
            for (index in -radius..radius) {
                val color = sample(index)
                red += (color ushr 16) and 255
                green += (color ushr 8) and 255
                blue += color and 255
            }
            for (index in 0 until length) {
                output[base + index * step] = (255 shl 24) or ((red / count) shl 16) or
                    ((green / count) shl 8) or (blue / count)
                val entering = sample(index + radius + 1)
                val leaving = sample(index - radius)
                red += ((entering ushr 16) and 255) - ((leaving ushr 16) and 255)
                green += ((entering ushr 8) and 255) - ((leaving ushr 8) and 255)
                blue += (entering and 255) - (leaving and 255)
            }
        }
    }
}
