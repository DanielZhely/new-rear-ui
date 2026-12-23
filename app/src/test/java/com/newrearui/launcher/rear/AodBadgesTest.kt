package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AodBadgesTest {

    @Test fun `an app with several notifications is one icon, with how many`() {
        // Newest first: two from chat, one from mail between them.
        val b = AodBadges.of(listOf("chat", "mail", "chat"))
        assertEquals(listOf(AodBadges.Badge("chat", 2), AodBadges.Badge("mail", 1)), b)
    }

    @Test fun `the most recent app is first, and one heard from again comes back to the top`() {
        assertEquals(listOf("c", "b", "a"), AodBadges.of(listOf("c", "b", "a")).map { it.pkg })
        assertEquals(listOf("a", "c", "b"), AodBadges.of(listOf("a", "c", "b", "a")).map { it.pkg })
    }

    @Test fun `no more than five apps, the ones heard from most recently`() {
        val pkgs = listOf("g", "f", "e", "d", "c", "b", "a")
        val b = AodBadges.of(pkgs)
        assertEquals(AodBadges.MAX, b.size)
        assertEquals(listOf("g", "f", "e", "d", "c"), b.map { it.pkg })
        // An old app heard from again comes back in, at the top, with all it has.
        val again = AodBadges.of(listOf("a") + pkgs)
        assertEquals("a", again.first().pkg)
        assertEquals(2, again.first().count)
    }

    @Test fun `the run is centred on its middle, however many`() {
        assertEquals(0f, AodBadges.place(0, 1), 0f)
        assertEquals(-0.5f, AodBadges.place(0, 2), 0f); assertEquals(0.5f, AodBadges.place(1, 2), 0f)
        assertEquals(0f, AodBadges.place(1, 3), 0f)
        assertEquals(-2f, AodBadges.place(0, 5), 0f); assertEquals(2f, AodBadges.place(4, 5), 0f)
        // One icon stands on the middle of the run.
        assertEquals(AodBadges.MIDDLE, AodBadges.slot(AodBadges.place(0, 1), 150f, 420f).turn, 0f)
    }

    @Test fun `nothing waiting, no icons`() {
        assertTrue(AodBadges.of(emptyList()).isEmpty())
    }

    @Test fun `the pill says nothing for one, the number to ninety-nine, then 99+`() {
        assertNull(AodBadges.label(1))
        assertEquals("2", AodBadges.label(2))
        assertEquals("99", AodBadges.label(99))
        assertEquals("99+", AodBadges.label(100))
    }

    @Test fun `the icons stand round the camera to its right, each turned as the rim is there`() {
        val cx = 150f; val cy = 420f
        val slots = (0 until AodBadges.MAX).map { AodBadges.slot(AodBadges.place(it, AodBadges.MAX), cx, cy) }
        slots.forEach {
            assertTrue(it.x > cx)
            val d = Math.hypot((it.x - cx).toDouble(), (it.y - cy).toDouble())
            assertEquals(AodBadges.RADIUS.toDouble(), d, 0.01)
            assertTrue(it.y - AodBadges.ICON / 2f > 0f && it.y + AodBadges.ICON / 2f < 572f)
        }
        // Down the rim, one after another, and no two on top of each other.
        slots.zipWithNext().forEach { (a, b) ->
            assertTrue(b.y > a.y)
            assertTrue(b.turn > a.turn)
            assertTrue(Math.hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) > AodBadges.ICON * 1.2)
        }
    }

    @Test fun `an icon comes out of the camera's middle, a little past its place, and settles there whole`() {
        val start = AodBadges.spawn(0)
        assertEquals(0f, start.out, 1e-3f)
        assertTrue(start.scale < 0.5f); assertEquals(0f, start.alpha, 0f)
        // At the start it stands on the camera's middle, wherever its place is.
        val s = AodBadges.slot(1.5f, 150f, 420f, start.out)
        assertEquals(150f, s.x, 0.5f); assertEquals(420f, s.y, 0.5f)
        assertTrue((0..AodBadges.SPAWN_MS step 10).any { AodBadges.spawn(it).out > 1.02f })
        val end = AodBadges.spawn(AodBadges.SPAWN_MS)
        assertEquals(1f, end.out, 1e-3f); assertEquals(1f, end.scale, 1e-3f); assertEquals(1f, end.alpha, 0f)
    }

    @Test fun `an icon pushed out goes back into the camera, shrinking and fading`() {
        val start = AodBadges.leave(0)
        assertEquals(1f, start.out, 0f); assertEquals(1f, start.alpha, 0f)
        val end = AodBadges.leave(AodBadges.LEAVE_MS)
        assertEquals(0f, end.out, 1e-3f); assertEquals(0f, end.alpha, 0f); assertTrue(end.scale < 0.5f)
    }

    @Test fun `an icon's colour is its vivid part, brought up to a light, and white when it has none`() {
        val red = 0xFFCC2020.toInt(); val white = 0xFFFFFFFF.toInt(); val clear = 0x00000000
        val px = IntArray(100) { if (it < 30) red else if (it < 80) white else clear }
        val c = AodBadges.accent(px)
        assertEquals(255, c shr 16 and 0xFF)
        assertTrue((c shr 8 and 0xFF) < 60 && (c and 0xFF) < 60)
        assertEquals(white, AodBadges.accent(IntArray(100) { 0xFF808080.toInt() }))
    }

    @Test fun `the glow swells in gently, breathes, and dies away slowly, with no blink`() {
        assertEquals(0f, NoticeGlow.strength(0), 0f)
        assertEquals(0f, NoticeGlow.strength(NoticeGlow.MS), 0f)
        assertEquals(0f, NoticeGlow.strength(NoticeGlow.MS + 500), 0f)
        val v = (0..NoticeGlow.MS step 20).map { NoticeGlow.strength(it) }
        assertTrue(v.all { it in 0f..1f })
        assertTrue(v.max() > 0.85f)
        // Gently: no step between two frames more than a twelfth of the whole.
        assertTrue(v.zipWithNext().all { (a, b) -> kotlin.math.abs(b - a) < 0.085f })
        // In over the first half second, then never back to dark until it ends.
        assertTrue(NoticeGlow.strength(150) < 0.2f)
        assertTrue((600L..1600L step 50).all { NoticeGlow.strength(it) > 0.35f })
        // Out slowly: the last third only fades.
        val tail = (1700L..NoticeGlow.MS step 50).map { NoticeGlow.strength(it) }
        assertTrue(tail.zipWithNext().all { (a, b) -> b <= a + 1e-4f })
    }

    @Test fun `another notification landing in a glow carries it on, and does not start it over`() {
        // The second lands 1.2 s into the first's glow.
        val before = NoticeGlow.strength(1200, 1200)
        val after = NoticeGlow.strength(1220, 20)
        assertTrue(after >= before)
        assertTrue(after > 0.6f)
        // It never drops on the way: lit all through, from the second's landing until its own hold is up.
        assertTrue((0L..800L step 20).all { NoticeGlow.strength(1200 + it, it) > 0.6f })
        // And it lasts as long after the latest as after a first, then is gone.
        assertTrue(NoticeGlow.strength(1200 + 1500, 1500) > 0.2f)
        assertEquals(0f, NoticeGlow.strength(1200 + NoticeGlow.MS, NoticeGlow.MS), 0f)
    }
}
