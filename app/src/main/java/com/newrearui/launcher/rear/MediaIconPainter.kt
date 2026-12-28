package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.withSave

/** Cover art in a fixed local square so moving or resizing the sleeve only changes the canvas transform. */
internal class MediaIconPainter {
    private val face = RectF(0f, 0f, SIZE, SIZE)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var cover: Bitmap? = null
    private var corner = 0f
    private var strength = 0f

    fun clear() {
        cover = null
        ink.shader = null
    }

    fun draw(
        canvas: Canvas, art: Bitmap, cx: Float, cy: Float, half: Float,
        radiusPercent: Float, fade: Float, edgeColor: Int, line: Float,
    ) {
        if (art.isRecycled || half <= 0f) return
        val radius = radiusPercent.coerceIn(0f, 50f) * SIZE / 100f
        val power = fade.coerceIn(0f, 1f)
        if (cover !== art || radius != corner || strength != power) {
            cover = art
            corner = radius
            strength = power
            ink.shader = coverShader(art)
        }
        val scale = 2f * half / SIZE
        canvas.withSave {
            translate(cx - half, cy - half)
            scale(scale, scale)
            drawRoundRect(face, corner, corner, ink)
            if (power == 0f && line > 0f) {
                edge.strokeWidth = line / scale
                edge.color = edgeColor
                drawRoundRect(face, corner, corner, edge)
            }
        }
    }

    private fun coverShader(art: Bitmap): Shader {
        val scale = SIZE / minOf(art.width, art.height)
        var shader: Shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate((SIZE - art.width * scale) / 2f, (SIZE - art.height * scale) / 2f)
            })
        }
        if (strength == 0f) return shader
        // Keep the focus on the visible diagonal even at a 50% radius. Only the
        // cover is masked, so the background, lyrics and controls are untouched.
        val inset = corner * .29289322f
        val reach = (SIZE * .49f - inset) * (.44f + .56f * strength)
        val alpha = (255f * strength).toInt()
        val colors = intArrayOf(alpha shl 24, ((alpha * .69f).toInt() shl 24),
            ((alpha * .17f).toInt() shl 24), Color.TRANSPARENT)
        val stops = floatArrayOf(0f, .34f, .72f, 1f)
        for (i in 0..3) {
            val x = if (i and 1 == 0) inset else SIZE - inset
            val y = if (i and 2 == 0) inset else SIZE - inset
            val mask = RadialGradient(x, y, reach, colors, stops, Shader.TileMode.CLAMP)
            shader = ComposeShader(shader, mask, PorterDuff.Mode.DST_OUT)
        }
        return shader
    }

    private companion object { const val SIZE = 256f }
}
