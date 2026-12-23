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
}
