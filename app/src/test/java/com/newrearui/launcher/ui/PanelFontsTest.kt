package com.newrearui.launcher.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.data.PanelFont
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelFontFile
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PanelFontsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fonts get() = File(context.filesDir, "fonts").apply { mkdirs() }
    private val provider = FontProvider()
    private val uri = Uri.parse("content://font.audit/import")

    @Before fun setup() {
        fonts.listFiles().orEmpty().forEach { it.delete() }
        provider.attachInfo(context, ProviderInfo().apply { authority = "font.audit" })
        ShadowContentResolver.registerProviderInternal("font.audit", provider)
        provider.file = File(context.cacheDir, "incoming.otf").apply { writeBytes(customFont()) }
    }

    @Test fun `an invalid replacement preserves the previous imported font`() {
        val existing = File(fonts, provider.name).apply { writeBytes(customFont()) }
        val before = existing.readBytes()
        provider.file.writeText("This is not a font")
        assertNull(PanelFonts.import(context, uri))
        assertTrue("the old font was deleted", existing.isFile)
        assertArrayEquals(before, existing.readBytes())
    }

    @Test fun `a provider metadata failure is a failed import rather than a crash`() {
        provider.failQuery = true
        assertNull(PanelFonts.import(context, uri))
        assertTrue(fonts.listFiles().orEmpty().isEmpty())
    }

    @Test fun `a bundled family is rejected without keeping an invisible imported file`() {
        provider.file.writeBytes(File("src/main/res/font/departure_mono.otf").readBytes())
        assertNull(PanelFonts.import(context, uri))
        assertTrue(fonts.listFiles().orEmpty().isEmpty())
    }

    @Test fun `a valid custom font is published and offered by family`() {
        val imported = PanelFonts.import(context, uri)
        assertNotNull(imported)
        assertEquals("AuditFont Mono", imported!!.name)
        assertTrue(PanelFonts.isImported(context, imported))
        assertEquals(1, fonts.listFiles().orEmpty().size)
    }

    @Test fun `an adjacent folder is not owned font storage`() {
        val unrelated = File(context.filesDir, "fonts-backup/keep.otf").apply { parentFile!!.mkdirs(); writeBytes(customFont()) }
        val font = PanelFont("Backup", files = listOf(PanelFontFile(unrelated.path)))
        assertFalse(PanelFonts.isImported(context, font))
        assertFalse(PanelFonts.remove(context, font))
        assertTrue(unrelated.exists())
    }

    @Test fun `two families with the same sanitized name keep separate files`() {
        val original = PanelFonts.import(context, uri)!!
        provider.file.writeBytes(customFont("AuditFont_Mono"))
        val other = PanelFonts.import(context, uri)!!
        assertNotEquals(original.files.single().path, other.files.single().path)
        assertEquals(setOf(original.name, other.name), PanelFonts.imported(context).map { it.name }.toSet())
        assertTrue(PanelFonts.remove(context, other))
        assertEquals(original, PanelFonts.imported(context).single())
    }

    @Test fun `staged files stay hidden and removing the family also removes duplicate weights`() {
        val staged = File(fonts, ".import-01.font").apply { writeBytes(customFont()) }
        assertTrue(PanelFonts.imported(context).isEmpty())
        val font = PanelFonts.import(context, uri)!!
        val duplicate = File(fonts, "old.otf").apply { writeBytes(customFont()) }
        val old = font.copy(files = listOf(PanelFontFile(duplicate.path)))
        val system = font.copy(files = listOf(PanelFontFile("/system/fonts/other.ttf")))
        val config = PanelConfig.DEFAULT.copy(font = system, fitnessMainScreenFont = old,
            widgets = PanelConfig.DEFAULT.widgets.copy(font = old))
        assertTrue(PanelFonts.remove(context, font))
        assertEquals(listOf(staged), fonts.listFiles()!!.toList())
        val updated = PanelFonts.withoutImported(context, config, font)
        assertNull(updated.widgets.font)
        assertNull(updated.fitnessMainScreenFont)
        assertEquals(system, updated.font)
    }

    @Test fun `reimport after a change of extension refreshes the same face`() {
        val first = PanelFonts.import(context, uri)!!
        provider.name = "renamed.ttf"
        val second = PanelFonts.import(context, uri)!!
        assertEquals(first.files.single().path, second.files.single().path)
        assertTrue(second.files.single().revision > first.files.single().revision)
        assertEquals(1, fonts.listFiles()!!.size)
    }

    @Test fun `reimporting the same filename changes its face cache identity`() {
        val first = PanelFonts.import(context, uri)!!
        val second = PanelFonts.import(context, uri)!!
        assertEquals(first.files.single().path, second.files.single().path)
        assertNotEquals(first, second)
        assertTrue(second.files.single().revision > first.files.single().revision)
    }

    @Test fun `the activity import API reads the provider off its calling thread`() = kotlinx.coroutines.runBlocking {
        val caller = Thread.currentThread()
        assertNotNull(PanelFonts.importOffMain(context, uri))
        assertNotSame(caller, provider.queriedOn)
    }

    private fun customFont(family: String = "AuditFont Mono"): ByteArray {
        val data = File("src/main/res/font/departure_mono.otf").readBytes()
        for (charset in listOf(Charsets.ISO_8859_1, Charsets.UTF_16BE)) {
            val old = "Departure Mono".toByteArray(charset)
            val new = family.toByteArray(charset)
            for (i in 0..data.size - old.size) {
                if (old.indices.all { data[i + it] == old[it] }) new.copyInto(data, i)
            }
        }
        return data
    }

    private class FontProvider : ContentProvider() {
        lateinit var file: File
        var name = "Audit Font.otf"
        var failQuery = false
        var queriedOn: Thread? = null
        override fun onCreate() = true
        override fun getType(uri: Uri) = "font/otf"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            queriedOn = Thread.currentThread()
            if (failQuery) throw SecurityException("provider access revoked")
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(name)) }
        }
        override fun openFile(uri: Uri, mode: String) = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }
    @Test fun `an older saved font is still selected after adding cache revisions`() {
        val old = com.newrearui.launcher.data.PanelFont("Example", files = listOf(
            com.newrearui.launcher.data.PanelFontFile("/fonts/example.ttf")))
        val refreshed = old.copy(files = old.files.map { it.copy(revision = 1234) })
        assertTrue(PanelFonts.sameChoice(old, refreshed))
        assertTrue(PanelFonts.sameChoice(null, null))
        assertFalse(PanelFonts.sameChoice(old, null))
        assertFalse(PanelFonts.sameChoice(old, old.copy(files = listOf(
            com.newrearui.launcher.data.PanelFontFile("/other/example.ttf")))))
    }

}
