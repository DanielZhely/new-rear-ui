package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.RenderNode
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import com.newrearui.launcher.Panel
import java.util.concurrent.atomic.AtomicInteger

/**
 * A sheet the shell service lays over the rear — the portal sheet (ShellSheet) or the
 * control centre over a guest (ShellControlCenter) — on layers of its own, over our panel
 * or a guest, locked or not, since nothing is ever brought "above" anything. Moved out of
 * ShellSheet, which it was; see specs/2026-10-28-app-portal-shell-sheet-design.md. What is
 * drawn on it is the [Content]'s.
 *
 * TWO LAYERS, made with ShellLayer:
 * - the SHEET ([ShellLayer.Z_SHEET], under the frame), a trusted overlay — fail closed, as
 *   the frame: if it cannot be trusted nothing is shown — drawn through
 *   Surface.lockHardwareCanvas (a RecordingCanvas, measured on the 17 Pro), and asking
 *   SurfaceFlinger to blur whatever is under it ([blurPx]);
 * - the BLOCKER ([ShellLayer.Z_BLOCKER], under the sheet), full screen, one fully
 *   transparent buffer, and NOT trusted. Its whole job is Android's untrusted-touch
 *   occlusion: while it is up, every touch to the windows below — the guest, our panel —
 *   is dropped, so a tap on Close cannot also tap the app. The touches themselves are
 *   read off the raw touchscreen by the service.
 * Both appear in one transaction and go in one transaction: a blocker without its sheet
 * would be an invisible wall over the rear, so there is never one without the other. The
 * two sheets are never up together (the service keeps them apart), so they share the
 * z-order.
 *
 * THE BLUR IS SURFACEFLINGER'S, OF THE LIVE REAR. The sheet layer's background blur radius
 * (the hidden Transaction.setBackgroundBlurRadius) follows how far open the content says it
 * is drawn, [blurPx] — so whatever is under it, the guest or our panel, is blurred as it is
 * NOW, every frame. Measured on the 17 Pro (ro.surface_flinger.supports_background_blur=1):
 * a shell layer with a translucent buffer blurs what is under it, smoothly ramped 0→80
 * over 61 frames. Where the call is missing or refused, the sheet is drawn with the dim
 * alone, and that is logged once.
 *
 * The layer covers the whole rear, uncropped: a crop to a sheet rising from the bottom was
 * tried and read as a hard straight cut through the blur.
 *
 * WHAT IS DRAWN, per frame: cleared; the dim over the whole layer, by how far open (so the
 * blur has the whole rear to cover); then the content.
 *
 * IN PANEL UNITS, STRETCHED TO THE REAR. Both layers are the rear's real size ([rear]) — a
 * 904x572 layer on a Pro Max's 976x596 left its right and bottom unblurred and, the blocker
 * being that size too, let touches there through to the app. The content draws in the 17
 * Pro's 904x572 panel units, as the panel does, under one canvas scale by the rear's fit
 * (RearGeometry.fitX, fitY): the touches come in panel units (RearTouches), so what is
 * drawn under a finger is what its hit test finds there. PER AXIS, ON PURPOSE, as the panel
 * itself draws (RearDialView.fitX/fitY; only its lab, taller than the panel, scales by fitX
 * alone): the two differ by under four per cent on a Pro Max, so a round shape is that much
 * squashed, as the panel's own control centre is there. A uniform scale would letterbox the
 * contents, the touches would have to be letterboxed alike, and the shell's control centre
 * would no longer stand where the panel's does.
 *
 * THREADING. [begin] makes both layers and shows them on the caller's thread, under the
 * instance lock, so when it says true they are there. The content's setters may be called
 * from any thread; they publish and call [changed]. One render thread per opening only
 * draws: while the version moves — or the content says it moves of itself — sleeping
 * [FRAME_MS] between looks (~60 fps while anything changes, nothing redrawn while nothing
 * does: the last buffer stays on screen). The render thread never takes the instance lock,
 * so [end] may join it. All painting in this process happens under [DRAW]: the painters
 * share Glass's shaders, and a run outliving its join (a render thread stuck in the
 * driver) must not paint over the next one's uniforms.
 *
 * @param layerStack the rear display's layer stack (RearUserService.rearLayerStack).
 * @param rear the rear display as it is (RearGeometry): the layers' size and the content's scale.
 * @param layer the layers' and the render thread's name ("portal-sheet").
 * @param what what the log calls it ("portal sheet").
 */
class ShellOverlay(
    private val layerStack: Int,
    private val rear: RearGeometry,
    private val layer: String,
    private val what: String,
    private val content: Content,
    /** The live blur under it; false, the dim alone (the notifications' list, to try without). */
    private val blurs: Boolean = true,
    /** Its height among our layers: the portal sheet's, or under it for the panes (ShellLayer.Z_PANES). */
    private val z: Int = ShellLayer.Z_SHEET,
    /** The live blur under it when fully open, in SurfaceFlinger px: the sheets' [BLUR_MAX], or more for what must hide what is under it (GuestCurtain). */
    private val blurMax: Int = BLUR_MAX,
    /** Refresh the rear display while visible into [backdropNode] so glass panes can blur and refract it. */
    private val captureBackdrop: Boolean = false,

) {
    /** Captured rear display as a RenderNode in panel units, for backed glass panes. */
    val backdropNode: RenderNode? get() = run?.backdrop?.sharp
    /** Blurred + dimmed copy of [backdropNode] for glass panes sitting on a blurred sheet. */
    val blurredBackdropNode: RenderNode? get() = run?.backdrop?.blurred
    /** 16x16 Rec.709 luminance grid sampled from the captured backdrop, for dynamic glass tinting. */
    val backdropLuminance: FloatArray? get() = run?.backdrop?.luminance
    /** Mean luminance of [backdropLuminance] (0..1), or 0.5 when unavailable. */
    val backdropMeanLuminance: Float get() = run?.backdrop?.meanLuminance ?: 0.5f

    /** What one sheet draws. Its methods run on the render thread, under [DRAW]. */
    interface Content {
        /**
         * Read once at the top of a frame: how far open it is to be drawn, 0 to 1 — the dim,
         * the blur and [onProgress] follow it. The content keeps what it read for [draw].
         */
        fun frame(): Float

        /** Optional dim progress override (0..1); negative means use [frame]. */
        fun dimProgress(): Float = -1f

        /** Optional blur progress override (0..1); negative means use [frame]. */
        fun blurProgress(): Float = -1f

        /**
         * One run's painting, made on its render thread when it starts (a run's paints and
         * painters are its own, so an overlapping run shares nothing mutable).
         */
        fun painter(): Painter
    }

    /** One run's drawing. */
    fun interface Painter {
        /**
         * Draws over the dim at [progress] (as [Content.frame] said). True when it moves of
         * itself — liquid, an easing — and wants the next frame though nothing [changed].
         */
        fun draw(canvas: Canvas, progress: Float): Boolean
    }

    /**
     * One opening: its layers, made by [begin]. The layers are guarded by the Run's own
     * monitor — [end] hides them, the render thread takes them away and releases them.
     * The surfaces are the render thread's from the moment it starts.
     */
    private class Run(
        val gen: Int,
        var blocker: SurfaceControl?,
        var sheet: SurfaceControl?,
        val blockerSurface: Surface,
        val surface: Surface,
    ) {
        /** Between a successful [begin] and [end], and not after the render loop died. */
        @Volatile var live = true
        // A slow teardown of the last opening must never clear a newer sheet's frame.
        @Volatile var backdrop: CapturedBackdrop? = null
        @Volatile var moving = false
    }

    private val version = AtomicInteger()
    private val wake = Object()

    /**
     * Told how far open the sheet is drawn, 0 to 1, with each frame the render thread posts,
     * and 0 once it has [end]ed — the portal frame fades under it (PortalFrame). Called on
     * the render thread, or [end]'s; it must be quick and take no lock of the caller's.
     */
    @Volatile var onProgress: ((Float) -> Unit)? = null
    /** So a render thread outliving its [end] cannot tell [onProgress] about a sheet that is gone. */
    private val progressLock = Any()

    /** Volatile: [up] reads it from threads that do not hold the lock. */
    @Volatile private var thread: Thread? = null
    @Volatile private var run: Run? = null
    /** Bumped by every begin() and end(); a render thread of another generation stops. */
    @Volatile private var gen = 0
    @Volatile private var failedAt = 0L
    /** Once per process: the firmware gives no way to make the sheet a trusted overlay. */
    @Volatile private var untrustedLogged = false

    /** True once the current run has posted at least one frame to SurfaceFlinger. */
    @Volatile var firstFrameDrawn = false
        private set

    /**
     * The sheet and its blocker are on the rear: true from a [begin] that returned true
     * until [end], false at once if the render loop dies (its layers are then gone).
     * Callers must gate hit-testing on it — a tap is the sheet's only while it is up;
     * otherwise it went to whatever is under it.
     */
    val up: Boolean get() = run?.live == true

    /** Something to draw changed: the next frame draws it. Any thread. */
    fun changed() {
        version.incrementAndGet()
        synchronized(wake) { wake.notifyAll() }
    }

    private fun wakeForBackdrop() {
        synchronized(wake) { wake.notifyAll() }
    }

    /**
     * Makes the blocker and the sheet, shows both in one transaction, and starts the render
     * thread — all before returning, so true means they are up. False when it cannot (no
     * trusted overlay, no layer, the blocker's buffer refused, or any of these in the last
     * [RETRY_NS]); then there is no sheet and no blocker and the caller must not act as if
     * one were up. Already up: true.
     */
    @Synchronized
    fun begin(): Boolean {
        changed()
        if (up) return true
        if (failedAt != 0L && System.nanoTime() - failedAt < RETRY_NS) return false
        var blocker: SurfaceControl? = null
        var sheet: SurfaceControl? = null
        var blockerSurface: Surface? = null
        var surface: Surface? = null
        try {
            // Both made hidden, and shown together below.
            blocker = ShellLayer.create("$layer-blocker", layerStack, ShellLayer.Z_BLOCKER, rear.widthPx, rear.heightPx, trusted = false, visible = false)
            sheet = ShellLayer.create(layer, layerStack, z, rear.widthPx, rear.heightPx, trusted = true, visible = false)
            // A layer with no buffer has no input window and occludes nothing: the blocker
            // gets one, transparent, once. Assigned first, so a refused post still releases it.
            blockerSurface = Surface(blocker)
            clear(blockerSurface)
            surface = Surface(sheet)
            SurfaceControl.Transaction().use { t ->
                t.setVisibility(blocker, true).setVisibility(sheet, true).apply()
            }
            val r = Run(++gen, blocker, sheet, blockerSurface, surface)
            firstFrameDrawn = false
            registerActiveLayers(blocker, sheet)
            run = r
            thread = Thread({ render(r) }, layer).apply { isDaemon = true; start() }
            return true
        } catch (e: Throwable) {
            if (e is ShellLayer.Untrusted) {
                if (!untrustedLogged) { untrustedLogged = true; Log.w(TAG, "$what: not shown, no trusted overlay: ${e.message}") }
            } else {
                Log.w(TAG, "$what: no layer: ${e.message}")
            }
            failedAt = System.nanoTime()
            run = null
            thread = null
            unregisterActiveLayers(blocker, sheet)
            hide(blocker, sheet)
            runCatching { surface?.release() }
            runCatching { blockerSurface?.release() }
            ShellLayer.remove(sheet)
            ShellLayer.remove(blocker)
            return false
        }
    }

    /**
     * Hides the blocker and the sheet at once — in one transaction, on this thread, so the
     * blocker is gone no later than the sheet even if the render thread is stuck — stops
     * the render thread, and tells [onProgress] it is shut.
     */
    @Synchronized
    fun end() {
        val r = run
        run = null
        gen++
        firstFrameDrawn = false
        if (r != null) synchronized(r) {
            r.live = false
            hide(r.blocker, r.sheet)
            unregisterActiveLayers(r.blocker, r.sheet)
        }
        thread?.let { t ->
            t.interrupt()
            // The render thread never takes this lock, so waiting for it here is safe. If
            // it does not stop in time it still ends itself (its generation is gone) and
            // releases its own layers, which are hidden already.
            runCatching { t.join(JOIN_MS) }
        }
        thread = null
        // After gen moved on: a late frame of the old run is not told after this.
        synchronized(progressLock) { onProgress?.invoke(0f) }
        changed()
    }

    /** Draws [r] until it ends, then takes its layers off the rear and lets everything go. */
    private fun render(r: Run) {
        try {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
            // These shell surfaces have no Window whose preferredRefreshRate can vote.
            // Ask the rear for its full 120 Hz while anything of ours moves.
            runCatching {
                r.surface.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ALWAYS)
            }.onFailure { Log.w(TAG, "$what: refresh-rate request unavailable: ${it.message}") }
            loop(r)
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            Log.w(TAG, "$what stopped: ${e.message}")
            failedAt = System.nanoTime()
        } finally {
            // Taken out of [end]'s reach first, then let go: end() never touches a released layer.
            val blocker: SurfaceControl?
            val sheet: SurfaceControl?
            synchronized(r) {
                r.live = false
                blocker = r.blocker; sheet = r.sheet
                r.blocker = null; r.sheet = null
            }
            unregisterActiveLayers(blocker, sheet)
            runCatching { r.surface.release() }
            runCatching { r.blockerSurface.release() }
            ShellLayer.remove(sheet)
            ShellLayer.remove(blocker)
        }
    }

    private fun loop(r: Run) {
        val surface = r.surface
        val painter = synchronized(DRAW) { content.painter() }
        val dim = Paint()
        // In panel units, under the fit's scale: the whole layer.
        val full = RectF(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        var drawn = -1
        var moving = false
        // As the frame: if the hardware canvas is refused, the software one (flat buttons).
        var hardware = true
        var blurred = -1
        // How it ran, said once it ends: frames drawn, and the ones that took longer than a frame.
        val opened = System.nanoTime()
        var frames = 0
        var slow = 0
        var worst = 0L
        val feed = if (captureBackdrop) {
            var frameIdx = 0
            var cachedLum: FloatArray? = null
            LiveBackdrop(
                capture = {
                    val refreshLum = (frameIdx++ % BACKDROP_LUMINANCE_STRIDE) == 0 || cachedLum == null
                    captureRearBackdrop(r, refreshLum, cachedLum)?.also { cachedLum = it.luminance }
                },
                wake = { wakeForBackdrop() },
                isBusy = { r.moving },
            )
        } else null
        try {
        while (!Thread.currentThread().isInterrupted && gen == r.gen) {
            val began = System.nanoTime()
            val v = version.get()
            val refreshed = feed?.advance() == true
            if (refreshed) r.backdrop = feed?.current
            val drawing = refreshed || v != drawn || moving
            if (drawing) {
                val canvas = if (hardware) {
                    try { surface.lockHardwareCanvas() } catch (e: Throwable) {
                        Log.w(TAG, "$what: hardware canvas refused (${e.message}); software")
                        hardware = false; continue
                    }
                } else surface.lockCanvas(null)
                val p = content.frame().coerceIn(0f, 1f)
                val dp = content.dimProgress().let { if (it < 0f) p else it.coerceIn(0f, 1f) }
                val bp = content.blurProgress().let { if (it < 0f) p else it.coerceIn(0f, 1f) }
                try {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    // Panel units from here on, stretched to the rear (see the class comment).
                    canvas.scale(rear.fitX, rear.fitY)
                    synchronized(DRAW) {
                        // Over the whole layer: SurfaceFlinger blurs under it, and the dim is the sheet's ground.
                        dim.color = dimColor(dp)
                        canvas.drawRect(full, dim)
                        moving = painter.draw(canvas, p)
                    }
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                // With the frame it goes with, and only when it moves.
                val radius = Math.round(blurMax * bp)
                if (blurs && radius != blurred && blur(r, radius)) blurred = radius
                if (gen == r.gen) firstFrameDrawn = true
                drawn = v
                synchronized(progressLock) { if (gen == r.gen) onProgress?.invoke(p) }
            }
            val took = (System.nanoTime() - began) / 1_000_000
            r.moving = moving
            if (drawing) {
                frames++
                if (took > SLOW_MS) slow++
                if (took > worst) worst = took
            }
            // MOVING on hardware: posting a frame waits for the display to take one, so the
            // display's own refresh rate (e.g. 120 Hz) paces it directly.
            // At rest: wait on [wake] with zero polling so any input wakes the thread at once.
            if (!moving || !hardware) {
                val waitMs = if (moving) maxOf(FRAME_MS - took, 1L) else 0L
                synchronized(wake) {
                    // A capture can finish after advance() and notify before we get here.
                    // The producer waits for us to consume it before publishing another.
                    if (version.get() == drawn && feed?.hasPendingFrame != true &&
                        !Thread.currentThread().isInterrupted && gen == r.gen
                    ) {
                        if (waitMs > 0L) wake.wait(waitMs) else wake.wait()
                    }
                }
            }
        }
        } finally {
            r.backdrop = null
            feed?.close()
            val ms = (System.nanoTime() - opened) / 1_000_000
            if (frames > 0) Log.i(TAG, "$what: $frames frames in $ms ms, $slow over ${SLOW_MS} ms, the slowest $worst ms")
        }
    }

    private fun captureRearBackdrop(
        r: Run,
        refreshLuminance: Boolean = true,
        cachedLuminance: FloatArray? = null,
    ): CapturedBackdrop? {
        val own = synchronized(r) { listOfNotNull(r.sheet, r.blocker) }
        val leaveOut = (snapshotActiveLayers() + own).distinct()
        return captureBackdropOnce(leaveOut, blurs, dim = DIM, refreshLuminance = refreshLuminance, cachedLuminance = cachedLuminance)
    }

    /**
     * Sets [r]'s sheet layer's background blur to [radius] SurfaceFlinger px. True when
     * done; false when the layer is gone or the firmware has no such call — then never
     * again (logged once): the sheet keeps its dim and goes without.
     */
    private fun blur(r: Run, radius: Int): Boolean {
        val call = backgroundBlur ?: return false
        if (blurBroken) return false
        return synchronized(r) {
            val sheet = r.sheet ?: return@synchronized false
            try {
                SurfaceControl.Transaction().use { t -> call.invoke(t, sheet, radius); t.apply() }
                true
            } catch (e: Throwable) {
                val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                blurBroken = true
                Log.w(TAG, "$what: no background blur (${cause.javaClass.simpleName}: ${cause.message}); the dim alone")
                false
            }
        }
    }

    /** One transparent buffer, from the software canvas: no hardware renderer for a buffer posted once. */
    private fun clear(s: Surface) {
        val c = s.lockCanvas(null)
        try { c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR) } finally { s.unlockCanvasAndPost(c) }
    }

    /** Hides [blocker] and [sheet] in one transaction; quiet if they are gone. */
    private fun hide(blocker: SurfaceControl?, sheet: SurfaceControl?) {
        if (blocker == null && sheet == null) return
        runCatching {
            SurfaceControl.Transaction().use { t ->
                blocker?.let { t.setVisibility(it, false) }
                sheet?.let { t.setVisibility(it, false) }
                t.apply()
            }
        }.onFailure { Log.w(TAG, "$what: hide failed: ${it.message}") }
    }

    /** Captured panel-space backdrop nodes + 16x16 luminance grid for dynamic shell glass. */
    // One pending frame per surface. Only the drawing thread retires a displayed node.
    class LiveBackdrop(
        capture: () -> CapturedBackdrop?,
        wake: () -> Unit,
        isBusy: () -> Boolean = { false },
        private val refreshMs: Long = BackdropCadence.REFRESH_MS,
    ) {
        private val guard = java.lang.Object()
        @Volatile private var closed = false
        @Volatile private var ready = false
        internal val hasPendingFrame: Boolean get() = ready
        private var hasCaptured = false
        private var capturedAt = 0L
        private var next: CapturedBackdrop? = null
        var current: CapturedBackdrop? = null
            private set

        private val worker = Thread({
            try {
                while (true) {
                    synchronized(guard) {
                        while (true) {
                            if (closed) return@Thread
                            val now = BackdropCadence.nowMs()
                            val busy = hasCaptured && isBusy()
                            if (BackdropCadence.due(hasCaptured, capturedAt, now, ready, busy, refreshMs)) break
                            guard.wait(BackdropCadence.waitMs(hasCaptured, capturedAt, now, ready, busy, refreshMs))
                        }
                    }
                    val frame = runCatching { capture() }.getOrNull()
                    if (frame == null) {
                        // A transient miss must not remove glass that already has a source.
                        Thread.sleep(BackdropCadence.RETRY_MS)
                        continue
                    }
                    synchronized(guard) {
                        if (closed) { frame.dispose(); return@Thread }
                        next = frame
                        ready = true
                        hasCaptured = true
                        capturedAt = BackdropCadence.nowMs()
                    }
                    wake()
                }
            } catch (_: InterruptedException) { }
        }, "rear-live-glass").apply { isDaemon = true; start() }

        fun advance(): Boolean {
            if (!ready) return false
            val old = current
            synchronized(guard) {
                current = next
                next = null
                ready = false
                guard.notifyAll()
            }
            old?.dispose()
            return true
        }

        fun close() {
            synchronized(guard) {
                closed = true
                ready = false
                next?.dispose()
                next = null
                guard.notifyAll()
            }
            worker.interrupt()
            runCatching { worker.join(200L) }
            synchronized(guard) {
                current?.dispose()
                current = null
            }
        }
    }

    class CapturedBackdrop(
        private val bitmap: Bitmap,
        val sharp: RenderNode,
        val blurred: RenderNode,
        val luminance: FloatArray,
        val meanLuminance: Float,
    ) {
        fun sampleAt(rect: RectF): Float =
            GlassLuminance.average(luminance, rect.left, rect.top, rect.right, rect.bottom, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())

        fun dispose() {
            sharp.discardDisplayList()
            blurred.discardDisplayList()
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    companion object {
        private const val TAG = "NewRearUiRear"
        /** Soft blur for non-see-through glass panes — noticeably less blur than the sheet's own background blur. */
        private const val BACKDROP_BLUR_UNITS = 10f
        private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val backdropBlur by lazy {
            android.graphics.RenderEffect.createBlurEffect(
                BACKDROP_BLUR_UNITS, BACKDROP_BLUR_UNITS, android.graphics.Shader.TileMode.CLAMP,
            )
        }

        /**
         * Captures the rear display once, excluding [leaveOut], returning both a sharp
         * RenderNode and a blurred+dimmed RenderNode in panel coordinates plus a 16x16
         * Rec.709 luminance grid so shell glass surfaces adapt dynamically to what is behind them.
         */
        private val activeLayersLock = Any()
        private val activeOverlayLayers = LinkedHashSet<SurfaceControl>()

        private fun registerActiveLayers(vararg controls: SurfaceControl?) {
            synchronized(activeLayersLock) {
                for (sc in controls) if (sc != null) activeOverlayLayers.add(sc)
            }
        }

        private fun unregisterActiveLayers(vararg controls: SurfaceControl?) {
            synchronized(activeLayersLock) {
                for (sc in controls) if (sc != null) activeOverlayLayers.remove(sc)
            }
        }

        internal fun snapshotActiveLayers(): List<SurfaceControl> =
            synchronized(activeLayersLock) { activeOverlayLayers.toList() }

        fun captureBackdropOnce(
            leaveOut: List<SurfaceControl?>,
            makeBlurred: Boolean = true,
            dim: Float = DIM,
            refreshLuminance: Boolean = true,
            cachedLuminance: FloatArray? = null,
        ): CapturedBackdrop? {
            val shot = runCatching {
                ShellLayer.lease(leaveOut) { live ->
                    RearCapture.capture(Panel.DISPLAY_ID, live, frameScale = 0.5f)
                }
            }
                .onFailure { Log.w(TAG, "shell backdrop: capture failed: ${it.message}") }
                .getOrNull() ?: run {
                Log.w(TAG, "shell backdrop: capture returned null")
                return null
            }
            if (!shot.leftOut || leaveOut.isEmpty()) {
                shot.buffer.close()
                return null
            }
            val bmp = try {
                Bitmap.wrapHardwareBuffer(shot.buffer, shot.space)
            } finally {
                shot.buffer.close()
            } ?: run {
                Log.w(TAG, "shell backdrop: wrapHardwareBuffer returned null")
                return null
            }
            var sharpNode: RenderNode? = null
            var blurredNode: RenderNode? = null
            var blurInnerNode: RenderNode? = null
            try {
                val sharp = RenderNode("shell-backdrop").also { sharpNode = it }
                sharp.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val c = sharp.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    c.drawBitmap(bmp, null, RectF(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat()), backdropPaint)
                } finally {
                    sharp.endRecording()
                }
                val blurred = RenderNode("shell-backdrop-blur").also { blurredNode = it }
                blurred.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                if (makeBlurred) {
                    val blurInner = RenderNode("shell-backdrop-blur-inner").also { blurInnerNode = it }
                    blurInner.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                    val bi = blurInner.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                    try { bi.drawRenderNode(sharp) } finally { blurInner.endRecording() }
                    blurInner.setRenderEffect(
                        backdropBlur,
                    )
                    val bc = blurred.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                    try {
                        bc.drawRenderNode(blurInner)
                    } finally {
                        blurred.endRecording()
                    }
                } else {
                    val bc = blurred.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                    try { bc.drawRenderNode(sharp) } finally { blurred.endRecording() }
                }
                val cells = if (refreshLuminance || cachedLuminance == null) {
                    sampleLuminance(bmp, 0f)
                } else {
                    cachedLuminance
                }
                val mean = if (cells.isNotEmpty()) cells.average().toFloat() else 0.5f
                return CapturedBackdrop(bmp, sharp, blurred, cells, mean)
            } catch (error: Throwable) {
                runCatching { sharpNode?.discardDisplayList() }
                runCatching { blurredNode?.discardDisplayList() }
                runCatching { blurInnerNode?.discardDisplayList() }
                if (!bmp.isRecycled) bmp.recycle()
                throw error
            }
        }

        private fun sampleLuminance(hwBmp: Bitmap, dim: Float): FloatArray {
            val side = GlassLuminance.SIDE
            val out = FloatArray(side * side) { 0.5f }
            val small = runCatching { Bitmap.createScaledBitmap(hwBmp, side, side, true) }.getOrNull() ?: return out
            val soft = try {
                runCatching { small.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return out
            } finally { if (small !== hwBmp) small.recycle() }
            try {
                val tiny = Bitmap.createScaledBitmap(soft, side, side, true)
                try {
                    val pixels = IntArray(side * side)
                    tiny.getPixels(pixels, 0, side, 0, 0, side, side)
                    val keep = (1f - dim.coerceIn(0f, 1f))
                    for (i in pixels.indices) {
                        out[i] = (GlassLuminance.of(pixels[i]) * keep).coerceIn(0f, 1f)
                    }
                } finally {
                    if (tiny !== soft) tiny.recycle()
                }
            } finally {
                soft.recycle()
            }
            return out
        }
        private const val FRAME_MS = 8L
        private const val BACKDROP_LUMINANCE_STRIDE = 6
        /** A frame that took longer than this was late at 60 a second. */
        private const val SLOW_MS = 17L
        private const val JOIN_MS = 300L
        /** After a failure, pulls do not try again for this long. */
        private const val RETRY_NS = 5_000_000_000L

        /**
         * SurfaceFlinger's blur radius under the sheet when fully open, in its px. Meant to
         * read as the control centre's 22-unit RenderEffect blur over the panel
         * (RearDialView.CC_BLUR), but the two are not the same scale: picked from the
         * spike's 0–80 ramp on the phone, and the number to tune by eye.
         */
        const val BLUR_MAX = 64

        /**
         * The dim over the blurred rear when fully open: the control centre's (RearDialView.CC_DIM),
         * repeated here rather than reached for — that one is private to the panel's view.
         */
        const val DIM = 0.25f

        /** Every painter in the process paints under this: they share Glass's shaders. */
        val DRAW = Any()

        /** The blur at [progress], in whole SurfaceFlinger px, so a settled sheet sends no new transaction. */
        internal fun blurPx(progress: Float): Int = Math.round(BLUR_MAX * progress.coerceIn(0f, 1f))

        /** The dim's colour at [progress]: as the control centre's, coming in with the pull. */
        internal fun dimColor(progress: Float): Int =
            ((DIM * progress.coerceIn(0f, 1f) * 255).toInt().coerceIn(0, 255)) shl 24

        /**
         * The hidden Transaction.setBackgroundBlurRadius(SurfaceControl, int), looked up once
         * as ShellLayer looks up setLayerStack; null where the firmware has none (logged once).
         */
        /**
         * The blur under [layer] at [radius] SurfaceFlinger px, in [t]: for a layer of the shell's
         * that is not a sheet (the notification's banner). False where the firmware has no such call.
         */
        internal fun blurUnder(t: SurfaceControl.Transaction, layer: SurfaceControl, radius: Int): Boolean {
            val call = backgroundBlur ?: return false
            return runCatching { call.invoke(t, layer, radius) }.isSuccess
        }

        /** Live layer-local blur with the same inset top-right corner as the banner. */
        internal fun blurRegion(
            tx: SurfaceControl.Transaction,
            layer: SurfaceControl,
            crop: android.graphics.Rect,
            blur: Int,
            radius: Float,
            topRight: Float,
        ): Boolean = blurRegionCorners(
            tx, layer, crop.left.toFloat(), crop.top.toFloat(), crop.right.toFloat(), crop.bottom.toFloat(),
            blur, radius, topRight, radius, radius,
        )

        /** Live layer-local blur in a rounded region with its own four corner radii. */
        internal fun blurRegionCorners(
            tx: SurfaceControl.Transaction,
            layer: SurfaceControl,
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            blur: Int,
            topLeft: Float,
            topRight: Float,
            bottomRight: Float,
            bottomLeft: Float,
        ): Boolean {
            val call = blurRegions ?: return false
            // Android's blur region format is radius, alpha, bounds, then four corner radii.
            val regions = if (blur <= 0) emptyArray<FloatArray>() else arrayOf(
                floatArrayOf(
                    blur.toFloat(), 1f, left, top, right, bottom,
                    topLeft, topRight, bottomRight, bottomLeft,
                ),
            )
            return runCatching { call.invoke(tx, layer, regions) }.isSuccess
        }

        private val blurRegions: java.lang.reflect.Method? by lazy {
            runCatching {
                SurfaceControl.Transaction::class.java.getMethod(
                    "setBlurRegions", SurfaceControl::class.java, Array<FloatArray>::class.java,
                )
            }.getOrNull()
        }

        /** The hidden Transaction.setCornerRadius(SurfaceControl, float), as [blurUnder]'s blur; false without it. */
        internal fun roundCorners(t: SurfaceControl.Transaction, layer: SurfaceControl, radius: Float): Boolean {
            val call = cornerRadius ?: return false
            return runCatching { call.invoke(t, layer, radius) }.isSuccess
        }

        private val cornerRadius: java.lang.reflect.Method? by lazy {
            runCatching {
                SurfaceControl.Transaction::class.java
                    .getMethod("setCornerRadius", SurfaceControl::class.java, Float::class.javaPrimitiveType)
            }.getOrNull()
        }

        private val backgroundBlur: java.lang.reflect.Method? by lazy {
            runCatching {
                SurfaceControl.Transaction::class.java
                    .getMethod("setBackgroundBlurRadius", SurfaceControl::class.java, Int::class.javaPrimitiveType)
            }.onFailure { Log.w(TAG, "shell sheets: no setBackgroundBlurRadius on this firmware; the dim alone") }.getOrNull()
        }

        /** The call threw once: no more tries in this process. */
        @Volatile private var blurBroken = false
    }
}

/**
 * When a shell overlay's live backdrop is recaptured. A capture is a synchronous screenshot of
 * the whole display through the window manager and SurfaceFlinger, tens of milliseconds of
 * system work and a hardware buffer each time, so it runs once when the overlay opens and then
 * only on a slow idle refresh — never at the display's frame rate and never while the overlay
 * is animating. At 60 a second (gamma5) it saturated the compositor and window manager (the
 * whole phone stuttered) and made glass flicker as its backdrop and tint changed every frame.
 */
internal object BackdropCadence {
    /** How often an idle overlay refreshes its captured backdrop. */
    const val REFRESH_MS = 1_000L
    /** Wait before retrying after a failed capture. */
    const val RETRY_MS = 100L
    /** Longest the worker sleeps before re-checking whether it is busy or a frame was consumed. */
    const val POLL_MS = 100L

    fun nowMs(): Long = System.nanoTime() / 1_000_000L

    /**
     * Whether a capture is due at [nowMs]: the first one at once, then one per [refreshMs]
     * while idle. Never while a frame is still pending or the overlay is animating.
     */
    fun due(
        hasCaptured: Boolean,
        capturedAtMs: Long,
        nowMs: Long,
        ready: Boolean,
        busy: Boolean,
        refreshMs: Long = REFRESH_MS,
    ): Boolean {
        if (ready) return false
        if (!hasCaptured) return !busy
        return !busy && nowMs - capturedAtMs >= refreshMs
    }

    /** How long the worker may wait before [due] can turn true, capped at [pollMs]. */
    fun waitMs(
        hasCaptured: Boolean,
        capturedAtMs: Long,
        nowMs: Long,
        ready: Boolean,
        busy: Boolean,
        refreshMs: Long = REFRESH_MS,
        pollMs: Long = POLL_MS,
    ): Long {
        if (ready || busy) return pollMs
        if (!hasCaptured) return 0L
        return (capturedAtMs + refreshMs - nowMs).coerceIn(1L, pollMs)
    }
}
