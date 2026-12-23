package com.newrearui.launcher.data

import kotlinx.serialization.Serializable

/**
 * The rear panel's theme family. Classic is retained only as a legacy stored value and is
 * migrated to [GLASS] when a config is read.
 */
@Serializable
enum class PanelTheme {
    /** Legacy Classic value; [PanelConfig.decode] migrates it to [GLASS]. */
    ORIGINAL,

    /** Stock glass: Outfit type, rounded vector glyphs, Liquid Glass AGSL refraction. */
    GLASS,

    /** Material You: tonal M3 pill/rounded containers driven by wallpaper or preset palettes. */
    MATERIAL_YOU,

    /** MiuiX: HyperOS dark squircle surfaces, subtle hairline rims, and MiuiX blue accents. */
    MIUIX,
    ;

    /** Whether Liquid Glass AGSL refraction is active. */
    val isGlass: Boolean get() = this == GLASS

    val isMaterialYou: Boolean get() = this == MATERIAL_YOU

    val isMiuix: Boolean get() = this == MIUIX

    /** Tonal / squircle card themes without Liquid Glass shader overhead. */
    val isModernFlat: Boolean get() = this == MATERIAL_YOU || this == MIUIX

    /** Built-in stock themes shipped originally. */
    val isStock: Boolean get() = this == ORIGINAL || this == GLASS

    /** Whether glyphs use smooth vector outlines rather than pixel rectangles. */
    val usesVectorIcons: Boolean get() = this != ORIGINAL

    fun label(): String = when (this) {
        ORIGINAL -> "Stock · Classic"
        GLASS -> "Stock · Glass"
        MATERIAL_YOU -> "Material You"
        MIUIX -> "HyperOS"
    }
}

/**
 * Tonal color roles for the rear [PanelTheme.MATERIAL_YOU] theme. Carried inside [PanelConfig]
 * so the `:rear` process and Shizuku shell process render identical wallpaper colors.
 */
@Serializable
data class MaterialYouPalette(
    val primary: Int = 0xFFD0BCFF.toInt(),
    val onPrimary: Int = 0xFF381E72.toInt(),
    val primaryContainer: Int = 0xFF4F378B.toInt(),
    val onPrimaryContainer: Int = 0xFFEADDFF.toInt(),
    val surface: Int = 0xFF141218.toInt(),
    val surfaceContainer: Int = 0xFF232129.toInt(),
    val onSurface: Int = 0xFFE6E0E9.toInt(),
    val onSurfaceVariant: Int = 0xFFCAC4D0.toInt(),
    val outline: Int = 0xFF49454F.toInt(),
    val wallpaperPrimary: Int = 0xFF5B37B7.toInt(),
    val wallpaperSecondary: Int = 0xFF0D0A14.toInt(),
    val secondary: Int = 0xFFD5B8FF.toInt(),
    val clockColor: Int = 0xFFEADDFF.toInt(),
) {
    data class Preset(
        val id: String,
        val name: String,
        val palette: MaterialYouPalette,
    )

    companion object {
        const val DYNAMIC = "dynamic"
        const val CUSTOM = "custom"

        val LAVENDER = MaterialYouPalette(
            primary = 0xFFD0BCFF.toInt(),
            onPrimary = 0xFF381E72.toInt(),
            primaryContainer = 0xFF4F378B.toInt(),
            onPrimaryContainer = 0xFFEADDFF.toInt(),
            surface = 0xFF141218.toInt(),
            surfaceContainer = 0xFF232129.toInt(),
            onSurface = 0xFFE6E0E9.toInt(),
            onSurfaceVariant = 0xFFCAC4D0.toInt(),
            outline = 0xFF49454F.toInt(),
            wallpaperPrimary = 0xFF5B37B7.toInt(),
            wallpaperSecondary = 0xFF0D0A14.toInt(),
            secondary = 0xFFD5B8FF.toInt(),
            clockColor = 0xFFEADDFF.toInt(),
        )

        val OCEAN = MaterialYouPalette(
            primary = 0xFF9FCAFF.toInt(),
            onPrimary = 0xFF003258.toInt(),
            primaryContainer = 0xFF00497D.toInt(),
            onPrimaryContainer = 0xFFD1E4FF.toInt(),
            surface = 0xFF0D1219.toInt(),
            surfaceContainer = 0xFF1B222D.toInt(),
            onSurface = 0xFFE2E6EF.toInt(),
            onSurfaceVariant = 0xFFC0C7D5.toInt(),
            outline = 0xFF434B57.toInt(),
            wallpaperPrimary = 0xFF1759A8.toInt(),
            wallpaperSecondary = 0xFF060B14.toInt(),
            secondary = 0xFF8DD8FF.toInt(),
            clockColor = 0xFFD1E4FF.toInt(),
        )

        val TEAL = MaterialYouPalette(
            primary = 0xFF80D8DC.toInt(),
            onPrimary = 0xFF00363A.toInt(),
            primaryContainer = 0xFF004F54.toInt(),
            onPrimaryContainer = 0xFFBDF4F5.toInt(),
            surface = 0xFF0C1415.toInt(),
            surfaceContainer = 0xFF182426.toInt(),
            onSurface = 0xFFDFE7E8.toInt(),
            onSurfaceVariant = 0xFFBAC8C9.toInt(),
            outline = 0xFF3E4D4E.toInt(),
            wallpaperPrimary = 0xFF136F75.toInt(),
            wallpaperSecondary = 0xFF061012.toInt(),
            secondary = 0xFF9BE4C8.toInt(),
            clockColor = 0xFFBDF4F5.toInt(),
        )

        val SAGE = MaterialYouPalette(
            primary = 0xFFA6D3A0.toInt(),
            onPrimary = 0xFF113815.toInt(),
            primaryContainer = 0xFF294F2A.toInt(),
            onPrimaryContainer = 0xFFC2EFBA.toInt(),
            surface = 0xFF0E130F.toInt(),
            surfaceContainer = 0xFF1C241D.toInt(),
            onSurface = 0xFFE1E6DF.toInt(),
            onSurfaceVariant = 0xFFC0C9BE.toInt(),
            outline = 0xFF424B41.toInt(),
            wallpaperPrimary = 0xFF2D6E3E.toInt(),
            wallpaperSecondary = 0xFF071009.toInt(),
            secondary = 0xFFB8E3A8.toInt(),
            clockColor = 0xFFC8F2C2.toInt(),
        )

        val AMBER = MaterialYouPalette(
            primary = 0xFFFFCC7A.toInt(),
            onPrimary = 0xFF462A00.toInt(),
            primaryContainer = 0xFF653E00.toInt(),
            onPrimaryContainer = 0xFFFFE4B5.toInt(),
            surface = 0xFF16110B.toInt(),
            surfaceContainer = 0xFF251E15.toInt(),
            onSurface = 0xFFECE2D6.toInt(),
            onSurfaceVariant = 0xFFD4C5B4.toInt(),
            outline = 0xFF534536.toInt(),
            wallpaperPrimary = 0xFF9C5B10.toInt(),
            wallpaperSecondary = 0xFF120C06.toInt(),
            secondary = 0xFFFFD699.toInt(),
            clockColor = 0xFFFFE7BA.toInt(),
        )

        val CORAL = MaterialYouPalette(
            primary = 0xFFFFB59D.toInt(),
            onPrimary = 0xFF561F0D.toInt(),
            primaryContainer = 0xFF723521.toInt(),
            onPrimaryContainer = 0xFFFFDBD0.toInt(),
            surface = 0xFF18110F.toInt(),
            surfaceContainer = 0xFF271D1A.toInt(),
            onSurface = 0xFFEDE0DC.toInt(),
            onSurfaceVariant = 0xFFD8C2BC.toInt(),
            outline = 0xFF53433F.toInt(),
            wallpaperPrimary = 0xFFA64123.toInt(),
            wallpaperSecondary = 0xFF150A07.toInt(),
            secondary = 0xFFFFB89F.toInt(),
            clockColor = 0xFFFFE0D4.toInt(),
        )

        val ROSE = MaterialYouPalette(
            primary = 0xFFFFB1C8.toInt(),
            onPrimary = 0xFF5E1132.toInt(),
            primaryContainer = 0xFF7B2948.toInt(),
            onPrimaryContainer = 0xFFFFD9E2.toInt(),
            surface = 0xFF171114.toInt(),
            surfaceContainer = 0xFF251D21.toInt(),
            onSurface = 0xFFECE0E2.toInt(),
            onSurfaceVariant = 0xFFD5C2C6.toInt(),
            outline = 0xFF514347.toInt(),
            wallpaperPrimary = 0xFF9B2B55.toInt(),
            wallpaperSecondary = 0xFF14080D.toInt(),
            secondary = 0xFFFFAEC9.toInt(),
            clockColor = 0xFFFFD9E5.toInt(),
        )

        val DEFAULT = LAVENDER

        val PRESETS = listOf(
            Preset(DYNAMIC, "Wallpaper", LAVENDER),
            Preset("lavender", "Lavender", LAVENDER),
            Preset("ocean", "Ocean", OCEAN),
            Preset("teal", "Teal", TEAL),
            Preset("sage", "Sage", SAGE),
            Preset("amber", "Amber", AMBER),
            Preset("coral", "Coral", CORAL),
            Preset("rose", "Rose", ROSE),
        )

        fun presetFor(id: String): Preset = PRESETS.firstOrNull { it.id == id } ?: PRESETS[1]

        fun presetLabel(id: String): String =
            if (id == CUSTOM) "Custom" else PRESETS.firstOrNull { it.id == id }?.name ?: "Wallpaper"

        /** Generates a full dark Material You palette from any full-spectrum [seedColor]. */
        fun fromSeed(seedColor: Int): MaterialYouPalette {
            val opaque = seedColor or 0xFF000000.toInt()
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(opaque, hsv)
            val h = hsv[0]
            val s = hsv[1]
            val v = hsv[2]
            fun hsvColor(hue: Float, sat: Float, value: Float): Int =
                android.graphics.Color.HSVToColor(floatArrayOf(((hue % 360f) + 360f) % 360f, sat.coerceIn(0f, 1f), value.coerceIn(0f, 1f)))
            val onPrimaryContainer = hsvColor(h, (s * 0.45f).coerceIn(0.03f, 0.52f), 0.98f)
            return MaterialYouPalette(
                primary = hsvColor(h, (s * 0.72f).coerceIn(0.04f, 0.88f), v.coerceIn(0.78f, 0.96f)),
                onPrimary = hsvColor(h, (s * 0.85f).coerceIn(0.08f, 0.92f), 0.22f),
                primaryContainer = hsvColor(h, (s * 0.80f).coerceIn(0.06f, 0.90f), 0.52f),
                onPrimaryContainer = onPrimaryContainer,
                surface = hsvColor(h, (s * 0.35f).coerceIn(0.02f, 0.45f), 0.10f),
                surfaceContainer = hsvColor(h, (s * 0.35f).coerceIn(0.02f, 0.45f), 0.17f),
                onSurface = hsvColor(h, (s * 0.12f).coerceIn(0.01f, 0.16f), 0.95f),
                onSurfaceVariant = hsvColor(h, (s * 0.20f).coerceIn(0.02f, 0.24f), 0.84f),
                outline = hsvColor(h, (s * 0.32f).coerceIn(0.03f, 0.38f), 0.38f),
                wallpaperPrimary = opaque,
                wallpaperSecondary = hsvColor(h, (s * 0.82f).coerceIn(0.06f, 0.92f), 0.14f),
                secondary = hsvColor(h + 20f, (s * 0.62f).coerceIn(0.04f, 0.74f), 0.95f),
                clockColor = onPrimaryContainer,
            )
        }
    }
}
