package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import androidx.core.graphics.createBitmap
import kotlin.math.abs

/**
 * The native Camera window stays put until a drag commits. Show its last frame over the
 * opening's blurred home snapshot, then hand back to whichever window wins the gesture.
 * No preview is saved to disk. A secure window gets the same plate as the launch.
 *
 * The backdrop is the same blurred snapshot the opening slides the plate over, never the
 * sharp home: the snapshot was taken when the camera opened, and its clock and notices
 * have moved on. Soft, it reads as frosted glass behind the preview. Closing reverses the
 * opening's blur: as the cover slides away the backdrop's alpha comes down with it once
 * the live panel is drawn underneath, so the home sharpens as the camera reaches hidden.
 */
internal class CameraReturn private constructor(
    private val cover: GuestCover,
    private val stack: Int,
    private val rear: RearGeometry,
) : AutoCloseable {
    private var backdrop: SurfaceControl? = null
    private var backdropAlpha = 1f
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

    private fun prepare(blurred: Bitmap?) {
        val picture = blurred?.takeIf { !it.isRecycled }
        backdrop = layer("camera-return-backdrop", ShellLayer.Z_COVER - 1) { c ->
            if (picture != null) {
                c.drawBitmap(picture, null, Rect(0, 0, c.width, c.height), Paint(Paint.FILTER_BITMAP_FLAG))
            } else {
                c.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
            }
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
                backdrop?.let { tx.setVisibility(it, true) }
            }
            tx.apply()
        }
        progress = fraction
    }

    private fun showBackdrop(visible: Boolean, vsyncId: Long) {
        val layer = backdrop ?: return
        SurfaceControl.Transaction().use {
            if (vsyncId > 0) it.setFrameTimeline(vsyncId)
            it.setVisibility(layer, visible).apply()
        }
    }

    private fun setBackdropAlpha(alpha: Float, vsyncId: Long) {
        val clamped = alpha.coerceIn(0f, 1f)
        backdropAlpha = clamped
        val layer = backdrop ?: return
        SurfaceControl.Transaction().use {
            if (vsyncId > 0) it.setFrameTimeline(vsyncId)
            it.setAlpha(layer, clamped).apply()
        }
    }

    private fun setCoverAlpha(alpha: Float, vsyncId: Long) {
        SurfaceControl.Transaction().use {
            if (vsyncId > 0) it.setFrameTimeline(vsyncId)
            it.setAlpha(cover.layer, alpha).apply()
        }
    }

    /**
     * Continue the spring in the same vsync loop that was tracking the finger. A committed
     * drag raises the panel at once so it can draw under the cover while the spring is still
     * moving; from the frame the panel is live, the blurred backdrop's alpha comes down with
     * the cover's remaining travel (never faster than [CameraClose.BLUR_FADE_MS]), reversing
     * the opening's blur ramp. A drag that does not commit dissolves the frozen preview back
     * into the live camera instead of cutting to it.
     */
    fun animateReturn(
        drag: CameraEdgeDrag?,
        valid: () -> Boolean,
        stillTracking: () -> Boolean,
        panelLive: () -> Boolean,
        commit: () -> Unit,
    ): Boolean {
        val deadline = SystemClock.uptimeMillis() + 12_000L
        val spring = PhysicsSpring(CameraMotion.STIFFNESS, CameraMotion.DAMPING)
        var start = 0L
        var committed = false
        var backSent = false
        var cancelAt = -1L
        var blurFrom = -1f
        var blurAt = 0L
        var frames = 0
        var firstNow = 0L
        var lastNow = 0L
        var maxGap = 0L
        var maxGapAt = 0f
        CameraFrameClock.animate { now, vsync ->
            frames++
            if (firstNow == 0L) firstNow = now
            if (lastNow > 0L && now - lastNow > maxGap) {
                maxGap = now - lastNow
                maxGapAt = progress
            }
            lastNow = now
            if (!valid() || (!committed && !stillTracking())) return@animate false
            if (cancelAt >= 0L) {
                val elapsed = now - cancelAt
                if (elapsed >= CameraClose.CANCEL_FADE_MS) return@animate false
                setCoverAlpha(CameraClose.cancelAlpha(elapsed), vsync)
                return@animate true
            }
            if (start == 0L) {
                if (drag != null && !drag.released && now < deadline) {
                    place(drag.travel, vsync)
                    return@animate true
                }
                committed = drag == null || (drag.released && drag.close)
                if (!committed && progress < 0f) return@animate false
                val from = if (progress < 0f) drag?.travel ?: 0f else progress
                start = (drag?.releasedAtMs ?: now).coerceIn(now - 12L, now)
                spring.snap(from, start)
                spring.retarget(if (committed) 1f else 0f, start, addVelocity = drag?.releaseVelocity ?: 0f)
            }
            val next = spring.step(now.coerceAtLeast(start)).coerceIn(0f, 1f)
            val done = abs(spring.target - next) * rear.widthPx <= 1f || now - start > 550L
            if (done && !committed) {
                place(0f, vsync)
                showBackdrop(false, vsync)
                cancelAt = now
                return@animate true
            }
            val shown = if (done) spring.target else next
            place(shown, vsync)
            if (!backSent && committed) {
                backSent = true
                Log.i(TAG, "camera close: commit ${now - start} ms after release at ${"%.2f".format(progress)}")
                commit()
            }
            if (committed && (blurFrom >= 0f || panelLive())) {
                if (blurFrom < 0f) {
                    blurFrom = progress.coerceIn(0f, 1f)
                    blurAt = now
                    Log.i(TAG, "camera close: panel live at ${"%.2f".format(blurFrom)}, ${now - start} ms after release")
                }
                val alpha = CameraClose.blurAlpha(shown, blurFrom, now - blurAt)
                setBackdropAlpha(alpha, vsync)
                if (done && alpha <= 0f) return@animate false
                return@animate true
            }
            !done
        }
        val span = lastNow - firstNow
        val fps = if (span > 0L) frames * 1000L / span else 0L
        Log.i(
            TAG,
            "camera close: slide $frames frames in $span ms (~$fps fps), longest gap $maxGap ms at ${"%.2f".format(maxGapAt)}",
        )
        return committed
    }

    override fun close() {
        ShellLayer.remove(backdrop)
        backdrop = null
        cover.remove()
    }

    /** The clock or wallpaper may have changed since Camera opened. */
    fun revealLiveHome(valid: () -> Boolean) {
        val layer = backdrop ?: return
        val from = backdropAlpha
        if (from <= 0f) return
        val start = SystemClock.uptimeMillis()
        CameraFrameClock.animate { now, vsync ->
            val elapsed = now - start
            if (elapsed >= CameraClose.REVEAL_MS * from || !valid()) false
            else {
                setBackdropAlpha(CameraClose.fadeAlpha(from, elapsed), vsync)
                true
            }
        }
    }

    companion object {
        private const val TAG = "NewRearUiRear"

        fun plate(stack: Int, rear: RearGeometry, showImmediately: Boolean = true): GuestCover? {
            val bitmap = createBitmap(rear.widthPx, rear.heightPx)
            CameraPlate(rear.dpi / 160f, rear.cornerPx.toFloat())
                .draw(Canvas(bitmap), rear.widthPx.toFloat(), rear.heightPx.toFloat())
            return GuestCover.ofPicture(stack, rear, bitmap, showImmediately)
        }

        fun capture(stack: Int, rear: RearGeometry, displayId: Int, blurred: Bitmap?): CameraReturn? {
            val frame = GuestCover.up(stack, rear, displayId, null, showImmediately = false) { null }
                ?: plate(stack, rear, showImmediately = false)
            val result = CameraReturn(frame ?: return null, stack, rear)
            return try {
                result.prepare(blurred)
                result
            } catch (error: Throwable) {
                result.close()
                throw error
            }
        }
    }
}
