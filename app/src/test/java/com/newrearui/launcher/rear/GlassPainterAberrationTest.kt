package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Test

class GlassPainterAberrationTest {

    @Test fun `an explicit zero asks for no dispersion`() {
        assertEquals(0f, GlassPainter.scaledAberration(Glass.BUTTON_ABERRATION, 1f), 0f)
        assertEquals(0f, GlassPainter.scaledAberration(0f, 3f), 0f)
    }

    @Test fun `the default amount still follows the dispersion setting`() {
        assertEquals(Glass.ABERRATION, GlassPainter.scaledAberration(Glass.ABERRATION, 1f), 0f)
        assertEquals(1.5f, GlassPainter.scaledAberration(Glass.ABERRATION, 1.5f), 0.0001f)
        assertEquals(0f, GlassPainter.scaledAberration(Glass.ABERRATION, 0f), 0f)
        assertEquals(3f, GlassPainter.scaledAberration(4f, 2f), 0f)
    }
}
