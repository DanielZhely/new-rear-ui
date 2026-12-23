package com.newrearui.launcher.ui

import android.content.Context
import android.graphics.fonts.FontStyle
import android.graphics.fonts.SystemFonts
import android.net.Uri
import android.provider.OpenableColumns
import com.newrearui.launcher.data.PanelFont
import com.newrearui.launcher.data.PanelFontFile
import com.newrearui.launcher.rear.FontFileInfo
import com.newrearui.launcher.rear.PanelType
import java.io.File

/**
 * The faces the panel can be set in: the two the app ships, the phone's own families,
 * and font files imported into the app's folder.
 *
 * "The phone's own" is what Android lets an app see — the system's font files, which on
 * HyperOS include the font a theme put in. Fonts a user keeps as files are brought in by
 * import: Android has no shared folder of installed fonts for apps to read.
 */
object PanelFonts {

    val bundled: List<PanelFont> = listOf(
        PanelFont("Outfit", bundled = PanelType.OUTFIT),
        PanelFont("Departure Mono", bundled = PanelType.DEPARTURE),
    )

    /**
     * The system's families that can set the panel — upright, with Latin letters and
     * digits, grouped by the family each file names. Off the main thread: every font
     * file on the phone is opened.
     *
     * Android's own list first, then the font folders read directly: HyperOS keeps faces
     * there that the list leaves out — the lock screen's clock faces, in /product/fonts.
     */
    fun system(): List<PanelFont> {
        val groups = LinkedHashMap<String, MutableList<PanelFontFile>>()
        val seen = HashSet<Pair<String, Int>>()
        fun add(file: File, index: Int, weight: Int?) {
            if (!seen.add(file.path to index)) return
            val info = FontFileInfo.read(file, index) ?: return
            if (info.italic) return
            groups.getOrPut(info.family) { mutableListOf() } +=
                PanelFontFile(file.path, index, weight ?: info.weight, info.variable)
        }
        for (font in SystemFonts.getAvailableFonts()) {
            val file = font.file ?: continue
            if (font.style.slant != FontStyle.FONT_SLANT_UPRIGHT) continue
            add(file, font.ttcIndex, font.style.weight)
        }
        for (folder in FOLDERS) for (file in File(folder).listFiles().orEmpty()) {
            if (file.extension.lowercase() in setOf("ttf", "otf", "ttc")) add(file, 0, null)
        }
        return families(groups).filter { it.name.equals(PanelType.ANDROID_CLOCK_NAME, ignoreCase = true) || latin(it) }
    }

    private val FOLDERS = listOf("/system/fonts", "/product/fonts", "/system_ext/fonts")

    /** The folder imported fonts are copied into, read by both processes. */
    private fun dir(context: Context) = File(context.filesDir, "fonts").apply { mkdirs() }

    fun imported(context: Context): List<PanelFont> {
        val groups = LinkedHashMap<String, MutableList<PanelFontFile>>()
        for (file in dir(context).listFiles().orEmpty().sortedBy { it.name }) {
            val info = FontFileInfo.read(file) ?: continue
            groups.getOrPut(info.family) { mutableListOf() } +=
                PanelFontFile(file.path, 0, info.weight, info.variable, revision = file.lastModified())
        }
        return families(groups)
    }

    fun isImported(context: Context, font: PanelFont): Boolean =
        font.files.isNotEmpty() && runCatching {
            val owned = dir(context).canonicalFile
            font.files.all { File(it.path).canonicalFile.parentFile == owned }
        }.getOrDefault(false)

    /**
     * Copies the file at [uri] in, and hands back its family — with any other weights of
     * it imported before. Null, and nothing kept, when it is not a font.
     */
    suspend fun importOffMain(context: Context, uri: Uri): PanelFont? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { import(context.applicationContext, uri) }

    @Synchronized
    fun import(context: Context, uri: Uri): PanelFont? {
        var pending: File? = null
        try {
            val shown = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            val clean = shown.orEmpty().replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).trim()
            val staged = File.createTempFile(".import-", ".font", dir(context)).also { pending = it }
            context.contentResolver.openInputStream(uri)?.use { input ->
                staged.outputStream().use { input.copyTo(it) }
            } ?: return null
            val info = FontFileInfo.read(staged) ?: return null
            if (info.italic || !info.hasClockGlyphs || bundled.any { it.name.equals(info.family, ignoreCase = true) }) return null
            val ext = clean.substringAfterLast('.', "").lowercase()
                .takeIf { it in setOf("ttf", "otf", "ttc") } ?: "ttf"
            val familySlug = info.family.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48).trim('_')
                .ifEmpty { "font" }
            val weightTag = if (info.variable) "var" else "${info.weight}"
            val name = "$familySlug-$weightTag.$ext"
            val target = File(dir(context), name)
            val revision = maxOf(System.currentTimeMillis(), target.lastModified() + 1L)
            if (!staged.setLastModified(revision)) return null
            java.nio.file.Files.move(staged.toPath(), target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            return imported(context).firstOrNull { it.name == info.family }
        } catch (_: Exception) {
            return null
        } finally {
            pending?.delete()
        }
    }

    /** A cache revision changes the rendered face, not which family the user selected. */
    fun sameChoice(a: PanelFont?, b: PanelFont?): Boolean {
        if (a == b) return true
        if (a == null || b == null) return false
        fun withoutRevision(font: PanelFont) = font.copy(files = font.files.map { it.copy(revision = 0L) })
        return withoutRevision(a) == withoutRevision(b)
    }

    fun remove(font: PanelFont) {
        font.files.forEach { File(it.path).delete() }
    }

    /** One file with a weight axis stands for the family; otherwise one file per weight. */
    private fun families(groups: Map<String, List<PanelFontFile>>): List<PanelFont> =
        groups.mapNotNull { (name, files) ->
            if (bundled.any { it.name.equals(name, ignoreCase = true) }) return@mapNotNull null
            val unique = files.distinctBy { it.path to it.index }
            val variable = unique.firstOrNull { it.variable }
            PanelFont(name, files = variable?.let(::listOf) ?: unique.distinctBy { it.weight }.sortedBy { it.weight })
        }.sortedBy { it.name.lowercase() }

    /** Every weight needs the clock's own letters and digits, or fallback changes its appearance. */
    private fun latin(font: PanelFont): Boolean =
        font.files.isNotEmpty() && font.files.all { file ->
            FontFileInfo.read(File(file.path), file.index)?.hasClockGlyphs == true
        }
}
