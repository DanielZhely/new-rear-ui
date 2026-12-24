package com.newrearui.launcher.rear

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders the additional HyperOS lock-screen-inspired rear clock styles
 * ([PanelConfig.FACE_CLASSIC], [PanelConfig.FACE_MAGAZINE],
 * [PanelConfig.FACE_DIAL], [PanelConfig.FACE_BOLD_STACK]).
 *
 * All styles honour custom clock color, 12h/24h formatting, seconds visibility,
 * Glass SDF / pane refraction, Material You accents, AOD fade, and AOD badge squeeze bounds.
 */
class HyperOsClockFaces {

    private val primaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tmpRect = RectF()
    private val tmpBounds = Rect()
    private val tmpPath = Path()
    private var lastBoldFontKey: Typeface? = null
    private var boldTypeface: Typeface? = null
    private var lastLightFontKey: Typeface? = null
    private var lightTypeface: Typeface? = null
    private val serifBoldTypeface: Typeface by lazy {
        runCatching { Typeface.create(Typeface.SERIF, Typeface.BOLD) }.getOrDefault(Typeface.SERIF)
    }

    fun isCustomFace(faceId: String): Boolean = when (faceId) {
        PanelConfig.FACE_MAGAZINE,
        PanelConfig.FACE_DIAL,
        PanelConfig.FACE_BOLD_STACK,
        PanelConfig.FACE_CONDENSED,
        PanelConfig.FACE_EASTERN,
        PanelConfig.FACE_SPLIT,
        PanelConfig.FACE_CORNER,
        PanelConfig.FACE_DUAL -> true
        else -> false
    }

    /** Compute tight AOD veil cutout bounds for [faceId] within [area]. */
    fun aodBand(
        faceId: String,
        cx: Float,
        area: RectF,
        out: RectF,
    ) {
        val maxW = area.width().coerceAtLeast(120f)
        val maxH = area.height().coerceAtLeast(100f)
        val cy = area.centerY()
        when (faceId) {
            PanelConfig.FACE_DIAL -> {
                val r = (min(maxW, maxH) * 0.44f).coerceIn(58f, 168f)
                out.set(cx - r - 18f, cy - r - 18f, cx + r + 18f, cy + r + 18f)
            }
            PanelConfig.FACE_BOLD_STACK,
            PanelConfig.FACE_SPLIT -> {
                val w = min(maxW * 0.72f, 360f)
                val h = min(maxH * 0.90f, 310f)
                out.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
            }
            PanelConfig.FACE_CONDENSED,
            PanelConfig.FACE_DUAL -> {
                val w = min(maxW * 0.92f, 540f)
                val h = min(maxH * 0.96f, 340f)
                out.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
            }
            PanelConfig.FACE_EASTERN -> {
                val w = min(maxW * 0.86f, 460f)
                val h = min(maxH * 0.92f, 320f)
                out.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
            }
            PanelConfig.FACE_CORNER -> {
                val w = min(maxW * 0.72f, 340f)
                val h = min(maxH * 0.94f, 295f)
                val left = area.left + 12f
                val top = area.top + 8f
                out.set(left - 12f, top - 10f, min(area.right, left + w), min(area.bottom, top + h))
            }
            PanelConfig.FACE_MAGAZINE -> {
                val w = min(maxW * 0.86f, 470f)
                val h = min(maxH * 0.82f, 270f)
                out.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
            }
            else -> {
                val w = min(maxW * 0.88f, 520f)
                val h = min(maxH * 0.76f, 240f)
                out.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
            }
        }
    }

    fun draw(
        canvas: Canvas,
        faceId: String,
        now: Calendar,
        area: RectF,
        cx: Float,
        ink: Int,
        config: PanelConfig,
        typeface: Typeface?,
        twelveHour: Boolean,
        secondsAlpha: Float,
        aodBlend: Float,
        alpha: Float,
        glassClock: Boolean,
        drawSdf: (Canvas, String, Paint, Float, Float) -> Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
        silhouette: Boolean = false,
        drawSdfPath: ((Canvas, String, Path, Float, Float, Paint) -> Boolean)? = null,
        drawDualGlass: ((Canvas, CharArray, FloatArray, Array<Path>, Float, Float, Int, Float) -> Boolean)? = null,
    ) {
        if (alpha <= 0.004f) return
        val baseTp = typeface ?: Typeface.DEFAULT
        if (boldTypeface == null || lastBoldFontKey !== baseTp) {
            lastBoldFontKey = baseTp
            boldTypeface = runCatching { Typeface.create(baseTp, Typeface.BOLD) }.getOrDefault(baseTp)
        }
        if (lightTypeface == null || lastLightFontKey !== baseTp) {
            lastLightFontKey = baseTp
            lightTypeface = runCatching {
                Typeface.create(baseTp, 350, false)
            }.getOrElse { Typeface.create(baseTp, Typeface.NORMAL) }
        }

        val solidInk = (ink and 0x00FFFFFF) or (0xFF shl 24)
        val accentInk = if (silhouette) solidInk else resolveAccentColor(config, solidInk, aodBlend)
        val dimInk = if (silhouette) {
            solidInk
        } else {
            ColorUtils.setAlphaComponent(solidInk, (190 * (1f - aodBlend * 0.25f)).roundToInt().coerceIn(80, 255))
        }
        val effectiveGlass = glassClock && !silhouette
        val effectiveAlpha = if (silhouette) {
            (alpha * ((ink ushr 24) / 255f)).coerceIn(0f, 1f)
        } else {
            alpha
        }
        if (effectiveAlpha <= 0.004f) return

        val layer = if (silhouette && effectiveAlpha < 0.996f) {
            canvas.saveLayerAlpha(area.left - 360f, area.top - 360f, area.right + 360f, area.bottom + 360f, (effectiveAlpha * 255f).roundToInt().coerceIn(0, 255))
        } else -1
        try {
            when (faceId) {
                PanelConfig.FACE_MAGAZINE -> drawMagazineClock(
                    canvas, now, area, cx, solidInk, accentInk, dimInk, twelveHour,
                    secondsAlpha, effectiveGlass, drawSdf, drawGlassPill,
                )
                PanelConfig.FACE_DIAL -> drawMinimalDial(
                    canvas, now, area, cx, solidInk, accentInk, dimInk,
                    secondsAlpha, aodBlend, config.theme, effectiveGlass, silhouette, drawGlassPill,
                )
                PanelConfig.FACE_BOLD_STACK -> drawBoldStack(
                    canvas, now, area, cx, solidInk, accentInk, dimInk, twelveHour,
                    secondsAlpha, effectiveGlass, drawSdf, drawGlassPill,
                )
                PanelConfig.FACE_CONDENSED -> drawCondensedSerif(
                    canvas, now, area, cx, solidInk, accentInk, dimInk, twelveHour,
                    secondsAlpha, effectiveGlass, drawSdf, drawGlassPill,
                )
                PanelConfig.FACE_DUAL -> drawDualOverlap(
                    canvas, now, area, cx, solidInk, accentInk, dimInk, config, twelveHour,
                    secondsAlpha, aodBlend, effectiveGlass, silhouette, drawSdfPath, drawDualGlass, drawGlassPill,
                )
                PanelConfig.FACE_EASTERN -> drawEasternQuad(
                    canvas, now, area, cx, solidInk, accentInk, dimInk, twelveHour,
                    secondsAlpha, effectiveGlass, silhouette, drawSdf, drawGlassPill,
                )
                PanelConfig.FACE_SPLIT -> drawSplitHorizon(
                    canvas, now, area, cx, solidInk, accentInk, dimInk, twelveHour,
                    secondsAlpha, effectiveGlass, drawSdf, drawGlassPill,
                )
                PanelConfig.FACE_CORNER -> drawCornerStack(
                    canvas, now, area, solidInk, accentInk, dimInk, twelveHour,
                    secondsAlpha, effectiveGlass, drawSdf, drawGlassPill,
                )
            }
        } finally {
            if (layer >= 0) canvas.restoreToCount(layer)
        }
    }

    private fun sdfCenterY(baseline: Float, paint: Paint): Float =
        baseline + (paint.ascent() + paint.descent()) * 0.5f

    private fun drawAnimatedBadgePill(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        w: Float,
        h: Float,
        text: String,
        textSize: Float,
        accentInk: Int,
        textColor: Int,
        visibility: Float,
        tintAlphaMax: Int,
        glassClock: Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
        strokeFallbackAlpha: Int = 0,
    ) {
        val v = visibility.coerceIn(0f, 1f)
        if (v <= 0.01f || w < 2f || h < 2f) return
        val scale = 0.60f + 0.40f * v
        canvas.save()
        canvas.scale(scale, scale, centerX, centerY)
        tmpRect.set(centerX - w * 0.5f, centerY - h * 0.5f, centerX + w * 0.5f, centerY + h * 0.5f)
        val tint = ColorUtils.setAlphaComponent(accentInk, (tintAlphaMax * v).roundToInt().coerceIn(0, 255))
        val glassOk = glassClock && drawGlassPill(canvas, tmpRect, h * 0.5f, tint)
        if (!glassOk) {
            accentPaint.color = ColorUtils.setAlphaComponent(accentInk, ((tintAlphaMax * 0.78f) * v).roundToInt().coerceIn(0, 255))
            canvas.drawRoundRect(tmpRect, h * 0.5f, h * 0.5f, accentPaint)
            if (strokeFallbackAlpha > 0) {
                strokePaint.strokeWidth = 1.4f
                strokePaint.color = ColorUtils.setAlphaComponent(accentInk, (strokeFallbackAlpha * v).roundToInt().coerceIn(0, 255))
                canvas.drawRoundRect(tmpRect, h * 0.5f, h * 0.5f, strokePaint)
            }
        }
        secondaryPaint.typeface = boldTypeface
        secondaryPaint.textAlign = Paint.Align.CENTER
        secondaryPaint.textSize = textSize
        val baseA = (textColor ushr 24).coerceIn(0, 255)
        secondaryPaint.color = ColorUtils.setAlphaComponent(textColor, (baseA * v).roundToInt().coerceIn(0, 255))
        canvas.drawText(text, centerX, centerY + textSize * 0.35f, secondaryPaint)
        canvas.restore()
    }

    private fun resolveAccentColor(config: PanelConfig, solidInk: Int, aodBlend: Float): Int {
        config.fontColor?.let { return it }
        val raw = when {
            config.theme.isMaterialYou -> config.materialYouColors.primary
            config.theme.isGlass && config.glassWallpaperOpaqueColor != null -> config.glassWallpaperOpaqueColor
            config.rampColors.isNotEmpty() -> config.rampColors.first()
            else -> 0xFF4F9CFF.toInt()
        }
        val bright = ColorUtils.blendARGB(raw or (0xFF shl 24), 0xFFFFFFFF.toInt(), 0.18f)
        return ColorUtils.blendARGB(bright, solidInk, aodBlend * 0.45f)
    }

    private fun formattedTimeParts(now: Calendar, twelveHour: Boolean): Triple<String, String, String> {
        val h24 = now.get(Calendar.HOUR_OF_DAY)
        val min = now.get(Calendar.MINUTE)
        val sec = now.get(Calendar.SECOND)
        val hh = if (twelveHour) {
            val h12 = h24 % 12
            if (h12 == 0) "12" else String.format(Locale.US, "%d", h12)
        } else {
            String.format(Locale.US, "%02d", h24)
        }
        val mm = String.format(Locale.US, "%02d", min)
        val amPm = if (twelveHour) if (h24 < 12) "AM" else "PM" else null
        return Triple(hh, mm, String.format(Locale.US, "%02d", sec) + (amPm?.let { " $it" } ?: ""))
    }

    private fun drawMagazineClock(
        canvas: Canvas,
        now: Calendar,
        area: RectF,
        cx: Float,
        solidInk: Int,
        accentInk: Int,
        dimInk: Int,
        twelveHour: Boolean,
        secondsAlpha: Float,
        glassClock: Boolean,
        drawSdf: (Canvas, String, Paint, Float, Float) -> Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
    ) {
        val (hh, mm, meta) = formattedTimeParts(now, twelveHour)
        val secStr = meta.substringBefore(" ")
        val amPm = meta.substringAfter(" ", "").takeIf { it.isNotEmpty() }

        val maxW = area.width().coerceAtLeast(180f)
        val maxH = area.height().coerceAtLeast(120f)
        val hourSz = min(168f, maxH * 0.72f).coerceAtLeast(64f)
        val minSz = hourSz * 0.76f

        primaryPaint.typeface = boldTypeface
        primaryPaint.textAlign = Paint.Align.LEFT
        primaryPaint.textSize = hourSz
        primaryPaint.color = accentInk

        secondaryPaint.typeface = lightTypeface
        secondaryPaint.textAlign = Paint.Align.LEFT
        secondaryPaint.textSize = minSz
        secondaryPaint.color = solidInk

        val secVis = Tween.easeInOut(secondsAlpha.coerceIn(0f, 1f))
        val hW = primaryPaint.measureText(hh)
        val mW = secondaryPaint.measureText(mm)
        val accentBarW = 6f
        val barGap = 16f
        val midGap = 14f
        val fullSecBadgeW = 42f
        val secRoom = (12f + fullSecBadgeW) * secVis
        val blockW = accentBarW + barGap + hW + midGap + mW + secRoom
        val scale = if (blockW > maxW * 0.94f) (maxW * 0.94f) / blockW else 1f

        val cy = area.centerY()
        canvas.save()
        canvas.scale(scale, scale, cx, cy)

        val startX = cx - blockW * 0.5f
        // Vertical magazine spine bar on the left.
        tmpRect.set(startX, cy - hourSz * 0.42f, startX + accentBarW, cy + hourSz * 0.42f)
        if (!glassClock || !drawGlassPill(canvas, tmpRect, accentBarW * 0.5f, accentInk)) {
            accentPaint.color = accentInk
            canvas.drawRoundRect(tmpRect, accentBarW * 0.5f, accentBarW * 0.5f, accentPaint)
        }

        val hLeft = startX + accentBarW + barGap
        primaryPaint.getTextBounds("8", 0, 1, tmpBounds)
        val hMidY = cy - hourSz * 0.04f
        val hBase = hMidY - (tmpBounds.top + tmpBounds.bottom) * 0.5f
        if (!glassClock || !drawSdf(canvas, hh, primaryPaint, hLeft + hW, sdfCenterY(hBase, primaryPaint))) {
            canvas.drawText(hh, hLeft, hBase, primaryPaint)
        }

        val mLeft = hLeft + hW + midGap
        secondaryPaint.getTextBounds("8", 0, 1, tmpBounds)
        val mMidY = cy + hourSz * 0.14f
        val mBase = mMidY - (tmpBounds.top + tmpBounds.bottom) * 0.5f
        if (!glassClock || !drawSdf(canvas, mm, secondaryPaint, mLeft + mW, sdfCenterY(mBase, secondaryPaint))) {
            canvas.drawText(mm, mLeft, mBase, secondaryPaint)
        }

        // Small AM/PM tag above the offset minutes + seconds badge beside them (date comes from the clock's Date toggle).
        if (amPm != null) {
            accentPaint.typeface = boldTypeface
            accentPaint.textAlign = Paint.Align.LEFT
            accentPaint.textSize = 14f
            accentPaint.letterSpacing = 0.10f
            accentPaint.color = dimInk
            canvas.drawText(amPm, mLeft + 2f, mMidY - minSz * 0.45f, accentPaint)
            accentPaint.letterSpacing = 0f
        }

        if (secVis > 0.01f) {
            val sx = mLeft + mW + 12f
            drawAnimatedBadgePill(
                canvas, sx + fullSecBadgeW * 0.5f, mMidY, fullSecBadgeW, 30f, secStr, 16f,
                accentInk, solidInk, secVis, tintAlphaMax = 70,
                glassClock = glassClock, drawGlassPill = drawGlassPill,
            )
        }

        canvas.restore()
    }

    private fun drawMinimalDial(
        canvas: Canvas,
        now: Calendar,
        area: RectF,
        cx: Float,
        solidInk: Int,
        accentInk: Int,
        dimInk: Int,
        secondsAlpha: Float,
        aodBlend: Float,
        theme: PanelTheme,
        glassClock: Boolean,
        silhouette: Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
    ) {
        val r = (min(area.width(), area.height()) * 0.44f).coerceIn(58f, 168f)
        val cy = area.centerY()

        tmpRect.set(cx - r, cy - r, cx + r, cy + r)
        if (glassClock) {
            val bezelTint = ColorUtils.setAlphaComponent(accentInk, ((24 * (1f - aodBlend * 0.7f)).roundToInt()).coerceIn(0, 255))
            drawGlassPill(canvas, tmpRect, r, bezelTint)
        } else if (!silhouette && theme.isModernFlat) {
            accentPaint.color = ColorUtils.setAlphaComponent(solidInk, (18 * (1f - aodBlend)).roundToInt().coerceIn(0, 255))
            canvas.drawCircle(cx, cy, r, accentPaint)
        }

        // Subtle outer dial ring (solid rim in ClockGoo silhouette so the dial ring thresholds cleanly).
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeWidth = if (silhouette) 4.0f else 2.2f
        strokePaint.color = if (silhouette) {
            solidInk
        } else {
            ColorUtils.setAlphaComponent(solidInk, (75 * (1f - aodBlend * 0.4f)).roundToInt().coerceIn(28, 120))
        }
        canvas.drawCircle(cx, cy, r, strokePaint)

        // 60 tick marks around the perimeter, emphasizing every 5th hour marker.
        for (i in 0 until 60) {
            val isHour = i % 5 == 0
            val rad = (i * 6.0 - 90.0) * PI / 180.0
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            val outer = r * 0.93f
            val inner = if (isHour) r * 0.80f else r * 0.88f
            strokePaint.strokeWidth = if (isHour) 3.0f else 1.3f
            strokePaint.color = if (isHour || silhouette) solidInk else ColorUtils.setAlphaComponent(dimInk, 120)
            canvas.drawLine(cx + inner * cosA, cy + inner * sinA, cx + outer * cosA, cy + outer * sinA, strokePaint)
        }

        // Cardinal numerals 12 / 3 / 6 / 9.
        val numSize = (r * 0.16f).coerceIn(14f, 26f)
        secondaryPaint.typeface = boldTypeface
        secondaryPaint.textSize = numSize
        secondaryPaint.textAlign = Paint.Align.CENTER
        secondaryPaint.color = dimInk
        val numR = r * 0.64f
        val labels = listOf("12" to -90.0, "3" to 0.0, "6" to 90.0, "9" to 180.0)
        for ((txt, deg) in labels) {
            val rad = deg * PI / 180.0
            val tx = cx + numR * cos(rad).toFloat()
            val ty = cy + numR * sin(rad).toFloat() + numSize * 0.36f
            canvas.drawText(txt, tx, ty, secondaryPaint)
        }

        val sec = now.get(Calendar.SECOND) + now.get(Calendar.MILLISECOND) / 1000f
        val minVal = now.get(Calendar.MINUTE) + sec / 60f
        val hrVal = (now.get(Calendar.HOUR_OF_DAY) % 12) + minVal / 60f
        val hrAngle = hrVal * 30f
        val minAngle = minVal * 6f
        val secAngle = sec * 6f

        // Hour hand (tapered capsule).
        drawDialHand(canvas, cx, cy, hrAngle, r * 0.50f, r * 0.12f, 9.5f, solidInk)
        // Minute hand (slimmer elongated capsule).
        drawDialHand(canvas, cx, cy, minAngle, r * 0.76f, r * 0.15f, 6.2f, solidInk)

        // Sweeping accent second hand smoothly retracts and fades when hidden.
        val secVis = Tween.easeInOut(secondsAlpha.coerceIn(0f, 1f))
        if (secVis > 0.01f) {
            val sColor = ColorUtils.setAlphaComponent(accentInk, (255 * secVis).roundToInt().coerceIn(0, 255))
            drawDialHand(canvas, cx, cy, secAngle, r * 0.84f * secVis, r * 0.22f * secVis, 2.8f, sColor)
        }

        // Hub cap.
        accentPaint.color = accentInk
        canvas.drawCircle(cx, cy, 6.8f, accentPaint)
        accentPaint.color = solidInk
        canvas.drawCircle(cx, cy, 3.0f, accentPaint)
    }

    private fun drawDialHand(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        angleDeg: Float,
        length: Float,
        tail: Float,
        strokeW: Float,
        color: Int,
    ) {
        canvas.save()
        canvas.rotate(angleDeg, cx, cy)
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeWidth = strokeW
        strokePaint.color = color
        canvas.drawLine(cx, cy + tail, cx, cy - length, strokePaint)
        canvas.restore()
    }

    private fun drawBoldStack(
        canvas: Canvas,
        now: Calendar,
        area: RectF,
        cx: Float,
        solidInk: Int,
        accentInk: Int,
        dimInk: Int,
        twelveHour: Boolean,
        secondsAlpha: Float,
        glassClock: Boolean,
        drawSdf: (Canvas, String, Paint, Float, Float) -> Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
    ) {
        val (hh, mm, meta) = formattedTimeParts(now, twelveHour)
        val secStr = meta.substringBefore(" ")
        val amPm = meta.substringAfter(" ", "").takeIf { it.isNotEmpty() }

        val maxW = area.width().coerceAtLeast(160f)
        val maxH = area.height().coerceAtLeast(120f)
        val rowSz = min(148f, maxH * 0.46f).coerceAtLeast(52f)
        val lineStep = rowSz * 0.84f

        primaryPaint.typeface = boldTypeface
        primaryPaint.textAlign = Paint.Align.CENTER
        primaryPaint.textSize = rowSz
        primaryPaint.letterSpacing = -0.03f

        val secVis = Tween.easeInOut(secondsAlpha.coerceIn(0f, 1f))
        val topW = primaryPaint.measureText(hh)
        val botW = primaryPaint.measureText(mm)
        val sideReserve = maxOf(70f * secVis, if (amPm != null) 46f else 0f)
        val wide = maxOf(topW, botW) + sideReserve
        val scale = if (wide > maxW * 0.92f) (maxW * 0.92f) / wide else 1f

        val cy = area.centerY()
        canvas.save()
        canvas.scale(scale, scale, cx, cy)

        primaryPaint.getTextBounds("88", 0, 2, tmpBounds)
        val halfGlyphH = (tmpBounds.bottom - tmpBounds.top) * 0.5f

        // Top stacked hours in accented hero ink.
        primaryPaint.color = accentInk
        val topMidY = cy - lineStep * 0.5f
        val topBase = topMidY + halfGlyphH * 0.95f
        primaryPaint.textAlign = Paint.Align.LEFT
        val topLeft = cx - topW * 0.5f
        if (!glassClock || !drawSdf(canvas, hh, primaryPaint, topLeft + topW, sdfCenterY(topBase, primaryPaint))) {
            canvas.drawText(hh, topLeft, topBase, primaryPaint)
        }

        // Bottom stacked minutes in solid crisp white/theme ink.
        primaryPaint.color = solidInk
        val botMidY = cy + lineStep * 0.5f
        val botBase = botMidY + halfGlyphH * 0.95f
        val botLeft = cx - botW * 0.5f
        if (!glassClock || !drawSdf(canvas, mm, primaryPaint, botLeft + botW, sdfCenterY(botBase, primaryPaint))) {
            canvas.drawText(mm, botLeft, botBase, primaryPaint)
        }

        // Side seconds pill & AM/PM tucked beside the right edge of the stacked minutes.
        val sideX = cx + maxOf(topW, botW) * 0.5f + 16f
        if (secVis > 0.01f) {
            val pillW = 46f
            drawAnimatedBadgePill(
                canvas, sideX + pillW * 0.5f, botMidY, pillW, 28f, secStr, 15.5f,
                accentInk, solidInk, secVis, tintAlphaMax = 72,
                glassClock = glassClock, drawGlassPill = drawGlassPill,
            )
        }
        if (amPm != null) {
            secondaryPaint.typeface = boldTypeface
            secondaryPaint.textAlign = Paint.Align.LEFT
            secondaryPaint.textSize = 15f
            secondaryPaint.color = dimInk
            canvas.drawText(amPm, sideX + 4f, topMidY + 5f, secondaryPaint)
        }

        primaryPaint.letterSpacing = 0f
        canvas.restore()
    }

    /** HyperOS Condensed Serif/Display: vertically elongated (stretched up, never smashed sideways) 4-digit numerals. */
    private fun drawCondensedSerif(
        canvas: Canvas,
        now: Calendar,
        area: RectF,
        cx: Float,
        solidInk: Int,
        accentInk: Int,
        dimInk: Int,
        twelveHour: Boolean,
        secondsAlpha: Float,
        glassClock: Boolean,
        drawSdf: (Canvas, String, Paint, Float, Float) -> Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
    ) {
        val (hh, mm, meta) = formattedTimeParts(now, twelveHour)
        val hhPadded = if (hh.length == 1) "0$hh" else hh
        val secStr = meta.substringBefore(" ")
        val amPm = meta.substringAfter(" ", "").takeIf { it.isNotEmpty() }
        val mainStr = "$hhPadded$mm"

        val maxW = area.width().coerceAtLeast(180f)
        val maxH = area.height().coerceAtLeast(120f)
        val fontSize = min(132f, maxH * 0.50f).coerceAtLeast(48f)

        primaryPaint.typeface = serifBoldTypeface
        primaryPaint.textAlign = Paint.Align.CENTER
        primaryPaint.textSize = fontSize
        primaryPaint.letterSpacing = -0.02f
        primaryPaint.color = solidInk
        primaryPaint.getTextBounds(mainStr, 0, mainStr.length, tmpBounds)

        // Stretch upward cleanly rather than pinching horizontally.
        val stretchX = 0.96f
        val stretchY = 1.54f
        val drawnW = primaryPaint.measureText(mainStr) * stretchX
        val drawnH = tmpBounds.height().coerceAtLeast(1) * stretchY
        val fit = minOf(1f, (maxW * 0.90f) / drawnW.coerceAtLeast(1f), (maxH * 0.84f) / drawnH.coerceAtLeast(1f))
        val cy = area.centerY()

        val secVis = Tween.easeInOut(secondsAlpha.coerceIn(0f, 1f))
        canvas.save()
        canvas.scale(stretchX * fit, stretchY * fit, cx, cy)
        val baseY = cy - tmpBounds.exactCenterY()
        if (!glassClock || !drawSdf(canvas, mainStr, primaryPaint, cx + primaryPaint.measureText(mainStr) * 0.5f, sdfCenterY(baseY, primaryPaint))) {
            canvas.drawText(mainStr, cx, baseY, primaryPaint)
        }
        canvas.restore()
        primaryPaint.letterSpacing = 0f

        val pillVis = if (amPm != null) 1f else secVis
        if (pillVis > 0.01f) {
            val pillW = if (amPm != null) 46f + 38f * secVis else 48f
            val pillH = 26f
            val pillTop = min(area.bottom - pillH - 2f, cy + (drawnH * fit) * 0.5f + 10f)
            val label = when {
                amPm != null && secVis > 0.01f -> "$secStr $amPm"
                amPm != null -> amPm
                else -> "${secStr}s"
            }
            drawAnimatedBadgePill(
                canvas, cx, pillTop + pillH * 0.5f, pillW, pillH, label, 14f,
                accentInk, dimInk, pillVis, tintAlphaMax = 76,
                glassClock = glassClock, drawGlassPill = drawGlassPill,
            )
        }
    }

    private val dualCanonicalW = 100f
    private val dualCanonicalH = 385f
    private val dualDigitPaths: Array<Path?> = arrayOfNulls(10)

    private fun dualDigitPath(digitChar: Char): Path {
        val idx = digitChar - '0'
        if (idx !in 0..9) return dualDigitPath('0')
        dualDigitPaths[idx]?.let { return it }
        val w = dualCanonicalW
        val h = dualCanonicalH
        val rOuter = 46f
        val rInner = 5.5f
        val p = Path()
        fun addStadium(left: Float, top: Float, right: Float, bottom: Float, r: Float): Path =
            Path().apply { addRoundRect(RectF(left, top, right, bottom), r, r, Path.Direction.CW) }
        fun addRectP(left: Float, top: Float, right: Float, bottom: Float): Path =
            Path().apply { addRect(left, top, right, bottom, Path.Direction.CW) }
        fun sub(base: Path, cut: Path) {
            base.op(cut, Path.Op.DIFFERENCE)
        }
        fun uni(base: Path, add: Path) {
            base.op(add, Path.Op.UNION)
        }
        when (idx) {
            0 -> {
                p.set(addStadium(0f, 0f, w, h, rOuter))
                sub(p, addStadium(44.5f, 44f, 55.5f, h - 44f, rInner))
            }
            1 -> {
                p.set(addRectP(27.5f, 0f, 72.5f, h))
                val flag = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(72.5f, 0f)
                    lineTo(72.5f, 42f)
                    lineTo(27.5f, 62f)
                    lineTo(0f, 42f)
                    close()
                }
                uni(p, flag)
                uni(p, addRectP(0f, h - 44f, w, h))
            }
            2 -> {
                p.set(addStadium(0f, 0f, w, h, rOuter))
                uni(p, addRectP(50f, h - 44f, w, h))
                sub(p, addStadium(0f, 44f, 55.5f, 168f, rInner))
                sub(p, addRectP(0f, 44f, 12f, 168f))
                sub(p, addStadium(44.5f, 214f, w, h - 44f, rInner))
                sub(p, addRectP(88f, 214f, w, h - 44f))
            }
            3 -> {
                p.set(addStadium(0f, 0f, w, h, rOuter))
                sub(p, addStadium(0f, 44f, 55.5f, 168f, rInner))
                sub(p, addRectP(0f, 44f, 12f, 168f))
                sub(p, addRectP(0f, 168f, 26f, 214f))
                sub(p, addStadium(0f, 214f, 55.5f, h - 44f, rInner))
                sub(p, addRectP(0f, 214f, 12f, h - 44f))
            }
            4 -> {
                p.set(addRectP(0f, 0f, 44.5f, 214f))
                uni(p, addRectP(55.5f, 0f, w, h))
                uni(p, addRectP(0f, 174f, w, 224f))
                uni(p, addRectP(34f, 210f, w, h))
                val bevel = Path().apply {
                    moveTo(0f, 200f)
                    lineTo(36f, 234f)
                    lineTo(36f, 200f)
                    close()
                }
                uni(p, bevel)
            }
            5 -> {
                p.set(addStadium(0f, 0f, w, h, rOuter))
                uni(p, addRectP(0f, 0f, 50f, 44f))
                sub(p, addStadium(44.5f, 44f, w, 168f, rInner))
                sub(p, addRectP(88f, 44f, w, 168f))
                sub(p, addStadium(0f, 214f, 55.5f, h - 44f, rInner))
                sub(p, addRectP(0f, 214f, 12f, h - 44f))
            }
            6 -> {
                p.set(addStadium(0f, 0f, w, h, rOuter))
                sub(p, addStadium(44.5f, 44f, 55.5f, 162f, rInner))
                sub(p, addRectP(50f, 132f, w, 180f))
                sub(p, addStadium(44.5f, 222f, 55.5f, h - 44f, rInner))
            }
            7 -> {
                p.set(addRectP(0f, 0f, w, 46f))
                uni(p, addRectP(54f, 0f, w, h))
            }
            8 -> {
                p.set(addStadium(0f, 0f, w, h, rOuter))
                sub(p, addStadium(44.5f, 44f, 55.5f, 172f, rInner))
                sub(p, addStadium(44.5f, 213f, 55.5f, h - 44f, rInner))
            }
            9 -> {
                p.set(addStadium(0f, 0f, w, h, rOuter))
                sub(p, addStadium(44.5f, 44f, 55.5f, 163f, rInner))
                sub(p, addRectP(0f, 205f, 50f, 253f))
                sub(p, addStadium(44.5f, 223f, 55.5f, h - 44f, rInner))
            }
        }
        dualDigitPaths[idx] = p
        return p
    }

    /**
     * HyperOS Dual ("1604" full-height modular condensed numerals matching reference screenshot 1:1):
     * - Normal top/bottom cap shapes with extended vertical middle waist.
     * - Material / Color: crisp side-by-side layout with dual-color hours vs minutes.
     * - Glass: overlapping last 2 digits rendered translucent over their left neighbors (default 10%).
     */
    private fun drawDualOverlap(
        canvas: Canvas,
        now: Calendar,
        area: RectF,
        cx: Float,
        solidInk: Int,
        accentInk: Int,
        dimInk: Int,
        config: PanelConfig,
        twelveHour: Boolean,
        secondsAlpha: Float,
        aodBlend: Float,
        glassClock: Boolean,
        silhouette: Boolean,
        drawSdfPath: ((Canvas, String, Path, Float, Float, Paint) -> Boolean)?,
        drawDualGlass: ((Canvas, CharArray, FloatArray, Array<Path>, Float, Float, Int, Float) -> Boolean)?,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
    ) {
        val (hh, mm, meta) = formattedTimeParts(now, twelveHour)
        val hhPadded = if (hh.length == 1) "0$hh" else hh
        val secStr = meta.substringBefore(" ")
        val amPm = meta.substringAfter(" ", "").takeIf { it.isNotEmpty() }
        val chars = charArrayOf(
            hhPadded.getOrElse(0) { '0' },
            hhPadded.getOrElse(1) { '0' },
            mm.getOrElse(0) { '0' },
            mm.getOrElse(1) { '0' },
        )

        val maxW = area.width().coerceAtLeast(180f)
        val maxH = area.height().coerceAtLeast(130f)
        val secVis = Tween.easeInOut(secondsAlpha.coerceIn(0f, 1f))
        val pillVis = if (amPm != null) 1f else secVis
        val pillReserve = if (pillVis > 0.01f) 32f * pillVis else 0f
        val availH = (maxH - pillReserve).coerceAtLeast(100f)

        val isGlassLayer = glassClock && !silhouette
        // Every theme uses separate digit cells, with an additional hour/minute separator.
        val gap01 = dualCanonicalW * 0.077f
        val gap12 = dualCanonicalW * 0.231f
        val gap23 = dualCanonicalW * 0.077f
        val totalUnitsW = dualCanonicalW * 4f + gap01 + gap12 + gap23

        val fit = minOf(
            (maxW * 0.94f) / totalUnitsW.coerceAtLeast(1f),
            (availH * 0.94f) / dualCanonicalH,
        )
        val blockW = totalUnitsW * fit
        val blockH = dualCanonicalH * fit
        val blockCy = area.centerY() - pillReserve * 0.36f
        val startX = cx - blockW * 0.5f
        val topY = blockCy - blockH * 0.5f

        val xOffsets = floatArrayOf(
            0f,
            dualCanonicalW + gap01,
            dualCanonicalW * 2f + gap01 + gap12,
            dualCanonicalW * 3f + gap01 + gap12 + gap23,
        )

        val hasCustomColor = config.fontColor != null || config.infoClockColor != null || config.clockColor != null
        val hourInk: Int
        val minInk: Int
        when {
            silhouette -> {
                hourInk = solidInk
                minInk = solidInk
            }
            isGlassLayer -> {
                hourInk = solidInk
                minInk = solidInk
            }
            config.theme.isMaterialYou -> {
                val baseHr = if (hasCustomColor) solidInk else ColorUtils.blendARGB(0xFFFFFFFF.toInt(), config.materialYouColors.onPrimaryContainer, 0.24f)
                val baseMin = config.fontColor ?: ColorUtils.blendARGB(config.materialYouColors.primary or (0xFF shl 24), 0xFFFFFFFF.toInt(), 0.14f)
                hourInk = baseHr
                minInk = ColorUtils.blendARGB(baseMin, solidInk, aodBlend * 0.25f)
            }
            else -> {
                hourInk = solidInk
                minInk = accentInk
            }
        }

        val overlapOpq = config.clockDualGlassOpacity.coerceIn(0.05f, 1.0f)
        val paths = Array(4) { i -> dualDigitPath(chars[i]) }

        primaryPaint.style = Paint.Style.FILL
        canvas.save()
        canvas.translate(startX, topY)
        canvas.scale(fit, fit)
        val renderedDualGlass = isGlassLayer && drawDualGlass != null &&
            drawDualGlass.invoke(canvas, chars, xOffsets, paths, dualCanonicalW, dualCanonicalH, solidInk, overlapOpq)
        if (!renderedDualGlass) {
            val fallbackMinAlpha = if (isGlassLayer) (overlapOpq * 255f).roundToInt().coerceIn(12, 255) else 255
            for (i in 0 until 4) {
                val ch = chars[i]
                val path = paths[i]
                val col = if (i < 2) hourInk else minInk
                val a = if (i >= 2 && isGlassLayer) fallbackMinAlpha else 255
                primaryPaint.color = ColorUtils.setAlphaComponent(col, a)
                canvas.save()
                canvas.translate(xOffsets[i], 0f)
                val usedSdf = glassClock && drawSdfPath != null && drawSdfPath.invoke(
                    canvas, "dual:$ch", path, dualCanonicalW, dualCanonicalH, primaryPaint,
                )
                if (!usedSdf) {
                    canvas.drawPath(path, primaryPaint)
                }
                canvas.restore()
            }
            primaryPaint.alpha = 255
        }
        canvas.restore()

        if (pillVis > 0.01f) {
            val pillW = if (amPm != null) 46f + 38f * secVis else 48f
            val pillH = 26f
            val pillTop = min(area.bottom - pillH - 2f, blockCy + blockH * 0.5f + 6f)
            val tag = when {
                amPm != null && secVis > 0.01f -> "$secStr $amPm"
                amPm != null -> amPm
                else -> "${secStr}s"
            }
            drawAnimatedBadgePill(
                canvas, cx, pillTop + pillH * 0.5f, pillW, pillH, tag, 14.5f,
                accentInk, dimInk, pillVis, tintAlphaMax = 76,
                glassClock = glassClock, drawGlassPill = drawGlassPill,
            )
        }
    }

    /** HyperOS Eastern Aesthetics ("16:25" staggered diagonal quad serif without overlap or internal date). */
    private fun drawEasternQuad(
        canvas: Canvas,
        now: Calendar,
        area: RectF,
        cx: Float,
        solidInk: Int,
        accentInk: Int,
        dimInk: Int,
        twelveHour: Boolean,
        secondsAlpha: Float,
        glassClock: Boolean,
        silhouette: Boolean,
        drawSdf: (Canvas, String, Paint, Float, Float) -> Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
    ) {
        val (hh, mm, meta) = formattedTimeParts(now, twelveHour)
        val hhPadded = if (hh.length == 1) "0$hh" else hh
        val secStr = meta.substringBefore(" ")
        val amPm = meta.substringAfter(" ", "").takeIf { it.isNotEmpty() }

        val d0 = hhPadded.substring(0, 1)
        val d1 = hhPadded.substring(1, 2)
        val d2 = mm.substring(0, 1)
        val d3 = mm.substring(1, 2)

        val maxW = area.width().coerceAtLeast(180f)
        val maxH = area.height().coerceAtLeast(130f)
        val digitSz = min(124f, maxH * 0.42f).coerceAtLeast(46f)
        val cy = area.centerY()

        primaryPaint.typeface = serifBoldTypeface
        primaryPaint.textAlign = Paint.Align.CENTER
        primaryPaint.textSize = digitSz
        primaryPaint.color = solidInk
        primaryPaint.getTextBounds("0", 0, 1, tmpBounds)
        val halfH = -tmpBounds.exactCenterY()
        val capH = tmpBounds.height().toFloat().coerceAtLeast(digitSz * 0.68f)
        val glyphW = primaryPaint.measureText("0").coerceAtLeast(digitSz * 0.56f)

        val secVis = Tween.easeInOut(secondsAlpha.coerceIn(0f, 1f))
        // Separate columns and rows cleanly using measured glyph dimensions so digits never touch or overlap.
        val colSep = glyphW * 0.84f
        val rowStep = capH * 1.18f
        val spanW = colSep * 2.10f + glyphW + maxOf(70f * secVis, if (amPm != null) 46f else 0f)
        val spanH = rowStep * 1.58f + capH
        val fit = minOf(1f, (maxW * 0.90f) / spanW.coerceAtLeast(1f), (maxH * 0.92f) / spanH.coerceAtLeast(1f))

        canvas.save()
        canvas.scale(fit, fit, cx, cy)

        fun drawDigit(d: String, px: Float, py: Float) {
            val base = py + halfH
            if (!glassClock || !drawSdf(canvas, d, primaryPaint, px + primaryPaint.measureText(d) * 0.5f, sdfCenterY(base, primaryPaint))) {
                canvas.drawText(d, px, base, primaryPaint)
            }
        }

        // Exact staggered quad from Eastern Aesthetics screenshot (1 upper-left, 2 lower-left, 6 mid-upper-right, 5 lower-right).
        drawDigit(d0, cx - colSep * 0.72f, cy - rowStep * 0.78f)
        drawDigit(d2, cx - colSep * 1.06f, cy + rowStep * 0.40f)
        drawDigit(d1, cx + colSep * 0.92f, cy - rowStep * 0.38f)
        drawDigit(d3, cx + colSep * 0.68f, cy + rowStep * 0.78f)

        // Signature warm orange/accent two-dot colon centered between left and right columns.
        val colonColor = if (silhouette) solidInk else ColorUtils.blendARGB(0xFFFF692B.toInt(), accentInk, 0.32f)
        val secVal = now.get(Calendar.SECOND)
        val pulseTarget = if (secVal % 2 == 1) 140f else 255f
        val colonAlpha = (255f + (pulseTarget - 255f) * secVis).roundToInt().coerceIn(0, 255)
        accentPaint.color = ColorUtils.setAlphaComponent(colonColor, colonAlpha)
        val dotR = digitSz * 0.072f
        val dotX = cx - colSep * 0.08f
        canvas.drawCircle(dotX, cy - digitSz * 0.14f, dotR, accentPaint)
        canvas.drawCircle(dotX, cy + digitSz * 0.14f, dotR, accentPaint)

        val pillVis = if (amPm != null) 1f else secVis
        if (pillVis > 0.01f) {
            val sideX = cx + colSep * 1.48f
            val pillW = if (amPm != null) 44f + 32f * secVis else 44f
            val pillH = 26f
            val label = when {
                amPm != null && secVis > 0.01f -> "$secStr $amPm"
                amPm != null -> amPm
                else -> secStr
            }
            drawAnimatedBadgePill(
                canvas, sideX + pillW * 0.5f, cy + rowStep * 0.78f, pillW, pillH, label, 14.5f,
                colonColor, dimInk, pillVis, tintAlphaMax = 76,
                glassClock = glassClock, drawGlassPill = drawGlassPill,
            )
        }

        canvas.restore()
    }

    /** HyperOS Split Horizon ("05 / APRIL 6 SUNDAY / 36"): clean wide geometric light split numerals. */
    private fun drawSplitHorizon(
        canvas: Canvas,
        now: Calendar,
        area: RectF,
        cx: Float,
        solidInk: Int,
        accentInk: Int,
        dimInk: Int,
        twelveHour: Boolean,
        secondsAlpha: Float,
        glassClock: Boolean,
        drawSdf: (Canvas, String, Paint, Float, Float) -> Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
    ) {
        val (hh, mm, meta) = formattedTimeParts(now, twelveHour)
        val hhPadded = if (hh.length == 1) "0$hh" else hh
        val secStr = meta.substringBefore(" ")
        val amPm = meta.substringAfter(" ", "").takeIf { it.isNotEmpty() }

        val maxW = area.width().coerceAtLeast(180f)
        val maxH = area.height().coerceAtLeast(130f)
        val secVis = Tween.easeInOut(secondsAlpha.coerceIn(0f, 1f))
        val digitSz = min(108f, maxH * 0.34f).coerceAtLeast(42f)
        val gapBand = 50f
        val fit = minOf(1f, (maxW * 0.88f) / 340f, (maxH * 0.90f) / (gapBand + digitSz * 1.75f))
        val cy = area.centerY()

        primaryPaint.typeface = lightTypeface
        primaryPaint.textAlign = Paint.Align.CENTER
        primaryPaint.textSize = digitSz
        primaryPaint.letterSpacing = 0.08f
        primaryPaint.color = ColorUtils.blendARGB(solidInk, accentInk, 0.28f)
        primaryPaint.getTextBounds("05", 0, 2, tmpBounds)
        val halfH = -tmpBounds.exactCenterY()

        canvas.save()
        canvas.scale(fit, fit, cx, cy)

        val topY = cy - gapBand * 0.5f - digitSz * 0.42f
        val botY = cy + gapBand * 0.5f + digitSz * 0.42f

        val topBase = topY + halfH
        val botBase = botY + halfH
        if (!glassClock || !drawSdf(canvas, hhPadded, primaryPaint, cx + primaryPaint.measureText(hhPadded) * 0.5f, sdfCenterY(topBase, primaryPaint))) {
            canvas.drawText(hhPadded, cx, topBase, primaryPaint)
        }
        if (!glassClock || !drawSdf(canvas, mm, primaryPaint, cx + primaryPaint.measureText(mm) * 0.5f, sdfCenterY(botBase, primaryPaint))) {
            canvas.drawText(mm, cx, botBase, primaryPaint)
        }
        primaryPaint.letterSpacing = 0f

        val topDate = String.format(Locale.US, "%tB %d", now, now.get(Calendar.DAY_OF_MONTH)).uppercase(Locale.US)
        val baseDay = buildString {
            append(String.format(Locale.US, "%tA", now).uppercase(Locale.US))
            if (amPm != null) append(" · ").append(amPm)
        }
        val secSuffix = " · $secStr"
        secondaryPaint.typeface = boldTypeface
        secondaryPaint.textAlign = Paint.Align.CENTER
        secondaryPaint.textSize = 14.5f
        secondaryPaint.letterSpacing = 0.14f
        secondaryPaint.color = dimInk
        canvas.drawText(topDate, cx, cy - 5f, secondaryPaint)
        val baseDayW = secondaryPaint.measureText(baseDay)
        val secSuffixW = secondaryPaint.measureText(secSuffix)
        val shiftedCx = cx - secSuffixW * 0.5f * secVis
        canvas.drawText(baseDay, shiftedCx, cy + 16f, secondaryPaint)
        if (secVis > 0.01f) {
            val secCx = shiftedCx + baseDayW * 0.5f + secSuffixW * 0.5f
            val baseA = (dimInk ushr 24).coerceIn(0, 255)
            secondaryPaint.color = ColorUtils.setAlphaComponent(dimInk, (baseA * secVis).roundToInt().coerceIn(0, 255))
            canvas.save()
            canvas.scale(0.65f + 0.35f * secVis, 1f, shiftedCx + baseDayW * 0.5f, cy + 11f)
            canvas.drawText(secSuffix, secCx, cy + 16f, secondaryPaint)
            canvas.restore()
        }
        secondaryPaint.letterSpacing = 0f

        canvas.restore()
    }

    /** HyperOS Corner Stack ("10:37 / JUL / 7/22"): clean top-left minimalist lock stack. */
    private fun drawCornerStack(
        canvas: Canvas,
        now: Calendar,
        area: RectF,
        solidInk: Int,
        accentInk: Int,
        dimInk: Int,
        twelveHour: Boolean,
        secondsAlpha: Float,
        glassClock: Boolean,
        drawSdf: (Canvas, String, Paint, Float, Float) -> Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
    ) {
        val (hh, mm, meta) = formattedTimeParts(now, twelveHour)
        val timeStr = "$hh:$mm"
        val monthStr = String.format(Locale.US, "%tb", now).uppercase(Locale.US)
        val dateStr = "${now.get(Calendar.MONTH) + 1}/${now.get(Calendar.DAY_OF_MONTH)}"
        val secStr = meta.substringBefore(" ")
        val amPm = meta.substringAfter(" ", "").takeIf { it.isNotEmpty() }

        val maxH = area.height().coerceAtLeast(120f)
        val sz = min(84f, maxH * 0.28f).coerceAtLeast(36f)
        val step = sz * 0.94f
        val leftX = area.left + 16f
        val topMidY = area.top + sz * 0.65f

        primaryPaint.typeface = lightTypeface
        primaryPaint.textAlign = Paint.Align.LEFT
        primaryPaint.textSize = sz
        primaryPaint.letterSpacing = -0.02f
        primaryPaint.color = solidInk
        primaryPaint.getTextBounds(timeStr, 0, timeStr.length, tmpBounds)
        val halfH = -tmpBounds.exactCenterY()

        val row2Mid = topMidY + step
        val row3Mid = topMidY + step * 2f

        val secVis = Tween.easeInOut(secondsAlpha.coerceIn(0f, 1f))
        val row1Base = topMidY + halfH
        val row2Base = row2Mid + halfH
        val row3Base = row3Mid + halfH
        if (!glassClock || !drawSdf(canvas, timeStr, primaryPaint, leftX + primaryPaint.measureText(timeStr), sdfCenterY(row1Base, primaryPaint))) {
            canvas.drawText(timeStr, leftX, row1Base, primaryPaint)
        }
        primaryPaint.color = ColorUtils.blendARGB(solidInk, accentInk, 0.22f)
        if (!glassClock || !drawSdf(canvas, monthStr, primaryPaint, leftX + primaryPaint.measureText(monthStr), sdfCenterY(row2Base, primaryPaint))) {
            canvas.drawText(monthStr, leftX, row2Base, primaryPaint)
        }
        primaryPaint.color = solidInk
        if (!glassClock || !drawSdf(canvas, dateStr, primaryPaint, leftX + primaryPaint.measureText(dateStr), sdfCenterY(row3Base, primaryPaint))) {
            canvas.drawText(dateStr, leftX, row3Base, primaryPaint)
        }
        primaryPaint.letterSpacing = 0f

        val pillVis = if (amPm != null) 1f else secVis
        if (pillVis > 0.01f) {
            val sideX = leftX + primaryPaint.measureText(timeStr) + 14f
            if (sideX + 52f < area.right) {
                val pillW = if (amPm != null) 44f + 32f * secVis else 44f
                val pillH = 24f
                val tag = when {
                    amPm != null && secVis > 0.01f -> "$secStr $amPm"
                    amPm != null -> amPm
                    else -> secStr
                }
                drawAnimatedBadgePill(
                    canvas, sideX + pillW * 0.5f, topMidY, pillW, pillH, tag, 13.5f,
                    accentInk, dimInk, pillVis, tintAlphaMax = 72,
                    glassClock = glassClock, drawGlassPill = drawGlassPill,
                )
            }
        }
    }
}
