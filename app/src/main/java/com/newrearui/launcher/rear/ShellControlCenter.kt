package com.newrearui.launcher.rear

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import com.newrearui.launcher.data.GlassElementOverride
import com.newrearui.launcher.data.GlassStyle
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The back's control centre over a GUEST, drawn and driven by the shell service: pulled down
 * from the top edge over whatever app is on the rear, looking and behaving as the panel's
 * own (RearDialView, which keeps it over our panel). Its sheet is a ShellOverlay, as the
 * portal sheet's is — the live blur and dim, the blocker while it is up — and what is on it
 * is ControlCenterPainter's, the panel's drawing; its state is a ControlCenterModel.
 *
 * TOUCHES come from the service's raw touch reader ([touch]), which hands over every event
 * with what EdgeGestures made of it. The top-edge pull (EdgeGestures' TopPull*) opens it
 * when the service says it may ([touch]'s opens: a guest on top, no portal sheet). Once it
 * is down at all, every finger that lands is its own (ControlCenterFinger): the cell, the
 * button, the tiles, a drag up to shut it, and the right edge's Back, which shuts it rather
 * than going back in the guest. The service's own reading of those fingers is dropped, but
 * for the endings of a gesture of its own that never lifted.
 *
 * WHAT IT DOES: the brightness and automatic mode it sets itself, through [rear] (the
 * service's own setRearBrightness / setRearAutoBrightness), on a worker, a drag's writes no
 * more often than ControlCenter.SEND_MS and only the latest; the brightness is read as it
 * opens, and every second while it is open (automatic changes it). The tiles are the app's:
 * a tap goes out by [events] (IRearEvents.onQuick) and the states come back by
 * [quickStates]; opening asks for them (onControlCenterOpening).
 *
 * THREADING. [lock] guards the model and the flags. [touch] runs on the reader thread
 * (under the service's sheet lock); the overlay's render thread reads the model under
 * [lock] once a frame; [clock], one thread, runs the overlay's begin()/end() in the order
 * asked, so the reader never waits for a render thread's join; [io] runs the commands.
 *
 * @param layerStack the rear display's layer stack, asked once, when the sheet is first made.
 * @param geometry the rear display as it is (RearGeometry), asked then too: the sheet's size and scale.
 * @param onProgress how far it is drawn open, each frame, and 0 once down (the portal frame
 *   fades under it: PortalFrame.controlCenterOpen).
 */
class ShellControlCenter(
    private val layerStack: () -> Int,
    private val geometry: () -> RearGeometry,
    private val rear: Rear,
    private val events: () -> com.newrearui.launcher.IRearEvents?,
    private val onProgress: (Float) -> Unit,
    /** The back's lock is on (BackLock): its switches held. Read at every frame and touch. */
    private val locked: () -> Boolean = { false },
    /** A held switch was tapped: ask for the code. */
    private val onLocked: () -> Unit = {},
    /** The screenshot or recording tile ([record]) tapped: the shell captures the back. */
    private val onCapture: (record: Boolean) -> Unit = {},
    /** Brightness drag attempted while auto-brightness is on. */
    private val onAutoBlocked: () -> Unit = {},
    /** The back is being recorded: the recording tile lit. */
    private val recording: () -> Boolean = { false },
    /** Tactile feedback for pulls, toggles, detents, and brightness steps. */
    private val onHaptic: (HapticCue) -> Unit = {},
) {

    /** The rear's brightness, as the service reads and writes it. Called on [io]. */
    interface Rear {
        /** 1 to 255; -1 when it cannot be read. */
        fun brightness(): Int
        fun auto(): Boolean
        fun setBrightness(value: Int)
        fun setAuto(on: Boolean)
    }

    private val lock = Any()
    private val model = ControlCenterModel()
    private val brightSteps = RearHaptics.StepTracker()
    private val openLatch = RearHaptics.ThresholdLatch(0.55f, 0.25f)
    /** Hit-tested right of this rear's own lenses, where it is drawn (ControlCenterLayout). */
    private val finger = ControlCenterFinger { x, y -> ControlCenterLayout.hit(x, y, geometry().cutoutUnits) }
    /** The finger down now is the control centre's. Under [lock]. */
    private var owns = false
    /** Where the latest finger landed, for the opening pull. Under [lock]. */
    private var downY = 0f
    /** Asked up (begin queued or done) and not yet ended. Under [lock]. */
    @Volatile private var up = false

    /** Up, or on its way: for the touch reader to read with no lock (a private display's fingers stop). */
    val isUp: Boolean get() = up

    @Volatile var swapTopPulls = false
    @Volatile var onSwitchToNotices: ((Float) -> Unit)? = null
    /** begin() queued on [clock] and not yet run. Under [lock]. */
    private var beginPending = false
    /** Its sheet, made with the face (off the touch reader: the layer stack is a dumpsys). */
    @Volatile private var overlay: ShellOverlay? = null
    private val making = Any()
    @Volatile private var face: PanelType.Face? = null
    private class Look(
        val theme: PanelTheme,
        val style: GlassStyle?,
        val palette: MaterialYouPalette,
        val primaryTile: String = PanelConfig.QUICK_TILE_SILENT,
        val glassEnabled: Boolean = true,
        val seeThrough: Boolean = false,
        val elements: Map<String, GlassElementOverride> = emptyMap(),
        val hyperOsLook: Boolean = false,
    )
    @Volatile private var look = Look(PanelTheme.GLASS, null, MaterialYouPalette.DEFAULT)
    /** The panel's background (PanelConfig.background): a flat button's mark and the cell's ground under ORIGINAL. */
    @Volatile private var background = 0xFF000000.toInt()
    private var shutCheck: ScheduledFuture<*>? = null
    private var reads: ScheduledFuture<*>? = null
    /** The latest brightness a drag asked for, written by [io]; -1 none pending. */
    private val pendingBrightness = AtomicInteger(-1)

    private val clock: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "control-centre-clock").apply { isDaemon = true }
    }
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "control-centre-io").apply { isDaemon = true } }

    /**
     * The panel's face (ShellFont.face), for the A and the figure; nothing opens before it is
     * known. The first one makes the sheet, on the caller's thread (the service's sheet-making,
     * off the touch reader).
     */
    fun face(f: PanelType.Face) {
        face = f
        overlayOrNull()?.changed()
    }

    /** The panel's theme, Glass settings' style (as the portal sheet takes them), palette and background. */
    fun theme(
        theme: PanelTheme,
        style: GlassStyle?,
        background: Int,
        palette: MaterialYouPalette = MaterialYouPalette.DEFAULT,
        primaryTile: String = PanelConfig.QUICK_TILE_SILENT,
        glassEnabled: Boolean = true,
        seeThrough: Boolean = false,
        elements: Map<String, GlassElementOverride> = emptyMap(),
        hyperOsLook: Boolean = false,
    ) {
        look = Look(theme, style, palette, primaryTile, glassEnabled, seeThrough, elements, hyperOsLook)
        this.background = background
        overlay?.changed()
    }

    /** The tiles' states as the app has them (IRearService.setQuickStates). Any thread. */
    fun quickStates(states: BooleanArray, reachable: Boolean) {
        synchronized(lock) { model.quickStates(states, reachable, SystemClock.uptimeMillis()) }
        overlay?.changed()
    }

    /** Down at all, or being pulled: a finger landing now would be its own. Any thread. */
    val shown: Boolean get() = synchronized(lock) { up && model.shown(SystemClock.uptimeMillis()) }

    /**
     * One raw touch [e], with what EdgeGestures made of it ([actions]). Takes what is its own
     * — the top pull, every finger while it is shown — and returns the rest for the service;
     * of a finger of its own only the endings of a gesture that never lifted go back
     * (PullEnd, SlideEnd, Cancel: the portal sheet's, harmless when it is down). [opens] says
     * whether a pull may open it now (a guest on top, no portal sheet); asked on this thread.
     */
    private var switchTapPending = false
    private var switchDownX = 0f
    private var switchDownY = 0f
    private var switchDownAt = 0L

    fun touch(e: RearTouches.Event, actions: List<EdgeGestures.Action>, opens: () -> Boolean): List<EdgeGestures.Action> {
        val effects = ArrayList<ControlCenterModel.Effect>()
        val rest = ArrayList<EdgeGestures.Action>()
        var begin = false
        synchronized(lock) {
            val now = e.atMs
            if (e is RearTouches.Down) {
                downY = e.y
                brightSteps.reset()
                if (!up) openLatch.reset()
                // Its layers went (the render loop died): nothing shows, so nothing is held.
                if (up && !beginPending && overlay?.up != true) {
                    Log.w(TAG, "control centre: its layers are gone — shut")
                    up = false; model.reset(); stopTimers()
                }
                val switching = up && model.shown(now) && NoticeShade.startsPull(e.x, e.y, geometry().cutoutUnits, swapped = swapTopPulls)
                switchTapPending = switching
                if (switching) {
                    switchDownX = e.x; switchDownY = e.y; switchDownAt = now
                }
                owns = up && model.shown(now) && !switching
                finger.switchDir = if (swapTopPulls) -1f else 1f
            }
            for (a in actions) when (a) {
                // Up but shut (its layers about to go): pulled again, it comes back on them.
                is EdgeGestures.Action.TopPullStart -> {
                    switchTapPending = false
                    if (!owns && opens() && overlay != null && face != null) {
                        model.beginPull(downY, a.y, now)
                        if (!up) { up = true; begin = true; beginPending = true }
                    }
                }
                is EdgeGestures.Action.TopPullMove -> {
                    switchTapPending = false
                    model.movePull(a.y, now)
                }
                is EdgeGestures.Action.TopPullEnd -> effects += model.endPull(a.y, now)
                is EdgeGestures.Action.PullEnd, is EdgeGestures.Action.SlideEnd, EdgeGestures.Action.Cancel -> {
                    if (a == EdgeGestures.Action.Cancel) switchTapPending = false
                    rest += a
                }
                else -> if (!owns) rest += a
            }
            model.locked = locked()
            if (owns) {
                for (f in finger.feed(e)) effects += model.finger(f, now)
            } else if (e is RearTouches.Up && switchTapPending && up && model.shown(now)) {
                switchTapPending = false
                if (kotlin.math.hypot((e.x - switchDownX).toDouble(), (e.y - switchDownY).toDouble()) <= 24.0) {
                    for (f in finger.feed(RearTouches.Down(switchDownX, switchDownY, switchDownAt))) effects += model.finger(f, switchDownAt)
                    for (f in finger.feed(e)) effects += model.finger(f, now)
                }
            }
        }
        if (begin) open()
        val openProg = synchronized(lock) { if (up) model.progress(e.atMs) else 0f }
        if (synchronized(lock) { up }) {
            if (openLatch.update(openProg)) onHaptic(HapticCue.TICK)
            overlay?.changed()
        }
        effects.forEach(::carryOut)
        return rest
    }

    fun openBySlide(dir: Float) {
        var begin = false
        var target: ShellOverlay? = null
        synchronized(lock) {
            if (face == null) return
            val o = overlay ?: overlayOrNull() ?: return
            target = o
            model.locked = locked()
            model.slideIn(dir, SystemClock.uptimeMillis())
            if (!up || o.up != true) { up = true; begin = true; beginPending = true }
        }
        if (begin) open()
        target?.changed()
    }

    /**
     * Shut at once, no settle (the rear is going dark, the touch reader stopped, the service
     * is going). [sync]: the layers go on this thread (destroy, which exits next).
     */
    /** The back's lock came on or went: drawn again now, its held switches faint or not. */
    fun lockChanged() {
        overlay?.changed()
    }

    fun closeNow(why: String, sync: Boolean = false) {
        val o = synchronized(lock) {
            if (!up) return
            Log.i(TAG, "control centre: shut — $why")
            up = false
            model.reset()
            stopTimers()
            overlay
        } ?: return
        if (sync) runCatching { o.end() } else runCatching { clock.execute { runCatching { o.end() } } }
    }

    /** The pull began: the sheet up on [clock], and the brightness and the tiles asked for. */
    private fun open() {
        val o = overlay
        if (o == null) { synchronized(lock) { up = false; beginPending = false; model.reset() }; return }
        val queued = runCatching {
            clock.execute {
                val ok = synchronized(lock) { up } && runCatching { o.begin() }.getOrElse {
                    Log.w(TAG, "control centre: begin threw: ${it.message}"); false
                }
                synchronized(lock) {
                    beginPending = false
                    if (!ok) {
                        if (up) Log.i(TAG, "control centre: could not come up — the pull does nothing")
                        up = false; model.reset(); stopTimers()
                    }
                }
                if (!ok) runCatching { o.end() }
            }
        }.isSuccess
        if (!queued) { synchronized(lock) { up = false; beginPending = false; model.reset() }; return }
        runCatching { events()?.onControlCenterOpening() }
        read()
        synchronized(lock) {
            reads?.cancel(false)
            reads = runCatching { clock.scheduleAtFixedRate({ if (synchronized(lock) { up }) read() }, READ_EVERY_MS, READ_EVERY_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }
    }

    /** Its sheet, made once; null if it cannot be (tried again with the next face). */
    private fun overlayOrNull(): ShellOverlay? {
        overlay?.let { return it }
        synchronized(making) {
            overlay?.let { return it }
            val made = runCatching { ShellOverlay(layerStack(), geometry(), "control-centre", "control centre", Drawing(), z = ShellLayer.Z_PANES, captureBackdrop = true) }
                .onFailure { Log.w(TAG, "control centre: no sheet: ${it.message}") }.getOrNull() ?: return null
            made.onProgress = onProgress
            overlay = made
            return made
        }
    }

    /** The brightness and its mode, read on [io] and handed to the model. */
    private fun read() {
        runCatching {
            io.execute {
                val value = runCatching { rear.brightness() }.getOrDefault(-1)
                val auto = runCatching { rear.auto() }.getOrDefault(false)
                synchronized(lock) { model.reading(value, auto, SystemClock.uptimeMillis()) }
                overlay?.changed()
            }
        }
    }

    private fun carryOut(effect: ControlCenterModel.Effect) {
        when (effect) {
            is ControlCenterModel.Effect.Brightness -> {
                if (brightSteps.crossedFraction((effect.value - 1) / 254f, steps = 14)) {
                    onHaptic(HapticCue.TICK)
                }
                // Only the newest is worth writing: the worker writes whatever is latest when it gets to it.
                pendingBrightness.set(effect.value)
                runCatching {
                    io.execute {
                        val v = pendingBrightness.getAndSet(-1)
                        if (v in 1..255) runCatching { rear.setBrightness(v) }.onFailure { Log.w(TAG, "control centre: brightness: ${it.message}") }
                    }
                }
            }
            is ControlCenterModel.Effect.Auto -> {
                onHaptic(HapticCue.CLICK)
                runCatching {
                    io.execute {
                        runCatching { rear.setAuto(effect.on) }.onFailure { Log.w(TAG, "control centre: automatic: ${it.message}") }
                    }
                    // The level automatic picks shows a moment later.
                    clock.schedule({ read() }, AUTO_READ_MS, TimeUnit.MILLISECONDS)
                }
            }
            is ControlCenterModel.Effect.Quick -> {
                onHaptic(HapticCue.CLICK)
                val ev = events()
                if (ev == null) Log.w(TAG, "control centre: ${effect.which} — no app to switch it")
                else runCatching { ev.onQuick(effect.which, effect.on) }.onFailure { Log.w(TAG, "control centre: ${effect.which}: ${it.message}") }
            }
            ControlCenterModel.Effect.Locked -> {
                onHaptic(HapticCue.THUD)
                runCatching { onLocked() }.onFailure { Log.w(TAG, "control centre: locked: ${it.message}") }
            }
            ControlCenterModel.Effect.AutoBlocked -> runCatching { onAutoBlocked() }.onFailure { Log.w(TAG, "control centre: auto blocked: ${it.message}") }
            is ControlCenterModel.Effect.Capture -> {
                onHaptic(HapticCue.CONFIRM)
                runCatching { onCapture(effect.record) }.onFailure { Log.w(TAG, "control centre: capture: ${it.message}") }
            }
            is ControlCenterModel.Effect.ShutAt -> synchronized(lock) {
                shutCheck?.cancel(false)
                val delay = (effect.atMs - SystemClock.uptimeMillis()).coerceAtLeast(0L) + SHUT_GRACE_MS
                shutCheck = runCatching { clock.schedule({ endIfShut() }, delay, TimeUnit.MILLISECONDS) }.getOrNull()
            }
            is ControlCenterModel.Effect.SwitchToNotices -> {
                onHaptic(HapticCue.TICK)
                runCatching {
                    onSwitchToNotices?.invoke(effect.dir)
                }.onFailure { Log.w(TAG, "control centre: switch to notices: ${it.message}") }
            }
        }
    }

    /** Settled shut with nothing in hand: the layers go (on [clock]). */
    private fun endIfShut() {
        val o = synchronized(lock) {
            if (!up || !model.isShut(SystemClock.uptimeMillis())) return
            up = false
            stopTimers()
            overlay
        } ?: return
        runCatching { o.end() }.onFailure { Log.w(TAG, "control centre: end failed: ${it.message}") }
    }

    /** Under [lock]. */
    private fun stopTimers() {
        shutCheck?.cancel(false); shutCheck = null
        reads?.cancel(false); reads = null
    }

    /** What the overlay draws: the model as it is, through the panel's painter. */
    private inner class Drawing : ShellOverlay.Content {
        private var frameProgress = 0f
        private var frameMotion = 0f
        private var frameLook: ControlCenterPainter.Look? = null
        private var sideOffsetX = 0f
        private var sideAlpha = 1f
        private var sideSliding = false
        private var sideDimOut = -1f
        private var frameAnimating = false

        override fun frame(): Float = synchronized(lock) {
            model.locked = locked()
            model.recording = recording()
            val now = SystemClock.uptimeMillis()
            frameProgress = model.progress(now)
            frameMotion = model.motionProgress(now)
            frameAnimating = model.isAnimating(now)
            frameLook = model.look(now)
            sideOffsetX = model.sideOffsetX(now)
            sideAlpha = model.sideAlpha(now)
            sideSliding = model.isSideAnimating(now)
            sideDimOut = if (model.isSideSlidingOut(now)) model.sideDimOut(now) else -1f
            frameProgress
        }

        override fun dimProgress(): Float = sideDimOut

        override fun painter(): ShellOverlay.Painter {
            val f = face ?: return ShellOverlay.Painter { _, _ -> false }
            val rear = geometry()
            val painter = ControlCenterPainter(f, rear.cutoutUnits)
            val cell = LiquidCellPainter.Cell()
            val glass = GlassPainter()
            var style = look
            val magnifierCache = HashMap<Long, android.graphics.RenderEffect>()
            val magnifyMatrix = android.graphics.Matrix()
            val magnifyAbs = RectF()
            var activeStyle: GlassStyle? = null
            val lens = object : LiquidCellPainter.Lens {
                override fun configureStyle(style: GlassStyle?) {
                    activeStyle = style
                    glass.configure(style ?: this@ShellControlCenter.look.style)
                }

                override fun pane(canvas: Canvas, rect: RectF, radius: Float, shape: Path?, rim: Boolean, radii: FloatArray?): Boolean {
                    val o = overlay
                    val src = if (style.seeThrough) {
                        o?.backdropNode ?: o?.blurredBackdropNode
                    } else {
                        o?.blurredBackdropNode ?: o?.backdropNode
                    }
                    val cells = o?.backdropLuminance
                    val localLum = if (cells != null) {
                        GlassLuminance.average(cells, rect.left, rect.top, rect.right, rect.bottom, com.newrearui.launcher.Panel.WIDTH.toFloat(), com.newrearui.launcher.Panel.HEIGHT.toFloat())
                    } else 0.5f
                    val meanLum = o?.backdropMeanLuminance ?: 0.5f
                    val resolvedStyle = activeStyle ?: style.style
                    glass.configure(resolvedStyle)
                    val tint = SheetTint.surfaceOf(style.theme.isGlass, resolvedStyle, localLum, meanLum)
                    return glass.drawPane(canvas, rect, radius, tint, shape = shape, rim = rim, source = src, local = false, radii = radii)
                }

                override fun magnify(canvas: Canvas, rect: RectF, body: Path, zoom: Float): Boolean {
                    val w = rect.width(); val h = rect.height()
                    if (w < 1f || h < 1f) return false
                    val recorder = canvas as? android.graphics.RecordingCanvas ?: return false
                    val o = overlay
                    val src = (if (style.seeThrough) {
                        o?.backdropNode ?: o?.blurredBackdropNode
                    } else {
                        o?.blurredBackdropNode ?: o?.backdropNode
                    }) ?: return false
                    if (!src.hasDisplayList()) return false
                    val node = glass.nextNode()
                    node.setPosition(Math.round(rect.left), Math.round(rect.top), Math.round(rect.right), Math.round(rect.bottom))
                    canvas.getMatrix(magnifyMatrix)
                    val scaledCanvas = canvas.width != com.newrearui.launcher.Panel.WIDTH ||
                        canvas.height != com.newrearui.launcher.Panel.HEIGHT
                    if (scaledCanvas && (rear.fitX != 1f || rear.fitY != 1f)) {
                        magnifyMatrix.postScale(1f / rear.fitX, 1f / rear.fitY)
                    }
                    val into = node.beginRecording()
                    try {
                        if (GlassPainter.sourceToPane(magnifyMatrix, rect, magnifyMatrix)) {
                            into.concat(magnifyMatrix)
                        } else {
                            magnifyMatrix.mapRect(magnifyAbs, rect)
                            into.translate(-magnifyAbs.left, -magnifyAbs.top)
                        }
                        into.drawRenderNode(src)
                    } finally {
                        node.endRecording()
                    }
                    val key = (Math.round(w).toLong() shl 40) or (Math.round(h).toLong() shl 24) or Math.round(zoom * 64f).toLong().coerceIn(0L, 65535L)
                    val effect = magnifierCache.getOrPut(key) {
                        if (magnifierCache.size >= GlassPainter.LENS_CACHE_MAX) magnifierCache.clear()
                        val shader = Glass.magnifier
                        shader.setFloatUniform("size", w, h)
                        shader.setFloatUniform("zoom", zoom)
                        android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
                    }
                    node.setRenderEffect(effect)
                    canvas.save()
                    canvas.clipPath(body)
                    recorder.drawRenderNode(node)
                    canvas.restore()
                    return true
                }
            }
            return ShellOverlay.Painter { canvas, progress ->
                val l = frameLook ?: return@Painter false
                face?.let { painter.face = it }
                style = look
                activeStyle = null
                painter.theme = style.theme
                painter.glassEnabled = style.glassEnabled
                painter.hyperOsLook = style.hyperOsLook
                painter.glassStyle = style.style
                painter.elementOverrides = style.elements
                painter.palette = style.palette
                painter.primaryTile = style.primaryTile
                glass.beginFrame(com.newrearui.launcher.Panel.WIDTH, com.newrearui.launcher.Panel.HEIGHT, rear.fitX, rear.fitY)
                glass.configure(style.style)
                val drawProgress = if (sideSliding) 1f else frameMotion
                val alphaLayer = if (sideSliding && sideAlpha < 0.999f) {
                    canvas.saveLayerAlpha(null, (sideAlpha.coerceIn(0f, 1f) * 255).toInt())
                } else {
                    canvas.save()
                }
                if (sideSliding && sideOffsetX != 0f) canvas.translate(sideOffsetX, 0f)
                painter.draw(
                    canvas, drawProgress, l, cell, lens, SystemClock.elapsedRealtime(),
                    // The rear's own corner, in panel units as the cell is drawn.
                    corner = rear.cornerPx / rear.fitX,
                    buttonGround = { background or (0xFF shl 24) },
                    cellGround = background,
                )
                canvas.restoreToCount(alphaLayer)
                // The liquid moves and the figure keeps time while it is down at all;
                // settle/side/chase keep frames coming even if this frame's progress is 0.
                progress > 0f || sideSliding || frameAnimating
            }
        }
    }

    companion object {
        private const val TAG = "NewRearUiRear"
        /** While it is open, the brightness is read this often: automatic moves it. */
        private const val READ_EVERY_MS = 1_000L
        /** After automatic is switched, when the level it picked is read. */
        private const val AUTO_READ_MS = 700L
        /** A settle's end, and a frame more, before its layers go. */
        private const val SHUT_GRACE_MS = 32L
    }
}
