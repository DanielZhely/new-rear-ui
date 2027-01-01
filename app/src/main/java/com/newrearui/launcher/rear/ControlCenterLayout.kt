package com.newrearui.launcher.rear

import android.graphics.RectF
import com.newrearui.launcher.Panel

/**
 * Where the control centre's pieces stand, in panel units, at a pull of [progress]: the
 * brightness cell, the automatic-brightness button under it, and the four tiles. Moved out
 * of RearDialView (brightCellRect, autoButtonRect, quickTileRect, grown, ccShift) so the
 * panel and the shell's control centre lay out, and hit-test, alike.
 *
 * Each piece arrives as Arrival has it: slid down into place from [shift] above it, and
 * grown about its own middle ([grown]) — not the lot from one point.
 *
 * Right of the lens column, which ends at `lensRight` in panel units: the panel's own
 * Panel.CUTOUT_RIGHT for the panel's centre (RearDialView, laid out on the 17 Pro's
 * numbers throughout), the rear's own (RearGeometry.cutoutUnits) for the shell's over a guest.
 */
object ControlCenterLayout {

    /** Between the brightness cell and the round button under it. */
    const val BUTTON_GAP = 14f

    /**
     * What [hit] found: a tile is its index, 0 to 5 — the switches 0 to 3 (silent, Bluetooth, mobile
     * data, Wi-Fi), then [SHOT] and [RECORD] in their own row at the bottom.
     */
    const val NONE = -1
    const val SHOT = 4
    const val RECORD = 5
    const val TILES = 6
    const val AUTO = 6
    const val CELL = 7
    /** The tiles' rows: the switches' two, and the screenshot and recording's under them. */
    private const val ROWS = 3

    /**
     * How far above its place the contents are: from a quarter of the panel — half of the
     * half of the pull they are shown for — to nothing as they arrive.
     */
    fun shift(progress: Float): Float = -Arrival.offset(progress, Panel.HEIGHT.toFloat())

    /**
     * [r] grown into its place about its own middle: from Arrival.GROW_FROM of its size as
     * the contents start to arrive, to its whole size when they have.
     */
    fun grown(r: RectF, progress: Float): RectF {
        val g = Arrival.scale(progress)
        if (kotlin.math.abs(g - 1f) < 0.0005f) return r
        val dx = r.width() * (1f - g) / 2f
        val dy = r.height() * (1f - g) / 2f
        return RectF(r.left + dx, r.top + dy, r.right - dx, r.bottom - dy)
    }

    private fun grownInto(left: Float, top: Float, right: Float, bottom: Float, progress: Float, out: RectF) {
        val g = Arrival.scale(progress)
        if (kotlin.math.abs(g - 1f) < 0.0005f) {
            out.set(left, top, right, bottom)
            return
        }
        val dx = (right - left) * (1f - g) / 2f
        val dy = (bottom - top) * (1f - g) / 2f
        out.set(left + dx, top + dy, right - dx, bottom - dy)
    }

    /**
     * The brightness cell where it stands, slid down by [progress]: the charging cell's
     * width, short of the bottom by the round button under it.
     */
    fun cellRect(progress: Float, lensRight: Float): RectF =
        RectF().also { cellRectInto(progress, lensRight, it) }

    /** [cellRect] into [out], for callers drawing frame by frame. */
    fun cellRectInto(progress: Float, lensRight: Float, out: RectF) {
        val w = ChargeOverlay.width(Panel.WIDTH.toFloat())
        val left = lensRight + ChargeOverlay.MARGIN
        val shift = shift(progress)
        val bottom = Panel.HEIGHT - ChargeOverlay.MARGIN - w - BUTTON_GAP
        grownInto(left, ChargeOverlay.MARGIN + shift, left + w, bottom + shift, progress, out)
    }

    /** The automatic-brightness button under the cell: a disc as wide as the cell. */
    fun autoRect(progress: Float, lensRight: Float): RectF =
        RectF().also { autoRectInto(progress, lensRight, it) }

    /** [autoRect] into [out]. */
    fun autoRectInto(progress: Float, lensRight: Float, out: RectF) {
        val w = ChargeOverlay.width(Panel.WIDTH.toFloat())
        val left = lensRight + ChargeOverlay.MARGIN
        val top = Panel.HEIGHT - ChargeOverlay.MARGIN - w + shift(progress)
        grownInto(left, top, left + w, top + w, progress, out)
    }

    /**
     * The six tiles, two across and three down in the room right of the brightness — the switches
     * in the top two rows, the screenshot and the recording in the bottom one: one gap between them,
     * the same to the brightness, the panel's top, right and bottom.
     */
    fun tileRect(i: Int, progress: Float, lensRight: Float): RectF =
        RectF().also { tileRectInto(i, progress, lensRight, it) }

    /** [tileRect] into [out]. */
    fun tileRectInto(i: Int, progress: Float, lensRight: Float, out: RectF) {
        val g = ChargeOverlay.MARGIN
        val left = lensRight + ChargeOverlay.MARGIN + ChargeOverlay.width(Panel.WIDTH.toFloat()) + g
        val right = Panel.WIDTH - g
        val w = (right - left - g) / 2f
        val h = (Panel.HEIGHT - (ROWS + 1) * g) / ROWS
        val col = i % 2
        val row = i / 2
        val shift = shift(progress)
        val x = left + col * (w + g)
        val y = g + row * (h + g) + shift
        grownInto(x, y, x + w, y + h, progress, out)
    }

    /** What a finger at [x], [y] lands on, the centre open: [CELL], [AUTO], a tile's index, or [NONE]. */
    fun hit(x: Float, y: Float, lensRight: Float): Int = when {
        cellRect(1f, lensRight).contains(x, y) -> CELL
        autoRect(1f, lensRight).contains(x, y) -> AUTO
        else -> (0 until TILES).firstOrNull { tileRect(it, 1f, lensRight).contains(x, y) } ?: NONE
    }
}
