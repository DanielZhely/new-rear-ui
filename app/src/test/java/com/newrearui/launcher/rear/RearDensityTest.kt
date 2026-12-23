package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RearDensityTest {
    private val dpi = mapOf("a.app" to 320, "b.app" to 1000)

    @Test fun `no guest means the display default`() {
        assertNull(RearDensity.target(null, true, dpi))
    }

    @Test fun `a guest no longer live means the display default`() {
        assertNull(RearDensity.target("a.app", false, dpi))
    }

    @Test fun `an app without an entry means the display default`() {
        assertNull(RearDensity.target("c.app", true, dpi))
    }

    @Test fun `a live guest gets its own clamped density`() {
        assertEquals(320, RearDensity.target("a.app", true, dpi))
        assertEquals(600, RearDensity.target("b.app", true, dpi))
    }

    @Test fun `Gemini gets its built-in density unless the user overrides it`() {
        val pkg = RearDensity.GEMINI_PACKAGE
        assertEquals(220, RearDensity.target(pkg, true, emptyMap()))
        assertEquals(310, RearDensity.target(pkg, true, mapOf(pkg to 310)))
        assertEquals(220, RearDensity.withDefaults(emptyMap())[pkg])
        assertEquals(310, RearDensity.withDefaults(mapOf(pkg to 310))[pkg])
    }

    @Test fun `Firefox gets its built-in density unless the user overrides it`() {
        val pkg = RearDensity.FIREFOX_PACKAGE
        assertEquals(250, RearDensity.target(pkg, true, emptyMap()))
        assertEquals(320, RearDensity.target(pkg, true, mapOf(pkg to 320)))
        assertEquals(250, RearDensity.withDefaults(emptyMap())[pkg])
    }

    @Test fun `clamp rounds to the step`() {
        assertEquals(320, RearDensity.clamp(324))
        assertEquals(330, RearDensity.clamp(326))
    }

    @Test fun `clamp bounds both ends`() {
        assertEquals(100, RearDensity.clamp(100))
        assertEquals(72, RearDensity.clamp(74))
        assertEquals(80, RearDensity.clamp(76))
        assertEquals(72, RearDensity.clamp(50))
        assertEquals(72, RearDensity.clamp(-5))
        assertEquals(600, RearDensity.clamp(900))
    }

    @Test fun `a private display defaults to two thirds of the rear's density, 300 on the 17 Pro`() {
        assertEquals(300, RearDensity.privateDefault(RearGeometry.PRO17))
        assertEquals(300, RearDensity.ofPrivate("a", emptyMap(), RearGeometry.PRO17))
    }

    @Test fun `a private display takes the app's own DPI, clamped`() {
        assertEquals(380, RearDensity.ofPrivate("a", mapOf("a" to 380), RearGeometry.PRO17))
        assertEquals(72, RearDensity.ofPrivate("a", mapOf("a" to 40), RearGeometry.PRO17))
    }

    @Test fun `Gemini gets its built-in density on a private display too`() {
        assertEquals(220, RearDensity.ofPrivate(RearDensity.GEMINI_PACKAGE, emptyMap(), RearGeometry.PRO17))
    }
}
