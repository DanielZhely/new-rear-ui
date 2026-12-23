package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The snapping scroller, driven through the gestures it exists to get right.
 *
 * All of its failure modes are sequences — a flick that should carry, a drag that should
 * fall back, a grab mid-animation — and none of them can be seen in a single frame on the
 * back of a phone. This is the whole reason it is a class with an injected clock rather
 * than state smeared through the view.
 */
class PanelPagerTest {

    private val span = 572f

    private fun pager(pages: Int = 2) = PanelPager(span, 300f).apply { this.pages = pages }

    @Test fun `vertical settle slows down without a final kick`() {
        val p = pager()
        p.goTo(1, 0L)
        val distances = (200L..300L step 5).map { p.advance(it) }.zipWithNext { a, b -> b - a }
        assertTrue(distances.all { it >= 0f })
        assertTrue(distances.zipWithNext().all { (a, b) -> b <= a + 0.001f })
        assertTrue(distances.last() < 0.01f)
    }

    @Test fun `drag distances straddling a quarter page have similar settles`() {
        fun remaining(travel: Float): Float {
            val p = pager()
            p.onDown(500f, 0L)
            p.onMove(500f - travel, 1000L)
            p.onUp(1200L)
            return p.advance(1270L)
        }
        assertEquals(remaining(142f), remaining(144f), 3f)
    }

    @Test fun `cancelling a fast drag returns to the original page`() {
        val p = pager()
        p.onDown(500f, 0L)
        p.onMove(60f, 50L)
        p.cancel(51L)
        assertFalse(p.dragging)
        assertEquals(0f, p.advance(500L), 0f)
    }

    @Test fun `removing a pending destination never scrolls beyond the new end`() {
        val p = pager(3)
        p.goTo(2, 0L)
        p.advance(20L)
        p.pages = 2
        for (now in 20L..400L) assertTrue(p.advance(now) in 0f..span)
        assertTrue(p.restingAt(1))
    }

    @Test fun `inserting media during a drag preserves the position under the finger`() {
        val p = pager()
        p.onDown(500f, 0L)
        p.onMove(300f, 70L)
        p.pages = 3
        p.shiftPages(1)
        assertEquals(span + 200f, p.offset, 0.01f)
        p.onMove(280f, 80L)
        assertEquals(span + 220f, p.offset, 0.01f)
        p.shiftPages(-1)
        p.pages = 2
        p.onUp(81L)
        assertEquals(span, p.advance(500L), 0.01f)
    }

    @Test fun `queued touch events keep their original flick speed`() {
        val p = pager()
        p.onDown(500f, 200L, eventMs = 0L)
        p.onMove(440f, 40L)
        p.onUp(260L, eventMs = 41L)
        assertEquals(span, p.advance(800L), 0.01f)
    }

    @Test fun `one page cannot capture a drag and forcing a landing clears a drag`() {
        val p = pager(1)
        p.onDown(500f, 0L)
        assertFalse(p.onMove(200f, 50L))
        p.pages = 2
        p.onDown(500f, 60L)
        assertTrue(p.onMove(200f, 90L))
        p.jumpTo(1)
        assertTrue(p.restingAt(1))
    }

    @Test fun `tapping a moving page resumes its settle after release`() {
        val p = pager()
        p.goTo(1, 0L)
        p.onDown(300f, 30L)
        val held = p.offset
        assertTrue(held > 0f && held < span)
        p.onUp(80L)
        assertEquals(held, p.advance(80L), 0.01f)
        assertEquals(span, p.advance(1000L), 0.01f)
    }

    @Test fun `carousel respects reversal and exact landings during interrupted swipes`() {
        assertEquals(0, carouselDestination(0.7f, 0.55f, 1f, 3, 0.22f))
        assertEquals(1, carouselDestination(0.4f, 1f, -1f, 3, 0.5f))
        assertEquals(1, carouselDestination(0f, 0.25f, 0f, 3, 0.22f))
        assertEquals(0, carouselDestination(0f, -0.1f, 1f, 3, 0.5f))
    }

    @Test fun `carousel slows continuously through its last frames in both directions`() {
        for (start in listOf(0f, 2f)) {
            for (speed in listOf(0f, 0.002f, 0.05f)) {
                val velocity = (1f - start) * speed
                val samples = (0L..300L step 5).map { carouselPosition(start, 1f, velocity, it, 300L) }
                assertEquals(start, samples.first(), 0f)
                assertEquals(1f, samples.last(), 0f)
                val steps = samples.zipWithNext { a, b -> (b - a) * (1f - start) }
                assertTrue(steps.all { it >= 0f })
                assertTrue(steps.takeLast(20).zipWithNext().all { (a, b) -> b <= a + 0.000001f })
                assertTrue(steps.last() * 928f < 0.01f)
            }
        }
        assertEquals(1f, carouselPosition(1f, 1f, 0.01f, 50L, 300L), 0f)
    }

    /** A long drag upward lands on the next page. */
    @Test fun `dragging most of a page commits to it`() {
        val p = pager()
        p.onDown(500f, 0L)
        p.onMove(100f, 100L)
        p.onUp(100L)
        assertEquals(span, p.advance(10_000L), 0.01f)
        assertEquals(1, p.page)
    }

    /** A small drag falls back. */
    @Test fun `a short slow drag falls back`() {
        val p = pager()
        p.onDown(500f, 0L)
        // 40 units over a second: past the slop, nowhere near the commit threshold, and
        // far too slow to read as a flick.
        p.onMove(460f, 1_000L)
        p.onUp(1_000L)
        assertEquals(0f, p.advance(10_000L), 0.01f)
        assertEquals(0, p.page)
    }

    /**
     * The one that makes this usable. A panel 572 tall being held in one hand does not
     * get long deliberate drags, so a quick flick has to count on its own.
     */
    @Test fun `a short fast flick carries to the next page`() {
        val p = pager()
        p.onDown(500f, 0L)
        p.onMove(440f, 20L)
        p.onMove(380f, 40L)
        p.onMove(320f, 60L)
        p.onUp(60L)
        assertEquals("a flick did not carry", span, p.advance(10_000L), 0.01f)
    }

    @Test fun `a flick the other way comes back`() {
        val p = pager()
        p.goTo(1, 0L)
        p.advance(10_000L)
        p.onDown(100f, 10_000L)
        p.onMove(160f, 10_020L)
        p.onMove(220f, 10_040L)
        p.onMove(280f, 10_060L)
        p.onUp(10_060L)
        assertEquals(0f, p.advance(20_000L), 0.01f)
    }

    @Test fun `a tap is not a drag`() {
        val p = pager()
        p.onDown(300f, 0L)
        assertFalse("a 4-unit wobble counted as a drag", p.onMove(304f, 16L))
        assertFalse(p.dragging)
        p.onUp(16L)
        assertEquals(0f, p.advance(10_000L), 0.01f)
    }

    @Test fun `the scroll cannot run past either end`() {
        val p = pager()
        p.onDown(500f, 0L)
        p.onMove(-4_000f, 100L)
        assertEquals("scrolled past the last page", span, p.offset, 0.01f)
        p.onMove(4_000f, 200L)
        assertEquals("scrolled above the first page", 0f, p.offset, 0.01f)
    }

    /** Grabbing it mid-snap continues from where it had got to, rather than jumping. */
    @Test fun `a touch during the settle adopts the current position`() {
        val p = pager()
        p.onDown(500f, 0L)
        p.onMove(100f, 100L)
        p.onUp(100L)
        // Sampled inside the settle window. The duration shrinks with the distance left
        // — 172 units of a 572 page settles in the 90ms floor, not the full 300 — so
        // anything past 190 would already have arrived.
        val midway = p.advance(140L)
        assertTrue("nothing had moved yet", midway > 0f && midway < span)

        p.onDown(300f, 140L)
        assertEquals("the position jumped on touch", midway, p.offset, 0.01f)
        // And it stays: a finger down cancels the settle rather than letting it run on
        // underneath, which would drag the page out from under the person holding it.
        assertEquals("the settle carried on under the finger",
            midway, p.advance(10_000L), 0.01f)
    }

    /**
     * The media page disappears when the music stops, and it can do that while you are
     * looking at it. Without this the panel would be scrolled to a page that no longer
     * exists, showing nothing at all.
     */
    @Test fun `losing a page pulls the scroll back into range`() {
        val p = pager()
        p.goTo(1, 0L)
        p.advance(10_000L)
        assertEquals(span, p.offset, 0.01f)
        p.pages = 1
        assertEquals("left stranded past the end", 0f, p.offset, 0.01f)
        assertEquals(0f, p.advance(20_000L), 0.01f)
    }

    @Test fun `one page means paging is off`() {
        val p = pager(pages = 1)
        assertFalse(p.enabled())
        p.onDown(500f, 0L)
        p.onMove(100f, 100L)
        assertEquals("scrolled with nowhere to go", 0f, p.offset, 0.01f)
    }

    @Test fun `the settle is shorter for a shorter distance`() {
        val near = pager()
        near.onDown(500f, 0L)
        near.onMove(480f, 50L)   // barely moved, but past the slop
        near.onUp(50L)
        // A release this close to where it started must land within the minimum, not
        // take the full page duration to travel twenty units.
        assertEquals(0f, near.advance(200L), 0.01f)
    }

    /**
     * Let go mid-swipe, the page carries on at the finger's speed — it does not stop and
     * start again. A finger moving at 1 unit a millisecond, released 300 units short: the
     * first 16 ms of the settle cover about 16 units, not the near-nothing an ease-in gives.
     */
    @Test fun `a release carries on at the finger's speed`() {
        val p = pager()
        p.onDown(500f, 0L)
        var y = 500f
        var t = 0L
        while (y > 230f) { y -= 16f; t += 16L; p.onMove(y, t) }
        p.onUp(t)
        val start = p.advance(t)
        val step = p.advance(t + 16L) - start
        assertTrue("moved $step in the first frame", step > 10f)
        assertEquals(span, p.advance(t + 10_000L), 0.01f)
    }

    /** A finger that stopped before lifting carries nothing on. */
    @Test fun `a finger that stopped before lifting does not fling`() {
        val p = pager()
        p.onDown(500f, 0L)
        p.onMove(420f, 16L)
        p.onMove(400f, 32L)
        p.onUp(400L)
        assertEquals(0f, p.advance(10_000L), 0.01f)
    }
}
