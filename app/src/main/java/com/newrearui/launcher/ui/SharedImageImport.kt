package com.newrearui.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.newrearui.launcher.data.AtomicFiles
import com.newrearui.launcher.rear.SharedPhotos
import java.io.IOException
import java.io.OutputStream

/** Owns decoded shared images until a complete copy and its index entry have been saved. */
internal object SharedImageImport {
    data class Loaded(val photo: SharedPhotos.Photo, val bitmap: Bitmap)
    private const val MAX_SIDE = 2400

    fun read(context: Context, uri: Uri, stamp: Long): Loaded? {
        val temp = java.io.File(context.cacheDir, "share-import-$stamp.tmp")
        try {
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
                true
            } ?: false
            if (!copied || !temp.isFile || temp.length() <= 0L) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val orientation = runCatching {
                android.media.ExifInterface(temp.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
            }.getOrNull() ?: 1
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
            val decoded = BitmapFactory.decodeFile(
                temp.path,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return null
            val bitmap = try {
                orientOwned(decoded, orientation)
            } catch (t: Throwable) {
                if (!decoded.isRecycled) decoded.recycle()
                throw t
            }
            return store(context, bitmap, stamp)
        } finally {
            runCatching { temp.delete() }
        }
    }

    fun orientOwned(source: Bitmap, orientation: Int, maxSide: Int = MAX_SIDE): Bitmap =
        com.newrearui.launcher.data.ImageOrientation.orientOwned(source, orientation, maxSide)

    fun store(
        context: Context, bitmap: Bitmap, stamp: Long,
        encode: (Bitmap, OutputStream) -> Boolean = { bmp, out -> bmp.compress(Bitmap.CompressFormat.JPEG, 92, out) },
    ): Loaded {
        val (key, file) = SharedPhotos.slot(context, stamp)
        var saved = false
        try {
            AtomicFiles.write(file) { if (!encode(bitmap, it)) throw IOException("Image encoding failed") }
            val tiny = Bitmap.createScaledBitmap(bitmap, 8, 8, true)
            val color = try {
                var r = 0; var g = 0; var b = 0
                for (y in 0 until 8) for (x in 0 until 8) {
                    val c = tiny.getPixel(x, y)
                    r += c shr 16 and 0xFF; g += c shr 8 and 0xFF; b += c and 0xFF
                }
                (0xFF shl 24) or (r / 64 shl 16) or (g / 64 shl 8) or (b / 64)
            } finally { if (tiny !== bitmap) tiny.recycle() }
            val photo = SharedPhotos.Photo(key, file.path, color)
            SharedPhotos.add(context, photo)
            saved = true
            return Loaded(photo, bitmap)
        } finally {
            if (!saved) { file.delete(); bitmap.recycle() }
        }
    }
}
