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
        PanelConfig.FACE_CLASSIC,
        PanelConfig.FACE_MAGAZINE,
        PanelConfig.FACE_DIAL,
        PanelConfig.FACE_BOLD_STACK,
        PanelConfig.FACE_CONDENSED,
        PanelConfig.FACE_TALL_STACK,
        PanelConfig.FACE_POSTER,
        PanelConfig.FACE_EASTERN,
        PanelConfig.FACE_SPLIT,
        PanelConfig.FACE_CORNER -> true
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
            PanelConfig.FACE_TALL_STACK,
            PanelConfig.FACE_SPLIT -> {
                val w = min(maxW * 0.72f, 360f)
                val h = min(maxH * 0.90f, 310f)
                out.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
            }
            PanelConfig.FACE_CONDENSED,
            PanelConfig.FACE_POSTER -> {
                val w = min(maxW * 0.90f, 520f)
                val h = min(maxH * 0.94f, 330f)
                out.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
            }
            PanelConfig.FACE_EASTERN -> {
                val w = min(maxW * 0.86f, 460f)
                val h = min(maxH * 0.92f, 320f)
                out.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
            }
            PanelConfig.FACE_CORNER -> {
                val w = min(maxW * 0.62f, 310f)
                val h = min(maxH * 0.82f, 250f)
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

        val layer = if (effectiveAlpha < 0.996f) {
            canvas.saveLayerAlpha(area.left - 180f, area.top - 180f, area.right + 180f, area.bottom + 180f, (effectiveAlpha * 255f).roundToInt().coerceIn(0, 255))
        } else -1
        try {
            when (faceId) {
                PanelConfig.FACE_CLASSIC -> drawClassicEditorial(
                    canvas, now, area, cx, solidInk, accentInk, dimInk, twelveHour,
                    secondsAlpha, aodBlend, effectiveGlass, drawSdf, drawGlassPill,
                )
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
                PanelConfig.FACE_TALL_STACK -> drawTallStack(
                    canvas, now, area, cx, solidInk, accentInk, dimInk, twelveHour,
                    secondsAlpha, effectiveGlass, drawSdf, drawGlassPill,
                )
                PanelConfig.FACE_POSTER -> drawPosterStack(
                    canvas, now, area, cx, solidInk, accentInk, dimInk, twelveHour,
                    secondsAlpha, effectiveGlass, drawSdf, drawGlassPill,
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

    private fun resolveAccentColor(config: PanelConfig, solidInk: Int, aodBlend: Float): Int {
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

    private fun drawClassicEditorial(
        canvas: Canvas,
        now: Calendar,
        area: RectF,
        cx: Float,
        solidInk: Int,
        accentInk: Int,
        dimInk: Int,
        twelveHour: Boolean,
        secondsAlpha: Float,
        aodBlend: Float,
        glassClock: Boolean,
        drawSdf: (Canvas, String, Paint, Float, Float) -> Boolean,
        drawGlassPill: (Canvas, RectF, Float, Int) -> Boolean,
    ) {
        val h24 = now.get(Calendar.HOUR_OF_DAY)
        val min = now.get(Calendar.MINUTE)
        val sec = now.get(Calendar.SECOND)
        val hStr = if (twelveHour) {
            val h12 = h24 % 12
            if (h12 == 0) "12" else h12.toString()
        } else {
            String.format(Locale.US, "%02d", h24)
        }
        val mainStr = "$hStr:${String.format(Locale.US, "%02d", min)}"
        val secStr = String.format(Locale.US, "%02d", sec)
        val amPm = if (twelveHour) if (h24 < 12) "AM" else "PM" else null

        val maxW = area.width().coerceAtLeast(180f)
        val maxH = area.height().coerceAtLeast(110f)
        val fontSize = min(132f, maxH * 0.56f).coerceAtLeast(52f)

        primaryPaint.typeface = lightTypeface
        primaryPaint.textAlign = Paint.Align.LEFT
        primaryPaint.textSize = fontSize
        primaryPaint.color = solidInk
        primaryPaint.letterSpacing = -0.02f

        val mainW = primaryPaint.measureText(mainStr)
        val secFontSz = fontSize * 0.24f
        secondaryPaint.typeface = boldTypeface
        secondaryPaint.textSize = secFontSz
        secondaryPaint.textAlign = Paint.Align.CENTER
        val secPillW = if (secondsAlpha > 0.02f) secondaryPaint.measureText("88") + 22f else 0f
        val amPmW = if (amPm != null) secondaryPaint.measureText("PM") + 10f else 0f
        val sideW = maxOf(secPillW, amPmW)
        val gap = if (sideW > 0f) 14f else 0f
        val totalW = mainW + gap + sideW
        val scale = if (totalW > maxW * 0.94f) (maxW * 0.94f) / totalW else 1f

        val cy = area.centerY() + 10f
        canvas.save()
        canvas.scale(scale, scale, cx, cy)

        // Editorial header rule + weekday tag cleanly above the digits.
        val dayStr = now.getDisplayName(Calendar.DAY_OF_WEEK, Calendar.LONG, Locale.getDefault())?.uppercase(Locale.getDefault()) ?: ""
        secondaryPaint.textSize = 15f
        secondaryPaint.letterSpacing = 0.14f
        secondaryPaint.color = dimInk
        val tagW = secondaryPaint.measureText(dayStr)
        val headerY = cy - fontSize * 0.50f
        val barHalf = min(mainW * 0.44f, 180f)
        val sideGap = 14f
        if (barHalf - tagW * 0.5f - sideGap > 18f) {
            strokePaint.strokeWidth = 1.6f
            strokePaint.color = ColorUtils.setAlphaComponent(accentInk, ((160 * (1f - aodBlend * 0.45f)).roundToInt()).coerceIn(60, 220))
            canvas.drawLine(cx - barHalf, headerY, cx - tagW * 0.5f - sideGap, headerY, strokePaint)
            canvas.drawLine(cx + tagW * 0.5f + sideGap, headerY, cx + barHalf, headerY, strokePaint)
        }
        canvas.drawText(dayStr, cx, headerY + 5.5f, secondaryPaint)
        secondaryPaint.letterSpacing = 0f

        val mainLeft = cx - totalW * 0.5f
        primaryPaint.getTextBounds("8", 0, 1, tmpBounds)
        val midY = cy + 12f
        val baseline = midY - (tmpBounds.top + tmpBounds.bottom) * 0.5f
        if (!glassClock || !drawSdf(canvas, mainStr, primaryPaint, mainLeft + mainW, midY)) {
            canvas.drawText(mainStr, mainLeft, baseline, primaryPaint)
        }

        if (sideW > 0f) {
            val rightX = mainLeft + mainW + gap + sideW * 0.5f
            if (secondsAlpha > 0.02f && secPillW > 0f) {
                val pillH = secFontSz + 14f
                val pillCy = if (amPm != null) midY + secFontSz * 0.65f else baseline - pillH * 0.5f
                tmpRect.set(rightX - secPillW * 0.5f, pillCy - pillH * 0.5f, rightX + secPillW * 0.5f, pillCy + pillH * 0.5f)
                val pillTint = ColorUtils.setAlphaComponent(accentInk, (58 * secondsAlpha).roundToInt().coerceIn(0, 255))
                val glassOk = glassClock && drawGlassPill(canvas, tmpRect, pillH * 0.5f, pillTint)
                if (!glassOk) {
                    accentPaint.color = ColorUtils.setAlphaComponent(accentInk, (44 * secondsAlpha).roundToInt().coerceIn(0, 255))
                    canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, accentPaint)
                    strokePaint.strokeWidth = 1.4f
                    strokePaint.color = ColorUtils.setAlphaComponent(accentInk, (125 * secondsAlpha).roundToInt().coerceIn(0, 255))
                    canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, strokePaint)
                }
                secondaryPaint.textSize = secFontSz
                secondaryPaint.color = ColorUtils.setAlphaComponent(solidInk, (240 * secondsAlpha).roundToInt().coerceIn(0, 255))
                canvas.drawText(secStr, rightX, pillCy + secFontSz * 0.35f, secondaryPaint)
            }
            if (amPm != null) {
                secondaryPaint.textSize = secFontSz * 0.9f
                secondaryPaint.color = dimInk
                val apY = if (secondsAlpha > 0.02f) midY - secFontSz * 0.55f else baseline - fontSize * 0.45f
                canvas.drawText(amPm, rightX, apY, secondaryPaint)
            }
        }
        primaryPaint.letterSpacing = 0f
        canvas.restore()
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

        val hW = primaryPaint.measureText(hh)
        val mW = secondaryPaint.measureText(mm)
        val accentBarW = 6f
        val barGap = 16f
        val midGap = 14f
        val secBadgeW = if (secondsAlpha > 0.02f) 42f else 0f
        val blockW = accentBarW + barGap + hW + midGap + mW + (if (secBadgeW > 0f) 12f + secBadgeW else 0f)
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
        if (!glassClock || !drawSdf(canvas, hh, primaryPaint, hLeft + hW, hMidY)) {
            canvas.drawText(hh, hLeft, hBase, primaryPaint)
        }

        val mLeft = hLeft + hW + midGap
        secondaryPaint.getTextBounds("8", 0, 1, tmpBounds)
        val mMidY = cy + hourSz * 0.14f
        val mBase = mMidY - (tmpBounds.top + tmpBounds.bottom) * 0.5f
        if (!glassClock || !drawSdf(canvas, mm, secondaryPaint, mLeft + mW, mMidY)) {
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

        if (secondsAlpha > 0.02f) {
            val sx = mLeft + mW + 12f
            val pillH = 30f
            tmpRect.set(sx, mMidY - pillH * 0.5f, sx + secBadgeW, mMidY + pillH * 0.5f)
            val tint = ColorUtils.setAlphaComponent(accentInk, (70 * secondsAlpha).roundToInt().coerceIn(0, 255))
            if (!glassClock || !drawGlassPill(canvas, tmpRect, pillH * 0.5f, tint)) {
                accentPaint.color = tint
                canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, accentPaint)
            }
            accentPaint.typeface = boldTypeface
            accentPaint.textAlign = Paint.Align.CENTER
            accentPaint.textSize = 16f
            accentPaint.color = ColorUtils.setAlphaComponent(solidInk, (235 * secondsAlpha).roundToInt().coerceIn(0, 255))
            canvas.drawText(secStr, tmpRect.centerX(), tmpRect.centerY() + 5.5f, accentPaint)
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

        // Sweeping accent second hand when visible & awake.
        if (secondsAlpha > 0.02f) {
            val sColor = ColorUtils.setAlphaComponent(accentInk, (255 * secondsAlpha).roundToInt().coerceIn(0, 255))
            drawDialHand(canvas, cx, cy, secAngle, r * 0.84f, r * 0.22f, 2.8f, sColor)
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

        val topW = primaryPaint.measureText(hh)
        val botW = primaryPaint.measureText(mm)
        val wide = maxOf(topW, botW) + (if (secondsAlpha > 0.02f || amPm != null) 70f else 0f)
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
        if (!glassClock || !drawSdf(canvas, hh, primaryPaint, topLeft + topW, topMidY)) {
            canvas.drawText(hh, topLeft, topBase, primaryPaint)
        }

        // Bottom stacked minutes in solid crisp white/theme ink.
        primaryPaint.color = solidInk
        val botMidY = cy + lineStep * 0.5f
        val botBase = botMidY + halfGlyphH * 0.95f
        val botLeft = cx - botW * 0.5f
        if (!glassClock || !drawSdf(canvas, mm, primaryPaint, botLeft + botW, botMidY)) {
            canvas.drawText(mm, botLeft, botBase, primaryPaint)
        }

        // Side seconds pill & AM/PM tucked beside the right edge of the stacked minutes.
        val sideX = cx + maxOf(topW, botW) * 0.5f + 16f
        if (secondsAlpha > 0.02f) {
            val pillW = 46f
            val pillH = 28f
            tmpRect.set(sideX, botMidY - pillH * 0.5f, sideX + pillW, botMidY + pillH * 0.5f)
            val tint = ColorUtils.setAlphaComponent(accentInk, (72 * secondsAlpha).roundToInt().coerceIn(0, 255))
            if (!glassClock || !drawGlassPill(canvas, tmpRect, pillH * 0.5f, tint)) {
                accentPaint.color = tint
                canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, accentPaint)
            }
            secondaryPaint.typeface = boldTypeface
            secondaryPaint.textAlign = Paint.Align.CENTER
            secondaryPaint.textSize = 15.5f
            secondaryPaint.color = ColorUtils.setAlphaComponent(solidInk, (240 * secondsAlpha).roundToInt().coerceIn(0, 255))
            canvas.drawText(secStr, tmpRect.centerX(), tmpRect.centerY() + 5.5f, secondaryPaint)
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

        canvas.save()
        canvas.scale(stretchX * fit, stretchY * fit, cx, cy)
        val baseY = cy - tmpBounds.exactCenterY()
        if (!glassClock || !drawSdf(canvas, mainStr, primaryPaint, cx + primaryPaint.measureText(mainStr) * 0.5f, cy)) {
            canvas.drawText(mainStr, cx, baseY, primaryPaint)
        }
        canvas.restore()
        primaryPaint.letterSpacing = 0f

        if (secondsAlpha > 0.02f || amPm != null) {
            val pillW = if (amPm != null && secondsAlpha > 0.02f) 84f else 48f
            val pillH = 26f
            val pillTop = min(area.bottom - pillH - 2f, cy + (drawnH * fit) * 0.5f + 10f)
            tmpRect.set(cx - pillW * 0.5f, pillTop, cx + pillW * 0.5f, pillTop + pillH)
            val tint = ColorUtils.setAlphaComponent(accentInk, 76)
            if (!glassClock || !drawGlassPill(canvas, tmpRect, pillH * 0.5f, tint)) {
                accentPaint.color = tint
                canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, accentPaint)
            }
            val label = when {
                secondsAlpha > 0.02f && amPm != null -> "$secStr $amPm"
                secondsAlpha > 0.02f -> "${secStr}s"
                else -> amPm.orEmpty()
            }
            secondaryPaint.typeface = boldTypeface
            secondaryPaint.textAlign = Paint.Align.CENTER
            secondaryPaint.textSize = 14f
            secondaryPaint.color = ColorUtils.setAlphaComponent(dimInk, 235)
            canvas.drawText(label, tmpRect.centerX(), tmpRect.centerY() + 5f, secondaryPaint)
        }
    }

    /** HyperOS Tall Stack ("05 / 36" vertically stretched 2-row numerals, full width). */
    private fun drawTallStack(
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

        val maxW = area.width().coerceAtLeast(160f)
        val maxH = area.height().coerceAtLeast(130f)
        val rowSz = min(108f, maxH * 0.34f).coerceAtLeast(42f)
        val stretchX = 0.96f
        val stretchY = 1.46f
        val lineStep = rowSz * 1.18f

        primaryPaint.typeface = lightTypeface
        primaryPaint.textAlign = Paint.Align.CENTER
        primaryPaint.textSize = rowSz
        primaryPaint.letterSpacing = -0.02f
        primaryPaint.color = solidInk
        primaryPaint.getTextBounds("05", 0, 2, tmpBounds)

        val topW = primaryPaint.measureText(hhPadded) * stretchX
        val botW = primaryPaint.measureText(mm) * stretchX
        val wide = maxOf(topW, botW) + (if (secondsAlpha > 0.02f || amPm != null) 66f else 0f)
        val totalH = lineStep + tmpBounds.height().coerceAtLeast(1) * stretchY
        val fit = minOf(1f, (maxW * 0.90f) / wide.coerceAtLeast(1f), (maxH * 0.90f) / totalH.coerceAtLeast(1f))
        val cy = area.centerY()

        canvas.save()
        canvas.scale(fit, fit, cx, cy)
        val halfH = -tmpBounds.exactCenterY()
        val topMidY = cy - lineStep * 0.5f
        val botMidY = cy + lineStep * 0.5f

        canvas.save()
        canvas.scale(stretchX, stretchY, cx, topMidY)
        if (!glassClock || !drawSdf(canvas, hhPadded, primaryPaint, cx + primaryPaint.measureText(hhPadded) * 0.5f, topMidY)) {
            canvas.drawText(hhPadded, cx, topMidY + halfH, primaryPaint)
        }
        canvas.restore()

        primaryPaint.color = ColorUtils.blendARGB(solidInk, accentInk, 0.25f)
        canvas.save()
        canvas.scale(stretchX, stretchY, cx, botMidY)
        if (!glassClock || !drawSdf(canvas, mm, primaryPaint, cx + primaryPaint.measureText(mm) * 0.5f, botMidY)) {
            canvas.drawText(mm, cx, botMidY + halfH, primaryPaint)
        }
        canvas.restore()

        val sideX = cx + maxOf(topW, botW) * 0.5f + 16f
        if (secondsAlpha > 0.02f) {
            val pillW = 44f
            val pillH = 26f
            tmpRect.set(sideX, botMidY - pillH * 0.5f, sideX + pillW, botMidY + pillH * 0.5f)
            val tint = ColorUtils.setAlphaComponent(accentInk, (72 * secondsAlpha).roundToInt().coerceIn(0, 255))
            if (!glassClock || !drawGlassPill(canvas, tmpRect, pillH * 0.5f, tint)) {
                accentPaint.color = tint
                canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, accentPaint)
            }
            secondaryPaint.typeface = boldTypeface
            secondaryPaint.textAlign = Paint.Align.CENTER
            secondaryPaint.textSize = 15f
            secondaryPaint.color = ColorUtils.setAlphaComponent(solidInk, (240 * secondsAlpha).roundToInt().coerceIn(0, 255))
            canvas.drawText(secStr, tmpRect.centerX(), tmpRect.centerY() + 5f, secondaryPaint)
        }
        if (amPm != null) {
            secondaryPaint.typeface = boldTypeface
            secondaryPaint.textAlign = Paint.Align.LEFT
            secondaryPaint.textSize = 14.5f
            secondaryPaint.color = dimInk
            canvas.drawText(amPm, sideX + 4f, topMidY + 5f, secondaryPaint)
        }

        primaryPaint.letterSpacing = 0f
        canvas.restore()
    }

    /** HyperOS Poster ("0536"): heavy vertically elongated numerals without internal date. */
    private fun drawPosterStack(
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
        val timeStr = "$hhPadded$mm"
        val secStr = meta.substringBefore(" ")
        val amPm = meta.substringAfter(" ", "").takeIf { it.isNotEmpty() }

        val maxW = area.width().coerceAtLeast(180f)
        val maxH = area.height().coerceAtLeast(120f)
        val sz = min(142f, maxH * 0.48f).coerceAtLeast(48f)
        val stretchX = 0.94f
        val stretchY = 1.44f

        primaryPaint.typeface = boldTypeface
        primaryPaint.textAlign = Paint.Align.CENTER
        primaryPaint.textSize = sz
        primaryPaint.letterSpacing = -0.03f
        primaryPaint.getTextBounds(timeStr, 0, timeStr.length, tmpBounds)

        val blockW = primaryPaint.measureText(timeStr) * stretchX
        val blockH = tmpBounds.height().coerceAtLeast(1) * stretchY
        val fit = minOf(1f, (maxW * 0.90f) / blockW.coerceAtLeast(1f), (maxH * 0.84f) / blockH.coerceAtLeast(1f))
        val cy = area.centerY()

        canvas.save()
        canvas.scale(stretchX * fit, stretchY * fit, cx, cy)
        primaryPaint.color = solidInk
        val baseY = cy - tmpBounds.exactCenterY()
        if (!glassClock || !drawSdf(canvas, timeStr, primaryPaint, cx + primaryPaint.measureText(timeStr) * 0.5f, cy)) {
            canvas.drawText(timeStr, cx, baseY, primaryPaint)
        }
        canvas.restore()
        primaryPaint.letterSpacing = 0f

        if (secondsAlpha > 0.02f || amPm != null) {
            val pillW = if (amPm != null && secondsAlpha > 0.02f) 84f else 48f
            val pillH = 26f
            val pillTop = min(area.bottom - pillH - 2f, cy + (blockH * fit) * 0.5f + 10f)
            tmpRect.set(cx - pillW * 0.5f, pillTop, cx + pillW * 0.5f, pillTop + pillH)
            val tint = ColorUtils.setAlphaComponent(accentInk, 76)
            if (!glassClock || !drawGlassPill(canvas, tmpRect, pillH * 0.5f, tint)) {
                accentPaint.color = tint
                canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, accentPaint)
            }
            val tag = when {
                secondsAlpha > 0.02f && amPm != null -> "$secStr $amPm"
                secondsAlpha > 0.02f -> "${secStr}s"
                else -> amPm.orEmpty()
            }
            secondaryPaint.typeface = boldTypeface
            secondaryPaint.textAlign = Paint.Align.CENTER
            secondaryPaint.textSize = 14.5f
            secondaryPaint.color = dimInk
            canvas.drawText(tag, tmpRect.centerX(), tmpRect.centerY() + 5f, secondaryPaint)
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

        // Separate columns and rows cleanly using measured glyph dimensions so digits never touch or overlap.
        val colSep = glyphW * 0.84f
        val rowStep = capH * 1.18f
        val spanW = colSep * 2.10f + glyphW + (if (secondsAlpha > 0.02f || amPm != null) 70f else 0f)
        val spanH = rowStep * 1.58f + capH
        val fit = minOf(1f, (maxW * 0.90f) / spanW.coerceAtLeast(1f), (maxH * 0.92f) / spanH.coerceAtLeast(1f))

        canvas.save()
        canvas.scale(fit, fit, cx, cy)

        fun drawDigit(d: String, px: Float, py: Float) {
            if (!glassClock || !drawSdf(canvas, d, primaryPaint, px + primaryPaint.measureText(d) * 0.5f, py)) {
                canvas.drawText(d, px, py + halfH, primaryPaint)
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
        val colonAlpha = if (secondsAlpha > 0.02f && secVal % 2 == 1) 140 else 255
        accentPaint.color = ColorUtils.setAlphaComponent(colonColor, colonAlpha)
        val dotR = digitSz * 0.072f
        val dotX = cx - colSep * 0.08f
        canvas.drawCircle(dotX, cy - digitSz * 0.04f, dotR, accentPaint)
        canvas.drawCircle(dotX, cy + digitSz * 0.24f, dotR, accentPaint)

        if (secondsAlpha > 0.02f || amPm != null) {
            val sideX = cx + colSep * 1.48f
            val pillW = if (amPm != null && secondsAlpha > 0.02f) 76f else 44f
            val pillH = 26f
            tmpRect.set(sideX, cy + rowStep * 0.78f - pillH * 0.5f, sideX + pillW, cy + rowStep * 0.78f + pillH * 0.5f)
            val tint = ColorUtils.setAlphaComponent(colonColor, 76)
            if (!glassClock || !drawGlassPill(canvas, tmpRect, pillH * 0.5f, tint)) {
                accentPaint.color = tint
                canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, accentPaint)
            }
            val label = when {
                secondsAlpha > 0.02f && amPm != null -> "$secStr $amPm"
                secondsAlpha > 0.02f -> secStr
                else -> amPm.orEmpty()
            }
            secondaryPaint.typeface = boldTypeface
            secondaryPaint.textAlign = Paint.Align.CENTER
            secondaryPaint.textSize = 14.5f
            secondaryPaint.color = dimInk
            canvas.drawText(label, tmpRect.centerX(), tmpRect.centerY() + 5f, secondaryPaint)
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
        val digitSz = min(108f, maxH * 0.34f).coerceAtLeast(42f)
        val gapBand = 50f
        val fit = min(1f, (maxW * 0.88f) / 340f)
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

        if (!glassClock || !drawSdf(canvas, hhPadded, primaryPaint, cx + primaryPaint.measureText(hhPadded) * 0.5f, topY)) {
            canvas.drawText(hhPadded, cx, topY + halfH, primaryPaint)
        }
        if (!glassClock || !drawSdf(canvas, mm, primaryPaint, cx + primaryPaint.measureText(mm) * 0.5f, botY)) {
            canvas.drawText(mm, cx, botY + halfH, primaryPaint)
        }
        primaryPaint.letterSpacing = 0f

        val topDate = String.format(Locale.US, "%tB %d", now, now.get(Calendar.DAY_OF_MONTH)).uppercase(Locale.US)
        val botDay = buildString {
            append(String.format(Locale.US, "%tA", now).uppercase(Locale.US))
            if (amPm != null) append(" · ").append(amPm)
            if (secondsAlpha > 0.02f) append(" · ").append(secStr)
        }
        secondaryPaint.typeface = boldTypeface
        secondaryPaint.textAlign = Paint.Align.CENTER
        secondaryPaint.textSize = 14.5f
        secondaryPaint.letterSpacing = 0.14f
        secondaryPaint.color = dimInk
        canvas.drawText(topDate, cx, cy - 5f, secondaryPaint)
        canvas.drawText(botDay, cx, cy + 16f, secondaryPaint)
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

        if (!glassClock || !drawSdf(canvas, timeStr, primaryPaint, leftX + primaryPaint.measureText(timeStr), topMidY)) {
            canvas.drawText(timeStr, leftX, topMidY + halfH, primaryPaint)
        }
        primaryPaint.color = ColorUtils.blendARGB(solidInk, accentInk, 0.22f)
        if (!glassClock || !drawSdf(canvas, monthStr, primaryPaint, leftX + primaryPaint.measureText(monthStr), row2Mid)) {
            canvas.drawText(monthStr, leftX, row2Mid + halfH, primaryPaint)
        }
        primaryPaint.color = solidInk
        if (!glassClock || !drawSdf(canvas, dateStr, primaryPaint, leftX + primaryPaint.measureText(dateStr), row3Mid)) {
            canvas.drawText(dateStr, leftX, row3Mid + halfH, primaryPaint)
        }
        primaryPaint.letterSpacing = 0f

        if (secondsAlpha > 0.02f || amPm != null) {
            val sideX = leftX + primaryPaint.measureText(timeStr) + 14f
            if (sideX + 52f < area.right) {
                val pillW = if (amPm != null && secondsAlpha > 0.02f) 76f else 44f
                val pillH = 24f
                tmpRect.set(sideX, topMidY - pillH * 0.5f, sideX + pillW, topMidY + pillH * 0.5f)
                val tint = ColorUtils.setAlphaComponent(accentInk, 72)
                if (!glassClock || !drawGlassPill(canvas, tmpRect, pillH * 0.5f, tint)) {
                    accentPaint.color = tint
                    canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, accentPaint)
                }
                val tag = when {
                    secondsAlpha > 0.02f && amPm != null -> "$secStr $amPm"
                    secondsAlpha > 0.02f -> secStr
                    else -> amPm.orEmpty()
                }
                secondaryPaint.typeface = boldTypeface
                secondaryPaint.textAlign = Paint.Align.CENTER
                secondaryPaint.textSize = 13.5f
                secondaryPaint.color = dimInk
                canvas.drawText(tag, tmpRect.centerX(), tmpRect.centerY() + 4.5f, secondaryPaint)
            }
        }
    }
}
