package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IconMorphTest {

    private val area = GuestShape.Bounds(296, 0, 976, 596)

    @Test
    fun `fraction 0 matches full screen area and fraction 1 matches icon box with uniform scale`() {
        val hidden = 150
        val tl = 510f; val tt = 44f; val tr = 626f; val tb = 160f

        val full = IconMorph.frame(area, hidden, tl, tt, tr, tb, 0f, screenCornerPx = 101f)
        assertEquals(1f, full.scale, 1e-4f)
        assertEquals(0, full.cropLeft)
        assertEquals(hidden, full.cropTop)
        assertEquals(area.width, full.cropRight)
        assertEquals(hidden + area.height, full.cropBottom)
        assertEquals(area.left.toFloat(), full.x, 1e-3f)
        assertEquals((area.top - hidden).toFloat(), full.y, 1e-3f)
        // Confined area: left edge is 90° (0px) against the cameras, right edge matches display corner radius (101px).
        assertEquals(0f, full.leftCornerScreen, 1e-4f)
        assertEquals(101f, full.rightCornerScreen, 1e-4f)
        assertEquals(1f, full.appAlpha, 1e-4f)
        assertEquals(0f, full.iconAlpha, 1e-4f)

        // Full-screen area (including behind cameras): all 4 corners match the display corner radius at f=0.
        val whole = GuestShape.Bounds(0, 0, 976, 596)
        val wholeFull = IconMorph.frame(whole, 0, tl, tt, tr, tb, 0f, screenCornerPx = 101f)
        assertEquals(101f, wholeFull.leftCornerScreen, 1e-4f)
        assertEquals(101f, wholeFull.rightCornerScreen, 1e-4f)

        val icon = IconMorph.frame(area, hidden, tl, tt, tr, tb, 1f, screenCornerPx = 101f)
        assertEquals(tl, icon.boxLeft, 1e-3f)
        assertEquals(tt, icon.boxTop, 1e-3f)
        assertEquals(tr, icon.boxRight, 1e-3f)
        assertEquals(tb, icon.boxBottom, 1e-3f)
        assertEquals(maxOf((tr - tl) / area.width, (tb - tt) / area.height), icon.scale, 1e-4f)
        assertEquals(minOf(tr - tl, tb - tt) * IconMorph.ICON_CORNER_RATIO, icon.leftCornerScreen, 1e-3f)
        assertEquals(minOf(tr - tl, tb - tt) * IconMorph.ICON_CORNER_RATIO, icon.rightCornerScreen, 1e-3f)
        assertEquals(0f, icon.appAlpha, 1e-4f)
        assertEquals(1f, icon.iconAlpha, 1e-4f)
        assertEquals(0f, icon.cardAlpha, 1e-4f)
    }

    @Test
    fun `floating window keeps lush rounded corners and crossfades app and icon cleanly`() {
        val tl = 510f; val tt = 44f; val tr = 626f; val tb = 160f
        val floating = IconMorph.frame(area, 0, tl, tt, tr, tb, 0.25f)
        assertTrue("Floating window should have plump HyperOS corners", floating.cornerScreen > 50f)
        assertEquals(1f, floating.appAlpha, 1e-4f)
        assertEquals(0f, floating.iconAlpha, 1e-4f)

        // While icon fades in (0.28..0.64), live app stays 100% opaque so combined opacity is always 100%.
        val iconFadeIn = IconMorph.frame(area, 0, tl, tt, tr, tb, 0.46f)
        assertEquals(1f, iconFadeIn.appAlpha, 1e-4f)
        assertTrue("Icon should be fading in mid-crossfade (${iconFadeIn.iconAlpha})", iconFadeIn.iconAlpha in 0.25f..0.75f)
        assertEquals(0f, iconFadeIn.cardAlpha, 1e-4f)

        // Once icon reaches 100% opacity (>= 0.64), live app fades out cleanly behind it.
        val appFadeOut = IconMorph.frame(area, 0, tl, tt, tr, tb, 0.71f)
        assertEquals(1f, appFadeOut.iconAlpha, 1e-4f)
        assertTrue("App should be fading out behind opaque icon (${appFadeOut.appAlpha})", appFadeOut.appAlpha in 0.2f..0.8f)

        val nearIcon = IconMorph.frame(area, 0, tl, tt, tr, tb, 0.88f)
        assertEquals(0f, nearIcon.appAlpha, 1e-4f)
        assertEquals(1f, nearIcon.iconAlpha, 1e-4f)
        assertEquals(0f, nearIcon.cardAlpha, 1e-4f)
    }

    @Test
    fun `hyperos 2d fling springs curve dynamically in fling direction and settle cleanly`() {
        val t0 = 1000L
        val openSpring = PhysicsSpring(IconMorph.SPRING_STIFFNESS, IconMorph.SPRING_DAMPING, 0.0012f)
        openSpring.snap(1f, t0)
        openSpring.retarget(0f, t0, addVelocity = -IconMorph.OPEN_INIT_VELOCITY)
        val at42 = openSpring.step(t0 + 42L)
        val at100 = openSpring.step(t0 + 100L)
        val at450 = openSpring.step(t0 + 450L)
        assertTrue("Initial momentum should move briskly by 42ms ($at42)", at42 in 0.50f..0.74f)
        assertTrue("Should decelerate smoothly through mid-flight ($at100)", at100 in 0.20f..0.44f)
        assertTrue("Settled cleanly by 450ms ($at450)", kotlin.math.abs(at450) <= 0.01f)

        // Horizontal fling left vs right varies smoothly from the same baseline before converging on the icon.
        val leftX = PhysicsSpring(IconMorph.POS_STIFFNESS, IconMorph.POS_DAMPING, 0.4f)
        val rightX = PhysicsSpring(IconMorph.POS_STIFFNESS, IconMorph.POS_DAMPING, 0.4f)
        leftX.snap(636f, t0); leftX.retarget(568f, t0, addVelocity = -1200f)
        rightX.snap(636f, t0); rightX.retarget(568f, t0, addVelocity = 1200f)
        val lxMid = leftX.step(t0 + 70L)
        val rxMid = rightX.step(t0 + 70L)
        assertTrue("Left fling should curve left of right fling ($lxMid vs $rxMid)", lxMid < rxMid - 40f)
        assertEquals(568f, leftX.step(t0 + 750L), 2f)
        assertEquals(568f, rightX.step(t0 + 750L), 2f)

        // Overshoot past f=1.0 applies subtle proportional icon squish without breaking bounds.
        val squish = IconMorph.frame(area, 0, 510f, 44f, 626f, 160f, 1.03f, overrideCx = 568f, overrideCy = 102f)
        assertTrue("Squish should slightly compress icon width", squish.boxRight - squish.boxLeft < 116f)
        assertTrue("Squish should stay proportional", (squish.boxRight - squish.boxLeft) > 105f)

        // Normal close vertical spring (damping 1.0) must not jump above the icon target.
        val normalY = PhysicsSpring(IconMorph.VERT_NORMAL_STIFFNESS, IconMorph.VERT_NORMAL_DAMPING, 0.4f)
        normalY.snap(260f, t0)
        normalY.retarget(102f, t0, addVelocity = (102f - 260f) * 4.5f)
        for (ms in listOf(40L, 90L, 160L, 260L, 400L)) {
            val y = normalY.step(t0 + ms)
            assertTrue("Normal close should not jump above icon ($y at ${ms}ms)", y >= 100.5f)
        }
    }

    @Test
    fun `confined guest slice stays aligned inside whole-screen morph card`() {
        val whole = GuestShape.Bounds(0, 0, 976, 596)
        val hidden = 150
        val tl = 510f; val tt = 44f; val tr = 626f; val tb = 160f

        val m0 = IconMorph.frame(whole, 0, tl, tt, tr, tb, 0f, screenCornerPx = 101f)
        val s0 = IconMorph.confinedSlice(m0, area, hidden, 0f)
        assertEquals(296f, s0.x, 1e-3f)
        assertEquals(-hidden.toFloat(), s0.y, 1e-3f)
        assertEquals(0, s0.cropLeft)
        assertEquals(area.width, s0.cropRight)
        assertEquals(0f, s0.cornerLayer, 1e-4f)

        val mMid = IconMorph.frame(whole, 0, tl, tt, tr, tb, 0.5f, screenCornerPx = 101f)
        val sMid = IconMorph.confinedSlice(mMid, area, hidden, 0.5f)
        // Right edge of confined app must stay flush with the whole-screen card's right edge.
        val appRightOnScreen = sMid.x + sMid.cropRight * mMid.scale
        assertEquals(mMid.boxRight, appRightOnScreen, 1.5f)
        assertEquals(mMid.rightCornerScreen / mMid.scale, sMid.cornerLayer, 1e-3f)
    }

    @Test
    fun `pager jump snaps directly to closing app page`() {
        val pager = SheetPager(500f).apply { pages = 3 }
        pager.jump(2)
        assertEquals(2, pager.page)
        assertEquals(2f, pager.position(0L), 1e-4f)
        assertTrue(!pager.settling)
    }

    @Test
    fun `multi tap tracker emits secondary finger taps while primary finger is still down`() {
        val tracker = MultiTapTracker(90399, 57199)
        fun feedAll(lines: List<String>, atMs: Long) = lines.flatMap { tracker.feed(it, atMs) }
        // Finger 1 (slot 0, primary) lands at (400, 100)
        assertTrue(feedAll(listOf(
            "0003 002f 00000000",
            "0003 0039 00000001",
            "0003 0035 00009c40",
            "0003 0036 00002710",
            "0000 0000 00000000",
        ), 100L).isEmpty())
        // Finger 2 (slot 1, secondary) lands at (568, 100) while Finger 1 is STILL down
        assertTrue(feedAll(listOf(
            "0003 002f 00000001",
            "0003 0039 00000002",
            "0003 0035 0000dde0",
            "0003 0036 00002710",
            "0000 0000 00000000",
        ), 120L).isEmpty())
        // Finger 1 lifts (primary -> handled by RearTouches/EdgeGestures, NOT MultiTapTracker)
        assertTrue(feedAll(listOf(
            "0003 002f 00000000",
            "0003 0039 ffffffff",
            "0000 0000 00000000",
        ), 140L).isEmpty())
        // Finger 2 lifts -> emits secondary Tap even though Finger 1 already lifted!
        val taps = feedAll(listOf(
            "0003 002f 00000001",
            "0003 0039 ffffffff",
            "0000 0000 00000000",
        ), 160L)
        assertEquals(1, taps.size)
        assertEquals(568f, taps[0].x, 2f)
        assertEquals(100f, taps[0].y, 2f)
    }
}
