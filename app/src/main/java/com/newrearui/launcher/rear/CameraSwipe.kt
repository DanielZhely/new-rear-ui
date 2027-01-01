package com.newrearui.launcher.rear

import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.RoundedCorner
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import androidx.core.graphics.withTranslation
import androidx.core.graphics.createBitmap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Physical display pixels, just like MotionEvent and the rear camera window. */
internal object CameraMotion {
    const val SLOP_PX = 24f
    const val PREVIEW_SCALE = .9f
    const val STIFFNESS = 322.273f
    const val DAMPING = .94f
    /** Opening the camera settles faster than a cancel: the plate is already on its way. */
    const val OPEN_STIFFNESS = 1400f
    const val OPEN_DAMPING = .94f
    /** Start the camera this close to the end of the opening spring: the plate is at full size by the time it appears. */
    const val LAUNCH_LEAD_PX = 36f
    const val BLUR_DP = 24f

    fun inRegion(x: Float, y: Float, width: Int, height: Int, density: Float): Boolean {
        val inset = (30f * density).roundToInt()
        return x >= 0f && x < width * .5f && y >= inset && y < height - inset
    }

    fun commit(fraction: Float, vx: Float, vy: Float) =
        fraction > .5f || (vx > 1500f && vx > abs(vy))

    fun plateScale(visible: Float): Float {
        val t = ((visible - .67f) / .33f).coerceIn(0f, 1f)
        return PREVIEW_SCALE + (1f - PREVIEW_SCALE) * t * t * (3f - 2f * t)
    }

    fun blurMix(visible: Float) = visible.coerceIn(0f, 1f)

    fun travel(x: Float, start: Float, width: Int): Float =
        ((x - start) / width.coerceAtLeast(1)).coerceIn(0f, 1f)
}

/** The two noninteractive camera controls are painted locally. No camera access during the drag. */
internal class CameraPlate(private val density: Float, private val corner: Float) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val peaks = Path().apply {
        moveTo(-12.6f, 7.6f)
        lineTo(-7.9f, 3f)
        lineTo(-1.7f, 9.1f)
        moveTo(-5.7f, 13.1f)
        lineTo(7.3f, .1f)
        lineTo(13.9f, 7.3f)
    }

    fun draw(c: Canvas, width: Float, height: Float) {
        ink.color = Color.BLACK
        ink.style = Paint.Style.FILL
        c.drawRoundRect(0f, 0f, width, height, corner, corner, ink)
        ink.color = Color.WHITE
        // The album glyph and shutter both occupy 50 dp boxes against the right edge.
        c.withTranslation(width - 34.3f * density, 33.8f * density) {
            scale(this@CameraPlate.density, this@CameraPlate.density)
            drawCircle(5.54f, -6.77f, 1.85f, ink)
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = 1.42f
            drawCircle(0f, 0f, 15.29f, ink)
            drawPath(peaks, ink)
        }
        c.withTranslation(width - 34.61f * density, height - 33.81f * density) {
            scale(this@CameraPlate.density, this@CameraPlate.density)
            ink.strokeWidth = 2.7f
            drawCircle(0f, 0f, 22.45f, ink)
            ink.style = Paint.Style.FILL
            drawCircle(0f, 0f, 19.8f, ink)
        }
    }
}

/**
 * Draw above the home view so only the launcher blurs. Pending touches stay with the
 * normal tap and vertical gesture handlers until a horizontal pull takes ownership.
 */
internal class CameraSwipe(
    private val home: View,
    private val host: View,
    private val allowed: () -> Boolean,
    private val launch: () -> Unit,
) : Drawable() {
    private val slop = ViewConfiguration.get(home.context).scaledTouchSlop
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var origin = 0f
    private var owns = false
    private var dragging = false
    private var settling = false
    private var launching = false
    private var attached = false
    private var progress = 0f
    private var overHalf = false
    private var density = 1f
    private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var plate: CameraPlate? = null
    private var frameRequest = 0
    private var background: Bitmap? = null
    private var blurPicture: Bitmap? = null
    private val spring = PhysicsSpring(CameraMotion.STIFFNESS, CameraMotion.DAMPING)
    private val failSafe = Runnable { clear() }
    val pending get() = tracker != null

    fun touch(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (launching) {
            // A new finger on the panel means the camera is not covering it (the launch was
            // refused, or it closed before this gesture): drop the spent launch and let the
            // swipe start over instead of swallowing every touch until the fail-safe fires.
            if (action != MotionEvent.ACTION_DOWN) return true
            clear()
        }
        if (action == MotionEvent.ACTION_DOWN) {
            if (settling && opening) return true
            clear()
            density = home.resources.displayMetrics.density
            if (allowed() && CameraMotion.inRegion(event.x, event.y, home.width, home.height, density)) {
                downX = event.x
                downY = event.y
                downAt = event.eventTime
                tracker = VelocityTracker.obtain()
                tracker?.addMovement(event)
                readHome()
            }
            return false
        }
        val velocity = tracker ?: return settling || owns
        if (action == MotionEvent.ACTION_CANCEL || event.pointerCount > 1 || !allowed()) {
            val consumed = owns
            clear()
            owns = consumed && action != MotionEvent.ACTION_CANCEL
            return consumed
        }
        velocity.addMovement(event)
        val dx = event.x - downX
        val dy = abs(event.y - downY)
        var tookOnRelease = false
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            if (!owns) {
                if (maxOf(abs(dx), dy) < maxOf(slop.toFloat(), CameraMotion.SLOP_PX)) {
                    if (action == MotionEvent.ACTION_UP) clear()
                    return false
                }
                if (dx <= 0f || dy > dx) {
                    clear()
                    return false
                }
                owns = true
                tookOnRelease = action == MotionEvent.ACTION_UP
                val cancel = MotionEvent.obtain(event)
                try {
                    cancel.action = MotionEvent.ACTION_CANCEL
                    home.dispatchTouchEvent(cancel)
                } finally {
                    cancel.recycle()
                }
            }
            if (!dragging && dx >= CameraMotion.SLOP_PX && dx >= dy) {
                origin = downX + CameraMotion.SLOP_PX
                dragging = true
                attach()
            }
            if (dragging && action == MotionEvent.ACTION_MOVE) {
                show(CameraMotion.travel(event.x, origin, home.width))
                val past = progress > .5f
                if (past && !overHalf) home.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                overHalf = past
            }
        }
        if (action == MotionEvent.ACTION_UP) {
            val consumed = owns
            if (dragging) {
                velocity.computeCurrentVelocity(1000)
                show(CameraMotion.travel(event.x, origin, home.width))
                // Input can coalesce a quick flick into just Down and Up.
                val rate = 1000f / (event.eventTime - downAt).coerceAtLeast(8L)
                val vx = if (tookOnRelease) dx * rate else velocity.xVelocity
                val vy = if (tookOnRelease) dy * rate else velocity.yVelocity
                val commit = CameraMotion.commit(progress, vx, vy)
                val releaseSpeed = vx / home.width.coerceAtLeast(1)
                settle(commit, if (commit) releaseSpeed.coerceIn(0f, 4f) else releaseSpeed.coerceIn(-4f, 0f))
            }
            releaseTracker()
            owns = false
            return consumed
        }
        return owns
    }

    private fun attach() {
        val radius = home.rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 100
        plate = CameraPlate(density, radius.toFloat())
        setBounds(0, 0, home.width, home.height)
        host.overlay.add(this)
        attached = true
    }

    private fun settle(open: Boolean, velocity: Float) {
        dragging = false
        settling = true
        val now = SystemClock.uptimeMillis()
        spring.snap(progress, now)
        spring.stiffness = if (open) CameraMotion.OPEN_STIFFNESS else CameraMotion.STIFFNESS
        spring.dampingRatio = if (open) CameraMotion.OPEN_DAMPING else CameraMotion.DAMPING
        spring.retarget(if (open) 1f else 0f, now, addVelocity = velocity)
        opening = open
        home.postOnAnimation(frame)
    }

    private var opening = false
    private var launched = false
    private val frame = object : Runnable {
        override fun run() {
            if (!settling || !allowed() || !home.isAttachedToWindow) {
                clear()
                return
            }
            val target = if (opening) 1f else 0f
            val next = spring.step(SystemClock.uptimeMillis()).coerceIn(0f, 1f)
            if (opening && !launched && (target - next) * home.width <= CameraMotion.LAUNCH_LEAD_PX) {
                launchOnce()
            }
            if (abs(target - next) * home.width <= 1f) {
                settling = false
                if (!opening) {
                    clear()
                    return
                }
                show(1f)
                launching = true
                home.postOnAnimation(openCamera)
            } else {
                show(next)
                home.postOnAnimation(this)
            }
        }
    }

    private fun launchOnce() {
        if (launched) return
        launched = true
        home.postDelayed(failSafe, 2000L)
        launch()
    }

    private val openCamera = Runnable {
        if (launching && allowed() && home.isAttachedToWindow) {
            launchOnce()
        } else clear()
    }

    private fun show(value: Float) {
        progress = value
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        if (progress <= 0f) return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        blurPicture?.let { picture ->
            backdropPaint.alpha = (CameraMotion.blurMix(progress) * 255f).roundToInt()
            canvas.drawBitmap(picture, null, bounds, backdropPaint)
        }
        canvas.withTranslation((progress - 1f) * w, 0f) {
            val scale = CameraMotion.plateScale(progress)
            scale(scale, scale, w / 2f, h / 2f)
            plate?.draw(this, w, h)
        }
    }

    private fun releaseTracker() {
        tracker?.recycle()
        tracker = null
    }

    // Take the launcher alone before the plate slides over it. Only a reduced, shared
    // bitmap travels to the shell so the return gesture has a background during a drag.
    private fun readHome() {
        val window = (home.context as? android.app.Activity)?.window
        if (window == null || home.width == 0 || home.height == 0) return
        val request = ++frameRequest
        val capturedDensity = density
        val target = createBitmap((home.width / 3).coerceAtLeast(1), (home.height / 3).coerceAtLeast(1))
        runCatching {
            PixelCopy.request(window, target, { result ->
                try {
                    if (result == PixelCopy.SUCCESS) {
                        val sharp = target.asShared()
                        val soft = CameraBackdrop.blurred(target, capturedDensity)
                        home.post {
                            if (frameRequest == request) {
                                background = sharp
                                blurPicture = soft
                                invalidateSelf()
                            } else {
                                sharp.recycle()
                                soft.recycle()
                            }
                        }
                    }
                } catch (_: RuntimeException) {
                    // The gesture can finish over the regular wallpaper if this copy fails.
                } finally {
                    target.recycle()
                }
            }, copyHandler)
        }.onFailure { target.recycle() }
    }

    fun withBackground(done: (Bitmap?) -> Unit) {
        val bg = background
        background = null
        try {
            done(bg)
        } finally {
            bg?.recycle()
        }
    }

    fun pause() {
        // The panel is leaving the foreground (the camera came up over it, or the display
        // went away): the plate belongs to the panel window and must not linger on return.
        clear()
    }

    fun clear() {
        frameRequest++
        background?.recycle()
        background = null
        blurPicture?.recycle()
        blurPicture = null
        releaseTracker()
        home.removeCallbacks(frame)
        home.removeCallbacks(failSafe)
        home.removeCallbacks(openCamera)
        if (attached) {
            host.overlay.remove(this)
            plate = null
        }
        attached = false
        owns = false
        settling = false
        launching = false
        launched = false
        dragging = false
        overHalf = false
        progress = 0f
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Drawable opacity is no longer used")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        val copyHandler by lazy {
            val thread = HandlerThread("camera-home-copy").apply { start() }
            Handler(thread.looper)
        }
    }
}
