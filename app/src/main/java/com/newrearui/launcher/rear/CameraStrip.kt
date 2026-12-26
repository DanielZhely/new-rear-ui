package com.newrearui.launcher.rear

import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.RecordingCanvas
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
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
    /** Visual style of the curved volume bar: real Glass (when theme.isGlass && glassEnabled) or Material You. */
    @Volatile private var useGlassBar = true
    @Volatile private var currentGlassStyle: GlassStyle? = null
    @Volatile private var currentMaterial: MaterialYouPalette = MaterialYouPalette()
    @Volatile private var styleVersion = 0

    /** Update whether the curved volume bar uses Glass or Material styling. Any thread. */
    fun theme(theme: PanelTheme, glassStyle: GlassStyle?, materialYou: MaterialYouPalette, glassEnabled: Boolean) {
        val nextGlass = theme.isGlass && glassEnabled
        if (nextGlass != useGlassBar || glassStyle != currentGlassStyle || materialYou != currentMaterial) {
            useGlassBar = nextGlass
            currentGlassStyle = glassStyle
            currentMaterial = materialYou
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
        if (thread?.isAlive == true) return
        if (failedAt != 0L && System.nanoTime() - failedAt < RETRY_NS) return
        val myGen = ++gen
        thread = Thread({ run(myGen) }, "portal-strip").apply { isDaemon = true; start() }
    }

    /** Fades out; gone once faded. */
    @Synchronized
    fun hide() = fade.hide(now())

    /** Around [app] from the next frame (GuestShape.appOnRear), or the whole area for null. Any thread. */
    fun follow(app: GuestShape.Bounds?) { this.app = app }

    /** Something on the rear may have changed (a touch, a new guest): sample quickly again (StripColor.Pace). Any thread. */
    fun poke() { poked = true; pokedAt = now() }
    @Volatile private var poked = false

    /** Push a fresh volume fraction (0..1) immediately (e.g. while dragging the camera strip). Any thread. */
    fun setVolume(fraction: Float, reveal: Boolean = true) {
        volumeTarget = fraction.coerceIn(0f, 1f)
        if (reveal) volumeRevealRequested = true
        volumePoked = true
    }

    /** Mark whether the user is actively dragging the camera-strip volume bar. Any thread. */
    fun setVolumeDragging(dragging: Boolean) {
        volumeDragging = dragging
        if (dragging) {
            volumeRevealRequested = true
            volumePoked = true
        }
    }

    /** Request an immediate volume re-read on the next frame (without revealing unless volume changed). Any thread. */
    fun pokeVolume() { volumePoked = true }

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
            val volEase = CameraStripVolume.Ease()
            val visEase = CameraStripVolume.Ease()
            volume()?.let { volumeTarget = it.coerceIn(0f, 1f) }
            var lastSeenVol = volumeTarget
            var volShownUntil = 0L
            var drawn: Int? = null
            var drawnAround: List<GuestShape.Bounds>? = null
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
            val glassRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.BUTT
                strokeJoin = Paint.Join.ROUND
                strokeWidth = (1.6f * minOf(rear.fitX, rear.fitY)).coerceAtLeast(1.2f)
            }
            val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                typeface = if (android.os.Build.VERSION.SDK_INT >= 28) {
                    Typeface.create(Typeface.SANS_SERIF, 800, false)
                } else {
                    Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }
                fontFeatureSettings = "tnum"
            }
            val barPath = Path()
            val fillPath = Path()
            val fillOutlinePath = Path()
            val pathMeasure = PathMeasure()
            val glassPainter = GlassPainter()
            val backdropNode = RenderNode("camera-strip-backdrop")
            val stripRect = RectF()
            var builtLensRight = -1
            var hardware = true
            val badgeSlot = CameraStripVolume.badgeSlot(rear)
            var alpha = -1f
            val pace = StripColor.Pace()
            var nextSample = now() + StripColor.FAST_MS
            var nextKeyboard = now()
            var nextVolume = now()
            var samples = 0
            var keyboardReads = 0
            while (!Thread.currentThread().isInterrupted) {
                val level = level(myGen) ?: break
                val now = now()
                // A poke brings the next sample forward to a quick one.
                if (poked) { poked = false; pace.poke(); nextSample = minOf(nextSample, now + StripColor.FAST_MS) }
                if (volumePoked) { volumePoked = false; nextVolume = now }
                if (now >= nextSample && wanted() && !dark && sheet <= 0f) {
                    val began = System.nanoTime()
                    val was = target
                    sample()?.let { target = it }
                    val took = (System.nanoTime() - began) / 1_000
                    // A few measured, then one now and then: the capture's cost, for the rate.
                    if (samples < 3 || samples % 120 == 0) Log.i(TAG, "camera strip: sampled in $took µs")
                    samples++
                    nextSample = now() + pace.next(changed = target != was)
                }
                if (now >= nextKeyboard && wanted() && !dark && sheet <= 0f) {
                    val read = keyboard()
                    val was = keyboardTop
                    read?.let { keyboardTop = it.takeIf { top -> top >= 0 } }
                    if (keyboardTop != was) Log.i(TAG, "camera strip: keyboard ${keyboardTop?.let { "from y $it" } ?: "gone"}")
                    if (keyboardReads++ < 3) Log.i(TAG, "camera strip: keyboard read $read")
                    // Quick for a while after a touch, which is what brings a keyboard up or down.
                    nextKeyboard = now() + if (now - pokedAt < KEYBOARD_QUICK_FOR_MS) KEYBOARD_QUICK_MS else KEYBOARD_SLOW_MS
                }
                if (now >= nextVolume && wanted() && !dark) {
                    volume()?.let { read ->
                        val clamped = read.coerceIn(0f, 1f)
                        if (abs(clamped - lastSeenVol) > 0.002f) {
                            lastSeenVol = clamped
                            volumeTarget = clamped
                            volShownUntil = now + VOLUME_HOLD_MS
                        }
                    }
                    nextVolume = now + VOLUME_POLL_MS
                }
                if (volumeRevealRequested) {
                    volumeRevealRequested = false
                    lastSeenVol = volumeTarget
                    volShownUntil = now + VOLUME_HOLD_MS
                }
                if (volumeDragging) {
                    volShownUntil = now + VOLUME_HOLD_MS
                }
                val color = ease.at(target, now)
                val vol = volEase.at(volumeTarget, now)
                val wantVolVisible = volumeDragging || now < volShownUntil
                val volVis = visEase.at(if (wantVolVisible) 1f else 0f, now)
                val pctText = CameraStripVolume.formatPercent(volumeTarget)
                val appBounds = app ?: GuestShape.appArea(rear)
                val around = StripColor.around(rear, appBounds, keyboardTop)
                val lensRight = minOf(rear.cutoutPx, appBounds.left)
                val curStyle = styleVersion
                val volChanged = volVis > 0.002f && (abs(vol - drawnVol) > 0.001f || pctText != drawnPercent || curStyle != drawnStyle)
                val visChanged = abs(volVis - drawnVis) > 0.002f
                if (color != drawn || around != drawnAround || volChanged || visChanged) {
                    if (lensRight != builtLensRight && lensRight > 0) {
                        CameraStripVolume.buildBarPath(rear, lensRight, barPath)
                        pathMeasure.setPath(barPath, false)
                        stripRect.set(0f, 0f, lensRight.toFloat(), rear.heightPx.toFloat())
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
                        paint.shader = null
                        paint.color = color
                        for (b in around) {
                            c.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), paint)
                        }
                        if (lensRight > 0 && volVis > 0.002f) {
                            val glassMode = useGlassBar
                            val gs = currentGlassStyle
                            val material = currentMaterial
                            val trackCol = CameraStripVolume.trackColorForBackground(color)
                            c.save()
                            c.clipRect(0f, 0f, lensRight.toFloat(), rear.heightPx.toFloat())
                            val fadeLayer = if (volVis < 0.996f) {
                                c.saveLayerAlpha(0f, 0f, lensRight.toFloat(), rear.heightPx.toFloat(), (volVis * 255f).roundToInt().coerceIn(0, 255))
                            } else -1
                            // Full-length thin curved track hugging the outer edge, square ends flush against x = lensRight.
                            barPaint.color = trackCol
                            c.drawPath(barPath, barPaint)
                            // Filled curved volume line: real Liquid Glass (GlassPainter) or Material You primary color.
                            val totalLen = pathMeasure.length
                            if (vol > 0.002f && totalLen > 0f) {
                                fillPath.reset()
                                if (pathMeasure.getSegment(0f, totalLen * vol.coerceIn(0f, 1f), fillPath, true)) {
                                    var drewRealGlass = false
                                    if (glassMode && c is RecordingCanvas) {
                                        fillOutlinePath.reset()
                                        barPaint.getFillPath(fillPath, fillOutlinePath)
                                        val resolvedGs = gs ?: GlassStyle.DEFAULT
                                        val customTint = gs != null && (gs.color and 0x00FFFFFF) != 0x00FFFFFF
                                        val opqAlpha = ((0.28f + 0.56f * resolvedGs.opaqueness.coerceIn(0f, 1f)) * 255f).roundToInt().coerceIn(72, 224)
                                        val tintRgb = if (customTint) (gs!!.color and 0x00FFFFFF)
                                            else if (CameraStripVolume.luminance(color) >= 0.52f) 0x0010141C
                                            else 0x00FFFFFF
                                        val glassTint = (opqAlpha shl 24) or tintRgb
                                        // Record a real backdrop RenderNode so GlassPainter blurs, refracts, and disperses it.
                                        val bw = lensRight.coerceAtLeast(1)
                                        val bh = rear.heightPx.coerceAtLeast(1)
                                        backdropNode.setPosition(0, 0, bw, bh)
                                        val bg = backdropNode.beginRecording(bw, bh)
                                        try {
                                            paint.shader = LinearGradient(
                                                0f, 0f, bw.toFloat(), bh.toFloat(),
                                                intArrayOf(
                                                    CameraStripVolume.barColor(color),
                                                    color,
                                                    CameraStripVolume.barColor(color),
                                                ),
                                                floatArrayOf(0f, 0.5f, 1f),
                                                Shader.TileMode.CLAMP,
                                            )
                                            bg.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), paint)
                                            paint.shader = null
                                        } finally {
                                            backdropNode.endRecording()
                                        }
                                        val cornerR = (rear.cornerPx.toFloat() - strokeW * 0.5f).coerceAtLeast(12f)
                                        synchronized(ShellOverlay.DRAW) {
                                            glassPainter.configure(resolvedGs)
                                            glassPainter.beginFrame(rear.widthPx, rear.heightPx)
                                            drewRealGlass = glassPainter.drawPane(
                                                canvas = c,
                                                rect = stripRect,
                                                radius = cornerR,
                                                tint = glassTint,
                                                shape = fillOutlinePath,
                                                refract = true,
                                                rim = false,
                                                source = backdropNode,
                                                held = true,
                                                local = true,
                                            )
                                        }
                                        if (drewRealGlass) {
                                            val outlineA = (resolvedGs.outline.coerceIn(0f, 2f) * 90f).roundToInt().coerceIn(36, 180)
                                            val outlineRgb = if (CameraStripVolume.luminance(color) >= 0.52f && (resolvedGs.outlineColor and 0x00FFFFFF) == 0x00FFFFFF) {
                                                0x00000000
                                            } else (resolvedGs.outlineColor and 0x00FFFFFF)
                                            glassRimPaint.color = (outlineA shl 24) or outlineRgb
                                            c.drawPath(fillOutlinePath, glassRimPaint)
                                        }
                                    }
                                    if (!drewRealGlass) {
                                        // Material You primary color (or clean fallback when software canvas).
                                        barPaint.color = if (glassMode) {
                                            val resolvedGs = gs ?: GlassStyle.DEFAULT
                                            val a = ((0.48f + 0.40f * resolvedGs.opaqueness.coerceIn(0f, 1f)) * 255f).roundToInt().coerceIn(110, 230)
                                            (a shl 24) or (CameraStripVolume.barColor(color) and 0x00FFFFFF)
                                        } else {
                                            material.primary
                                        }
                                        c.drawPath(fillPath, barPaint)
                                    }
                                }
                            }
                            // Bigger, extra-bold volume % readout in the middle-right gap between the two camera lenses.
                            val baseSz = (badgeSlot.radiusY * 1.05f).coerceIn(26f, 44f)
                            pctPaint.textSize = if (pctText.length >= 4) baseSz * 0.78f else baseSz
                            pctPaint.color = if (!glassMode && CameraStripVolume.luminance(color) < 0.35f) {
                                material.primary
                            } else {
                                CameraStripVolume.contrastTextColor(color)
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
                    drawnVol = vol
                    drawnVis = volVis
                    drawnPercent = pctText
                    drawnStyle = curStyle
                }
                if (level != alpha) {
                    // Hidden, not only clear, while it shows nothing (ShellLayer).
                    SurfaceControl.Transaction().use { it.setAlpha(sc, level).setVisibility(sc, level > 0f).apply() }
                    alpha = level
                }
                // Frames while it fades, color-eases, or volume-eases; otherwise sleep until the next poll.
                val busy = level < 1f || !ease.settled(now) || !volEase.settled(now) || !visEase.settled(now) || volumePoked || volumeDragging
                val nextHide = if (volShownUntil > now) volShownUntil else Long.MAX_VALUE
                val nextPoll = minOf(minOf(nextSample, nextKeyboard), minOf(nextVolume, nextHide))
                Thread.sleep(if (busy) FRAME_MS else minOf(IDLE_MS, maxOf(nextPoll - now(), 1L)))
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
        private const val FRAME_MS = 16L
        /** Never asleep longer than this, so a hide or a show is seen within it. */
        private const val IDLE_MS = 100L
        private const val RETRY_NS = 30_000_000_000L
        /** Keyboard reads this often for [KEYBOARD_QUICK_FOR_MS] after a touch; [KEYBOARD_SLOW_MS] otherwise. */
        private const val KEYBOARD_QUICK_MS = 80L
        private const val KEYBOARD_QUICK_FOR_MS = 2_500L
        private const val KEYBOARD_SLOW_MS = 1_000L
        /** Poll media volume this often while the camera strip is visible so hardware keys stay in sync. */
        private const val VOLUME_POLL_MS = 120L
        /** Keep the curved volume bar + % visible this long after the last volume change before fading out. */
        private const val VOLUME_HOLD_MS = 1_600L

        private fun now() = android.os.SystemClock.uptimeMillis()
    }
}
