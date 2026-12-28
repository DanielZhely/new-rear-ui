package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import com.newrearui.launcher.Panel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A soft pool of light along the lower edge, leaning left as it rises. The full
 * shader and the small colour sample are made once per cover, outside the draw loop.
 */
internal class MediaBackdrop {
    private val paint = Paint(Paint.DITHER_FLAG)
    private val pauseFilters = arrayOfNulls<android.graphics.ColorMatrixColorFilter>(25)
    private val lightMatrix = Matrix()
    private val matrixValues = floatArrayOf(.59f * Panel.WIDTH, .32f * Panel.WIDTH, 0f,
        0f, .80f * Panel.HEIGHT, 0f, 0f, 0f, 1f)
    private var cover: Bitmap? = null
    private var generation = -1
    private var orbitMs = 0L
    private var lastFrameMs = 0L

    fun pause() {
        lastFrameMs = 0L
    }

    fun clear() {
        cover = null
        paint.shader = null
        generation = -1
        orbitMs = 0L
        pause()
    }

    fun draw(canvas: Canvas, art: Bitmap, fade: Float, motionFrameMs: Long = 0L, opacity: Float = 1f,
             pauseBlend: Float = 0f): Boolean {
        if (art.isRecycled || fade >= .999f) return false
        if (cover !== art || generation != art.generationId) {
            cover = art
            generation = art.generationId
            paint.shader = runCatching { gradient(sample(art)).also(::positionLight) }.getOrNull()
        }
        val shader = paint.shader ?: return false
        if (motionFrameMs > 0L && lastFrameMs > 0L) {
            // Like the timer, advance only through displayed frames. A gap while
            // the screen is off or paused must not jump the light ahead.
            val delta = (motionFrameMs - lastFrameMs).coerceIn(0L, 64L)
            if (delta > 0L) {
                orbitMs = (orbitMs + delta) % ORBIT_MS
                positionLight(shader)
            }
        }
        lastFrameMs = motionFrameMs
        val colorAlpha = (1f - fade) * opacity
        if (fade > 0f) {
            // Compose the black part of the dimmed glow without a full-screen layer.
            val blackAlpha = fade * opacity / (1f - colorAlpha)
            canvas.drawColor((blackAlpha * 255).roundToInt().coerceIn(0, 255) shl 24)
        }
        val pauseStep = (pauseBlend * 24f).roundToInt().coerceIn(0, 24)
        paint.colorFilter = if (pauseStep == 0) null else pauseFilters[pauseStep] ?: run {
            val p = pauseStep / 24f
            val brightness = 1f - .42f * p
            val matrix = android.graphics.ColorMatrix().apply {
                setSaturation(1f - .52f * p)
                postConcat(android.graphics.ColorMatrix().apply { setScale(brightness, brightness, brightness, 1f) })
            }
            android.graphics.ColorMatrixColorFilter(matrix).also { pauseFilters[pauseStep] = it }
        }
        paint.alpha = (colorAlpha * 255).roundToInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), paint)
        return true
    }

    private fun sample(art: Bitmap): Int {
        // Sample only the visible centre crop. The source might be a wide video
        // thumbnail, a 1px placeholder, or an immutable hardware bitmap.
        val software = if (art.config == Bitmap.Config.HARDWARE) art.copy(Bitmap.Config.ARGB_8888, false) else art
        val size = 40
        val small = createBitmap(size, size)
        try {
            val side = minOf(art.width, art.height)
            val x = (art.width - side) / 2
            val y = (art.height - side) / 2
            Canvas(small).drawBitmap(software, Rect(x, y, x + side, y + side), Rect(0, 0, size, size),
                Paint(Paint.FILTER_BITMAP_FLAG))
            val pixels = IntArray(size * size)
            small.getPixels(pixels, 0, size, 0, 0, size, size)
            return MediaArtworkColor.dominant(pixels)
        } finally {
            small.recycle()
            if (software !== art) software.recycle()
        }
    }

    private fun gradient(color: Int): Shader {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        val hue = hsv[0]
        val saturation = (hsv[1] * 1.30f).coerceIn(0f, 1f)
        fun stop(shift: Float, sat: Float, light: Float): Int {
            hsv[0] = (hue + shift + 360f) % 360f
            hsv[1] = saturation * sat
            hsv[2] = light
            val rgb = Color.HSVToColor(hsv)
            // Cap the brightness of yellow/green art to preserve white labels.
            val luma = (Color.red(rgb) * .213f + Color.green(rgb) * .715f + Color.blue(rgb) * .072f) / 255f
            if (luma > .62f) hsv[2] *= .62f / luma
            return Color.HSVToColor(hsv)
        }
        val colors = intArrayOf(
            stop(12f, .78f, .94f), stop(8f, .81f, .93f), stop(3f, .87f, .88f),
            stop(-2f, .91f, .71f), stop(-5f, .88f, .49f), stop(-4f, .81f, .26f), stop(-4f, .77f, .22f),
        )
        val stops = floatArrayOf(0f, .21f, .40f, .58f, .71f, .875f, 1f)
        return RadialGradient(0f, 0f, 1f, colors, stops, Shader.TileMode.CLAMP)
    }

    private fun positionLight(shader: Shader) {
        val phase = 2.0 * PI * orbitMs / ORBIT_MS
        matrixValues[Matrix.MTRANS_X] = (.51f + .27f * sin(phase).toFloat()) * Panel.WIDTH
        matrixValues[Matrix.MTRANS_Y] = (.73f + .26f * cos(phase).toFloat()) * Panel.HEIGHT
        lightMatrix.setValues(matrixValues)
        shader.setLocalMatrix(lightMatrix)
    }

    private companion object { const val ORBIT_MS = 11_000L }
}
