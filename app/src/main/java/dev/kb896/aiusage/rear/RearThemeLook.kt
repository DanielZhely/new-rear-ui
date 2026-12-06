package dev.kb896.aiusage.rear

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import androidx.core.content.ContextCompat
import dev.kb896.aiusage.Panel
import dev.kb896.aiusage.data.BackdropKind
import dev.kb896.aiusage.data.MaterialYouPalette
import dev.kb896.aiusage.data.PanelConfig
import dev.kb896.aiusage.data.PanelTheme
import dev.kb896.aiusage.data.StockConfig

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
                extrasColor = Panel.Palette.WORK,
                clockColor = 0xFFFFFFFF.toInt(),
                infoClockColor = 0xFFFFFFFF.toInt(),
                dateColor = Panel.Palette.FG,
                infoDateColor = Panel.Palette.FG,
                batteryColor = Panel.Palette.WORK,
                infoBatteryColor = Panel.Palette.WORK,
                weatherColor = Panel.Palette.FG,
                titleColor = Panel.Palette.WORK,
                cameraColor = null,
                cameraInfoColor = null,
                closeColor = Panel.Palette.WORK,
                closeInfoColor = null,
                notificationColor = Panel.Palette.WORK,
                notificationBg = null,
                mediaColor = null,
                mediaPlaybackColor = null,
                mediaVolumeColor = null,
                mediaButtonsColor = null,
                mediaTitleColor = null,
                mediaArtistColor = null,
                mediaLyricsColor = null,
                tableColor = null,
            )

            PanelTheme.GLASS -> config.copy(
                theme = PanelTheme.GLASS,
                backdropKind = BackdropKind.SHADER,
                shader = "bends",
                background = 0xFF0B0914.toInt(),
                shaderColor = 0xFF6D28D9.toInt(),
                shaderColor2 = 0xFF090814.toInt(),
                bends = config.bends.copy(color = 0xFFC26BFF.toInt()),
                stock = config.stock.copy(preset = "tint", tint = 0xFF2F6FEB.toInt()),
                metal = config.metal.copy(preset = "silver"),
                extrasColor = 0xFFD9C2FF.toInt(),
                clockColor = 0xFFFFFFFF.toInt(),
                infoClockColor = 0xFFFFFFFF.toInt(),
                dateColor = 0xFFE6DCFF.toInt(),
                infoDateColor = 0xFFE6DCFF.toInt(),
                batteryColor = 0xFFC26BFF.toInt(),
                infoBatteryColor = 0xFFC26BFF.toInt(),
                weatherColor = 0xFFDFD5FF.toInt(),
                titleColor = 0xFFC26BFF.toInt(),
                cameraColor = 0xFFFFFFFF.toInt(),
                cameraInfoColor = 0xFFFFFFFF.toInt(),
                closeColor = 0xFFC26BFF.toInt(),
                closeInfoColor = 0xFFC26BFF.toInt(),
                notificationColor = 0xFFD9C2FF.toInt(),
                notificationBg = null,
                mediaColor = 0xFFD9C2FF.toInt(),
                mediaPlaybackColor = 0xFFC26BFF.toInt(),
                mediaVolumeColor = 0xFF9F7AEA.toInt(),
                mediaButtonsColor = 0xFFFFFFFF.toInt(),
                mediaTitleColor = 0xFFFFFFFF.toInt(),
                mediaArtistColor = 0xFFD9C2FF.toInt(),
                mediaLyricsColor = 0xFFEADDFF.toInt(),
                tableColor = 0xFFFFFFFF.toInt(),
            )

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
                extrasColor = MIUIX_ACCENT,
                clockColor = 0xFFFFFFFF.toInt(),
                infoClockColor = 0xFFFFFFFF.toInt(),
                dateColor = 0xFFD0D6E2.toInt(),
                infoDateColor = 0xFFD0D6E2.toInt(),
                weatherColor = 0xFF7BB8FF.toInt(),
                batteryColor = 0xFFFFFFFF.toInt(),
                infoBatteryColor = 0xFFFFFFFF.toInt(),
                titleColor = MIUIX_ACCENT,
                cameraColor = 0xFFE8ECF4.toInt(),
                cameraInfoColor = 0xFFE8ECF4.toInt(),
                closeColor = MIUIX_ACCENT,
                closeInfoColor = MIUIX_ACCENT,
                notificationColor = MIUIX_ACCENT,
                notificationBg = MIUIX_CARD_FILL,
                mediaColor = MIUIX_ACCENT,
                mediaPlaybackColor = MIUIX_ACCENT,
                mediaVolumeColor = 0xFF4CA3FF.toInt(),
                mediaButtonsColor = 0xFFFFFFFF.toInt(),
                mediaTitleColor = 0xFFFFFFFF.toInt(),
                mediaArtistColor = MIUIX_ON_SURFACE_VARIANT,
                mediaLyricsColor = 0xFFD0D6E2.toInt(),
                tableColor = 0xFFFFFFFF.toInt(),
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
        PanelTheme.MIUIX -> 0xFF4CA3FF.toInt()
        else -> fallback
    }

    fun noticeBodyInk(theme: PanelTheme, palette: MaterialYouPalette, fallback: Int): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.onSurfaceVariant
        PanelTheme.MIUIX -> 0xFFC5C9D3.toInt()
        else -> fallback
    }

    fun cardBorder(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> (palette.outline and 0x00FFFFFF) or 0x70000000
        PanelTheme.MIUIX -> MIUIX_BORDER
        else -> 0
    }

    fun accent(theme: PanelTheme, palette: MaterialYouPalette): Int = when (theme) {
        PanelTheme.MATERIAL_YOU -> palette.primary
        PanelTheme.MIUIX -> MIUIX_ACCENT
        PanelTheme.GLASS -> 0xFFC26BFF.toInt()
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
        PanelTheme.MIUIX -> MIUIX_ON_SURFACE
        else -> tint
    }

    fun tileCorner(theme: PanelTheme): Float = when (theme) {
        PanelTheme.MATERIAL_YOU -> 0.34f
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

    fun drawModernCard(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        fill: Int,
        border: Int,
        paint: Paint,
        alpha: Float = 1f,
    ) {
        val path = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        drawModernCard(canvas, path, fill, border, paint, alpha)
    }
}
