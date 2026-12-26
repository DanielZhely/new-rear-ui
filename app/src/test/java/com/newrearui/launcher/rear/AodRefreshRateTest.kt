package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AodRefreshRateTest {
    @Test fun `selects the highest mode at or below the AOD cap`() {
        assertEquals(
            AodRefreshRate.Mode(9, 60.000004f),
            AodRefreshRate.highestModeAtOrBelow(
                listOf(
                    AodRefreshRate.Mode(7, 120f),
                    AodRefreshRate.Mode(9, 60.000004f),
                    AodRefreshRate.Mode(10, 30f),
                    AodRefreshRate.Mode(11, 24f),
                ),
                60f,
            ),
        )
    }

    @Test fun `ignores invalid refresh rates`() {
        assertEquals(
            AodRefreshRate.Mode(30, 30f),
            AodRefreshRate.highestModeAtOrBelow(
                listOf(
                    AodRefreshRate.Mode(-1, 1f),
                    AodRefreshRate.Mode(1, Float.NaN),
                    AodRefreshRate.Mode(2, 0f),
                    AodRefreshRate.Mode(3, -1f),
                    AodRefreshRate.Mode(30, 30f),
                ),
                60f,
            ),
        )
        assertNull(
            AodRefreshRate.highestModeAtOrBelow(
                listOf(AodRefreshRate.Mode(7, 120f), AodRefreshRate.Mode(1, Float.NaN)),
                60f,
            ),
        )
    }

    @Test fun `selects the lowest valid hardware mode for idle AOD`() {
        assertEquals(
            AodRefreshRate.Mode(11, 24f),
            AodRefreshRate.lowestMode(
                listOf(
                    AodRefreshRate.Mode(7, 120f),
                    AodRefreshRate.Mode(9, 60f),
                    AodRefreshRate.Mode(10, 30f),
                    AodRefreshRate.Mode(11, 24f),
                ),
            ),
        )
    }

    @Test fun `selects the highest valid hardware mode for active panel`() {
        assertEquals(
            AodRefreshRate.Mode(7, 120.00001f),
            AodRefreshRate.highestMode(
                listOf(
                    AodRefreshRate.Mode(-1, 240f),
                    AodRefreshRate.Mode(1, Float.NaN),
                    AodRefreshRate.Mode(7, 120.00001f),
                    AodRefreshRate.Mode(9, 60.000004f),
                    AodRefreshRate.Mode(11, 24.000002f),
                ),
            ),
        )
    }

    @Test fun `selectMode uses lowest Hz for moving AOD and LTPO 120Hz for static AOD and active`() {
        val modes = listOf(
            AodRefreshRate.Mode(7, 120.00001f),
            AodRefreshRate.Mode(9, 60.000004f),
            AodRefreshRate.Mode(11, 24.000002f),
        )
        assertEquals(AodRefreshRate.Mode(11, 24.000002f), AodRefreshRate.selectMode(modes, inIdleAod = true, aodMoving = true))
        assertEquals(AodRefreshRate.Mode(7, 120.00001f), AodRefreshRate.selectMode(modes, inIdleAod = true, aodMoving = false))
        assertEquals(AodRefreshRate.Mode(7, 120.00001f), AodRefreshRate.selectMode(modes, inIdleAod = false, aodMoving = true))
        assertEquals(AodRefreshRate.Mode(7, 120.00001f), AodRefreshRate.selectMode(modes, inIdleAod = false, aodMoving = false))
    }
}
