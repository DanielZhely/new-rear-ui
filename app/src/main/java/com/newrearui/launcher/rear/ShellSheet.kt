package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import com.newrearui.launcher.data.GlassElementOverride
import com.newrearui.launcher.data.GlassStyle
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelTheme
import com.newrearui.launcher.data.PortalGrid

/**
 * The App Portal's sheet, drawn by the shell service on a layer of its own on the rear
 * display — over our panel or a guest, locked or not, since nothing is ever brought
 * "above" anything. See specs/2026-10-28-app-portal-shell-sheet-design.md.
 *
 * Its layers, its blocker, its live blur and dim and its render thread are a ShellOverlay's
 * (shared with the control centre over a guest, ShellControlCenter): see there. This is
 * what goes on it — PortalSheetPainter, its glass panes unbacked (there is no picture in
 * this process for them to bend) and tinted as clear glass over a middling ground
 * (SheetTint), or in Glass settings' style — and the state it is drawn from.
 *
 * Setters may be called from any thread; they publish and tell the overlay
 * ([ShellOverlay.changed]).
 *
 * @param layerStack the rear display's layer stack (RearUserService.rearLayerStack).
 * @param rear the rear display as it is: the sheet's layers are its size, its content in panel units stretched to it (ShellOverlay).
 * @param face the panel's face, for every word on the sheet — PanelType.face for the
 *   panel's theme and font, so the sheet speaks as the panel does; [face] swaps it when
 *   either changes. The shell (app_process) has NO default typeface — text drawn without
 *   one aborts (gDefaultTypeface == nullptr) — so the caller builds it (see ShellFont.face):
 *   the system's fonts loaded first, then through our Resources, or Departure Mono read
 *   out of our APK when they cannot. Never Typeface.DEFAULT.
 */
class ShellSheet(layerStack: Int, private val rear: RearGeometry, face: PanelType.Face) {

    private class Look(
        val theme: PanelTheme,
        val style: GlassStyle?,
        val palette: MaterialYouPalette,
        val seeThrough: Boolean = false,
        val glassEnabled: Boolean = true,
        val elements: Map<String, GlassElementOverride> = emptyMap(),
    )

    private data class LayoutKey(val grid: PortalGrid, val count: Int, val pinned: Int, val onTop: Boolean?)

    /** The pinned apps with their icons already decoded, so drawing never decodes. */
    private class Apps(val snapshot: PortalAppsSnapshot, val icons: List<Bitmap?>)

    /** Where the sheet stands on its axis (SheetMotion), 0 shut to PortalSheet.REVEALED. */
    @Volatile private var position = 0f
    @Volatile private var apps = Apps(PortalAppsSnapshot.EMPTY, emptyList())
    /** The guest's own icon, for Resume and the slider's row; null shows the Panel glyph on Resume instead. */
    @Volatile private var guestIcon: Bitmap? = null
    /** Null: no guest, so no Panel/Resume · Front · Close buttons and no slider; true on top (Panel), false behind (Resume). */
    @Volatile private var guestOnTop: Boolean? = null
    /** The guest's package, for its DPI on the slider. */
    @Volatile private var guestPkg: String? = null
    @Volatile private var pressed = -1
    @Volatile private var grid = PortalGrid.R3C4
    /** The apps' names under their icons (PanelConfig.portalAppNames); without, bigger icons. */
    @Volatile private var names = true
    /** The page showing, in pages (SheetPager.position). */
    @Volatile private var page = 0f
    /** The DPI the slider's thumb is being dragged to; null while it is not. */
    @Volatile private var sliderDrag: Int? = null
    /** The apps' DPI as the shell has it now (PanelConfig.portalDpi and the back's changes). */
    @Volatile private var dpiValues: Map<String, Int> = emptyMap()
    @Volatile private var dpiDefault: Int? = null
    /** Every app's width as it stands (GuestWidth), for the guest's width slider. */
    @Volatile private var widthValues: Map<String, Int> = emptyMap()
    @Volatile private var rotationValues: Map<String, Int> = emptyMap()
    /** The width being dragged to: null while not dragged, else [Dragged.width] (null: the whole). */
    @Volatile private var widthDrag: Dragged? = null
    /** The portal frame's colour, for the width's preview. */
    @Volatile private var frameColor = 0xFFB14CFF.toInt()
    /** When the width's preview last turned on or off, and how much of it showed then. */
    @Volatile private var previewOn = false
    @Volatile private var previewAt = 0L
    @Volatile private var previewFrom = 0f
    /** The back's lock, shown in place of the apps while the phone is locked (BackLock); null: none. */
    @Volatile private var lockLook: PortalSheetPainter.LockLook? = null
    /** The guest is kept right of the cameras: its switch under the slider. */
    @Volatile private var keepRight = false
    /** No such switch for this open: the app runs nowhere else with the front locked (LockRetry). */
    @Volatile private var keepRightHidden = false
    @Volatile private var look = Look(PanelTheme.GLASS, null, MaterialYouPalette.DEFAULT)
    @Volatile private var textInk: Int = 0xFFFFFFFF.toInt()
    @Volatile private var appNameInk: Int = 0xFFFFFFFF.toInt()
    @Volatile private var face: PanelType.Face = face
    /** True while closing an app: drawer sits static at resting open layout/dim/blur while [position] drives [onProgress]. */
    @Volatile private var staticArrival = false
    /** Progressive Gaussian blur (0..1) applied to the drawer's icons/elements while an app opens over it. */
    @Volatile private var contentBlurAmount = 0f
    /** App indices hidden in the drawer while their icons are morphing open or closed. */
    @Volatile private var hiddenAppIndices: Set<Int> = emptySet()

    /** Where the frame being drawn stands, read once per frame ([Drawing.frame]). Render thread only. */
    private var frameAt = 0f

    /** Where the rear's lenses end, in panel units, as this sheet lays itself out (PortalSheet.layout). */
    val lensRight: Float get() = rear.cutoutUnits

    private val overlay = ShellOverlay(layerStack, rear, "portal-sheet", "portal sheet", Drawing(), captureBackdrop = true)

    /**
     * Told how far open the sheet is drawn, 0 to 1 (PortalSheet.progress: scrolled to the
     * slider is open), with each frame, and 0 once it has [end]ed — the portal frame fades
     * under it (PortalFrame.sheetOpen). See ShellOverlay.onProgress.
     */
    var onProgress: ((Float) -> Unit)?
        get() = overlay.onProgress
        set(value) { overlay.onProgress = value }

    /** Per-frame animation tick run on the render thread; returns true while still animating. */
    @Volatile var onTick: ((Long) -> Boolean)? = null

    /** Wakes the render thread so [onTick] runs on the next VSync. */
    fun nudge() { overlay.changed() }

    /** The sheet and its blocker are on the rear: see ShellOverlay.up. */
    val up: Boolean get() = overlay.up

    /** True once the current sheet session has posted its first drawn frame to SurfaceFlinger. */
    val firstFrameDrawn: Boolean get() = overlay.firstFrameDrawn

    /**
     * Shows the sheet at [positionStart] — the blocker and the layer up, the render thread
     * started, before returning, so true means they are up. False when it cannot: then there
     * is no sheet and no blocker. Already up: just the position. See ShellOverlay.begin.
     */
    fun begin(positionStart: Float = 0f): Boolean {
        position(positionStart)
        shownAt.snap(positionStart.coerceIn(0f, PortalSheet.REVEALED), android.os.SystemClock.uptimeMillis())
        return overlay.begin()
    }

    /** The queued teardown may run after the next opening has already assigned its lock. */
    fun end() = overlay.end()

    /** Reset transient drawing state when preparing a new opening, under the owner's sheet lock. */
    fun prepareOpen() {
        pressed = -1
        page = 0f
        widthDrag = null
        bareUntilDown = false
        fadingLock = null
        previewOn = false
        previewFrom = 0f
        sliderDrag = null
        position = 0f
        staticArrival = false
        contentBlurAmount = 0f
        hiddenAppIndices = emptySet()
    }

    /** Hide a specific app's resting icon while it is actively morphing open/closed (-1 to show all). */
    fun hiddenApp(index: Int) {
        val next = if (index < 0) emptySet() else setOf(index)
        if (hiddenAppIndices == next) return
        hiddenAppIndices = next
        overlay.changed()
    }

    /** Hide multiple app icons simultaneously (e.g. during rapid Vivo-style multi-tap switching). */
    fun hiddenApps(indices: Set<Int>) {
        val copy = if (indices.isEmpty()) emptySet() else indices.toSet()
        if (hiddenAppIndices == copy) return
        hiddenAppIndices = copy
        overlay.changed()
    }

    /** Keep the drawer static at resting open state while closing an app above it. */
    fun staticArrival(on: Boolean) {
        if (staticArrival == on) return
        staticArrival = on
        overlay.changed()
    }

    /** Progressively blur and gently recede the drawer's elements (0..1) behind an opening app. */
    fun contentBlur(amount: Float) {
        val next = amount.coerceIn(0f, 1f)
        if (kotlin.math.abs(next - contentBlurAmount) < 0.012f && next != 0f && next != 1f) return
        contentBlurAmount = next
        overlay.changed()
    }

    /** Where it stands on its axis: 0 shut, PortalSheet.OPEN open, past it scrolled to the slider. */
    fun position(p: Float) {
        position = p.coerceIn(0f, PortalSheet.REVEALED)
        overlay.changed()
    }

    /** How many apps a page holds (PanelConfig.portalGrid). */
    fun grid(g: PortalGrid) {
        if (grid == g) return
        grid = g
        overlay.changed()
    }

    /** Whether the apps' names show under their icons. */
    fun names(on: Boolean) {
        if (names == on) return
        names = on
        overlay.changed()
    }

    /** The page showing, in pages: fractional while they move. */
    fun page(position: Float) {
        if (page == position) return
        page = position
        overlay.changed()
    }

    /** The apps as a dome (PanelConfig.portalDome), not the grid. */
    fun dome(on: Boolean) {
        if (domeOn == on) return
        domeOn = on
        overlay.changed()
    }

    /** Where the dome is turned to. */
    fun domeAt(pose: PortalDome.Pose) {
        if (domePose == pose) return
        domePose = pose
        overlay.changed()
    }

    /** Scale multiplier for dome tiles (0.75..1.35). */
    fun domeScale(scale: Float) {
        val next = scale.coerceIn(0.75f, 1.35f)
        if (domeScale == next) return
        domeScale = next
        overlay.changed()
    }

    @Volatile private var domeOn = false
    @Volatile private var domePose = PortalDome.Pose(0f, 0f)
    @Volatile private var domeScale = 1f

    /** The slider's thumb dragged to [dpi]; null when let go (the value then is the app's own). */
    fun sliderDrag(dpi: Int?) {
        sliderDrag = dpi
        overlay.changed()
    }

    /** The lock shown in place of the apps, as [look] has it; null to show the apps. */
    fun lock(look: PortalSheetPainter.LockLook?) {
        lockLook = look
        if (look != null) {
            fadingLock = null
            bareUntilDown = false
        }
        overlay.changed()
    }

    /**
     * Nothing comes in under the leaving lock, and nothing shows on the sheet until it is down: the
     * code was asked for over something else (a switch in the control centre), and the sheet only
     * goes away again. Without it the apps faded in on the sheet as it went down, a menu nobody
     * asked for, there and gone (the owner, 2026-11-15: "the app portal menu shows up and is
     * dismissed"). Cleared with the sheet down, or when the lock is shown again.
     */
    @Volatile private var bareUntilDown = false

    /** The sheet is going down with nothing on it ([bareUntilDown]): the lock went some other way than its fade. */
    fun bareUntilDown() { bareUntilDown = true; overlay.changed() }

    /** The lock as it was when it began to fade ([unlockFade]), and when; null when not fading. */
    @Volatile private var fadingLock: PortalSheetPainter.LockLook? = null
    @Volatile private var fadeAt = 0L

    /** The lock fades for the duration of its own success animation. */
    fun unlockFade(reveal: Boolean = true) {
        if (!reveal) bareUntilDown = true
        val leaving = lockLook ?: return
        fadeAt = android.os.SystemClock.uptimeMillis()
        fadingLock = leaving
        lockLook = null
        overlay.changed()
    }

    /** A width being dragged to; [width] null is the whole. */
    class Dragged(val width: Int?)

    /**
     * The width slider's thumb dragged to [width] (null: the whole), or let go ([dragging]
     * false). While dragged the portal frame's line runs round the box the app will have,
     * fading in — whatever the Portal border switch says, since it shows the width, not the
     * frame — and fades out again when let go.
     */
    fun widthDrag(width: Int?, dragging: Boolean) {
        val was = widthDrag != null
        widthDrag = if (dragging) Dragged(width) else null
        if (dragging != was) {
            val now = android.os.SystemClock.uptimeMillis()
            previewFrom = previewLevel(now)
            previewAt = now
            previewOn = dragging
        }
        overlay.changed()
    }

    /** Every app's width as it stands, for the guest's width slider. */
    fun widthValues(values: Map<String, Int>) {
        widthValues = values
        overlay.changed()
    }

    fun rotationValues(values: Map<String, Int>) {
        rotationValues = values
        overlay.changed()
    }

    /** The portal frame's colour (PanelConfig.portalFrameColor), for the width's preview. */
    fun frameColor(color: Int) {
        frameColor = color
    }

    /** How much of the width's preview shows at [now]: easing towards on or off over [PREVIEW_FADE_MS]. */
    private fun previewLevel(now: Long): Float {
        val t = ((now - previewAt) / PREVIEW_FADE_MS.toFloat()).coerceIn(0f, 1f)
        return if (previewOn) previewFrom + (1f - previewFrom) * t else previewFrom * (1f - t)
    }

    /** The pinned apps, in grid order. Their icons are decoded here, on the caller's thread. */
    fun apps(snapshot: PortalAppsSnapshot) {
        val visible = snapshot.visibleCount
        apps = Apps(snapshot, List(visible) { snapshot.icon(it) })
        overlay.changed()
    }

    /**
     * The guest under the sheet, [pkg]: [onTop] null for none (no buttons), else whether it
     * is on top (the buttons offer Panel, and its DPI slider is along the bottom) or behind
     * our panel (they offer Resume) — see PortalSheet.layout.
     */
    fun guest(onTop: Boolean?, pkg: String?) {
        guestOnTop = onTop
        guestPkg = pkg
        overlay.changed()
    }

    /** The guest's icon (any size; drawn at PortalSheet.APP_MARK) for Resume, or null for none. */
    fun guestIcon(icon: Bitmap?) {
        if (guestIcon === icon) return
        guestIcon = icon
        overlay.changed()
    }

    /** The button under a finger (0 to 2), the slider's (PortalSheetPainter.PRESS_VALUE, PRESS_THUMB), or -1 for none. */
    fun press(index: Int) {
        pressed = index
        overlay.changed()
    }

    /** Every app's DPI as it stands, for the guest's slider (PortalSheet.sliderLabel). */
    fun dpiValues(values: Map<String, Int>) {
        dpiValues = values
        overlay.changed()
    }

    /** Whether the guest's "Keep right of the cameras" switch is on, and whether it is offered at all. */
    fun keepRight(on: Boolean, hidden: Boolean = false) {
        if (keepRight == on && keepRightHidden == hidden) return
        keepRight = on
        keepRightHidden = hidden
        overlay.changed()
    }

    /** The density shown for an app without one of its own (the rear's, or a private display's default); null while unknown. */
    fun dpiDefault(dpi: Int?) {
        if (dpiDefault == dpi) return
        dpiDefault = dpi
        overlay.changed()
    }

    /**
     * The panel's theme and Glass settings' style (PanelConfig.theme, .glassStyle): GLASS
     * draws glass, ORIGINAL flat; with a [style] every pane takes its tint, without one
     * clear glass. Takes effect next frame.
     */
    fun theme(
        theme: PanelTheme,
        style: GlassStyle?,
        palette: MaterialYouPalette = MaterialYouPalette.DEFAULT,
        seeThrough: Boolean = false,
        glassEnabled: Boolean = true,
        elements: Map<String, GlassElementOverride> = emptyMap(),
    ) {
        look = Look(theme, style, palette, seeThrough, glassEnabled, elements)
        overlay.changed()
    }

    /** App Drawer label & icon ink colour. */
    fun textColor(color: Int) {
        if (textInk == color) return
        textInk = color
        overlay.changed()
    }

    fun appNameColor(color: Int) {
        if (appNameInk == color) return
        appNameInk = color
        overlay.changed()
    }

    /** The panel's face, its weight and size with it (PanelType.face). Takes effect next frame. */
    fun face(f: PanelType.Face) {
        face = f
        overlay.changed()
    }

    private companion object {
        /** The width's preview fading in or out. */
        const val PREVIEW_FADE_MS = 220L
        /** Peak Gaussian blur radius (in panel units) applied to drawer elements while an app opens. */
        const val OPEN_CONTENT_BLUR_MAX = 26f
    }

    /**
     * Where the sheet is drawn: its position, but no faster than ControlCenter.DRAG_SPEED_MAX — a
     * fast pull or flick trails and catches up rather than the sheet appearing at once. Render thread only.
     */
    private val shownAt = ControlCenter.Chase()

    /** What the overlay draws: the sheet at its position. */
    private inner class Drawing : ShellOverlay.Content {
        @Volatile private var ticking = false

        override fun frame(): Float {
            val now = android.os.SystemClock.uptimeMillis()
            ticking = onTick?.invoke(now) == true
            frameAt = shownAt.to(position, now)
            return PortalSheet.progress(frameAt)
        }

        override fun dimProgress(): Float = if (staticArrival) 1f else -1f

        override fun blurProgress(): Float = if (staticArrival) 1f else -1f

        override fun painter(): ShellOverlay.Painter {
            val r = Renderer()
            // Another frame while it is still catching up with where it is meant to be, or animating.
            return ShellOverlay.Painter { canvas, _ -> r.draw(canvas, frameAt) || frameAt != position || ticking }
        }
    }

    /** One run's paints and painter, so an overlapping run shares nothing mutable of ours. */
    private inner class Renderer {
        private val sheetPainter = PortalSheetPainter(PanelTheme.GLASS, face)
        private val keypad = PortalSheet.keypad(
            rear.cutoutUnits,
            rear.fitY / rear.fitX,
            screenCornerX = rear.cornerPx / rear.fitX,
            screenCornerY = rear.cornerPx / rear.fitY,
        )
        private val dots = PortalSheet.patternGrid(rear.cutoutUnits, rear.fitY / rear.fitX)
        private val keyboards = HashMap<Int, PortalSheet.Keyboard>()
        private var frameLook = look
        /** The last layout and what it was made for, so a frame does not lay the sheet out again. */
        private var laid: PortalSheet.Layout? = null
        private var laidFor: LayoutKey? = null
        private val blurNode = RenderNode("portal-sheet-open-blur")
        private var lastBlurRadius = 0f

        init {
            sheetPainter.aspect = rear.fitY / rear.fitX
            sheetPainter.backdropScaleX = rear.fitX
            sheetPainter.backdropScaleY = rear.fitY
            sheetPainter.paneTint = { rect ->
                val cells = overlay.backdropLuminance
                val localLum = if (cells != null) {
                    GlassLuminance.average(cells, rect.left, rect.top, rect.right, rect.bottom, com.newrearui.launcher.Panel.WIDTH.toFloat(), com.newrearui.launcher.Panel.HEIGHT.toFloat())
                } else overlay.backdropMeanLuminance
                SheetTint.surfaceOf(frameLook.theme.isGlass, frameLook.style, localLum, overlay.backdropMeanLuminance)
            }
        }

        /** The sheet at [at] on its axis (read once per frame, so the blur goes with what is drawn). True: another frame, for the preview. */
        fun draw(canvas: Canvas, at: Float): Boolean {
            val a = apps
            val onTop = guestOnTop
            frameLook = look
            val key = LayoutKey(grid, a.snapshot.visibleCount, a.snapshot.pinnedCount, onTop)
            val layout = laid?.takeIf { laidFor == key } ?: PortalSheet.layout(key.grid, key.count, key.onTop, rear.cutoutUnits, key.pinned).also { laid = it; laidFor = key }
            val p = PortalSheet.progress(at)
            val drawP = if (staticArrival) 1f else p
            val slider = if (onTop != null) {
                val own = guestPkg?.let { dpiValues[it] }
                val dragged = sliderDrag
                // The display's own as read, else this rear's as its geometry says.
                val thumb = dragged ?: own ?: dpiDefault ?: rear.dpi
                val fraction = layout.slider?.track?.let { (PortalSheet.sliderX(it, thumb) - it.left) / it.width } ?: 0f
                PortalSheetPainter.SliderLook(fraction, PortalSheet.sliderLabel(dragged, own))
            } else null
            val dragging = widthDrag
            val shownWidth = if (dragging != null) dragging.width else guestPkg?.let { widthValues[it] }
            val width = if (onTop != null) {
                PortalSheetPainter.SliderLook(GuestWidth.fraction(rear, shownWidth), GuestWidth.label(rear, shownWidth))
            } else null
            sheetPainter.theme = frameLook.theme
            sheetPainter.palette = frameLook.palette
            sheetPainter.glassStyle = frameLook.style
            sheetPainter.glassEnabled = frameLook.glassEnabled
            sheetPainter.elementOverrides = frameLook.elements
            sheetPainter.ink = textInk
            sheetPainter.appNameInk = appNameInk
            sheetPainter.backdrop = if (frameLook.seeThrough) {
                overlay.backdropNode ?: overlay.blurredBackdropNode
            } else {
                overlay.blurredBackdropNode ?: overlay.backdropNode
            }
            sheetPainter.backdropScaleX = rear.fitX
            sheetPainter.backdropScaleY = rear.fitY
            sheetPainter.face = face
            sheetPainter.dome = domePose.takeIf { domeOn }
            sheetPainter.domeScale = domeScale
            sheetPainter.hiddenApps = hiddenAppIndices
            // The lock fading out over what it gated, fading in (unlockFade).
            val fading = fadingLock
            val fadeT = if (fading == null) 1f else ((android.os.SystemClock.uptimeMillis() - fadeAt) / fading.unlockDuration.toFloat()).coerceIn(0f, 1f)
            if (fading != null && fadeT >= 1f) fadingLock = null
            // What it gated comes in only as the pill goes (PortalSheetPainter.drawUnlock).
            if (bareUntilDown && p <= 0.001f) bareUntilDown = false
            val bare = bareUntilDown
            val shown = if (bare) 0f else if (fading == null) 1f else ((fadeT - PortalSheetPainter.UNLOCK_GOING) / (1f - PortalSheetPainter.UNLOCK_GOING)).coerceIn(0f, 1f)
            val inLayer = if (bare || (fading != null && fadeT < 1f)) canvas.saveLayerAlpha(0f, 0f, com.newrearui.launcher.Panel.WIDTH.toFloat(), com.newrearui.launcher.Panel.HEIGHT.toFloat(), (255 * shown).toInt()) else -1
            val currentLock = lockLook
            val openBlur = contentBlurAmount
            val useContentBlur = openBlur > 0.005f &&
                canvas is android.graphics.RecordingCanvas &&
                android.os.Build.VERSION.SDK_INT >= 31
            val drawContent: (Canvas) -> Unit = { targetCanvas ->
                sheetPainter.draw(
                    targetCanvas, drawP, PortalSheet.scroll(at), layout, page, a.icons, a.snapshot.labels,
                    guestOnTop = onTop ?: false, pressed = pressed,
                    guestIcon = guestIcon, slider = slider, names = names, width = width,
                    rotation = guestPkg?.let { rotationValues[it] } ?: 0,
                    keepRight = keepRight, keepRightHidden = keepRightHidden,
                    lock = currentLock?.let { l -> if (pressed >= PortalSheetPainter.PRESS_KEY) l.pressing(pressed - PortalSheetPainter.PRESS_KEY) else l },
                    keypad = keypad, grid = dots,
                    keyboard = currentLock?.takeIf { it.kind == BackLock.Kind.PASSWORD && it.facePrompt == null }?.let { keyboards.getOrPut(it.page) { PortalSheet.keyboard(rear.cutoutUnits, it.page) } },
                )
            }
            if (useContentBlur) {
                val radius = (OPEN_CONTENT_BLUR_MAX * openBlur).coerceAtLeast(0.5f)
                blurNode.setPosition(0, 0, com.newrearui.launcher.Panel.WIDTH, com.newrearui.launcher.Panel.HEIGHT)
                val inner = blurNode.beginRecording(com.newrearui.launcher.Panel.WIDTH, com.newrearui.launcher.Panel.HEIGHT)
                try {
                    drawContent(inner)
                } finally {
                    blurNode.endRecording()
                }
                if (kotlin.math.abs(radius - lastBlurRadius) >= 0.25f) {
                    blurNode.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
                    lastBlurRadius = radius
                }
                val recede = 1f - 0.045f * openBlur
                val saved = canvas.save()
                try {
                    canvas.scale(recede, recede, com.newrearui.launcher.Panel.WIDTH * 0.5f, com.newrearui.launcher.Panel.HEIGHT * 0.5f)
                    canvas.drawRenderNode(blurNode)
                } finally {
                    canvas.restoreToCount(saved)
                }
            } else {
                if (lastBlurRadius > 0f) {
                    blurNode.setRenderEffect(null)
                    lastBlurRadius = 0f
                }
                drawContent(canvas)
            }
            if (inLayer >= 0) canvas.restoreToCount(inLayer)
            // The lock leaving, over it: its glass run together into a pill, the tick, and gone.
            if (fading != null && fadeT < 1f) {
                sheetPainter.draw(
                    canvas, drawP, PortalSheet.scroll(at), layout, page, a.icons, a.snapshot.labels,
                    guestOnTop = onTop ?: false, lock = fading.unlocking(fadeT), keypad = keypad, grid = dots,
                    keyboard = fading.takeIf { it.kind == BackLock.Kind.PASSWORD }?.let { keyboards.getOrPut(it.page) { PortalSheet.keyboard(rear.cutoutUnits, it.page) } },
                )
            }
            return currentLock?.facePrompt != null || (fading != null && fadeT < 1f) || sheetPainter.isNamesAnimating
        }
    }
}
