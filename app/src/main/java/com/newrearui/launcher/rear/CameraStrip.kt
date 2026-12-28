package com.newrearui.launcher.rear

import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import com.newrearui.launcher.data.GlassStyle
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The camera strip (x < RearGeometry.cutoutPx) beside a guest on a private display
 * (PrivateDisplay): a layer of the shell's own over it, so whatever lies under the strip — our
 * panel, always, on these — does not show there. It covers the bars of an app narrower than its
 * display too (StripColor.around), black in the app's picture, clear over the app. In the guest's own background
 * colour where it has one, black where not (StripColor), read off the guest's leftmost
 * columns by [sample]: once as it is shown (the caller samples before the reveal, so it
 * arrives right), then at StripColor.Pace's pace while it is up, the rear lit ([dark] false) and
 * the sheet shut. A new colour eases in over StripColor.EASE_MS.
 *
 * Over the app's picture's Z, under the guest's cover ([ShellLayer.Z_STRIP]); trusted and so
 * touch-transparent, or not shown at all. Fades in and out as the frame does (FrameFade),
 * on a thread of its own that lives while it is up or fading and ends once faded out —
 * decided under this instance's lock, which [show] takes too, as in PortalFrame.
 *
 * @param rear the rear display as it is (RearGeometry): the layer is the whole of it.
 * THE KEYBOARD. The app's display is wider than a narrow app, and its keyboard is the display's
 * whole width, so it reaches into the bars this covers: the bars stop above it ([keyboardTop],
 * StripColor.around). Read by [keyboard] off the app's picture, often for a while after a touch
 * (a keyboard comes up on a tap), seldom otherwise.
 *
 * @param sample the guest's edge colour now (StripColor.pick), or null when it cannot be read
 *   (the strip then keeps the colour it has).
 * @param keyboard where a keyboard starts on the app's display now (StripColor.keyboardTop), -1
 *   with none, null when it cannot be read (the strip keeps what it had).
 */
class CameraStrip(
    private val layerStack: Int, private val rear: RearGeometry,
    private val keyboard: () -> Int? = { -1 },
    private val volume: () -> Float? = { null },
    private val sample: () -> Int?,
) {

    private val fade = FrameFade()
    @Volatile private var thread: Thread? = null
    @Volatile private var gen = 0
    @Volatile private var failedAt = 0L
    /** Where the app stands (GuestShape.appOnRear); null, the whole area. */
    @Volatile private var app: GuestShape.Bounds? = null
    /** The colour it is going to. */
    @Volatile private var target = BLACK
    /** Latest media volume fraction (0..1) shown on the curved camera-strip bar. */
    @Volatile private var volumeTarget = 0f
    @Volatile private var volumePoked = false
    @Volatile private var volumeDragging = false
    @Volatile private var volumeRevealRequested = false
    @Volatile private var stripBackground = false
    @Volatile private var fallbackAccent: Int = CameraStripVolume.DARK_FALLBACK_COLOR
    /** The bar color follows the theme independently of drawer control styling. */
    @Volatile private var useGlassBar = true
    @Volatile private var currentGlassStyle: GlassStyle? = null
    @Volatile private var currentMaterial: MaterialYouPalette = MaterialYouPalette()
    @Volatile private var pctFace: PanelType.Face? = null
    @Volatile private var styleVersion = 0

    /** Provide the panel's initialized typeface for the volume % badge. Any thread. */
    fun face(face: PanelType.Face?) {
        if (face != null && face != pctFace) {
            pctFace = face
            styleVersion++
        }
    }

    /** Update whether the curved volume bar uses Glass or Material styling. Any thread. */
    fun theme(
        theme: PanelTheme,
        glassStyle: GlassStyle?,
        materialYou: MaterialYouPalette,
        panelAccent: Int = fallbackAccent,
    ) {
        val nextGlass = theme.isGlass
        if (nextGlass != useGlassBar || glassStyle != currentGlassStyle ||
            materialYou != currentMaterial || panelAccent != fallbackAccent
        ) {
            useGlassBar = nextGlass
            currentGlassStyle = glassStyle
            currentMaterial = materialYou
            fallbackAccent = panelAccent
            styleVersion++
        }
    }

    /** True for a confined guest (paints letterbox strip + volume overlay); false for volume-only overlay. */
    fun setStripBackground(enabled: Boolean) {
        if (stripBackground != enabled) {
            stripBackground = enabled
            if (!enabled) keyboardTop = null
            styleVersion++
        }
    }

    /** The colour it stands at, as near as a picture of it needs. */
    val color: Int get() = target

    /** Where a keyboard on the app's display starts, as last read; null with none. */
    @Volatile var keyboardTop: Int? = null
        private set
    @Volatile private var pokedAt = 0L
    @Volatile private var sheet = 0f
    /** The rear is dark: nothing sampled. */
    @Volatile var dark = false
    /** The running thread's layer, for a capture to leave out; null while there is none. */
    @Volatile var currentLayer: SurfaceControl? = null
        private set

    /** Fades in, at [color] if given (else the last one), and samples on from there. */
    @Synchronized
    fun show(color: Int?) {
        color?.let { target = it; poke() }
        fade.show(now())
        if (thread?.isAlive == true) {
            wakeWorker()
            return
        }
        if (failedAt != 0L && System.nanoTime() - failedAt < RETRY_NS) return
        val myGen = ++gen
        thread = Thread({ run(myGen) }, "portal-strip").apply { isDaemon = true; start() }
    }

    /** Fades out; gone once faded. */
    @Synchronized
    fun hide() {
        fade.hide(now())
        volumeDragging = false
        volumeRevealRequested = false
        resetVolume.set(true)
        wakeWorker()
    }

    private val resetVolume = java.util.concurrent.atomic.AtomicBoolean(true)
    private fun wakeWorker() = java.util.concurrent.locks.LockSupport.unpark(thread)

    /** Around [app] from the next frame (GuestShape.appOnRear), or the whole area for null. Any thread. */
    fun follow(app: GuestShape.Bounds?) { this.app = app }

    /** Something on the rear may have changed (a touch, a new guest): sample quickly again (StripColor.Pace). Any thread. */
    fun poke() { poked = true; pokedAt = now() }
    @Volatile private var poked = false

    /** Push a fresh volume fraction (0..1) immediately (e.g. while dragging or pressing keys). Any thread. */
    fun setVolume(fraction: Float, reveal: Boolean = true) {
        volumeTarget = fraction.coerceIn(0f, 1f)
        if (reveal) volumeRevealRequested = true
        volumePoked = true
        wakeWorker()
    }

    /** Mark whether the user is actively dragging the camera-strip volume bar. Any thread. */
    fun setVolumeDragging(dragging: Boolean) {
        volumeDragging = dragging
        if (dragging) {
            volumeRevealRequested = true
            volumePoked = true
        }
        wakeWorker()
    }

    /** Wake the sampler without doing an audio binder call on the caller's thread. */
    fun pokeVolume() {
        volumePoked = true
        wakeWorker()
    }

    /** How far the sheet is open: while it is open at all, no samples. Any thread. */
    fun sheetOpen(progress: Float) { sheet = progress }

    /** This frame's level, or null once faded out (and the thread forgotten). Under the lock. */
    @Synchronized
    private fun level(myGen: Int): Float? {
        if (gen != myGen) return null
        val now = now()
        if (fade.gone(now)) { thread = null; return null }
        return fade.level(now)
    }

    @Synchronized
    private fun wanted() = fade.shown

    private fun run(myGen: Int) {
        var sc: SurfaceControl? = null
        var surface: Surface? = null
        try {
            // The whole rear, in its own pixels: where the colour goes moves with the app.
            sc = ShellLayer.create("portal-strip", layerStack, ShellLayer.Z_STRIP, rear.widthPx, rear.heightPx, trusted = true, visible = false, alpha = 0f)
            surface = Surface(sc)
            currentLayer = sc
            val ease = StripColor.Ease()
            val volEase = CameraStripVolume.Ease(CameraStripVolume.EASE_MS)
            val visEase = CameraStripVolume.Ease(VIS_EASE_MS)
            var lastSeenVol: Float? = null
            var volShownUntil = 0L
            var ignorePollUntil = 0L
            var wasDragging = false
            var drawn: Int? = null
            var drawnAround: List<GuestShape.Bounds>? = null
            var drawnStripBg: Boolean? = null
            var drawnVol = -1f
            var drawnVis = -1f
            var drawnPercent = ""
            var drawnStyle = -1
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val strokeW = CameraStripVolume.strokePx(rear)
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.BUTT
                strokeJoin = Paint.Join.ROUND
                strokeWidth = strokeW
            }
            var appliedFace: PanelType.Face? = null
            val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                pctFace?.let {
                    it.set(this, 800)
                    appliedFace = it
                } ?: run {
                    typeface = runCatching { Typeface.create("sans-serif", Typeface.BOLD) }.getOrNull()
                    isFakeBoldText = true
                }
                fontFeatureSettings = "tnum"
            }
            val barPath = Path()
            val fillPath = Path()
            val pathMeasure = PathMeasure()
            var builtLensRight = -1
            var fadeShader: android.graphics.Shader? = null
            var fadeShaderRight = -1
            var fadeShaderColor = 0
            var hardware = true
            val badgeSlot = CameraStripVolume.badgeSlot(rear)
            var alpha = -1f
            var visibleLayer = false
            val pace = StripColor.Pace()
            var nextSample = now() + StripColor.FAST_MS
            var nextKeyboard = now()
            var nextVolume = now()
            var samples = 0
            var keyboardReads = 0
            while (!Thread.currentThread().isInterrupted) {
                val level = level(myGen) ?: break
                val now = now()
                val showStripBg = stripBackground && !dark
                if (resetVolume.getAndSet(false)) {
                    // A quick sleep/wake can reuse this thread before the fade completes.
                    lastSeenVol = null
                    volShownUntil = 0L
                    ignorePollUntil = 0L
                    wasDragging = false
                    nextVolume = now
                    visEase.at(0f, now, immediate = true)
                }
                // A poke brings the next sample forward to a quick one.
                if (poked) { poked = false; pace.poke(); nextSample = minOf(nextSample, now + StripColor.FAST_MS) }
                if (volumePoked) { volumePoked = false; nextVolume = now }
                if (showStripBg && now >= nextSample && wanted() && sheet <= 0f) {
                    val began = System.nanoTime()
                    val was = target
                    sample()?.let { target = it }
                    val took = (System.nanoTime() - began) / 1_000
                    // A few measured, then one now and then: the capture's cost, for the rate.
                    if (samples < 3 || samples % 120 == 0) Log.i(TAG, "camera strip: sampled in $took µs")
                    samples++
                    nextSample = now() + pace.next(changed = target != was)
                }
                if (showStripBg && now >= nextKeyboard && wanted() && sheet <= 0f) {
                    val read = keyboard()
                    val was = keyboardTop
                    read?.let { keyboardTop = it.takeIf { top -> top >= 0 } }
                    if (keyboardTop != was) Log.i(TAG, "camera strip: keyboard ${keyboardTop?.let { "from y $it" } ?: "gone"}")
                    if (keyboardReads++ < 3) Log.i(TAG, "camera strip: keyboard read $read")
                    // Quick for a while after a touch, which is what brings a keyboard up or down.
                    nextKeyboard = now() + if (now - pokedAt < KEYBOARD_QUICK_FOR_MS) KEYBOARD_QUICK_MS else KEYBOARD_SLOW_MS
                }
                val draggingNow = volumeDragging && !dark
                if (wasDragging && !draggingNow) {
                    ignorePollUntil = now + POLL_COOLDOWN_MS
                    lastSeenVol = volumeTarget
                }
                wasDragging = draggingNow
                if (volumeRevealRequested) {
                    volumeRevealRequested = false
                    lastSeenVol = volumeTarget
                    volShownUntil = now + VOLUME_HOLD_MS
                    ignorePollUntil = maxOf(ignorePollUntil, now + POLL_COOLDOWN_MS)
                }
                if (draggingNow) {
                    volShownUntil = now + VOLUME_HOLD_MS
                    lastSeenVol = volumeTarget
                } else if (now >= nextVolume && wanted() && !dark && now >= ignorePollUntil) {
                    volume()?.let { read ->
                        val clamped = read.coerceIn(0f, 1f)
                        val previous = lastSeenVol
                        if (previous == null || abs(clamped - previous) > 0.002f) {
                            lastSeenVol = clamped
                            if (!volumeDragging && !volumeRevealRequested) volumeTarget = clamped
                            if (previous != null) volShownUntil = now + VOLUME_HOLD_MS
                        }
                    }
                    nextVolume = now + VOLUME_POLL_MS
                }
                val color = if (showStripBg) ease.at(target, now) else BLACK
                val vol = volEase.at(volumeTarget, now, immediate = draggingNow)
                val wantVolVisible = !dark && (draggingNow || now < volShownUntil)
                val volVis = visEase.at(if (wantVolVisible) 1f else 0f, now, immediate = draggingNow && wantVolVisible)
                val pctText = CameraStripVolume.formatPercent(if (draggingNow) volumeTarget else vol)
                val appBounds = if (showStripBg) (app ?: GuestShape.appArea(rear)) else GuestShape.Bounds(rear.cutoutPx, 0, rear.widthPx, rear.heightPx)
                val around = if (showStripBg) StripColor.around(rear, appBounds, keyboardTop) else emptyList()
                val lensRight = if (showStripBg) minOf(rear.cutoutPx, appBounds.left) else rear.cutoutPx
                val curStyle = styleVersion
                val volChanged = volVis > 0.002f && (abs(vol - drawnVol) > 0.001f || pctText != drawnPercent || curStyle != drawnStyle)
                val visChanged = abs(volVis - drawnVis) > 0.002f || (volVis <= 0.002f && drawnVis > 0.002f)
                val bgChanged = showStripBg != drawnStripBg || (showStripBg && (color != drawn || around != drawnAround))
                val needDraw = bgChanged || volChanged || visChanged
                if (needDraw) {
                    if (lensRight != builtLensRight && lensRight > 0) {
                        CameraStripVolume.buildBarPath(rear, lensRight, barPath)
                        pathMeasure.setPath(barPath, false)
                        builtLensRight = lensRight
                    }
                    val c = if (hardware) {
                        try {
                            surface.lockHardwareCanvas()
                        } catch (e: Throwable) {
                            Log.w(TAG, "camera strip: hardware canvas refused (${e.message}); software")
                            hardware = false
                            surface.lockCanvas(null)
                        }
                    } else surface.lockCanvas(null)
                    try {
                        c.drawColor(0, PorterDuff.Mode.CLEAR)
                        // Keep the camera strip and letterbox bars matched to the guest app's sampled edge color.
                        if (showStripBg) {
                            paint.shader = null
                            paint.color = color
                            for (b in around) {
                                c.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), paint)
                            }
                        }
                        if (lensRight > 0 && volVis > 0.002f) {
                            val glassMode = useGlassBar
                            val material = currentMaterial
                            val lineColor = CameraStripVolume.lineColor(glassMode, material.primary)
                            val trackCol = CameraStripVolume.trackColor(lineColor)
                            if (fadeShader == null || fadeShaderRight != lensRight || fadeShaderColor != lineColor) {
                                fadeShader = CameraStripVolume.edgeFadeShader(rear, lensRight, lineColor)
                                fadeShaderRight = lensRight
                                fadeShaderColor = lineColor
                            }
                            barPaint.shader = fadeShader
                            c.save()
                            c.clipRect(0f, 0f, lensRight.toFloat(), rear.heightPx.toFloat())
                            val fadeLayer = if (volVis < 0.996f) {
                                c.saveLayerAlpha(0f, 0f, lensRight.toFloat(), rear.heightPx.toFloat(), (volVis * 255f).roundToInt().coerceIn(0, 255))
                            } else -1
                            // Full-length thin curved track hugging the outer edge, square ends flush against x = lensRight.
                            barPaint.color = trackCol
                            c.drawPath(barPath, barPaint)
                            // One physical-pixel stroke for every straight and curved segment.
                            // No refraction or second rim that changes the apparent thickness.
                            val totalLen = pathMeasure.length
                            if (vol > 0.002f && totalLen > 0f) {
                                fillPath.reset()
                                if (pathMeasure.getSegment(0f, totalLen * vol.coerceIn(0f, 1f), fillPath, true)) {
                                    barPaint.color = lineColor
                                    c.drawPath(fillPath, barPaint)
                                }
                            }
                            // Bigger, extra-bold volume % readout in the middle-left gap between the two camera lenses.
                            val wantedFace = pctFace
                            if (wantedFace != null && wantedFace != appliedFace) {
                                wantedFace.set(pctPaint, 800)
                                pctPaint.isFakeBoldText = false
                                appliedFace = wantedFace
                            }
                            val baseSz = (badgeSlot.radiusY * 1.05f).coerceIn(26f, 44f)
                            pctPaint.textSize = if (pctText.length >= 4) baseSz * 0.78f else baseSz
                            pctPaint.color = lineColor
                            if (!showStripBg) {
                                pctPaint.setShadowLayer(6f, 0f, 1.5f, 0xA0000000.toInt())
                            } else {
                                pctPaint.clearShadowLayer()
                            }
                            val fm = pctPaint.fontMetrics
                            val baseline = badgeSlot.cy - (fm.ascent + fm.descent) * 0.5f
                            c.drawText(pctText, badgeSlot.cx, baseline, pctPaint)
                            if (fadeLayer >= 0) c.restoreToCount(fadeLayer)
                            c.restore()
                        }
                    } finally { surface.unlockCanvasAndPost(c) }
                    drawn = color
                    drawnAround = around
                    drawnStripBg = showStripBg
                    drawnVol = vol
                    drawnVis = volVis
                    drawnPercent = pctText
                    drawnStyle = curStyle
                }
                val wantLayerVisible = !dark && level > 0f && (showStripBg || volVis > 0.002f)
                val targetAlpha = if (wantLayerVisible) level else 0f
                if (targetAlpha != alpha || wantLayerVisible != visibleLayer) {
                    // Hidden whenever overlay is idle (zero SurfaceFlinger composition cost).
                    SurfaceControl.Transaction().use { it.setAlpha(sc, targetAlpha).setVisibility(sc, wantLayerVisible).apply() }
                    alpha = targetAlpha
                    visibleLayer = wantLayerVisible
                }
                // Frames while it fades, color-eases, or volume-eases; otherwise sleep until the next poll.
                val busy = level < 1f || (showStripBg && !ease.settled(now)) || !volEase.settled(now) || !visEase.settled(now) || volumePoked || draggingNow
                val nextHide = if (volShownUntil > now) volShownUntil else Long.MAX_VALUE
                // Deadlines of suspended samples stay in the past. Using them here woke
                // the worker every millisecond for the entire time the drawer was open.
                val backgroundDue = if (showStripBg && sheet <= 0f) minOf(nextSample, nextKeyboard) else Long.MAX_VALUE
                val volumeDue = if (!dark) maxOf(nextVolume, ignorePollUntil) else Long.MAX_VALUE
                val nextPoll = minOf(backgroundDue, volumeDue, nextHide)
                if (busy) Thread.sleep(FRAME_MS)
                else java.util.concurrent.locks.LockSupport.parkNanos(minOf(IDLE_MS, maxOf(nextPoll - now(), 1L)) * 1_000_000L)
            }
        } catch (_: InterruptedException) {
        } catch (e: ShellLayer.Untrusted) {
            failedAt = System.nanoTime()
            Log.w(TAG, "camera strip: not shown, no trusted overlay: ${e.message}")
        } catch (e: Throwable) {
            failedAt = System.nanoTime()
            Log.w(TAG, "camera strip stopped: ${e.message}")
        } finally {
            if (currentLayer === sc) currentLayer = null
            runCatching { surface?.release() }
            ShellLayer.remove(sc)
            synchronized(this) { if (gen == myGen && thread === Thread.currentThread()) thread = null }
        }
    }

    companion object {
        private const val TAG = "NewRearUiRear"
        private const val BLACK = 0xFF000000.toInt()
        private const val FRAME_MS = 8L
        private const val VIS_EASE_MS = 100L
        /** Never asleep longer than this, so a hide or a show is seen within it. */
        private const val IDLE_MS = 90L
        private const val RETRY_NS = 30_000_000_000L
        /** Keyboard reads this often for [KEYBOARD_QUICK_FOR_MS] after a touch; [KEYBOARD_SLOW_MS] otherwise. */
        private const val KEYBOARD_QUICK_MS = 80L
        private const val KEYBOARD_QUICK_FOR_MS = 2_500L
        private const val KEYBOARD_SLOW_MS = 1_000L
        /** Poll media volume this often while active so external hardware/BT changes stay in sync. */
        private const val VOLUME_POLL_MS = 90L
        /** Ignore OS volume poll briefly after a smooth finger drag ends so steps don't snap back. */
        private const val POLL_COOLDOWN_MS = 240L
        /** Keep the curved volume bar + % visible this long after the last volume change before fading out. */
        private const val VOLUME_HOLD_MS = 1_600L

        private fun now() = android.os.SystemClock.uptimeMillis()
    }
}
