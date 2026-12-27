package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VolumeEdgeStrokeTest {
    @Test fun physicalStrokeTouchesEdgesAndHasEqualCoverageOnStraightsAndCorners() {
        for (rear in listOf(RearGeometry.PRO17, RearGeometry(976,596,296,97,450))) {
            val bitmap = Bitmap.createBitmap(rear.widthPx,rear.heightPx,Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = CameraStripVolume.strokePx(rear)
                strokeCap = Paint.Cap.BUTT
                strokeJoin = Paint.Join.ROUND
            }
            Canvas(bitmap).drawPath(CameraStripVolume.buildBarPath(rear,rear.cutoutPx),paint)
            assertTrue(Color.alpha(bitmap.getPixel(0,rear.heightPx/2)) > 200)
            assertTrue(Color.alpha(bitmap.getPixel(200,0)) > 200)
            assertTrue(Color.alpha(bitmap.getPixel(200,rear.heightPx-1)) > 200)
            fun coverage(x: Float,y: Float,nx: Float,ny: Float): Float {
                var sum = 0f
                for (i in 0..100) {
                    val d = i * 0.25f
                    val px = (x + nx*d).toInt().coerceIn(0,rear.widthPx-1)
                    val py = (y + ny*d).toInt().coerceIn(0,rear.heightPx-1)
                    sum += Color.alpha(bitmap.getPixel(px,py)) / 255f * 0.25f
                }
                return sum
            }
            val top = coverage(200f,0f,0f,1f)
            val side = coverage(0f,rear.heightPx/2f,1f,0f)
            val bottom = coverage(200f,rear.heightPx-1f,0f,-1f)
            val q = 0.70710677f
            val r = rear.cornerPx.toFloat()
            val corner = coverage(r-r*q,r-r*q,q,q)
            assertEquals(top,side,1f)
            assertEquals(top,bottom,1f)
            assertEquals(top,corner,1.5f)
            bitmap.recycle()
        }
    }

    @Test fun endpointsFadeInAlphaWithoutChangingTheMainStrokeOrHue() {
        val rear = RearGeometry(976,596,296,97,450)
        val color = 0xFF359AF2.toInt()
        val bitmap = Bitmap.createBitmap(rear.widthPx,rear.heightPx,Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = CameraStripVolume.strokePx(rear)
            shader = CameraStripVolume.edgeFadeShader(rear,rear.cutoutPx,color)
        }
        Canvas(bitmap).drawPath(CameraStripVolume.buildBarPath(rear,rear.cutoutPx),paint)
        val y = (CameraStripVolume.strokePx(rear)/2f).toInt()
        for (row in listOf(y,rear.heightPx-1-y)) {
            val solid = bitmap.getPixel(240,row)
            val midway = bitmap.getPixel((rear.cutoutPx-CameraStripVolume.endFadePx(rear,rear.cutoutPx)*0.5f).toInt(),row)
            val end = bitmap.getPixel(295,row)
            assertEquals(255,Color.alpha(solid))
            assertTrue(Color.alpha(midway) in 40..220)
            assertTrue(Color.alpha(end) < 30)
            assertTrue(Color.alpha(solid) > Color.alpha(midway))
            assertTrue(Color.alpha(midway) > Color.alpha(end))
            assertTrue(kotlin.math.abs(Color.blue(color)-Color.blue(midway)) <= 3)
        }
        assertEquals(255,Color.alpha(bitmap.getPixel(4,300)))
        bitmap.recycle()
    }

    @Test fun lineUsesSolidWhiteForGlassAndOpaqueMaterialAccentOtherwise() {
        assertEquals(Color.WHITE,CameraStripVolume.lineColor(true,Color.RED))
        assertEquals(0xFF123456.toInt(),CameraStripVolume.lineColor(false,0x33123456))
    }
}
