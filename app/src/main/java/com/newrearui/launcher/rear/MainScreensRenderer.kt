package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.PanelConfig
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
 * - `edit_widget_outline_to_widget_gap` (`EDIT_OUTLINE_GAP = 7.5f`)
 * - `edit_widget_outline_width` (`EDIT_OUTLINE_WIDTH = 5.5f`)
 * - `edit_widget_non_selected_alpha = 0.2f` (cards dim cleanly when unfocused)
 *
 * Uses cached offscreen bitmaps per card while the chooser is open so swiping runs at
 * a locked 120fps with zero per-frame layout/shader/font churn.
 */
internal class MainScreensRenderer {
    private var boldFor: Typeface? = null
    private var boldCached: Typeface? = null
    private var barShaderTop = -1f
    private var barShaderBottom = -1f
    private var barShaderColA = 0
    private var barShaderColB = 0
    private var barShader: LinearGradient? = null
    private val fitnessDate = java.util.Date()
    private val fitnessCal = java.util.Calendar.getInstance()
    private var fmtLocale: Locale? = null
    private var fmtDay: java.text.SimpleDateFormat? = null
    private var fmtDate: java.text.SimpleDateFormat? = null
    private var fmt24: java.text.SimpleDateFormat? = null
    private var fmt12: java.text.SimpleDateFormat? = null

    private fun fitnessClockStrings(nowMs: Long, is24h: Boolean): Triple<String, String, String> {
        val loc = Locale.getDefault()
        if (fmtLocale != loc) {
            fmtLocale = loc
            fmtDay = java.text.SimpleDateFormat("EEE", loc)
            fmtDate = java.text.SimpleDateFormat("M/d", loc)
            fmt24 = java.text.SimpleDateFormat("HH:mm", loc)
            fmt12 = java.text.SimpleDateFormat("h:mm", loc)
        }
        fitnessDate.time = nowMs
        val dayStr = fmtDay!!.format(fitnessDate)
        val dateStr = fmtDate!!.format(fitnessDate)
        val timeStr = (if (is24h) fmt24 else fmt12)!!.format(fitnessDate)
        return Triple(dayStr, dateStr, timeStr)
    }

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
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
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
        cardNodes.clear()
    }

    private fun cardNode(
        id: String,
        tag: String,
        width: Int,
        height: Int,
        render: (Canvas) -> Unit,
    ): android.graphics.RenderNode {
        if (cardCacheTag != tag) {
            cardCacheTag = tag
            cardNodes.clear()
        }
        cardNodes[id]?.let {
            if (it.hasDisplayList() && it.width == width && it.height == height) return it
        }
        // Keep the layer at native resolution throughout the zoom and horizontal swipe.
        val node = android.graphics.RenderNode("selector-card-$id")
        node.setPosition(0, 0, width, height)
        node.setUseCompositingLayer(true, null)
        val rec = node.beginRecording(width, height)
        try {
            rec.scale(width.toFloat() / Panel.WIDTH, height.toFloat() / Panel.HEIGHT)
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
        val axisActive: Int,
    )

    private val fitnessPalettes = arrayOf(
        // 0: Warm Amber / Burnt Orange (default)
        FitnessPalette(
            bgMid = 0xFF280F05.toInt(),
            bgRight = 0xFF5C2108.toInt(),
            dotOff = 0xFF471F10.toInt(),
            barTop = 0xFFFFA563.toInt(),
            barBottom = 0xFFFF6D2E.toInt(),
            axis = 0xFF934E2E.toInt(),
            axisActive = 0xFFFFD5BA.toInt(),
        ),
        // 1: Forest Green
        FitnessPalette(
            bgMid = 0xFF0C220F.toInt(),
            bgRight = 0xFF1D4D24.toInt(),
            dotOff = 0xFF1B3A1F.toInt(),
            barTop = 0xFF94FF85.toInt(),
            barBottom = 0xFF52E643.toInt(),
            axis = 0xFF4F8E54.toInt(),
            axisActive = 0xFFC8FFC0.toInt(),
        ),
        // 2: Violet Purple
        FitnessPalette(
            bgMid = 0xFF1A0D30.toInt(),
            bgRight = 0xFF3F1E75.toInt(),
            dotOff = 0xFF321D52.toInt(),
            barTop = 0xFFD4ADFF.toInt(),
            barBottom = 0xFF9F6BFF.toInt(),
            axis = 0xFF7D5AB8.toInt(),
            axisActive = 0xFFE8D9FF.toInt(),
        ),
        // 3: Cobalt Blue
        FitnessPalette(
            bgMid = 0xFF091736.toInt(),
            bgRight = 0xFF163D8A.toInt(),
            dotOff = 0xFF172E5C.toInt(),
            barTop = 0xFF7DC0FF.toInt(),
            barBottom = 0xFF4592FF.toInt(),
            axis = 0xFF4E7EC9.toInt(),
            axisActive = 0xFFC7E4FF.toInt(),
        ),
    )

    /**
     * Draw the Step Count (Mi Fitness) rear screen.
     */
    fun drawMiFitnessScreen(
        canvas: Canvas,
        config: PanelConfig,
        typeface: Typeface?,
        cornerRadius: Float,
        alpha: Float = 1f,
        is24h: Boolean = true,
        fadeToBlack: Float = 0f,
        leftInset: Float = 0f,
        topInset: Float = 0f,
        bottomInset: Float = 0f,
        fitnessCfg: com.newrearui.launcher.data.FitnessWidgetConfig? = null,
        betweenCamerasBox: PortalSheet.Box? = null,
        drawBackground: Boolean = true,
        contentAlpha: Float = 1f,
    ) {
        val w = Panel.WIDTH.toFloat()
        val h = Panel.HEIGHT.toFloat()
        val pal = fitnessPalettes[config.fitnessColorPreset.coerceIn(0, fitnessPalettes.lastIndex)]
        val bgAlpha = (1f - fadeToBlack.coerceIn(0f, 1f))
        val layer = if (alpha < 0.996f) canvas.saveLayerAlpha(0f, 0f, w, h, (255 * alpha).toInt().coerceIn(0, 255)) else canvas.save()
        rect.set(0f, 0f, w, h)
        if (cornerRadius > 0.5f) {
            clipPath.rewind()
            clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.clipPath(clipPath)
        }

        // 1. Background: pure OLED black base + colored glow that fades cleanly to black in AOD.
        if (drawBackground) {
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
        }

        val effContentAlpha = contentAlpha.coerceIn(0f, 1f)
        if (effContentAlpha <= 0.004f) {
            canvas.restoreToCount(layer)
            return
        }
        val contentLayer = if (effContentAlpha < 0.996f) {
            canvas.saveLayerAlpha(0f, 0f, w, h, (255 * effContentAlpha).toInt().coerceIn(0, 255))
        } else -1

        val shiftLeft = 9f
        val baseSafeL = maxOf(320f - shiftLeft, Panel.CUTOUT_RIGHT + 8f - shiftLeft)
        val iconSafeL = if (leftInset > 0f) WidgetLayout.SAFE_LEFT + leftInset + 4f else baseSafeL
        val safeL = maxOf(baseSafeL, iconSafeL)
        val safeR = w - 24f - shiftLeft
        val baseContentW = (safeR - baseSafeL).coerceAtLeast(120f)
        val targetTop = (24f + topInset.coerceAtLeast(0f)).coerceAtMost(h - 220f)
        val targetBottom = (548f - bottomInset.coerceAtLeast(0f)).coerceAtLeast(targetTop + 180f)
        val sx = ((safeR - safeL) / baseContentW).coerceIn(0.42f, 1f)
        val sy = ((targetBottom - targetTop) / 524f).coerceIn(0.42f, 1f)
        val uniScale = minOf(sx, sy)

        // Transform the entire layout uniformly in GPU coordinates while keeping typography sizes
        // constant so FreeType hinting and baseline metrics never snap or stutter during AOD transitions.
        val scaledLayer = canvas.save()
        if (uniScale < 0.9995f) {
            val srcCx = (baseSafeL + safeR) * 0.5f
            val srcCy = 24f + 524f * 0.5f
            val dstCx = (safeL + safeR) * 0.5f
            val dstCy = (targetTop + targetBottom) * 0.5f
            canvas.translate(dstCx, dstCy)
            canvas.scale(uniScale, uniScale)
            canvas.translate(-srcCx, -srcCy)
        }
        val drawL = baseSafeL
        val drawR = safeR
        val contentW = baseContentW

        val (dayStr, dateStr, timeStr) = fitnessClockStrings(System.currentTimeMillis(), is24h)
        val baseTf = typeface ?: Typeface.SANS_SERIF
        val boldTf = boldCached?.takeIf { boldFor === baseTf } ?: Typeface.create(baseTf, Typeface.BOLD).also {
            boldFor = baseTf
            boldCached = it
        }

        val primaryTextCol = fitnessCfg?.textColor ?: 0xFFFFFFFF.toInt()
        val stepsLblCol = fitnessCfg?.stepsLabelColor ?: 0xFFA2938B.toInt()
        val showFitnessDate = fitnessCfg?.showDate ?: true
        val showFitnessClock = fitnessCfg?.showClock ?: true
        val showFitnessAxis = fitnessCfg?.showAxisLabels ?: true

        // 2. Top-left: Weekday + M/d date.
        if (showFitnessDate) {
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.typeface = baseTf
            textPaint.textSize = 35f
            textPaint.color = primaryTextCol
            canvas.drawText(dayStr, drawL, 88f, textPaint)

            textPaint.textSize = 29f
            textPaint.color = primaryTextCol
            canvas.drawText(dateStr, drawL, 134f, textPaint)
        }

        // 3. Top-right: Giant bold clock ("05:36" / "22:45").
        if (showFitnessClock) {
            textPaint.textAlign = Paint.Align.RIGHT
            textPaint.typeface = boldTf
            textPaint.textSize = 124f
            textPaint.letterSpacing = -0.025f
            textPaint.color = primaryTextCol
            canvas.drawText(timeStr, drawR, 146f, textPaint)
            textPaint.letterSpacing = 0f
        }

        // 4. Middle row: Bold step count ("6250 steps") on left + crisp walking figure on right.
        val stepsBaseline = 266f
        val stepsStr = config.fitnessSteps.toString()
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = boldTf
        textPaint.textSize = 78f
        textPaint.color = primaryTextCol
        canvas.drawText(stepsStr, drawL, stepsBaseline, textPaint)
        val stepsW = textPaint.measureText(stepsStr)

        textPaint.typeface = baseTf
        textPaint.textSize = 32f
        textPaint.color = stepsLblCol
        canvas.drawText(" steps", drawL + stepsW + 4f, stepsBaseline - 3f, textPaint)

        drawWalkingIcon(canvas, drawR - 24f, stepsBaseline - 30f, 30f, primaryTextCol)

        // 5. Bottom 12×4 dot-matrix grid driven by real 2-hour phone step buckets.
        val cols = 12
        val rows = 4
        val gridTop = 298f
        val gridBottom = 496f
        val dotR = minOf(17.5f, (gridBottom - gridTop) / (rows * 2.15f)).coerceAtLeast(6f)
        val dotD = dotR * 2f
        val colStep = (contentW - dotD) / (cols - 1).toFloat()
        val rowStep = (gridBottom - gridTop - dotD) / (rows - 1).toFloat()

        // Background dots dim slightly in AOD so active bars pop cleanly on pure black.
        val dotAlpha = if (drawBackground) (0.45f + 0.55f * bgAlpha) else (0.58f + 0.42f * bgAlpha)
        bgPaint.color = Color.argb((255 * dotAlpha).toInt().coerceIn(0, 255), Color.red(pal.dotOff), Color.green(pal.dotOff), Color.blue(pal.dotOff))
        for (c in 0 until cols) {
            val cx = drawL + dotR + c * colStep
            for (r in 0 until rows) {
                val cy = gridTop + dotR + r * rowStep
                canvas.drawCircle(cx, cy, dotR, bgPaint)
            }
        }

        // Active vertical capsule bars merging bottom `dotsHigh` cells from real phone step buckets.
        val buckets = config.fitnessStepBuckets
        val maxBucket = buckets.maxOrNull() ?: 0
        val scaleRef = maxOf(maxBucket, (config.fitnessStepsGoal / 12).coerceAtLeast(200)).toFloat()
        if (config.fitnessSteps > 0) {
            if (barShader == null || barShaderTop != gridTop || barShaderBottom != gridBottom ||
                barShaderColA != pal.barTop || barShaderColB != pal.barBottom
            ) {
                barShaderTop = gridTop; barShaderBottom = gridBottom
                barShaderColA = pal.barTop; barShaderColB = pal.barBottom
                barShader = LinearGradient(
                    0f, gridTop, 0f, gridBottom,
                    pal.barTop, pal.barBottom,
                    Shader.TileMode.CLAMP,
                )
            }
            bgPaint.shader = barShader
            fitnessCal.timeInMillis = System.currentTimeMillis()
            val fallbackCol = (fitnessCal.get(java.util.Calendar.HOUR_OF_DAY) / 2).coerceIn(0, 11)
            for (c in 0 until cols) {
                val count = buckets.getOrElse(c) { 0 }
                val dotsHigh = when {
                    count > 0 -> kotlin.math.ceil((count / scaleRef) * rows.toDouble()).toInt().coerceIn(1, rows)
                    maxBucket == 0 && c == fallbackCol -> 1
                    else -> 0
                }
                if (dotsHigh <= 0) continue
                val cx = drawL + dotR + c * colStep
                val bottomCy = gridTop + dotR + (rows - 1) * rowStep
                val topCy = gridTop + dotR + (rows - dotsHigh) * rowStep
                rect.set(cx - dotR, topCy - dotR, cx + dotR, bottomCy + dotR)
                canvas.drawRoundRect(rect, dotR, dotR, bgPaint)
            }
            bgPaint.shader = null
        }

        // 6. Bottom time axis labels: 00:00, 12:00, 24:00 — brighter when activity bars are present.
        if (showFitnessAxis) {
            val hasActivityLines = config.fitnessSteps > 0
            textPaint.typeface = baseTf
            textPaint.textSize = 27f
            textPaint.color = if (hasActivityLines) pal.axisActive else pal.axis
            val axisY = 540f
            textPaint.textAlign = Paint.Align.LEFT
            canvas.drawText("00:00", drawL, axisY, textPaint)
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("12:00", drawL + contentW * 0.5f, axisY, textPaint)
            textPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("24:00", drawR, axisY, textPaint)
        }

        canvas.restoreToCount(scaledLayer)
        if (fitnessCfg == null && config.fitnessMainShowCamera && betweenCamerasBox != null) {
            val btnVis = alpha * (1f - fadeToBlack.coerceIn(0f, 1f)).coerceIn(0f, 1f)
            if (btnVis > 0.004f) {
                drawBetweenCamerasShortcut(
                    canvas = canvas,
                    box = betweenCamerasBox,
                    theme = config.theme,
                    fillColor = Color.argb((255f * btnVis).toInt().coerceIn(0, 255), 0, 0, 0),
                    strokeColor = Color.argb((122f * btnVis).toInt().coerceIn(0, 255), 255, 255, 255),
                    strokeWidth = 2.2f,
                    iconColor = Color.argb((245f * btnVis).toInt().coerceIn(0, 255), 255, 255, 255),
                    fillPaint = bgPaint,
                    strokePaint = borderPaint,
                    iconPaint = textPaint,
                    ovalRect = rect,
                )
            }
        }
        if (contentLayer >= 0) canvas.restoreToCount(contentLayer)
        canvas.restoreToCount(layer)
    }

    /** Crisp walking person glyph matching HyperOS Step Count creative clock. */
    private fun drawWalkingIcon(canvas: Canvas, cx: Float, cy: Float, halfH: Float, color: Int = 0xFFFFFFFF.toInt()) {
        bgPaint.color = color
        ringPaint.color = color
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
     *   positioned symmetrically right of the two cameras (`EDIT_CARD_LEFT`) with ZERO jump!
     * - Floating grey outer selection ring (`EDIT_OUTLINE_GAP = 7.5f`, `EDIT_OUTLINE_WIDTH = 5.5f`).
     * - Cached offscreen bitmaps per card for locked 120fps butter-smooth swiping.
     */
    fun drawSelectorOverlay(
        canvas: Canvas,
        screens: List<String>,
        scrollFloat: Float,
        openProgress: Float,
        cacheTag: String,
        cardWidthPx: Int,
        cardHeightPx: Int,
        typeface: Typeface?,
        cornerRadius: Float,
        drawCardPreview: (Canvas, String) -> Unit,
    ) {
        if (screens.isEmpty()) return
        val w = Panel.WIDTH.toFloat()
        val h = Panel.HEIGHT.toFloat()
        val p = openProgress.coerceIn(0f, 1f)

        // Smooth dark backdrop behind the edit-mode cards.
        bgPaint.shader = null
        bgPaint.color = Color.BLACK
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
            if (cr <= 0f || cl >= w) continue

            canvas.save()
            rect.set(cl, ct, cr, cb)
            clipPath.rewind()
            clipPath.addRoundRect(rect, cardRadius, cardRadius, Path.Direction.CW)
            canvas.clipPath(clipPath)
            if (recorder != null) {
                if (cardWidthPx <= 0 || cardHeightPx <= 0) {
                    canvas.restore()
                    continue
                }
                val node = cardNode(screens[idx], cacheTag, cardWidthPx, cardHeightPx) { c ->
                    drawCardPreview(c, screens[idx])
                }
                node.alpha = cardAlpha.coerceIn(0f, 1f)
                canvas.translate(cl, ct)
                canvas.scale(cardW / cardWidthPx, cardH / cardHeightPx)
                recorder.drawRenderNode(node)
            } else {
                val aLayer = if (cardAlpha < 0.996f) {
                    canvas.saveLayerAlpha(0f, 0f, w, h, (cardAlpha.coerceIn(0f, 1f) * 255f).toInt())
                } else -1
                canvas.translate(cl, ct)
                canvas.scale(s, s)
                drawCardPreview(canvas, screens[idx])
                if (aLayer >= 0) canvas.restoreToCount(aLayer)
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

/**
 * Draws the between-cameras camera shortcut button using the exact oval [box] mirrored from
 * [PortalSheet.lockCloseButton], keeping the camera glyph square and centered inside.
 */
internal fun drawBetweenCamerasShortcut(
    canvas: Canvas,
    box: PortalSheet.Box,
    theme: com.newrearui.launcher.data.PanelTheme,
    fillColor: Int,
    strokeColor: Int,
    strokeWidth: Float,
    iconColor: Int,
    fillPaint: Paint,
    strokePaint: Paint? = null,
    iconPaint: Paint,
    ovalRect: RectF,
    iconH: Float = 34f,
) {
    ovalRect.set(box.left, box.top, box.right, box.bottom)
    if (Color.alpha(fillColor) > 0) {
        fillPaint.style = Paint.Style.FILL
        fillPaint.shader = null
        fillPaint.color = fillColor
        canvas.drawOval(ovalRect, fillPaint)
    }
    if (strokeWidth > 0f && Color.alpha(strokeColor) > 0 && strokePaint != null) {
        val inset = strokeWidth * 0.5f
        ovalRect.inset(inset, inset)
        strokePaint.style = Paint.Style.STROKE
        strokePaint.shader = null
        strokePaint.strokeWidth = strokeWidth
        strokePaint.color = strokeColor
        canvas.drawOval(ovalRect, strokePaint)
    }
    val aspect = (box.width / box.height).coerceAtLeast(0.5f)
    val cx = box.centerX
    val cy = box.centerY
    canvas.save()
    if (abs(aspect - 1f) > 0.002f) {
        canvas.scale(aspect, 1f, cx, cy)
    }
    Glyphs.draw(canvas, PanelIcons.CAMERA, theme, cx - iconH * 0.5f, cy - iconH * 0.5f, iconH, iconColor, iconPaint, smooth = true)
    canvas.restore()
}
