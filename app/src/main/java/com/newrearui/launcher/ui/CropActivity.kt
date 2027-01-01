package com.newrearui.launcher.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.text.TextPaint
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.io.File
import kotlin.math.abs

/**
 * A PIECE OF THE FRONT SCREEN, CHOSEN, AND SENT TO THE BACK (the owner, 2026-11-19): three
 * fingers up the front and the screen is taken as it stood (the shell: ThreeUp, RearUserService),
 * and shown here over itself with a frame to drag — by its middle to move it, by its corners and
 * sides to size it — and under the frame "Send to back" and a cross. Sent, the piece goes the way
 * anything shared goes (ShareActivity), its flight and all.
 *
 * The screenshot is this app's own file ([shot]), written by it as the shell hands it over; the
 * activity is opened by the shell, which may open one from anywhere, and holds nothing but that.
 */
class CropActivity : Activity() {
    private var pendingFrameCallback: Runnable? = null
    private var rootView: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        // Not over the lock screen: what was taken there is thrown away (the shell does not ask first, to be quick).
        if (getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) { runCatching { shot(this).delete() }; finish(); return }
        val file = shot(this)
        Thread {
            val bmp = runCatching { read(file) }.onFailure { Log.w(TAG, "crop: ${it.message}") }.getOrNull()
            runOnUiThread {
                if (activityDestroyed || isFinishing || isDestroyed) {
                    bmp?.takeIf { !it.isRecycled }?.recycle()
                    return@runOnUiThread
                }
                if (bmp == null) { Log.w(TAG, "crop: no screenshot to cut from"); finish(); return@runOnUiThread }
                val view = CropView(this, bmp)
                rootView = view
                loadedShot = bmp
                // The cross: everything goes the same nice way, the piece with it, and then this is over.
                view.onClose = { view.leave(keep = false); view.postDelayed({ done() }, CropView.LEAVE_MS) }
                view.onSend = { piece, where ->
                    view.leave(keep = true)
                    val pressed = android.os.SystemClock.uptimeMillis()
                    val cb = Runnable { done() }
                    pendingFrameCallback = cb
                    ShareFlyView.onFirstFrame = cb
                    view.postDelayed(cb, 3500L)
                    val sharedWithLoaded = piece === bmp
                    if (sharedWithLoaded) compressingShot = true
                    Thread {
                        val out = File(cacheDir, "front-piece.png")
                        val ok = try {
                            runCatching {
                                out.outputStream().use { piece.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            }.isSuccess
                        } finally {
                            if (sharedWithLoaded) {
                                compressingShot = false
                                if (activityDestroyed && !bmp.isRecycled) bmp.recycle()
                            } else if (!piece.isRecycled) {
                                piece.recycle()
                            }
                        }
                        val wait = CropView.LEAVE_MS - 60L - (android.os.SystemClock.uptimeMillis() - pressed)
                        if (wait > 0) Thread.sleep(wait)
                        runOnUiThread {
                            if (ok && !isFinishing && !isDestroyed) {
                                val started = runCatching {
                                    val contentUri = androidx.core.content.FileProvider.getUriForFile(
                                        this,
                                        "${packageName}.fileprovider",
                                        out,
                                    )
                                    startActivity(
                                        Intent(this, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("image/png")
                                            .putExtra(Intent.EXTRA_STREAM, contentUri)
                                            .putExtra(ShareActivity.EXTRA_FROM, floatArrayOf(where.left, where.top, where.right, where.bottom))
                                            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    )
                                }.isSuccess
                                if (!started) done()
                            } else if (!activityDestroyed && !isDestroyed) done()
                        }
                    }.start()
                }
                setContentView(view)
                window.insetsController?.hide(android.view.WindowInsets.Type.systemBars())
            }
        }.apply { isDaemon = true }.start()
    }

    override fun onDestroy() {
        activityDestroyed = true
        val cb = pendingFrameCallback
        if (cb != null) {
            if (ShareFlyView.onFirstFrame === cb) ShareFlyView.onFirstFrame = null
            rootView?.removeCallbacks(cb)
        }
        runCatching { shot(this).delete() }
        if (!compressingShot) loadedShot?.takeIf { !it.isRecycled }?.recycle()
        loadedShot = null
        rootView = null
        super.onDestroy()
    }

    private var loadedShot: Bitmap? = null
    @Volatile private var compressingShot = false
    @Volatile private var activityDestroyed = false

    private fun done() {
        if (isFinishing || isDestroyed || activityDestroyed) return
        runCatching { shot(this).delete() }
        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val TAG = "NewRearUiShare"
        /**
         * The screenshot as the shell made it: a PNG, or — quicker to make by most of a second —
         * the screen's pixels as they are, behind `screencap`'s head of width, height and kind
         * (and, on newer systems, a fourth figure): four plain bytes a pixel.
         */
        fun read(file: File): Bitmap? {
            java.io.RandomAccessFile(file, "r").use { r ->
                val head = ByteArray(12); r.readFully(head)
                if (head[0] == 0x89.toByte() && head[1] == 'P'.code.toByte()) return BitmapFactory.decodeFile(file.path)
                val h = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val w = h.getInt(0); val hh = h.getInt(4)
                if (w <= 0 || hh <= 0 || w > 8192 || hh > 8192 || h.getInt(8) != 1) return null
                val bytes = w.toLong() * hh * 4
                val skip = r.length() - bytes
                if (skip < 12) return null
                val map = r.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, skip, bytes)
                return Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(map) }
            }
        }

        /** Where the front's screenshot waits to be cut from. */
        fun shot(context: Context) = File(context.cacheDir, "front-shot")
    }
}

/**
 * The screenshot, drawn back from the screen's edges — to three quarters of its size, in the
 * middle, in a rim of the liquid metal — so that the frame can be taken right out to its sides
 * (the owner, 2026-11-19: full screen, the margins were hard to reach); dimmed outside the frame,
 * which is dragged and sized; and under it the two buttons.
 */
class CropView(context: Context, private val shot: Bitmap) : View(context) {
    /** The piece, and where it stood, in parts of the screen's width and height. */
    var onSend: ((Bitmap, RectF) -> Unit)? = null
    var onClose: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }
    /** Where the screenshot comes to rest, and where it is now on its way there. */
    private val backdropRect = RectF()
    private val rest = RectF()
    private val now = RectF()
    private val frame = RectF()
    private val send = RectF()
    private val close = RectF()
    private val path = Path()
    private val behind = android.graphics.RenderNode("crop-behind")
    private val src = android.graphics.Rect()
    private var grab = NONE
    private var lastX = 0f
    private var lastY = 0f
    private var downOn = NONE
    private var shownAt = 0L
    /** When "Send to back" was pressed (uptime); 0 while it is still being cut. */
    private var leaveAt = 0L
    private var keepPiece = true
    /** Everything goes; with [keep], all but the piece in the frame, which stays for the flight. */
    fun leave(keep: Boolean) { if (leaveAt == 0L) { keepPiece = keep; leaveAt = android.os.SystemClock.uptimeMillis(); invalidate() } }
    /** How far gone, 0 to 1, something that leaves between [a] and [b] ms after the pressing. */
    private fun gone(a: Float, b: Float): Float {
        if (leaveAt == 0L) return 0f
        val u = ((android.os.SystemClock.uptimeMillis() - leaveAt - a) / (b - a)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }
    private var metal: android.graphics.RuntimeShader? = null
    private var metalFailed = false
    private fun metalOf(): android.graphics.RuntimeShader? {
        if (metalFailed) return null
        metal?.let { return it }
        return try { android.graphics.RuntimeShader(ShareFlyView.METAL).also { metal = it } } catch (e: IllegalArgumentException) { metalFailed = true; null }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rest.set(w * (1f - SMALL) / 2f, h * (1f - SMALL) / 2f, w * (1f + SMALL) / 2f, h * (1f + SMALL) / 2f)
        // To begin with: all of it (the owner, 2026-11-19) — the sides are drawn in from there.
        frame.set(rest)
        // The buttons: under the screenshot, in the room it left.
        val bh = 52f * dp; val gap = 14f * dp
        text.textSize = 16f * dp
        val sw = text.measureText("Send to back") + 44f * dp
        val total = sw + gap + bh
        val top = rest.bottom + ((h - rest.bottom) - bh) / 2f
        val left = (w - total) / 2f
        send.set(left, top, left + sw, top + bh)
        close.set(send.right + gap, top, send.right + gap + bh, top + bh)
    }

    private fun rim(canvas: Canvas, b: RectF, radius: Float, rim: Float, lit: Float): Boolean {
        val m = metalOf() ?: return false
        m.setFloatUniform("size", b.width(), b.height())
        m.setFloatUniform("radius", radius)
        m.setFloatUniform("rim", rim)
        m.setFloatUniform("time", (android.os.SystemClock.uptimeMillis() % 600_000L) / 1000f)
        m.setFloatUniform("lit", lit)
        m.setFloatUniform("lensA", -1e5f, 0f)
        m.setFloatUniform("lensB", -1e5f, 0f)
        m.setFloatUniform("lensR", 1f)
        canvas.save()
        canvas.translate(b.left, b.top)
        paint.style = Paint.Style.FILL
        paint.shader = m
        canvas.drawRect(-rim, -rim, b.width() + rim, b.height() + rim, paint)
        paint.shader = null
        canvas.restore()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        // THE SCREEN IS TAKEN WITH A FLASH (the owner, 2026-11-19): white over all of it, gone in a
        // moment; under it the screenshot draws back from the edges and the frame comes in.
        if (shownAt == 0L) shownAt = android.os.SystemClock.uptimeMillis()
        val since = (android.os.SystemClock.uptimeMillis() - shownAt).toFloat()
        val come = (since / IN_MS).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
        now.set(rest.left * come, rest.top * come, w + (rest.right - w) * come, h + (rest.bottom - h) * come)
        val corner = 26f * dp * come
        // Leaving, in a chain: the cross, then "Send to back"; the frame; the rest of the
        // screenshot, which falls back and away; the blur, last.
        val crossGone = gone(0f, 170f); val sendGone = gone(90f, 280f)
        val frameGone = gone(0f, 200f); val cardGone = gone(110f, 430f); val blurGone = gone(180f, 480f)
        paint.shader = null; paint.style = Paint.Style.FILL
        // BEHIND IT, THE SCREEN ITSELF, A LITTLE BLURRED, and the blur coming on as it draws back
        // (the owner, 2026-11-19: not dimmed to black) — the screenshot again, full size, out of focus.
        val soft = come * (1f - blurGone)
        if (leaveAt == 0L || blurGone < 1f) {
            backdropRect.set(0f, 0f, w, h)
            paint.alpha = (255 * (1f - blurGone)).toInt()
            if (canvas.isHardwareAccelerated) {
                behind.setPosition(0, 0, width, height)
                val rc = behind.beginRecording(width, height)
                rc.drawBitmap(shot, null, backdropRect, paint)
                behind.endRecording()
                val radius = 22f * dp * soft
                behind.setRenderEffect(if (radius > 0.5f) android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP) else null)
                canvas.drawRenderNode(behind)
            } else canvas.drawBitmap(shot, null, backdropRect, paint)
            // Only enough shade for the screenshot to stand off it.
            paint.color = 0xFF000000.toInt()
            paint.alpha = (46 * soft).toInt()
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.alpha = 255
        }
        // The screenshot in its rim; leaving, it falls back — smaller, lower, fainter.
        if (cardGone < 1f) {
            val layer = if (cardGone > 0f) canvas.saveLayerAlpha(0f, 0f, w, h, (255 * (1f - cardGone)).toInt()) else canvas.save()
            if (cardGone > 0f) {
                val k = 1f - 0.12f * cardGone
                canvas.translate(0f, 46f * dp * cardGone)
                canvas.scale(k, k, now.centerX(), now.centerY())
            }
            path.rewind(); path.fillType = Path.FillType.WINDING
            path.addRoundRect(now, corner, corner, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(path)
            canvas.drawBitmap(shot, null, now, paint)
            // Dimmed outside the frame.
            if (come > 0f) {
                path.rewind(); path.fillType = Path.FillType.EVEN_ODD
                path.addRect(now, Path.Direction.CW)
                path.addRoundRect(frame, 14f * dp, 14f * dp, Path.Direction.CW)
                paint.color = 0xFF000000.toInt()
                paint.alpha = (165 * come).toInt()
                canvas.drawPath(path, paint)
                paint.alpha = 255
            }
            canvas.restore()
            // Its rim of liquid metal.
            if (come > 0.05f) rim(canvas, now, corner, 7f * dp, 0.35f)
            canvas.restoreToCount(layer)
        }
        // THE PIECE STAYS, as the rest goes: where it is, whole, for the flight to take from here.
        if (leaveAt != 0L && keepPiece) {
            val kx = shot.width / rest.width(); val ky = shot.height / rest.height()
            src.set(((frame.left - rest.left) * kx).toInt(), ((frame.top - rest.top) * ky).toInt(), ((frame.right - rest.left) * kx).toInt(), ((frame.bottom - rest.top) * ky).toInt())
            paint.alpha = 255
            canvas.drawBitmap(shot, src, frame, paint)
        }
        fun faded(alpha: Float, body: () -> Unit) {
            if (alpha <= 0.01f) return
            val layer = if (alpha < 0.99f) canvas.saveLayerAlpha(0f, 0f, w, h, (255 * alpha).toInt()) else canvas.save()
            body()
            canvas.restoreToCount(layer)
        }
        faded(come * (1f - frameGone)) { drawFrame(canvas) }
        faded(come * (1f - sendGone)) { canvas.translate(0f, 18f * dp * sendGone); drawSend(canvas) }
        faded(come * (1f - crossGone)) { canvas.translate(0f, 18f * dp * crossGone); drawCross(canvas) }
        val flash = 1f - (since / FLASH_MS).coerceIn(0f, 1f)
        if (flash > 0f) {
            paint.shader = null; paint.style = Paint.Style.FILL
            paint.color = 0xFFFFFFFF.toInt()
            paint.alpha = (215 * flash * flash).toInt()
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.alpha = 255
        }
        if (leaveAt == 0L || blurGone < 1f || cardGone < 1f) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawFrame(canvas: Canvas) {
        val r = 14f * dp
        // The frame: the app's accent, and a stout mark at each corner to take hold of.
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.color = ACCENT
        paint.strokeWidth = 2.5f * dp
        canvas.drawRoundRect(frame, r, r, paint)
        paint.color = 0xFFFFFFFF.toInt()
        paint.strokeWidth = 5f * dp
        paint.strokeCap = Paint.Cap.ROUND
        val arm = 22f * dp
        for ((cx, sx) in listOf(frame.left to 1f, frame.right to -1f)) for ((cy, sy) in listOf(frame.top to 1f, frame.bottom to -1f)) {
            path.rewind()
            path.fillType = Path.FillType.WINDING
            path.moveTo(cx, cy + sy * arm); path.lineTo(cx, cy + sy * r)
            path.quadTo(cx, cy, cx + sx * r, cy); path.lineTo(cx + sx * arm, cy)
            canvas.drawPath(path, paint)
        }
        paint.style = Paint.Style.FILL
    }

    /** "Send to back": the accent, in the metal's rim. */
    private fun drawSend(canvas: Canvas) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = ACCENT
        canvas.drawRoundRect(send, send.height() / 2f, send.height() / 2f, paint)
        text.color = 0xFFFFFFFF.toInt()
        canvas.drawText("Send to back", send.centerX(), send.centerY() - (text.ascent() + text.descent()) / 2f, text)
        rim(canvas, send, send.height() / 2f, 5f * dp, 0.35f)
    }

    /** The cross: dark glass, in the metal's rim. */
    private fun drawCross(canvas: Canvas) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0xE61C1C22.toInt()
        canvas.drawOval(close, paint)
        rim(canvas, close, close.height() / 2f, 5f * dp, 0.35f)
        paint.style = Paint.Style.STROKE
        paint.color = 0xFFFFFFFF.toInt()
        paint.strokeWidth = 2.5f * dp
        paint.strokeCap = Paint.Cap.ROUND
        val k = close.width() * 0.17f
        canvas.drawLine(close.centerX() - k, close.centerY() - k, close.centerX() + k, close.centerY() + k, paint)
        canvas.drawLine(close.centerX() + k, close.centerY() - k, close.centerX() - k, close.centerY() + k, paint)
        paint.style = Paint.Style.FILL
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (leaveAt != 0L) return true
        val reach = 30f * dp
        val min = 64f * dp
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = e.x; lastY = e.y
                downOn = when {
                    send.contains(e.x, e.y) -> SEND
                    close.contains(e.x, e.y) -> CLOSE
                    else -> NONE
                }
                grab = if (downOn != NONE) NONE else {
                    var g = NONE
                    val inX = e.x > frame.left - reach && e.x < frame.right + reach
                    val inY = e.y > frame.top - reach && e.y < frame.bottom + reach
                    if (inX && inY) {
                        if (abs(e.x - frame.left) < reach) g = g or LEFT
                        if (abs(e.x - frame.right) < reach) g = g or RIGHT
                        if (abs(e.y - frame.top) < reach) g = g or TOP
                        if (abs(e.y - frame.bottom) < reach) g = g or BOTTOM
                        if (g == NONE && frame.contains(e.x, e.y)) g = MOVE
                    }
                    g
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - lastX; val dy = e.y - lastY
                lastX = e.x; lastY = e.y
                // Out to the screenshot's own sides and no further.
                if (grab == MOVE) {
                    frame.offset(dx.coerceIn(rest.left - frame.left, rest.right - frame.right), dy.coerceIn(rest.top - frame.top, rest.bottom - frame.bottom))
                } else if (grab != NONE) {
                    if (grab and LEFT != 0) frame.left = (frame.left + dx).coerceIn(rest.left, frame.right - min)
                    if (grab and RIGHT != 0) frame.right = (frame.right + dx).coerceIn(frame.left + min, rest.right)
                    if (grab and TOP != 0) frame.top = (frame.top + dy).coerceIn(rest.top, frame.bottom - min)
                    if (grab and BOTTOM != 0) frame.bottom = (frame.bottom + dy).coerceIn(frame.top + min, rest.bottom)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (downOn == SEND && send.contains(e.x, e.y)) piece()?.let { onSend?.invoke(it, RectF(frame.left / width, frame.top / height, frame.right / width, frame.bottom / height)) }
                else if (downOn == CLOSE && close.contains(e.x, e.y)) onClose?.invoke()
                grab = NONE; downOn = NONE
            }
            MotionEvent.ACTION_CANCEL -> { grab = NONE; downOn = NONE }
        }
        return true
    }

    /** What is in the frame, out of the screenshot at its own size. */
    private fun piece(): Bitmap? {
        val kx = shot.width / rest.width(); val ky = shot.height / rest.height()
        val x = ((frame.left - rest.left) * kx).toInt().coerceIn(0, shot.width - 1)
        val y = ((frame.top - rest.top) * ky).toInt().coerceIn(0, shot.height - 1)
        val w = (frame.width() * kx).toInt().coerceIn(1, shot.width - x)
        val h = (frame.height() * ky).toInt().coerceIn(1, shot.height - y)
        return runCatching { Bitmap.createBitmap(shot, x, y, w, h) }.getOrNull()
    }

    companion object {
        /** How long the going takes, from the press to the last of the blur. */
        const val LEAVE_MS = 500L
        private const val NONE = 0
        private const val LEFT = 1
        private const val RIGHT = 2
        private const val TOP = 4
        private const val BOTTOM = 8
        private const val MOVE = 16
        private const val SEND = 32
        private const val CLOSE = 64
        private const val FLASH_MS = 320f
        private const val IN_MS = 380f
        /** How much of the screen the screenshot comes back to. */
        private const val SMALL = 0.75f
        private val ACCENT = com.newrearui.launcher.ui.glass.Ink.ACCENT
    }
}
