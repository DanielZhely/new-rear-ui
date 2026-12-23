package com.newrearui.launcher.rear

import org.junit.Assert.assertTrue
import org.junit.Test

class LiveGroundTest {

    private val w = 904f; private val h = 572f

    private fun lights(color: Int, seconds: Float = 3f) = buildList {
        var y = 20f
        while (y < h) { var x = 320f; while (x < w) { add(LiveGround.lightAt(x, y, w, h, color, seconds, 1.7f)); x += 40f }; y += 40f }
    }

    @Test fun `a black app's ground is black everywhere, and nothing is ever lighter than the colour's own tones allow`() {
        assertTrue(lights(0xFF000000.toInt()).all { it < 0.13f })
        assertTrue(lights(0xFFFFFFFF.toInt()).all { it in 0f..0.67f })
        assertTrue(lights(0xFF2060FF.toInt()).all { it in 0f..0.5f })
    }

    @Test fun `the ground is lighter in some places than in others, and it moves`() {
        val white = lights(0xFFFFFFFF.toInt())
        assertTrue(white.max() - white.min() > 0.3f)
        val later = lights(0xFFFFFFFF.toInt(), seconds = 40f)
        assertTrue(white.zip(later).any { (a, b) -> kotlin.math.abs(a - b) > 0.02f })
    }

    @Test fun `it changes smoothly from one place to the next`() {
        var x = 320f
        var last = LiveGround.lightAt(x, 200f, w, h, 0xFFFFFFFF.toInt(), 3f, 1.7f)
        while (x < w) {
            x += 4f
            val l = LiveGround.lightAt(x, 200f, w, h, 0xFFFFFFFF.toInt(), 3f, 1.7f)
            assertTrue(kotlin.math.abs(l - last) < 0.05f)
            last = l
        }
    }

    @Test fun `stock wallpaper light mode blends between its dark and light looks`() {
        val color = 0xFF5688CC.toInt()
        val dark = LiveGround.lightAt(420f, 240f, w, h, color, 3f, 1.7f, false)
        val light = LiveGround.lightAt(420f, 240f, w, h, color, 3f, 1.7f, true)
        val halfway = LiveGround.lightAt(420f, 240f, w, h, color, 3f, 1.7f, 0.5f)
        assertTrue(kotlin.math.abs(halfway - (dark + light) / 2f) < 0.001f)
    }
}
