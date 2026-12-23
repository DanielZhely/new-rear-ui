package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeShadeTest {
    private val left = 296f
    private fun item(n: Int) = NoticeShade.Item("k$n", "p", "App", "Title $n", "Text")
    private fun open(count: Int): NoticeShade = NoticeShade(left).apply {
        items((1..count).map(::item))
        beginPull(10f, 30f, 0)
        endPull(400f, 100)
    }

    @Test fun `the pull is the top edge's left half, the control centre keeps the right`() {
        val mid = left + (904f - left) / 2f
        assertTrue(NoticeShade.startsPull(mid - 80f, 20f, left))
        assertTrue(NoticeShade.startsPull(mid - 80f, 80f, left))
        assertTrue(NoticeShade.startsPull(320f, 20f, left))
        assertFalse(NoticeShade.startsPull(mid + 1f, 20f, left))
        assertFalse(NoticeShade.startsPull(mid - 80f, 110f, left))
        assertTrue(ControlCenter.startsPull(mid + 80f, 20f, left))
        assertFalse(ControlCenter.startsPull(mid - 1f, 20f, left))
    }

    @Test fun `past halfway it opens, short of it it springs back`() {
        assertEquals(1f, open(1).progress(1000), 0.001f)
        val short = NoticeShade(left).apply { beginPull(10f, 30f, 0); movePull(60f, 200) }
        val effects = short.endPull(60f, 1000)
        assertEquals(0f, short.progress(2000), 0.001f)
        assertTrue(effects.single() is NoticeShade.Effect.ShutAt)
    }

    @Test fun `a row swiped far enough is dismissed and then gone`() {
        val s = open(2)
        val y = NoticeShade.TOP + 10f
        s.fingerDown(500f, y, 1000)
        s.fingerMove(700f, y, 1050)
        assertEquals(listOf<NoticeShade.Effect>(NoticeShade.Effect.Dismissed("k1")), s.fingerUp(700f, y, 1060))
        assertEquals(1, s.count)
        assertEquals(listOf("k2"), s.rows(2000).map { it.item.key })
    }

    @Test fun `a short swipe comes back`() {
        val s = open(1)
        val y = NoticeShade.TOP + 10f
        s.fingerDown(500f, y, 1000)
        s.fingerMove(560f, y, 1050)
        assertTrue(s.fingerUp(560f, y, 1060).isEmpty())
        assertEquals(0f, s.rows(2000).single().dx, 0.001f)
    }

    @Test fun `a tap beside the rows shuts it, a tap on one says which and does not`() {
        val s = open(1)
        s.fingerDown(500f, NoticeShade.TOP + 10f, 1000)
        assertTrue(s.fingerUp(500f, NoticeShade.TOP + 10f, 1010).single() is NoticeShade.Effect.Tapped)
        s.fingerDown(500f, 500f, 1100)
        assertTrue(s.fingerUp(500f, 500f, 1110).single() is NoticeShade.Effect.ShutAt)
    }

    @Test fun `a long list scrolls before a drag up shuts it`() {
        val s = open(12)
        s.fingerDown(500f, 500f, 1000)
        s.fingerMove(500f, 300f, 1100)
        assertEquals(1f, s.progress(1100), 0.001f)
        assertTrue(s.rows(1100).first().top < NoticeShade.TOP)
        s.fingerUp(500f, 300f, 1200)
        assertEquals(1f, s.progress(2000), 0.001f)
    }

    @Test fun `a short list shuts on a drag up`() {
        val s = open(1)
        s.fingerDown(500f, 500f, 1000)
        s.fingerMove(500f, 300f, 1100)
        assertTrue(s.progress(1100) < 1f)
        assertTrue(s.fingerUp(500f, 300f, 1200).single() is NoticeShade.Effect.ShutAt)
    }

    @Test fun `an update leaves a row on its way out where it was`() {
        val s = open(3)
        val y = NoticeShade.TOP + 10f
        s.fingerDown(500f, y, 1000); s.fingerMove(700f, y, 1050); s.fingerUp(700f, y, 1060)
        s.items(listOf(item(2), item(3)))
        assertEquals(listOf("k1", "k2", "k3"), s.rows(1070).map { it.item.key })
    }

    @Test fun `a finger landing as it settles shut is not its own, so nothing can hold it up`() {
        val s = open(1)
        val effects = s.close(1000)
        assertFalse(s.shown(1050))
        assertTrue(effects.single() is NoticeShade.Effect.ShutAt)
        assertTrue(s.isShut(1000 + NoticeShade.SETTLE_MS))
    }

    @Test fun `open at rest, a finger is its own`() {
        assertTrue(open(1).shown(1000))
    }

    @Test fun `the next row rises as one is swiped away`() {
        val s = open(2)
        val y = NoticeShade.TOP + 10f
        val rest = s.rows(1000)[1].top
        s.fingerDown(500f, y, 1000)
        s.fingerMove(700f, y, 1050)
        assertTrue(s.rows(1050)[1].top < rest)
    }

    @Test fun `a row let go keeps fading from where the swipe had it`() {
        val s = open(1)
        val y = NoticeShade.TOP + 10f
        s.fingerDown(500f, y, 1000)
        s.fingerMove(700f, y, 1050)
        val held = s.rows(1050).single().alpha
        assertTrue(held < 1f)
        s.fingerUp(700f, y, 1050)
        var last = held
        for (t in 1050L..1050L + NoticeShade.FLY_MS step 20) {
            val a = s.rows(t).firstOrNull()?.alpha ?: 0f
            assertTrue("alpha $a at $t over $last", a <= last + 0.001f)
            last = a
        }
    }

    @Test fun `a drag up from the bottom edge shuts a long list without scrolling it`() {
        val s = open(12)
        s.fingerDown(500f, com.newrearui.launcher.Panel.HEIGHT - 10f, 1000)
        s.fingerMove(500f, 300f, 1100)
        assertTrue(s.progress(1100) < 1f)
        assertEquals(NoticeShade.TOP, s.rows(1100).first().top, 0.001f)
        assertTrue(s.fingerUp(500f, 300f, 1200).single() is NoticeShade.Effect.ShutAt)
    }

    @Test fun `the clear button sits at the bottom and clears them all to the right, bottom first, a tenth apart`() {
        val s = open(3)
        val c = s.clear(1000)!!
        // At the bottom, however few rows.
        assertEquals(com.newrearui.launcher.Panel.HEIGHT - NoticeShade.BOTTOM - NoticeShade.CLEAR_D / 2f, c.cy, 0.001f)
        assertEquals(c.cy, open(1).clear(1000)!!.cy, 0.001f)
        s.fingerDown(c.cx, c.cy, 1000)
        val effect = s.fingerUp(c.cx, c.cy, 1010).single() as NoticeShade.Effect.ClearedAll
        assertEquals(listOf("k1", "k2", "k3"), effect.keys)
        assertEquals(0, s.count)
        // The bottom one already sliding right and fading, the top one not yet; none moving up.
        val early = s.rows(1010 + 50)
        assertTrue(early[2].dx > 0f && early[2].alpha < 1f)
        assertEquals(0f, early[0].dx, 0.001f)
        assertEquals(NoticeShade.TOP + 2 * (NoticeShade.ROW_H + NoticeShade.GAP), early[2].top, 0.001f)
        assertEquals(1010 + 2 * NoticeShade.CHAIN_MS + NoticeShade.RISE_MS, effect.doneAtMs)
        assertTrue(s.rows(effect.doneAtMs).isEmpty())
        assertFalse(s.showsEmpty())
    }

    @Test fun `with a long list the clear button stays on screen`() {
        val s = open(12)
        val c = s.clear(1000)!!
        assertTrue(c.cy + c.size / 2f <= com.newrearui.launcher.Panel.HEIGHT)
    }
    @Test fun `drawing a long list keeps only nearby rows with their original material slots`() {
        val s = open(100)
        s.fingerDown(500f, 500f, 1000)
        s.fingerMove(500f, -300f, 1200)
        val all = s.rows(1200)
        val visible = s.rows(1200, visibleOnly = true)
        assertTrue(visible.size < 10)
        assertTrue(visible.first().index > 0)
        for (row in visible) {
            val original = all[row.index]
            assertEquals(original.item, row.item)
            assertEquals(original.top, row.top, 0f)
        }
    }

    @Test fun `notification fling starts at release speed and can be caught without a jump`() {
        val s = open(20)
        s.fingerDown(500f, 450f, 1000)
        s.fingerMove(500f, 350f, 1050)
        s.fingerUp(500f, 350f, 1051)
        val released = s.rows(1051).first().top
        val travelled = released - s.rows(1061).first().top
        // The filtered release velocity is 1.2 units per ms, then gently decelerates.
        assertTrue("first 10 ms travelled $travelled", travelled in 11f..12f)
        val caught = s.rows(1071).first().top
        s.fingerDown(500f, 300f, 1071)
        assertEquals(caught, s.rows(1071).first().top, 0f)
        s.fingerMove(500f, 280f, 1081)
        assertEquals(caught - 20f, s.rows(1081).first().top, 0.001f)
    }

    @Test fun `holding a short pull still before lifting does not reuse an old flick`() {
        val s = NoticeShade(left)
        s.beginPull(10f, 30f, 1000)
        s.movePull(80f, 1010)
        s.endPull(80f, 2000)
        assertEquals(0f, s.progress(3000), 0.001f)
    }

    @Test fun `a swipe whose last movement arrives with the lift still dismisses`() {
        val s = open(1)
        val y = NoticeShade.TOP + 10f
        s.fingerDown(500f, y, 1000)
        assertEquals(listOf(NoticeShade.Effect.Dismissed("k1")), s.fingerUp(720f, y, 1100))
    }

    @Test fun `a removed bottom row cannot leave the remaining list overscrolled`() {
        val s = open(6)
        s.fingerDown(500f, 450f, 1000)
        s.fingerMove(500f, -1000f, 1100)
        s.fingerUp(500f, -1000f, 2000)
        val bottom = s.rows(2000).last()
        val y = bottom.top + 10f
        s.fingerDown(500f, y, 2010)
        s.fingerMove(720f, y, 2050)
        s.fingerUp(720f, y, 2060)
        val beforeEnd = s.rows(2060 + NoticeShade.FLY_MS - 1).first { it.item.key == "k5" }.top
        val afterEnd = s.rows(2400).last().top
        assertEquals(bottom.top, afterEnd, 0.001f)
        assertEquals(beforeEnd, afterEnd, 0.1f)
    }

    @Test fun `a new notification after clearing restores the clear button`() {
        val s = open(1)
        val c = s.clear(1000)!!
        s.fingerDown(c.cx, c.cy, 1000)
        s.fingerUp(c.cx, c.cy, 1010)
        s.rows(2000)
        s.items(listOf(item(2)))
        assertTrue(s.clear(2001) != null)
    }

    @Test fun `reopening a shade stops an earlier list fling`() {
        val s = open(20)
        s.fingerDown(500f, 450f, 1000)
        s.fingerMove(500f, 350f, 1050)
        s.fingerUp(500f, 350f, 1051)
        s.close(1060)
        s.beginPull(10f, 30f, 1070)
        s.endPull(400f, 1170)
        assertEquals(NoticeShade.TOP, s.rows(2000).first().top, 0.001f)
    }

}
