package dev.kb896.aiusage.service

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import dev.kb896.aiusage.rear.NoticeShade
import dev.kb896.aiusage.rear.ShellNotices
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
        if (dev.kb896.aiusage.data.ConfigStore(context).load().matchFrontNotifications) dev.kb896.aiusage.rear.RearDialView.HISTORY_MATCHED_MAX else MAX
    private const val ICON_PX = 192

    private var items: List<NoticeShade.Item> = emptyList()

    /** The keys now on the back, newest first. */
    fun keys(): List<String> = items.map { it.key }
    private val icons = HashMap<String, ByteArray>()

    /**
     * The panel's list, whole: the one list there is. What the relay has handed over since is only
     * so that a banner has something to show before the panel has said it has it.
     */
    @Synchronized
    fun replace(context: Context, next: List<NoticeShade.Item>) {
        if (next == items) return
        items = next.take(most(context))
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
            val bmp = context.packageManager.getApplicationIcon(pkg).toBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            try {
                icons[pkg] = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            } finally {
                bmp.recycle()
            }
        }
    }

    /**
     * The panel is in always-on, as it last said (RearActivity.ACTION_MIRROR, heard by
     * UsagePollService): a notification then has no banner where always-on shows its own icons.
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
        Graph.of(context).bridge.setNotices(ShellNotices.encode(items, icons), pop)
    }
}
