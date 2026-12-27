package com.newrearui.launcher.rear

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import kotlin.math.cos

/** Reused by the sheet render thread. Only the scan and the checkmark need continuous frames. */
internal class FaceScanPainter {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        setShadowLayer(5f, 0f, 1.5f, 0x55000000)
    }
    private val beam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var beamColor = 0
    private val corner = Path().apply {
        moveTo(-85f, -44f)
        lineTo(-85f, -56f)
        quadTo(-85f, -85f, -56f, -85f)
        lineTo(-44f, -85f)
    }
    private val features = Path().apply {
        moveTo(-39f, -30f)
        lineTo(-39f, -15f)
        moveTo(39f, -30f)
        lineTo(39f, -15f)
        moveTo(3f, -23f)
        lineTo(3f, 0f)
        quadTo(3f, 10f, -8f, 10f)
        moveTo(-31f, 34f)
        quadTo(0f, 60f, 31f, 34f)
    }

    fun draw(canvas: Canvas, cx: Float, cy: Float, aspect: Float, ink: Int, accent: Int, unlock: Float) {
        val saved = canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(aspect, 1f)
        val success = unlock >= 0f
        val t = (unlock / 0.48f).coerceIn(0f, 1f)
        val fade = if (success) ((1f - unlock) / 0.27f).coerceIn(0f, 1f) else 1f
        val phase = (SystemClock.uptimeMillis() % 1_760L) * (2.0 * Math.PI / 1_760.0)
        val sweep = -cos(phase).toFloat()
        val scale = if (success) 1f - 0.09f * t else 1f + 0.024f * (1f - sweep * sweep)
        canvas.scale(scale, scale)
        stroke.color = ink
        stroke.alpha = (255 * fade).toInt()
        stroke.strokeWidth = 9f
        repeat(4) {
            canvas.drawPath(corner, stroke)
            canvas.rotate(90f)
        }
        if (success) {
            stroke.color = accent
            stroke.alpha = (255 * fade).toInt()
            stroke.strokeWidth = 12f
            val first = (t / 0.36f).coerceAtMost(1f)
            canvas.drawLine(-43f, 0f, -43f + 30f * first, 30f * first, stroke)
            if (t > 0.36f) {
                val second = (t - 0.36f) / 0.64f
                canvas.drawLine(-13f, 30f, -13f + 59f * second, 30f - 62f * second, stroke)
            }
        } else {
            stroke.strokeWidth = 8f
            canvas.drawPath(features, stroke)
            if (accent != beamColor || beam.shader == null) {
                beamColor = accent
                val clear = accent and 0x00FFFFFF
                beam.shader = LinearGradient(-114f, 0f, 114f, 0f,
                    intArrayOf(clear, accent, accent, clear), floatArrayOf(0f, 0.19f, 0.81f, 1f), Shader.TileMode.CLAMP)
            }
            val y = 81f * sweep
            // Layer the glow with the same gradient, avoiding a live blur filter on the sheet.
            beam.strokeWidth = 23f
            beam.alpha = 24
            canvas.drawLine(-114f, y, 114f, y, beam)
            beam.strokeWidth = 11f
            beam.alpha = 52
            canvas.drawLine(-114f, y, 114f, y, beam)
            beam.strokeWidth = 4f
            beam.alpha = 240
            canvas.drawLine(-114f, y, 114f, y, beam)
        }
        canvas.restoreToCount(saved)
    }

    /** A telephone pad with the zero below the 3 × 3, independent of the selected font. */
    fun keypad(canvas: Canvas, cx: Float, cy: Float, aspect: Float, ink: Int) {
        val saved = canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(aspect, 1f)
        stroke.color = ink
        stroke.style = Paint.Style.FILL
        for (row in 0..2) for (col in -1..1) {
            canvas.drawCircle(col * 16f, (row - 1.5f) * 14f, 4.7f, stroke)
        }
        canvas.drawCircle(0f, 21f, 4.7f, stroke)
        stroke.style = Paint.Style.STROKE
        canvas.restoreToCount(saved)
    }
}
