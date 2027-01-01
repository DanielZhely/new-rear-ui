package com.newrearui.launcher.rear

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.GlassElementKey
import com.newrearui.launcher.data.GlassElementOverride
import com.newrearui.launcher.data.GlassStyle
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme

/**
 * Paints the back's control centre — the brightness as a glass of liquid with its sun and
 * its figure, the automatic-brightness button under it, and the four tiles — over whatever
 * the caller has blurred behind it. Moved out of RearDialView (drawControlCenter and what it
 * drew), so the panel and the shell's control centre over a guest (ShellControlCenter) are
 * one drawing, as the portal sheet's is (PortalSheetPainter).
 *
 * A function of what comes in: the canvas, how far it is pulled ([draw]'s progress), the
 * [theme] and the panel's [face], the brightness and its figure, the automatic state, the
 * tiles and what is pressed ([Look]) — every value already eased by the caller, whose
 * clocks they are — and the glass ([lens]: the panel's view lays real glass over its
 * blurred picture, the shell unbacked panes). The liquid's motion is the [cell]'s, stepped
 * on [nowMs]. Laid out by ControlCenterLayout.
 *
 * Not thread-safe; all painters in a process must draw one at a time (they share Glass's
 * shaders).
 */
class ControlCenterPainter(
    face: PanelType.Face,
    /** Where the lens column ends, in panel units: see ControlCenterLayout. */
    private val lensRight: Float,
) {

    /** The panel's theme: GLASS draws glass, ORIGINAL flat, MATERIAL_YOU & MIUIX tonal cards. */
    var theme: PanelTheme = PanelTheme.GLASS
    /** Whether dynamic glass is active for Control Center when [theme] is [PanelTheme.GLASS]. */
    var glassEnabled: Boolean = true
    /** In Glass design, paint Control Center in the classic HyperOS style instead of glass. */
    var hyperOsLook: Boolean = false
    /** Active general glass style. */
    var glassStyle: GlassStyle? = null
    /** Per-element glass toggles & material overrides for each QS tile, Auto button, and brightness slider. */
    var elementOverrides: Map<String, GlassElementOverride> = emptyMap()
    /** Active Material You palette when [theme] is [PanelTheme.MATERIAL_YOU]. */
    var palette: MaterialYouPalette = MaterialYouPalette.DEFAULT
    /** Mode for the top-left primary quick tile: silent, dnd, or torch. */
    var primaryTile: String = PanelConfig.QUICK_TILE_SILENT

    private val surfaceTheme: PanelTheme
        get() = if (theme.isGlass && (!glassEnabled || hyperOsLook)) PanelTheme.MIUIX else theme

    private fun elementSurfaceTheme(key: String): PanelTheme {
        val base = surfaceTheme
        if (!base.isGlass) return base
        return if (elementOverrides[key]?.enabled == false) PanelTheme.MIUIX else base
    }

    private fun elementStyle(key: String): GlassStyle? {
        val ov = elementOverrides[key]
        return if (ov != null && ov.custom) ov.style else glassStyle
    }

    /**
     * The panel's face: the automatic button's A beside the sun, and the figure at the
     * heaviest under GLASS (glass needs ink to be made of) and the body weight under
     * ORIGINAL — as RearDialView's extras and chargeFigure paints are told.
     */
    var face: PanelType.Face = face
        set(value) {
            if (value === field) return
            field = value
            applyFace()
        }

    /**
     * The control centre as it is to be drawn.
     *
     * [level] is the level the cell shows (ControlCenter.MIN_LEVEL to 1); [figureGrow] how far
     * its figure is grown in (0 to 1); [unavailable] the brightness cannot be set (no
     * Shizuku): the figure says so and the button is off. [auto] is the button's colour, 0
     * off to 1 on; [tiles] each tile's (silent, Bluetooth, mobile data, Wi-Fi), [reachable]
     * whether the last three can be switched — faint without. [pressed] is a tile (0 to 3)
     * or ControlCenterLayout.AUTO under a finger, shown half lit; ControlCenterLayout.NONE
     * for none (the panel never shows one).
     */
    class Look(
        var level: Float,
        var figureGrow: Float,
        var unavailable: Boolean,
        var auto: Float,
        var tiles: FloatArray,
        var reachable: Boolean,
        var pressed: Int = ControlCenterLayout.NONE,
        /** The back is being recorded: the recording tile lit. */
        var recording: Boolean = false,
        /**
         * The back's lock is on (BackLock): Bluetooth, mobile data and Wi-Fi faint and held, as
         * without Shizuku. Silent, the brightness and automatic stay, as on the front's lock screen.
         */
        var locked: Boolean = false,
        /** White strobe intensity (0..1) on the Auto button when brightness drag is blocked. */
        var autoStrobe: Float = 0f,
    ) {
        /** Fill this look for a new frame, reusing it and its [tiles] array. */
        internal fun update(
            level: Float,
            figureGrow: Float,
            unavailable: Boolean,
            auto: Float,
            tiles: FloatArray,
            reachable: Boolean,
            pressed: Int = ControlCenterLayout.NONE,
            recording: Boolean = false,
            locked: Boolean = false,
            autoStrobe: Float = 0f,
        ): Look {
            this.level = level
            this.figureGrow = figureGrow
            this.unavailable = unavailable
            this.auto = auto
            this.tiles = tiles
            this.reachable = reachable
            this.pressed = pressed
            this.recording = recording
            this.locked = locked
            this.autoStrobe = autoStrobe
            return this
        }
    }

    private val liquid = LiquidCellPainter()

    /** The A, at the body weight. */
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    /** The figure under GLASS, at the heaviest. */
    private val heavy = Paint(Paint.ANTI_ALIAS_FLAG)
    /** The tiles' glyphs (Glyphs.draw sets its colour, style and smoothing). */
    private val iconPaint = Paint()
    /** The sun, and every button's body over its pane (CcButton.drawBody), one paint as the panel had. */
    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val autoPath = Path()

    private val cellBounds = RectF()
    private val autoBounds = RectF()
    private val autoShape = Path()
    private val tileBounds = Array(ControlCenterLayout.TILES) { RectF() }
    private val tileCornerRadii = Array(ControlCenterLayout.TILES) { FloatArray(4) }
    private val tilePathRadii = Array(ControlCenterLayout.TILES) { FloatArray(8) }
    private val tilePaths = Array(ControlCenterLayout.TILES) { Path() }
    private val figureOverList = ArrayList<Pair<Path, Float>>(ControlCenterLayout.TILES)
    private val lockBodyBounds = RectF()
    private val lockArcBounds = RectF()
    private var liquidIconScale = 0f
    private var liquidShowLock = false
    private var liquidSunOut = 0
    private var liquidSunIn = 0
    private val liquidInside: (Canvas, Path) -> Unit = { c, liquidBody ->
        if (liquidIconScale > 0.01f) {
            val size = cellBounds.width() * 0.46f * liquidIconScale
            val cx = cellBounds.centerX()
            val cy = cellBounds.bottom - cellBounds.width() * 0.62f
            c.save()
            c.clipOutPath(liquidBody)
            if (liquidShowLock) drawLockIcon(c, cx, cy, size, liquidSunOut)
            else drawSun(c, cx, cy, size, 0f, 1f, liquidSunOut, rayWidth = 0.11f)
            c.restore()
            c.save()
            c.clipPath(liquidBody)
            if (liquidShowLock) drawLockIcon(c, cx, cy, size, liquidSunIn)
            else drawSun(c, cx, cy, size, 0f, 1f, liquidSunIn, rayWidth = 0.11f)
            c.restore()
        }
    }

    init { applyFace() }

    private fun applyFace() {
        face.set(body, PanelType.BODY)
        face.set(heavy, PanelType.HEAVIEST)
    }

    /**
     * The control centre at [progress] (0 shut, 1 open), as [look] has it.
     *
     * NOTHING UNTIL HALFWAY, then arriving over the rest — fading in, sliding down and
     * growing into place, all on one eased curve (Arrival): a pull that is still deciding
     * shows only the blur, and the controls come as it commits.
     *
     * [cell] is the brightness's liquid, stepped on [nowMs] (SystemClock.elapsedRealtime).
     * [lens] lays the glass. [corner] is the display's corner radius in panel units;
     * [buttonGround] the colour a flat button's mark turns to as it fills (asked only for a
     * flat one); [cellGround] the panel's background, the cell's ground under ORIGINAL;
     * [gravityX], [gravityY] which way is down for the liquid (0, 0: straight down).
     */
    fun draw(
        canvas: Canvas, progress: Float, look: Look,
        cell: LiquidCellPainter.Cell, lens: LiquidCellPainter.Lens, nowMs: Long,
        corner: Float, buttonGround: () -> Int, cellGround: Int,
        gravityX: Float = 0f, gravityY: Float = 0f,
    ) {
        val arrival = Tween.easeInOut(Arrival.of(progress))
        if (arrival <= 0.004f) return
        val layer = if (arrival < 0.996f) canvas.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * arrival).toInt()) else -1
        // Each piece grows about its own middle — see ControlCenterLayout.grown — not the lot from one point.
        val st = elementSurfaceTheme(GlassElementKey.QS_BRIGHTNESS)
        try {
            liquid.lens = lens
            liquid.glassy = st.isGlass
            liquid.corner = corner
            liquid.ground = if (st.isModernFlat) RearThemeLook.cardFill(st, palette) else cellGround
            liquid.groundAlpha = if (st.isModernFlat) 0xF0 else LiquidCellPainter.CHARGE_GROUND_ALPHA
            liquid.borderOverride = if (st.isModernFlat) RearThemeLook.cardBorder(st, palette) else 0
            liquid.gravityX = gravityX
            liquid.gravityY = gravityY
            drawContents(canvas, progress, look, cell, lens, nowMs, corner, buttonGround)
        } finally {
            lens.configureStyle(null)
            if (layer >= 0) canvas.restoreToCount(layer)
        }
    }

    /** A tile's colour as drawn: its own, or half lit under a finger. */
    private fun tileOn(look: Look, i: Int): Float = when {
        look.pressed == i -> PRESSED
        i == ControlCenterLayout.RECORD -> if (look.recording) 1f else 0f
        else -> look.tiles.getOrElse(i) { 0f }
    }

    private fun drawContents(
        canvas: Canvas, progress: Float, look: Look,
        cell: LiquidCellPainter.Cell, lens: LiquidCellPainter.Lens, nowMs: Long,
        corner: Float, buttonGround: () -> Int,
    ) {
        val rect = cellBounds
        ControlCenterLayout.cellRectInto(progress, lensRight, rect)
        ControlCenterLayout.autoRectInto(progress, lensRight, autoBounds)
        for (i in 0 until ControlCenterLayout.TILES) {
            val bounds = tileBounds[i]
            ControlCenterLayout.tileRectInto(i, progress, lensRight, bounds)
            fillTileGeometry(i, bounds, corner)
        }
        figureOverList.clear()
        for (i in 0 until ControlCenterLayout.TILES) {
            figureOverList.add(tilePaths[i] to (if (usable(look, i)) tileOn(look, i) else 0f))
        }
        val level = look.level
        val st = elementSurfaceTheme(GlassElementKey.QS_BRIGHTNESS)
        val glass = st.isGlass
        // The switches first, so the brightness figure grows out OVER them.
        drawAutoButton(canvas, autoBounds, look, lens, buttonGround)
        drawQuickTiles(canvas, look, lens, buttonGround)
        lens.configureStyle(elementStyle(GlassElementKey.QS_BRIGHTNESS))
        val lockMix = if (look.unavailable) 0f else look.auto.coerceIn(0f, 1f)
        val showLock = !look.unavailable && lockMix >= 0.5f
        val iconScale = if (look.unavailable) 1f else (kotlin.math.abs(lockMix - 0.5f) * 2f).coerceIn(0f, 1f)
        val baseBrightnessColor = if (st.isModernFlat) RearThemeLook.brightnessFill(st, palette) else 0xFFFFFFFF.toInt()
        val brightnessColor = if (lockMix > 0.001f) darkenColor(baseBrightnessColor, 1f - 0.65f * lockMix) else baseBrightnessColor
        val sunOut = if (st.isModernFlat) RearThemeLook.brightnessSunOutside(st, palette) else 0xE6FFFFFF.toInt()
        val normalSunIn = if (st.isModernFlat) RearThemeLook.brightnessSunInside(st, palette) else 0xCC000000.toInt()
        val lockIn = if (st.isModernFlat) RearThemeLook.onSurface(st, palette) else 0xE6FFFFFF.toInt()
        val sunIn = if (showLock) lockIn else normalSunIn
        liquidIconScale = iconScale
        liquidShowLock = showLock
        liquidSunOut = sunOut
        liquidSunIn = sunIn
        liquid.draw(
            canvas, cell, if (glass) heavy else body, nowMs,
            rect.left, rect.top, rect.right, rect.bottom,
            fill = level,
            tint = brightnessColor,
            grow = look.figureGrow,
            figureOnRight = true,
            figureTint = when {
                glass -> 0x00FFFFFF or (RearDialView.CHARGE_LIQUID_ALPHA shl 24)
                st.isModernFlat -> RearThemeLook.onSurface(st, palette)
                else -> 0xFFFFFFFF.toInt()
            },
            liquidAlpha = if (glass) Math.round(RearDialView.CHARGE_LIQUID_ALPHA + (130 - RearDialView.CHARGE_LIQUID_ALPHA) * lockMix) else 0xFF,
            rimAlpha = if (glass) RearDialView.CHARGE_RIM_ALPHA else 0xFF,
            // Where it crosses a tile, its colour turns over as far as the tile is on.
            figureOver = figureOverList,
            figure = if (look.unavailable) "Needs Shizuku" else "",
            figureTextSize = if (look.unavailable) 14f else null,
            inside = liquidInside,
            still = true,
        )
    }

    private fun fillTileGeometry(i: Int, rect: RectF, corner: Float) {
        val base = minOf(rect.width(), rect.height()) * RearThemeLook.tileCorner(surfaceTheme)
        val screen = (corner - ChargeOverlay.MARGIN).coerceAtLeast(base).coerceAtMost(minOf(rect.width(), rect.height()) / 2f)
        val tr = if (i == 1) screen else base
        val br = if (i == ControlCenterLayout.TILES - 1) screen else base
        val radii = tileCornerRadii[i]
        radii[0] = base
        radii[1] = tr
        radii[2] = br
        radii[3] = base
        val pathRadii = tilePathRadii[i]
        pathRadii[0] = base; pathRadii[1] = base
        pathRadii[2] = tr; pathRadii[3] = tr
        pathRadii[4] = br; pathRadii[5] = br
        pathRadii[6] = base; pathRadii[7] = base
        val shape = tilePaths[i]
        shape.rewind()
        shape.addRoundRect(rect, pathRadii, Path.Direction.CW)
    }

    /**
     * Whether tile [i] can be used now: silent is the app's own; Bluetooth, data and Wi-Fi need
     * Shizuku and the back unlocked (faint without); the screenshot and recording are the shell's.
     */
    private fun usable(look: Look, i: Int): Boolean = when (i) {
        0, ControlCenterLayout.SHOT, ControlCenterLayout.RECORD -> true
        else -> !look.locked && look.reachable
    }

    private fun drawQuickTiles(
        canvas: Canvas, look: Look, lens: LiquidCellPainter.Lens, buttonGround: () -> Int,
    ) {
        for (i in 0 until ControlCenterLayout.TILES) {
            val rect = tileBounds[i]
            val radii = tileCornerRadii[i]
            val shape = tilePaths[i]
            val usable = usable(look, i)
            val on = if (usable) tileOn(look, i) else 0f
            drawCcButton(canvas, rect, radii[0], shape, on, lens, buttonGround, tileIndex = i, radii = radii) { c, color ->
                val ink = if (usable) color else (color and 0x00FFFFFF) or (0x40 shl 24)
                val h = minOf(rect.width(), rect.height()) * 0.42f
                val stTile = elementSurfaceTheme(GlassElementKey.qsTile(i))
                when {
                    i == 0 && primaryTile == PanelConfig.QUICK_TILE_TORCH -> drawTorchIcon(c, rect.centerX(), rect.centerY(), h, ink)
                    i == 0 && primaryTile == PanelConfig.QUICK_TILE_DND -> drawDndIcon(c, rect.centerX(), rect.centerY(), h, ink)
                    else -> Glyphs.draw(c, QUICK_ICONS[i], stTile, rect.centerX() - h / 2f, rect.centerY() - h / 2f, h, ink, iconPaint, smooth = true)
                }
            }
        }
    }

    /**
     * The automatic-brightness button: a round glass pane with an A on it, bright when
     * automatic is on and faint when off. Under ORIGINAL a disc, filled when on and only
     * outlined when off.
     */
    private fun drawAutoButton(canvas: Canvas, rect: RectF, look: Look, lens: LiquidCellPainter.Lens, buttonGround: () -> Int) {
        val r = rect.width() / 2f
        autoShape.rewind()
        autoShape.addCircle(rect.centerX(), rect.centerY(), r, Path.Direction.CW)
        val on = when {
            look.unavailable -> 0f
            look.pressed == ControlCenterLayout.AUTO -> PRESSED
            else -> look.auto
        }
        drawCcButton(canvas, rect, r, autoShape, on, lens, buttonGround, tileIndex = ControlCenterLayout.AUTO) { c, color ->
            drawAutoIcon(c, rect.centerX(), rect.centerY(), r, color)
        }
        if (look.autoStrobe > 0.01f) {
            sunPaint.color = 0x00FFFFFF or (Math.round(look.autoStrobe.coerceIn(0f, 1f) * 210f) shl 24)
            sunPaint.style = Paint.Style.FILL
            canvas.drawPath(autoShape, sunPaint)
        }
    }

    /**
     * One of the control centre's buttons, [on] 0 to 1 (eased): its pane of glass under
     * GLASS, and over it what CcButton draws. [mark] draws the mark in the colour it is given.
     */
    private fun drawCcButton(
        canvas: Canvas, rect: RectF, radius: Float, shape: Path, on: Float,
        lens: LiquidCellPainter.Lens, buttonGround: () -> Int,
        tileIndex: Int = -1,
        radii: FloatArray? = null,
        mark: (Canvas, Int) -> Unit,
    ) {
        val key = if (tileIndex == ControlCenterLayout.AUTO) GlassElementKey.QS_AUTO else GlassElementKey.qsTile(tileIndex)
        val st = elementSurfaceTheme(key)
        if (st.isModernFlat) {
            CcButton.drawModernBody(
                canvas = canvas,
                shape = shape,
                on = on,
                offFill = RearThemeLook.tileOffFill(st, palette),
                onFill = RearThemeLook.tileOnFill(st, palette),
                border = RearThemeLook.cardBorder(st, palette),
                offInk = RearThemeLook.tileOffInk(st, palette),
                onInk = RearThemeLook.tileOnInk(st, palette, tileIndex),
                paint = sunPaint,
                mark = mark,
            )
            return
        }
        lens.configureStyle(elementStyle(key))
        val glassy = st.isGlass && lens.pane(canvas, rect, radius, shape, rim = true, radii = radii)
        if (glassy) {
            // Off is a pane of glass; switched on, the button takes the HyperOS look:
            // solid white fill with its coloured mark.
            val tintAlpha = CcButton.glassFill(0x00FFFFFF, on) ushr 24
            val fillAlpha = Math.round(tintAlpha + (255 - tintAlpha) * on).coerceIn(0, 255)
            sunPaint.style = Paint.Style.FILL
            sunPaint.color = 0x00FFFFFF or (fillAlpha shl 24)
            canvas.drawPath(shape, sunPaint)
            mark(canvas, blendArgb(CcButton.glassMark(on), RearThemeLook.tileOnInk(PanelTheme.MIUIX, palette, tileIndex), on))
            return
        }
        // White, as RGB with no alpha: what "on" fills it with, and ORIGINAL's outline.
        CcButton.drawBody(canvas, shape, on, 0x00FFFFFF, false, buttonGround(), sunPaint, mark)
    }

    /** Blend [a] into [b] by [f], alpha included (RampColor.lerp forces full alpha). */
    private fun blendArgb(a: Int, b: Int, f: Float): Int {
        fun ch(shift: Int): Int {
            val x = (a ushr shift) and 0xFF
            val y = (b ushr shift) and 0xFF
            return Math.round(x + (y - x) * f).coerceIn(0, 255)
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /**
     * Unified, centered auto-brightness icon: a single smooth 8-point starburst outline
     * with an "A" centered inside, matching the size and stroke weight of the quick tiles.
     */
    private fun drawAutoIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val h = r * 2f * 0.44f
        val stroke = h * 0.085f
        val prevCap = sunPaint.strokeCap
        val prevJoin = sunPaint.strokeJoin
        sunPaint.color = color
        sunPaint.style = Paint.Style.STROKE
        sunPaint.strokeWidth = stroke
        sunPaint.strokeCap = Paint.Cap.ROUND
        sunPaint.strokeJoin = Paint.Join.ROUND

        // Single continuous 8-pointed starburst centered at (cx, cy)
        val rOut = h * 0.50f
        val rIn = h * 0.37f
        autoPath.rewind()
        for (i in 0 until 16) {
            val rad = if (i % 2 == 0) rOut else rIn
            val px = cx + rad * STAR_POINTS[i * 2]
            val py = cy + rad * STAR_POINTS[i * 2 + 1]
            if (i == 0) autoPath.moveTo(px, py) else autoPath.lineTo(px, py)
        }
        autoPath.close()
        canvas.drawPath(autoPath, sunPaint)

        // Centered "A" inside the starburst
        val aw = h * 0.26f
        val ah = h * 0.30f
        autoPath.rewind()
        autoPath.moveTo(cx - aw / 2f, cy + ah / 2f)
        autoPath.lineTo(cx, cy - ah / 2f)
        autoPath.lineTo(cx + aw / 2f, cy + ah / 2f)
        val barY = cy + ah * 0.14f
        val barHalf = aw * 0.32f
        autoPath.moveTo(cx - barHalf, barY)
        autoPath.lineTo(cx + barHalf, barY)
        canvas.drawPath(autoPath, sunPaint)

        sunPaint.strokeCap = prevCap
        sunPaint.strokeJoin = prevJoin
        sunPaint.style = Paint.Style.FILL
    }

    /**
     * A sun [size] across at ([cx], [cy]): a disc and eight rays, turned [turn] of the way
     * round, the rays as long as [shine] says — stubs at the dimmest, full at the brightest.
     */
    private fun drawSun(
        canvas: Canvas, cx: Float, cy: Float, size: Float, turn: Float, shine: Float, color: Int,
        hiddenRays: Int = 0, rayWidth: Float = 0.08f,
    ) {
        sunPaint.color = color
        val wasCap = sunPaint.strokeCap
        sunPaint.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy, size * 0.22f, sunPaint)
        sunPaint.style = Paint.Style.STROKE
        sunPaint.strokeWidth = size * rayWidth
        sunPaint.strokeCap = Paint.Cap.ROUND
        val inner = size * 0.3f
        val outer = inner + size * (0.04f + 0.18f * shine.coerceIn(0f, 1f))
        canvas.save()
        canvas.rotate(turn * 360f, cx, cy)
        for (i in 0 until 8) {
            if ((hiddenRays and (1 shl i)) == 0) {
                canvas.drawLine(cx, cy - inner, cx, cy - outer, sunPaint)
            }
            canvas.rotate(45f, cx, cy)
        }
        canvas.restore()
        sunPaint.strokeCap = wasCap
        sunPaint.style = Paint.Style.FILL
    }

    private fun darkenColor(color: Int, factor: Float): Int {
        val a = color ushr 24
        val r = Math.round(((color ushr 16) and 0xFF) * factor).coerceIn(0, 255)
        val g = Math.round(((color ushr 8) and 0xFF) * factor).coerceIn(0, 255)
        val b = Math.round((color and 0xFF) * factor).coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun drawDndIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        val wasCap = sunPaint.strokeCap
        val r = h * 0.42f
        sunPaint.color = color
        sunPaint.style = Paint.Style.STROKE
        sunPaint.strokeWidth = h * 0.09f
        sunPaint.strokeCap = Paint.Cap.ROUND
        canvas.drawCircle(cx, cy, r, sunPaint)
        canvas.drawLine(cx - r * 0.48f, cy, cx + r * 0.48f, cy, sunPaint)
        sunPaint.strokeCap = wasCap
        sunPaint.style = Paint.Style.FILL
    }

    private fun drawTorchIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        val wasCap = sunPaint.strokeCap
        val wasJoin = sunPaint.strokeJoin
        sunPaint.color = color
        sunPaint.style = Paint.Style.STROKE
        sunPaint.strokeWidth = h * 0.085f
        sunPaint.strokeCap = Paint.Cap.ROUND
        sunPaint.strokeJoin = Paint.Join.ROUND
        val top = cy - h * 0.36f
        val neckY = cy - h * 0.14f
        val bottom = cy + h * 0.40f
        autoPath.rewind()
        autoPath.moveTo(cx - h * 0.24f, top)
        autoPath.lineTo(cx + h * 0.24f, top)
        autoPath.lineTo(cx + h * 0.13f, neckY)
        autoPath.lineTo(cx + h * 0.13f, bottom)
        autoPath.lineTo(cx - h * 0.13f, bottom)
        autoPath.lineTo(cx - h * 0.13f, neckY)
        autoPath.close()
        canvas.drawPath(autoPath, sunPaint)
        canvas.drawLine(cx, top - h * 0.14f, cx, top - h * 0.04f, sunPaint)
        sunPaint.strokeCap = wasCap
        sunPaint.strokeJoin = wasJoin
        sunPaint.style = Paint.Style.FILL
    }

    private fun drawLockIcon(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val bw = size * 0.64f
        val bh = size * 0.48f
        val top = cy - size * 0.04f
        val bodyRect = lockBodyBounds
        bodyRect.set(cx - bw / 2f, top, cx + bw / 2f, top + bh)
        sunPaint.color = color
        sunPaint.style = Paint.Style.FILL
        canvas.drawRoundRect(bodyRect, size * 0.12f, size * 0.12f, sunPaint)

        val sw = size * 0.38f
        val sh = size * 0.34f
        val shackleLeft = cx - sw / 2f
        val shackleTop = top - sh * 0.82f
        sunPaint.style = Paint.Style.STROKE
        sunPaint.strokeWidth = size * 0.1f
        sunPaint.strokeCap = Paint.Cap.ROUND
        val arcRect = lockArcBounds
        arcRect.set(shackleLeft, shackleTop, shackleLeft + sw, shackleTop + sh)
        canvas.drawArc(arcRect, 180f, 180f, false, sunPaint)
        canvas.drawLine(shackleLeft, shackleTop + sh / 2f, shackleLeft, top + size * 0.02f, sunPaint)
        canvas.drawLine(shackleLeft + sw, shackleTop + sh / 2f, shackleLeft + sw, top + size * 0.02f, sunPaint)
        sunPaint.style = Paint.Style.FILL
    }

    companion object {
        /** A control under a finger: half lit, as a portal sheet button is. */
        const val PRESSED = 0.5f

        /** The tiles, in order: what they show, and the name a switch goes out by. */
        val QUICK_ICONS = arrayOf(PanelIcons.SILENT, PanelIcons.BLUETOOTH, PanelIcons.MOBILE_DATA, PanelIcons.WIFI, PanelIcons.SCREENSHOT, PanelIcons.RECORD)
        val QUICK_NAMES = arrayOf("silent", "bluetooth", "data", "wifi")

        /** Unit vectors of the Auto icon's 16-point starburst, precomputed for the draw path. */
        private val STAR_POINTS = FloatArray(32).also { points ->
            for (i in 0 until 16) {
                val angle = Math.toRadians(i * 22.5 - 90.0)
                points[i * 2] = kotlin.math.cos(angle).toFloat()
                points[i * 2 + 1] = kotlin.math.sin(angle).toFloat()
            }
        }

        private const val STROBE_CYCLE_MS = 360L
        private const val STROBE_COUNT = 2

        /** Returns 0..1 intensity for 2 white strobes on the Auto button after [startedAtMs]. */
        fun autoStrobe(nowMs: Long, startedAtMs: Long): Float {
            if (startedAtMs <= 0L) return 0f
            val elapsed = nowMs - startedAtMs
            if (elapsed < 0L || elapsed >= STROBE_COUNT * STROBE_CYCLE_MS) return 0f
            val phase = (elapsed % STROBE_CYCLE_MS) / STROBE_CYCLE_MS.toFloat()
            return kotlin.math.sin(phase * Math.PI).toFloat().coerceIn(0f, 1f)
        }
    }
}
