package com.newrearui.launcher.rear

/** Matches the screenshot's bin button to its save, even when saves finish out of order. */
internal class LatestCapture<T> {
    private var sequence = 0L
    private var latest = 0L
    private var saved: T? = null
    private val pending = HashSet<Long>()
    private val binned = HashSet<Long>()

    @Synchronized fun begin(): Long {
        latest = ++sequence
        saved = null
        pending += latest
        return latest
    }

    @Synchronized fun bin(): T? {
        val result = saved
        saved = null
        if (result == null && latest in pending) binned += latest
        return result
    }

    /** True means this particular capture was binned while its save was pending. */
    @Synchronized fun complete(id: Long, item: T): Boolean {
        pending -= id
        val remove = binned.remove(id)
        if (id == latest) saved = if (remove) null else item
        return remove
    }

    @Synchronized fun failed(id: Long) {
        pending -= id
        binned -= id
        if (id == latest) saved = null
    }
}
