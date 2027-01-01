package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle

/**
 * The pinned apps as the shell's sheet needs them: package, label, icon, in grid order.
 * Sent from the main app as a [Bundle] ([toBundle]) and stored in the shell service as
 * received ([fromBundle]); icons stay compressed bytes (WebP, or PNG from an older app —
 * BitmapFactory reads either) until [icon] is first asked for, then are
 * decoded once and kept. Immutable except for that cache.
 */
class PortalAppsSnapshot(
    val packages: List<String>,
    val labels: List<String>,
    private val pngs: List<ByteArray?>,
    val pinnedCount: Int = 0,
    val onlySelected: Boolean = false,
) {
    private val decoded = arrayOfNulls<Bitmap>(packages.size)
    private val tried = BooleanArray(packages.size)

    val size get() = packages.size

    /** How many of [packages] the App Portal sheet shows: all of them, or only the pinned ones in Selected-only mode. */
    val visibleCount get() = if (onlySelected) pinnedCount.coerceIn(0, packages.size) else packages.size

    /** The icon at [i], or null if none came or it would not decode. */
    @Synchronized
    fun icon(i: Int): Bitmap? {
        if (i !in packages.indices) return null
        if (!tried[i]) {
            tried[i] = true
            decoded[i] = pngs[i]?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
        }
        return decoded[i]
    }

    fun toBundle(): Bundle = Bundle().apply {
        putStringArray(KEY_PACKAGES, packages.toTypedArray())
        putStringArray(KEY_LABELS, labels.toTypedArray())
        putInt(KEY_PINNED_COUNT, pinnedCount)
        putBoolean(KEY_ONLY_SELECTED, onlySelected)
        packages.forEachIndexed { i, pkg -> pngs[i]?.let { putByteArray(iconKey(pkg), it) } }
    }

    companion object {
        const val KEY_PACKAGES = "packages"
        const val KEY_LABELS = "labels"
        const val KEY_PINNED_COUNT = "pinned_count"
        const val KEY_ONLY_SELECTED = "only_selected"
        fun iconKey(pkg: String) = "icon:$pkg"

        /**
         * The most icon bytes one bundle carries: two bundles in flight at once (a reload on
         * the heels of the last) still fit the binder's half megabyte for oneway calls.
         */
        const val ICON_BUDGET = 360 * 1024

        /** [icons] in order while their sizes add up to no more than [budget]; every one after that null. */
        fun withinBudget(icons: List<ByteArray?>, budget: Int): List<ByteArray?> {
            var total = 0
            var full = false
            return icons.map { b ->
                if (b == null || full) return@map null
                if (total + b.size > budget) { full = true; return@map null }
                total += b.size
                b
            }
        }

        val EMPTY = PortalAppsSnapshot(emptyList(), emptyList(), emptyList())

        /**
         * From parallel lists, de-duplicated and capped at [PortalSheet.MAX_APPS]; a missing
         * label becomes the package name, a missing icon is null.
         */
        fun of(
            packages: List<String>,
            labels: List<String>,
            pngs: Map<String, ByteArray>,
            pinnedCount: Int = 0,
            onlySelected: Boolean = false,
        ): PortalAppsSnapshot {
            val first = LinkedHashMap<String, Int>()
            for ((i, pkg) in packages.withIndex()) {
                if (pkg.isBlank()) continue
                first.putIfAbsent(pkg, i)
                if (first.size == PortalSheet.MAX_APPS) break
            }
            val pkgs = first.keys.toList()
            return PortalAppsSnapshot(
                pkgs,
                first.map { (pkg, i) -> labels.getOrNull(i)?.trim()?.takeIf { it.isNotEmpty() }?.take(100) ?: pkg },
                pkgs.map { pngs[it] },
                first.values.count { it < pinnedCount },
                onlySelected,
            )
        }

        fun fromBundle(b: Bundle?): PortalAppsSnapshot {
            if (b == null) return EMPTY
            val pkgs = b.getStringArray(KEY_PACKAGES)?.toList() ?: return EMPTY
            val labels = b.getStringArray(KEY_LABELS)?.toList().orEmpty()
            val pinnedCount = b.getInt(KEY_PINNED_COUNT, 0)
            val onlySelected = b.getBoolean(KEY_ONLY_SELECTED, false)
            return of(
                pkgs, labels,
                pkgs.mapNotNull { p -> b.getByteArray(iconKey(p))?.let { p to it } }.toMap(),
                pinnedCount, onlySelected,
            )
        }
    }
}
