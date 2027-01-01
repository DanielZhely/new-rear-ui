package com.newrearui.launcher.rear

import androidx.core.graphics.withRotation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.GlassElementKey
import com.newrearui.launcher.data.GlassElementOverride
import com.newrearui.launcher.data.GlassStyle
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelTheme

/**
 * Paints the App Portal's sheet — the buttons, the pinned apps' icons and names a page at
 * a time with their page dots, and the guest's DPI slider and camera switch — over the blur SurfaceFlinger
 * lays under the shell's layer. Needs no View, Context or Resources: the shell draws with
 * it into a surface's hardware canvas from app_process, and the front's preview of the
 * portal (ui.PortalSheetPreview) into its view's. Everything comes in: the [theme],
 * the panel's [face] (app_process has no default typeface, and text drawn without one
 * aborts), and the icons as bitmaps.
 *
 * Its buttons are the control centre's (see CcButton): unbacked glass panes under GLASS —
 * there is no picture of the rear here to bend — and under ORIGINAL outlined as its tiles
 * are. Close is the one filled, in the critical red. The slider is the front's: its glass
 * slider under GLASS, its flat one under ORIGINAL (drawTrack); its value is a button.
 *
 * Laid out by PortalSheet, in panel pixels.
 *
 * Not thread-safe; all painters in a process must draw one at a time (ShellSheet
 * serialises with its DRAW lock; the front draws them all on its main thread) — they share
 * Glass's shaders (uniforms, highlight matrix).
 */
class PortalSheetPainter(var theme: PanelTheme, face: PanelType.Face) {

    /** Active Material You palette when [theme] is [PanelTheme.MATERIAL_YOU]. */
    var palette: MaterialYouPalette = MaterialYouPalette.DEFAULT

    /** Display aspect ratio (fitY / fitX) so icons render physically 1:1 square on non-uniform rear displays. */
    var aspect: Float = 1f

    private var namesTarget: Boolean? = null
    private var namesFrom = 1f
    private var namesTo = 1f
    private var namesAt = 0L

    val isNamesAnimating: Boolean
        get() = namesAt != 0L && android.os.SystemClock.uptimeMillis() - namesAt < NAMES_ANIM_MS

    private fun namesFraction(names: Boolean, nowMs: Long): Float {
        if (namesTarget == null) {
            namesTarget = names
            namesFrom = if (names) 1f else 0f
            namesTo = namesFrom
            namesAt = 0L
            return namesTo
        }
        if (names != namesTarget) {
            namesFrom = currentNamesFraction(nowMs)
            namesTo = if (names) 1f else 0f
            namesAt = nowMs
            namesTarget = names
        }
        return currentNamesFraction(nowMs)
    }

    private fun currentNamesFraction(nowMs: Long): Float {
        if (namesAt == 0L) return namesTo
        val t = ((nowMs - namesAt).toFloat() / NAMES_ANIM_MS).coerceIn(0f, 1f)
        val eased = 1f - (1f - t) * (1f - t) * (1f - t)
        if (t >= 1f) { namesAt = 0L; namesFrom = namesTo }
        return namesFrom + (namesTo - namesFrom) * eased
    }

    /** Its own panes: its own node pool and lens cache, reset at every [draw]. */
    private val glass = GlassPainter()

    /** The Glass settings' style (blur, curve, opaqueness, opaque color) for unbacked panes. */
    var glassStyle: GlassStyle? = null
    /** Whether Liquid Glass refraction is enabled for App Drawer controls. */
    var glassEnabled: Boolean = true
    /** Per-element overrides for Panel/Resume, Front, Close buttons and App Drawer sliders. */
    var elementOverrides: Map<String, GlassElementOverride> = emptyMap()

    private fun elementGlassEnabled(key: String?): Boolean {
        if (!theme.isGlass || !glassEnabled) return false
        if (key == null) return true
        return elementOverrides[key]?.enabled ?: true
    }

    private fun elementGlassStyle(key: String?): GlassStyle? {
        if (key == null) return glassStyle
        val ov = elementOverrides[key]
        return if (ov != null && ov.custom) ov.style else glassStyle
    }

    /** Captured rear display RenderNode in panel units, for blurring and refracting behind buttons. */
    var backdrop: RenderNode? = null
    /** Outer canvas-to-panel scale so [GlassPainter] strips display scale when mapping into panel-space [backdrop]. */
    var backdropScaleX: Float = 1f
    var backdropScaleY: Float = 1f

    /**
     * The body of a clear pane at a rect. The panel's reacts to how bright it is behind
     * it, and to the glass chosen in Glass settings; with nothing to say, clear.
     */
    var paneTint: (RectF) -> Int = { Glass.DISC_TINT }

    /** The names' colour (defaults to crisp white). */
    var ink: Int = 0xFFFFFFFF.toInt()
    /** Only app labels, never action buttons, PIN keys, hints, or DPI controls. */
    var appNameInk: Int? = null

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * Names over the blur. Light ink alone vanished on a light backdrop, so every word on
     * the sheet carries a soft dark shadow: it reads over a white page and a black one.
     */
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        setShadowLayer(4f, 0f, 1.5f, SHADOW)
    }

    /** The face scan's prompt: its own paint so the animated prompt never resizes [text] each frame. */
    private val facePromptText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        setShadowLayer(4f, 0f, 1.5f, SHADOW)
    }

    /**
     * The panel's face, as RearDialView sets its body text: at [PanelType.BODY] (a variable
     * face takes it on its axis) and [TEXT_SIZE] times the face's [PanelType.Face.scale] —
     * Outfit under GLASS, Departure Mono under ORIGINAL, or the one chosen in General.
     */
    var face: PanelType.Face = face
        set(value) {
            if (value === field) return
            field = value
            applyFace()
        }

    /** The apps as a dome turned to this (PortalDome), or null for the grid: set before [draw]. */
    var dome: PortalDome.Pose? = null
        set(value) {
            if (value == field) return
            field = value
        }

    /** Dome icon/grid spacing scale (0.75..1.35). */
    var domeScale: Float = 1f

    /** App index hidden from the grid/dome while its icon is actively morphing open/closed (-1 = none). */
    var hiddenApp: Int = -1
    /** Multiple app indices hidden simultaneously during rapid multi-tap open/retract animations. */
    var hiddenApps: Set<Int> = emptySet()

    private fun applyFace() {
        face.set(text, PanelType.BODY)
        text.textSize = TEXT_SIZE * face.scale
        face.set(facePromptText, PanelType.BODY)
        facePromptText.textSize = facePromptSize()
    }

    private fun facePromptSize(): Float = (TEXT_SIZE * face.scale * 1.48f).coerceIn(24f, 35f)

    /** The buttons' glyphs (Glyphs.draw sets its colour, style and smoothing). */
    private val glyphPaint = Paint()
    private val markClip = Path()

    init { applyFace() }

    private val buttonRect = RectF()
    private val fillRect = RectF()
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val buttonShape = Path()
    private val iconRect = RectF()
    private val markBox = RectF()

    private var cachedLabelsSrc: List<String>? = null
    private var cachedLabelsWidth = Float.NaN
    private var cachedLabelsSize = Float.NaN
    private var cachedLabelsFace: PanelType.Face? = null
    private var cachedLabels: Array<String?> = emptyArray()

    private var cachedPromptSrc: String? = null
    private var cachedPromptWidth = Float.NaN
    private var cachedPromptSize = Float.NaN
    private var cachedPromptFace: PanelType.Face? = null
    private var cachedPromptTheme: PanelTheme? = null
    private var cachedPrompt: String? = null

    private fun ellipsizedFacePrompt(s: String, width: Float): String {
        val size = facePromptText.textSize
        if (s == cachedPromptSrc && width == cachedPromptWidth && size == cachedPromptSize &&
            face === cachedPromptFace && theme == cachedPromptTheme && cachedPrompt != null) {
            return cachedPrompt!!
        }
        val out = ellipsizeWith(facePromptText, s, width)
        cachedPromptSrc = s
        cachedPromptWidth = width
        cachedPromptSize = size
        cachedPromptFace = face
        cachedPromptTheme = theme
        cachedPrompt = out
        return out
    }

    private fun ellipsize(s: String, width: Float): String = ellipsizeWith(text, s, width)

    private fun ellipsizeWith(paint: Paint, s: String, width: Float): String {
        if (paint.measureText(s) <= width) return s
        val n = paint.breakText(s, true, width - paint.measureText("…"), null)
        return s.take(n).trimEnd() + "…"
    }

    private fun ellipsizedAppLabel(index: Int, labels: List<String>, width: Float): String {
        if (index !in labels.indices) return ""
        val w = kotlin.math.floor(width).coerceAtLeast(1f)
        if (labels !== cachedLabelsSrc || w != cachedLabelsWidth || text.textSize != cachedLabelsSize || face !== cachedLabelsFace) {
            cachedLabelsSrc = labels
            cachedLabelsWidth = w
            cachedLabelsSize = text.textSize
            cachedLabelsFace = face
            cachedLabels = arrayOfNulls(labels.size)
        }
        return cachedLabels[index] ?: ellipsize(labels[index], w).also { cachedLabels[index] = it }
    }

    /**
     * The back's lock as it is to be drawn (BackLock): [title] over a dot for each of the [entered]
     * characters, the keypad, and [message] under it — red when [wrong]. [pressedKey] is the key
     * under a finger (PortalSheet.keypad's index), -1 none.
     */
    class LockLook(
        val title: String, val entered: Int, val message: String?, val wrong: Boolean, val pressedKey: Int,
        /** The keypad shown: a PIN's. Without it only the words (a lock the back cannot take yet). */
        val keys: Boolean = true,
        /** What takes the code: a PIN's keypad, a pattern's dots, a password's keyboard. */
        val kind: BackLock.Kind = BackLock.Kind.PIN,
        /** A pattern's dots so far, in order, and where the finger is (null: lifted). */
        val pattern: List<Int> = emptyList(),
        val finger: Pair<Float, Float>? = null,
        /** The keyboard's page (PortalSheet.KB_LOWER and the rest). */
        val page: Int = PortalSheet.KB_LOWER,
        /**
         * The code was right: how far through its leaving the lock is, 0 to 1 ([drawUnlock]) —
         * its keys run together into one pill, a tick is drawn in it, and it goes. Under 0: not
         * leaving.
         */
        val unlocking: Float = -1f,
        val facePrompt: String? = null,
    ) {
        val unlockDuration get() = if (facePrompt == null) UNLOCK_MS else FACE_UNLOCK_MS
        fun pressing(key: Int) = LockLook(title, entered, message, wrong, key, keys, kind, pattern, finger, page, unlocking, facePrompt)
        fun unlocking(t: Float) = LockLook(title, entered, message, wrong, -1, keys, kind, pattern, finger, page, t, facePrompt)
    }

    /** A slider as it is to be drawn: the thumb [fraction] of the way along, the value saying [label]. */
    class SliderLook(val fraction: Float, val label: String)

    /**
     * The sheet at [progress] (0 shut, 1 open), its contents scrolled up by [scroll] (0 to
     * PortalSheet.STRIP, the slider's row coming in under them), laid out as [layout] has
     * it, showing page [page] (fractional while the pages move). [icons] and [labels] are
     * the pinned apps', standing straight on the blur with nothing behind them, their names
     * left out without [names] (the layout's icons then grow into their room); with a guest
     * the layout's three buttons stand above them, [guestOnTop] picking Panel or Resume for
     * the first, and the DPI [slider] under them, [guestIcon] at its start, and under that
     * the "Keep right of the cameras" switch, on with [keepRight].
     *
     * The contents arrive as the control centre's do (Arrival, on [progress]): fading in as
     * one layer, sliding up into place (PortalSheet.arrivalShift), each piece — a button, an
     * app's icon and name, the slider, its value — growing about its own middle; the
     * buttons and the grid on the one curve. Pages sliding sideways fade into the sides,
     * and the contents scrolled up fade into the top edge, sharp to blurred to nothing
     * (EdgeFade, [faded]).
     *
     * Glass panes are unbacked — the shell has no picture of the rear to bend — and every
     * rect is moved rather than the canvas.
     *
     * [pressed] (0 to 2, -1 none) is a button under a finger: half lit, as a control centre
     * tile coming on. Close is lit already. [PRESS_VALUE] is the slider's value, [PRESS_THUMB]
     * the thumb held.
     *
     * Each button wears a mark left of its name, the two centred together
     * (PortalSheet.labelled): Panel the dashboard glyph, Front flip-to-front, Close a
     * cross — in the theme's own set (Glyphs.draw). Resume wears [guestIcon], the app it
     * brings back, as a small rounded icon; the dashboard glyph without one.
     */
    fun draw(
        canvas: Canvas, progress: Float, scroll: Float, layout: PortalSheet.Layout, page: Float,
        icons: List<Bitmap?>, labels: List<String>,
        guestOnTop: Boolean, pressed: Int = -1,
        guestIcon: Bitmap? = null, slider: SliderLook? = null, names: Boolean = true,
        width: SliderLook? = null,
        keepRight: Boolean = false,
        keepRightHidden: Boolean = false,
        lock: LockLook? = null,
        keypad: PortalSheet.Keypad? = null,
        grid: PortalSheet.PatternGrid? = null,
        keyboard: PortalSheet.Keyboard? = null,
        rotation: Int = 0,
    ) {
        val arrived = Arrival.of(progress)
        if (arrived <= 0.004f) return
        glass.beginFrame(Panel.WIDTH, Panel.HEIGHT, backdropScaleX, backdropScaleY)
        glass.configure(glassStyle)
        text.color = ink
        val w = Panel.WIDTH.toFloat(); val h = Panel.HEIGHT.toFloat()
        val g = Arrival.scale(progress)
        val dy = PortalSheet.arrivalShift(progress) - scroll
        val saved = canvas.save()
        try {
            // Faded as one picture, as the control centre is: glass cannot take a paint's alpha.
            if (arrived < 0.996f) canvas.saveLayerAlpha(0f, 0f, w, h, (255 * arrived).toInt())
            if (lock != null && keypad != null) {
                when {
                    lock.facePrompt != null -> drawFaceScan(canvas, keypad, dy + scroll, g, lock)
                    lock.kind == BackLock.Kind.PATTERN && grid != null -> drawPattern(canvas, keypad, grid, dy + scroll, lock)
                    lock.kind == BackLock.Kind.PASSWORD && keyboard != null -> drawKeyboard(canvas, keypad, keyboard, dy + scroll, g, lock)
                    else -> drawLock(canvas, keypad, dy + scroll, g, lock)
                }
                return
            }
            // With more apps than a page holds they scroll sideways and stop anywhere: the
            // sides always fade, so a column part-way in is not cut off hard.
            // The dome fades its own edges, all four (drawDome): not the grid's sides over them.
            // Both drawer modes use big progressive left camera blur and normal right Gaussian blur.
            val paging = dome == null
            val drawLeft = 0f
            faded(canvas, drawLeft, layout.left, sides = paging, top = PortalSheet.topFade(scroll)) { c ->
                drawUpper(c, dy, g, layout, page, icons, labels, guestOnTop, pressed, guestIcon, names, drawLeft)
            }
            if (layout.buttons.isNotEmpty()) {
                drawTopButtons(canvas, dy, g, layout, guestOnTop, pressed, guestIcon, PortalSheet.topFade(scroll))
            }
            if (guestOnTop && layout.slider != null && scroll < HINT_FADE_DISTANCE) {
                drawSliderHint(canvas, layout.emptyX, dy, scroll)
            }
            val s = layout.slider
            if (s != null && slider != null && scroll > 0.5f && s.track.top + dy < h) drawSlider(canvas, s, dy, g, slider, pressed, PRESS_VALUE, PRESS_THUMB) { c, box ->
                guestIcon?.let { drawAppMark(c, it, box.left, box.top, PortalSheet.SLIDER_ICON) }
            }
            val wr = layout.width
            if (wr != null && width != null && scroll > 0.5f && wr.track.top + dy < h) drawSlider(canvas, wr, dy, g, width, pressed, PRESS_WIDTH_VALUE, PRESS_WIDTH_THUMB) { c, box ->
                drawWidthMark(c, box)
            }
            val t = layout.toggle
            if (t != null && !keepRightHidden && scroll > 0.5f && t.row.top + dy < h) drawToggle(canvas, t, dy, g, keepRight, pressed)
            if (scroll > .5f) layout.rotations.forEachIndexed { index, box ->
                if (box.top + dy < h) drawRotation(canvas, box, dy, g, index, rotation, pressed)
            }
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    /** A joined-line up arrow marks the hidden per-app DPI and width controls. */
    private fun drawSliderHint(canvas: Canvas, centerX: Float, dy: Float, scroll: Float) {
        val label = "SWIPE UP FOR DPI, WIDTH + ROTATION"
        val oldSize = text.textSize
        val oldColor = text.color
        val oldAlign = text.textAlign
        val fade = (1f - scroll / HINT_FADE_DISTANCE).coerceIn(0f, 1f)
        val alpha = (255f * fade).toInt()
        val baseline = Panel.HEIGHT - HINT_BOTTOM_GAP + dy
        text.textSize = HINT_TEXT_SIZE * face.scale
        val labelWidth = text.measureText(label)
        val totalWidth = HINT_ARROW_WIDTH + HINT_GAP + labelWidth
        val left = centerX - totalWidth / 2f
        val arrowX = left + HINT_ARROW_WIDTH / 2f
        hintArrowPaint.color = (ink and 0x00FFFFFF) or (alpha shl 24)
        hintArrow.rewind()
        hintArrow.moveTo(arrowX, baseline)
        hintArrow.lineTo(arrowX, baseline - HINT_ARROW_HEIGHT)
        hintArrow.lineTo(arrowX - HINT_ARROW_HEAD, baseline - HINT_ARROW_HEIGHT + HINT_ARROW_HEAD)
        hintArrow.moveTo(arrowX, baseline - HINT_ARROW_HEIGHT)
        hintArrow.lineTo(arrowX + HINT_ARROW_HEAD, baseline - HINT_ARROW_HEIGHT + HINT_ARROW_HEAD)
        canvas.drawPath(hintArrow, hintArrowPaint)
        text.color = (ink and 0x00FFFFFF) or (alpha shl 24)
        text.textAlign = Paint.Align.LEFT
        canvas.drawText(label, left + HINT_ARROW_WIDTH + HINT_GAP, baseline - HINT_TEXT_LIFT, text)
        text.textAlign = oldAlign
        text.color = oldColor
        text.textSize = oldSize
    }

    /** [block] drawn grown to [g] of its size about [cx], [cy]: one piece of the sheet arriving. */
    private inline fun grown(canvas: Canvas, cx: Float, cy: Float, g: Float, block: () -> Unit) {
        if (g >= 0.9999f) { block(); return }
        val saved = canvas.save()
        try {
            canvas.scale(g, g, cx, cy)
            block()
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    /**
     * [block] drawn within the pages' width (from [l], the layout's, to PortalSheet.PAGES_RIGHT), faded at the [sides] (pages moving) and at the
     * [top] (on at that strength: the scroll's) as EdgeFade has it: sharp, then a blurred
     * copy over it on the way, then nothing. With neither, drawn as it is. The blur needs a
     * hardware canvas (a RenderNode with a RenderEffect); on a software one the fade alone.
     */
    private fun faded(canvas: Canvas, l: Float, contentLeft: Float, sides: Boolean, top: Float, block: (Canvas) -> Unit) {
        val r = PortalSheet.PAGES_RIGHT
        val h = Panel.HEIGHT.toFloat()
        val clip = canvas.save()
        try {
            canvas.clipRect(l, 0f, r, h)
            if (!sides && top <= 0.001f) { block(canvas); return }
            val recorder = canvas as? android.graphics.RecordingCanvas
            if (recorder != null && sides && android.os.Build.VERSION.SDK_INT >= 33) {
                content.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val inner = content.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    block(inner)
                } finally {
                    content.endRecording()
                }
                val blurStart = contentLeft.coerceIn(l, r)
                val rightStart = (r - EdgeFade.BAND).coerceAtLeast(blurStart)
                if (cachedCamBlurEffect == null || cachedBlurStart != blurStart || cachedRightStart != rightStart) {
                    val hShader = camProgBlurHShader
                    hShader.setFloatUniform("leftStart", blurStart)
                    hShader.setFloatUniform("leftBand", CAM_BLUR_BAND)
                    hShader.setFloatUniform("leftMaxRadius", CAM_BLUR_MAX_RADIUS)
                    hShader.setFloatUniform("rightStart", rightStart)
                    hShader.setFloatUniform("rightBand", EdgeFade.BAND)
                    hShader.setFloatUniform("rightMaxRadius", EdgeFade.BLUR)
                    val vShader = camProgBlurVShader
                    vShader.setFloatUniform("leftStart", blurStart)
                    vShader.setFloatUniform("leftBand", CAM_BLUR_BAND)
                    vShader.setFloatUniform("leftMaxRadius", CAM_BLUR_MAX_RADIUS)
                    vShader.setFloatUniform("rightStart", rightStart)
                    vShader.setFloatUniform("rightBand", EdgeFade.BAND)
                    vShader.setFloatUniform("rightMaxRadius", EdgeFade.BLUR)
                    val passH = RenderEffect.createRuntimeShaderEffect(hShader, "content")
                    val passV = RenderEffect.createRuntimeShaderEffect(vShader, "content")
                    cachedCamBlurEffect = RenderEffect.createChainEffect(passV, passH)
                    cachedBlurStart = blurStart
                    cachedRightStart = rightStart
                }
                leftCamNode.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val camRec = leftCamNode.beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    camRec.drawRenderNode(content)
                } finally {
                    leftCamNode.endRecording()
                }
                leftCamNode.setRenderEffect(cachedCamBlurEffect)

                val layer = canvas.saveLayer(l, 0f, r, h, null)
                recorder.drawRenderNode(leftCamNode)
                mask(canvas, l, contentLeft, sides = true, top = top, blurred = false)
                canvas.restoreToCount(layer)
            } else {
                val layer = canvas.saveLayer(l, 0f, r, h, null)
                block(canvas)
                mask(canvas, l, contentLeft, sides = sides, top = top, blurred = false)
                canvas.restoreToCount(layer)
            }
        } finally {
            canvas.restoreToCount(clip)
        }
    }

    /**
     * The masks over a layer of the contents, DST_IN: the sides' across the pages' width
     * and the top's down from the top edge — for the sharp copy, or the [blurred] one, which
     * is blurred at one edge only (the sides' while pages move) and fades as the sharp does
     * at the other.
     */
    private fun mask(canvas: Canvas, l: Float, contentLeft: Float, sides: Boolean, top: Float, blurred: Boolean) {
        val r = PortalSheet.PAGES_RIGHT
        val h = Panel.HEIGHT.toFloat()
        if (sides) {
            maskPaint.shader = sideShader(l, contentLeft, blurred)
            canvas.drawRect(l, 0f, r, h, maskPaint)
        }
        if (top > 0.001f) {
            // The blurred copy is the sides' when they fade; the top's only without them.
            val colours = if (blurred && !sides) EdgeFade.blurMask(top) else EdgeFade.sharpMask(top)
            maskPaint.shader = LinearGradient(0f, 0f, 0f, EdgeFade.BAND, colours, EdgeFade.positions(), Shader.TileMode.CLAMP)
            canvas.drawRect(l, 0f, r, h, maskPaint)
        }
    }

    /** The sides' mask across [l]..[PortalSheet.PAGES_RIGHT]: fades only behind the cameras (left of [lensRight]), opaque in usable space. */
    private fun sideShader(l: Float, contentLeft: Float, blurred: Boolean): Shader {
        if (cachedSidesLeft != l || cachedSidesContentLeft != contentLeft) {
            cachedSides.fill(null)
            cachedSidesLeft = l
            cachedSidesContentLeft = contentLeft
        }
        cachedSides[if (blurred) 1 else 0]?.let { return it }
        val r = PortalSheet.PAGES_RIGHT
        val span = (r - l).coerceAtLeast(1f)
        val lensRight = (contentLeft - PortalSheet.LENS_GAP).coerceAtLeast(l)
        val leftStart = 0f
        val leftEnd = (lensRight - l) / span
        val rightBand = EdgeFade.BAND / span
        val stops = EdgeFade.positions()
        val leftColours = if (blurred) EdgeFade.blurMask() else EdgeFade.cameraSharpMask()
        val rightColours = if (blurred) EdgeFade.blurMask() else EdgeFade.sharpMask()
        val n = stops.size
        val pos = FloatArray(2 * n) { i ->
            if (i < n) leftStart + stops[i] * (leftEnd - leftStart)
            else 1f - stops[2 * n - 1 - i] * rightBand
        }
        val col = IntArray(2 * n) { i -> if (i < n) leftColours[i] else rightColours[2 * n - 1 - i] }
        return LinearGradient(l, 0f, r, 0f, col, pos, Shader.TileMode.CLAMP).also { cachedSides[if (blurred) 1 else 0] = it }
    }

    private val content = RenderNode("portal-sheet-content")
    private val leftCamNode = RenderNode("portal-sheet-left-cam-blur")
    private val camProgBlurHShader by lazy {
        android.graphics.RuntimeShader(CAM_PROG_BLUR_H_AGSL)
    }
    private val camProgBlurVShader by lazy {
        android.graphics.RuntimeShader(CAM_PROG_BLUR_V_AGSL)
    }
    private var cachedCamBlurEffect: RenderEffect? = null
    private var cachedBlurStart = Float.NaN
    private var cachedRightStart = Float.NaN
    private val maskPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val cachedSides = arrayOfNulls<Shader>(2)
    /** The draw left and content left [cachedSides] were made for. */
    private var cachedSidesLeft = Float.NaN
    private var cachedSidesContentLeft = Float.NaN

    /** Fixed top action buttons drawn outside the page-blur layer for silky 120Hz scrolling. */
    private fun drawTopButtons(
        canvas: Canvas,
        dy: Float,
        g: Float,
        layout: PortalSheet.Layout,
        guestOnTop: Boolean,
        pressed: Int,
        guestIcon: Bitmap?,
        topFade: Float,
    ) {
        val m = text.fontMetrics
        val middle = -(m.ascent + m.descent) / 2f
        val buttonNames = PortalSheet.buttonNames(guestOnTop)
        layout.buttons.forEachIndexed { i, b ->
            val topAlpha = if (topFade > 0.001f && b.bottom + dy < EdgeFade.BAND) {
                (((b.bottom + dy) / EdgeFade.BAND).coerceIn(0f, 1f) * (1f - topFade * 0.7f))
            } else 1f
            if (topAlpha <= 0.004f) return@forEachIndexed
            val savedLayer = if (topAlpha < 0.996f) canvas.saveLayerAlpha(null, (255 * topAlpha).toInt()) else -1
            try {
                grown(canvas, b.centerX, b.centerY + dy, g) {
                    val r = buttonRect
                    r.set(b.left, b.top + dy, b.right, b.bottom + dy)
                    val close = i == 2
                    val btnKey = when (i) {
                        0 -> GlassElementKey.PORTAL_PANEL
                        1 -> GlassElementKey.PORTAL_FRONT
                        else -> GlassElementKey.PORTAL_CLOSE
                    }
                    val softRadius = minOf(r.width(), r.height()) * 0.44f
                    drawButton(
                        canvas, r,
                        if (close) 1f else if (pressed == i) 0.5f else 0f,
                        close, radius = softRadius, elementKey = btnKey,
                    )
                    val app = if (i == 0 && !guestOnTop) guestIcon else null
                    val mark = if (app != null) PortalSheet.APP_MARK else PortalSheet.MARK_H
                    val name = ellipsize(buttonNames[i], PortalSheet.labelRoom(b, mark))
                    val at = PortalSheet.labelled(b, mark, mark, text.measureText(name))
                    if (app != null) drawAppMark(canvas, app, at.markLeft, at.markTop + dy, PortalSheet.APP_MARK)
                    else drawGlyph(canvas, BUTTON_GLYPHS[i], at.markLeft, at.markTop + dy)
                    canvas.drawText(name, at.textCenterX, r.centerY() + middle, text)
                }
            } finally {
                if (savedLayer >= 0) canvas.restoreToCount(savedLayer)
            }
        }
    }

    /** The buttons, the pages of apps and their dots, [dy] down, each piece grown to [g]. */
    private fun drawUpper(
        canvas: Canvas, dy: Float, g: Float, layout: PortalSheet.Layout, page: Float,
        icons: List<Bitmap?>, labels: List<String>, guestOnTop: Boolean, pressed: Int, guestIcon: Bitmap?,
        names: Boolean, drawLeft: Float = layout.pagesLeft,
    ) {
        // The dome is the whole of the sheet's upper part: under the buttons, which stand over it.
        dome?.let { pose -> drawDome(canvas, dy, g, layout, pose, icons) }
        if (labels.isEmpty() && layout.buttons.isEmpty()) {
            canvas.drawText("Pin apps in the app on the front", layout.emptyX, layout.emptyY + dy, text)
        }
        // The dome was drawn first, under the buttons (drawn in drawTopButtons): no pages.
        if (dome != null) return
        // Every page any of which shows, each its stride across: the one the scroll is on,
        // and its neighbours either side (a page is no wider than what shows).
        // During drawer arrival (g < 1), cascade rows with subtle organic stagger & parallax lift,
        // and apply tactile press scale (0.90) to a held app icon.
        val arriving = g < 0.996f
        val baseProgress = ((g - Arrival.GROW_FROM) / (1f - Arrival.GROW_FROM)).coerceIn(0f, 1f)
        iconPaint.alpha = 255
        val nf = namesFraction(names, android.os.SystemClock.uptimeMillis())
        val first = kotlin.math.floor(page).toInt()
        for (p in first - 1..first + 2) {
            if (p !in 0 until layout.pages) continue
            val dx = (p - page) * layout.pageStride
            layout.slots.forEachIndexed { slot, c ->
                val i = layout.appAt(p, slot)
                if (i < 0) return@forEachIndexed
                // Wholly past the sides' fades: not drawn.
                if (c.right + dx < drawLeft || c.left + dx > PortalSheet.PAGES_RIGHT) return@forEachIndexed
                val itemG: Float
                val itemLift: Float
                val itemAlpha: Float
                if (arriving) {
                    val row = layout.slots.count { it.top < c.top - 1f && kotlin.math.abs(it.left - c.left) < 1f }
                    val col = layout.slots.count { kotlin.math.abs(it.top - c.top) < 1f && it.left < c.left - 1f }
                    val lag = (row * 0.024f + col * 0.008f).coerceAtMost(0.10f)
                    val localT = ((baseProgress - lag) / (1f - lag)).coerceIn(0f, 1f)
                    itemG = 0.84f + 0.16f * localT
                    itemLift = (1f - localT) * 18f
                    itemAlpha = localT
                } else {
                    itemG = 1f
                    itemLift = 0f
                    itemAlpha = 1f
                }
                if (itemAlpha <= 0.004f) return@forEachIndexed
                val isAppPressed = pressed == PRESS_APP + i
                val finalScale = itemG * (if (isAppPressed) 0.90f else 1f)
                val finalDy = dy + itemLift
                iconPaint.alpha = (255 * itemAlpha * (if (isAppPressed) 0.86f else 1f)).toInt().coerceIn(0, 255)
                // The icon and its name, one piece.
                grown(canvas, c.centerX + dx, c.centerY + finalDy, finalScale) {
                    if (i != hiddenApp && i !in hiddenApps) {
                        icons.getOrNull(i)?.let { bmp ->
                            val ic = PortalSheet.icon(c, nf)
                            setSquareIconRect(iconRect, ic.left + dx, ic.top + finalDy, ic.right + dx, ic.bottom + finalDy, bmp.width.toFloat() / bmp.height.coerceAtLeast(1))
                            canvas.drawBitmap(bmp, null, iconRect, iconPaint)
                        }
                    }
                    if (nf > 0.02f && i < labels.size) {
                        val controlColor = text.color
                        val labelColor = appNameInk ?: ink
                        val ta = ((labelColor ushr 24) * nf * itemAlpha).toInt().coerceIn(0, 255)
                        text.color = labelColor
                        text.alpha = ta
                        if (nf * itemAlpha < 0.99f) {
                            val shA = (((SHADOW ushr 24) and 0xFF) * nf * nf * itemAlpha).toInt().coerceIn(0, 255)
                            text.setShadowLayer(4f, 0f, 1.5f, (SHADOW and 0x00FFFFFF) or (shA shl 24))
                        }
                        canvas.drawText(ellipsizedAppLabel(i, labels, c.width - 8f), c.centerX + dx, PortalSheet.nameBaseline(c) + finalDy, text)
                        text.color = controlColor
                        if (nf * itemAlpha < 0.99f) text.setShadowLayer(4f, 0f, 1.5f, SHADOW)
                    }
                }
            }
        }
        iconPaint.alpha = 255
        // Separator line between pinned apps and the rest, both ends fading out over a short span.
        layout.separatorX?.let { baseX ->
            val sx = baseX - page * layout.pageStride
            if (sx in (layout.pagesLeft - SEP_WIDTH)..(PortalSheet.PAGES_RIGHT + SEP_WIDTH) && layout.slots.isNotEmpty()) {
                val top = layout.slots.first().top + dy
                val bottom = layout.slots.last().bottom + dy
                drawSeparator(canvas, sx, top, bottom)
            }
        }
        // The dots: the page showing lit, the others faint, lit as it comes in.
        if (layout.dots.isNotEmpty()) {
            dotPaint.setShadowLayer(4f, 0f, 1.5f, SHADOW)
            layout.dots.forEachIndexed { i, d ->
                val near = (1f - kotlin.math.abs(i - page)).coerceIn(0f, 1f)
                dotPaint.color = (ink and 0x00FFFFFF) or (Math.round(255 * (DOT_FAINT + (1f - DOT_FAINT) * near)) shl 24)
                canvas.drawCircle(d.centerX, d.centerY + dy, DOT_R, dotPaint)
            }
        }
    }

    /**
     * The slider's row, [dy] down: the guest's icon, the track with its fill up to the
     * thumb, the thumb, and the value as a button (a tap on it is Default) — three pieces,
     * each grown to [g] about its middle.
     */
    /**
     * A slider's row, [dy] down, grown to [g]: [mark] in its icon's box, the track, and the value,
     * lit while [pressed] is [pressValue], the thumb held while it is [pressThumb].
     */
    private inline fun drawSlider(
        canvas: Canvas, s: PortalSheet.Slider, dy: Float, g: Float, look: SliderLook,
        pressed: Int, pressValue: Int, pressThumb: Int, mark: (Canvas, android.graphics.RectF) -> Unit,
    ) {
        grown(canvas, s.icon.centerX, s.icon.centerY + dy, g) {
            fillRect.set(s.icon.left, s.icon.top + dy, s.icon.right, s.icon.bottom + dy)
            mark(canvas, fillRect)
        }
        val accent = if (theme.isGlass) {
            if (pressThumb == PRESS_WIDTH_THUMB) GlassControlColors.WIDTH else GlassControlColors.DPI
        } else RearThemeLook.accent(theme, palette)
        grown(canvas, s.track.centerX, s.track.centerY + dy, g) { drawTrack(canvas, s, dy, look, pressed == pressThumb, accent) }
        grown(canvas, s.value.centerX, s.value.centerY + dy, g) {
            val m = text.fontMetrics
            val middle = -(m.ascent + m.descent) / 2f
            buttonRect.set(s.value.left, s.value.top + dy, s.value.right, s.value.bottom + dy)
            drawButton(canvas, buttonRect, if (pressed == pressValue) 0.5f else 0f, false, elementKey = GlassElementKey.PORTAL_SLIDER)
            canvas.drawText(ellipsize(look.label, buttonRect.width() - 12f), buttonRect.centerX(), buttonRect.centerY() + middle, text)
        }
    }

    private val scanner = FaceScanPainter()

    private fun drawFaceScan(canvas: Canvas, k: PortalSheet.Keypad, dy: Float, g: Float, look: LockLook) {
        val accent = if (theme.isGlass) ink else RearThemeLook.accent(theme, palette)
        val cy = 193f + dy
        grown(canvas, k.centerX, cy, g) {
            scanner.draw(canvas, k.centerX, cy, aspect, ink, accent, look.unlocking)
        }
        if (look.unlocking >= 0f) return
        facePromptText.color = ink
        canvas.drawText(ellipsizedFacePrompt(look.facePrompt.orEmpty(), k.infoRight - k.infoLeft),
            k.centerX, 351f + dy, facePromptText)
        val key = k.faceKey
        grown(canvas, key.centerX, key.centerY + dy, g) {
            buttonRect.set(key.left, key.top + dy, key.right, key.bottom + dy)
            drawButton(canvas, buttonRect, 0f, close = false, oval = true)
            scanner.keypad(canvas, key.centerX, key.centerY + dy, aspect, ink)
        }
        drawLockCloseButton(canvas, k, dy, g, look)
    }

    /**
     * The lock, [dy] down, grown to [g]: its words, a dot for each character typed (an empty ring
     * for none yet), the keys as the sheet's buttons — back and enter as glyphs — and the message.
     */
    private fun drawLock(canvas: Canvas, k: PortalSheet.Keypad, dy: Float, g: Float, look: LockLook) {
        if (look.unlocking >= 0f) { drawUnlock(canvas, k.keys, dy, look.unlocking, round = true); return }
        drawLockLine(canvas, k.centerX, k.infoRight - k.infoLeft, k.titleY + dy, k.dotsY + dy, look)
        // The keys: rounded pills of the sheet's glass, their figures large.
        val size = text.textSize
        text.textSize = k.keys[0].height * KEY_TEXT
        val km = text.fontMetrics
        val keyMiddle = -(km.ascent + km.descent) / 2f
        k.keys.forEachIndexed { i, box ->
            grown(canvas, box.centerX, box.centerY + dy, g) {
                buttonRect.set(box.left, box.top + dy, box.right, box.bottom + dy)
                drawButton(
                    canvas, buttonRect, if (look.pressedKey == i) 0.5f else 0f, false,
                    radius = k.cornerRadiusX, radiusY = k.cornerRadiusY,
                )
                val label = when (i) {
                    PortalSheet.KEY_BACK -> "⌫"
                    PortalSheet.KEY_OK -> "OK"
                    else -> PortalSheet.keyDigit(i).toString()
                }
                text.color = ink
                canvas.drawText(label, buttonRect.centerX(), buttonRect.centerY() + keyMiddle, text)
            }
        }
        text.textSize = size
        drawLockCloseButton(canvas, k, dy, g, look)
    }

    /** Circular dismiss button with an X in the middle-left gap between the two rear camera lenses. */
    private fun drawLockCloseButton(canvas: Canvas, k: PortalSheet.Keypad, dy: Float, g: Float, look: LockLook) {
        if (look.unlocking >= 0f) return
        val b = k.lockClose
        val lit = look.pressedKey == PRESS_LOCK_CLOSE
        grown(canvas, b.centerX, b.centerY + dy, g) {
            buttonRect.set(b.left, b.top + dy, b.right, b.bottom + dy)
            drawButton(canvas, buttonRect, if (lit) 0.5f else 0f, close = false, oval = true)
            val rx = b.width * 0.21f
            val ry = b.height * 0.21f
            val cx = buttonRect.centerX()
            val cy = buttonRect.centerY()
            val p = markPaint
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            p.strokeWidth = 4.2f
            p.color = ink
            p.alpha = 255
            canvas.drawLine(cx - rx, cy - ry, cx + rx, cy + ry, p)
            canvas.drawLine(cx + rx, cy - ry, cx - rx, cy + ry, p)
            p.strokeCap = Paint.Cap.BUTT
        }
    }

    /**
     * The lock's one line at the top, small: what went wrong (red), else a dot for each character
     * typed, else what to do. [textY] the words' baseline, [dotsY] the dots' middle.
     */
    private fun drawLockLine(canvas: Canvas, cx: Float, room: Float, textY: Float, dotsY: Float, look: LockLook) {
        val size0 = text.textSize
        text.textSize = size0 * TITLE_SCALE
        when {
            look.message != null -> {
                text.color = if (look.wrong) Panel.Palette.CRIT else ink
                canvas.drawText(ellipsize(look.message, room), cx, textY, text)
            }
            look.entered > 0 -> {
                val step = LOCK_DOT_R * 3f
                val shown = minOf(look.entered, (room / step).toInt())
                markPaint.style = Paint.Style.FILL
                markPaint.color = ink
                var x = cx - (shown - 1) * step / 2f
                repeat(shown) { canvas.drawCircle(x, dotsY, LOCK_DOT_R, markPaint); x += step }
            }
            else -> {
                text.color = ink
                val pinPrompt = look.title.startsWith("Enter PIN")
                if (pinPrompt) text.textSize = size0 * PIN_PROMPT_SCALE
                canvas.drawText(ellipsize(look.title, room), cx, textY + if (pinPrompt) PIN_PROMPT_OFFSET_Y else 0f, text)
            }
        }
        text.color = ink
        text.textSize = size0
    }

    /**
     * A pattern lock: the nine dots, the ones joined grown into rings, lines from dot to dot and
     * on to the finger — the accent, red when it was wrong — and the words in their column.
     */
    private fun drawPattern(canvas: Canvas, k: PortalSheet.Keypad, grid: PortalSheet.PatternGrid, dy: Float, look: LockLook) {
        if (look.unlocking >= 0f) {
            // The nine dots, each as a bead of glass the size of its ring.
            val ring = grid.reach * 0.7f
            drawUnlock(canvas, grid.centers.map { (x, y) -> PortalSheet.Box(x - ring * grid.aspect, y - ring, x + ring * grid.aspect, y + ring) }, dy, look.unlocking, round = true)
            return
        }
        drawLockCloseButton(canvas, k, dy, 1f, look)
        drawLockLine(canvas, k.centerX, k.infoRight - k.infoLeft, k.titleY + dy, k.dotsY + dy, look)
        val accent = if (look.wrong) Panel.Palette.CRIT else RearThemeLook.accent(theme, palette)
        val p = markPaint
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        if (look.pattern.isNotEmpty()) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = PATTERN_LINE
            p.color = accent
            p.alpha = 200
            val path = Path()
            look.pattern.forEachIndexed { i, c ->
                val (x, y) = grid.centers[c]
                if (i == 0) path.moveTo(x, y + dy) else path.lineTo(x, y + dy)
            }
            look.finger?.let { (fx, fy) -> path.lineTo(fx, fy + dy) }
            canvas.drawPath(path, p)
            p.alpha = 255
        }
        grid.centers.forEachIndexed { i, (x, y) ->
            val on = i in look.pattern
            p.style = Paint.Style.FILL
            p.color = if (on) accent else ink
            // Ovals in panel units, round on the glass (grid.aspect).
            val r = if (on) PATTERN_DOT * 1.6f else PATTERN_DOT
            fillRect.set(x - r * grid.aspect, y + dy - r, x + r * grid.aspect, y + dy + r)
            canvas.drawOval(fillRect, p)
            if (on) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2f
                val ring = grid.reach * 0.7f
                fillRect.set(x - ring * grid.aspect, y + dy - ring, x + ring * grid.aspect, y + dy + ring)
                canvas.drawOval(fillRect, p)
            }
        }
    }

    /**
     * A password lock: the words and a dot for each character on a line at the top, the message
     * under the dots when there is one, and the keyboard's page under them, its keys the sheet's
     * glass, rounded.
     */
    private fun drawKeyboard(canvas: Canvas, k: PortalSheet.Keypad, kb: PortalSheet.Keyboard, dy: Float, g: Float, look: LockLook) {
        if (look.unlocking >= 0f) { drawUnlock(canvas, kb.keys.map { it.box }, dy, look.unlocking, round = false); return }
        drawLockCloseButton(canvas, k, dy, g, look)
        val size0 = text.textSize
        drawLockLine(canvas, kb.centerX, kb.right - kb.left, kb.titleY + dy, kb.dotsY + dy, look)
        text.textSize = kb.keys[0].box.height * KB_TEXT
        val km = text.fontMetrics
        val mid = -(km.ascent + km.descent) / 2f
        kb.keys.forEachIndexed { i, key ->
            val b = key.box
            grown(canvas, b.centerX, b.centerY + dy, g) {
                buttonRect.set(b.left, b.top + dy, b.right, b.bottom + dy)
                val lit = look.pressedKey == i || (key.type == PortalSheet.KbType.SHIFT && look.page == PortalSheet.KB_UPPER)
                drawButton(canvas, buttonRect, if (lit) 0.5f else 0f, false, radius = minOf(b.width, b.height) * 0.42f)
                text.color = ink
                canvas.drawText(key.label, buttonRect.centerX(), buttonRect.centerY() + mid, text)
            }
        }
        text.textSize = size0
    }

    /**
     * The apps as a dome ([PortalDome]) at [pose], [dy] down, grown to [g]: each tile its app's
     * icon, the furthest first, fainter towards the rim; and a short bar in each of the sheet's
     * own strips, over and under the dome, where a drag still moves the sheet.
     */
    private fun drawDome(canvas: Canvas, dy: Float, g: Float, layout: PortalSheet.Layout, pose: PortalDome.Pose, icons: List<Bitmap?>) {
        val area = PortalDome.area(layout)
        val tiles = PortalDome.tiles(area, layout.count, pose, domeScale)
        val draw: (Canvas) -> Unit = { c ->
            grown(c, area.centerX, area.centerY + dy, g) {
                for (t in tiles) {
                    if (t.app == hiddenApp || t.app in hiddenApps) continue
                    val bmp = icons.getOrNull(t.app) ?: continue
                    iconPaint.alpha = (255 * t.alpha).toInt().coerceIn(0, 255)
                    // Turned as the ball turns it: narrower along the way out from the middle.
                    val deg = Math.toDegrees(t.turn.toDouble()).toFloat()
                    c.save()
                    c.translate(t.cx, t.cy + dy)
                    c.rotate(deg)
                    c.scale(t.along, t.across)
                    c.rotate(-deg)
                    val hw = if (aspect < 1f) t.half * aspect else t.half
                    val hh = if (aspect > 1f) t.half / aspect else t.half
                    iconRect.set(-hw, -hh, hw, hh)
                    c.drawBitmap(bmp, null, iconRect, iconPaint)
                    c.restore()
                }
            }
            iconPaint.alpha = 255
        }
        // INTO ITS EDGES THE DOME BLURS, THEN FADES (the owner, 2026-11-10: "some blur to the
        // margin of the dome instead of just fading"), on all four sides: a blurred copy of the
        // picture with its middle taken out and its very edge faded to nothing, and the sharp
        // picture over it, whole in the middle and gone by the edge. The blur needs a hardware
        // canvas (a RenderNode with a RenderEffect); on a software one the fade alone.
        val l = area.left; val t0 = area.top + dy; val r = area.right; val b = area.bottom + dy
        // Extend the layer and DST_IN rects to x=0 (behind the lenses) and pad vertical
        // bounds so subpixel rounding on saveLayer vs non-AA drawRect never leaves an unmasked
        // 1px icon hairline at area.left or top/bottom during arrival.
        val ml = 0f
        val mt = kotlin.math.floor(t0.toDouble()).toFloat() - 2f
        val mb = kotlin.math.ceil(b.toDouble()).toFloat() + 2f
        // The sheet's buttons stand over the dome: under each the dome is not drawn as it is but
        // blurred right down and dimmed (below), so the button's name is read against a soft
        // ground, not against icons (the owner, 2026-11-10).
        domeButtons.rewind()
        for (bx in layout.buttons) {
            val cx = bx.centerX
            val cy = bx.centerY + dy
            val halfW = bx.width * 0.5f * g
            val halfH = bx.height * 0.5f * g
            val rad = minOf(halfW * 2f, halfH * 2f) * 0.44f
            domeButtons.addRoundRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH, rad, rad, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipRect(ml, t0, r, b)
        if (layout.buttons.isNotEmpty()) canvas.clipOutPath(domeButtons)
        domeMasks(area, dy)
        val layer = canvas.saveLayer(ml, mt, r, mb, null)
        draw(canvas)
        maskPaint.shader = domeSharpX; canvas.drawRect(ml, mt, r, mb, maskPaint)
        maskPaint.shader = domeSharpY; canvas.drawRect(ml, mt, r, mb, maskPaint)
        canvas.restoreToCount(layer)
        canvas.restore()
        if (layout.buttons.isNotEmpty()) {
            canvas.save()
            canvas.clipRect(l, t0, r, b)
            canvas.clipPath(domeButtons)
            domeFill.color = DOME_BUTTON_DIM
            canvas.drawRect(l, t0, r, b, domeFill)
            domeFill.color = 0xFFFFFFFF.toInt()
            canvas.restore()
        }
        // The grips: where a drag is the sheet's and not the dome's (PortalDome.turns), a bar
        // near the bottom edge and, with no buttons, one near the top.
        val p = markPaint
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = DOME_GRIP_H
        p.color = (ink and 0x00FFFFFF) or (DOME_GRIP_ALPHA shl 24)
        // The bottom one only with an app on the back: it is for pulling its sliders up.
        if (PortalDome.pullsUp(layout)) {
            val under = PortalSheet.FULL - DOME_GRIP_EDGE + dy
            canvas.drawLine(area.centerX - DOME_GRIP_W / 2f, under, area.centerX + DOME_GRIP_W / 2f, under, p)
        }
        if (layout.buttons.isEmpty()) {
            val over = DOME_GRIP_EDGE + dy
            canvas.drawLine(area.centerX - DOME_GRIP_W / 2f, over, area.centerX + DOME_GRIP_W / 2f, over, p)
        }
        p.strokeCap = Paint.Cap.BUTT
    }

    private val domeButtons = Path()
    private val domeFill = Paint().apply { color = 0xFFFFFFFF.toInt() }
    private var domeSharpX: Shader? = null
    private var domeSharpY: Shader? = null
    private var domeMasksFor: PortalSheet.Box? = null
    private var domeMasksDy = Float.NaN

    /**
     * The dome's masks for [area], [dy] down, each way: the sharp picture's, nothing at the
     * edge and whole [PortalDome.MARGIN] in; and the blurred copy's own fade at the very edge,
     * over the first third of that.
     */
    private fun domeMasks(area: PortalSheet.Box, dy: Float) {
        if (domeMasksFor == area && domeMasksDy == dy) return
        domeMasksFor = area; domeMasksDy = dy
        val whole = 0xFF000000.toInt()
        // Straight ramps, [margin] in from each end.
        fun band(from: Float, to: Float, across: Boolean, margin: Float): Shader {
            val m = (margin / (to - from)).coerceAtMost(0.49f)
            val pos = floatArrayOf(0f, m, 1f - m, 1f)
            val col = intArrayOf(0, whole, whole, 0)
            return if (across) LinearGradient(from, 0f, to, 0f, col, pos, Shader.TileMode.CLAMP)
            else LinearGradient(0f, from, 0f, to, col, pos, Shader.TileMode.CLAMP)
        }
        // Across, the left is its own (the owner, 2026-11-10): towards the lenses the fade is
        // longer ([left] in) and eased in and out, in steps — a straight ramp ended there in a
        // line the eye found. The right as the other sides: straight, [right] in.
        fun across(left: Float, right: Float): Shader {
            val span = area.right - area.left
            val ml = (left / span).coerceAtMost(0.6f)
            val mr = (right / span).coerceAtMost(0.3f)
            val steps = 8
            val pos = FloatArray(steps + 3)
            val col = IntArray(steps + 3)
            for (i in 0..steps) {
                val t = i / steps.toFloat()
                pos[i] = ml * t
                col[i] = Math.round(255 * t * t * (3f - 2f * t)) shl 24
            }
            pos[steps + 1] = 1f - mr; col[steps + 1] = whole
            pos[steps + 2] = 1f; col[steps + 2] = 0
            return LinearGradient(area.left, 0f, area.right, 0f, col, pos, Shader.TileMode.CLAMP)
        }
        domeSharpX = across(PortalDome.MARGIN_LEFT, PortalDome.MARGIN)
        domeSharpY = band(area.top + dy, area.bottom + dy, false, PortalDome.MARGIN)
    }

    /**
     * THE LOCK LEAVING, the code right (the owner, 2026-11-10): at [t] from 0 to 1, every piece of
     * glass the lock is made of — the keypad's keys, the keyboard's, the pattern's dots, in
     * [pieces] — runs together into one big rounded pill in their middle; a tick is drawn in it,
     * glowing; and the pill goes, a little bigger as it does, leaving what the lock stood over.
     * The pieces' figures are not drawn: they are gone as it starts.
     *
     * The pieces travel as themselves for the first of it, fading as the pill they are making
     * comes up under them: thirty panes of glass on one spot would be as dark as thirty, where
     * one pill is one.
     */
    private fun drawUnlock(canvas: Canvas, pieces: List<PortalSheet.Box>, dy: Float, t: Float, round: Boolean) {
        if (pieces.isEmpty()) return
        val left = pieces.minOf { it.left }; val right = pieces.maxOf { it.right }
        val top = pieces.minOf { it.top } + dy; val bottom = pieces.maxOf { it.bottom } + dy
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        val h = minOf((bottom - top) * UNLOCK_PILL_H, UNLOCK_PILL_MAX)
        val w = minOf((right - left) * 0.8f, h * UNLOCK_PILL_ASPECT)
        val gather = smooth(0f, UNLOCK_GATHERED, t)
        val gone = smooth(UNLOCK_GOING, 1f, t)
        val all = if (gone > 0.004f) canvas.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * (1f - gone)).toInt().coerceIn(0, 255)) else -1
        canvas.save()
        val swell = 1f + UNLOCK_SWELL * gone
        canvas.scale(swell, swell, cx, cy)

        // The pieces, on their way in.
        val piecesAlpha = 1f - smooth(UNLOCK_GATHERED * 0.55f, UNLOCK_GATHERED, t)
        if (piecesAlpha > 0.004f) {
            val layer = if (piecesAlpha < 0.996f) canvas.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * piecesAlpha).toInt()) else -1
            for (b in pieces) {
                val l = b.left + (cx - w / 2f - b.left) * gather
                val r = b.right + (cx + w / 2f - b.right) * gather
                val tp = b.top + dy + (cy - h / 2f - (b.top + dy)) * gather
                val bt = b.bottom + dy + (cy + h / 2f - (b.bottom + dy)) * gather
                buttonRect.set(l, tp, r, bt)
                val own = minOf(b.width, b.height) * if (round) 0.5f else 0.42f
                drawButton(canvas, buttonRect, 0f, false, radius = own + (h / 2f - own) * gather)
            }
            if (layer >= 0) canvas.restoreToCount(layer)
        }
        // The pill they make.
        val pillAlpha = smooth(UNLOCK_GATHERED * 0.4f, UNLOCK_GATHERED, t)
        if (pillAlpha > 0.004f) {
            val layer = if (pillAlpha < 0.996f) canvas.saveLayerAlpha(0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), (255 * pillAlpha).toInt()) else -1
            buttonRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            drawButton(canvas, buttonRect, 0f, false, radius = h / 2f)
            if (layer >= 0) canvas.restoreToCount(layer)
        }
        // The tick, drawn from its short stroke on, in light.
        val drawn = smooth(UNLOCK_GATHERED - 0.04f, UNLOCK_TICKED, t)
        if (drawn > 0.004f) {
            tick.rewind()
            tick.moveTo(cx - h * 0.21f, cy + h * 0.02f)
            tick.lineTo(cx - h * 0.06f, cy + h * 0.17f)
            tick.lineTo(cx + h * 0.23f, cy - h * 0.15f)
            tickMeasure.setPath(tick, false)
            tickDrawn.rewind()
            tickMeasure.getSegment(0f, tickMeasure.length * drawn, tickDrawn, true)
            // Grey light, not the accent's purple (the owner, 2026-11-10): the sheet's own ink.
            val accent = TICK_GLOW
            // Its glow: up as it is drawn, flaring as it closes, easing after.
            val flare = Math.sin(Math.PI * smooth(UNLOCK_GATHERED, UNLOCK_GOING, t).toDouble()).toFloat()
            val p = markPaint
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            p.strokeJoin = Paint.Join.ROUND
            val blur = h * (0.07f + 0.07f * flare)
            if (blur != tickBlurRadius) {
                tickBlurRadius = blur
                tickBlur = android.graphics.BlurMaskFilter(blur.coerceAtLeast(0.5f), android.graphics.BlurMaskFilter.Blur.NORMAL)
            }
            p.maskFilter = tickBlur
            p.strokeWidth = h * 0.13f
            p.color = accent
            p.alpha = (255 * (0.55f + 0.45f * flare)).toInt()
            canvas.drawPath(tickDrawn, p)
            p.maskFilter = null
            p.strokeWidth = h * 0.075f
            p.color = 0xFFFFFFFF.toInt()
            p.alpha = 255
            canvas.drawPath(tickDrawn, p)
            p.strokeCap = Paint.Cap.BUTT
        }
        canvas.restore()
        if (all >= 0) canvas.restoreToCount(all)
    }

    private val tick = Path()
    private val tickDrawn = Path()
    private val tickMeasure = android.graphics.PathMeasure()
    private var tickBlur: android.graphics.BlurMaskFilter? = null
    private var tickBlurRadius = -1f

    private fun smooth(e0: Float, e1: Float, t: Float): Float {
        val x = ((t - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    /** The width slider's mark in [box]: a two-headed arrow between two upright bars, in the ink. */
    private fun drawWidthMark(canvas: Canvas, box: android.graphics.RectF) {
        val p = markPaint
        p.color = ink
        p.style = Paint.Style.STROKE
        p.strokeWidth = 3f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        val inset = box.width() * 0.14f
        val l = box.left + inset; val r = box.right - inset
        val cy = box.centerY(); val half = box.height() * 0.3f
        canvas.drawLine(l, cy - half, l, cy + half, p)
        canvas.drawLine(r, cy - half, r, cy + half, p)
        val al = l + 7f; val ar = r - 7f; val head = 6f
        canvas.drawLine(al, cy, ar, cy, p)
        canvas.drawLine(al, cy, al + head, cy - head, p); canvas.drawLine(al, cy, al + head, cy + head, p)
        canvas.drawLine(ar, cy, ar - head, cy - head, p); canvas.drawLine(ar, cy, ar - head, cy + head, p)
    }

    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * "Keep right of the cameras", [dy] down, grown to [g]: its row a button as the slider's value
     * is, its words left of the switch, and the switch the front's, per theme as the slider is.
     * GLASS: a capsule in the slider's grey, the front's accent when [on], its pill thumb white.
     * ORIGINAL: square, the panel's TRACK, its green when on, the thumb its green off and its
     * ground on.
     */
    private fun drawRotation(canvas: Canvas, b: PortalSheet.Box, dy: Float, g: Float, index: Int, rotation: Int, pressed: Int) {
        grown(canvas, b.centerX, b.centerY + dy, g) {
            buttonRect.set(b.left, b.top + dy, b.right, b.bottom + dy)
            val selected = rotation == index
            drawButton(canvas, buttonRect, if (pressed == PRESS_ROTATION + index) .5f else 0f, false,
                elementKey = GlassElementKey.PORTAL_SLIDER)
            val cx = b.centerX
            val cy = b.centerY + dy
            val oldSize = text.textSize
            text.textSize = oldSize.coerceAtMost(25f)
            canvas.drawText(ROTATION_LABELS[index], cx + 12f, cy - (text.ascent() + text.descent()) / 2f, text)
            text.textSize = oldSize
            val arrow = cx - 32f
            markPaint.style = Paint.Style.STROKE
            markPaint.strokeCap = Paint.Cap.ROUND
            markPaint.strokeWidth = 3.2f
            markPaint.color = ink
            canvas.withRotation(90f * index, arrow, cy) {
                drawLine(arrow, cy + 9f, arrow, cy - 9f, markPaint)
                drawLine(arrow - 7f, cy - 2f, arrow, cy - 9f, markPaint)
                drawLine(arrow + 7f, cy - 2f, arrow, cy - 9f, markPaint)
            }
            if (selected) {
                markPaint.color = if (theme.isModernFlat) RearThemeLook.accent(theme, palette) else GlassControlColors.DPI
                val radius = b.height * RearThemeLook.tileCorner(theme)
                buttonRect.inset(1.6f, 1.6f)
                canvas.drawRoundRect(buttonRect, radius, radius, markPaint)
            }
        }
    }

    private fun drawToggle(canvas: Canvas, t: PortalSheet.Toggle, dy: Float, g: Float, on: Boolean, pressed: Int) {
        grown(canvas, t.row.centerX, t.row.centerY + dy, g) {
            buttonRect.set(t.row.left, t.row.top + dy, t.row.right, t.row.bottom + dy)
            drawButton(canvas, buttonRect, if (pressed == PRESS_TOGGLE) 0.5f else 0f, false, elementKey = GlassElementKey.PORTAL_SLIDER)
            val m = text.fontMetrics
            val room = t.knob.left - t.row.left - 2 * PortalSheet.BUTTON_PAD
            canvas.drawText(
                ellipsize(PortalSheet.TOGGLE_LABEL, room), t.row.left + PortalSheet.BUTTON_PAD + room / 2,
                t.row.centerY + dy - (m.ascent + m.descent) / 2f, text,
            )
            val rounded = theme.isGlass || theme.isModernFlat
            val h = t.knob.height
            val radius = if (rounded) h / 2 else 0f
            buttonPaint.style = Paint.Style.FILL
            buttonPaint.color = when {
                on -> when {
                    theme.isModernFlat -> RearThemeLook.accent(theme, palette)
                    theme.isGlass -> GlassControlColors.TOGGLE
                    else -> Panel.Palette.WORK
                }
                else -> when {
                    theme.isModernFlat -> RearThemeLook.trackColor(theme, palette)
                    theme.isGlass -> GLASS_TRACK
                    else -> Panel.Palette.TRACK
                }
            }
            fillRect.set(t.knob.left, t.knob.top + dy, t.knob.right, t.knob.bottom + dy)
            canvas.drawRoundRect(fillRect, radius, radius, buttonPaint)
            val inner = h - 2 * KNOB_INSET
            val left = if (on) t.knob.right - KNOB_INSET - inner else t.knob.left + KNOB_INSET
            buttonPaint.color = when {
                theme.isMaterialYou -> if (on) palette.onPrimary else palette.onSurface
                rounded -> 0xFFFFFFFF.toInt()
                on -> Panel.Palette.BG
                else -> Panel.Palette.WORK
            }
            fillRect.set(left, t.knob.top + dy + KNOB_INSET, left + inner, t.knob.bottom + dy - KNOB_INSET)
            canvas.drawRoundRect(fillRect, radius, radius, buttonPaint)
        }
    }

    /**
     * The slider's track, its fill up to the thumb, and the thumb, [dy] down — the front's
     * sliders, at the rear's size. GLASS: GlassSlider's — a capsule track in its grey, filled
     * in the front's accent, and a pill thumb, white at rest and, held, one and a half times
     * as big and clear glass. ORIGINAL: the front's PanelSeekBar — square track in the
     * panel's TRACK, filled and thumbed in its green.
     */
    private fun drawTrack(canvas: Canvas, s: PortalSheet.Slider, dy: Float, look: SliderLook, held: Boolean, accent: Int) {
        val cy = s.track.centerY + dy
        val thumbX = s.track.left + look.fraction.coerceIn(0f, 1f) * s.track.width
        val rounded = theme.isGlass || theme.isModernFlat
        val th = if (rounded) TRACK_H else TRACK_H_FLAT
        val radius = if (rounded) th / 2 else 0f
        buttonPaint.style = Paint.Style.FILL
        fillRect.set(s.track.left, cy - th / 2, s.track.right, cy + th / 2)
        buttonPaint.color = RearThemeLook.trackColor(theme, palette)
        canvas.drawRoundRect(fillRect, radius, radius, buttonPaint)
        fillRect.right = thumbX
        buttonPaint.color = accent
        canvas.drawRoundRect(fillRect, radius, radius, buttonPaint)
        if (!rounded) {
            val half = PortalSheet.THUMB_H / 2 * if (held) FLAT_HELD else 1f
            buttonPaint.color = Panel.Palette.WORK
            canvas.drawRect(thumbX - half, cy - half, thumbX + half, cy + half, buttonPaint)
            return
        }
        val scale = if (held) GLASS_HELD else 1f
        val tw = PortalSheet.THUMB * scale; val ht = PortalSheet.THUMB_H * scale
        buttonRect.set(thumbX - tw / 2, cy - ht / 2, thumbX + tw / 2, cy + ht / 2)
        if (theme.isModernFlat) {
            buttonPaint.color = if (theme.isMaterialYou) palette.primary else 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(buttonRect, ht / 2, ht / 2, buttonPaint)
            return
        }
        if (held && canvas is android.graphics.RecordingCanvas) {
            val trackSource = glass.nextNode().apply {
                setRenderEffect(null)
                setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
                val tc = beginRecording(Panel.WIDTH, Panel.HEIGHT)
                try {
                    backdrop?.takeIf { it.hasDisplayList() }?.let { tc.drawRenderNode(it) }
                    buttonPaint.style = Paint.Style.FILL
                    fillRect.set(s.track.left, cy - th / 2, s.track.right, cy + th / 2)
                    buttonPaint.color = RearThemeLook.trackColor(theme, palette)
                    tc.drawRoundRect(fillRect, radius, radius, buttonPaint)
                    fillRect.right = thumbX
                    buttonPaint.color = accent
                    tc.drawRoundRect(fillRect, radius, radius, buttonPaint)
                } finally {
                    endRecording()
                }
            }
            if (elementGlassEnabled(GlassElementKey.PORTAL_SLIDER)) {
                glass.configure(elementGlassStyle(GlassElementKey.PORTAL_SLIDER))
                glass.drawPane(canvas, buttonRect, ht / 2f, Glass.THUMB_TINT, source = trackSource, held = true, local = false)
                glass.configure(glassStyle)
                return
            }
            buttonPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(buttonRect, ht / 2f, ht / 2f, buttonPaint)
            return
        }
        drawButton(canvas, buttonRect, 0f, false, radius = ht / 2, elementKey = GlassElementKey.PORTAL_SLIDER)
        // Plain white at rest, clear glass while held — GlassSlider's thumb.
        if (!held) {
            buttonPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(buttonRect, ht / 2, ht / 2, buttonPaint)
        }
    }

    /** A button's glyph in the ink, its square box's top left at [x], [y]. Shadowed as the words are, under GLASS only:
     *  ORIGINAL's are stacks of pixel rows, and each row's shadow would band the row above it. */
    private fun drawGlyph(canvas: Canvas, icon: PanelIcons.Icon, x: Float, y: Float) {
        if (theme.usesVectorIcons) glyphPaint.setShadowLayer(4f, 0f, 1.5f, SHADOW) else glyphPaint.clearShadowLayer()
        Glyphs.draw(canvas, icon, theme, x, y, PortalSheet.MARK_H, ink, glyphPaint)
    }

    /** The guest's own icon, [s] square at [x], [y], its corners rounded. */
    private fun drawAppMark(canvas: Canvas, icon: Bitmap, x: Float, y: Float, s: Float) {
        setSquareIconRect(markBox, x, y, x + s, y + s, icon.width.toFloat() / icon.height.coerceAtLeast(1))
        markClip.rewind()
        markClip.addRoundRect(markBox, s * APP_CORNER, s * APP_CORNER, Path.Direction.CW)
        val saved = canvas.save()
        try {
            canvas.clipPath(markClip)
            iconPaint.alpha = 255
            canvas.drawBitmap(icon, null, markBox, iconPaint)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun setSquareIconRect(out: RectF, l: Float, t: Float, r: Float, b: Float, bmpAspect: Float = 1f) {
        val w = r - l
        val h = b - t
        val a = aspect.takeIf { it > 0.01f } ?: 1f
        val ba = bmpAspect.takeIf { it > 0.01f } ?: 1f
        // In panel units under canvas.scale(fitX, fitY), physical aspect (sw * 1) / (sh * a) == ba.
        val sw = minOf(w, h * a * ba)
        val sh = sw / (a * ba)
        val cx = (l + r) * 0.5f
        val cy = (t + b) * 0.5f
        out.set(cx - sw * 0.5f, cy - sh * 0.5f, cx + sw * 0.5f, cy + sh * 0.5f)
    }

    /**
     * A button at [rect], lit [on] (0 off, 0.5 pressed, 1 on): the control centre's, its
     * name drawn over it by [draw]. [close] is Close's, filled in the critical red. Its
     * corners the control centre's, or [radius]. True when it is a pane of glass.
     */
    private fun drawButton(
        canvas: Canvas, rect: RectF, on: Float, close: Boolean,
        radius: Float = minOf(rect.width(), rect.height()) * RearThemeLook.tileCorner(theme),
        radiusY: Float = radius,
        /** The oval in [rect]: a round key on a rear whose panel units are not square (PortalSheet.keypad). */
        oval: Boolean = false,
        elementKey: String? = null,
    ): Boolean {
        buttonShape.rewind()
        if (oval) buttonShape.addOval(rect, Path.Direction.CW) else buttonShape.addRoundRect(rect, radius, radiusY, Path.Direction.CW)
        val elGlass = elementGlassEnabled(elementKey)
        val st = if (theme.isGlass && !elGlass) PanelTheme.MIUIX else theme
        if (st.isModernFlat) {
            val fill = when {
                close -> Panel.Palette.CRIT
                on > 0.01f -> RampColor.lerp(RearThemeLook.tileOffFill(st, palette), RearThemeLook.tileOnFill(st, palette), on)
                else -> RearThemeLook.tileOffFill(st, palette)
            }
            RearThemeLook.drawModernCard(
                canvas,
                buttonShape,
                fill = fill,
                border = if (close) 0 else RearThemeLook.cardBorder(st, palette),
                paint = buttonPaint,
            )
            return false
        }
        val tint = if (close) Panel.Palette.CRIT and 0x00FFFFFF else 0x00FFFFFF
        val elStyle = elementGlassStyle(elementKey)
        glass.configure(elStyle)
        val topGuestButton = isTopGuestButton(elementKey)
        val bodyTint = SheetTint.surfaceOf(true, elStyle, 0.35f, 0.35f)
        val glassy = st.isGlass && glass.drawPane(canvas, rect, radius, bodyTint, shape = buttonShape, source = backdrop, local = false)
        glass.configure(glassStyle)
        if (glassy && topGuestButton) {
            // Darken the glass surface on the top 3 guest buttons so white labels and icons pop cleanly.
            buttonPaint.style = Paint.Style.FILL
            buttonPaint.color = if (close) TOP_CLOSE_GLASS_SCRIM else TOP_BUTTON_GLASS_SCRIM
            canvas.drawPath(buttonShape, buttonPaint)
        }
        // No mark: the name is the button's, drawn over it in the ink.
        CcButton.drawBody(canvas, buttonShape, on, tint, glassy, background = 0, paint = buttonPaint) { _, _ -> }
        return glassy
    }

    private fun isTopGuestButton(key: String?): Boolean =
        key == GlassElementKey.PORTAL_PANEL || key == GlassElementKey.PORTAL_FRONT || key == GlassElementKey.PORTAL_CLOSE

    companion object {
        private const val NAMES_ANIM_MS = 260L
        /** [draw]'s pressed: the slider's value, and its thumb held. */
        const val PRESS_VALUE = 10
        const val PRESS_THUMB = 11
        /** [draw]'s pressed: "Keep right of the cameras"'s row. */
        const val PRESS_TOGGLE = 12
        const val PRESS_ROTATION = 15
        private val ROTATION_LABELS = arrayOf("0°", "90°", "180°", "270°")
        /** [pressed] for the middle-left lock dismiss circle with an X. */
        const val PRESS_LOCK_CLOSE = 99
        /** [pressed] for the lock's key i: this plus i. */
        const val PRESS_KEY = 100
        /** [pressed] for an app icon i in the drawer grid: this plus i (tactile press scale). */
        const val PRESS_APP = 1000
        /** The lock's dots: their radius, and the most shown in a row. */
        private const val LOCK_DOT_R = 6f
        /** The dome's grips, in the sheet's own strips over and under it: a bar this wide and thick, this faint. */
        private const val DOME_GRIP_W = 96f
        private const val DOME_GRIP_H = 6f
        private const val DOME_GRIP_ALPHA = 0x99
        /** How far in from the sheet's top and bottom edges the grips stand. */
        private const val DOME_GRIP_EDGE = 16f
        /** How blurred the dome is in its margins. */
        private const val DOME_BLUR = 14f
        /** Under the sheet's buttons the dome is blurred this much, and dimmed by this. */
        private const val DOME_BUTTON_BLUR = 26f
        private const val DOME_BUTTON_DIM = 0x52000000
        /**
         * The lock leaving ([drawUnlock]), in its run: by where its pieces have run together, by
         * where the tick is drawn, and from where it all goes — the last of which is also from
         * where what it stood over comes in (ShellSheet).
         */
        /** How long the lock takes to leave, all of it (1.3x speed of original 1100 ms). */
        const val UNLOCK_MS = 846L
        const val FACE_UNLOCK_MS = 360L
        /** The tick's glow: a light grey. */
        private const val TICK_GLOW = 0xFFC8C8CC.toInt()
        const val UNLOCK_GATHERED = 0.36f
        const val UNLOCK_TICKED = 0.62f
        const val UNLOCK_GOING = 0.8f
        /** The pill the pieces make: its height in theirs together, no more than this, and its width in its height. */
        private const val UNLOCK_PILL_H = 0.5f
        private const val UNLOCK_PILL_MAX = 130f
        private const val UNLOCK_PILL_ASPECT = 2.3f
        /** How much bigger the pill is by the time it has gone. */
        private const val UNLOCK_SWELL = 0.08f
        /** A pattern's dots and its line. */
        private const val PATTERN_DOT = 8f
        private const val PATTERN_LINE = 10f
        /** A keyboard key's label, as much of the key's height. */
        private const val KB_TEXT = 0.34f
        /** The lock's words, as much of the sheet's text size. */
        private const val TITLE_SCALE = 0.72f
        private const val PIN_PROMPT_SCALE = 0.86f
        private const val PIN_PROMPT_OFFSET_Y = 4f
        /** A key's figure, as much of the key's height. */
        private const val KEY_TEXT = 0.34f
        private const val DOTS_MAX = 16
        /** The width slider's value, and its thumb held. */
        const val PRESS_WIDTH_VALUE = 13
        const val PRESS_WIDTH_THUMB = 14
        private const val KNOB_INSET = 3f

        private const val SHADOW = 0xCC000000.toInt()

        /** The slider's track, this thick: GlassSlider's 6 dp to its 24 dp thumb; PanelSeekBar's to its 18 dp one. */
        private const val TRACK_H = 7f
        private const val TRACK_H_FLAT = 9f

        /** GlassSlider's track and fill over a dark ground (ui.glass.Ink.track, .ACCENT). */
        private const val GLASS_TRACK = 0x5C787880

        /** A held thumb's size: GlassSlider's swell; the flat square's a little. */
        private const val GLASS_HELD = 1.5f
        private const val FLAT_HELD = 1.15f

        /** A page dot's radius, and how faint the dots of the pages not showing are. */
        private const val DOT_R = 4f
        private const val DOT_FAINT = 0.35f
        private const val HINT_FADE_DISTANCE = 36f
        private const val HINT_BOTTOM_GAP = 6f
        private const val HINT_ARROW_WIDTH = 14f
        private const val HINT_ARROW_HEIGHT = 12f
        private const val HINT_ARROW_HEAD = 5f
        private const val HINT_GAP = 6f
        private const val HINT_TEXT_SIZE = 12f
        private const val HINT_TEXT_LIFT = 1f

        /** The names' size in panel px, before the face's [PanelType.Face.scale]. */
        private const val TEXT_SIZE = 20f

        /** The guest's icon on Resume and on the slider's row: corners rounded by this much of its side. */
        private const val APP_CORNER = 0.24f

        /** Panel (or Resume without an icon), Front, Close. */
        private val BUTTON_GLYPHS = listOf(PanelIcons.DASHBOARD, PanelIcons.FRONT, PanelIcons.CLOSE)

        private const val SEP_WIDTH = 2f
        private const val SEP_FADE = 32f
        private const val SEP_ALPHA = 0x5A

        private const val TOP_BUTTON_GLASS_SCRIM = 0x6E06080D
        private const val TOP_CLOSE_GLASS_SCRIM = 0x5C06080D
        private const val CAM_BLUR_BAND = EdgeFade.BAND + PortalSheet.LENS_GAP
        private const val CAM_BLUR_MAX_RADIUS = 19f

        /**
         * Progressive 2-pass separable Gaussian blur for both sheet edges with dense sub-2px
         * tap spacing (23 H x 23 V taps) so left camera blur stays smooth with zero square grid
         * artifacts and right normal Gaussian blur starts cleanly from 0px without darkening.
         */
        private fun camProgBlurAgsl(vertical: Boolean): String {
            val offset = if (vertical) "float2(0.0, f * radius)" else "float2(f * radius, 0.0)"
            return """
                uniform shader content;
                uniform float leftStart;
                uniform float leftBand;
                uniform float leftMaxRadius;
                uniform float rightStart;
                uniform float rightBand;
                uniform float rightMaxRadius;

                half4 main(float2 coord) {
                    float tl = clamp((leftStart - coord.x) / max(leftBand, 1.0), 0.0, 1.0);
                    float tr = clamp((coord.x - rightStart) / max(rightBand, 1.0), 0.0, 1.0);
                    float sl = tl * tl * (3.0 - 2.0 * tl);
                    float sr = tr * tr * (3.0 - 2.0 * tr);
                    float radius = max(sl * leftMaxRadius, sr * rightMaxRadius);
                    if (radius < 0.25) {
                        return content.eval(coord);
                    }
                    half4 acc = half4(0.0);
                    float wSum = 0.0;
                    for (int i = -11; i <= 11; i++) {
                        float f = float(i) / 11.0;
                        float w = exp(-2.3 * f * f);
                        acc += content.eval(coord + $offset) * half(w);
                        wSum += w;
                    }
                    return acc / half(wSum);
                }
            """.trimIndent()
        }

        private val CAM_PROG_BLUR_H_AGSL = camProgBlurAgsl(vertical = false)
        private val CAM_PROG_BLUR_V_AGSL = camProgBlurAgsl(vertical = true)
    }

    private val sepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = SEP_WIDTH
        strokeCap = Paint.Cap.ROUND
    }
    private val hintArrow = Path()
    private val hintArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var sepShaderTop = Float.NaN
    private var sepShaderBottom = Float.NaN
    private var sepShaderInk = 0

    private fun drawSeparator(canvas: Canvas, x: Float, top: Float, bottom: Float) {
        if (bottom <= top) return
        if (top != sepShaderTop || bottom != sepShaderBottom || ink != sepShaderInk || sepPaint.shader == null) {
            sepShaderTop = top
            sepShaderBottom = bottom
            sepShaderInk = ink
            val span = (SEP_FADE / (bottom - top)).coerceAtMost(0.45f)
            val mid = (ink and 0x00FFFFFF) or (SEP_ALPHA shl 24)
            val clear = ink and 0x00FFFFFF
            sepPaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(clear, mid, mid, clear),
                floatArrayOf(0f, span, 1f - span, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawLine(x, top, x, bottom, sepPaint)
    }
}
