package com.newrearui.launcher.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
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
class ArtImportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun source(orientation: Int): File {
        val file = File.createTempFile("art-orientation-", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888)
        for (y in 0 until 30) for (x in 0 until 20) bitmap.setPixel(x, y, if (x < 10) 0xFFFF0000.toInt() else 0xFF0000FF.toInt())
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
        bitmap.recycle()
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        return file
    }

    @Test fun `background import honours camera rotation`() {
        val source = source(ExifInterface.ORIENTATION_ROTATE_90)
        val path = ArtImport.store(context, Uri.fromFile(source), ArtImport.Slot.BACKGROUND_PENDING)!!
        val result = BitmapFactory.decodeFile(path)
        try { assertEquals(30, result.width); assertEquals(20, result.height) }
        finally { result.recycle(); source.delete() }
    }

    @Test fun `art import honours mirrored camera orientation`() {
        val source = source(ExifInterface.ORIENTATION_FLIP_HORIZONTAL)
        val original = BitmapFactory.decodeFile(source.path)
        val path = ArtImport.store(context, Uri.fromFile(source))!!
        val result = BitmapFactory.decodeFile(path)
        try { assertEquals(original.getPixel(17, 15), result.getPixel(2, 15)) }
        finally { result.recycle(); original.recycle(); source.delete() }
    }
    @Test fun `canceling a pending artwork import leaves the active artwork untouched`() {
        val active = File(context.filesDir, ArtImport.Slot.ART.file).apply { writeText("previous artwork") }
        val source = source(ExifInterface.ORIENTATION_NORMAL)
        val pending = ArtImport.store(context, Uri.fromFile(source), ArtImport.Slot.ART_PENDING)
        assertNotNull(pending)
        assertEquals("previous artwork", active.readText())
        ArtImport.clear(context, ArtImport.Slot.ART_PENDING)
        assertEquals("previous artwork", active.readText())
        assertFalse(File(pending!!).exists())
        source.delete()
    }

    @Test fun `accepting pending artwork publishes its complete file`() {
        val active = File(context.filesDir, ArtImport.Slot.ART.file).apply { writeText("previous artwork") }
        val source = source(ExifInterface.ORIENTATION_NORMAL)
        val pending = ArtImport.store(context, Uri.fromFile(source), ArtImport.Slot.ART_PENDING)!!
        val bytes = File(pending).readBytes()
        assertEquals(active.path, ArtImport.promote(context, ArtImport.Slot.ART_PENDING, ArtImport.Slot.ART))
        assertArrayEquals(bytes, active.readBytes())
        assertFalse(File(pending).exists())
        source.delete()
    }

    @Test fun `provider image reads run off the UI caller thread`() = kotlinx.coroutines.runBlocking {
        val file = source(ExifInterface.ORIENTATION_NORMAL)
        var providerThread: Thread? = null
        val provider = object : android.content.ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/jpeg"
            override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, sort: String?) = null
            override fun insert(uri: Uri, values: android.content.ContentValues?) = null
            override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
            override fun update(uri: Uri, values: android.content.ContentValues?, s: String?, a: Array<out String>?) = 0
            override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor {
                providerThread = Thread.currentThread()
                return android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            }
        }
        provider.attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "audit-images" })
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("audit-images", provider)
        val caller = Thread.currentThread()
        assertNotNull(ArtImport.storeOffMain(context, Uri.parse("content://audit-images/image")))
        assertNotNull(providerThread)
        assertNotEquals(caller, providerThread)
        file.delete()
        Unit
    }

}
