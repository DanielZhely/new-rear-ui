package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreeUpTest {
    private val maxY = 28000
    private fun line(code: Int, value: Int) = "0003 %04x %08x".format(code, value)
    private fun land(t: ThreeUp, slot: Int, x: Int, y: Int, at: Long): Boolean {
        var hit = false
        for (l in listOf(line(0x2f, slot), line(0x39, 100 + slot), line(0x35, x), line(0x36, y))) hit = t.feed(l, at) || hit
        return hit
    }
    private fun move(t: ThreeUp, slot: Int, x: Int, y: Int, at: Long): Boolean {
        var hit = false
        for (l in listOf(line(0x2f, slot), line(0x35, x), line(0x36, y))) hit = t.feed(l, at) || hit
        return hit
    }
    private fun lift(t: ThreeUp, slot: Int, at: Long) { t.feed(line(0x2f, slot), at); t.feed("0003 0039 ffffffff", at) }

    @Test fun `three fingers up is seen, once`() {
        val t = ThreeUp(maxY)
        for (s in 0..2) assertFalse(land(t, s, 3000 + s * 3000, 20000, 10L * s))
        var hits = 0
        for (step in 1..10) for (s in 0..2) if (move(t, s, 3000 + s * 3000, 20000 - step * 400, 50L + step * 10)) hits++
        assertEquals(1, hits)
    }

    @Test fun `three fingers down is not it`() {
        val t = ThreeUp(maxY)
        for (s in 0..2) land(t, s, 3000 + s * 3000, 8000, 10L * s)
        for (step in 1..10) for (s in 0..2) assertFalse(move(t, s, 3000 + s * 3000, 8000 + step * 400, 50L + step * 10))
    }

    @Test fun `two fingers, or four, are not it`() {
        val two = ThreeUp(maxY)
        for (s in 0..1) land(two, s, 3000 + s * 3000, 20000, 0L)
        for (step in 1..10) for (s in 0..1) assertFalse(move(two, s, 3000 + s * 3000, 20000 - step * 400, 50L + step * 10))
        val four = ThreeUp(maxY)
        for (s in 0..3) land(four, s, 3000 + s * 2000, 20000, 0L)
        for (step in 1..10) for (s in 0..3) assertFalse(move(four, s, 3000 + s * 2000, 20000 - step * 400, 50L + step * 10))
    }

    @Test fun `a slow drift, or a sideways swipe, is not it`() {
        val slow = ThreeUp(maxY)
        for (s in 0..2) land(slow, s, 3000 + s * 3000, 20000, 0L)
        for (step in 1..10) for (s in 0..2) assertFalse(move(slow, s, 3000 + s * 3000, 20000 - step * 400, 1000L + step * 200))
        val side = ThreeUp(maxY)
        for (s in 0..2) land(side, s, 3000 + s * 3000, 20000, 0L)
        for (step in 1..10) for (s in 0..2) assertFalse(move(side, s, 3000 + s * 3000 + step * 900, 20000 - step * 400, 50L + step * 10))
    }

    @Test fun `the hand lifted, it is seen again`() {
        val t = ThreeUp(maxY)
        repeat(2) { round ->
            val base = round * 2000L
            for (s in 0..2) land(t, s, 3000 + s * 3000, 20000, base)
            var hit = false
            for (step in 1..10) for (s in 0..2) hit = move(t, s, 3000 + s * 3000, 20000 - step * 400, base + 50 + step * 10) || hit
            assertTrue(hit)
            for (s in 0..2) lift(t, s, base + 400)
        }
    }

    @Test fun `the front touchscreen is the tall one`() {
        val dump = """
            add device 1: /dev/input/event5
              name:     "rear_touch"
                ABS_MT_POSITION_X     : value 0, min 0, max 9040, fuzz 0, flat 0, resolution 0
                ABS_MT_POSITION_Y     : value 0, min 0, max 5720, fuzz 0, flat 0, resolution 0
            add device 2: /dev/input/event4
              name:     "front_touch"
                ABS_MT_POSITION_X     : value 0, min 0, max 12200, fuzz 0, flat 0, resolution 0
                ABS_MT_POSITION_Y     : value 0, min 0, max 26560, fuzz 0, flat 0, resolution 0
        """.trimIndent()
        assertEquals("/dev/input/event4" to 26560, ThreeUp.frontDevice(dump))
        assertNull(ThreeUp.frontDevice("add device 1: /dev/input/event0\n  name: \"keys\""))
    }
}
