package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackChevronTest {

    @Test
    fun `capsule left corners match Send to front button radius and right corners match QS concentric screen radius on 17 Pro`() {
        val corners = BackChevron.capsuleCorners(RearGeometry.PRO17)
        // Left corner equals Send to front button radius (132 * 0.25 = 33px on 17 Pro).
        assertEquals(33f, corners.left, 0.01f)
        assertEquals(corners.btnRadiusPx, corners.left, 0.01f)
        // Right corner equals display corner (97px) minus ChargeOverlay.MARGIN (16px).
        assertEquals(97f - ChargeOverlay.MARGIN, corners.right, 0.01f)
        assertTrue(corners.right > corners.left)
    }

    @Test
    fun `capsule corners scale cleanly on 17 Pro Max`() {
        val proMax = RearGeometry(976, 596, 296, 110, 450)
        val corners = BackChevron.capsuleCorners(proMax)
        val minScale = kotlin.math.min(proMax.fitX, proMax.fitY)
        val maxR = kotlin.math.min(168f * proMax.fitX * 0.5f, 540f * proMax.fitY * 0.5f)
        assertEquals(132f * minScale * 0.25f, corners.left, 0.01f)
        assertEquals(kotlin.math.min(maxR, 110f - ChargeOverlay.MARGIN * minScale), corners.right, 0.01f)
        assertTrue(corners.right > corners.left)
    }

    @Test
    fun `Send to front button keeps base radius inside and concentric screen radius on bottom-right`() {
        val btn = BackChevron.frontButtonCorners(RearGeometry.PRO17)
        val capsule = BackChevron.capsuleCorners(RearGeometry.PRO17)
        assertEquals(capsule.left, btn.base, 0.01f)
        assertEquals(capsule.right - 18f, btn.bottomRight, 0.01f)
        assertTrue(btn.bottomRight > btn.base)
    }
}
