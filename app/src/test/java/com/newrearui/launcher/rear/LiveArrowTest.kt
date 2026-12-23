package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveArrowTest {
    private fun square(n: Int, from: Int, to: Int) =
        FloatArray(n * n) { val x = it % n; val y = it / n; if (x in from until to && y in from until to) 1f else 0f }

    @Test fun `the same arrow sent again is the same shape, another is not`() {
        assertEquals(LiveArrow.shape(square(16, 4, 12)), LiveArrow.shape(square(16, 4, 12)))
        assertNotEquals(LiveArrow.shape(square(16, 4, 12)), LiveArrow.shape(square(16, 2, 12)))
    }

    @Test fun `between two forms it starts as the one and ends as the other`() {
        val a = SdfText.signed(square(16, 4, 12), 16, 16)
        val b = SdfText.signed(square(16, 2, 14), 16, 16)
        assertTrue(LiveArrow.between(a, b, 0f).contentEquals(a))
        assertTrue(LiveArrow.between(a, b, 1f).contentEquals(b))
    }

    @Test fun `half way the form is between the two in size`() {
        val n = 32
        val small = SdfText.signed(square(n, 12, 20), n, n)
        val big = SdfText.signed(square(n, 4, 28), n, n)
        fun covered(sd: FloatArray) = SdfText.packSigned(sd, n, n).count { (it ushr 24) > 127 }
        val mid = covered(LiveArrow.between(small, big, 0.5f))
        assertTrue(mid > covered(small) && mid < covered(big))
    }

    @Test fun `a signed field packed covers what the form covered`() {
        val n = 32
        val cov = square(n, 8, 24)
        val packed = SdfText.packSigned(SdfText.signed(cov, n, n), n, n)
        assertTrue((packed[16 * n + 16] ushr 24) > 200)
        assertTrue((packed[2 * n + 2] ushr 24) < 50)
    }

    private fun area(loop: FloatArray): Float {
        var a = 0f
        val n = loop.size / 2
        for (i in 0 until n) { val j = (i + 1) % n; a += loop[2 * i] * loop[2 * j + 1] - loop[2 * j] * loop[2 * i + 1] }
        return Math.abs(a) / 2f
    }

    @Test fun `a square is outlined by one closed line of its own size`() {
        val loops = LiveArrow.outline(square(16, 4, 12), 16, 16)
        assertEquals(1, loops.size)
        // Eight pixels a side, the line half way between the last inside and the first outside.
        assertEquals(64f, area(loops[0]), 4f)
        assertTrue(loops[0].all { it in 3f..12f })
    }

    @Test fun `a ring is outlined by two lines, and a form at the picture's edge still closes`() {
        val n = 16
        val ring = FloatArray(n * n) { val x = it % n; val y = it / n; if (x in 2..13 && y in 2..13 && !(x in 6..9 && y in 6..9)) 1f else 0f }
        assertEquals(2, LiveArrow.outline(ring, n, n).size)
        val full = FloatArray(n * n) { 1f }
        val loops = LiveArrow.outline(full, n, n)
        assertEquals(1, loops.size)
        assertEquals((n * n).toFloat(), area(loops[0]), n * 2f)
    }

    @Test fun `a soft edge puts the line between the pixels`() {
        // A column a quarter covered beside full ones: the line stands a quarter of the way into it.
        val n = 8
        val cov = FloatArray(n * n) { val x = it % n; if (x >= 4) 1f else if (x == 3) 0.25f else 0f }
        val xs = LiveArrow.outline(cov, n, n)[0].filterIndexed { i, _ -> i % 2 == 0 }
        assertEquals(3f + 1f / 3f, xs.min(), 0.01f)
    }

    @Test fun `the steps run from none to all, and stay there`() {
        assertEquals(0, LiveArrow.step(0f))
        assertEquals(LiveArrow.STEPS, LiveArrow.step(LiveArrow.MORPH_MS))
        assertEquals(LiveArrow.STEPS, LiveArrow.step(LiveArrow.MORPH_MS * 3))
        assertEquals(LiveArrow.STEPS / 2, LiveArrow.step(LiveArrow.MORPH_MS / 2))
    }
}
