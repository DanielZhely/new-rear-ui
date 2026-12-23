package com.newrearui.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.rear.SharedPhotos
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharedImageImportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun source() = Bitmap.createBitmap(2, 3, Bitmap.Config.ARGB_8888).apply {
        for (y in 0..2) for (x in 0..1) setPixel(x, y, 0xFF000000.toInt() or (y * 2 + x + 1))
    }

    @Test fun `all eight EXIF orientations preserve the expected pixel order`() {
        val expected = listOf(
            listOf(1,2,3,4,5,6), listOf(2,1,4,3,6,5), listOf(6,5,4,3,2,1), listOf(5,6,3,4,1,2),
            listOf(1,3,5,2,4,6), listOf(5,3,1,6,4,2), listOf(6,4,2,5,3,1), listOf(2,4,6,1,3,5),
        )
        for (orientation in 1..8) {
            val original = source()
            val actual = SharedImageImport.orientOwned(original, orientation)
            val pixels = (0 until actual.height).flatMap { y -> (0 until actual.width).map { x -> actual.getPixel(x,y) and 255 } }
            assertEquals("orientation $orientation", expected[orientation-1], pixels)
            assertEquals(orientation != 1, original.isRecycled)
            actual.recycle()
        }
    }

    @Test fun `a failed encoding publishes neither an empty image nor an index entry`() {
        val bitmap = source()
        val before = SharedPhotos.load(context)
        val dir = File(context.filesDir, "shared").apply { mkdirs() }
        val files = dir.listFiles().orEmpty().map { it.name }.toSet()
        try {
            SharedImageImport.store(context, bitmap, 987654L) { _, out -> out.write(42); false }
            fail("encoding failure was ignored")
        } catch (_: IOException) { }
        assertTrue(bitmap.isRecycled)
        assertEquals(before, SharedPhotos.load(context))
        assertEquals(files, dir.listFiles().orEmpty().map { it.name }.toSet())
    }

    @Test fun `an eight by eight picture stays usable when its color sample is the same bitmap`() {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val loaded = SharedImageImport.store(context, bitmap, 987655L)
        try {
            assertFalse(loaded.bitmap.isRecycled)
            assertTrue(File(loaded.photo.path).length() > 0)
        } finally { SharedPhotos.remove(context, loaded.photo.key); bitmap.recycle() }
    }
}
