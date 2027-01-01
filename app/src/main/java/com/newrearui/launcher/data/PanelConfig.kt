package com.newrearui.launcher.data

import com.newrearui.launcher.Panel
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

private fun Float.coerceFiniteIn(min: Float, max: Float, fallback: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

private const val TITLE_LIMIT = 64
private const val WEATHER_PLACE_LIMIT = 40
private const val WEATHER_PLACE_LABEL_LIMIT = 120
private const val TEMPERATURE_UNIT_LIMIT = 16
private const val MATERIAL_YOU_PRESET_LIMIT = 64
private const val PACKAGE_NAME_LIMIT = 255
private const val GLASS_ELEMENT_KEY_LIMIT = 64
private const val ART_PATH_LIMIT = 2048
private const val FONT_NAME_LIMIT = 64
private const val FONT_BUNDLED_LIMIT = 32
private const val FONT_PATH_LIMIT = 1024
private const val FONT_FILES_LIMIT = 32
private const val FONT_INDEX_LIMIT = 1024
private const val FONT_WEIGHT_MIN = 1
private const val FONT_WEIGHT_MAX = 1000

private fun ClockLayout.sanitizedFinite(): ClockLayout = copy(
    clockFace = when (clockFace) {
        in PanelConfig.CLOCK_FACES -> clockFace
        "analog" -> PanelConfig.FACE_DIAL
        "tall_stack", "poster" -> PanelConfig.FACE_DUAL
        "classic" -> PanelConfig.FACE_DIGITAL
        else -> PanelConfig.FACE_DIGITAL
    },
    aodClockFace = aodClockFace?.let {
        when (it) {
            in PanelConfig.CLOCK_FACES -> it
            "analog" -> PanelConfig.FACE_DIAL
            "tall_stack", "poster" -> PanelConfig.FACE_DUAL
            "classic" -> PanelConfig.FACE_DIGITAL
            else -> null
        }
    },
    verticalClockX = verticalClockX.coerceFiniteIn(0f, 1f, 0.5f),
    clockDualGlassOpacity = clockDualGlassOpacity.coerceFiniteIn(0.05f, 1f, 0.30f),
    clockScale = clockScale.coerceFiniteIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX, 1f),
    clockOffsetX = clockOffsetX.coerceFiniteIn(PanelConfig.CLOCK_OFFSET_X_MIN, PanelConfig.CLOCK_OFFSET_X_MAX, 0f),
    clockOffsetY = clockOffsetY.coerceFiniteIn(PanelConfig.CLOCK_OFFSET_Y_MIN, PanelConfig.CLOCK_OFFSET_Y_MAX, 0f),
    clockRotation = clockRotation.coerceFiniteIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX, 0f),
    batteryScale = batteryScale.coerceFiniteIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX, 1f),
    batteryOffsetX = batteryOffsetX.coerceFiniteIn(PanelConfig.BATTERY_OFFSET_X_MIN, PanelConfig.BATTERY_OFFSET_X_MAX, 0f),
    batteryOffsetY = batteryOffsetY.coerceFiniteIn(PanelConfig.BATTERY_OFFSET_Y_MIN, PanelConfig.BATTERY_OFFSET_Y_MAX, 0f),
    batteryRotation = batteryRotation.coerceFiniteIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX, 0f),
    batteryPctScale = batteryPctScale.coerceFiniteIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX, 1f),
    batteryPctOffsetX = batteryPctOffsetX.coerceFiniteIn(PanelConfig.BATTERY_PCT_OFFSET_X_MIN, PanelConfig.BATTERY_PCT_OFFSET_X_MAX, 0f),
    batteryPctOffsetY = batteryPctOffsetY.coerceFiniteIn(PanelConfig.BATTERY_PCT_OFFSET_Y_MIN, PanelConfig.BATTERY_PCT_OFFSET_Y_MAX, 0f),
    batteryPctRotation = batteryPctRotation.coerceFiniteIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX, 0f),
    dateScale = dateScale.coerceFiniteIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX, 1f),
    dateOffsetX = dateOffsetX.coerceFiniteIn(PanelConfig.DATE_OFFSET_X_MIN, PanelConfig.DATE_OFFSET_X_MAX, 0f),
    dateOffsetY = dateOffsetY.coerceFiniteIn(PanelConfig.DATE_OFFSET_Y_MIN, PanelConfig.DATE_OFFSET_Y_MAX, 0f),
    dateRotation = dateRotation.coerceFiniteIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX, 0f),
    cameraScale = cameraScale.coerceFiniteIn(PanelConfig.ELEMENT_SCALE_MIN, PanelConfig.ELEMENT_SCALE_MAX, 1f),
    cameraOffsetX = cameraOffsetX.coerceFiniteIn(PanelConfig.CAMERA_OFFSET_X_MIN, PanelConfig.CAMERA_OFFSET_X_MAX, 0f),
    cameraOffsetY = cameraOffsetY.coerceFiniteIn(PanelConfig.CAMERA_OFFSET_Y_MIN, PanelConfig.CAMERA_OFFSET_Y_MAX, 0f),
    cameraRotation = cameraRotation.coerceFiniteIn(-PanelConfig.ELEMENT_ROTATION_MAX, PanelConfig.ELEMENT_ROTATION_MAX, 0f),
)

/**
 * A face for the panel's text other than its theme's own.
 *
 * Either one the app ships ([bundled], by its PanelType id) or files on the phone — a
 * system family's, or one imported into the app's own folder. The files are named here,
 * weights and all, rather than looked up again by the family's name: the rear process
 * builds the face from them directly, without scanning every font on the phone first.
 */
@Serializable
data class PanelFont(
    /** The family's own name, as the list shows it. */
    val name: String,
    val bundled: String? = null,
    val files: List<PanelFontFile> = emptyList(),
) {
    fun sanitized(): PanelFont = copy(
        name = name.take(FONT_NAME_LIMIT),
        bundled = bundled?.take(FONT_BUNDLED_LIMIT),
        files = files.take(FONT_FILES_LIMIT).map { it.sanitized() }.filter { it.path.isNotBlank() },
    )
}

/** One file of a [PanelFont]: [index] into a collection, [variable] when it has a weight axis. */
@Serializable
data class PanelFontFile(
    val path: String,
    val index: Int = 0,
    val weight: Int = 400,
    val variable: Boolean = false,
    /** Imported file version, so replacing its bytes invalidates cached faces in both processes. */
    val revision: Long = 0L,
) {
    fun sanitized(): PanelFontFile = copy(
        path = path.take(FONT_PATH_LIMIT),
        index = index.coerceIn(0, FONT_INDEX_LIMIT),
        weight = weight.coerceIn(FONT_WEIGHT_MIN, FONT_WEIGHT_MAX),
        revision = revision.coerceAtLeast(0L),
    )
}

/**
 * How the media row draws the cover.
 *
 * [SQUARE] is the cover as the player supplied it. [VINYL] cuts it to a disc and turns
 * it while the track plays — a record rather than a thumbnail, and it stops dead when
 * the music does, which makes it a second readout of the transport state rather than
 * decoration that happens to move.
 */
enum class MediaArt { SQUARE, VINYL }

/**
 * Where the rings sit on the panel, in panel units.
 *
 * These are measured against one specific phone's rear display and lens positions. They
 * are configurable because a different model in the same family has a different panel
 * and different lens centres, and nothing but a human eye on the actual device can
 * supply those numbers.
 *
 * Both rings share [cx], [radius] and [stroke] deliberately. The lenses are in a single
 * vertical column, so independent X or radius per ring can only ever make them disagree
 * — and two concentric rings that do not match read as a rendering fault rather than a
 * setting.
 */
@Serializable
data class RingLayout(
    val cx: Int = 150,
    val cyFirst: Int = 144,
    val cySecond: Int = 420,
    val radius: Int = 128,
    val stroke: Int = 25,
) {
    fun sanitized(): RingLayout = copy(
        cx = cx.coerceIn(CX_RANGE),
        cyFirst = cyFirst.coerceIn(CY_FIRST_RANGE),
        cySecond = cySecond.coerceIn(CY_SECOND_RANGE),
        radius = radius.coerceIn(RADIUS_RANGE),
        stroke = stroke.coerceIn(STROKE_RANGE),
    )

    companion object {
        /**
         * Bounds for the controls that edit these.
         *
         * Generous rather than tight. They exist to stop a slider producing a value that
         * cannot be drawn at all, not to keep the rings where they look right on one
         * particular phone — the whole reason these are adjustable is that a different
         * rear display puts the lenses somewhere else.
         */
        val CX_RANGE = 0..300
        val CY_FIRST_RANGE = 0..300
        val CY_SECOND_RANGE = 280..572
        val RADIUS_RANGE = 60..200
        val STROKE_RANGE = 4..60

        /**
         * The rings for the phone this runs on, in panel units (the 17 Pro's 904x572;
         * the panel is scaled to the display it is on — see RearDialView.fitX).
         *
         * The 17 Pro Max ("popsicle"): Xiaomi's own rear-screen app keeps one geometry
         * per device, the width of the lens column — 104.5dp on the Pro, 105.2dp on the
         * Pro Max, both about 296px at the rear displays' 450dpi. So the lenses are the
         * same pixel size on both, and the Pro Max's display is simply wider and taller
         * round them; scaling the Pro's rings up would put them 12px too far right and
         * 8% too big. These are the Pro's pixels divided by the Pro Max's scale, with
         * the lens column centred on its taller display. A starting point measured from
         * the app, not from a Pro Max — Settings → Ring layout takes it from there.
         */
        fun forDevice(): RingLayout = when (XiaomiDevice.current()) {
            XiaomiRearModel.XIAOMI_17_PRO_MAX,
            XiaomiRearModel.XIAOMI_18_PRO_MAX,
            -> RingLayout(cx = 139, cyFirst = 154, cySecond = 418, radius = 121, stroke = 24)
            else -> if (android.os.Build.DEVICE == "popsicle") {
                RingLayout(cx = 139, cyFirst = 154, cySecond = 418, radius = 121, stroke = 24)
            } else {
                RingLayout()
            }
        }
    }
}

/**
 * Bottom art. [imagePath] null means the built-in mark.
 *
 * Pan and zoom are fractions of the art REGION, not of the panel, so they survive a
 * change to where that region is.
 */
/**
 * How the back's glass answers what is behind it. NONE keeps one tint; GLOBAL reacts to
 * the whole background's brightness; SHARD lets each piece react to what is right behind
 * it, as the back always has.
 */
@Serializable
enum class GlassReactivity { NONE, GLOBAL, SHARD }

/**
 * The back's glass, chosen in Glass settings: one [color] for every piece, at [intensity]
 * (0 clear to 1, half opaque), reacting as [reactivity] says. Until it is chosen
 * (PanelConfig.glassStyle null) each piece keeps its own built-in tint.
 */
@Serializable
data class GlassStyle(
    val color: Int = 0xFFFFFFFF.toInt(),
    val intensity: Float = DEFAULT_INTENSITY,
    val reactivity: GlassReactivity = GlassReactivity.SHARD,
    val blur: Float = 0f,
    val refraction: Float = 1f,
    val outline: Float = 1f,
    val outlineColor: Int = 0xFFFFFFFF.toInt(),
    val opaqueness: Float = DEFAULT_OPAQUENESS,
    val opaqueColor: Int = 0xFFFFFFFF.toInt(),
    val dispersion: Float = 1f,
) {
    /** The colour at its intensity: up to fully opaque at 200%. */
    fun tint(): Int =
        (color and 0x00FFFFFF) or (Math.round(intensity.coerceFiniteIn(0f, 2f, DEFAULT_INTENSITY) * MAX_ALPHA).coerceIn(0, 255) shl 24)

    companion object {
        /** The most a piece of glass is ever tinted: half opaque. */
        const val MAX_ALPHA = 127.5f
        /** The main glass's built-in tint (Glass.TINT, 0x26 white) as an intensity. */
        const val DEFAULT_INTENSITY = 38f / MAX_ALPHA
        /** Default glass opaqueness across all glass elements (40%). */
        const val DEFAULT_OPAQUENESS = 0.40f
        val DEFAULT = GlassStyle()
    }
}

/**
 * Per-element glass override. [enabled] toggles glass on/off for that specific element;
 * when [custom] is true, [style] and [tintStrength] override the global Glass material
 * for that element alone.
 */
@Serializable
data class GlassElementOverride(
    val enabled: Boolean = true,
    val custom: Boolean = false,
    val style: GlassStyle = GlassStyle.DEFAULT,
    val tintStrength: Float = PanelConfig.CLOCK_GLASS_TINT,
) {
    fun sanitized(): GlassElementOverride = copy(
        tintStrength = tintStrength.coerceFiniteIn(0f, 1f, PanelConfig.CLOCK_GLASS_TINT),
        style = style.copy(
            intensity = style.intensity.coerceFiniteIn(0f, 2f, GlassStyle.DEFAULT.intensity),
            blur = style.blur.coerceFiniteIn(0f, 64f, GlassStyle.DEFAULT.blur),
            refraction = style.refraction.coerceFiniteIn(0f, 4f, GlassStyle.DEFAULT.refraction),
            dispersion = style.dispersion.coerceFiniteIn(0f, 3f, GlassStyle.DEFAULT.dispersion),
            opaqueness = style.opaqueness.coerceFiniteIn(0f, 1f, GlassStyle.DEFAULT.opaqueness),
            outline = style.outline.coerceFiniteIn(0f, 2f, GlassStyle.DEFAULT.outline),
        ),
    )
}

/** Stable keys for fine-grained per-element glass toggles and material overrides. */
object GlassElementKey {
    const val CLOCK = "clock"
    const val DATE = "date"
    const val BATTERY = "battery"
    const val WEATHER_LINE = "weather_line"
    const val CAMERA = "camera"

    val WALLPAPER_OPAQUE_KEYS = setOf(CLOCK, BATTERY, CAMERA)

    const val QS_BRIGHTNESS = "qs_brightness"
    const val QS_AUTO = "qs_auto"
    const val QS_TILE_0 = "qs_tile_0"
    const val QS_TILE_1 = "qs_tile_1"
    const val QS_TILE_2 = "qs_tile_2"
    const val QS_TILE_3 = "qs_tile_3"
    const val QS_SHOT = "qs_shot"
    const val QS_RECORD = "qs_record"

    const val NOTIF_1 = "notif_1"
    const val NOTIF_2 = "notif_2"
    const val NOTIF_3 = "notif_3"
    const val NOTIF_4 = "notif_4"
    const val NOTIF_CLEAR = "notif_clear"
    const val NOTIF_BANNER = "notif_banner"

    const val PORTAL_PANEL = "portal_panel"
    const val PORTAL_FRONT = "portal_front"
    const val PORTAL_CLOSE = "portal_close"
    const val PORTAL_SLIDER = "portal_slider"

    const val WIDGETS = "widgets"
    const val MEDIA_RINGS = "media_rings"
    const val LOCK_SLIDER = "lock_slider"
    const val RECORD_PILL = "record_pill"

    fun qsTile(index: Int): String = when (index) {
        0 -> QS_TILE_0
        1 -> QS_TILE_1
        2 -> QS_TILE_2
        3 -> QS_TILE_3
        4 -> QS_SHOT
        5 -> QS_RECORD
        else -> QS_TILE_0
    }

    fun notifSlot(index: Int): String? = when (index) {
        0 -> NOTIF_1
        1 -> NOTIF_2
        2 -> NOTIF_3
        3 -> NOTIF_4
        else -> null
    }
}

/**
 * The App Portal's grid on the back: [rows] by [columns] apps a page. Pinned apps past one
 * page go on further pages, swiped sideways. Fewer cells are bigger cells (PortalSheet.layout).
 * Stored by name; [R3C4] — three rows of four — is the grid the portal was born with.
 */
@Serializable
enum class PortalGrid(val rows: Int, val columns: Int) {
    R3C4(3, 4), R3C3(3, 3), R2C3(2, 3), R2C2(2, 2);

    val perPage: Int get() = rows * columns

    /** As the front's choice says it: rows × columns. */
    val label: String get() = "$rows × $columns"
}

/** What the panel's background is. See PanelConfig.effectiveBackdrop. */
@Serializable
enum class BackdropKind { COLOR, IMAGE, VIDEO, SHADER }

/**
 * How a video background plays. LINEAR runs once, forward, when the panel opens and holds
 * its last frame. YOYO runs forward when the panel opens and back to its start when it is
 * locked, double-tapped or goes into always-on. LINEAR_LOOP goes round and round; PING_PONG
 * goes forward and back, forward and back. Going backwards plays the reversed copy.
 */
@Serializable
enum class VideoPlayMode { LINEAR, YOYO, LINEAR_LOOP, PING_PONG }

/**
 * A video background: the original the user picked (kept as a document URI the app holds
 * permission for, so it can be edited again), the clip made from it for the panel, and how
 * it plays. The clip is already cropped, scaled to the rear display and trimmed — the
 * trim and crop are kept to reopen the editor where it was left.
 */
/**
 * The Liquid flowing gradient shader's look ([PanelConfig.shader] "stock"): the same
 * flowing LiveGround wallpaper as the Ride (blue) and Timer (orange) cards, defaulting
 * to the third White variant.
 */
@Serializable
data class StockConfig(
    /** "white", "blue", "orange" or "tint". */
    val preset: String = "white",
    val tint: Int = 0xFFFFFFFF.toInt(),
) {
    val isWhite: Boolean
        get() = (resolvedTint and 0xFFFFFF) == 0xFFFFFF

    val resolvedTint: Int
        get() = when (preset) {
            "blue" -> 0xFF2F6FEB.toInt()
            "orange" -> 0xFFE8590C.toInt()
            "tint" -> tint or (0xFF shl 24)
            else -> 0xFFFFFFFF.toInt()
        }
}

/**
 * The Color Bends shader's look (PanelConfig.shader "bends"): Vue Bits' demo settings until
 * chosen, in the app's purple. See ui.glass.ColorBends.
 */
@Serializable
data class BendsConfig(
    val color: Int = 0xFFB14CFF.toInt(),
    /** Degrees. */
    val rotation: Int = 90,
    val scale: Float = 1f,
    val frequency: Float = 1f,
    val bandWidth: Float = 6f,
    val matchClockBatteryDateColor: Boolean = false,
) {
    fun matchingTextColor(shader: String, key: String): Int? {
        if (shader != "bends" || !matchClockBatteryDateColor) return null
        return when (key) {
            "clock", "clock:info", "battery", "battery:info", "charge", "date", "date:info" -> color
            else -> null
        }
    }
}

/**
 * The liquid metal shader's look (PanelConfig.shader "metal"): metal-fx's presets, or a tint
 * of its own ("tint"), over Paper's "Backdrop" settings. See ui.glass.LiquidMetal.
 */
@Serializable
data class MetalConfig(
    /** "silver", "gold", "chromatic" or "tint". */
    val preset: String = "silver",
    /** The colour-burn tint for "tint": its alpha is how much. */
    val tint: Int = 0xCCC26BFF.toInt(),
    /** Stripe density, 1 to 10. */
    val repetition: Float = 1.5f,
    /** Which way the stripes run, in degrees. */
    val angle: Int = 90,
    /** The noise warping the stripes, 0 to 1. */
    val distortion: Float = 0.1f,
)

@Serializable
data class VideoConfig(
    val originalUri: String? = null,
    val clipPath: String? = null,
    /**
     * The real footage cut past the frame on each side, as a share of the panel — what
     * parallax moves into without enlarging the clip. 0 for clips cut before parallax.
     */
    val margin: Float = 0f,
    /** The clip played backwards, for YOYO's return and PING_PONG; null for clips cut before it existed. */
    val reversePath: String? = null,
    val trimStartMs: Long = 0,
    val trimEndMs: Long = 0,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val zoom: Float = 1f,
    /** As the picture's: how much of the video shows over the panel's ground colour. */
    val opacity: Float = 1f,
    /** The old switch, before there were four ways to play: read only through [mode]. */
    val loop: Boolean = true,
    /** How it plays; null in configs saved before the choice. See [mode]. */
    val playback: VideoPlayMode? = null,
    /** The old switches, before the eases had lengths: read only through [easeInWallMs] / [easeOutWallMs]. */
    val easeIn: Boolean = false,
    val easeOut: Boolean = false,
    /**
     * How long, on screen, it takes to speed up from slow and to slow into a stop — at a
     * run's ends and at every stop and start. 0 for none, up to [MAX_EASE_MS]; null in
     * configs saved before there were lengths. See EaseCurve.
     */
    val easeInMs: Int? = null,
    val easeOutMs: Int? = null,
    /** The clip's middle frame's brightness, GlassLuminance.SIDE squared cells, row by row. */
    val luminance: List<Float> = emptyList(),
) {
    val easeInWallMs: Int get() = (easeInMs ?: if (easeIn) DEFAULT_EASE_MS else 0).coerceIn(0, MAX_EASE_MS)
    val easeOutWallMs: Int get() = (easeOutMs ?: if (easeOut) DEFAULT_EASE_MS else 0).coerceIn(0, MAX_EASE_MS)

    fun sanitized(): VideoConfig {
        val cleanStart = trimStartMs.coerceAtLeast(0L)
        return copy(
            originalUri = originalUri?.takeIf { it.isNotBlank() }?.take(ART_PATH_LIMIT),
            clipPath = clipPath?.takeIf { it.isNotBlank() }?.take(ART_PATH_LIMIT),
            reversePath = reversePath?.takeIf { it.isNotBlank() }?.take(ART_PATH_LIMIT),
            margin = margin.coerceFiniteIn(0f, 0.5f, 0f),
            trimStartMs = cleanStart,
            trimEndMs = trimEndMs.coerceAtLeast(cleanStart),
            panX = panX.coerceFiniteIn(-1f, 1f, 0f),
            panY = panY.coerceFiniteIn(-1f, 1f, 0f),
            zoom = zoom.coerceFiniteIn(1f, 4f, 1f),
            opacity = opacity.coerceFiniteIn(0f, 1f, 1f),
            easeInMs = easeInMs?.coerceIn(0, MAX_EASE_MS),
            easeOutMs = easeOutMs?.coerceIn(0, MAX_EASE_MS),
            luminance = luminance.filter { it.isFinite() },
        )
    }

    /** How it was asked to play: the choice, or the old switch's meaning. */
    val mode: VideoPlayMode
        get() = playback ?: if (loop) VideoPlayMode.LINEAR_LOOP else VideoPlayMode.LINEAR

    companion object {
        /** What an ease that was simply on lasted: a second of clip, about two on screen. */
        const val DEFAULT_EASE_MS = 2000
        const val MAX_EASE_MS = 2500
    }

    /** How it can play: going backwards needs the reversed copy, and without it the nearest forward way. */
    val playable: VideoPlayMode
        get() = when {
            reversePath?.isNotBlank() == true -> mode
            mode == VideoPlayMode.YOYO -> VideoPlayMode.LINEAR
            mode == VideoPlayMode.PING_PONG -> VideoPlayMode.LINEAR_LOOP
            else -> mode
        }
}

@Serializable
data class ArtConfig(
    val imagePath: String? = null,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val zoom: Float = 1f,
    /**
     * How much of the picture shows, 0..1, over the panel's ground colour — the colour
     * behind it. 1 is the picture alone, as it always was. Only the background's picture
     * reads it; the artwork is always whole.
     */
    val opacity: Float = 1f,
) {
    fun sanitized(): ArtConfig = copy(
        imagePath = imagePath?.takeIf { it.isNotBlank() }?.take(ART_PATH_LIMIT),
        panX = panX.coerceFiniteIn(-1f, 1f, 0f),
        panY = panY.coerceFiniteIn(-1f, 1f, 0f),
        zoom = zoom.coerceFiniteIn(1f, 4f, 1f),
        opacity = opacity.coerceFiniteIn(0f, 1f, 1f),
    )
}

/** Card fill / glass look for a configurable rear-screen widget. */
@Serializable
enum class WidgetStyle { GLASS, SOLID, OUTLINE, MINIMAL }

/** Where a rear-screen widget sits around the clock (`AUTO` packs without overlap). */
@Serializable
enum class WidgetSlot {
    AUTO,
    TOP_LEFT,
    TOP_CENTER,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_CENTER,
    BOTTOM_RIGHT,
    LEFT_RAIL,
    RIGHT_RAIL,
}

/** Shared container & layout styling for every configurable rear widget. */
@Serializable
data class WidgetFrame(
    val enabled: Boolean = false,
    val slot: WidgetSlot = WidgetSlot.AUTO,
    val style: WidgetStyle = WidgetStyle.MINIMAL,
    val scale: Float = 1f,
    val cornerRadius: Float = 22f,
    val cardColor: Int = 0xFF141824.toInt(),
    val cardAlpha: Float = 0.55f,
    val borderOn: Boolean = false,
    val borderColor: Int = 0x55FFFFFF,
    val showOnAod: Boolean = false,
    val padding: Float = 14f,
    /** Optional per-widget font override; null matches global widget/panel font (or Xiaomi font on Weather). */
    val font: PanelFont? = null,
) {
    fun sanitized(): WidgetFrame = copy(
        scale = scale.coerceFiniteIn(0.75f, 1.35f, 1f),
        cornerRadius = cornerRadius.coerceFiniteIn(4f, 36f, 22f),
        cardAlpha = cardAlpha.coerceFiniteIn(0f, 1f, 0.55f),
        padding = padding.coerceFiniteIn(6f, 24f, 14f),
        font = font?.sanitized(),
    )
}

/** 1. Charging & battery telemetry widget — every sub-element configurable. */
@Serializable
data class ChargingWidgetConfig(
    val frame: WidgetFrame = WidgetFrame(slot = WidgetSlot.TOP_LEFT),
    val onlyWhileCharging: Boolean = false,
    val layout: String = LAYOUT_GRID,
    val showTitle: Boolean = true,
    val titleText: String = "Power",
    val titleColor: Int = 0xFFFFFFFF.toInt(),
    val showPercent: Boolean = true,
    val percentColor: Int = 0xFFFFFFFF.toInt(),
    val showWattage: Boolean = true,
    val wattageColor: Int = 0xFF7CF5A4.toInt(),
    val showCurrent: Boolean = true,
    val currentUnit: String = "mA",
    val currentColor: Int = 0xFFB8E9FF.toInt(),
    val showVoltage: Boolean = true,
    val voltageUnit: String = "V",
    val voltageColor: Int = 0xFFFFDF8E.toInt(),
    val showTemp: Boolean = true,
    val tempUnit: String = "AUTO",
    val tempColor: Int = 0xFFFFAE7A.toInt(),
    val showStatus: Boolean = true,
    val statusColor: Int = 0xFF9FE8FF.toInt(),
    val showBar: Boolean = true,
    val barFillColor: Int = 0xFF5EE88E.toInt(),
    val barTrackColor: Int = 0x33FFFFFF,
    val showCapacity: Boolean = true,
    val capacityColor: Int = 0xFF9DE8FF.toInt(),
    val showEta: Boolean = true,
    val etaColor: Int = 0xFFA6FFCB.toInt(),
    val showTier: Boolean = true,
    val tierColor: Int = 0xFF7CF5A4.toInt(),
    val showCycles: Boolean = false,
    val cyclesColor: Int = 0xFFFFD599.toInt(),
) {
    fun sanitized(): ChargingWidgetConfig = copy(
        frame = frame.sanitized(),
        layout = if (layout in LAYOUTS) layout else LAYOUT_GRID,
        titleText = titleText.take(20),
        currentUnit = if (currentUnit == "A") "A" else "mA",
        voltageUnit = if (voltageUnit == "mV") "mV" else "V",
        tempUnit = if (tempUnit in setOf("AUTO", "C", "F")) tempUnit else "AUTO",
    )

    companion object {
        const val LAYOUT_GRID = "GRID"
        const val LAYOUT_STACK = "STACK"
        const val LAYOUT_COMPACT = "COMPACT"
        val LAYOUTS = setOf(LAYOUT_GRID, LAYOUT_STACK, LAYOUT_COMPACT)
    }
}

/** 2. Weather card widget — independent rich weather tile with per-element controls. */
@Serializable
data class WeatherWidgetConfig(
    val frame: WidgetFrame = WidgetFrame(slot = WidgetSlot.TOP_RIGHT),
    val layout: String = LAYOUT_XIAOMI,
    val iconStyle: String = ICON_XIAOMI,
    val unitOverride: String = "AUTO",
    val tempDecimals: Boolean = false,
    val showIcon: Boolean = true,
    val iconColor: Int = 0xFFFFD86B.toInt(),
    val showTemp: Boolean = true,
    val tempColor: Int = 0xFFFFFFFF.toInt(),
    val showCondition: Boolean = true,
    val conditionColor: Int = 0xFFFFFFFF.toInt(),
    val showPlace: Boolean = true,
    val placeColor: Int = 0xFFFFFFFF.toInt(),
    val showFreshness: Boolean = false,
    val freshnessColor: Int = 0xD9FFFFFF.toInt(),
    val showHighLow: Boolean = true,
    val highLowColor: Int = 0xFFFFFFFF.toInt(),
    val showFeelsLike: Boolean = false,
    val feelsLikeColor: Int = 0xFFBAE6FF.toInt(),
    val showHumidity: Boolean = false,
    val humidityColor: Int = 0xFF8BE8FF.toInt(),
    val showWind: Boolean = false,
    val windUnit: String = "KMH",
    val windColor: Int = 0xFFB8FFD8.toInt(),
    val showPressure: Boolean = false,
    val pressureColor: Int = 0xFFD0C4FF.toInt(),
    /** Show the ordinary rear camera button centered between the two rear camera lenses. */
    val showCameraButton: Boolean = false,
) {
    fun sanitized(): WeatherWidgetConfig = copy(
        frame = frame.sanitized(),
        layout = if (layout in LAYOUTS) layout else LAYOUT_XIAOMI,
        iconStyle = if (iconStyle == ICON_MONOCHROME) ICON_MONOCHROME else ICON_XIAOMI,
        unitOverride = if (unitOverride in setOf("AUTO", "C", "F")) unitOverride else "AUTO",
        windUnit = if (windUnit in setOf("KMH", "MPH", "MS")) windUnit else "KMH",
    )

    companion object {
        const val LAYOUT_XIAOMI = "XIAOMI"
        const val LAYOUT_STANDARD = "STANDARD"
        const val LAYOUT_COMPACT = "COMPACT"
        const val LAYOUT_LARGE_TEMP = "LARGE_TEMP"
        val LAYOUTS = setOf(LAYOUT_XIAOMI, LAYOUT_STANDARD, LAYOUT_COMPACT, LAYOUT_LARGE_TEMP)
        const val ICON_XIAOMI = "XIAOMI"
        const val ICON_MONOCHROME = "MONO"
    }
}

/** 3. System monitor widget — live RAM, Storage, Uptime and Battery Health. */
@Serializable
data class SystemWidgetConfig(
    val frame: WidgetFrame = WidgetFrame(slot = WidgetSlot.BOTTOM_LEFT),
    val layout: String = LAYOUT_BARS,
    val showTitle: Boolean = true,
    val titleText: String = "System",
    val titleColor: Int = 0xFFFFFFFF.toInt(),
    val showRam: Boolean = true,
    val ramFormat: String = "PCT",
    val ramColor: Int = 0xFF8CD3FF.toInt(),
    val showStorage: Boolean = true,
    val storageFormat: String = "FREE",
    val storageColor: Int = 0xFFC5A3FF.toInt(),
    val showBars: Boolean = true,
    val ramBarColor: Int = 0xFF63C2FF.toInt(),
    val storageBarColor: Int = 0xFFB084FF.toInt(),
    val barTrackColor: Int = 0x33FFFFFF,
    val showUptime: Boolean = true,
    val uptimeColor: Int = 0xE6FFFFFF.toInt(),
    val showHealth: Boolean = false,
    val healthColor: Int = 0xFF7CF5A4.toInt(),
    val showRamFree: Boolean = true,
    val ramFreeColor: Int = 0xFFBAE6FF.toInt(),
    val showCpu: Boolean = true,
    val cpuColor: Int = 0xFFFFD699.toInt(),
    val showDisplayInfo: Boolean = true,
    val displayColor: Int = 0xFF9DE8FF.toInt(),
    val showOsInfo: Boolean = false,
    val osColor: Int = 0xFFA8B8D8.toInt(),
) {
    fun sanitized(): SystemWidgetConfig = copy(
        frame = frame.sanitized(),
        layout = if (layout in LAYOUTS) layout else LAYOUT_BARS,
        titleText = titleText.take(20),
        ramFormat = if (ramFormat == "GB") "GB" else "PCT",
        storageFormat = if (storageFormat == "PCT") "PCT" else "FREE",
    )

    companion object {
        const val LAYOUT_BARS = "BARS"
        const val LAYOUT_COMPACT = "COMPACT"
        val LAYOUTS = setOf(LAYOUT_BARS, LAYOUT_COMPACT)
    }
}

/** 4. Interactive Focus / Countdown Timer widget on the rear display. */
/** 4. Timer widget (set & run countdown directly from the rear screen + 1:1 Xiaomi ripple/ringing UI). */
@Serializable
data class ClockTimerWidgetConfig(
    val frame: WidgetFrame = WidgetFrame(enabled = false, slot = WidgetSlot.AUTO),
    val layout: String = LAYOUT_DETAILED,
    val alignment: String = "CENTER",
    val defaultMinutes: Int = 5,
    val showIcon: Boolean = true,
    val iconColor: Int = 0xFF66D1FF.toInt(),
    val showTitle: Boolean = true,
    val titleText: String = "Timer",
    val titleColor: Int = 0xFFFFFFFF.toInt(),
    val showPlaceholderTime: Boolean = true,
    val placeholderTimeColor: Int = 0xFFFFFFFF.toInt(),
    val showStatus: Boolean = false,
    val statusText: String = "Ready",
    val statusColor: Int = 0xFF8AA8D6.toInt(),
    val showControls: Boolean = true,
    val controlsColor: Int = 0xFFFFFFFF.toInt(),
    val showPresets: Boolean = true,
    val accentColor: Int = 0xFF3FB8FF.toInt(),
) {
    fun sanitized(): ClockTimerWidgetConfig = copy(
        frame = frame.sanitized(),
        layout = if (layout in LAYOUTS) layout else LAYOUT_DETAILED,
        alignment = if (alignment == "LEFT") "LEFT" else "CENTER",
        defaultMinutes = defaultMinutes.coerceIn(1, 180),
        titleText = titleText.take(24),
        statusText = statusText.take(28),
    )

    companion object {
        const val LAYOUT_DETAILED = "DETAILED"
        const val LAYOUT_COMPACT = "COMPACT"
        const val LAYOUT_MINIMAL = "MINIMAL"
        val LAYOUTS = listOf(LAYOUT_DETAILED, LAYOUT_COMPACT, LAYOUT_MINIMAL)
    }
}

/** 7. Focus / Pomodoro countdown timer widget on the rear display. */
@Serializable
data class TimerWidgetConfig(
    val frame: WidgetFrame = WidgetFrame(slot = WidgetSlot.BOTTOM_RIGHT),
    val durationMinutes: Int = 25,
    val tapToToggle: Boolean = true,
    val showTitle: Boolean = true,
    val titleText: String = "Focus",
    val titleColor: Int = 0xFFFFFFFF.toInt(),
    val showTime: Boolean = true,
    val timeColor: Int = 0xFFFFFFFF.toInt(),
    val showProgress: Boolean = true,
    val progressStyle: String = PROGRESS_BAR,
    val progressColor: Int = 0xFFFF9F68.toInt(),
    val trackColor: Int = 0x33FFFFFF,
    val showControls: Boolean = true,
    val controlsColor: Int = 0xFFFFFFFF.toInt(),
    val showStatus: Boolean = true,
    val statusColor: Int = 0xAAFFE0C8.toInt(),
    val showEndTime: Boolean = true,
    val endTimeColor: Int = 0xFFFFD8A8.toInt(),
    val showPercent: Boolean = true,
    val percentColor: Int = 0xFFFFB480.toInt(),
    val showSessions: Boolean = true,
    val sessionsColor: Int = 0xFF9DE8FF.toInt(),
    val showGoalBadge: Boolean = true,
    val goalColor: Int = 0xCCFFE0C8.toInt(),
) {
    fun sanitized(): TimerWidgetConfig = copy(
        frame = frame.sanitized(),
        durationMinutes = durationMinutes.coerceIn(1, 180),
        titleText = titleText.take(20),
        progressStyle = if (progressStyle == PROGRESS_RING) PROGRESS_RING else PROGRESS_BAR,
    )

    companion object {
        const val PROGRESS_BAR = "BAR"
        const val PROGRESS_RING = "RING"
    }
}

/** 5. Personal Note & Target-Date Countdown widget on the rear display. */
@Serializable
data class NoteWidgetConfig(
    val frame: WidgetFrame = WidgetFrame(slot = WidgetSlot.TOP_CENTER),
    val headline: String = "Stay hydrated",
    val subtext: String = "Configure in Widgets tab",
    val glyph: String = GLYPH_STAR,
    val targetDateIso: String = "",
    val alignment: String = "LEFT",
    val showGlyph: Boolean = true,
    val glyphColor: Int = 0xFFFF82B2.toInt(),
    val showHeadline: Boolean = true,
    val headlineColor: Int = 0xFFFFFFFF.toInt(),
    val showSubtext: Boolean = true,
    val subtextColor: Int = 0xCCFFFFFF.toInt(),
    val showCountdown: Boolean = true,
    val countdownColor: Int = 0xFF9DE8FF.toInt(),
    val showAccentStrip: Boolean = true,
    val accentColor: Int = 0xFFFF82B2.toInt(),
    val showDateBadge: Boolean = true,
    val dateBadgeColor: Int = 0xFFBAE6FF.toInt(),
    val showExtraLine: Boolean = true,
    val extraText: String = "Tap to increment counter",
    val extraColor: Int = 0xFFDFCCFF.toInt(),
    val showTapCounter: Boolean = true,
    val counterLabel: String = "Count",
    val counterColor: Int = 0xFFFF9EC4.toInt(),
) {
    fun sanitized(): NoteWidgetConfig {
        val trimmedDate = targetDateIso.trim()
        return copy(
            frame = frame.sanitized(),
            headline = headline.take(36),
            subtext = subtext.take(56),
            extraText = extraText.take(48),
            counterLabel = counterLabel.take(16),
            glyph = if (glyph in GLYPHS) glyph else GLYPH_STAR,
            targetDateIso = trimmedDate.takeIf { ISO_DATE.matches(it) }.orEmpty(),
            alignment = if (alignment == "CENTER") "CENTER" else "LEFT",
        )
    }

    companion object {
        private val ISO_DATE = Regex("""\d{4}-\d{2}-\d{2}""")
        const val GLYPH_NONE = "NONE"
        const val GLYPH_STAR = "STAR"
        const val GLYPH_BOLT = "BOLT"
        const val GLYPH_HEART = "HEART"
        const val GLYPH_PIN = "PIN"
        const val GLYPH_CHECK = "CHECK"
        const val GLYPH_CALENDAR = "CALENDAR"
        val GLYPHS = listOf(GLYPH_NONE, GLYPH_STAR, GLYPH_BOLT, GLYPH_HEART, GLYPH_PIN, GLYPH_CHECK, GLYPH_CALENDAR)
    }
}

/** Mi Fitness step-count widget configuration. */
@Serializable
data class FitnessWidgetConfig(
    val frame: WidgetFrame = WidgetFrame(enabled = false),
    val colorPreset: Int = 0,
    val textColor: Int = 0xFFFFFFFF.toInt(),
    val stepsLabelColor: Int = 0xFFA2938B.toInt(),
    val showClock: Boolean = true,
    val showDate: Boolean = true,
    val showAxisLabels: Boolean = true,
) {
    fun sanitized(): FitnessWidgetConfig = copy(
        frame = frame.sanitized(),
        colorPreset = colorPreset.coerceIn(0, 3),
    )
}

/** Bundle of all rear-screen widgets. */
@Serializable
data class WidgetsConfig(
    val fullscreen: Boolean = true,
    val fullscreenCarousel: Boolean = true,
    val showBoxes: Boolean = false,
    val order: List<String> = listOf("FITNESS", "WEATHER", "CHARGING", "CLOCK_TIMER", "SYSTEM", "NOTE", "TIMER"),
    val fullscreenWeatherBg: Boolean = true,
    val fullscreenBgColor: Int = 0xFF000000.toInt(),
    /** Automatically show upcoming & ringing alarm card when an alarm is within [upcomingAlarmLeadMinutes]. */
    val upcomingAlarmEnabled: Boolean = true,
    val upcomingAlarmLeadMinutes: Int = 60,
    /** Optional font override applied only to rear widgets; null matches the panel font. */
    val font: PanelFont? = null,
    val charging: ChargingWidgetConfig = ChargingWidgetConfig(),
    val weather: WeatherWidgetConfig = WeatherWidgetConfig(),
    val clockTimer: ClockTimerWidgetConfig = ClockTimerWidgetConfig(),
    val system: SystemWidgetConfig = SystemWidgetConfig(),
    val timer: TimerWidgetConfig = TimerWidgetConfig(),
    val note: NoteWidgetConfig = NoteWidgetConfig(),
    val fitness: FitnessWidgetConfig = FitnessWidgetConfig(),
) {
    fun sanitized(): WidgetsConfig = copy(
        // Migrate saved Around clock layouts into the widget drawer.
        fullscreen = true,
        showBoxes = false,
        order = (order + listOf("FITNESS", "WEATHER", "CHARGING", "CLOCK_TIMER", "SYSTEM", "NOTE", "TIMER"))
            .filter { it in listOf("FITNESS", "WEATHER", "CHARGING", "CLOCK_TIMER", "SYSTEM", "NOTE", "TIMER") }.distinct(),
        fullscreenWeatherBg = true,
        font = font?.sanitized(),
        upcomingAlarmLeadMinutes = if (upcomingAlarmLeadMinutes in ALLOWED_ALARM_LEAD_MINUTES) {
            upcomingAlarmLeadMinutes
        } else {
            ALLOWED_ALARM_LEAD_MINUTES.minByOrNull { kotlin.math.abs(it - upcomingAlarmLeadMinutes) } ?: 60
        },
        charging = charging.sanitized(),
        weather = weather.sanitized(),
        clockTimer = clockTimer.sanitized(),
        system = system.sanitized(),
        timer = timer.sanitized(),
        note = note.sanitized(),
        fitness = fitness.sanitized(),
    )

    companion object {
        val ALLOWED_ALARM_LEAD_MINUTES = listOf(5, 10, 20, 30, 50, 60, 90, 120)
    }

    /** Avoid duplicating the active main screen inside the widget drawer. */
    fun forMainScreen(screen: String): WidgetsConfig = copy(
        fullscreen = true,
        weather = if (screen == PanelConfig.MAIN_SCREEN_WEATHER) weather.copy(frame = weather.frame.copy(enabled = false)) else weather,
        fitness = if (screen == PanelConfig.MAIN_SCREEN_MI_FITNESS) fitness.copy(frame = fitness.frame.copy(enabled = false)) else fitness,
    )

    fun anyEnabled(): Boolean =
        charging.frame.enabled || weather.frame.enabled || clockTimer.frame.enabled ||
            system.frame.enabled || timer.frame.enabled || note.frame.enabled || fitness.frame.enabled
}

/**
 * Everything about the panel a user may change.
 *
 * Every field is defaulted, and the defaults are the values that were previously
 * compiled in, so a device with no stored config draws exactly what it drew before this
 * existed. That is not a convenience — it is what makes the config safe to add to a
 * payload a running panel is already consuming.
 *
 * This is the FULL surface, not just the part wired up first. Landing the whole schema
 * at once means later work adds controls rather than migrating configs already written
 * by a shipped build.
 *
 * Clock, artwork, widgets and media keep their own visual settings.
 */
@Serializable
data class PanelConfig(
    /**
     * The whole app's look. See PanelTheme — it decides the face, the glyphs and whether
     * surfaces refract, and those are not separable settings.
     *
     * FIRST FIELD, and default GLASS: a new install starts with the glass theme.
     */
    val theme: PanelTheme = PanelTheme.GLASS,
    /** The panel's face, when it is not the theme's own; null is the theme's. See PanelType. */
    val font: PanelFont? = null,
    val title: String = "TERGOUI",
    val background: Int = Panel.Palette.BG,
    /**
     * Ramp colours from mild to spent, ascending. Positions stay fixed and only the
     * colours are chosen: a user dragging stop positions can invert the ramp and make a
     * full bar look emptier than a half one.
     */
    val rampColors: List<Int> = Panel.RAMP_STOPS.map { it.second },
    val ringLayout: RingLayout = RingLayout(),
    /**
     * A camera button in the bottom-right, which puts the system camera on this display.
     *
     * Off by default. It is the only control on a surface that is otherwise a readout —
     * everything else here is something to look at, and a panel that reacts to being
     * touched is a surprise unless it was asked for.
     */
    val showCamera: Boolean = true,

    /**
     * A close button on the left, which ripples the readout away and leaves the mascot
     * walking the bottom of the panel.
     *
     * Not a dismissal — the panel stays alive, drawing almost nothing. Killing it would
     * mean the app could not bring it back on its own, which is the failure this whole
     * project is built around avoiding.
     */
    val showClose: Boolean = false,
    val closeColor: Int = if (theme.isGlass) com.newrearui.launcher.rear.GlassControlColors.ACTION else Panel.Palette.WORK,
    /**
     * [showCamera] and [showClose] are the metrics page's (the readout's corners); these are
     * the INFO page's — the clock page — each page its own, so either, both or neither
     * shows them. Off by default. The colours are the info page's own, falling back to
     * the metrics page's (see [cameraInfoTint], [closeInfoTint]).
     */
    val showCameraInfo: Boolean = false,
    val showCloseInfo: Boolean = false,
    val cameraInfoColor: Int? = null,
    val closeInfoColor: Int? = null,
    /**
     * The panel title's colour.
     */
    val titleColor: Int = 0xFFFFFFFF.toInt(),

    /**
     * Per-extra colours, each falling back to [extrasColor] when unset.
     *
     * Nullable overrides rather than three plain colours, so a config saved before these
     * existed keeps whatever [extrasColor] it was given instead of silently reverting to
     * the default green. The fallback is resolved at read time — see [clockTint] and its
     * neighbours.
     */
    val clockColor: Int? = null,
    val batteryColor: Int? = null,
    val dateColor: Int? = null,
    val cameraColor: Int? = null,
    /** The weather line's colour; null means "whatever the date is", which it was born with. */
    val weatherColor: Int? = null,
    /** The table lights' colour; null for the clock's. */
    val tableColor: Int? = null,
    /** Table lights at all: disabled so no spinning perimeter rim is drawn on the rear screen. */
    val showTableLights: Boolean = false,

    /** The date, under the clock. Off by default, like the other two. */
    val showDate: Boolean = false,

    /**
     * Weather on the panel's glass: [Weather.OFF], [Weather.RAIN], [Weather.STORM] or [Weather.SNOW].
     *
     * A STRING RATHER THAN A BOOLEAN PAIR, because it is one choice with three answers
     * and two switches would let somebody ask for rain and snow at once. Stored as the
     * shader's own names so the setting reads the same in the file as it does in the code.
     */
    val weather: String = "off",
    /** What was typed in the Place row. Kept verbatim so the field shows it back. */
    val weatherPlace: String = "",
    /** The geocoder's answer for [weatherPlace] as "name, country"; empty when unresolved. */
    val weatherPlaceLabel: String = "",
    val weatherLat: Double? = null,
    val weatherLon: Double? = null,
    /** Ask the phone where it is before each fetch. Needs the coarse permission. */
    val weatherUseDevice: Boolean = false,
    /**
     * The weather line's degrees: "auto", "c" or "f". Auto is resolved in the app process before the
     * config crosses to the back (see [StatePayload.encode]), so the back only ever sees "c" or "f".
     */
    val temperatureUnit: String = TemperatureUnit.CELSIUS,

    /**
     * Walk the panel through itself, on a loop, with nobody touching it.
     *
     * FOR FILMING, and that is the whole of its design. The panel lives on the back of a
     * phone, so showing what it does means either a hand in every shot or a surface that
     * demonstrates itself — and a hand reaching across a 904-unit display hides most of
     * what it came to show. On a loop it can be filmed in one take from a tripod.
     *
     * It also holds the display awake, because a demo that lets the screen doze after
     * thirty seconds is a demo that stops halfway through the first take.
     */
    val demoMode: Boolean = false,

    /**
     * Always-on: instead of going dark, the panel settles into a dim, frozen page — no
     * animation, the backdrop faded to black — and sleeps only in a pocket (pocketMode). A double tap
     * on it raises the unlock slider; the swipe brings the full panel back.
     */
    val alwaysOn: Boolean = false,
    /**
     * Flex Mode (AON): keep the rear screen in the always-on state regardless of whether the
     * front screen is locked or unlocked — only turning off when pocket mode triggers.
     */
    val aodFlexMode: Boolean = false,
    /** Wake straight to the main panel instead of showing the unlock slider after AOD or sleep. */
    val skipWakeSlider: Boolean = false,
    /** Blur the dimmed background behind the unlock slider on wake (default on). */
    val wakeSliderBlur: Boolean = true,
    /** Rear screen sleep timeout in seconds ([RearTimeout.OPTIONS]; [RearTimeout.NEVER] stays on). */
    val rearTimeoutSeconds: Int = RearTimeout.DEFAULT_SECONDS,
    /** Pause AOD and shorten rear timeout when battery drops to or below this percent unplugged (0 = off). */
    val lowBatteryAodCutoff: Int = 0,
    /** Automatically pause AOD during a scheduled quiet window. */
    val aodScheduleEnabled: Boolean = false,
    /** Schedule start in minutes from midnight (default 23:00 = 1380). */
    val aodScheduleStartMin: Int = PowerSchedule.DEFAULT_START_MIN,
    /** Schedule end in minutes from midnight (default 07:00 = 420). */
    val aodScheduleEndMin: Int = PowerSchedule.DEFAULT_END_MIN,
    /** Pause AOD automatically while Android Do Not Disturb is active. */
    val aodPauseOnDnd: Boolean = false,
    /** Wake the rear screen in AOD style when flipped face-down (only active when Always-on is off). */
    val flipToPeek: Boolean = false,
    /** How long Flip-to-peek keeps the rear screen on in AOD style (5, 10, 15, 20, 25, or 30 seconds). */
    val flipToPeekSeconds: Int = FLIP_TO_PEEK_DEFAULT_SECONDS,
    /** In always-on, the battery level above the clock. */
    val aodBattery: Boolean = false,
    /**
     * Pocket mode: the rear proximity sensor covered while the back is lit — a pocket, a
     * bag — switches the back off at once, and uncovered it comes back as it was, the
     * slider up. Whenever the back is lit, not only in always-on, where it began. Off by
     * default: on a phone whose sensor reads covered in the hand, it is the panel going
     * black for no visible reason. See PocketWatch.
     *
     * STORED AS aodPocket, its name from when it was an always-on sub-switch: renaming the
     * key would have quietly turned it off for everybody who had turned it on.
     */
    @SerialName("aodPocket")
    val pocketMode: Boolean = true,
    /**
     * "Match the front notifications": a notification that leaves the front leaves the
     * back's list too, the list is brought in line with the front whenever the relay
     * connects, and a card swiped away on the back is cleared on the front. Off, the back
     * keeps its own list, as it always did.
     */
    val matchFrontNotifications: Boolean = false,
    /** In always-on, the clock on the clock page; off, it fades out with the mode. */
    val aodClock: Boolean = true,
    /** In always-on, the date line on the clock page (outside it, the Date switch decides). */
    val aodDate: Boolean = true,
    /**
     * In always-on the apps with notifications waiting show as icons round the bottom camera
     * (AodBadges). With this or [aodNoticeGlow] on, a notification does not wake the back for
     * a banner.
     */
    val aodNotices: Boolean = true,
    val aodNoticePlacement: String = "cameras",
    val aodNoticeSize: Int = 0,
    val aodNoticeOffsetX: Int = 0,
    val aodNoticeOffsetY: Int = 0,
    /**
     * In always-on the margins glow briefly in the app's colour as a notification lands
     * (NoticeGlow). Its own switch: with or without the icons.
     */
    val aodNoticeGlow: Boolean = true,
    /**
     * Three fingers swiped up the front screen take it, offer a piece of it to cut out, and send
     * that piece to the back (rear.ThreeUp, ui.CropActivity). On unless switched off in Advanced.
     */
    val frontSwipe: Boolean = true,
    /** The weather line on the clock page — the reading and the place. Off leaves only the weather on the glass. */
    val showWeatherLine: Boolean = true,
    /** In always-on, the weather line — independent of [showWeatherLine], as the date's is of the Date switch. */
    val aodWeather: Boolean = true,
    /**
     * The whole panel drawn as if on a curved tube — scanlines, a shadow mask, a
     * vignette, the picture bent outwards — the terminal's look on 896.ro. Off by
     * default: it is a look, and it bends the picture. See CrtScreen.
     */
    val crt: Boolean = false,

    /**
     * Mirror other apps' notifications onto the panel.
     *
     * Off by default, and [showNotificationText] is a SEPARATE opt-in, because this
     * display faces away from its owner: everything on it is shown to whoever is behind
     * them rather than to them. Choosing to see that a message arrived is a different
     * decision from choosing to broadcast what it said.
     */
    val showNotifications: Boolean = true,
    val showNotificationText: Boolean = false,
    val notificationColor: Int? = null,
    /** Custom notification message body text colour; null follows crisp readable white/theme body ink. */
    val notificationBodyColor: Int? = null,

    /**
     * The strip's own ground, falling back to the panel's background.
     *
     * Separate because the strip is a thing laid OVER the panel — giving it a ground of
     * its own is how it stops reading as a hole cut in the readout. Null rather than a
     * copy of [background], so changing the panel's colour carries the strip with it
     * until someone deliberately parts them.
     */
    val notificationBg: Int? = null,

    /**
     * Media controls in place of the bottom artwork, while something is playing.
     *
     * Off by default like everything else that changes the panel, and for one reason
     * beyond consistency: this one TAKES A REGION the user has already decorated. The
     * artwork slot accepts a custom image, and quietly covering someone's picture the
     * first time they play a song is not a feature arriving, it is a picture going
     * missing.
     *
     * It also rides on notification access, granted for a different feature entirely
     * (see Setup's step and MediaWatcher's note). Turning on a media player as a side
     * effect of agreeing to mirror notifications is not something the user asked for.
     */
    val showMedia: Boolean = false,
    /** The media page's one colour, from before each part had its own: what they all start in. */
    val mediaColor: Int? = null,
    /**
     * The media page's parts, each coloured on its own: the playback ring and what goes
     * with it (times, scrubber, its icons), the volume ring and what goes with it, the
     * three transport buttons, the artist and the title. Null: the one media colour.
     */
    val mediaPlaybackColor: Int? = null,
    val mediaVolumeColor: Int? = null,
    val mediaButtonsColor: Int? = null,
    val mediaArtistColor: Int? = null,
    val mediaTitleColor: Int? = null,
    /** The lyrics round the record; null: the title's colour, which they had before. */
    val mediaLyricsColor: Int? = null,
    val mediaArt: MediaArt = MediaArt.SQUARE,
    val mediaCoverRounded: Boolean = false,
    val mediaCoverRadius: Float = 16f,
    val mediaCoverFade: Boolean = false,
    val mediaCoverFadePower: Float = 0.5f,
    val mediaColorBackground: Boolean = true,


    /**
     * Synced lyrics, curved around the record on the media page.
     *
     * A SEPARATE opt-in from [showMedia], and the only setting in this file that is one
     * for a reason beyond taste: it is the single feature in the app that sends anything
     * about the user anywhere. Switching it on means each new track's title, artist,
     * album and length go to lrclib.net — see LyricsApi, which carries the rest of that
     * argument, and LyricsCache, which makes it once per recording rather than once per
     * play.
     *
     * So it cannot ride in on "show media", the way it would if it were merely another
     * part of the music row. Somebody who wanted a play button on the back of their phone
     * did not thereby ask to tell a stranger what they listen to. Off is the default and
     * off means no request is ever built.
     */
    val showLyrics: Boolean = false,

    /** The metrics page's corner row: its time, battery (and [showDate]), each with a colour. */
    val showClock: Boolean = false,
    val showBattery: Boolean = false,
    /**
     * The clock page's own big clock, date line and battery over the clock — apart from the
     * corner row's switches above, which they once shared. Null until set, and then they
     * behave as the shared switches did: see [infoClockOn], [infoDateOn], [infoBatteryOn].
     * Their colours fall back to the corner row's ([infoClockTint] and the rest).
     */
    val infoClock: Boolean? = null,
    /**
     * The big clock's seconds. Off, the clock is hours and minutes, as always-on already
     * shows it (which drops them whatever this says).
     */
    val clockSeconds: Boolean = true,
    /**
     * The clock's face: [FACE_DIGITAL], [FACE_DIAL], or one of the HyperOS custom faces.
     * A string, as [weather] is, so the file reads as the setting does; an unknown value
     * reads as digital ([analogClock]).
     */
    val clockFace: String = FACE_DIGITAL,
    /**
     * Always-on's own face; null until one is picked, which shows
     * the clock page's ([clockFace]). Going into always-on and out of it, a different face changes with the
     * gooey morph (ClockGoo). See [aodAnalogClock].
     */
    val aodClockFace: String? = null,
    /**
     * The digital face stood on end: hours, then minutes under them, then seconds, no colons
     * (the owner, 2026-11-09). On the clock page and in always-on alike, wherever the digital
     * face shows.
     */
    val clockVertical: Boolean = false,
    /** Horizontal position of the vertical/stacked clock across the usable display (0=left, 0.5=center, 1=right). */
    val verticalClockX: Float = 0.5f,
    /** Optional custom accent/thumb/reveal color for the unlock slider (null follows theme/accent). */
    val lockSliderColor: Int? = null,
    /** Optional custom label text color for the unlock slider hint (null defaults to crisp white). */
    val lockTextColor: Int? = null,
    /** App Drawer text colour for app names and labels. Defaults to crisp white. */
    val portalTextColor: Int = 0xFFFFFFFF.toInt(),
    /**
     * Twelve hours with AM/PM, the American way, or twenty-four; null until picked, which follows
     * the phone's own (see [twelveHour]). The digital face's; the analog face has no need of it.
     */
    val clock12h: Boolean? = null,
    /**
     * How much of the clock's colour the clock's glass takes — the analog hands and the digital
     * glass figures — from 0, clear glass, to 1, nearly the colour itself (the owner,
     * 2026-11-09: some will want clearer glass, and at the top it should read as the colour).
     * [CLOCK_GLASS_TINT] is the look it had before there was a choice. The clock's alone; the
     * Glass settings' tint is the rest's.
     */
    val clockGlassTint: Float = CLOCK_GLASS_TINT,
    /** Opacity of the overlapping last 2 minute digits in Glass mode for [FACE_DUAL] (0.05..1.0, default 10%). */
    val clockDualGlassOpacity: Float = 0.30f,
    /** Migration guard so earlier Dual defaults reset cleanly to 0.30f once. */
    val dualGlassOpacityVersion: Int = 3,
    /** Size multiplier for the rear clock across all clock styles (0.65f..2.0f). */
    val clockScale: Float = 1f,
    /** Horizontal placement offset in dp for all clock styles. */
    val clockOffsetX: Float = 0f,
    /** Vertical placement offset in dp for all clock styles. */
    val clockOffsetY: Float = 0f,
    /** Rotation in degrees (-90f..90f) for all clock styles. */
    val clockRotation: Float = 0f,
    val infoDate: Boolean? = null,
    /** Date size multiplier (0.65f..2.0f), offset (dp), and rotation (degrees). */
    val dateScale: Float = 1f,
    val dateOffsetX: Float = 0f,
    val dateOffsetY: Float = 0f,
    val dateRotation: Float = 0f,
    val infoBattery: Boolean? = null,
    /** Battery size multiplier (0.65f..2.0f), offset (dp), and rotation (degrees). */
    val batteryScale: Float = 1f,
    val batteryOffsetX: Float = 0f,
    val batteryOffsetY: Float = 0f,
    val batteryRotation: Float = 0f,
    /** Show battery percentage outside/beside the HyperOS battery icon (off = inside icon). */
    val batteryPercentExternal: Boolean = false,
    /** External battery percentage size multiplier (0.65f..2.0f), offset (dp), and rotation (degrees). */
    val batteryPctScale: Float = 1f,
    val batteryPctOffsetX: Float = 0f,
    val batteryPctOffsetY: Float = 0f,
    val batteryPctRotation: Float = 0f,
    /** Camera launch button size multiplier (0.65f..2.0f), offset (dp), and rotation (degrees). */
    val cameraScale: Float = 1f,
    val cameraOffsetX: Float = 0f,
    val cameraOffsetY: Float = 0f,
    val cameraRotation: Float = 0f,
    val infoClockColor: Int? = null,
    val infoDateColor: Int? = null,
    val infoBatteryColor: Int? = null,
    /** Colour for extras fallback. Defaults to crisp white so rear text stays clear and neutral. */
    val extrasColor: Int = 0xFFFFFFFF.toInt(),
    /** Optional shared text override, reset to null to restore individual colors. */
    val fontColor: Int? = null,
    val art: ArtConfig = ArtConfig(),
    /**
     * A picture behind the whole readout, cropped the same way the art is.
     *
     * The same shape of setting as [art] and deliberately the same type: both are "an
     * image, panned and zoomed into a region", and the region differing does not make
     * them different ideas. Null path means the flat [background] colour, which is what
     * every panel had before this existed.
     */
    val backdrop: ArtConfig = ArtConfig(),
    /** Which background the panel has; null in configs saved before there was a choice. See [effectiveBackdrop]. */
    val backdropKind: BackdropKind? = null,
    /** The shader background's colour (BackdropKind.SHADER): Silk's purple until one is chosen. */
    val shaderColor: Int = 0xFF5B21B6.toInt(),
    /** The shader's second colour, in the folds between the crests: black, as the original. */
    val shaderColor2: Int = 0xFF000000.toInt(),
    /** How often the shader's folds repeat: Silk's own 1.3 until chosen. */
    val shaderScale: Float = 1.3f,
    /** The shader's turn, in degrees: Silk's own 45 until chosen. */
    val shaderRotation: Int = 45,
    val video: VideoConfig = VideoConfig(),
    /**
     * Depth for the background (a picture, a video, the shader): it shifts a little as the
     * phone tilts, and as the panel's pages scroll. See Parallax.
     */
    val parallaxTilt: Boolean = false,
    val parallaxScroll: Boolean = false,
    /** The back's glass, once chosen in Glass settings; null keeps each piece's built-in tint. */
    val glassStyle: GlassStyle? = null,
    /** Apply the general Glass effect to the clock (digital figures & analog hands). */
    val glassOnClock: Boolean = true,
    /** Apply the general Glass effect to date, battery, and weather info on the clock screen. */
    val glassOnDateBattery: Boolean = true,
    /** Apply the general Glass effect to notification shade bubbles and pop-up banners. */
    val glassOnNotifications: Boolean = true,
    /** Apply the general Glass effect to Control Center tiles and brightness slider. */
    val glassOnControlCenter: Boolean = true,
    /** In Glass design, paint Control Center in the classic HyperOS style instead of glass. */
    val glassHyperOsControlCenter: Boolean = false,
    /** Apply the general Glass effect to App Drawer buttons and sliders. */
    val glassOnPortal: Boolean = true,
    /** Apply the general Glass effect to rear screen glass widgets. */
    val glassOnWidgets: Boolean = true,
    /** Apply the general Glass effect to media & metrics glass rings. */
    val glassOnMedia: Boolean = true,
    /** Apply the general Glass effect to the unlock slider and Live Activities controls. */
    val glassOnSliders: Boolean = true,
    /**
     * When true, glass tiles/cards on blurred overlays (Control Center, Notification Shade, App Portal)
     * see sharp through the blurred background. When false (default), they refract a softly blurred
     * backdrop (slightly less blur than the sheet background) while staying visibly glass.
     */
    val glassSeeThrough: Boolean = false,
    /** Fine-grained per-element glass toggles & material overrides keyed by [GlassElementKey]. */
    val glassElements: Map<String, GlassElementOverride> = emptyMap(),
    /** Active main screen on the rear clock slot: CLOCK, MI_FITNESS, WEATHER, or MRC:<path>. */
    val activeMainScreen: String = MAIN_SCREEN_CLOCK,
    /** Ordered list of main screens reachable by holding the clock and swiping left/right. */
    val enabledMainScreens: List<String> = DEFAULT_MAIN_SCREENS,
    val fitnessSteps: Int = 0,
    val fitnessStepsGoal: Int = 9000,
    /** 12 two-hour step buckets for today (00:00..24:00) populated from the phone's step counter. */
    val fitnessStepBuckets: List<Int> = List(12) { 0 },
    /** Step Count color preset: 0=Amber, 1=Green, 2=Purple, 3=Blue. */
    val fitnessColorPreset: Int = 0,
    val fitnessMainScreenFont: PanelFont? = null,
    /** Show the camera launch button between the two rear lenses on the Mi Fitness main screen. */
    val fitnessMainShowCamera: Boolean = true,
    /** Show the camera launch button between the two rear lenses on the Weather main screen. */
    val weatherMainShowCamera: Boolean = true,
    /** The Shader background's choice: "silk" (the purple wavy default), "bends" (Color Bends), "metal" or "stock". */
    val shader: String = "silk",
    val bends: BendsConfig = BendsConfig(),
    val metal: MetalConfig = MetalConfig(),
    val stock: StockConfig = StockConfig(),
    /** Colour of the local ambient artwork. */
    val ambientBodyColor: Int = 0xFFB14CFF.toInt(),
    /**
     * App Portal: the apps pinned to the portal's grid on the back, in order, by package.
     * Packages rather than components: the launcher activity is asked for at launch time,
     * so an app that renames its main activity in an update still opens.
     */
    val portalApps: List<String> = emptyList(),
    /** When false (default), all launchable apps appear (pinned first); when true, only [portalApps] appear. */
    val portalOnlySelected: Boolean = false,
    /** The portal frame's colour (see PortalFrame), matching the width control's teal. */
    val portalFrameColor: Int = if (theme.isGlass) com.newrearui.launcher.rear.GlassControlColors.WIDTH else 0xFFB14CFF.toInt(),
    /** Version of the one-time Glass control accent upgrade; not a color restriction. */
    val glassAccentVersion: Int = 1,
    /**
     * App Portal: how wide an app kept right of the cameras is, in the rear's pixels, by package
     * (GuestWidth). None is the whole width right of the lenses.
     */
    /**
     * Notifications on the back keep their words while the phone is locked: off, a locked back
     * (BackLock) shows each as its app and "New notification", the rest after the code.
     */
    val lockedNoticeText: Boolean = false,
    /** Swap the top-edge pull sides: false = top-left Notifications / top-right Control Center; true = reversed. */
    val swapTopPulls: Boolean = false,
    /** Selected Material You rear palette preset id ("dynamic" or preset id). */
    val materialYouPreset: String = MaterialYouPalette.DYNAMIC,
    /** Resolved Material You tonal palette synced across processes. */
    val materialYouColors: MaterialYouPalette = MaterialYouPalette.DEFAULT,
    /** Whether Battery, Clock, Percentage & Camera button auto-sync their glass opaqueness color to the wallpaper. */
    val glassWallpaperAuto: Boolean = false,
    /** Extracted wallpaper accent color used as [GlassStyle.opaqueColor] for [GlassElementKey.WALLPAPER_GLASS_KEYS] when [glassWallpaperAuto] is true. */
    val glassWallpaperOpaqueColor: Int? = null,
    val portalWidth: Map<String, Int> = emptyMap(),
    /**
     * User-selected App Portal density overrides, by package, in dpi. Curated app defaults
     * (RearDensity) apply when there is no entry; clearing an entry restores that app's
     * curated default, or the display default if it has none.
     */
    val portalDpi: Map<String, Int> = emptyMap(),
    val portalRotation: Map<String, Int> = emptyMap(),
    /** App Portal: how many apps a page of the back's grid holds. See PortalGrid. */
    val portalGrid: PortalGrid = PortalGrid.R3C3,
    /** App Portal: the frame round a guest app on the back is disabled/removed cleanly. */
    val portalBorder: Boolean = false,
    /**
     * App Portal: the apps' names under their icons on the back. Off, the icons grow into
     * the names' room (PortalSheet.icon).
     */
    val portalAppNames: Boolean = true,
    /** The portal's apps as a dome turned any way by a finger (PortalDome), not the grid. */
    val portalDome: Boolean = false,
    /** Icon dome scale multiplier ([DOME_SCALE_MIN]..[DOME_SCALE_MAX]). */
    val domeScale: Float = 1.0f,
    /** What the primary (top-left) quick settings tile toggles: silent, dnd, or torch. */
    val primaryQuickTile: String = QUICK_TILE_SILENT,
    /** Show charging speed / wattage next to percentage on the charging overlay. */
    val showChargeSpeed: Boolean = true,
    /** Auto-switch to the media page when playback starts without an active readout page. */
    val autoSwitchToMedia: Boolean = true,
    /** Package names muted completely on the rear display. */
    val mutedNotificationPackages: Set<String> = emptySet(),
    /** Package names whose notification body is always hidden on the rear display. */
    val privateNotificationPackages: Set<String> = emptySet(),
    /** A notification pops up as a banner on the back as it arrives. The pull-down list is there either way. */
    val noticesOverApps: Boolean = true,
    /**
     * How long that banner stays, in seconds, its coming in and going out apart: 3 to 12
     * (rear.BannerTime). A back the notification woke stays lit for it.
     */
    val noticeBannerSeconds: Int = 5,
    /**
     * App Portal: apps kept right of the cameras on the rear ("Keep right of the cameras" in
     * the app's sheet on the front and under the DPI slider on the back), by package: each runs on
     * a private display (PrivateDisplay). Every other guest has the whole of display 1. Empty:
     * all fullscreen. Replaces the opt-out portalFullscreen, which
     * an older config may still carry — ignored.
     */
    val portalConfined: Set<String> = emptySet(),
    /**
     * App Portal: the "Send to back" tile is in Quick Settings, as far as the app was last
     * told — the add-tile request's answer, and PortalTileService's own added / removed /
     * listening. Ticks the Portal tab's second step (PortalGuide).
     */
    val portalTileAdded: Boolean = false,
    /** App Portal: the sheet has been opened on the back at least once (IRearEvents.onPortalOpened). The third step. */
    val portalSheetSeen: Boolean = false,
    /** App Portal: the Portal tab's guide card is down for good — finished, or dismissed early. */
    val portalGuideDone: Boolean = false,
    /** Five configurable rear-screen widgets (charging, weather, system, timer, note). */
    val widgets: WidgetsConfig = WidgetsConfig(),
    val clockProfiles: ClockProfiles = ClockProfiles.DEFAULT,
) {
    /** Always-on says a notification its own way (icons, the margins' glow, or both): the back is not woken for a banner. */
    /** Drawer contents after suppressing the widget represented by the selected main screen. */
    val effectiveWidgets: WidgetsConfig by lazy(LazyThreadSafetyMode.PUBLICATION) {
        widgets.forMainScreen(activeMainScreen)
    }

    val aodNoticesQuiet: Boolean get() = alwaysOn && (aodNotices || aodNoticeGlow)


    /** This account's appearance, or an all-defaults one if it has no entry. */
    /** [clockColor] or the shared extras colour. Same for the two below. */
    /** Shared font color applies to app names, independently of drawer action/control ink. */
    val portalAppNameColor: Int get() = fontColor ?: portalTextColor

    val clockTint: Int get() = fontColor ?: clockColor ?: extrasColor

    /** An analog dial face is chosen (`dial`); anything else is a digital face. */
    val analogClock: Boolean get() = clockFace == FACE_DIAL

    /** The digital clock in twelve hours: as picked, or as the phone tells the time ([phoneIs24h]). */
    fun twelveHour(phoneIs24h: Boolean): Boolean = clock12h ?: !phoneIs24h

    /** Always-on shows an analog dial face: its own choice, or the clock page's. */
    val aodAnalogClock: Boolean
        get() = (aodClockFace ?: clockFace) == FACE_DIAL
    /** The rings as drawn: what the user set, or the phone's own default while untouched. */
    val effectiveRingLayout: RingLayout get() = if (ringLayout == RingLayout()) RingLayout.forDevice() else ringLayout
    val batteryTint: Int get() = fontColor ?: batteryColor ?: extrasColor
    val dateTint: Int get() = fontColor ?: dateColor ?: extrasColor
    val weatherTint: Int get() = fontColor ?: weatherColor ?: infoDateTint
    val infoClockTint: Int get() = fontColor ?: infoClockColor ?: clockTint
    val infoDateTint: Int get() = fontColor ?: infoDateColor ?: dateTint
    val infoBatteryTint: Int get() = fontColor ?: infoBatteryColor ?: batteryTint
    /** The clock page's big clock: always there until switched off. */
    val infoClockOn: Boolean get() = infoClock ?: true
    /** The clock page's date line: the Date switch's until set. */
    val infoDateOn: Boolean get() = infoDate ?: showDate
    /** The battery over the big clock: until set, only with no readout and the Battery switch on. */
    fun infoBatteryOn(noReadout: Boolean): Boolean = infoBattery ?: (noReadout && showBattery)
    val tableTint: Int get() = tableColor ?: clockTint
    val cameraTint: Int get() = cameraColor ?: extrasColor
    val cameraInfoTint: Int get() = cameraInfoColor ?: cameraTint
    val closeInfoTint: Int get() = closeInfoColor ?: closeColor
    val notificationTint: Int get() = fontColor ?: notificationColor ?: extrasColor
    val notificationBodyTint: Int? get() = fontColor ?: notificationBodyColor
    val mediaTint: Int get() = fontColor ?: mediaColor ?: extrasColor
    val mediaPlaybackTint: Int get() = fontColor ?: mediaPlaybackColor ?: mediaTint
    val mediaVolumeTint: Int get() = fontColor ?: mediaVolumeColor ?: mediaTint
    val mediaButtonsTint: Int get() = fontColor ?: mediaButtonsColor ?: mediaTint
    val mediaArtistTint: Int get() = fontColor ?: mediaArtistColor ?: mediaTint
    val mediaTitleTint: Int get() = fontColor ?: mediaTitleColor ?: mediaTint
    val mediaLyricsTint: Int get() = fontColor ?: mediaLyricsColor ?: mediaTitleTint
    val notificationGround: Int get() = notificationBg ?: background

    /**
     * The background in force. A fresh config defaults to Shader (Silk, the purple wavy
     * wallpaper), while legacy configs without a chosen kind keep their old Color/Image
     * background and any explicit user choice wins.
     */
    val effectiveBackdrop: BackdropKind
        get() = backdropKind ?: if (backdrop.imagePath != null) BackdropKind.IMAGE else BackdropKind.SHADER

    /**
     * Every colour the panel is drawn in, once each, in a stable order — the picker's
     * palette: "make this match that" is most of what choosing a colour is, and these are
     * the things there are to match. Resolved as drawn (an unset colour is the one it falls
     * back to), opaque, and told apart by their RGB alone.
     */
    fun usedColours(): List<Int> {
        val all = buildList {
            add(background); add(shaderColor); add(shaderColor2)
            add(titleColor); add(closeColor); add(extrasColor); fontColor?.let { add(it) }
            add(clockTint); add(batteryTint); add(dateTint); add(infoClockTint); add(infoDateTint); add(infoBatteryTint); add(weatherTint); add(tableTint)
            add(cameraTint); add(cameraInfoTint); add(closeInfoTint); add(notificationTint); notificationBodyTint?.let { add(it) }; add(notificationGround); add(mediaTint); add(portalTextColor); lockTextColor?.let { add(it) }
            if (theme.isMaterialYou) {
                add(materialYouColors.primary)
                add(materialYouColors.clockColor)
                add(materialYouColors.secondary)
                add(materialYouColors.wallpaperPrimary)
                add(materialYouColors.wallpaperSecondary)
            }
            addAll(rampColors)
            add(ambientBodyColor)
            add(Panel.Palette.PERSONAL)
        }
        return all.map { it or (0xFF shl 24) }.distinct()
    }

    /** Whether glass is active for a specific element [key] within its group toggle [groupEnabled]. */
    fun isGlassEnabledFor(key: String, groupEnabled: Boolean = true): Boolean {
        if (!theme.isGlass || !groupEnabled) return false
        return glassElements[key]?.enabled ?: true
    }

    /** Resolved [GlassStyle] for a specific element [key] (per-element custom style if active, else global with optional wallpaper opaqueness). */
    fun glassStyleFor(key: String): GlassStyle? {
        val ov = glassElements[key]
        if (ov != null && ov.custom) return ov.style
        val wpColor = glassWallpaperOpaqueColor
        if (glassWallpaperAuto && wpColor != null && key in GlassElementKey.WALLPAPER_OPAQUE_KEYS) {
            return (glassStyle ?: GlassStyle.DEFAULT).copy(opaqueColor = wpColor)
        }
        return glassStyle
    }

    /** Resolved glass tint strength (0..1) for a specific element [key]. */
    fun glassTintFor(key: String): Float {
        val ov = glassElements[key]
        return if (ov != null && ov.custom) {
            ov.tintStrength.coerceFiniteIn(0f, 1f, CLOCK_GLASS_TINT)
        } else {
            clockGlassTint.coerceFiniteIn(0f, 1f, CLOCK_GLASS_TINT)
        }
    }

    /** Return a bounds-clamped copy safe against stale or manually edited JSON configs. */
    fun sanitized(): PanelConfig {
        val cleanScreens = enabledMainScreens
            .filter { it in DEFAULT_MAIN_SCREENS }
            .distinct()
            .ifEmpty { DEFAULT_MAIN_SCREENS }
        val coordsOk = weatherLat != null && weatherLon != null &&
            weatherLat.isFinite() && weatherLon.isFinite() &&
            weatherLat in -90.0..90.0 && weatherLon in -180.0..180.0
        val cleanUnit = temperatureUnit.take(TEMPERATURE_UNIT_LIMIT).trim().lowercase(Locale.ROOT)
            .let { if (it in TemperatureUnit.ALL) it else TemperatureUnit.CELSIUS }
        val cleanProfiles = clockProfiles.sanitized().let { profiles ->
            if (profiles.entries.none { it.layout != null }) profiles
            else {
                val entries = profiles.entries.map { profile ->
                    profile.layout?.let { profile.copy(layout = it.sanitizedFinite()) } ?: profile
                }
                if (entries == profiles.entries) profiles else profiles.copy(entries = entries)
            }
        }
        // The group switches were removed from settings. Preserve old off states as
        // per-element overrides, then release the hidden group gates for individual controls.
        val cleanGlass = glassElements
            .filterKeys { it.isNotBlank() && it.length <= GLASS_ELEMENT_KEY_LIMIT }
            .mapValues { (_, ov) -> ov.sanitized() }
            .toMutableMap()
        fun migrateGroup(enabled: Boolean, vararg keys: String) {
            if (!enabled) for (key in keys) {
                cleanGlass[key] = (cleanGlass[key] ?: GlassElementOverride()).copy(enabled = false)
            }
        }
        migrateGroup(glassOnClock, GlassElementKey.CLOCK)
        migrateGroup(glassOnDateBattery, GlassElementKey.DATE, GlassElementKey.BATTERY, GlassElementKey.WEATHER_LINE, GlassElementKey.CAMERA)
        migrateGroup(glassOnControlCenter, GlassElementKey.QS_BRIGHTNESS, GlassElementKey.QS_AUTO,
            GlassElementKey.QS_TILE_0, GlassElementKey.QS_TILE_1, GlassElementKey.QS_TILE_2, GlassElementKey.QS_TILE_3,
            GlassElementKey.QS_SHOT, GlassElementKey.QS_RECORD)
        migrateGroup(glassOnNotifications, GlassElementKey.NOTIF_1, GlassElementKey.NOTIF_2,
            GlassElementKey.NOTIF_3, GlassElementKey.NOTIF_4, GlassElementKey.NOTIF_CLEAR, GlassElementKey.NOTIF_BANNER)
        migrateGroup(glassOnPortal, GlassElementKey.PORTAL_PANEL, GlassElementKey.PORTAL_FRONT,
            GlassElementKey.PORTAL_CLOSE, GlassElementKey.PORTAL_SLIDER)
        migrateGroup(glassOnWidgets, GlassElementKey.WIDGETS)
        migrateGroup(glassOnMedia, GlassElementKey.MEDIA_RINGS)
        migrateGroup(glassOnSliders, GlassElementKey.LOCK_SLIDER)
        fun upgradeGlassAccent(value: Int?, legacy: Int, replacement: Int): Int? =
            if (theme.isGlass && glassAccentVersion < 1 &&
                (value == legacy || value == 0xFFB14CFF.toInt() || value == 0xFFC26BFF.toInt())) replacement else value
        return copy(
            title = UpgradeIdentity.title(title).take(TITLE_LIMIT),
            font = font?.sanitized(),
            clockProfiles = cleanProfiles,
            glassAccentVersion = if (theme.isGlass) maxOf(1, glassAccentVersion) else glassAccentVersion.coerceAtLeast(0),
            closeColor = upgradeGlassAccent(closeColor, 0xFFC26BFF.toInt(), com.newrearui.launcher.rear.GlassControlColors.ACTION) ?: closeColor,
            closeInfoColor = upgradeGlassAccent(closeInfoColor, 0xFFC26BFF.toInt(), com.newrearui.launcher.rear.GlassControlColors.INFO),
            mediaPlaybackColor = upgradeGlassAccent(mediaPlaybackColor, 0xFFC26BFF.toInt(), com.newrearui.launcher.rear.GlassControlColors.DPI),
            mediaVolumeColor = upgradeGlassAccent(mediaVolumeColor, 0xFF9F7AEA.toInt(), com.newrearui.launcher.rear.GlassControlColors.WIDTH),
            lockSliderColor = upgradeGlassAccent(lockSliderColor, 0xFFC26BFF.toInt(), com.newrearui.launcher.rear.GlassControlColors.ACTION),
            portalFrameColor = upgradeGlassAccent(portalFrameColor, 0xFFB14CFF.toInt(), com.newrearui.launcher.rear.GlassControlColors.WIDTH) ?: portalFrameColor,
            portalApps = portalApps.filter { it.isNotBlank() && it.length <= PACKAGE_NAME_LIMIT }
                .distinct().take(PortalApps.MAX),
            portalConfined = portalConfined.filter { it.isNotBlank() && it.length <= PACKAGE_NAME_LIMIT }.toSet(),
            mutedNotificationPackages = mutedNotificationPackages
                .filter { it.isNotBlank() && it.length <= PACKAGE_NAME_LIMIT }.toSet(),
            privateNotificationPackages = privateNotificationPackages
                .filter { it.isNotBlank() && it.length <= PACKAGE_NAME_LIMIT }.toSet(),
            mediaCoverRadius = mediaCoverRadius.coerceFiniteIn(0f, 50f, 16f),
            mediaCoverFadePower = mediaCoverFadePower.coerceFiniteIn(0f, 1f, 0.5f),
            portalRotation = portalRotation
                .filterKeys { it.isNotBlank() && it.length <= PACKAGE_NAME_LIMIT }
                .filterValues { it in 0..3 },
            portalDpi = portalDpi
                .filterKeys { it.isNotBlank() && it.length <= PACKAGE_NAME_LIMIT }
                .mapValues { (_, v) ->
                    v.coerceIn(com.newrearui.launcher.rear.RearDensity.MIN, com.newrearui.launcher.rear.RearDensity.MAX)
                },
            portalWidth = portalWidth
                .filterKeys { it.isNotBlank() && it.length <= PACKAGE_NAME_LIMIT }
                .filterValues { it > 0 }
                .mapValues { (_, v) -> v.coerceAtMost(Panel.WIDTH) },
            weatherPlace = weatherPlace.take(WEATHER_PLACE_LIMIT),
            weatherPlaceLabel = weatherPlaceLabel.take(WEATHER_PLACE_LABEL_LIMIT),
            weatherLat = if (coordsOk) weatherLat else null,
            weatherLon = if (coordsOk) weatherLon else null,
            temperatureUnit = cleanUnit,
            materialYouPreset = materialYouPreset.take(MATERIAL_YOU_PRESET_LIMIT),
            ringLayout = ringLayout.sanitized(),
            art = art.sanitized(),
            backdrop = backdrop.sanitized(),
            video = video.sanitized(),
            rearTimeoutSeconds = RearTimeout.sanitize(rearTimeoutSeconds),
            lowBatteryAodCutoff = lowBatteryAodCutoff.coerceIn(0, 50),
            aodScheduleStartMin = aodScheduleStartMin.coerceIn(0, 24 * 60 - 1),
            aodScheduleEndMin = aodScheduleEndMin.coerceIn(0, 24 * 60 - 1),
            domeScale = domeScale.coerceFiniteIn(DOME_SCALE_MIN, DOME_SCALE_MAX, 1f),
            primaryQuickTile = if (primaryQuickTile in QUICK_TILE_MODES) primaryQuickTile else QUICK_TILE_SILENT,
            noticeBannerSeconds = noticeBannerSeconds.coerceIn(
                com.newrearui.launcher.rear.BannerTime.MIN_SECONDS,
                com.newrearui.launcher.rear.BannerTime.MAX_SECONDS,
            ),
            clockGlassTint = clockGlassTint.coerceFiniteIn(0f, 1f, CLOCK_GLASS_TINT),
            clockDualGlassOpacity = if (dualGlassOpacityVersion < 3 &&
                (kotlin.math.abs(clockDualGlassOpacity - 0.10f) < 0.005f || kotlin.math.abs(clockDualGlassOpacity - 0.20f) < 0.005f || kotlin.math.abs(clockDualGlassOpacity - 0.05f) < 0.005f)
            ) {
                0.30f
            } else {
                clockDualGlassOpacity.coerceFiniteIn(0.05f, 1.0f, 0.30f)
            },
            dualGlassOpacityVersion = 3,
            clockFace = when (clockFace) {
                in CLOCK_FACES -> clockFace
                "analog" -> FACE_DIAL
                "tall_stack", "poster" -> FACE_DUAL
                "classic" -> FACE_DIGITAL
                else -> FACE_DIGITAL
            },
            aodClockFace = aodClockFace?.let {
                when (it) {
                    in CLOCK_FACES -> it
                    "analog" -> FACE_DIAL
                    "tall_stack", "poster" -> FACE_DUAL
                    "classic" -> FACE_DIGITAL
                    else -> null
                }
            },
            verticalClockX = verticalClockX.coerceFiniteIn(0f, 1f, 0.5f),
            clockScale = clockScale.coerceFiniteIn(ELEMENT_SCALE_MIN, ELEMENT_SCALE_MAX, 1f),
            clockOffsetX = clockOffsetX.coerceFiniteIn(CLOCK_OFFSET_X_MIN, CLOCK_OFFSET_X_MAX, 0f),
            clockOffsetY = clockOffsetY.coerceFiniteIn(CLOCK_OFFSET_Y_MIN, CLOCK_OFFSET_Y_MAX, 0f),
            clockRotation = clockRotation.coerceFiniteIn(-ELEMENT_ROTATION_MAX, ELEMENT_ROTATION_MAX, 0f),
            dateScale = dateScale.coerceFiniteIn(ELEMENT_SCALE_MIN, ELEMENT_SCALE_MAX, 1f),
            dateOffsetX = dateOffsetX.coerceFiniteIn(DATE_OFFSET_X_MIN, DATE_OFFSET_X_MAX, 0f),
            dateOffsetY = dateOffsetY.coerceFiniteIn(DATE_OFFSET_Y_MIN, DATE_OFFSET_Y_MAX, 0f),
            dateRotation = dateRotation.coerceFiniteIn(-ELEMENT_ROTATION_MAX, ELEMENT_ROTATION_MAX, 0f),
            batteryScale = batteryScale.coerceFiniteIn(ELEMENT_SCALE_MIN, ELEMENT_SCALE_MAX, 1f),
            batteryOffsetX = batteryOffsetX.coerceFiniteIn(BATTERY_OFFSET_X_MIN, BATTERY_OFFSET_X_MAX, 0f),
            batteryOffsetY = batteryOffsetY.coerceFiniteIn(BATTERY_OFFSET_Y_MIN, BATTERY_OFFSET_Y_MAX, 0f),
            batteryRotation = batteryRotation.coerceFiniteIn(-ELEMENT_ROTATION_MAX, ELEMENT_ROTATION_MAX, 0f),
            batteryPctScale = batteryPctScale.coerceFiniteIn(ELEMENT_SCALE_MIN, ELEMENT_SCALE_MAX, 1f),
            batteryPctOffsetX = batteryPctOffsetX.coerceFiniteIn(BATTERY_PCT_OFFSET_X_MIN, BATTERY_PCT_OFFSET_X_MAX, 0f),
            batteryPctOffsetY = batteryPctOffsetY.coerceFiniteIn(BATTERY_PCT_OFFSET_Y_MIN, BATTERY_PCT_OFFSET_Y_MAX, 0f),
            batteryPctRotation = batteryPctRotation.coerceFiniteIn(-ELEMENT_ROTATION_MAX, ELEMENT_ROTATION_MAX, 0f),
            cameraScale = cameraScale.coerceFiniteIn(ELEMENT_SCALE_MIN, ELEMENT_SCALE_MAX, 1f),
            cameraOffsetX = cameraOffsetX.coerceFiniteIn(CAMERA_OFFSET_X_MIN, CAMERA_OFFSET_X_MAX, 0f),
            cameraOffsetY = cameraOffsetY.coerceFiniteIn(CAMERA_OFFSET_Y_MIN, CAMERA_OFFSET_Y_MAX, 0f),
            cameraRotation = cameraRotation.coerceFiniteIn(-ELEMENT_ROTATION_MAX, ELEMENT_ROTATION_MAX, 0f),
            shaderScale = shaderScale.coerceFiniteIn(0.2f, 4f, 1.3f),
            bends = bends.copy(
                scale = bends.scale.coerceFiniteIn(0.1f, 5f, 1f),
                frequency = bends.frequency.coerceFiniteIn(0.1f, 5f, 1f),
                bandWidth = bends.bandWidth.coerceFiniteIn(0.5f, 20f, 6f),
            ),
            metal = metal.copy(
                repetition = metal.repetition.coerceFiniteIn(0.5f, 12f, 1.5f),
                distortion = metal.distortion.coerceFiniteIn(0f, 1f, 0.1f),
            ),
            widgets = widgets.sanitized(),
            fitnessMainScreenFont = fitnessMainScreenFont?.sanitized(),
            glassStyle = glassStyle?.let { g ->
                g.copy(
                    intensity = g.intensity.coerceFiniteIn(0f, 2f, GlassStyle.DEFAULT.intensity),
                    blur = g.blur.coerceFiniteIn(0f, 64f, GlassStyle.DEFAULT.blur),
                    refraction = g.refraction.coerceFiniteIn(0f, 4f, GlassStyle.DEFAULT.refraction),
                    dispersion = g.dispersion.coerceFiniteIn(0f, 3f, GlassStyle.DEFAULT.dispersion),
                    opaqueness = g.opaqueness.coerceFiniteIn(0f, 1f, GlassStyle.DEFAULT.opaqueness),
                    outline = g.outline.coerceFiniteIn(0f, 2f, GlassStyle.DEFAULT.outline),
                )
            },
            glassOnClock = true, glassOnDateBattery = true, glassOnControlCenter = true,
            glassOnNotifications = true, glassOnPortal = true, glassOnWidgets = true,
            glassOnMedia = true, glassOnSliders = true,
            glassElements = cleanGlass,
            enabledMainScreens = cleanScreens,
            activeMainScreen = if (activeMainScreen in cleanScreens) activeMainScreen else cleanScreens.first(),
            aodNoticeSize = aodNoticeSize.coerceIn(0, 2),
            aodNoticeOffsetX = aodNoticeOffsetX.coerceIn(-200, 200),
            aodNoticeOffsetY = aodNoticeOffsetY.coerceIn(-200, 200),
            aodNoticePlacement = aodNoticePlacement.takeIf { it in listOf("cameras", "above_clock", "top", "bottom") } ?: "cameras",
            fitnessSteps = fitnessSteps.coerceAtLeast(0),
            fitnessStepsGoal = fitnessStepsGoal.coerceIn(1000, 50000),
            fitnessStepBuckets = List(12) { idx -> fitnessStepBuckets.getOrElse(idx) { 0 }.coerceAtLeast(0) },
            fitnessColorPreset = fitnessColorPreset.coerceIn(0, 3),
            flipToPeekSeconds = normalizeFlipToPeekSeconds(flipToPeekSeconds),
            showChargeSpeed = true,
        )
    }

    companion object {
        const val PANEL_DP = 450f / 160f
        const val ELEMENT_SCALE_MIN = 0.65f
        const val ELEMENT_SCALE_MAX = 2.0f
        const val ELEMENT_ROTATION_MAX = 90f
        const val CLOCK_OFFSET_X_MIN = -220f
        const val CLOCK_OFFSET_X_MAX = 190f
        const val CLOCK_OFFSET_Y_MIN = -125f
        const val CLOCK_OFFSET_Y_MAX = 125f
        const val DATE_OFFSET_X_MIN = -220f
        const val DATE_OFFSET_X_MAX = 115f
        const val DATE_OFFSET_Y_MIN = -135f
        const val DATE_OFFSET_Y_MAX = 190f
        const val BATTERY_OFFSET_X_MIN = -225f
        const val BATTERY_OFFSET_X_MAX = 115f
        const val BATTERY_OFFSET_Y_MIN = -85f
        const val BATTERY_OFFSET_Y_MAX = 185f
        const val BATTERY_PCT_OFFSET_X_MIN = -225f
        const val BATTERY_PCT_OFFSET_X_MAX = 225f
        const val BATTERY_PCT_OFFSET_Y_MIN = -185f
        const val BATTERY_PCT_OFFSET_Y_MAX = 185f
        const val BATTERY_PCT_DEFAULT_BIAS_X_DP = -1f
        const val BATTERY_PCT_DEFAULT_BIAS_Y_DP = 1f
        const val CAMERA_OFFSET_X_MIN = -305f
        const val CAMERA_OFFSET_X_MAX = 15f
        const val CAMERA_OFFSET_Y_MIN = -180f
        const val CAMERA_OFFSET_Y_MAX = 20f

        const val MAIN_SCREEN_CLOCK = "CLOCK"
        const val MAIN_SCREEN_MI_FITNESS = "MI_FITNESS"
        const val MAIN_SCREEN_WEATHER = "WEATHER"
        val DEFAULT_MAIN_SCREENS = listOf(MAIN_SCREEN_CLOCK, MAIN_SCREEN_MI_FITNESS, MAIN_SCREEN_WEATHER)

        val DEFAULT = PanelConfig()

        /** The clock's glass tint before it could be set: a wash of its colour, not the colour. */
        const val CLOCK_GLASS_TINT = 0.35f

        const val FACE_DIGITAL = "digital"
        const val FACE_MAGAZINE = "magazine"
        const val FACE_DIAL = "dial"
        const val FACE_BOLD_STACK = "bold_stack"
        const val FACE_CONDENSED = "condensed"
        const val FACE_EASTERN = "eastern"
        const val FACE_SPLIT = "split"
        const val FACE_CORNER = "corner"
        const val FACE_DUAL = "dual"
        val CLOCK_FACES = listOf(
            FACE_DIGITAL,
            FACE_MAGAZINE,
            FACE_DIAL,
            FACE_BOLD_STACK,
            FACE_CONDENSED,
            FACE_EASTERN,
            FACE_SPLIT,
            FACE_CORNER,
            FACE_DUAL,
        )
        const val QUICK_TILE_SILENT = "silent"
        const val QUICK_TILE_DND = "dnd"
        const val QUICK_TILE_TORCH = "torch"
        val QUICK_TILE_MODES = setOf(QUICK_TILE_SILENT, QUICK_TILE_DND, QUICK_TILE_TORCH)
        const val DOME_SCALE_MIN = 0.75f
        const val DOME_SCALE_MAX = 1.35f

        val FLIP_TO_PEEK_OPTIONS = listOf(5, 10, 15, 20, 25, 30)
        const val FLIP_TO_PEEK_DEFAULT_SECONDS = 10

        fun normalizeFlipToPeekSeconds(seconds: Int): Int {
            val clamped = seconds.coerceIn(5, 30)
            return ((clamped + 2) / 5) * 5
        }

        /**
         * Lenient so a newer payload cannot crash an older :rear process mid-install — nor
         * wipe the config: a value an older build does not know (a new enum name, say) is
         * read as that field's default (coerceInputValues), not the whole config's.
         */
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }

        fun encode(config: PanelConfig): String = json.encodeToString(serializer(), config.sanitized())

        private fun mergeJsonDefaults(defaultObj: JsonObject, partialObj: JsonObject): JsonObject {
            val merged = LinkedHashMap<String, JsonElement>(defaultObj)
            for ((k, v) in partialObj) {
                val defChild = defaultObj[k]
                merged[k] = if (defChild is JsonObject && v is JsonObject) {
                    mergeJsonDefaults(defChild, v)
                } else {
                    v
                }
            }
            return JsonObject(merged)
        }

        private fun decodeObjectRecoveringFields(fields: JsonObject): PanelConfig {
            runCatching { return json.decodeFromJsonElement(serializer(), fields) }
            val defaults = runCatching {
                json.encodeToJsonElement(serializer(), DEFAULT) as? JsonObject
            }.getOrNull() ?: return DEFAULT
            val recovered = LinkedHashMap<String, JsonElement>(defaults)
            for ((key, value) in fields) {
                val default = defaults[key] ?: continue
                val candidate = (default as? JsonObject)?.let { defSub ->
                    if (value is JsonObject) mergeJsonDefaults(defSub, value) else value
                } ?: value
                val probe = JsonObject(mapOf(key to candidate))
                if (runCatching { json.decodeFromJsonElement(serializer(), probe) }.isSuccess) {
                    recovered[key] = candidate
                }
            }
            return runCatching {
                json.decodeFromJsonElement(serializer(), JsonObject(recovered))
            }.getOrDefault(DEFAULT)
        }

        /** Never throws; recovers valid fields per-key if a single JSON field is corrupted. */
        fun decode(raw: String?): PanelConfig =
            if (raw.isNullOrBlank()) DEFAULT
            else try {
                val parsed = json.parseToJsonElement(raw) as? JsonObject ?: return DEFAULT
                // The legacy palette rewrite is a one-time migration. A config this build
                // wrote carries glassAccentVersion, so a colour the user picked that happens
                // to equal an old palette entry must survive the round trip.
                val source = if ("glassAccentVersion" in parsed) raw else repurpled(raw)
                val normalized = UpgradeIdentity.config(source)
                val fields = if (source == raw && normalized == source) parsed
                    else json.parseToJsonElement(normalized) as? JsonObject ?: return DEFAULT
                val decoded = decodeObjectRecoveringFields(fields)
                val wasMiuix = decoded.theme == PanelTheme.MIUIX
                decoded.copy(
                    glassAccentVersion = if ("glassAccentVersion" in fields) decoded.glassAccentVersion else 0,
                    dualGlassOpacityVersion = if ("dualGlassOpacityVersion" in fields) decoded.dualGlassOpacityVersion else 0,
                    theme = if (decoded.theme == PanelTheme.ORIGINAL || wasMiuix) PanelTheme.GLASS else decoded.theme,
                    glassHyperOsControlCenter = if (wasMiuix && "glassHyperOsControlCenter" !in fields) true else decoded.glassHyperOsControlCenter,
                    backdropKind = if ("backdropKind" !in fields && decoded.backdrop.imagePath == null &&
                        "shader" !in fields && "video" !in fields
                    ) {
                        BackdropKind.COLOR
                    } else decoded.backdropKind,
                    portalBorder = if ("portalBorder" !in fields) true else decoded.portalBorder,
                    pocketMode = true,
                    showChargeSpeed = true,
                ).sanitized()
            } catch (_: Exception) {
                DEFAULT
            }

        /**
         * The app's old colours become the purple wherever a stored config has them, in any field
         * and nested settings: defaults are stored written out (encodeDefaults), so without this a
         * phone updating would keep the green and the yellow on its back. An exact match, so
         * any other colour somebody picked stays. In the text, for there being dozens of fields.
         */
        private fun repurpled(raw: String): String {
            if (OLD_COLORS.keys.none { raw.contains(it) }) return raw
            val parsed = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return raw
            return rewriteLegacyColors(parsed, keyHint = "").toString()
        }

        private fun isColorFieldKey(key: String): Boolean =
            key.endsWith("Color", ignoreCase = true) ||
                key.endsWith("Color2", ignoreCase = true) ||
                key.endsWith("Tint", ignoreCase = true) ||
                key in COLOR_KEYS

        private fun rewriteLegacyColors(el: JsonElement, keyHint: String): JsonElement = when (el) {
            is JsonObject -> JsonObject(el.mapValues { (k, v) -> rewriteLegacyColors(v, k) })
            is JsonArray -> JsonArray(el.map { rewriteLegacyColors(it, keyHint) })
            is JsonPrimitive -> {
                if (keyHint != "fontColor" && isColorFieldKey(keyHint) && !el.isString) {
                    OLD_COLORS[el.content]?.let { JsonPrimitive(it.toInt()) } ?: el
                } else el
            }
        }

        private val COLOR_KEYS = setOf("color", "tint", "background", "notificationBg", "mascotBody", "rampColors")
        private val OLD_COLORS = mapOf(
            0xFFB5BD68.toInt() to Panel.Palette.WORK,
            0xFF28FF85.toInt() to Panel.Palette.WORK,
            0xFFE7FF00.toInt() to 0xFFC26BFF.toInt(),
            0xFFFFFF78.toInt() to Panel.Palette.PERSONAL,
        ).entries.associate { (old, new) -> old.toString() to new.toString() }
    }
}

/** Rear screen sleep timeout presets, in seconds (0 = never). */
object RearTimeout {
    const val DEFAULT_SECONDS = 15
    const val NEVER = 0
    val OPTIONS = listOf(5, 10, 15, 30, 60, 120, 180, 300, 600, NEVER)

    fun sanitize(seconds: Int): Int = if (seconds in OPTIONS) seconds else DEFAULT_SECONDS

    /** Timeout in milliseconds, or -1L when set to [NEVER]. */
    fun ms(seconds: Int): Long {
        val clean = sanitize(seconds)
        return if (clean == NEVER) -1L else clean * 1_000L
    }

    fun label(seconds: Int): String = when (val clean = sanitize(seconds)) {
        NEVER -> "Never"
        60 -> "1 min"
        120 -> "2 min"
        180 -> "3 min"
        300 -> "5 min"
        600 -> "10 min"
        else -> "${clean}s"
    }

    fun summary(seconds: Int): String = when (val clean = sanitize(seconds)) {
        NEVER -> "Never (keeps rear screen always on)"
        60 -> "1 minute"
        120 -> "2 minutes"
        180 -> "3 minutes"
        300 -> "5 minutes"
        600 -> "10 minutes"
        else -> "$clean seconds"
    }
}

/** Pure power-policy helpers for AOD scheduling, DND pause, and low-battery protection. */
object PowerSchedule {
    const val DEFAULT_START_MIN = 23 * 60
    const val DEFAULT_END_MIN = 7 * 60

    enum class PauseReason { NONE, LOW_BATTERY, DND, SCHEDULE }

    /** True when [minuteOfDay] (0..1439) falls inside [[startMin], [endMin]), handling overnight wrap. */
    fun inWindow(minuteOfDay: Int, startMin: Int, endMin: Int): Boolean {
        val m = ((minuteOfDay % (24 * 60)) + 24 * 60) % (24 * 60)
        val s = startMin.coerceIn(0, 24 * 60 - 1)
        val e = endMin.coerceIn(0, 24 * 60 - 1)
        if (s == e) return false
        return if (s < e) m in s until e else m >= s || m < e
    }

    fun pauseReason(
        alwaysOn: Boolean,
        lowBatteryCutoff: Int,
        batteryPercent: Int,
        charging: Boolean,
        pauseOnDnd: Boolean,
        dndActive: Boolean,
        scheduleEnabled: Boolean,
        minuteOfDay: Int,
        startMin: Int,
        endMin: Int,
    ): PauseReason {
        if (!alwaysOn) return PauseReason.NONE
        if (!charging && lowBatteryCutoff > 0 && batteryPercent in 0..lowBatteryCutoff) {
            return PauseReason.LOW_BATTERY
        }
        if (pauseOnDnd && dndActive) return PauseReason.DND
        if (scheduleEnabled && inWindow(minuteOfDay, startMin, endMin)) return PauseReason.SCHEDULE
        return PauseReason.NONE
    }

    fun effectiveTimeoutMs(
        configuredTimeoutMs: Long,
        lowBatteryCutoff: Int,
        batteryPercent: Int,
        charging: Boolean,
    ): Long {
        if (!charging && lowBatteryCutoff > 0 && batteryPercent in 0..lowBatteryCutoff) {
            return if (configuredTimeoutMs <= 0L) 10_000L else minOf(configuredTimeoutMs, 10_000L)
        }
        return configuredTimeoutMs
    }

    fun formatMinutes(totalMinutes: Int): String {
        val m = ((totalMinutes % (24 * 60)) + 24 * 60) % (24 * 60)
        return String.format(Locale.ROOT, "%02d:%02d", m / 60, m % 60)
    }
}
