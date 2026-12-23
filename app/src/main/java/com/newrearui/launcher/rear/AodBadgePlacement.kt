package com.newrearui.launcher.rear

import com.newrearui.launcher.Panel

/** Reserved icon cells include the count pill and spacing, rather than only the bitmap. */
object AodBadgePlacement {
    data class Cell(val x: Float, val y: Float, val radius: Float = 30f) {
        val left get() = x - radius
        val right get() = x + radius
        val top get() = y - radius
        val bottom get() = y + radius
        fun overlaps(left: Float, top: Float, right: Float, bottom: Float) =
            this.left < right && this.right > left && this.top < bottom && this.bottom > top
    }

    fun cells(style: String, count: Int, safeLeft: Float, clockTop: Float, size: Int = 0, offsetX: Float = 0f, offsetY: Float = 0f): List<Cell> {
        val n = count.coerceIn(0, 8)
        val radius = iconSize(size) / 2f + 12f
        val step = radius * 2f + 4f
        val clampedLeft = safeLeft.coerceIn(0f, Panel.WIDTH - 120f)
        val left = clampedLeft + radius + 2f
        val right = Panel.WIDTH - radius - 8f
        val center = (left + right) / 2f
        val base = when (style) {
            "top" -> 48f
            "bottom" -> Panel.HEIGHT - radius - 8f
            else -> (clockTop - 86f).coerceIn(48f, Panel.HEIGHT - 210f)
        }
        val columns = minOf(5, ((right - left) / step).toInt() + 1).coerceAtLeast(1)
        val raw = List(n) { i ->
            val row = i / columns
            val rowCount = minOf(columns, n - row * columns)
            val gap = minOf(step, (right - left) / (rowCount - 1).coerceAtLeast(1))
            Cell(center + (i % columns - (rowCount - 1) / 2f) * gap, if (style == "bottom") base - row * step else base + row * step, radius)
        }
        if (raw.isEmpty()) return raw
        val minDx = clampedLeft + 2f - raw.minOf { it.left }
        val maxDx = maxOf(minDx, Panel.WIDTH - 4f - raw.maxOf { it.right })
        val minDy = 4f - raw.minOf { it.top }
        val maxDy = maxOf(minDy, Panel.HEIGHT - 4f - raw.maxOf { it.bottom })
        val dx = offsetX.coerceIn(minDx, maxDx)
        val dy = offsetY.coerceIn(minDy, maxDy)
        return raw.map { it.copy(x = it.x + dx, y = it.y + dy) }
    }

    fun iconSize(size: Int): Float = when (size) { 1 -> 48f; 2 -> 64f; else -> 36f }
}
