package com.newrearui.launcher.service

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Log
import androidx.core.graphics.drawable.toBitmap
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.rear.PortalAppsSnapshot
import com.newrearui.launcher.rear.PortalSheet
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loads the pinned apps' labels and icons in the main app's process and hands them to
 * [send] (the shell service's setPortalApps, via the bridge). Everything runs on one
 * background thread; [refresh] is cheap enough to call on every config write, because a
 * load that would equal the last one sent (same apps, same install times, same language) sends nothing.
 * The bridge re-sends the last bundle itself when the shell service reconnects. A send that
 * failed ([send] false: a oneway call too big for the binder's room just then) is not
 * counted as sent, and is tried again after [RETRY_MS].
 */
class PortalAppsLoader(private val context: Context, private val send: (android.os.Bundle) -> Boolean) {

    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "portal-apps").apply { isDaemon = true } }
    private var lastSignature: List<String>? = null
    /** A retry is waiting. On the worker. */
    private var retrying = false
    private val queued = AtomicBoolean()
    private var sentVersions = emptyMap<String, Long>()
    private var sentLocale = ""
    private var sentLabels = emptyMap<String, String>()
    private var sentIcons = emptyMap<String, ByteArray>()

    fun refresh() {
        if (!queued.compareAndSet(false, true)) return
        runCatching {
            worker.execute {
                queued.set(false)
                runCatching { load() }.onFailure { Log.w(TAG, "load: ${it.message}") }
            }
        }.onFailure { queued.set(false) }
    }

    fun stop() { worker.shutdownNow() }

    private fun load() {
        val pm = context.packageManager
        val cfg = ConfigStore(context).load()
        val pinned = cfg.portalApps
        val onlySelected = cfg.portalOnlySelected
        val infos = shown(pm, pinned, onlySelected = false)
        val shown = infos.map { it.first }
        val pinnedSet = pinned.toSet()
        val pinnedCount = infos.takeWhile { it.first in pinnedSet }.size
        // The locale too: the labels are in the language they were loaded in.
        val locale = context.resources.configuration.locales.toLanguageTags()
        val versions = shown.associateWith { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0).lastUpdateTime }.getOrDefault(0L)
        }
        val signature = listOf(locale, "only=$onlySelected", "pinned=$pinnedCount") +
            versions.map { (pkg, version) -> "$pkg@$version" }
        if (signature == lastSignature) return
        // A pin or reorder usually changes only the order. Reuse the compressed bytes
        // when the same packages, versions and locale are still on screen.
        val reorder = versions == sentVersions && locale == sentLocale
        val labels: Map<String, String>
        val bytes: Map<String, ByteArray>
        if (reorder) {
            labels = sentLabels
            bytes = sentIcons
        } else {
            val read = read(pm, infos)
            labels = read.associate { it.pkg to it.label }
            val bitmaps = read.map { it.icon }
            val icons = try {
                encodeIcons(bitmaps) ?: return
            } finally {
                bitmaps.forEach { it?.recycle() }
            }
            bytes = shown.indices.mapNotNull { i -> icons[i]?.let { shown[i] to it } }.toMap()
        }
        if (worker.isShutdown || queued.get()) return
        val ordered = shown.map { labels[it] ?: it }
        if (send(PortalAppsSnapshot.of(shown, ordered, bytes, pinnedCount, onlySelected).toBundle())) {
            lastSignature = signature
            sentVersions = versions
            sentLocale = locale
            sentLabels = labels
            sentIcons = bytes
        } else if (!retrying) {
            retrying = true
            runCatching {
                worker.schedule({ retrying = false; runCatching { load() }.onFailure { Log.w(TAG, "load: ${it.message}") } }, RETRY_MS, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun encodeIcons(bitmaps: List<Bitmap?>): List<ByteArray?>? {
        // The drawer can hold 300 apps. Reduce resolution for the whole grid before
        // dropping any icons, preserving the aspect ratio of non-square artwork.
        val budget = PortalAppsSnapshot.ICON_BUDGET
        var side = ICON_PX
        while (true) {
            val encoded = bitmaps.map { bmp ->
                if (worker.isShutdown || queued.get()) return null
                bmp?.let { encode(it, side) }
            }
            val used = encoded.sumOf { it?.size ?: 0 }
            if (used <= budget) return encoded
            if (side == MIN_ICON_PX) return PortalAppsSnapshot.withinBudget(encoded, budget)
            side = (side * kotlin.math.sqrt(budget.toDouble() / used) * 0.9).toInt().coerceAtLeast(MIN_ICON_PX)
        }
    }

    private fun encode(bmp: Bitmap, side: Int): ByteArray? = runCatching {
        val scale = side.toFloat() / maxOf(bmp.width, bmp.height)
        val scaled = if (scale >= 1f) bmp else Bitmap.createScaledBitmap(
            bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true,
        )
        try {
            val out = ByteArrayOutputStream()
            val quality = if (side == ICON_PX) QUALITY else QUALITY_TIGHT
            if (scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out)) out.toByteArray() else null
        } finally {
            if (scaled !== bmp) scaled.recycle()
        }
    }.getOrNull()

    /** A pinned app as the sheet shows it: its [label] and its [icon] at [ICON_PX] square. */
    class Shown(val pkg: String, val label: String, val icon: Bitmap?)

    companion object {
        private const val TAG = "PortalApps"
        private const val ICON_PX = 160
        private const val MIN_ICON_PX = 32

        /**
         * Returns pinned apps first (in pinned order), followed by every other launchable app
         * installed on the phone sorted alphabetically by label (unless [onlySelected] is true),
         * capped at [PortalSheet.MAX_APPS].
         */
        fun shown(pm: PackageManager, pinned: List<String>, onlySelected: Boolean = false): List<Pair<String, ApplicationInfo>> {
            val launcherIntent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            val allLaunchable = runCatching {
                pm.queryIntentActivities(launcherIntent, 0)
            }.getOrDefault(emptyList())
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg.startsWith("com.newrearui.launcher")) return@mapNotNull null
                    val appInfo = ri.activityInfo.applicationInfo ?: return@mapNotNull null
                    pkg to appInfo
                }
                .distinctBy { it.first }
                .toMap()

            val pinnedInfos = pinned.mapNotNull { pkg ->
                (allLaunchable[pkg] ?: runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull())
                    ?.let { pkg to it }
            }
            if (onlySelected) {
                return pinnedInfos.take(PortalSheet.MAX_APPS)
            }
            val pinnedSet = pinnedInfos.map { it.first }.toSet()
            val rest = allLaunchable.entries
                .filter { it.key !in pinnedSet }
                .map { entry -> entry to runCatching { entry.value.loadLabel(pm).toString() }.getOrDefault(entry.key).lowercase() }
                .sortedBy { it.second }
                .map { (entry, _) -> entry.key to entry.value }
            return (pinnedInfos + rest).take(PortalSheet.MAX_APPS)
        }

        /** The labels and icons of [apps] (from [shown]), in their order; a label that will not load is the package. */
        fun read(pm: PackageManager, apps: List<Pair<String, ApplicationInfo>>): List<Shown> = apps.map { (pkg, info) ->
            Shown(
                pkg,
                runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg),
                runCatching {
                    val d = pm.getApplicationIcon(pkg)
                    val iw = d.intrinsicWidth
                    val ih = d.intrinsicHeight
                    val bitmap = if (iw > 0 && ih > 0 && iw != ih) {
                        val scale = ICON_PX.toFloat() / maxOf(iw, ih)
                        d.toBitmap((iw * scale).toInt().coerceAtLeast(1), (ih * scale).toInt().coerceAtLeast(1))
                    } else {
                        d.toBitmap(ICON_PX, ICON_PX)
                    }
                    // toBitmap can return a BitmapDrawable's backing bitmap. PackageManager
                    // may also be using that bitmap in the picker when the worker recycles it.
                    if (bitmap === (d as? android.graphics.drawable.BitmapDrawable)?.bitmap) {
                        bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    } else bitmap
                }.getOrNull(),
            )
        }

        private const val QUALITY = 88
        private const val QUALITY_TIGHT = 68
        /** After a failed send, the next try. */
        private const val RETRY_MS = 5_000L
    }
}
