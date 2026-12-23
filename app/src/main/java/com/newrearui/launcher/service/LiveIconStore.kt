package com.newrearui.launcher.service

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import java.io.File
import java.io.OutputStream

/** Owns and publishes the rendered image for a live notification. */
internal object LiveIconStore {
    private const val LIVE_PICTURE_PX = 128
    fun write(
        d: Drawable, file: File, whiten: Boolean,
        encode: (Bitmap, OutputStream) -> Boolean = { bitmap, output -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, output) },
    ): String = runCatching {
        // IN ITS OWN SHAPE, its longer side this many pixels: drawn into a square, Bolt's car —
        // wider than it is tall — came out squeezed, "a bit like a clown car" (the owner, 2026-11-12).
        val iw = d.intrinsicWidth; val ih = d.intrinsicHeight
        // At its own size where that is bigger (a photograph, shown at it), and no bigger than four times.
        val side = maxOf(iw, ih).coerceIn(LIVE_PICTURE_PX, LIVE_PICTURE_PX * 4)
        val (px, py) = when {
            iw <= 0 || ih <= 0 -> LIVE_PICTURE_PX to LIVE_PICTURE_PX
            iw >= ih -> side to maxOf(1, Math.round(side * ih / iw.toFloat()))
            else -> maxOf(1, Math.round(side * iw / ih.toFloat())) to side
        }
        val bmp = android.graphics.Bitmap.createBitmap(px, py, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            d.setBounds(0, 0, px, py)
            d.draw(android.graphics.Canvas(bmp))
            if (whiten) {
                val pixels = IntArray(px * py)
                bmp.getPixels(pixels, 0, px, 0, 0, px, py)
                var light = 0L; var solid = 0L
                for (p in pixels) {
                    val a = p ushr 24
                    if (a < 40) continue
                    solid++
                    light += maxOf(p shr 16 and 0xFF, p shr 8 and 0xFF, p and 0xFF)
                }
                if (solid > 0 && light / solid < 48) {
                    for (i in pixels.indices) pixels[i] = (pixels[i] and 0xFF000000.toInt()) or 0x00FFFFFF
                    bmp.setPixels(pixels, 0, px, 0, 0, px, py)
                }
            }
            com.newrearui.launcher.data.AtomicFiles.write(file) {
                if (!encode(bmp, it)) throw java.io.IOException("Live image encoding failed")
            }
            file.path
        } finally {
            bmp.recycle()
        }
    }.getOrDefault("")
}
