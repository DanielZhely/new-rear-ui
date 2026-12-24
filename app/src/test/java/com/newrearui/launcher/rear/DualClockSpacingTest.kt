package com.newrearui.launcher.rear

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.newrearui.launcher.data.PanelConfig
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DualClockSpacingTest {
    @Test fun allTimesKeepFourGlassDigitBodiesSeparate() {
        val renderer = HyperOsClockFaces()
        val canvas = Canvas()
        val time = Calendar.getInstance()
        var checked = 0
        for (hour in 0..23) for (minute in 0..59) {
            time.set(Calendar.HOUR_OF_DAY, hour)
            time.set(Calendar.MINUTE, minute)
            renderer.draw(
                canvas = canvas, faceId = PanelConfig.FACE_DUAL, now = time,
                area = RectF(310f, 16f, 880f, 530f), cx = 600f, ink = Color.WHITE,
                config = PanelConfig(), typeface = null, twelveHour = false,
                secondsAlpha = 0f, aodBlend = 0f, alpha = 1f, glassClock = true,
                drawSdf = { _, _, _, _, _ -> false }, drawGlassPill = { _, _, _, _ -> false },
                drawDualGlass = { _, _, offsets, paths, _, _, _, opacity ->
                    var lastRight = Float.NEGATIVE_INFINITY
                    paths.forEachIndexed { index, path ->
                        val bounds = RectF()
                        path.computeBounds(bounds, true)
                        assertTrue("overlap at $hour $minute digit $index", offsets[index] + bounds.left > lastRight)
                        lastRight = offsets[index] + bounds.right
                    }
                    assertEquals(0.30f, opacity, 0.0001f)
                    checked++
                    true
                },
            )
        }
        assertEquals(1440, checked)
    }
}
