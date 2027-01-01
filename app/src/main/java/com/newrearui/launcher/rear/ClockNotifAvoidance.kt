package com.newrearui.launcher.rear

import kotlin.math.hypot

/**
 * Computes a minimal move-first, contract-only-if-needed transform so ANY clock bounding box
 * avoids overlapping active AOD notification badges in any placement (around cameras, above
 * clock, top, bottom, or custom dp offsets).
 *
 * Pure JVM math (no Android framework dependencies) so every scenario is unit-tested.
 */
object ClockNotifAvoidance {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f
        val isEmpty: Boolean get() = width <= 0.5f || height <= 0.5f

        fun intersects(other: Box): Boolean =
            !isEmpty && !other.isEmpty &&
                left < other.right && right > other.left &&
                top < other.bottom && bottom > other.top
    }

    /**
     * Transform applied about ([clock.centerX], [clock.centerY]):
     *   canvas.translate(dx, dy)
     *   canvas.scale(scale, scale, clock.centerX, clock.centerY)
     */
    data class Transform(val dx: Float = 0f, val dy: Float = 0f, val scale: Float = 1f) {
        val isIdentity: Boolean
            get() = kotlin.math.abs(dx) < 0.05f && kotlin.math.abs(dy) < 0.05f && scale >= 0.999f
    }

    const val MIN_SCALE = 0.42f
    private const val MIN_REGION_SIZE = 48f

    /**
     * Resolve the transform for [clock] inside [safeArea] to clear [notif]:
     * 1. If [notif] is null/empty or does not intersect [clock]: identity (no move, no scale).
     * 2. If any clear sub-region of [safeArea] (above, below, right, left of [notif]) fits
     *    [clock] at 1.0x scale: move into the closest fitting region with scale = 1f (no shrink).
     * 3. Otherwise: contract just enough to fit the sub-region that preserves the largest scale
     *    (tie-breaking by smallest move) and seat the contracted clock cleanly inside it.
     */
    fun resolve(clock: Box, notif: Box?, safeArea: Box): Transform {
        if (clock.isEmpty || notif == null || notif.isEmpty || safeArea.isEmpty) return Transform()
        if (!clock.intersects(notif)) return Transform()

        val candidates = listOf(
            // Below notifications
            Box(safeArea.left, maxOf(safeArea.top, notif.bottom), safeArea.right, safeArea.bottom),
            // Above notifications
            Box(safeArea.left, safeArea.top, safeArea.right, minOf(safeArea.bottom, notif.top)),
            // Right of notifications
            Box(maxOf(safeArea.left, notif.right), safeArea.top, safeArea.right, safeArea.bottom),
            // Left of notifications
            Box(safeArea.left, safeArea.top, minOf(safeArea.right, notif.left), safeArea.bottom),
        ).filter { it.width >= MIN_REGION_SIZE && it.height >= MIN_REGION_SIZE }

        if (candidates.isEmpty()) return Transform()

        val cw = clock.width
        val ch = clock.height
        val cx = clock.centerX
        val cy = clock.centerY

        // Phase 1: Pure MOVE (scale = 1f) whenever at least one clear region has enough room.
        var bestMove: Transform? = null
        var bestMoveDist = Float.POSITIVE_INFINITY
        for (cand in candidates) {
            if (cand.width + 0.5f >= cw && cand.height + 0.5f >= ch) {
                val targetCx = cx.coerceIn(cand.left + cw * 0.5f, (cand.right - cw * 0.5f).coerceAtLeast(cand.left + cw * 0.5f))
                val targetCy = cy.coerceIn(cand.top + ch * 0.5f, (cand.bottom - ch * 0.5f).coerceAtLeast(cand.top + ch * 0.5f))
                val dx = targetCx - cx
                val dy = targetCy - cy
                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (dist < bestMoveDist) {
                    bestMoveDist = dist
                    bestMove = Transform(dx = dx, dy = dy, scale = 1f)
                }
            }
        }
        if (bestMove != null) return bestMove

        // Phase 2: Not enough room to move without contracting -> pick the region that keeps the
        // largest scale (least contraction), tie-breaking by shortest travel distance.
        var bestContract = Transform()
        var bestScale = -1f
        var bestContractDist = Float.POSITIVE_INFINITY
        for (cand in candidates) {
            val scale = minOf(1f, cand.width / cw, cand.height / ch).coerceIn(MIN_SCALE, 1f)
            val sw = cw * scale
            val sh = ch * scale
            val targetCx = cx.coerceIn(cand.left + sw * 0.5f, (cand.right - sw * 0.5f).coerceAtLeast(cand.left + sw * 0.5f))
            val targetCy = cy.coerceIn(cand.top + sh * 0.5f, (cand.bottom - sh * 0.5f).coerceAtLeast(cand.top + sh * 0.5f))
            val dx = targetCx - cx
            val dy = targetCy - cy
            val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            val betterScale = scale > bestScale + 0.005f
            val sameScaleCloser = kotlin.math.abs(scale - bestScale) <= 0.005f && dist < bestContractDist
            if (betterScale || sameScaleCloser) {
                bestScale = scale
                bestContractDist = dist
                bestContract = Transform(dx = dx, dy = dy, scale = scale)
            }
        }
        return bestContract
    }
}
