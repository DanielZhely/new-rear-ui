package com.newrearui.launcher.rear

import com.newrearui.launcher.rear.LiveActivities.Live
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveActivitiesTest {

    private fun live(
        ongoing: Boolean = true, category: String? = null, progress: Boolean = false, timer: Boolean = false,
        media: Boolean = false, own: Boolean = false, promoted: Boolean = false, words: Boolean = true,
    ) = LiveActivities.isLive(ongoing, category, progress, timer, media, own, promoted, words)

    @Test fun `an ongoing notification with a progress, a timer or a live category is a live activity`() {
        assertTrue(live(progress = true))
        assertTrue(live(timer = true))
        assertTrue(live(category = "navigation"))
        assertTrue(live(category = "call"))
        // Ongoing alone is not: "app is running in the background".
        assertFalse(live())
        assertFalse(live(category = "service"))
    }

    @Test fun `one that can be swiped away is not, unless the system promotes it`() {
        assertFalse(live(ongoing = false, progress = true))
        assertTrue(live(ongoing = false, promoted = true))
    }

    @Test fun `never what is playing, our own, or one with nothing to say`() {
        assertFalse(live(progress = true, media = true))
        assertFalse(live(promoted = true, own = true))
        assertFalse(live(category = "navigation", words = false))
    }

    @Test fun `an update takes its card's place, a new one goes first, and no more than the most`() {
        val a = Live("a", "p.a", "A", "one", "")
        val b = Live("b", "p.b", "B", "two", "")
        assertEquals(listOf("b", "a"), LiveActivities.with(listOf(a), b).map { it.key })
        val a2 = a.copy(title = "one again")
        assertEquals(listOf(b, a2), LiveActivities.with(listOf(b, a), a2))
        var all = emptyList<Live>()
        repeat(LiveActivities.MAX + 3) { all = LiveActivities.with(all, Live("k$it", "p", "P", "t", "")) }
        assertEquals(LiveActivities.MAX, all.size)
        assertEquals("k${LiveActivities.MAX + 2}", all.first().key)
    }

    @Test fun `our own is this build and the other one, and no other app`() {
        assertTrue(LiveActivities.ours("com.newrearui.launcher.dev", "com.newrearui.launcher.dev"))
        assertTrue(LiveActivities.ours("com.newrearui.launcher", "com.newrearui.launcher.dev"))
        assertTrue(LiveActivities.ours("com.newrearui.launcher.dev", "com.newrearui.launcher"))
        assertFalse(LiveActivities.ours("com.example.store", "com.newrearui.launcher"))
    }

    @Test fun `a timer counts up from its start, or down to its end, and shows the hour past one`() {
        assertEquals("1:05", LiveActivities.timer(1_000, false, 66_000))
        assertEquals("0:30", LiveActivities.timer(90_000, true, 60_000))
        assertEquals("0:00", LiveActivities.timer(10_000, true, 60_000))
        assertEquals("1:01:01", LiveActivities.timer(0, false, 3_661_000))
    }

    private val w = 904f

    @Test fun `the panel follows a finger moving left, and comes in past half way`() {
        val s = SideSlide(w)
        s.grab(800f, 0)
        assertEquals(0.25f, s.drag(800f - w / 4, 300), 1e-3f)
        s.drag(800f - w * 0.6f, 600)
        s.release(800f - w * 0.6f, 600 + SheetMotion.STILL_MS + 50)
        assertTrue(s.heading)
        assertEquals(1f, s.at(100_000), 1e-3f)
        assertFalse(s.settling)
    }

    @Test fun `short of half way it goes back, unless it was flicked`() {
        val s = SideSlide(w)
        s.grab(800f, 0)
        s.drag(800f - w * 0.3f, 600)
        s.release(800f - w * 0.3f, 600 + SheetMotion.STILL_MS + 50)
        assertFalse(s.heading)
        assertEquals(0f, s.at(100_000), 1e-3f)
        val f = SideSlide(w)
        f.grab(800f, 0); f.drag(780f, 10); f.drag(740f, 20)
        f.release(740f, 25)
        assertTrue(f.heading)
    }

    @Test fun `in, a finger moving right takes it out again`() {
        val s = SideSlide(w)
        s.show(true, 0); s.at(100_000)
        s.grab(200f, 100_000)
        assertEquals(0.5f, s.drag(200f + w / 2, 100_300), 1e-3f)
        s.drag(200f + w * 0.7f, 100_600)
        s.release(200f + w * 0.7f, 100_600 + SheetMotion.STILL_MS + 50)
        assertFalse(s.heading)
    }

    @Test fun `buttons are the named actions with nothing to type, three at most`() {
        assertEquals(listOf(0, 2, 3), LiveActivities.buttons(listOf("Stop", "Reply", "Snooze", "More", "Extra"), listOf(false, true, false, false, false)))
        assertEquals(emptyList<Int>(), LiveActivities.buttons(listOf("", " "), listOf(false, false)))
    }

    @Test fun `one button slides across, two from the middle, three are buttons`() {
        assertEquals(-1 to 0, LiveActivities.slide(listOf("Turn off"), alarm = false))
        assertEquals(0 to 1, LiveActivities.slide(listOf("Decline", "Answer"), alarm = false))
        assertEquals(null, LiveActivities.slide(listOf("a", "b", "c"), alarm = false))
        assertEquals(null, LiveActivities.slide(emptyList(), alarm = true))
    }

    @Test fun `an alarm's slider has snooze at the left and stop at the right`() {
        assertEquals(1 to 0, LiveActivities.slide(listOf("Stop", "Snooze"), alarm = true))
        assertEquals(0 to 1, LiveActivities.slide(listOf("Snooze", "Dismiss"), alarm = true))
        assertEquals(1 to 0, LiveActivities.slide(listOf("Oprește", "Amână"), alarm = true))
        assertEquals(1 to 0, LiveActivities.slide(listOf("Xx", "Yy"), alarm = true))
    }

    @Test fun `a knob let go counts only at an end`() {
        assertEquals(1, LiveActivities.slideEnd(0.9f, oneWay = false))
        assertEquals(-1, LiveActivities.slideEnd(-0.9f, oneWay = false))
        assertEquals(0, LiveActivities.slideEnd(0.5f, oneWay = false))
        assertEquals(0, LiveActivities.slideEnd(0.5f, oneWay = true))
        assertEquals(1, LiveActivities.slideEnd(0.8f, oneWay = true))
        assertEquals(0, LiveActivities.slideEnd(-1f, oneWay = true))
    }

    @Test fun `a call coming in declines at the left and answers at the right`() {
        val b = LiveActivities.callButtons(listOf("Decline", "Dismiss", "Answer", "Answer"), List(4) { false }, incoming = true, xiaomi = true)!!
        assertEquals(listOf(0, 3, -1), listOf(b.left, b.right, b.side))
        // Dismiss stands over the slider; the second Answer does not.
        assertEquals(listOf(1), b.over)
    }

    @Test fun `a call under way hangs up across the slider, its speaker beside it`() {
        val b = LiveActivities.callButtons(listOf("Hang Up", "Hang up", "Speaker"), List(3) { false }, incoming = false, xiaomi = true)!!
        assertEquals(listOf(-1, 0, 2), listOf(b.left, b.right, b.side))
        val plain = LiveActivities.callButtons(listOf("Hang up"), listOf(false), incoming = false, xiaomi = false)!!
        assertEquals(listOf(-1, 0, -1), listOf(plain.left, plain.right, plain.side))
        // Xiaomi's two hang-ups and nothing else: neither is a speaker.
        val two = LiveActivities.callButtons(listOf("Hang Up", "Hang up"), List(2) { false }, incoming = false, xiaomi = true)!!
        assertEquals(-1, two.side)
    }
}
