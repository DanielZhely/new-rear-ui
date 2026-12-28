package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock

/** MediaWatcher publishes each completed cover under a new path. Only failures need a retry. */
internal class MediaCoverCache {
    private var path: String? = null
    private var bitmap: Bitmap? = null
    private var retryAt = 0L

    fun displayedFor(source: String?): Bitmap? = bitmap?.takeIf { source == path }

    fun read(source: String, now: Long = SystemClock.uptimeMillis()): Bitmap? {
        if (source.isEmpty()) return null
        if (source == path && (bitmap != null || now < retryAt)) return bitmap
        // A departing animation can still own the previous bitmap. Drop our reference
        // without recycling it, even when the new file is unreadable.
        path = source
        bitmap = try {
            BitmapFactory.decodeFile(source)
        } catch (_: Exception) {
            null
        }
        retryAt = now + 500L
        return bitmap
    }
}
