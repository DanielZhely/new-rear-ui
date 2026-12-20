package dev.kb896.aiusage.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import dev.kb896.aiusage.Panel
import dev.kb896.aiusage.data.PanelConfig
import java.util.Locale
import kotlin.math.abs

/**
 * Labels for the 3 built-in rear main screens: Clock, Mi Fitness (Step count), and Weather.
 */
object MainScreenLabels {
    fun labelFor(id: String): String = when (id) {
        PanelConfig.MAIN_SCREEN_CLOCK -> "Clock"
        PanelConfig.MAIN_SCREEN_MI_FITNESS -> "Mi Fitness"
        PanelConfig.MAIN_SCREEN_WEATHER -> "Weather"
        else -> "Clock"
    }
}

/**
 * Renders the ripped Xiaomi HyperOS "Step count" (Mi Fitness) rear screen and the ripped
 * `subscreencenter.apk` (Pandora) hold-to-switch main screen chooser:
 * - `edit_widget_scale = 0.595f`
 * - `edit_widget_gap = 14dp` (~34px)
 * - `edit_widget_outline_to_widget_gap = 3.8dp` (~9px)
 * - `edit_widget_outline_width = 4dp` (~7px)
 * - `edit_widget_non_selected_alpha = 0.2f` (cards dim cleanly when unfocused)
 *
 * Uses cached offscreen bitmaps per card while the chooser is open so swiping runs at
 * a locked 120fps with zero per-frame layout/shader/font churn.
 */
internal class MainScreensRenderer {
    companion object {
        // Exact constants extracted from product/app/subscreencenter/subscreencenter.apk (Pandora).
        const val EDIT_SCALE = 0.595f
        const val EDIT_CARD_W = Panel.WIDTH * EDIT_SCALE   // ~537.9px
        const val EDIT_CARD_H = Panel.HEIGHT * EDIT_SCALE  // ~340.3px
        const val EDIT_GAP = 32f                           // edit_widget_gap
        const val EDIT_STRIDE = EDIT_CARD_W + EDIT_GAP     // ~569.9px
        // Perfectly centered in the usable right-of-cameras region (38px left & right margins).
        const val EDIT_CARD_LEFT = ((Panel.CUTOUT_RIGHT + Panel.WIDTH) - EDIT_CARD_W) * 0.5f
        const val EDIT_CARD_TOP = (Panel.HEIGHT - EDIT_CARD_H) * 0.5f - 10f
        const val EDIT_OUTLINE_GAP = 7.5f                  // inner edge 2.5px closer; outer edge stays at 13px
        const val EDIT_OUTLINE_WIDTH = 5.5f                // thicker inwards sleek grey selection outline
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val clipPath = Path()

    // Static hardware RenderNode cache per card so selector shows exact GPU wallpapers/glass
    // statically at 120fps without software-bitmap fallback or per-frame re-rendering.
    private val cardNodes = HashMap<String, android.graphics.RenderNode>()
    private var cardCacheTag: String = ""

    fun invalidateSelectorCache() {
        cardCacheTag = ""
    }

    private fun cardNode(id: String, tag: String, render: (Canvas) -> Unit): android.graphics.RenderNode {
        if (cardCacheTag != tag) {
            cardCacheTag = tag
            cardNodes.clear()
        }
        cardNodes[id]?.let { if (it.hasDisplayList()) return it }
        val node = android.graphics.RenderNode("selector-card-$id")
        node.setPosition(0, 0, Panel.WIDTH, Panel.HEIGHT)
        val rec = node.beginRecording(Panel.WIDTH, Panel.HEIGHT)
        try {
            render(rec)
        } finally {
            node.endRecording()
        }
        cardNodes[id] = node
        return node
    }

    // HyperOS Creative Clock "Step count" 4 official color presets (from com.android.thememanager).
    private data class FitnessPalette(
        val bgMid: Int,
        val bgRight: Int,
        val dotOff: Int,
        val barTop: Int,
        val barBottom: Int,
        val axis: Int,
    )

    private val fitnessPalettes = arrayOf(
        // 0: Warm Amber / Burnt Orange (default)
        FitnessPalette(
            bgMid = 0xFF280F05.toInt(),
            bgRight = 0xFF5C2108.toInt(),
            dotOff = 0xFF471F10.toInt(),
            barTop = 0xFFFF7A2E.toInt(),
            barBottom = 0xFFEC531B.toInt(),
            axis = 0xFF934E2E.toInt(),
        ),
        // 1: Forest Green
        FitnessPalette(
            bgMid = 0xFF0C220F.toInt(),
            bgRight = 0xFF1D4D24.toInt(),
            dotOff = 0xFF1B3A1F.toInt(),
            barTop = 0xFF66EE54.toInt(),
            barBottom = 0xFF39BA2C.toInt(),
            axis = 0xFF4F8E54.toInt(),
        ),
        // 2: Violet Purple
        FitnessPalette(
            bgMid = 0xFF1A0D30.toInt(),
            bgRight = 0xFF3F1E75.toInt(),
            dotOff = 0xFF321D52.toInt(),
            barTop = 0xFFB078FF.toInt(),
            barBottom = 0xFF8144E6.toInt(),
            axis = 0xFF7D5AB8.toInt(),
        ),
        // 3: Cobalt Blue
        FitnessPalette(
            bgMid = 0xFF091736.toInt(),
            bgRight = 0xFF163D8A.toInt(),
            dotOff = 0xFF172E5C.toInt(),
            barTop = 0xFF4A98FF.toInt(),
            barBottom = 0xFF226CE6.toInt(),
            axis = 0xFF4E7EC9.toInt(),
        ),
    )

    // 12-column (2-hour bucket) step distribution matching Xiaomi's Step Count rear clock (0..4 dots high).
    private val stepBuckets = intArrayOf(1, 1, 1, 3, 2, 3, 4, 2, 3, 0, 0, 0)

    /**
     * Draw the Xiaomi HyperOS "Step count" / Mi Fitness rear creative clock 1:1 to
     * `com.android.thememanager` & `com.xiaomi.subscreencenter`.
     */
    fun drawMiFitnessScreen(
        canvas: Canvas,
        config: PanelConfig,
        typeface: Typeface?,
        cornerRadius: Float,
        alpha: Float = 1f,
        is24h: Boolean = true,
        fadeToBlack: Float = 0f,
    ) {
        val w = Panel.WIDTH.toFloat()
        val h = Panel.HEIGHT.toFloat()
        val pal = fitnessPalettes[config.fitnessColorPreset.coerceIn(0, fitnessPalettes.lastIndex)]
        val bgAlpha = (1f - fadeToBlack.coerceIn(0f, 1f))
        val layer = if (alpha < 0.996f) canvas.saveLayerAlpha(0f, 0f, w, h, (255 * alpha).toInt().coerceIn(0, 255)) else canvas.save()
        rect.set(0f, 0f, w, h)
        clipPath.rewind()
        clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // 1. Background: pure OLED black base + colored glow that fades cleanly to black in AOD.
        bgPaint.shader = null
        bgPaint.color = 0xFF000000.toInt()
        canvas.drawRect(rect, bgPaint)
        if (bgAlpha > 0.004f) {
            val midC = Color.argb((255 * bgAlpha).toInt(), Color.red(pal.bgMid), Color.green(pal.bgMid), Color.blue(pal.bgMid))
            val rightC = Color.argb((255 * bgAlpha).toInt(), Color.red(pal.bgRight), Color.green(pal.bgRight), Color.blue(pal.bgRight))
            bgPaint.shader = LinearGradient(
                Panel.CUTOUT_RIGHT * 0.40f, 0f, w, h * 0.28f,
                intArrayOf(0x00000000, midC, rightC),
                floatArrayOf(0f, 0.44f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(rect, bgPaint)
            bgPaint.shader = null
        }

        val safeL = 286f
        val safeR = w - 44f
        val contentW = safeR - safeL
        val now = java.util.Date()
        val dayStr = java.text.SimpleDateFormat("EEE", Locale.getDefault()).format(now)
        val dateStr = java.text.SimpleDateFormat("M/d", Locale.getDefault()).format(now)
        val timeStr = java.text.SimpleDateFormat(if (is24h) "HH:mm" else "h:mm", Locale.getDefault()).format(now)
        val baseTf = typeface ?: Typeface.SANS_SERIF
        val boldTf = Typeface.create(baseTf, Typeface.BOLD)

        // 2. Top-left: Weekday + M/d date (1:1 scale to HyperOS screenshot).
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = baseTf
        textPaint.textSize = 35f
        textPaint.color = 0xFFBFB2AB.toInt()
        canvas.drawText(dayStr, safeL, 88f, textPaint)

        textPaint.textSize = 29f
        textPaint.color = 0xFF8F8179.toInt()
        canvas.drawText(dateStr, safeL, 134f, textPaint)

        // 3. Top-right: Giant bold clock ("05:36" / "22:45", 1:1 cap height to screenshot).
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.typeface = boldTf
        textPaint.textSize = 124f
        textPaint.letterSpacing = -0.025f
        textPaint.color = 0xFFEDE4DF.toInt()
        canvas.drawText(timeStr, safeR, 146f, textPaint)
        textPaint.letterSpacing = 0f

        // 4. Middle row: Bold step count ("6250 steps") on left + crisp walking figure on right.
        val stepsBaseline = 266f
        val stepsStr = config.fitnessSteps.toString()
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = boldTf
        textPaint.textSize = 78f
        textPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawText(stepsStr, safeL, stepsBaseline, textPaint)
        val stepsW = textPaint.measureText(stepsStr)

        textPaint.typeface = baseTf
        textPaint.textSize = 32f
        textPaint.color = 0xFFA2938B.toInt()
        canvas.drawText(" steps", safeL + stepsW + 4f, stepsBaseline - 3f, textPaint)

        drawWalkingIcon(canvas, safeR - 24f, stepsBaseline - 30f, 30f)

        // 5. Bottom 12×4 dot-matrix grid with plump vertical capsule pill bars (1:1 proportions).
        val cols = 12
        val rows = 4
        val dotR = 17.5f
        val dotD = dotR * 2f
        val gridTop = 298f
        val gridBottom = 496f
        val colStep = (contentW - dotD) / (cols - 1).toFloat()
        val rowStep = (gridBottom - gridTop - dotD) / (rows - 1).toFloat()

        // Scale sample bars proportionally if user adjusts steps slider (0 = all inactive dots).
        val stepScale = (config.fitnessSteps.toFloat() / 6250f).coerceIn(0f, 1.35f)

        // Background dots dim slightly in AOD so the active bars pop cleanly on pure black.
        val dotAlpha = (0.45f + 0.55f * bgAlpha)
        bgPaint.color = Color.argb((255 * dotAlpha).toInt().coerceIn(0, 255), Color.red(pal.dotOff), Color.green(pal.dotOff), Color.blue(pal.dotOff))
        for (c in 0 until cols) {
            val cx = safeL + dotR + c * colStep
            for (r in 0 until rows) {
                val cy = gridTop + dotR + r * rowStep
                canvas.drawCircle(cx, cy, dotR, bgPaint)
            }
        }

        // Active vertical capsule bars merging bottom `dotsHigh` cells.
        if (stepScale > 0.01f) {
            bgPaint.shader = LinearGradient(
                0f, gridTop, 0f, gridBottom,
                pal.barTop, pal.barBottom,
                Shader.TileMode.CLAMP,
            )
            for (c in 0 until cols) {
                val rawH = stepBuckets[c]
                if (rawH <= 0) continue
                val scaledH = (rawH * stepScale).coerceIn(0.6f, rows.toFloat())
                val dotsHigh = kotlin.math.round(scaledH).toInt().coerceIn(1, rows)
                val cx = safeL + dotR + c * colStep
                val bottomCy = gridTop + dotR + (rows - 1) * rowStep
                val topCy = gridTop + dotR + (rows - dotsHigh) * rowStep
                rect.set(cx - dotR, topCy - dotR, cx + dotR, bottomCy + dotR)
                canvas.drawRoundRect(rect, dotR, dotR, bgPaint)
            }
            bgPaint.shader = null
        }

        // 6. Bottom time axis labels: 00:00, 12:00, 24:00.
        textPaint.typeface = baseTf
        textPaint.textSize = 27f
        textPaint.color = pal.axis
        val axisY = 540f
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("00:00", safeL, axisY, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("12:00", safeL + contentW * 0.5f, axisY, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("24:00", safeR, axisY, textPaint)

        canvas.restoreToCount(layer)
    }

    /** Crisp white walking person glyph matching HyperOS Step Count creative clock. */
    private fun drawWalkingIcon(canvas: Canvas, cx: Float, cy: Float, halfH: Float) {
        bgPaint.color = 0xFFFFFFFF.toInt()
        ringPaint.color = 0xFFFFFFFF.toInt()
        ringPaint.strokeCap = Paint.Cap.ROUND
        ringPaint.strokeJoin = Paint.Join.ROUND

        canvas.drawCircle(cx + halfH * 0.08f, cy - halfH * 0.72f, halfH * 0.21f, bgPaint)

        ringPaint.strokeWidth = halfH * 0.24f
        canvas.drawLine(cx + halfH * 0.02f, cy - halfH * 0.36f, cx - halfH * 0.06f, cy + halfH * 0.14f, ringPaint)

        ringPaint.strokeWidth = halfH * 0.17f
        canvas.drawLine(cx + halfH * 0.01f, cy - halfH * 0.30f, cx - halfH * 0.34f, cy - halfH * 0.04f, ringPaint)
        canvas.drawLine(cx - halfH * 0.34f, cy - halfH * 0.04f, cx - halfH * 0.42f, cy + halfH * 0.16f, ringPaint)
        canvas.drawLine(cx + halfH * 0.04f, cy - halfH * 0.28f, cx + halfH * 0.32f, cy - halfH * 0.04f, ringPaint)
        canvas.drawLine(cx + halfH * 0.32f, cy - halfH * 0.04f, cx + halfH * 0.44f, cy + halfH * 0.10f, ringPaint)

        ringPaint.strokeWidth = halfH * 0.20f
        canvas.drawLine(cx - halfH * 0.05f, cy + halfH * 0.14f, cx - halfH * 0.32f, cy + halfH * 0.86f, ringPaint)
        canvas.drawLine(cx - halfH * 0.02f, cy + halfH * 0.14f, cx + halfH * 0.24f, cy + halfH * 0.50f, ringPaint)
        canvas.drawLine(cx + halfH * 0.24f, cy + halfH * 0.50f, cx + halfH * 0.36f, cy + halfH * 0.88f, ringPaint)
    }

    /**
     * HyperOS `subscreencenter.apk` (Pandora) Hold-to-Switch Main Screen Chooser:
     * - Smoothly zooms the active full-screen view (0, 0, 1.0x) into the exact `0.595x` card
     *   positioned cleanly right of the two cameras (`EDIT_CARD_LEFT = 304f`) with ZERO jump!
     * - Floating white outer selection ring (`gap = 9px`, `stroke = 6.5px`, matching
     *   `edit_widget_outline_to_widget_gap` + `edit_widget_outline_width` + `edit_widget_outline_radius_pandora`).
     * - Cached offscreen bitmaps per card for locked 120fps butter-smooth swiping.
     */
    fun drawSelectorOverlay(
        canvas: Canvas,
        screens: List<String>,
        scrollFloat: Float,
        openProgress: Float,
        cacheTag: String,
        typeface: Typeface?,
        cornerRadius: Float,
        drawCardPreview: (Canvas, String) -> Unit,
    ) {
        if (openProgress <= 0.004f || screens.isEmpty()) return
        val w = Panel.WIDTH.toFloat()
        val h = Panel.HEIGHT.toFloat()
        val p = openProgress.coerceIn(0f, 1f)

        // Smooth dark backdrop behind the edit-mode cards.
        // Keep backdrop opaque slightly longer on close so the zooming card doesn't double-expose
        // over the live scene underneath.
        val scrimAlpha = if (p > 0.12f) 240 else (240f * (p / 0.12f)).toInt()
        bgPaint.shader = null
        bgPaint.color = Color.argb(scrimAlpha.coerceIn(0, 255), 0, 0, 0)
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Continuous zoom from full-screen (0, 0, 1.0x) -> HyperOS Pandora edit card (304, 126, 0.595x).
        val s = 1f + (EDIT_SCALE - 1f) * p
        val cardW = w * s
        val cardH = h * s
        val centerCardLeft = EDIT_CARD_LEFT * p
        val centerCardTop = EDIT_CARD_TOP * p
        val centerCardX = centerCardLeft + cardW * 0.5f
        val stride = cardW + EDIT_GAP * p
        val cardRadius = (cornerRadius * s).coerceIn(34f, 68f)

        // Title label above the centered card (clean HyperOS typography, no heavy box).
        val focusedIdx = Math.round(scrollFloat).coerceIn(0, screens.size - 1)
        val title = MainScreenLabels.labelFor(screens[focusedIdx])
        textPaint.typeface = Typeface.create(typeface ?: Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = 28f
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.argb((240 * p).toInt().coerceIn(0, 255), 255, 255, 255)
        val titleY = (centerCardTop - 28f).coerceAtLeast(36f)
        canvas.drawText(title, centerCardX, titleY, textPaint)

        // Draw cards without clipping the left side so the unselected card / wallpaper
        // extends naturally under the two camera lenses on the left!
        val recorder = canvas as? android.graphics.RecordingCanvas
        val order = screens.indices.sortedByDescending { abs(it - scrollFloat) }
        for (idx in order) {
            val delta = idx - scrollFloat
            if (abs(delta) > 1.65f) continue
            val focus = (1f - abs(delta)).coerceIn(0f, 1f)
            val cardAlpha = (0.48f + 0.52f * focus) * p + (1f - p) * focus
            if (cardAlpha <= 0.01f) continue

            val cl = centerCardLeft + delta * stride
            val ct = centerCardTop
            val cr = cl + cardW
            val cb = ct + cardH

            canvas.save()
            rect.set(cl, ct, cr, cb)
            clipPath.rewind()
            clipPath.addRoundRect(rect, cardRadius, cardRadius, Path.Direction.CW)
            canvas.clipPath(clipPath)
            if (recorder != null) {
                val node = cardNode(screens[idx], cacheTag) { c ->
                    drawCardPreview(c, screens[idx])
                }
                val layer = if (cardAlpha < 0.995f) {
                    canvas.saveLayerAlpha(cl, ct, cr, cb, (255 * cardAlpha).toInt().coerceIn(0, 255))
                } else -1
                canvas.translate(cl, ct)
                canvas.scale(s, s)
                recorder.drawRenderNode(node)
                if (layer >= 0) canvas.restoreToCount(layer)
            } else {
                canvas.translate(cl, ct)
                canvas.scale(s, s)
                drawCardPreview(canvas, screens[idx])
            }
            canvas.restore()

            // Thicker-inwards, brighter grey outer selection frame spaced from the preview card.
            if (focus > 0.05f && p > 0.05f) {
                val strokeOffset = (EDIT_OUTLINE_GAP + EDIT_OUTLINE_WIDTH * 0.5f) * p
                val outAlpha = (228 * focus * p).toInt().coerceIn(0, 255)
                borderPaint.strokeWidth = EDIT_OUTLINE_WIDTH
                borderPaint.color = Color.argb(outAlpha, 174, 178, 184)
                rect.set(cl - strokeOffset, ct - strokeOffset, cr + strokeOffset, cb + strokeOffset)
                canvas.drawRoundRect(rect, cardRadius + strokeOffset, cardRadius + strokeOffset, borderPaint)
            }
        }

        // Minimal HyperOS bottom page indicator dots centered under the active card.
        val dotY = (centerCardTop + cardH + 34f).coerceAtMost(h - 22f)
        val dotStep = 18f
        val startX = centerCardX - (screens.size - 1) * dotStep * 0.5f
        for (i in screens.indices) {
            val f = (1f - abs(i - scrollFloat)).coerceIn(0f, 1f)
            val dw = 7f + f * 14f
            val dx = startX + i * dotStep
            bgPaint.color = Color.argb(((80 + 175 * f) * p).toInt().coerceIn(0, 255), 255, 255, 255)
            rect.set(dx - dw * 0.5f, dotY - 3.5f, dx + dw * 0.5f, dotY + 3.5f)
            canvas.drawRoundRect(rect, 3.5f, 3.5f, bgPaint)
        }
    }
}
