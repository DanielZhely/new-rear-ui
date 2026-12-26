package com.newrearui.launcher.rear

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure geometry, color contrast, and smooth easing for the curved camera-strip volume bar
 * drawn behind/around the rear camera lenses while a guest app runs beside them ([CameraStrip]).
 *
 * Path direction (0f -> 1f):
 *   bottom-right of camera space (lensRight, H)
 *   -> bottom edge -> bottom-left rounded corner
 *   -> up the left edge -> top-left rounded corner
 *   -> top edge -> top-right of camera space (lensRight, 0).
 *
 * The volume percentage badge sits in the middle-right gap between the two camera lenses —
 * the exact same spot as [PortalSheet.lockCloseButton] (and the Mi Fitness / Weather camera button).
 */
object CameraStripVolume {

    /** Smooth fill animation duration in milliseconds when volume changes. */
    const val EASE_MS = 160L

    /** Vertical drag distance (in panel units) for a full 0% -> 100% volume sweep. */
    const val DRAG_TRAVEL_UNITS = 340f

    /** Minimum movement (in panel units) before a touch in the camera space becomes a volume drag. */
    const val DRAG_SLOP_UNITS = 14f

    /** Sleek thin curved volume line (~1/6th of original 54u), sitting cleanly outside the lenses along the outer edge. */
    const val BAR_STROKE_UNITS = 10f

    /** Zero outer edge padding so the curved line hugs the very outer display edge cleanly. */
    const val EDGE_PAD_UNITS = 0f

    /** Perceived luminance threshold below which a sampled app color is lifted for visibility on OLED black. */
    private const val MIN_VISIBLE_LUMA = 0.16f

    /** Fallback luminous neutral when the guest app edge is pure black / very dark monochrome. */
    const val DARK_FALLBACK_COLOR = 0xFFD6DBE4.toInt()

    /**
     * Build the single continuous C-shaped volume bar path in display pixels, starting at the
     * bottom-right of the camera space and curving around the bottom-left, left, and top-left
     * edges to the top-right of the camera space.
     */
    fun buildBarPath(rear: RearGeometry, lensRightPx: Int, out: Path = Path()): Path {
        out.reset()
        val w = lensRightPx.toFloat().coerceAtLeast(1f)
        val h = rear.heightPx.toFloat().coerceAtLeast(1f)
        val stroke = strokePx(rear)
        val half = stroke * 0.5f
        val pad = EDGE_PAD_UNITS * minOf(rear.fitX, rear.fitY)
        val inset = half + pad
        // Square-capped ends sit flush against x = lensRightPx, touching the guest app content directly.
        val rightX = w.coerceAtLeast(inset + 1f)
        val topY = inset
        val botY = (h - inset).coerceAtLeast(topY + 1f)
        val leftX = inset
        val maxR = minOf((botY - topY) * 0.45f, (rightX - leftX).coerceAtLeast(1f))
        val cornerR = (rear.cornerPx.toFloat() - inset).coerceIn(12f, maxR.coerceAtLeast(12f))

        // Start at bottom-right of camera space -> bottom edge -> bottom-left corner arc
        out.moveTo(rightX, botY)
        out.lineTo(leftX + cornerR, botY)
        val botLeft = RectF(leftX, botY - cornerR * 2f, leftX + cornerR * 2f, botY)
        out.arcTo(botLeft, 90f, 90f, false)

        // Up the left edge -> top-left corner arc -> top edge to top-right of camera space
        out.lineTo(leftX, topY + cornerR)
        val topLeft = RectF(leftX, topY, leftX + cornerR * 2f, topY + cornerR * 2f)
        out.arcTo(topLeft, 180f, 90f, false)
        out.lineTo(rightX, topY)
        return out
    }

    /** Stroke width in display pixels. */
    fun strokePx(rear: RearGeometry): Float =
        BAR_STROKE_UNITS * minOf(rear.fitX, rear.fitY)

    /**
     * Exact center and radius (in display pixels) of the volume percentage slot between the two
     * camera lenses — matching [PortalSheet.lockCloseButton] (Mi Fitness / Weather camera spot).
     */
    data class BadgeSlot(val cx: Float, val cy: Float, val radiusX: Float, val radiusY: Float)

    fun badgeSlot(rear: RearGeometry): BadgeSlot {
        val aspect = (rear.fitY / rear.fitX).coerceAtLeast(0.5f)
        val box = PortalSheet.lockCloseButton(rear.cutoutUnits, aspect)
        return BadgeSlot(
            cx = box.centerX * rear.fitX,
            cy = box.centerY * rear.fitY,
            radiusX = (box.width * 0.5f) * rear.fitX,
            radiusY = (box.height * 0.5f) * rear.fitY,
        )
    }

    /** Perceived sRGB luminance in 0..1. */
    fun luminance(argb: Int): Float {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    /**
     * Resolve the visible fill color for the volume bar from the guest app's sampled [StripColor].
     * Uses the sampled color directly when clearly visible on OLED black; gently lifts very dark
     * colored tints so hue is preserved, and falls back to [DARK_FALLBACK_COLOR] for pure black.
     */
    fun barColor(sampledColor: Int): Int {
        val r = (sampledColor shr 16) and 0xFF
        val g = (sampledColor shr 8) and 0xFF
        val b = sampledColor and 0xFF
        val luma = luminance(sampledColor)
        if (luma >= MIN_VISIBLE_LUMA) {
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val chroma = maxOf(r, g, b) - minOf(r, g, b)
        if (chroma < 12) return DARK_FALLBACK_COLOR
        // Preserve the sampled hue while lifting brightness enough to read cleanly on OLED black.
        val targetLuma = 0.42f
        val boost = (targetLuma / max(luma, 0.04f)).coerceAtMost(6f)
        val nr = (r * boost).roundToInt().coerceIn(0, 255)
        val ng = (g * boost).roundToInt().coerceIn(0, 255)
        val nb = (b * boost).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
    }

    /** Subtle unfilled track color derived from [fillColor] over pure OLED black. */
    fun trackColor(fillColor: Int): Int {
        val r = (fillColor shr 16) and 0xFF
        val g = (fillColor shr 8) and 0xFF
        val b = fillColor and 0xFF
        return (46 shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Subtle unfilled track color that contrasts cleanly against [backgroundColor]. */
    fun trackColorForBackground(backgroundColor: Int): Int =
        if (luminance(backgroundColor) >= 0.52f) 0x28000000 else 0x2EFFFFFF

    /** High-contrast percentage text color over [backgroundColor]. */
    fun contrastTextColor(backgroundColor: Int): Int =
        if (luminance(backgroundColor) >= 0.52f) 0xEB101216.toInt() else 0xF5FFFFFF.toInt()

    /** Format fraction (0..1) as an integer percentage string (e.g. `"65%"`). */
    fun formatPercent(fraction: Float): String =
        "${(fraction.coerceIn(0f, 1f) * 100f).roundToInt()}%"

    /**
     * Compute the new volume step from a relative vertical drag in the camera space
     * (dragging UP increases volume, dragging DOWN decreases volume).
     */
    fun dragStep(startStep: Int, maxStep: Int, downY: Float, currentY: Float): Int {
        if (maxStep <= 0) return 0
        val deltaFraction = (downY - currentY) / DRAG_TRAVEL_UNITS
        return (startStep + deltaFraction * maxStep).roundToInt().coerceIn(0, maxStep)
    }

    /** Smoothly eased volume fraction (0..1) for 60 fps bar animation. */
    class Ease {
        private var from = 0f
        private var to = 0f
        private var startMs = 0L
        private var seeded = false

        fun at(target: Float, nowMs: Long): Float {
            val clamped = target.coerceIn(0f, 1f)
            if (!seeded) {
                seeded = true
                from = clamped
                to = clamped
                startMs = nowMs - EASE_MS
                return clamped
            }
            val cur = value(nowMs)
            if (abs(clamped - to) > 0.0005f) {
                from = cur
                to = clamped
                startMs = nowMs
            }
            return value(nowMs)
        }

        fun settled(nowMs: Long): Boolean = !seeded || nowMs - startMs >= EASE_MS

        private fun value(nowMs: Long): Float {
            val t = ((nowMs - startMs).toFloat() / EASE_MS).coerceIn(0f, 1f)
            return if (t >= 1f) to else from + (to - from) * Tween.easeInOut(t)
        }
    }
}
