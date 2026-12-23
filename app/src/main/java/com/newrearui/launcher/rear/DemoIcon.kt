package com.newrearui.launcher.rear

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * An app icon for a made-up live activity in the settings' preview (RearDialView.demoLive): a
 * rounded tile in the card's colour with a plain white mark — a car, a timer, an arrow into a
 * tray. Drawn, not a picture: no app's own icon is borrowed for an app that is not there.
 */
class DemoIcon(private val colour: Int, private val kind: Kind) : Drawable() {
    enum class Kind { RIDE, TIMER, DOWNLOAD }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val path = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()).toFloat()
        if (s <= 0f) return
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        paint.alpha = 255
        paint.style = Paint.Style.FILL
        paint.color = colour or (0xFF shl 24)
        box.set(0f, 0f, s, s)
        canvas.drawRoundRect(box, s * 0.24f, s * 0.24f, paint)
        paint.color = 0xFFFFFFFF.toInt()
        // The marks are laid out on a 100 by 100 tile.
        canvas.scale(s / 100f, s / 100f)
        when (kind) {
            Kind.RIDE -> {
                // A car from the side: the cabin, the body, two wheels cut into it.
                path.rewind()
                path.moveTo(30f, 46f); path.lineTo(38f, 30f); path.lineTo(64f, 30f); path.lineTo(74f, 46f); path.close()
                canvas.drawPath(path, paint)
                box.set(16f, 44f, 86f, 66f)
                canvas.drawRoundRect(box, 9f, 9f, paint)
                paint.color = colour or (0xFF shl 24)
                canvas.drawCircle(34f, 66f, 10f, paint)
                canvas.drawCircle(68f, 66f, 10f, paint)
                paint.color = 0xFFFFFFFF.toInt()
                canvas.drawCircle(34f, 66f, 6.5f, paint)
                canvas.drawCircle(68f, 66f, 6.5f, paint)
            }
            Kind.TIMER -> {
                // A stopwatch: the ring, its button, one hand.
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 8f
                paint.strokeCap = Paint.Cap.ROUND
                canvas.drawCircle(50f, 56f, 25f, paint)
                canvas.drawLine(50f, 56f, 50f, 41f, paint)
                canvas.drawLine(50f, 56f, 61f, 62f, paint)
                canvas.drawLine(42f, 19f, 58f, 19f, paint)
                canvas.drawLine(50f, 19f, 50f, 29f, paint)
            }
            Kind.DOWNLOAD -> {
                // An arrow down into a tray.
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 8f
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                canvas.drawLine(50f, 22f, 50f, 58f, paint)
                path.rewind()
                path.moveTo(34f, 44f); path.lineTo(50f, 60f); path.lineTo(66f, 44f)
                canvas.drawPath(path, paint)
                path.rewind()
                path.moveTo(26f, 64f); path.lineTo(26f, 76f); path.lineTo(74f, 76f); path.lineTo(74f, 64f)
                canvas.drawPath(path, paint)
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth(): Int = 96
    override fun getIntrinsicHeight(): Int = 96
}
