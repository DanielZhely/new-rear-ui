package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaArtworkColorTest {
    @Test fun aBandOfSaturatedColorsBeatsTheBlackMatteAndWhiteText() {
        val pixels = IntArray(100) {
            when (it) {
                in 0..60 -> 0xff020202.toInt()
                in 61..80 -> 0xfffafafa.toInt()
                in 81..91 -> 0xffcc1619.toInt()
                else -> 0xffb01917.toInt()
            }
        }
        val result = MediaArtworkColor.dominant(pixels)
        assertTrue(((result shr 16) and 255) in 177..203)
        assertTrue(((result shr 8) and 255) in 22..25)
        assertTrue((result and 255) in 23..25)
    }

    @Test fun aSingleSaturatedPixelDoesNotRecolorAGrayCover() {
        val gray = 0xff999999.toInt()
        val dominant = MediaArtworkColor.dominant(IntArray(1600) { if (it == 0) 0xffff0000.toInt() else gray })
        assertEquals(0xff989898.toInt(), dominant)
    }
    @Test fun majorityWinsOverBrightOutlier() {
        assertEquals(0xffcc2222.toInt(), MediaArtworkColor.dominant(IntArray(100) {
            if (it == 0) 0xff00ff00.toInt() else 0xffcc2222.toInt()
        }))
    }
    @Test fun transparentPixelsAreIgnored() {
        assertEquals(0xff1122cc.toInt(), MediaArtworkColor.dominant(intArrayOf(0x00ffffff, 0xff1122cc.toInt())))
    }
    @Test fun noOpaquePixelsUsesFallback() {
        assertEquals(0xff303038.toInt(), MediaArtworkColor.dominant(intArrayOf(0)))
    }
}
