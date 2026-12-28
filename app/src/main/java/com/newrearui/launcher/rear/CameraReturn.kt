package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceControl
import androidx.core.graphics.createBitmap
import kotlin.math.abs

/**
 * The native Camera window stays put until a drag commits. Show its last frame over
 * a reduced launcher snapshot, then hand back to whichever window wins the gesture.
 * No preview is saved to disk. A secure window gets the same plate as the launch.
 */
internal class CameraReturn private constructor(
    private val cover: GuestCover,
    private val stack: Int,
    private val rear: RearGeometry,
) : AutoCloseable {
    private var home: SurfaceControl? = null
    private var shade: SurfaceControl? = null
    private var progress = -1f

    private fun layer(name: String, z: Int, draw: (Canvas) -> Unit): SurfaceControl {
        val layer = ShellLayer.create(
            name, stack, z, rear.widthPx, rear.heightPx, trusted = true, visible = false,
        )
        try {
            val surface = Surface(layer)
            try {
                val canvas = surface.lockCanvas(null)
                try { draw(canvas) } finally { surface.unlockCanvasAndPost(canvas) }
            } finally {
                surface.release()
            }
            return layer
        } catch (error: Throwable) {
            ShellLayer.remove(layer)
            throw error
        }
    }

    private fun prepare(background: Bitmap?) {
        home = layer("camera-return-home", ShellLayer.Z_COVER - 2) { c ->
            c.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
            if (background != null && !background.isRecycled) {
                c.drawBitmap(background, null, Rect(0, 0, c.width, c.height), Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
        if (background != null && !background.isRecycled) {
            val blurred = CameraBackdrop.blurred(background, rear.dpi / 160f)
            try {
                shade = layer("camera-return-blur", ShellLayer.Z_COVER - 1) { c ->
                    c.drawBitmap(blurred, null, Rect(0, 0, c.width, c.height), Paint(Paint.FILTER_BITMAP_FLAG))
                }
            } finally { blurred.recycle() }
        }
    }

    fun place(fraction: Float, vsyncId: Long = 0L) {
        if (progress == fraction) return
        val scale = CameraMotion.plateScale(1f - fraction)
        SurfaceControl.Transaction().use { tx ->
            if (vsyncId > 0) tx.setFrameTimeline(vsyncId)
            tx.setScale(cover.layer, scale, scale)
            tx.setPosition(cover.layer, rear.widthPx * ((1f - scale) / 2f - fraction), rear.heightPx * (1f - scale) / 2f)
            if (progress < 0f) {
                ShellOverlay.roundCorners(tx, cover.layer, rear.cornerPx.toFloat())
                tx.setVisibility(cover.layer, true)
                tx.setFrameRate(cover.layer, 60f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ALWAYS)
                home?.let { tx.setVisibility(it, true) }
                shade?.let { tx.setVisibility(it, true) }
            }
            shade?.let { tx.setAlpha(it, CameraMotion.blurMix(1f - fraction)) }
            tx.apply()
        }
        progress = fraction
    }

    /** Continue the spring in the same vsync loop that was tracking the finger. */
    fun animateReturn(
        drag: CameraEdgeDrag?, valid: () -> Boolean, stillTracking: () -> Boolean, commit: () -> Unit,
    ): Boolean {
        val deadline = SystemClock.uptimeMillis() + 12_000L
        val spring = PhysicsSpring(CameraMotion.STIFFNESS, CameraMotion.DAMPING)
        var start = 0L
        var committed = false
        var backSent = false
        CameraFrameClock.animate { now, vsync ->
            if (!valid() || (!committed && !stillTracking())) return@animate false
            if (start == 0L) {
                if (drag != null && !drag.released && now < deadline) {
                    place(drag.travel, vsync)
                    return@animate true
                }
                committed = drag == null || (drag.released && drag.close)
                if (!committed && progress < 0f) return@animate false
                val from = if (progress < 0f) 0f else drag?.travel ?: progress
                start = (drag?.releasedAtMs ?: now).coerceIn(now - 12L, now)
                spring.snap(from, start)
                spring.retarget(if (committed) 1f else 0f, start, addVelocity = drag?.releaseVelocity ?: 0f)
            }
            val next = spring.step(now.coerceAtLeast(start)).coerceIn(0f, 1f)
            val done = abs(spring.target - next) * rear.widthPx <= 1f || now - start > 550L
            place(if (done) spring.target else next, vsync)
            if (!backSent && committed) {
                backSent = true
                commit()
            }
            !done
        }
        return committed
    }

    override fun close() {
        ShellLayer.remove(shade)
        ShellLayer.remove(home)
        cover.remove()
    }

    /** The clock or wallpaper may have changed since Camera opened. */
    fun revealLiveHome(valid: () -> Boolean) {
        val layer = home ?: return
        val start = SystemClock.uptimeMillis()
        CameraFrameClock.animate { now, vsync ->
            val t = ((now - start) / 100f).coerceAtLeast(0f)
            if (t >= 1f || !valid()) false
            else {
                SurfaceControl.Transaction().use { it.setFrameTimeline(vsync).setAlpha(layer, 1f - t).apply() }
                true
            }
        }
    }

    companion object {
        fun plate(stack: Int, rear: RearGeometry, showImmediately: Boolean = true): GuestCover? {
            val bitmap = createBitmap(rear.widthPx, rear.heightPx)
            CameraPlate(rear.dpi / 160f, rear.cornerPx.toFloat())
                .draw(Canvas(bitmap), rear.widthPx.toFloat(), rear.heightPx.toFloat())
            return GuestCover.ofPicture(stack, rear, bitmap, showImmediately)
        }

        fun capture(stack: Int, rear: RearGeometry, displayId: Int, background: Bitmap?): CameraReturn? {
            val frame = GuestCover.up(stack, rear, displayId, null, showImmediately = false) { null }
                ?: plate(stack, rear, showImmediately = false)
            val result = CameraReturn(frame ?: return null, stack, rear)
            return try {
                result.prepare(background)
                result
            } catch (error: Throwable) {
                result.close()
                throw error
            }
        }
    }
}
