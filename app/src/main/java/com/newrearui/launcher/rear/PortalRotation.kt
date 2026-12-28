package com.newrearui.launcher.rear

import com.newrearui.launcher.rear.GuestShape.Bounds

/**
 * A clockwise quarter turn belongs to the guest surface. It never rotates the rear
 * display or its gesture areas. The status bar is hidden in the guest's own axes.
 * All rear coordinates here are relative to the app's *visible* physical rectangle.
 */
internal class PortalRotation(val width: Int, val height: Int, val hidden: Int, val turns: Int) {
    val sideways = turns == 1 || turns == 3
    val logicalWidth = if (sideways) height else width
    val logicalHeight = (if (sideways) width else height) + hidden
    val displayBounds = Bounds(0, 0, logicalWidth, logicalHeight)
    val visible = Bounds(0, hidden, logicalWidth, logicalHeight)

    // Basis vectors are the columns of the SurfaceControl matrix. Start the
    // virtual status bar outside the visible edge in every orientation.
    val cos = when (turns) { 0 -> 1f; 2 -> -1f; else -> 0f }
    val sin = when (turns) { 1 -> 1f; 3 -> -1f; else -> 0f }
    val originX = when (turns) { 1 -> width + hidden; 2 -> width; 3 -> -hidden; else -> 0 }
    val originY = when (turns) { 1 -> 0; 2 -> height + hidden; 3 -> height; else -> -hidden }

    /** Inverse transform for touch injection. An exact edge is still on the last pixel. */
    fun inputX(x: Float, y: Float): Float = when (turns) {
        1 -> y
        2 -> reverse(width, x)
        3 -> reverse(height, y)
        else -> x
    }

    fun inputY(x: Float, y: Float): Float = hidden + when (turns) {
        1 -> reverse(width, x)
        2 -> reverse(height, y)
        3 -> x
        else -> y
    }

    private fun reverse(size: Int, value: Float) = if (value >= 0f && value < 1f) size - 1f else size - value

    /** Half-open rectangles have exclusive right/bottom edges, unlike touch points. */
    fun source(b: Bounds): Bounds = when (turns) {
        1 -> Bounds(b.top, logicalHeight - b.right, b.bottom, logicalHeight - b.left)
        2 -> Bounds(width - b.right, logicalHeight - b.bottom, width - b.left, logicalHeight - b.top)
        3 -> Bounds(height - b.bottom, b.left + hidden, height - b.top, b.right + hidden)
        else -> Bounds(b.left, b.top + hidden, b.right, b.bottom + hidden)
    }

    /** An app window reported by WindowManager, projected back onto the rear. */
    fun physical(b: Bounds): Bounds = when (turns) {
        1 -> Bounds(logicalHeight - b.bottom, b.left, logicalHeight - b.top, b.right)
        2 -> Bounds(width - b.right, logicalHeight - b.bottom, width - b.left, logicalHeight - b.top)
        3 -> Bounds(b.top - hidden, height - b.right, b.bottom - hidden, height - b.left)
        else -> Bounds(b.left, b.top - hidden, b.right, b.bottom - hidden)
    }
}
