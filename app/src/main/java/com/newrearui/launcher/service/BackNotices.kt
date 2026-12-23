package com.newrearui.launcher.service

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import com.newrearui.launcher.rear.NoticeShade
import com.newrearui.launcher.rear.ShellNotices
import java.io.ByteArrayOutputStream

/**
 * The notifications the shell's list over a guest shows (ShellNotices), kept in the app's process
 * and handed over whole with every change: the relay's picks, as they reach the panel. In memory
 * only, like the panel's own, and no more than [MAX].
 */
object BackNotices {
    private const val MAX = 12

    /** The most kept: [MAX], or with Match the front notifications on as many as the panel keeps then (RearDialView.HISTORY_MATCHED_MAX). */
    private fun most(context: Context): Int =
        if (com.newrearui.launcher.data.ConfigStore(context).load().matchFrontNotifications) com.newrearui.launcher.rear.RearDialView.HISTORY_MATCHED_MAX else MAX
    private const val ICON_PX = 96
    private const val MAX_TOTAL_ICON_BYTES = 200 * 1024

    private var items: List<NoticeShade.Item> = emptyList()

    /** The keys now on the back, newest first. */
    @Synchronized
    fun keys(): List<String> = items.map { it.key }
    private val icons = HashMap<String, ByteArray>()

    /**
     * The panel's list, whole: the one list there is. What the relay has handed over since is only
     * so that a banner has something to show before the panel has said it has it.
     */
    @Synchronized
    fun replace(context: Context, next: List<NoticeShade.Item>) {
        val capped = next.take(most(context))
        if (capped == items) return
        items = capped
        for (item in items) loadIcon(context, item.pkg)
        send(context, "")
    }

    private fun loadIcon(context: Context, pkg: String) {
        if (pkg in icons) return
        if (icons.size >= 32) {
            val active = items.mapTo(HashSet()) { it.pkg }
            icons.keys.retainAll(active)
            if (icons.size >= 32) icons.clear()
        }
        runCatching {
            val drawable = context.packageManager.getApplicationIcon(pkg)
            val borrowed = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            val bmp = drawable.toBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            try {
                val format = if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                icons[pkg] = ByteArrayOutputStream().also { bmp.compress(format, 75, it) }.toByteArray()
            } finally {
                if (bmp !== borrowed) bmp.recycle()
            }
        }
    }

    /**
     * The panel is in always-on, as it last said (RearActivity.ACTION_MIRROR, heard by
     * RearPanelService): a notification then has no banner where always-on shows its own icons.
     */
    @Volatile var panelAod = false

    /** One that has just arrived, newest first, with its banner — or with none, [quiet]. */
    @Synchronized
    fun posted(context: Context, item: NoticeShade.Item, quiet: Boolean = false) {
        items = (listOf(item) + items.filter { it.key != item.key }).take(most(context))
        loadIcon(context, item.pkg)
        send(context, if (quiet) "" else item.key)
    }

    private fun matchesKey(itemKey: String, sbnKey: String): Boolean =
        itemKey == sbnKey || itemKey.startsWith("$sbnKey\u0000")

    @Synchronized
    fun removed(context: Context, key: String) {
        val next = items.filter { !matchesKey(it.key, key) }
        if (next.size == items.size) return
        items = next
        send(context, "")
    }

    /** Only these are on the front now. */
    @Synchronized
    fun keep(context: Context, keys: Set<String>) {
        val next = items.filter { item -> keys.any { matchesKey(item.key, it) } }
        if (next.size == items.size) return
        items = next
        send(context, "")
    }

    private fun send(context: Context, pop: String) {
        val activePkgs = items.mapTo(LinkedHashSet()) { it.pkg }
        val activeIcons = HashMap<String, ByteArray>(activePkgs.size)
        var totalBytes = 0
        for (pkg in activePkgs) {
            val bytes = icons[pkg] ?: continue
            if (totalBytes + bytes.size > MAX_TOTAL_ICON_BYTES) continue
            activeIcons[pkg] = bytes
            totalBytes += bytes.size
        }
        Graph.of(context).bridge.setNotices(ShellNotices.encode(items, activeIcons), pop)
    }
}
