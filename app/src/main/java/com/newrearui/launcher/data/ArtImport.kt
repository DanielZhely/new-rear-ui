package com.newrearui.launcher.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import kotlinx.coroutines.isActive

/**
 * Copies a chosen image into the app's own storage, downscaled.
 *
 * COPYING, not remembering a URI. A picked content:// URI is a grant, and grants expire —
 * they do not survive a reboot without persistable permission, and the provider that
 * issued one can revoke it or vanish with the app that owns it. The panel is redrawn
 * every few seconds forever; it cannot depend on another app still being installed and
 * still willing.
 *
 * DOWNSCALED, because the source is a camera photo and the destination is a 278x70 strip
 * on a 904x572 display. Decoding a 12-megapixel JPEG into the :rear process to draw it
 * at postage-stamp size is how a panel that must never die gets killed for memory.
 */
object ArtImport {

    /**
     * Which picture this is. Each has a file of its own and choosing a new one replaces
     * only that slot — a background and a maker's mark are unrelated decisions, and
     * sharing a filename would make setting one silently destroy the other.
     */
    enum class Slot(val file: String) {
        ART("panel-art.png"),
        /** Artwork waiting for the crop dialog's acceptance. */
        ART_PENDING("panel-art-pending.png"),
        BACKGROUND("panel-background.png"),
        /** A background picked and not yet cropped — see [promote]. */
        BACKGROUND_PENDING("panel-background-pending.png"),
    }

    /**
     * Longest edge kept, in pixels.
     *
     * The art region is about 278x70 panel units and zoom goes to 4x, so 1024 is already
     * generous — beyond it there is no visible detail to gain, only memory to lose. A
     * background covers the whole 904-unit panel, which is still well inside it.
     */
    private const val MAX_EDGE = 1024

    /**
     * A background's longest edge: the whole panel and, with parallax, a margin past it that
     * is moved into view — kept from real pixels rather than enlarged, so twice the artwork's.
     */
    private const val BACKGROUND_EDGE = 2048

    private val slotGenerations = java.util.concurrent.ConcurrentHashMap<Slot, java.util.concurrent.atomic.AtomicLong>()

    private fun slotGen(slot: Slot): java.util.concurrent.atomic.AtomicLong =
        slotGenerations.computeIfAbsent(slot) { java.util.concurrent.atomic.AtomicLong(0L) }

    /**
     * @return the absolute path of the stored copy, or null if the image could not be
     *   read or decoded. Null must leave any existing art alone: a failed pick should not
     *   also destroy what was already there.
     */
    suspend fun storeOffMain(context: Context, uri: Uri, slot: Slot = Slot.ART): String? {
        val app = context.applicationContext
        val myGen = slotGen(slot).incrementAndGet()
        val isPending = slot == Slot.ART_PENDING || slot == Slot.BACKGROUND_PENDING
        var written: String? = null
        try {
            return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val ctx = kotlinx.coroutines.currentCoroutineContext()
                store(app, uri, slot, cancelled = { !ctx.isActive })
                    ?.also { written = it }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (isPending && written != null && slotGen(slot).get() == myGen) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                    if (slotGen(slot).get() == myGen) {
                        written?.let { File(it).delete() }
                    }
                }
            }
            throw e
        }
    }

    fun store(context: Context, uri: Uri, slot: Slot = Slot.ART, cancelled: () -> Boolean = { false }): String? {
        val edge = if (slot == Slot.ART || slot == Slot.ART_PENDING) MAX_EDGE else BACKGROUND_EDGE
        val bitmap = runCatching { decodeScaled(context, uri, edge) }.getOrNull() ?: return null
        val file = File(context.filesDir, slot.file)
        return try {
            if (cancelled()) return null
            AtomicFiles.write(file) {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw java.io.IOException("Image encoding failed")
            }
            file.absolutePath
        } catch (_: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    fun clear(context: Context, slot: Slot = Slot.ART) {
        File(context.filesDir, slot.file).delete()
    }

    /**
     * Moves the picture in [from] into [to], replacing what is there; its path, or null.
     *
     * A picked background waits in a slot of its own until its crop is accepted. Written
     * straight into the background's file, it replaced the panel's picture the moment it
     * was picked — the panel reloads a file whose date changes — so Cancel left it set.
     */
    fun promote(context: Context, from: Slot, to: Slot): String? {
        val source = File(context.filesDir, from.file)
        if (!source.exists()) return null
        if (from == to) return source.absolutePath
        val target = File(context.filesDir, to.file)
        if (!source.renameTo(target)) {
            if (runCatching { AtomicFiles.write(target) { out -> source.inputStream().use { it.copyTo(out) } } }.isFailure) return null
            source.delete()
        }
        return target.absolutePath
    }

    /**
     * Reads a picked [Uri] in a single stream pass to a temporary file so transient/one-shot
     * `content://` providers work reliably across bounds, sample decode, and EXIF orientation.
     */
    internal fun decodeScaled(context: Context, uri: Uri, maxEdge: Int): Bitmap? {
        val temp = runCatching { File.createTempFile("art-import-", ".tmp", context.cacheDir) }.getOrNull()
            ?: return null
        return try {
            val copied = try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { output -> input.copyTo(output) }
                    true
                } == true
            } catch (_: Exception) {
                false
            }
            if (!copied || temp.length() <= 0L) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2

            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeFile(temp.absolutePath, opts) ?: return null
            val orientation = runCatching {
                android.media.ExifInterface(temp.absolutePath)
                    .getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
            }.getOrNull() ?: 1
            try {
                ImageOrientation.orientOwned(decoded, orientation, maxEdge)
            } catch (_: Exception) {
                decoded.recycle()
                null
            }
        } finally {
            temp.delete()
        }
    }
}
