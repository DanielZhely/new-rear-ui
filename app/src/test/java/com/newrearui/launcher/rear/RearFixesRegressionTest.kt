package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RearFixesRegressionTest {

    @Test fun `ClockStack shifts support configurable stackCx while preserving default centering`() {
        val figures = "12:34:56"
        val slot = 50f
        val colon = 20f
        val span = 6 * slot + 2 * colon
        val out = FloatArray(16)
        val customCx = 460f
        ClockStack.shifts(
            figures = figures,
            cx = 600f,
            span = span,
            slot = slot,
            colon = colon,
            secondsScale = 1f,
            baseline = 330f,
            size = 92f,
            top = 64f,
            bottom = 464f,
            v = 1f,
            out = out,
            stackCx = customCx,
        )
        var x = 600f - span / 2f
        val h1x = x + slot / 2f + out[0]
        x += slot
        val h2x = x + slot / 2f + out[2]
        assertEquals(customCx, (h1x + h2x) / 2f, 0.001f)
    }

    @Test fun `ControlCenterFinger zeroes velocity on lift after pause even with 1px final jitter`() {
        val finger = ControlCenterFinger { _, _ -> ControlCenterLayout.NONE }
        finger.feed(RearTouches.Down(600f, 300f, 0L))
        finger.feed(RearTouches.Move(600f, 200f, 10L))
        val up = finger.feed(RearTouches.Up(601f, 201f, 250L))
        val release = up.filterIsInstance<ControlCenterFinger.Action.Release>().single()
        assertEquals(0f, release.velocity, 0.0001f)
    }

    @Test fun `NoticeShade zeroes fling velocity after stationary pause with final micro-move on lift`() {
        val shade = NoticeShade(296f)
        shade.items(
            listOf(
                NoticeShade.Item("k1", "pkg.a", "App1", "Title1", "Body1"),
                NoticeShade.Item("k2", "pkg.b", "App2", "Title2", "Body2"),
                NoticeShade.Item("k3", "pkg.c", "App3", "Title3", "Body3"),
                NoticeShade.Item("k4", "pkg.d", "App4", "Title4", "Body4"),
                NoticeShade.Item("k5", "pkg.e", "App5", "Title5", "Body5"),
            ),
        )
        shade.beginPull(0f, 400f, 10L)
        shade.endPull(400f, 20L)
        shade.fingerDown(500f, 300f, 1_000L)
        shade.fingerMove(500f, 220f, 1_010L)
        shade.fingerUp(501f, 219f, 1_300L)
        // Stationary hold before lift must not trigger high-speed scroll fling.
        assertTrue(!shade.moving(1_350L))
    }

    @Test fun `TouchForward handles zero raw bounds and zero display dims without crashing`() {
        val zeroBounds = TouchForward(-1, -1, 0, 0, 0, 842f, 16f)
        val out = zeroBounds.feed("0003 0039 00000001", 0L) { true } +
            zeroBounds.feed("0003 0035 00000100", 0L) { true } +
            zeroBounds.feed("0003 0036 00000100", 0L) { true } +
            zeroBounds.feed("0000 0000 00000000", 0L) { true }
        assertEquals(1, out.size)
        assertEquals(0f, out.single().xs[0], 0.01f)
        assertEquals(0f, out.single().ys[0], 0.01f)
    }

    @Test fun `SheetPager preserves initial glide speed into last page without chopping velocity at release`() {
        val stride = 500f
        val p = SheetPager(stride).apply { pages = 2 }
        p.grab(600f, 0L)
        p.drag(550f, 10L)
        p.drag(500f, 20L)
        // At x=200 (0.8 pages) with velocity ~ -5 px/ms, unclamped target is far past page 1.
        // Initial glide velocity right after release must carry smoothly to page 1.0 instead of stalling.
        p.release(200f, 30L)
        val atRelease = p.position(30L)
        val after20Ms = p.position(50L)
        assertTrue(after20Ms - atRelease > 0.1f)
        assertTrue(p.at(100L) > 1f)
        assertEquals(1f, p.at(600L), 0.001f)
        assertFalse(p.settling)
    }

    @Test fun `NoticeShade swiping left over right-side icon dismisses card instead of switching shades`() {
        val shade = NoticeShade(296f)
        shade.items(listOf(NoticeShade.Item("k1", "pkg.a", "App", "Title", "Body")))
        shade.beginPull(0f, 400f, 0L)
        shade.endPull(400f, 50L)
        val startX = NoticeShade.RIGHT - 50f
        val y = NoticeShade.TOP + 20f
        shade.fingerDown(startX, y, 100L)
        // Right at slop commit (~18px left), dx should ease in smoothly without a 18px snap jump.
        shade.fingerMove(startX - 18f, y, 120L)
        val earlyDx = shade.rows(120L).single().dx
        assertTrue("expected small initial dx near 0, got $earlyDx", kotlin.math.abs(earlyDx) < 5f)
        // Continuing past dismiss distance dismisses k1 rather than emitting SwitchToControlCenter.
        shade.fingerMove(startX - 190f, y, 160L)
        val effects = shade.fingerUp(startX - 190f, y, 170L)
        assertEquals(listOf(NoticeShade.Effect.Dismissed("k1")), effects)
    }

    @Test fun `FingerSpeed ignores 1ms batched event spikes`() {
        val speed = FingerSpeed()
        speed.start(500f, 0L)
        speed.move(508f, 1L)
        // 8 px over 1ms buffered batch is clamped to >=4ms effective window (<= 2.0 px/ms * 0.6 = 1.2), not 8.0*0.6=4.8.
        assertTrue(speed.at(1L) <= 1.3f)
    }

    @Test fun `NoticeShade fling follows smooth exponential coasting matching App Drawer GLIDE_MS`() {
        val shade = NoticeShade(296f)
        shade.items((1..20).map { NoticeShade.Item("k$it", "pkg.$it", "App", "Title $it", "Body") })
        shade.beginPull(0f, 400f, 0L)
        shade.endPull(400f, 20L)
        shade.fingerDown(500f, 450f, 100L)
        shade.fingerMove(500f, 350f, 150L)
        shade.fingerUp(500f, 350f, 151L)
        val p0 = shade.rows(151L).first().top
        val p1 = shade.rows(251L).first().top
        val p2 = shade.rows(451L).first().top
        // Continues scrolling smoothly and strictly decelerates over time.
        assertTrue(p1 < p0 && p2 < p1)
        assertTrue((p1 - p2) < (p0 - p1) * 2f)
        // Settles completely without abruptly moving after long idle.
        val settled = shade.rows(5000L).first().top
        assertEquals(settled, shade.rows(10000L).first().top, 0f)
        assertFalse(shade.moving(5000L))
    }

    @Test fun `SideSlide release incorporates final lift displacement without ignoring pause`() {
        val slide = SideSlide(904f)
        slide.grab(800f, 0L)
        slide.drag(700f, 10L)
        slide.release(400f, 20L)
        assertTrue(slide.heading)

        val slow = SideSlide(904f)
        slow.grab(800f, 0L)
        slow.drag(760f, 10L)
        slow.release(760f, 150L)
        assertFalse(slow.heading)
    }

    @Test fun `backdropFadeAmount keeps wallpaper hidden when wakeBlackout is active with AOD off`() {
        assertEquals(
            1f,
            RearDialView.backdropFadeAmount(aodFade = 0f, sleepBackdropFade = 0f, wakeBlackoutAlpha = 1f),
            0.0001f,
        )
        assertEquals(
            0.6f,
            RearDialView.backdropFadeAmount(aodFade = 0f, sleepBackdropFade = 0.3f, wakeBlackoutAlpha = 0.6f),
            0.0001f,
        )
        assertEquals(
            0f,
            RearDialView.backdropFadeAmount(aodFade = 0f, sleepBackdropFade = 0f, wakeBlackoutAlpha = 0f),
            0.0001f,
        )
    }

    @Test fun `bloomHaloOpacity does not flash back to opaque after bloom finishes`() {
        assertEquals(1f, RearDialView.bloomHaloOpacity(bloomStart = 0L, bloom = -1f), 0.0001f)
        assertEquals(0f, RearDialView.bloomHaloOpacity(bloomStart = 1000L, bloom = -1f), 0.0001f)
        assertTrue(RearDialView.bloomHaloOpacity(bloomStart = 1000L, bloom = 0.3f) > 0.5f)
    }

    @Test fun `ElectricBorder outline and bolt remain finite on tiny or sharp-cornered shapes`() {
        val tinyCircle = ElectricBorder.Shape.Circle(10f, 10f, 0.2f)
        val tinyPts = ElectricBorder.bolt(tinyCircle, 1.5f)
        assertTrue(tinyPts.size >= 4)
        assertTrue(tinyPts.all { it.isFinite() })

        val sharpBox = ElectricBorder.Shape.Rounded(0f, 0f, 10f, 10f, 20f)
        val sharpPts = ElectricBorder.outline(sharpBox)
        assertTrue(sharpPts.all { it.isFinite() })
    }
}
