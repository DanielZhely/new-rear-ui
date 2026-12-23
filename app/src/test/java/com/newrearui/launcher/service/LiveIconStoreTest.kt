package com.newrearui.launcher.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveIconStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun `an encoding failure preserves the previous picture and reports failure`() {
        val file = File(context.filesDir, "live-test.png").apply { writeText("previous") }
        var temporary: Bitmap? = null
        val path = LiveIconStore.write(ColorDrawable(0xFFFF0000.toInt()), file, false) { bitmap, _ -> temporary = bitmap; false }
        assertEquals("", path)
        assertEquals("previous", file.readText())
        assertTrue(temporary!!.isRecycled)
    }

    @Test fun `drawing failure does not publish an output file`() {
        var temporary: Bitmap? = null
        val drawable = object : ColorDrawable() {
            override fun draw(canvas: Canvas) {
                throw IllegalStateException("drawable failed")
            }
        }
        val file = File(context.filesDir, "live-failed.png")
        assertEquals("", LiveIconStore.write(drawable, file, false) { bitmap, _ -> temporary = bitmap; true })
        assertNull(temporary)
        assertFalse(file.exists())
    }
    @Test fun `successful icons retain aspect ratio and dark navigation arrows become white`() {
        val drawable = object : ColorDrawable(0xFF000000.toInt()) {
            override fun getIntrinsicWidth() = 300
            override fun getIntrinsicHeight() = 100
        }
        val file = File(context.filesDir, "live-arrow.png")
        assertEquals(file.path, LiveIconStore.write(drawable, file, true))
        val decoded = android.graphics.BitmapFactory.decodeFile(file.path)
        try {
            assertEquals(300, decoded.width); assertEquals(100, decoded.height)
            assertEquals(0xFFFFFFFF.toInt(), decoded.getPixel(5, 5))
        } finally { decoded.recycle() }
    }

}
