package com.newrearui.launcher.rear

import com.newrearui.launcher.rear.ControlCenterFinger.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SideSlideCancelTest {

    private fun shade() = NoticeShade(296f).apply {
        items(listOf(NoticeShade.Item("k1", "p", "App", "Title", "Text")))
    }

    @Test fun `a settle during the notices side slide takes over instead of reopening`() {
        val s = shade()
        s.slideIn(dir = 1f, now = 1_000L)
        val effects = s.close(1_100L)
        assertTrue(effects.single() is NoticeShade.Effect.ShutAt)
        assertEquals(0f, s.progress(2_500L), 0.001f)
        assertFalse(s.isSideAnimating(1_400L))
    }

    @Test fun `a finger landing during the notices side slide cancels it`() {
        val s = shade()
        s.slideIn(dir = 1f, now = 1_000L)
        s.fingerDown(500f, 500f, 1_050L)
        assertFalse(s.isSideAnimating(1_050L))
        assertEquals(0f, s.sideOffsetX(1_050L), 0.001f)
    }

    @Test fun `closing the control centre during its side slide is not overridden`() {
        val m = ControlCenterModel()
        m.slideIn(dir = 1f, atMs = 1_000L)
        m.finger(Action.Back, 1_100L)
        assertEquals(0f, m.progress(2_500L), 0.001f)
        assertFalse(m.isSideAnimating(1_400L))
    }

    @Test fun `a finger landing during the control centre side slide cancels it`() {
        val m = ControlCenterModel()
        m.slideIn(dir = 1f, atMs = 1_000L)
        m.finger(Action.Down(ControlCenterLayout.NONE), 1_050L)
        assertFalse(m.isSideAnimating(1_050L))
        assertEquals(0f, m.sideOffsetX(1_050L), 0.001f)
    }
}
