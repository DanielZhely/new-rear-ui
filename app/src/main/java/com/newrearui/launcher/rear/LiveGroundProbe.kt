package com.newrearui.launcher.rear

import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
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
 * All of it — the recording, the hardware draw, and the readback — happens on the probe's own
 * HandlerThread. The caller only hands over the ground's parameters (a snapshot, not the shared
 * UI paint or shader) and reads [lightAt] on its own thread.
 *
 * Any failure switches it off and the old reckoning stands in ([lightAt] null).
 */
class LiveGroundProbe(private val width: Float, private val height: Float) {
    private class Session(val thread: HandlerThread, val handler: Handler) {
        @Volatile var closed = false
        var draining = false
        var pending = false
        var color = 0
        var seconds = 0f
        var seed = 0f
        var renderer: HardwareRenderer? = null
        var reader: ImageReader? = null
        var node: RenderNode? = null
        var shader: RuntimeShader? = null
        var paint: Paint? = null
    }

    private val lock = Any()
    private var session: Session? = null
    private var failed = false
    private var askedAt = 0L
    /** The last reading: [W] by [H] lights, 0 to 1, row by row; null before the first. */
    @Volatile private var grid: FloatArray? = null

    /**
     * Draw the ground as [color] at [seconds] with [seed] into the buffer, if the last reading is
     * [EVERY_MS] old. Safe to call from the view's thread: the draw happens on the probe thread.
     */
    fun ask(color: Int, seconds: Float, seed: Float, nowMs: Long) {
        synchronized(lock) {
            if (failed) return
            if (nowMs - askedAt < EVERY_MS) return
            askedAt = nowMs
            val s = session ?: startSessionLocked()
            s.color = color
            s.seconds = seconds
            s.seed = seed
            s.pending = true
            if (s.draining) return
            s.draining = true
            if (!s.handler.post { drain(s) }) {
                s.draining = false
                s.pending = false
            }
        }
    }

    private fun startSessionLocked(): Session {
        val t = HandlerThread("live-ground-probe").apply { start() }
        val s = Session(t, Handler(t.looper))
        session = s
        return s
    }

    private fun drain(s: Session) {
        var color = 0
        var seconds = 0f
        var seed = 0f
        synchronized(lock) {
            if (s.closed || failed || !s.pending) {
                s.draining = false
                return
            }
            color = s.color
            seconds = s.seconds
            seed = s.seed
            s.pending = false
        }
        val result = runCatching { draw(s, color, seconds, seed) }
        if (result.isFailure) {
            onFailed(s, result.exceptionOrNull())
            synchronized(lock) { s.draining = false }
            return
        }
        synchronized(lock) {
            if (s.closed || failed || !s.pending) {
                s.draining = false
                return
            }
        }
        // Yield to the looper between draws so the image-available callback can read and close
        // the frame just queued before another frame is drawn into the reader.
        if (!s.handler.post { drain(s) }) {
            synchronized(lock) { s.draining = false }
        }
    }

    private fun draw(s: Session, color: Int, seconds: Float, seed: Float) {
        val r = s.renderer ?: start(s)
        val n = s.node ?: throw IllegalStateException("live ground probe: no node")
        val sh = s.shader ?: throw IllegalStateException("live ground probe: no shader")
        val p = s.paint ?: throw IllegalStateException("live ground probe: no paint")
        LiveGround.lookSmooth(sh, width, height, color, seconds, seed)
        n.setPosition(0, 0, W, H)
        val c = n.beginRecording(W, H)
        try {
            // The shader works in the panel's own units: the panel, drawn an eighth the size.
            c.scale(W / width, H / height)
            c.drawRect(0f, 0f, width, height, p)
        } finally { n.endRecording() }
        r.createRenderRequest().syncAndDraw()
    }

    private fun start(s: Session): HardwareRenderer {
        var rd: ImageReader? = null
        var n: RenderNode? = null
        var r: HardwareRenderer? = null
        try {
            val sh = LiveGround.newSmoothShader()
                ?: throw IllegalStateException("smooth ground shader unavailable")
            val p = Paint().apply { shader = sh }
            val reader = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2).also { rd = it }
            reader.setOnImageAvailableListener({ src -> read(s, src) }, s.handler)
            val node = RenderNode("live-ground-probe").also { n = it }
            node.setPosition(0, 0, W, H)
            val renderer = HardwareRenderer().also { r = it }
            renderer.setSurface(reader.surface)
            renderer.setContentRoot(node)
            s.reader = reader
            s.node = node
            s.shader = sh
            s.paint = p
            s.renderer = renderer
            return renderer
        } catch (e: Throwable) {
            runCatching { r?.destroy() }
            runCatching { rd?.close() }
            runCatching { n?.discardDisplayList() }
            throw e
        }
    }

    private fun read(s: Session, src: ImageReader) {
        if (s.closed) return
        runCatching {
            val image = src.acquireLatestImage() ?: return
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
                synchronized(lock) { if (!s.closed) grid = out }
            } finally { image.close() }
        }
    }

    private fun onFailed(s: Session, error: Throwable?) {
        Log.w("NewRearUiRear", "live ground probe: off (${error?.message}) — the ink goes by reckoning")
        synchronized(lock) {
            if (s.closed) return
            failed = true
            if (session === s) session = null
            s.closed = true
            s.pending = false
            grid = null
        }
        cleanup(s)
        runCatching { s.thread.quitSafely() }
    }

    private fun cleanup(s: Session) {
        runCatching { s.renderer?.destroy() }; s.renderer = null
        runCatching { s.reader?.close() }; s.reader = null
        runCatching { s.node?.discardDisplayList() }; s.node = null
        s.shader = null
        s.paint = null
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
        val s = synchronized(lock) {
            val old = session
            session = null
            if (old != null) {
                old.closed = true
                old.pending = false
            }
            grid = null
            old
        } ?: return
        if (Looper.myLooper() === s.handler.looper) {
            cleanup(s)
        } else if (!s.handler.post { cleanup(s) }) {
            cleanup(s)
        }
        runCatching { s.thread.quitSafely() }
    }

    private companion object {
        const val W = 113
        const val H = 72
        const val EVERY_MS = 90L
    }
}
