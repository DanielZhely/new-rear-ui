package com.newrearui.launcher.rear

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import androidx.core.content.ContextCompat
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.BackdropKind
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme
import com.newrearui.launcher.data.StockConfig

/**
 * Shared rear-screen design tokens and shape helpers for [PanelTheme.MATERIAL_YOU] and
 * [PanelTheme.MIUIX] so RearDialView, ControlCenterPainter, NoticeCard, and PortalSheetPainter
 * paint cohesive surfaces, accents, and radii across every rear surface.
 */
object RearThemeLook {

    const val MIUIX_CARD_FILL = 0xFF1C1E24.toInt()
    const val MIUIX_SURFACE_ELEVATED = 0xCC2C2F38.toInt()
    const val MIUIX_ACCENT = 0xFF0D84FF.toInt()
    const val HYPEROS_YELLOW = 0xFFFF9F00.toInt()
    const val HYPEROS_RED = 0xFFFF3B30.toInt()
    const val HYPEROS_GREEN = 0xFF28CD41.toInt()
    const val MIUIX_ON_ACCENT = 0xFFFFFFFF.toInt()
    const val MIUIX_ON_SURFACE = 0xFFFFFFFF.toInt()
    const val MIUIX_ON_SURFACE_VARIANT = 0xFFB0B6C2.toInt()
    const val MIUIX_BORDER = 0x22FFFFFF
    const val MIUIX_TRACK = 0xFF2C2F38.toInt()
    const val MIUIX_BRIGHTNESS_FILL = 0xFFFFFFFF.toInt()

    private val wallpaperSeedCache = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > 16
    }

    /**
     * Identity of the file at [path] as it is on disk now. Fixed filenames (panel-background.png)
     * are overwritten in place when the user picks a new wallpaper, so a path alone is not a key.
     */
    internal fun fileStamp(path: String?): String {
        if (path.isNullOrEmpty()) return ""
        val f = java.io.File(path)
        return if (f.exists()) "${f.lastModified()}:${f.length()}" else "missing"
    }

    /** True when any visual wallpaper field differs between [a] and [b]. */
    fun hasWallpaperChanged(a: PanelConfig, b: PanelConfig): Boolean =
        a.effectiveBackdrop != b.effectiveBackdrop ||
            a.background != b.background ||
            a.backdrop.imagePath != b.backdrop.imagePath ||
            a.video.clipPath != b.video.clipPath ||
            a.shader != b.shader ||
            a.shaderColor != b.shaderColor ||
            a.shaderColor2 != b.shaderColor2 ||
            a.bends.color != b.bends.color ||
            a.stock != b.stock ||
            a.metal != b.metal

    /**
     * Extract a luminous Material You-style seed color from [config]'s active rear wallpaper
     * (Image, Video, Shader, or Color) for Glass opaqueness auto-tinting.
     */
    fun extractWallpaperGlassColor(context: Context, config: PanelConfig): Int {
        val rawSeed = when (config.effectiveBackdrop) {
            BackdropKind.IMAGE -> config.backdrop.imagePath?.let { extractBitmapSeed(it, isVideo = false) }
                ?: config.background
            BackdropKind.VIDEO -> config.video.clipPath?.let { extractBitmapSeed(it, isVideo = true) }
                ?: config.background
            BackdropKind.SHADER -> when (config.shader) {
                "bends" -> config.bends.color
                "metal" -> if (config.metal.preset == "tint") config.metal.tint else 0xFFD0D5DD.toInt()
                "stock" -> config.stock.resolvedTint
                else -> config.shaderColor
            }
            BackdropKind.COLOR -> {
                val c = config.background or (0xFF shl 24)
                val r = android.graphics.Color.red(c)
                val g = android.graphics.Color.green(c)
                val b = android.graphics.Color.blue(c)
                if (r < 14 && g < 14 && b < 14) 0xFFFFFFFF.toInt() else c
            }
        }
        return MaterialYouPalette.fromSeed(rawSeed).primary or (0xFF shl 24)
    }

    private fun extractBitmapSeed(path: String, isVideo: Boolean): Int? {
        val key = "$path|${fileStamp(path)}"
        synchronized(wallpaperSeedCache) {
            wallpaperSeedCache[key]?.let { return it }
        }
        val bmp = runCatching {
            if (isVideo) {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(path)
                    retriever.getFrameAtTime(0)?.let { frame ->
                        val scaled = android.graphics.Bitmap.createScaledBitmap(frame, 64, 64, true)
                        if (scaled !== frame) frame.recycle()
                        scaled
                    }
                } finally {
                    runCatching { retriever.release() }
                }
            } else {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(path, bounds)
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                var sample = 1
                while (maxDim / sample > 128) sample *= 2
                android.graphics.BitmapFactory.decodeFile(
                    path,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
                )
            }
        }.getOrNull() ?: return null

        return try {
            val extracted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val wp = android.app.WallpaperColors.fromBitmap(bmp)
                val p = wp.primaryColor.toArgb()
                val s = wp.secondaryColor?.toArgb()
                val luma = androidx.core.graphics.ColorUtils.calculateLuminance(p)
                if (luma < 0.08 && s != null) s else p
            } else {
                0xFFFFFFFF.toInt()
            }
            synchronized(wallpaperSeedCache) { wallpaperSeedCache[key] = extracted }
            extracted
        } finally {
            bmp.recycle()
        }
    }

    /** Resolve Android 12+ system Monet colors when [preset] is [MaterialYouPalette.DYNAMIC]. */
    fun resolveMaterialYou(
        context: Context,
        preset: String,
        customPalette: MaterialYouPalette = MaterialYouPalette.DEFAULT,
    ): MaterialYouPalette {
        if (preset == MaterialYouPalette.CUSTOM) return customPalette
        if (preset != MaterialYouPalette.DYNAMIC) return MaterialYouPalette.presetFor(preset).palette
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return MaterialYouPalette.DEFAULT
        return runCatching {
            val primary = ContextCompat.getColor(context, android.R.color.system_accent1_200)
            val onPrimary = ContextCompat.getColor(context, android.R.color.system_accent1_800)
            val primaryContainer = ContextCompat.getColor(context, android.R.color.system_accent1_700)
            val onPrimaryContainer = ContextCompat.getColor(context, android.R.color.system_accent1_100)
            val n900 = ContextCompat.getColor(context, android.R.color.system_neutral1_900)
            val n800 = ContextCompat.getColor(context, android.R.color.system_neutral1_800)
            val accent500 = ContextCompat.getColor(context, android.R.color.system_accent1_500)
            val accent900 = ContextCompat.getColor(context, android.R.color.system_accent1_900)
            val tertiary200 = ContextCompat.getColor(context, android.R.color.system_accent3_200)
            val surfaceContainer = RampColor.lerp(n900, n800, 0.55f)
            val onSurface = ContextCompat.getColor(context, android.R.color.system_neutral1_10)
            val onSurfaceVariant = ContextCompat.getColor(context, android.R.color.system_neutral2_200)
            val outline = ContextCompat.getColor(context, android.R.color.system_neutral2_700)
            MaterialYouPalette(
                primary = primary,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                surface = n900,
                surfaceContainer = surfaceContainer,
                onSurface = onSurface,
                onSurfaceVariant = onSurfaceVariant,
                outline = outline,
                wallpaperPrimary = accent500,
                wallpaperSecondary = RampColor.lerp(n900, accent900, 0.45f),
                secondary = tertiary200,
                clockColor = onPrimaryContainer,
            )
        }.getOrDefault(MaterialYouPalette.DEFAULT)
    }

    /** Apply a theme's colors; Material You recolors the current backdrop instead of replacing it. */
    fun applyThemePreset(
        context: Context,
        config: PanelConfig,
        theme: PanelTheme,
        materialYouPreset: String = config.materialYouPreset,
        customPalette: MaterialYouPalette = config.materialYouColors,
    ): PanelConfig {
        val palette = resolveMaterialYou(context, materialYouPreset, customPalette)
        return when (theme) {
            PanelTheme.ORIGINAL -> config.copy(
                theme = PanelTheme.ORIGINAL,
                backdropKind = BackdropKind.COLOR,
                background = Panel.Palette.BG,
                shader = "silk",
                shaderColor = 0xFF5B21B6.toInt(),
                shaderColor2 = 0xFF000000.toInt(),
                bends = config.bends.copy(color = Panel.Palette.WORK),
                stock = StockConfig(preset = "white"),
                metal = config.metal.copy(preset = "silver"),
                extrasColor = 0xFFFFFFFF.toInt(),
                clockColor = 0xFFFFFFFF.toInt(),
                infoClockColor = 0xFFFFFFFF.toInt(),
                dateColor = 0xFFFFFFFF.toInt(),
                infoDateColor = 0xFFFFFFFF.toInt(),
                batteryColor = 0xFFFFFFFF.toInt(),
                infoBatteryColor = 0xFFFFFFFF.toInt(),
                weatherColor = 0xFFFFFFFF.toInt(),
                titleColor = 0xFFFFFFFF.toInt(),
                cameraColor = 0xFFFFFFFF.toInt(),
                cameraInfoColor = 0xFFFFFFFF.toInt(),
                closeColor = Panel.Palette.WORK,
                closeInfoColor = null,
                notificationColor = 0xFFFFFFFF.toInt(),
                notificationBodyColor = null,
                notificationBg = null,
                mediaColor = 0xFFFFFFFF.toInt(),
                mediaPlaybackColor = null,
                mediaVolumeColor = null,
                mediaButtonsColor = null,
                mediaTitleColor = null,
                mediaArtistColor = null,
                mediaLyricsColor = null,
                tableColor = null,
                portalTextColor = 0xFFFFFFFF.toInt(),
                lockTextColor = null,
            )

            PanelTheme.GLASS -> {
                val updated = config.copy(
                    theme = PanelTheme.GLASS,
                    backdropKind = BackdropKind.SHADER,
                    shader = "bends",
                    background = 0xFF0B0914.toInt(),
                    shaderColor = 0xFF6D28D9.toInt(),
                    shaderColor2 = 0xFF090814.toInt(),
                    bends = config.bends.copy(color = 0xFFC26BFF.toInt()),
                    stock = config.stock.copy(preset = "tint", tint = 0xFF2F6FEB.toInt()),
                    metal = config.metal.copy(preset = "silver"),
                    extrasColor = 0xFFFFFFFF.toInt(),
                    clockColor = 0xFFFFFFFF.toInt(),
                    infoClockColor = 0xFFFFFFFF.toInt(),
                    dateColor = 0xFFFFFFFF.toInt(),
                    infoDateColor = 0xFFFFFFFF.toInt(),
                    batteryColor = 0xFFFFFFFF.toInt(),
                    infoBatteryColor = 0xFFFFFFFF.toInt(),
                    weatherColor = 0xFFFFFFFF.toInt(),
                    titleColor = 0xFFFFFFFF.toInt(),
                    cameraColor = 0xFFFFFFFF.toInt(),
                    cameraInfoColor = 0xFFFFFFFF.toInt(),
                    closeColor = GlassControlColors.ACTION,
                    closeInfoColor = GlassControlColors.INFO,
                    notificationColor = 0xFFFFFFFF.toInt(),
                    notificationBodyColor = 0xE6FFFFFF.toInt(),
                    notificationBg = null,
                    mediaColor = 0xFFFFFFFF.toInt(),
                    mediaPlaybackColor = GlassControlColors.DPI,
                    mediaVolumeColor = GlassControlColors.WIDTH,
                    mediaButtonsColor = 0xFFFFFFFF.toInt(),
                    mediaTitleColor = 0xFFFFFFFF.toInt(),
                    mediaArtistColor = 0xFFE6E6E6.toInt(),
                    mediaLyricsColor = 0xFFFFFFFF.toInt(),
                    tableColor = 0xFFFFFFFF.toInt(),
                    portalTextColor = 0xFFFFFFFF.toInt(),
                    lockTextColor = null,
                )
                updated.copy(
                    glassWallpaperAuto = true,
                    glassWallpaperOpaqueColor = extractWallpaperGlassColor(context, updated),
                )
            }

            PanelTheme.MATERIAL_YOU -> {
                config.copy(
                    theme = PanelTheme.MATERIAL_YOU,
                    materialYouPreset = materialYouPreset,
                    materialYouColors = palette,
                    background = palette.surface,
                    shaderColor = palette.wallpaperPrimary,
                    shaderColor2 = palette.wallpaperSecondary,
                    bends = config.bends.copy(color = palette.primary),
                    stock = config.stock.copy(preset = "tint", tint = palette.wallpaperPrimary),
                    metal = config.metal.copy(
                        preset = "tint",
                        tint = (palette.primary and 0x00FFFFFF) or 0xCC000000.toInt(),
                    ),
                    extrasColor = palette.primary,
                    clockColor = palette.clockColor,
                    infoClockColor = palette.clockColor,
                    dateColor = palette.onPrimaryContainer,
                    infoDateColor = palette.onPrimaryContainer,
                    weatherColor = palette.secondary,
                    batteryColor = palette.onPrimaryContainer,
                    infoBatteryColor = palette.onPrimaryContainer,
                    titleColor = palette.primary,
                    cameraColor = palette.onPrimaryContainer,
                    cameraInfoColor = palette.onPrimaryContainer,
                    closeColor = palette.primary,
                    closeInfoColor = palette.primary,
                    notificationColor = palette.primary,
                    notificationBg = palette.surfaceContainer,
                    mediaColor = palette.primary,
                    mediaPlaybackColor = palette.primary,
                    mediaVolumeColor = palette.secondary,
                    mediaButtonsColor = palette.onPrimaryContainer,
                    mediaTitleColor = palette.onSurface,
                    mediaArtistColor = palette.onSurfaceVariant,
                    mediaLyricsColor = palette.clockColor,
                    tableColor = palette.clockColor,
                    notificationBodyColor = palette.onSurfaceVariant,
                    portalTextColor = palette.onSurface,
                    lockTextColor = null,
                )
            }

            PanelTheme.MIUIX -> config.copy(
                theme = PanelTheme.MIUIX,
                backdropKind = BackdropKind.SHADER,
                shader = "silk",
                background = 0xFF07090E.toInt(),
                shaderColor = 0xFF0D6EFD.toInt(),
                shaderColor2 = 0xFF05080F.toInt(),
                bends = config.bends.copy(color = MIUIX_ACCENT),
                stock = config.stock.copy(preset = "tint", tint = 0xFF2F6FEB.toInt()),
                metal = config.metal.copy(
                    preset = "tint",
                    tint = (MIUIX_ACCENT and 0x00FFFFFF) or 0xCC000000.toInt(),
                ),
                extrasColor = 0xFFFFFFFF.toInt(),
                clockColor = 0xFFFFFFFF.toInt(),
                infoClockColor = 0xFFFFFFFF.toInt(),
                dateColor = 0xFFFFFFFF.toInt(),
                infoDateColor = 0xFFFFFFFF.toInt(),
                weatherColor = 0xFFFFFFFF.toInt(),
                batteryColor = 0xFFFFFFFF.toInt(),
                infoBatteryColor = 0xFFFFFFFF.toInt(),
                titleColor = 0xFFFFFFFF.toInt(),
                cameraColor = 0xFFFFFFFF.toInt(),
                cameraInfoColor = 0xFFFFFFFF.toInt(),
                closeColor = MIUIX_ACCENT,
                closeInfoColor = MIUIX_ACCENT,
                notificationColor = 0xFFFFFFFF.toInt(),
                notificationBodyColor = 0xFFE0E0E0.toInt(),
                notificationBg = MIUIX_CARD_FILL,
                mediaColor = 0xFFFFFFFF.toInt(),
                mediaPlaybackColor = MIUIX_ACCENT,
                mediaVolumeColor = 0xFF4CA3FF.toInt(),
                mediaButtonsColor = 0xFFFFFFFF.toInt(),
                mediaTitleColor = 0xFFFFFFFF.toInt(),
                mediaArtistColor = 0xFFD8DCE6.toInt(),
                mediaLyricsColor = 0xFFFFFFFF.toInt(),
                tableColor = 0xFFFFFFFF.toInt(),
                portalTextColor = 0xFFFFFFFF.toInt(),
                lockTextColor = null,
            )
        }
    }

    fun cardFill(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.surfaceContainer
        PanelTheme.MIUIX -> MIUIX_CARD_FILL
        else -> Panel.Palette.BG
    }

    /** Tonal card surface for Material You / MiuiX notifications — visibly tinted yet high contrast. */
    fun noticeCardFill(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> {
            val blended = RampColor.lerp(palette.surfaceContainer, palette.primaryContainer, 0.34f)
            (blended and 0x00FFFFFF) or 0xF2000000.toInt()
        }
        PanelTheme.MIUIX -> (MIUIX_CARD_FILL and 0x00FFFFFF) or 0xF5000000.toInt()
        else -> Panel.Palette.BG
    }

    fun noticeCardBorder(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> (palette.primary and 0x00FFFFFF) or 0x48000000
        PanelTheme.MIUIX -> MIUIX_BORDER
        else -> 0
    }

    fun noticeAppTint(theme: PanelTheme, palette: MaterialYouPalette, fallback: Int): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.primary
        PanelTheme.MIUIX -> fallback
        else -> fallback
    }

    fun noticeBodyInk(theme: PanelTheme, palette: MaterialYouPalette, fallback: Int, bodyOverride: Int? = null): Int {
        if (bodyOverride != null) return bodyOverride
        return when (theme) {
            PanelTheme.MATERIAL_YOU -> palette.onSurfaceVariant
            PanelTheme.MIUIX -> 0xFFE0E0E0.toInt()
            else -> 0xE6FFFFFF.toInt().let { if ((fallback and 0x00FFFFFF) == 0x00FFFFFF) it else fallback }
        }
    }

    fun cardBorder(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> (palette.outline and 0x00FFFFFF) or 0x70000000
        PanelTheme.MIUIX -> MIUIX_BORDER
        else -> 0
    }

    fun accent(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.primary
        PanelTheme.MIUIX -> MIUIX_ACCENT
        PanelTheme.GLASS -> GlassControlColors.ACTION
        PanelTheme.ORIGINAL -> Panel.Palette.WORK
    }

    fun onAccent(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.onPrimary
        PanelTheme.MIUIX -> MIUIX_ON_ACCENT
        else -> Panel.Palette.BG
    }

    fun tileOnFill(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.primaryContainer
        PanelTheme.MIUIX -> 0xFFFFFFFF.toInt()
        else -> 0xFFFFFFFF.toInt()
    }

    fun tileOnInk(theme: PanelTheme, palette: MaterialYouPalette, tileIndex: Int = -1): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.onPrimaryContainer
        PanelTheme.MIUIX -> when (tileIndex) {
            0, ControlCenterLayout.RECORD -> HYPEROS_RED
            2 -> HYPEROS_GREEN
            ControlCenterLayout.AUTO -> HYPEROS_YELLOW
            else -> MIUIX_ACCENT
        }
        else -> Panel.Palette.BG
    }

    fun tileOffFill(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.surfaceContainer
        PanelTheme.MIUIX -> MIUIX_SURFACE_ELEVATED
        else -> 0
    }

    fun tileOffInk(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.onSurfaceVariant
        PanelTheme.MIUIX -> MIUIX_ON_SURFACE
        else -> 0xFFFFFFFF.toInt()
    }

    fun onSurface(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.onSurface
        PanelTheme.MIUIX -> MIUIX_ON_SURFACE
        else -> 0xFFFFFFFF.toInt()
    }

    fun onSurfaceVariant(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.onSurfaceVariant
        PanelTheme.MIUIX -> MIUIX_ON_SURFACE_VARIANT
        else -> Panel.Palette.DIM
    }

    fun trackColor(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.outline
        PanelTheme.MIUIX -> MIUIX_TRACK
        PanelTheme.GLASS -> 0x5C787880
        PanelTheme.ORIGINAL -> Panel.Palette.TRACK
    }

    fun brightnessFill(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.primary
        PanelTheme.MIUIX -> MIUIX_BRIGHTNESS_FILL
        else -> 0xFFFFFFFF.toInt()
    }

    fun brightnessSunInside(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.onPrimary
        PanelTheme.MIUIX -> HYPEROS_YELLOW
        else -> 0xCC000000.toInt()
    }

    fun brightnessSunOutside(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.onSurface
        PanelTheme.MIUIX -> HYPEROS_YELLOW
        else -> 0xE6FFFFFF.toInt()
    }

    fun noticeRadius(theme: PanelTheme): Float = when (theme) {
        PanelTheme.MATERIAL_YOU -> 26f
        PanelTheme.MIUIX -> 24f
        PanelTheme.GLASS -> NoticeCard.RADIUS
        PanelTheme.ORIGINAL -> 0f
    }

    fun noticeText(theme: PanelTheme, palette: MaterialYouPalette, tint: Int): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.onSurface
        PanelTheme.MIUIX -> tint
        else -> tint
    }

    fun tileCorner(theme: PanelTheme): Float = when (theme) {
        PanelTheme.MATERIAL_YOU -> 0.40f
        PanelTheme.MIUIX -> 0.50f
        else -> CcButton.CORNER
    }

    /** Draw a tonal flat card with optional hairline border for [PanelTheme.MATERIAL_YOU] / [PanelTheme.MIUIX]. */
    fun drawModernCard(
        canvas: Canvas,
        shape: Path,
        fill: Int,
        border: Int,
        paint: Paint,
        alpha: Float = 1f,
    ) {
        val a = (255 * alpha).toInt().coerceIn(0, 255)
        if (a <= 0) return
        val savedShader = paint.shader
        val savedStyle = paint.style
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = (fill and 0x00FFFFFF) or ((((fill ushr 24) and 0xFF) * alpha).toInt().coerceIn(0, 255) shl 24)
        canvas.drawPath(shape, paint)
        val ba = ((border ushr 24) and 0xFF)
        if (ba > 0) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.4f
            paint.color = (border and 0x00FFFFFF) or ((ba * alpha).toInt().coerceIn(0, 255) shl 24)
            canvas.drawPath(shape, paint)
        }
        paint.style = savedStyle
        paint.shader = savedShader
    }

    private val modernPath = ThreadLocal.withInitial { Path() }

    fun drawModernCard(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        fill: Int,
        border: Int,
        paint: Paint,
        alpha: Float = 1f,
    ) {
        val path = modernPath.get()!!
        path.rewind()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        drawModernCard(canvas, path, fill, border, paint, alpha)
    }
}
