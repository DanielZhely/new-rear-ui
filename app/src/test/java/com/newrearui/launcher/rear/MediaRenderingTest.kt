package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.newrearui.launcher.Panel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaRenderingTest {
    private fun art(color: Int, w: Int = 160, h: Int = w) =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Test fun changingRadiusAndFadeOnlyAffectsTheFourCorners() {
        val painter = MediaIconPainter()
        val cover = art(Color.CYAN)
        val out = art(Color.TRANSPARENT)
        fun draw(radius: Float, fade: Float): List<Int> {
            out.eraseColor(Color.TRANSPARENT)
            painter.draw(Canvas(out), cover, 80f, 80f, 80f, radius, fade, 0, 0f)
            assertEquals(Color.CYAN, out.getPixel(80, 80))
            assertEquals(Color.CYAN, out.getPixel(80, 3))
            return listOf(12 to 12, 12 to 147, 147 to 12, 147 to 147).map { (x, y) -> Color.alpha(out.getPixel(x, y)) }
        }
        val stock = draw(0f, 0f)
        assertTrue(stock.all { it == 255 })
        val soft = draw(0f, .5f)
        val strong = draw(0f, 1f)
        for (i in 0..3) assertTrue(strong[i] < soft[i] && soft[i] < stock[i])
        assertTrue(draw(50f, 0f).all { it == 0 })
        assertEquals(255, Color.alpha(out.getPixel(28, 28)))
        draw(50f, 1f)
        assertTrue(Color.alpha(out.getPixel(28, 28)) in 1..110)
        assertEquals(stock, draw(0f, 0f))
    }

    @Test fun stockAndRoundedUseTheSameCenterCrop() {
        val cover = art(Color.RED, 320, 160)
        val paint = android.graphics.Paint().apply { color = Color.BLUE }
        Canvas(cover).drawRect(80f, 0f, 240f, 160f, paint)
        val surface = art(Color.TRANSPARENT)
        val icon = MediaIconPainter()
        for (radius in listOf(0f, 24f, 50f)) {
            icon.draw(Canvas(surface), cover, 80f, 80f, 60f, radius, 0f, 0, 0f)
            assertEquals(Color.BLUE, surface.getPixel(22, 80))
            assertEquals(Color.BLUE, surface.getPixel(138, 80))
        }
    }

    @Test fun playbackLightFollowsTheCoverAndFadesToBlackForAmbientMode() {
        val bg = MediaBackdrop()
        val cover = art(0xffdf482c.toInt())
        val image = art(Color.BLACK, Panel.WIDTH, Panel.HEIGHT)
        val canvas = Canvas(image)
        assertTrue(bg.draw(canvas, cover, 0f))
        val top = image.getPixel(800, 95)
        val edge = image.getPixel(460, 553)
        assertTrue(Color.red(top) in 40..78)
        assertTrue(Color.red(edge) in 210..255)
        assertTrue(Color.green(edge) in 90..145)
        assertTrue(Color.blue(edge) in 40..85)
        assertTrue(Color.red(image.getPixel(320, 351)) > Color.red(image.getPixel(820, 351)))
        cover.eraseColor(Color.BLUE)
        assertTrue(bg.draw(canvas, cover, 0f))
        val blue = image.getPixel(460, 553)
        assertTrue(Color.blue(blue) > Color.red(blue) + 60)
        assertTrue(bg.draw(canvas, cover, .7f))
        assertTrue(Color.blue(image.getPixel(460, 553)) < Color.blue(blue) / 2)
        assertFalse(bg.draw(canvas, cover, 1f))
        bg.clear()
        cover.recycle()
        assertFalse(bg.draw(canvas, cover, 0f))
    }

    @Test fun pauseKeepsTheLightPositionAndResumeContinuesFromIt() {
        val backdrop = MediaBackdrop()
        val cover = art(0xffdf482c.toInt())
        val image = art(Color.BLACK, Panel.WIDTH, Panel.HEIGHT)
        val canvas = Canvas(image)
        fun colorAtEdge() = image.getPixel(270, 460)
        backdrop.draw(canvas, cover, 0f, 1_000L)
        val initial = colorAtEdge()
        for (frame in 1..16) backdrop.draw(canvas, cover, 0f, 1_000L + frame * 64L)
        val running = colorAtEdge()
        assertNotEquals(initial, running)
        backdrop.pause()
        assertTrue(backdrop.draw(canvas, cover, 0f))
        assertEquals(running, colorAtEdge())
        backdrop.draw(canvas, cover, 0f, 40_000L)
        assertEquals(running, colorAtEdge())
        for (frame in 1..8) backdrop.draw(canvas, cover, 0f, 40_000L + frame * 64L)
        assertNotEquals(running, colorAtEdge())
    }

    @Test fun partialGlowPreservesWallpapersContributionDuringTheTransition() {
        val backdrop = MediaBackdrop()
        val cover = art(Color.RED)
        val image = art(Color.BLUE, Panel.WIDTH, Panel.HEIGHT)
        val canvas = Canvas(image)
        backdrop.draw(canvas, cover, fade = 0f, opacity = 0.5f)
        val blended = image.getPixel(460, 553)
        assertTrue(Color.red(blended) in 90..145)
        assertTrue(Color.blue(blended) in 120..180)
    }

    @Test fun pausedGlowReducesBrightnessAndSaturationWithoutChangingItsPosition() {
        val backdrop = MediaBackdrop()
        val cover = art(Color.RED)
        val image = art(Color.BLACK, Panel.WIDTH, Panel.HEIGHT)
        val canvas = Canvas(image)
        val playing = FloatArray(3)
        val paused = FloatArray(3)
        backdrop.draw(canvas, cover, fade = 0f)
        Color.colorToHSV(image.getPixel(460, 553), playing)
        backdrop.draw(canvas, cover, fade = 0f, pauseBlend = 1f)
        Color.colorToHSV(image.getPixel(460, 553), paused)
        assertTrue(paused[1] < playing[1] && paused[2] < playing[2])
    }
}
