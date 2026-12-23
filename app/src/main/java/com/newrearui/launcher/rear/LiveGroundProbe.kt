package com.newrearui.launcher.rear

import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log

/**
 * HOW LIGHT THE LIVE PANEL'S GROUND REALLY IS, READ OFF A DRAWING OF IT (the owner, 2026-11-16:
 * "just repair the luminance but keep that look").
 *
 * The ground is a shader (LiveGround), and what is written on it is white or black by how light
 * the ground is under it. That was reckoned on the side, in LiveGround.lightAt, by the shader's
 * own arithmetic done again in Kotlin — and the two do not agree: the shader's shapes come of how
 * the graphics chip rounds its numbers, which nothing outside it can foretell. Where they
 * disagreed the words were dark on dark, or light on light.
 *
 * So the shader itself is drawn a second time, small ([W] by [H]: an eighth of the panel each
 * way), into a buffer that can be read, a few times a second, and the ink asks that. The same
 * program on the same chip with the same numbers: the same shapes. The ground moves slowly, so a
 * reading a tenth of a second old is the ground as it is.
 *
 * Any failure switches it off and the old reckoning stands in ([lightAt] null).
 */
class LiveGroundProbe(private val width: Float, private val height: Float) {
    private var reader: ImageReader? = null
    private var renderer: HardwareRenderer? = null
    private val node = RenderNode("live-ground-probe")
    private var thread: HandlerThread? = null
    private var failed = false
    private var askedAt = 0L
    /** The last reading: [W] by [H] lights, 0 to 1, row by row; null before the first. */
    @Volatile private var grid: FloatArray? = null

    /** Draw the ground as [paint] has it now into the buffer, if the last reading is [EVERY_MS] old. On the view's thread. */
    fun ask(paint: Paint, nowMs: Long) {
        if (failed || nowMs - askedAt < EVERY_MS) return
        askedAt = nowMs
        runCatching {
            val r = renderer ?: start()
            node.setPosition(0, 0, W, H)
            val c = node.beginRecording(W, H)
            try {
                // The shader works in the panel's own units: the panel, drawn an eighth the size.
                c.scale(W / width, H / height)
                c.drawRect(0f, 0f, width, height, paint)
            } finally { node.endRecording() }
            r.createRenderRequest().syncAndDraw()
        }.onFailure {
            Log.w("NewRearUiRear", "live ground probe: off (${it.message}) — the ink goes by reckoning")
            failed = true
            close()
        }
    }

    private fun start(): HardwareRenderer {
        val t = HandlerThread("live-ground-probe").apply { start() }
        thread = t
        val rd = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2)
        rd.setOnImageAvailableListener({ src ->
            runCatching {
                val image = src.acquireLatestImage() ?: return@runCatching
                try {
                    val plane = image.planes[0]
                    val buf = plane.buffer
                    val row = plane.rowStride; val px = plane.pixelStride
                    val out = FloatArray(W * H)
                    for (y in 0 until H) for (x in 0 until W) {
                        val i = y * row + x * px
                        val r = buf.get(i).toInt() and 0xFF; val g = buf.get(i + 1).toInt() and 0xFF; val b = buf.get(i + 2).toInt() and 0xFF
                        out[y * W + x] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                    }
                    grid = out
                } finally { image.close() }
            }
        }, Handler(t.looper))
        reader = rd
        return HardwareRenderer().apply {
            setSurface(rd.surface)
            setContentRoot(node)
            renderer = this
        }
    }

    /**
     * How light the ground is at [x], [y] of the panel, 0 to 1: the mean of the reading round that
     * spot (the grain is in it, and one cell of it says little). Null with no reading to go by.
     */
    fun lightAt(x: Float, y: Float): Float? {
        val g = grid ?: return null
        val cx = (x / width * W).toInt(); val cy = (y / height * H).toInt()
        var sum = 0f; var n = 0
        for (dy in -1..1) for (dx in -1..1) {
            val gx = cx + dx; val gy = cy + dy
            if (gx in 0 until W && gy in 0 until H) { sum += g[gy * W + gx]; n++ }
        }
        return if (n == 0) null else sum / n
    }

    fun close() {
        runCatching { renderer?.destroy() }; renderer = null
        runCatching { reader?.close() }; reader = null
        runCatching { thread?.quitSafely() }; thread = null
        grid = null
    }

    private companion object {
        const val W = 113
        const val H = 72
        const val EVERY_MS = 90L
    }
}
