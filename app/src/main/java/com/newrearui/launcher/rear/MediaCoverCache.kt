package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

internal fun interface CoverDecodeScheduler {
    fun schedule(delayMs: Long, task: Runnable)
}

private const val MEDIA_COVER_RETRY_MS = 500L
private const val MEDIA_COVER_MAX_RETRIES = 3
private const val MEDIA_COVER_MAX_DIMENSION_PX = 1024

private val sharedCoverScheduler: ScheduledExecutorService by lazy {
    Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "media-cover-decode").apply { isDaemon = true }
    }
}

private val defaultCoverScheduler = CoverDecodeScheduler { delayMs, task ->
    if (delayMs <= 0L) sharedCoverScheduler.execute(task)
    else sharedCoverScheduler.schedule(task, delayMs, TimeUnit.MILLISECONDS)
}

private fun decodeSampledCover(source: String, maxDimensionPx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
    val target = maxDimensionPx.coerceAtLeast(1)
    while (maxDim / sample > target) sample *= 2
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return BitmapFactory.decodeFile(source, opts)
}

/** MediaWatcher publishes each completed cover under a new path. Only failures need a retry. */
internal class MediaCoverCache(
    private val maxDimensionPx: Int = MEDIA_COVER_MAX_DIMENSION_PX,
    private val scheduler: CoverDecodeScheduler = defaultCoverScheduler,
    private val decoder: (String, Int) -> Bitmap? = { source, max -> decodeSampledCover(source, max) },
    private val onDecoded: () -> Unit = {},
) {
    private val lock = Any()
    @Volatile private var path: String? = null
    @Volatile private var bitmap: Bitmap? = null
    private var generation = 0L
    private var pending = false
    private var retryAt = 0L
    private var attempts = 0
    private var gaveUp = false

    fun displayedFor(source: String?): Bitmap? = bitmap?.takeIf { source == path }

    fun read(source: String, now: Long = SystemClock.uptimeMillis()): Bitmap? {
        if (source.isEmpty()) return null
        val gen: Long
        synchronized(lock) {
            if (source == path) {
                bitmap?.let { return it }
                if (pending || gaveUp || now < retryAt) return null
                gen = generation
                pending = true
                retryAt = 0L
            } else {
                // A departing animation can still own the previous bitmap. Drop our reference
                // without recycling it, even when the new file is unreadable.
                path = source
                bitmap = null
                generation++
                gen = generation
                pending = true
                retryAt = 0L
                attempts = 0
                gaveUp = false
            }
        }
        scheduleDecode(source, gen, 0L)
        return bitmap
    }

    private fun scheduleDecode(source: String, gen: Long, delayMs: Long) {
        try {
            scheduler.schedule(delayMs) { decode(source, gen) }
        } catch (_: Exception) {
            synchronized(lock) {
                if (generation == gen && path == source) {
                    pending = false
                    retryAt = SystemClock.uptimeMillis() + MEDIA_COVER_RETRY_MS
                }
            }
        }
    }

    private fun decode(source: String, gen: Long) {
        synchronized(lock) {
            if (generation != gen || path != source) return
        }
        val decoded = try {
            decoder(source, maxDimensionPx)
        } catch (_: Throwable) {
            null
        }
        if (decoded != null) {
            var accepted = false
            synchronized(lock) {
                if (generation == gen && path == source) {
                    bitmap = decoded
                    pending = false
                    retryAt = 0L
                    gaveUp = false
                    accepted = true
                }
            }
            if (accepted) onDecoded() else runCatching { decoded.recycle() }
            return
        }
        synchronized(lock) {
            if (generation != gen || path != source) return
            attempts++
            if (attempts > MEDIA_COVER_MAX_RETRIES) {
                pending = false
                gaveUp = true
                return
            }
            retryAt = SystemClock.uptimeMillis() + MEDIA_COVER_RETRY_MS
        }
        scheduleDecode(source, gen, MEDIA_COVER_RETRY_MS)
    }
}
