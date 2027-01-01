package com.newrearui.launcher.face

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceLandmark
import java.nio.FloatBuffer
import kotlin.math.sqrt

internal fun similarity(a: FloatArray, b: FloatArray): Float {
    var dot = 0f
    for (i in a.indices) dot += a[i] * b[i]
    return dot
}

internal fun FloatArray.normalized(): FloatArray {
    val norm = sqrt(similarity(this, this))
    require(norm.isFinite() && norm > 0.0001f)
    for (i in indices) this[i] /= norm
    return this
}

/** SFace takes 112 × 112 RGB planes in [0,255]. The model does its own normalization. */
internal class FaceEngine(context: Context) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    val passive: PassiveFaceCheck
    private val crop: Bitmap

    init {
        var createdSession: OrtSession? = null
        var createdPassive: PassiveFaceCheck? = null
        var createdCrop: Bitmap? = null
        try {
            createdSession = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                options.setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
                val model = context.assets.open("face_recognition_sface_2021dec_int8.onnx").use { it.readBytes() }
                env.createSession(model, options)
            }
            createdPassive = PassiveFaceCheck(context)
            createdCrop = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        } catch (e: Throwable) {
            runCatching { createdSession?.close() }
            runCatching { createdPassive?.close() }
            runCatching { createdCrop?.recycle() }
            throw e
        }
        session = createdSession!!
        passive = createdPassive!!
        crop = createdCrop!!
    }

    private val canvas = Canvas(crop)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixels = IntArray(AREA)
    private val rgb = FloatArray(AREA * 3)

    fun vector(frame: Bitmap, face: Face): FloatArray? {
        val transform = alignment(face) ?: return null
        crop.eraseColor(0)
        canvas.drawBitmap(frame, transform, paint)
        crop.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
        for (i in pixels.indices) {
            val color = pixels[i]
            rgb[i] = (color shr 16 and 255).toFloat()
            rgb[i + AREA] = (color shr 8 and 255).toFloat()
            rgb[i + 2 * AREA] = (color and 255).toFloat()
        }
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(rgb), SHAPE).use { input ->
            session.run(mapOf("data" to input)).use { output ->
                val feature = (output[0].value as Array<*>).single() as FloatArray
                require(feature.size == DIMENSIONS)
                feature.normalized()
            }
        }
    }

    // Fit a rotation, uniform scale and translation to all five reference landmarks.
    // Both lenses deliver unmirrored analysis frames, even when the preview is mirrored.
    private fun alignment(face: Face): Matrix? {
        val points = ArrayList<PointF>(5)
        for (type in LANDMARKS) points.add(face.getLandmark(type)?.position ?: return null)
        if (points[0].x > points[1].x) java.util.Collections.swap(points, 0, 1)
        if (points[3].x > points[4].x) java.util.Collections.swap(points, 3, 4)
        if (points[1].x - points[0].x < 32f) return null
        val x = points.sumOf { it.x.toDouble() }.toFloat() / 5
        val y = points.sumOf { it.y.toDouble() }.toFloat() / 5
        var dot = 0f
        var cross = 0f
        var energy = 0f
        for (i in points.indices) {
            val dx = points[i].x - x
            val dy = points[i].y - y
            val u = TARGET[i * 2] - CX
            val v = TARGET[i * 2 + 1] - CY
            dot += dx * u + dy * v
            cross += dx * v - dy * u
            energy += dx * dx + dy * dy
        }
        val a = dot / energy
        val b = cross / energy
        if (!a.isFinite() || !b.isFinite() || a <= 0f) return null
        return Matrix().apply {
            setValues(floatArrayOf(a, -b, CX - a * x + b * y, b, a, CY - b * x - a * y, 0f, 0f, 1f))
        }
    }

    override fun close() {
        passive.close()
        pixels.fill(0)
        rgb.fill(0f)
        crop.eraseColor(0)
        crop.recycle()
        session.close()
    }

    companion object {
        const val DIMENSIONS = 128
        private const val SIDE = 112
        private const val AREA = SIDE * SIDE
        private val SHAPE = longArrayOf(1, 3, 112, 112)
        private val LANDMARKS = intArrayOf(
            FaceLandmark.LEFT_EYE, FaceLandmark.RIGHT_EYE, FaceLandmark.NOSE_BASE,
            FaceLandmark.MOUTH_LEFT, FaceLandmark.MOUTH_RIGHT,
        )
        // OpenCV FaceRecognizerSF::alignCrop reference geometry.
        private val TARGET = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f,
            41.5493f, 92.3655f, 70.7299f, 92.2041f)
        private const val CX = 56.02616f
        private const val CY = 71.90078f
    }
}
