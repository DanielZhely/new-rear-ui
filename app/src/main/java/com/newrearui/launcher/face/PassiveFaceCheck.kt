package com.newrearui.launcher.face

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.nio.FloatBuffer
import kotlin.math.exp

/**
 * MiniFASNet's two crops include context around the face. The input is unaligned
 * BGR in 0..255, unlike the aligned RGB crop used for identity. Class 1 is live.
 */
internal class PassiveFaceCheck(private val app: Context) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val models = arrayOfNulls<OrtSession>(2)
    private val patch = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(patch)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = Rect(0, 0, SIDE, SIDE)
    private val pixels = IntArray(AREA)
    private val input = FloatArray(AREA * 3)

    fun score(frame: Bitmap, face: Rect): Float {
        val near = evaluate(frame, face, 0, 2.7f, "2.7_80x80_MiniFASNetV2.onnx")
        val far = evaluate(frame, face, 1, 4f, "4_0_0_80x80_MiniFASNetV1SE.onnx")
        return (near + far) * 0.5f
    }

    private fun evaluate(frame: Bitmap, face: Rect, index: Int, scale: Float, asset: String): Float {
        val model = models[index] ?: OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            env.createSession(app.assets.open(asset).use { it.readBytes() }, options)
        }.also { models[index] = it }
        val factor = minOf(scale, (frame.width - 1f) / face.width(), (frame.height - 1f) / face.height())
        val width = (face.width() * factor).toInt() + 1
        val height = (face.height() * factor).toInt() + 1
        val left = (face.centerX() - width / 2).coerceIn(0, frame.width - width)
        val top = (face.centerY() - height / 2).coerceIn(0, frame.height - height)
        src.set(left, top, left + width, top + height)
        canvas.drawBitmap(frame, src, dst, paint)
        patch.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
        for (i in pixels.indices) {
            val color = pixels[i]
            input[i] = (color and 255).toFloat()
            input[i + AREA] = (color shr 8 and 255).toFloat()
            input[i + 2 * AREA] = (color shr 16 and 255).toFloat()
        }
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(input), SHAPE).use { tensor ->
            model.run(mapOf("input" to tensor)).use { result ->
                val logits = (result[0].value as Array<*>).single() as FloatArray
                require(logits.size == 3 && logits.all { it.isFinite() })
                1f / (1f + exp(logits[0] - logits[1]) + exp(logits[2] - logits[1]))
            }
        }
    }

    override fun close() {
        pixels.fill(0)
        input.fill(0f)
        patch.eraseColor(0)
        patch.recycle()
        models.forEach { it?.close() }
    }

    private companion object {
        const val SIDE = 80
        const val AREA = SIDE * SIDE
        val SHAPE = longArrayOf(1, 3, 80, 80)
    }
}
