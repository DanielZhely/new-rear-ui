package dev.kb896.aiusage.rear

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.kb896.aiusage.Panel
import dev.kb896.aiusage.R
import dev.kb896.aiusage.data.ChargingWidgetConfig
import dev.kb896.aiusage.data.HourlyForecast
import dev.kb896.aiusage.data.Condition
import dev.kb896.aiusage.data.NoteWidgetConfig
import dev.kb896.aiusage.data.PanelConfig
import dev.kb896.aiusage.data.PanelTheme
import dev.kb896.aiusage.data.SystemWidgetConfig
import dev.kb896.aiusage.data.TemperatureUnit
import dev.kb896.aiusage.data.TimerWidgetConfig
import dev.kb896.aiusage.data.WeatherReading
import dev.kb896.aiusage.data.WeatherWidgetConfig
import dev.kb896.aiusage.data.WidgetFrame
import dev.kb896.aiusage.data.WidgetSlot
import dev.kb896.aiusage.data.WidgetStyle
import dev.kb896.aiusage.data.WidgetsConfig
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class WidgetId { CHARGING, WEATHER, SYSTEM, TIMER, NOTE, FITNESS }

data class WidgetBox(
    val id: WidgetId,
    val slot: WidgetSlot,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

data class ChargingSnapshot(
    val percent: Int,
    val plugged: Boolean,
    val watts: Float,
    val currentMa: Int,
    val voltageMv: Int,
    val tempC: Float,
    val statusLabel: String,
    val healthLabel: String,
    val capacityMah: Int = 0,
    val etaMinutes: Int = -1,
    val cycleCount: Int = 0,
    val technology: String = "",
)

data class SystemSnapshot(
    val ramUsedGb: Float,
    val ramTotalGb: Float,
    val ramUsedPct: Int,
    val storageFreeGb: Float,
    val storageTotalGb: Float,
    val storageUsedPct: Int,
    val uptimeMs: Long,
    val ramFreeGb: Float = (ramTotalGb - ramUsedGb).coerceAtLeast(0f),
    val cpuCores: Int = 8,
    val cpuGhz: Float = 0f,
    val refreshHz: Int = 120,
    val androidVersion: String = "16",
)

/**
 * Pure non-Android layout and formatting helpers for all 5 configurable rear widgets.
 * Kept isolated from Canvas so unit tests verify bounds, slots, timer math and units cleanly.
 */
object WidgetLayout {
    const val SAFE_LEFT = Panel.CUTOUT_RIGHT + 8f // 304f
    const val SAFE_RIGHT = Panel.WIDTH - 8f // 896f
    const val SAFE_TOP = 14f
    const val SAFE_BOTTOM = Panel.HEIGHT - 14f // 558f

    private val DIGITAL_AUTO_ORDER = listOf(
        WidgetSlot.TOP_LEFT,
        WidgetSlot.TOP_RIGHT,
        WidgetSlot.BOTTOM_LEFT,
        WidgetSlot.BOTTOM_RIGHT,
        WidgetSlot.TOP_CENTER,
        WidgetSlot.LEFT_RAIL,
        WidgetSlot.RIGHT_RAIL,
        WidgetSlot.BOTTOM_CENTER,
    )

    private val ANALOG_AUTO_ORDER = listOf(
        WidgetSlot.LEFT_RAIL,
        WidgetSlot.RIGHT_RAIL,
        WidgetSlot.BOTTOM_LEFT,
        WidgetSlot.BOTTOM_RIGHT,
        WidgetSlot.TOP_LEFT,
        WidgetSlot.TOP_RIGHT,
        WidgetSlot.BOTTOM_CENTER,
        WidgetSlot.TOP_CENTER,
    )

    fun isWidgetVisible(id: WidgetId, widgets: WidgetsConfig, chargingPlugged: Boolean): Boolean = when (id) {
        WidgetId.CHARGING -> widgets.charging.frame.enabled && (!widgets.charging.onlyWhileCharging || chargingPlugged)
        WidgetId.WEATHER -> widgets.weather.frame.enabled
        WidgetId.SYSTEM -> widgets.system.frame.enabled
        WidgetId.TIMER -> widgets.timer.frame.enabled
        WidgetId.NOTE -> widgets.note.frame.enabled
        WidgetId.FITNESS -> widgets.fitness.frame.enabled
    }

    fun frameFor(id: WidgetId, widgets: WidgetsConfig): WidgetFrame = when (id) {
        WidgetId.CHARGING -> widgets.charging.frame
        WidgetId.WEATHER -> widgets.weather.frame
        WidgetId.SYSTEM -> widgets.system.frame
        WidgetId.TIMER -> widgets.timer.frame
        WidgetId.NOTE -> widgets.note.frame
        WidgetId.FITNESS -> widgets.fitness.frame
    }

    fun resolveSlots(
        widgets: WidgetsConfig,
        chargingPlugged: Boolean,
        analogClock: Boolean,
        topClearance: Float = 0f,
    ): List<WidgetBox> {
        val visible = WidgetId.entries.filter { isWidgetVisible(it, widgets, chargingPlugged) }
        if (visible.isEmpty()) return emptyList()

        val occupied = mutableSetOf<WidgetSlot>()
        val assigned = linkedMapOf<WidgetId, WidgetSlot>()

        // Explicit slots reserve first so AUTO widgets flow cleanly around them.
        for (id in visible) {
            val chosen = frameFor(id, widgets).slot
            if (chosen != WidgetSlot.AUTO) {
                assigned[id] = chosen
                occupied.add(chosen)
            }
        }
        val order = if (analogClock) ANALOG_AUTO_ORDER else DIGITAL_AUTO_ORDER
        for (id in visible) {
            if (id in assigned) continue
            val slot = order.firstOrNull { !overlapsOccupied(it, occupied) }
                ?: order.firstOrNull { it !in occupied }
                ?: WidgetSlot.TOP_CENTER
            assigned[id] = slot
            occupied.add(slot)
        }

        return visible.map { id ->
            val slot = assigned.getValue(id)
            val scale = frameFor(id, widgets).scale.coerceIn(0.75f, 1.35f)
            slotBounds(id, slot, scale, topClearance = topClearance)
        }
    }

    private fun overlapsOccupied(candidate: WidgetSlot, occupied: Set<WidgetSlot>): Boolean {
        if (candidate in occupied) return true
        return when (candidate) {
            WidgetSlot.TOP_CENTER -> WidgetSlot.TOP_LEFT in occupied || WidgetSlot.TOP_RIGHT in occupied
            WidgetSlot.TOP_LEFT, WidgetSlot.TOP_RIGHT -> WidgetSlot.TOP_CENTER in occupied
            WidgetSlot.BOTTOM_CENTER -> WidgetSlot.BOTTOM_LEFT in occupied || WidgetSlot.BOTTOM_RIGHT in occupied
            WidgetSlot.BOTTOM_LEFT, WidgetSlot.BOTTOM_RIGHT -> WidgetSlot.BOTTOM_CENTER in occupied
            else -> false
        }
    }

    fun visibleIds(widgets: WidgetsConfig, chargingPlugged: Boolean): List<WidgetId> =
        WidgetId.entries.filter { isWidgetVisible(it, widgets, chargingPlugged) }

    /** Fullscreen single-widget hero box used when horizontal carousel swipe is active. */
    fun carouselHeroBox(id: WidgetId, frame: WidgetFrame, hasMultiple: Boolean): WidgetBox {
        val minX = SAFE_LEFT
        val maxX = SAFE_RIGHT
        val minY = SAFE_TOP
        val maxY = if (hasMultiple) 526f else SAFE_BOTTOM
        val scale = frame.scale.coerceIn(0.75f, 1.35f)
        val factor = (0.94f + (scale - 0.75f) * 0.10f).coerceIn(0.94f, 1.0f)
        val w = (maxX - minX) * factor
        val h = (maxY - minY) * factor
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        return WidgetBox(id, WidgetSlot.AUTO, cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
    }

    /** Arrange enabled widgets cleanly across the entire rear display right of the cameras on a strict flush grid. */
    fun resolveFullscreenSlots(
        widgets: WidgetsConfig,
        chargingPlugged: Boolean,
    ): List<WidgetBox> {
        val visible = WidgetId.entries.filter { isWidgetVisible(it, widgets, chargingPlugged) }
        if (visible.isEmpty()) return emptyList()

        val minX = SAFE_LEFT
        val maxX = SAFE_RIGHT
        val minY = SAFE_TOP
        val maxY = SAFE_BOTTOM
        val gap = 10f
        val fullW = maxX - minX
        val fullH = maxY - minY
        val halfW = (fullW - gap) * 0.5f
        val halfH = (fullH - gap) * 0.5f
        val thirdW = (fullW - gap * 2f) / 3f

        val rects = when (visible.size) {
            1 -> listOf(floatArrayOf(minX, minY, maxX, maxY))
            2 -> listOf(
                floatArrayOf(minX, minY, minX + halfW, maxY),
                floatArrayOf(minX + halfW + gap, minY, maxX, maxY),
            )
            3 -> listOf(
                floatArrayOf(minX, minY, minX + halfW, minY + halfH),
                floatArrayOf(minX + halfW + gap, minY, maxX, minY + halfH),
                floatArrayOf(minX, minY + halfH + gap, maxX, maxY),
            )
            4 -> listOf(
                floatArrayOf(minX, minY, minX + halfW, minY + halfH),
                floatArrayOf(minX + halfW + gap, minY, maxX, minY + halfH),
                floatArrayOf(minX, minY + halfH + gap, minX + halfW, maxY),
                floatArrayOf(minX + halfW + gap, minY + halfH + gap, maxX, maxY),
            )
            5 -> listOf(
                floatArrayOf(minX, minY, minX + thirdW, minY + halfH),
                floatArrayOf(minX + thirdW + gap, minY, minX + thirdW * 2f + gap, minY + halfH),
                floatArrayOf(minX + thirdW * 2f + gap * 2f, minY, maxX, minY + halfH),
                floatArrayOf(minX, minY + halfH + gap, minX + halfW, maxY),
                floatArrayOf(minX + halfW + gap, minY + halfH + gap, maxX, maxY),
            )
            else -> listOf(
                floatArrayOf(minX, minY, minX + thirdW, minY + halfH),
                floatArrayOf(minX + thirdW + gap, minY, minX + thirdW * 2f + gap, minY + halfH),
                floatArrayOf(minX + thirdW * 2f + gap * 2f, minY, maxX, minY + halfH),
                floatArrayOf(minX, minY + halfH + gap, minX + thirdW, maxY),
                floatArrayOf(minX + thirdW + gap, minY + halfH + gap, minX + thirdW * 2f + gap, maxY),
                floatArrayOf(minX + thirdW * 2f + gap * 2f, minY + halfH + gap, maxX, maxY),
            )
        }

        // Keep every card flush to its exact grid cell so edges and gutters stay 100% aligned.
        return visible.mapIndexed { idx, id ->
            val r = rects[idx]
            WidgetBox(id, WidgetSlot.AUTO, r[0], r[1], r[2], r[3])
        }
    }

    /** Compute scaled slot rectangle clamped cleanly inside rear display bounds right of cameras. */
    fun slotBounds(id: WidgetId, slot: WidgetSlot, scale: Float, topClearance: Float = 0f): WidgetBox {
        val topY = maxOf(16f, topClearance)
        val (baseL, baseT, baseR, baseB) = when (slot) {
            WidgetSlot.TOP_LEFT -> floatArrayOf(310f, topY, 594f, maxOf(164f, topY + 118f))
            WidgetSlot.TOP_CENTER -> floatArrayOf(406f, topY, 794f, maxOf(152f, topY + 110f))
            WidgetSlot.TOP_RIGHT -> floatArrayOf(606f, topY, 890f, maxOf(164f, topY + 118f))
            WidgetSlot.BOTTOM_LEFT -> floatArrayOf(310f, 412f, 594f, 554f)
            WidgetSlot.BOTTOM_CENTER -> floatArrayOf(406f, 420f, 794f, 554f)
            WidgetSlot.BOTTOM_RIGHT -> floatArrayOf(606f, 412f, 890f, 554f)
            WidgetSlot.LEFT_RAIL -> floatArrayOf(306f, maxOf(178f, topY + 128f), 456f, 396f)
            WidgetSlot.RIGHT_RAIL -> floatArrayOf(744f, maxOf(178f, topY + 128f), 894f, 396f)
            WidgetSlot.AUTO -> floatArrayOf(310f, topY, 594f, maxOf(164f, topY + 118f))
        }
        val baseW = baseR - baseL
        val baseH = baseB - baseT
        val cappedScale = scale.coerceIn(0.75f, 1.04f)
        val scaledW = (baseW * cappedScale).coerceAtMost(SAFE_RIGHT - SAFE_LEFT)
        val scaledH = (baseH * cappedScale).coerceAtMost(SAFE_BOTTOM - SAFE_TOP)

        val l = when (slot) {
            WidgetSlot.TOP_RIGHT, WidgetSlot.BOTTOM_RIGHT, WidgetSlot.RIGHT_RAIL -> baseR - scaledW
            WidgetSlot.TOP_CENTER, WidgetSlot.BOTTOM_CENTER -> (baseL + baseR - scaledW) * 0.5f
            else -> baseL
        }.coerceIn(SAFE_LEFT, SAFE_RIGHT - scaledW)

        val t = when (slot) {
            WidgetSlot.BOTTOM_LEFT, WidgetSlot.BOTTOM_CENTER, WidgetSlot.BOTTOM_RIGHT -> baseB - scaledH
            WidgetSlot.LEFT_RAIL, WidgetSlot.RIGHT_RAIL -> (baseT + baseB - scaledH) * 0.5f
            else -> baseT
        }.coerceIn(SAFE_TOP, SAFE_BOTTOM - scaledH)

        return WidgetBox(id, slot, l, t, l + scaledW, t + scaledH)
    }
}

object WidgetFormatters {
    fun formatWatts(watts: Float, plugged: Boolean): String = when {
        watts >= 10f -> String.format(Locale.US, "%.1f W", watts)
        watts > 0.05f -> String.format(Locale.US, "%.1f W", watts)
        plugged -> "0.0 W"
        else -> "Idle"
    }

    fun formatCurrent(ma: Int, unit: String): String {
        val absMa = abs(ma)
        return if (unit == "A") String.format(Locale.US, "%.2f A", absMa / 1000f)
        else "$absMa mA"
    }

    fun formatVoltage(mv: Int, unit: String): String {
        if (mv <= 0) return "--"
        return if (unit == "mV") "$mv mV"
        else String.format(Locale.US, "%.2f V", mv / 1000f)
    }

    fun formatBatteryTemp(tempC: Float, tempUnit: String, globalFahrenheit: Boolean): String {
        val useF = when (tempUnit) {
            "F" -> true
            "C" -> false
            else -> globalFahrenheit
        }
        return if (useF) String.format(Locale.US, "%.0f°F", tempC * 9f / 5f + 32f)
        else String.format(Locale.US, "%.1f°C", tempC)
    }

    fun formatSpeedTier(watts: Float, plugged: Boolean): String = when {
        !plugged -> "Battery"
        watts >= 45f -> "HyperCharge"
        watts >= 20f -> "Fast PD"
        watts >= 8f -> "Standard"
        else -> "Slow"
    }

    fun formatEta(minutes: Int, plugged: Boolean, percent: Int): String = when {
        percent >= 100 -> "Full"
        !plugged -> "Unplugged"
        minutes <= 0 -> "Estimating"
        minutes >= 60 -> {
            val h = minutes / 60
            val m = minutes % 60
            if (m == 0) "~${h}h" else "~${h}h ${m}m"
        }
        else -> "~${minutes}m left"
    }

    fun formatWind(windKmh: Float, unit: String): String = when (unit) {
        "MPH" -> "${(windKmh * 0.621371f).roundToInt()} mph"
        "MS" -> String.format(Locale.US, "%.1f m/s", windKmh / 3.6f)
        else -> "${windKmh.roundToInt()} km/h"
    }

    fun formatTempShort(tempC: Float, unitOverride: String, globalFahrenheit: Boolean): String {
        val useF = when (unitOverride) {
            "F" -> true
            "C" -> false
            else -> globalFahrenheit
        }
        val value = if (useF) tempC * 9f / 5f + 32f else tempC
        return "${value.roundToInt()}°"
    }

    fun formatWeatherTemp(tempC: Float, unitOverride: String, globalFahrenheit: Boolean, decimals: Boolean): String {
        val useF = when (unitOverride) {
            "F" -> true
            "C" -> false
            else -> globalFahrenheit
        }
        val value = if (useF) tempC * 9f / 5f + 32f else tempC
        val suffix = if (useF) "°F" else "°C"
        return if (decimals) String.format(Locale.US, "%.1f%s", value, suffix)
        else "${value.roundToInt()}$suffix"
    }

    fun formatFreshness(fetchedAtMs: Long, nowWallMs: Long): String {
        if (fetchedAtMs <= 0L) return "Sample"
        val mins = ((nowWallMs - fetchedAtMs).coerceAtLeast(0L) / 60_000L).toInt()
        return when {
            mins < 1 -> "Now"
            mins < 60 -> "${mins}m ago"
            else -> "${mins / 60}h ago"
        }
    }

    fun formatClockCountdown(remainingMs: Long): String {
        val totalSeconds = ((remainingMs + 999L) / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }

    fun formatUptime(uptimeMs: Long): String {
        val mins = (uptimeMs / 60_000L).coerceAtLeast(0L)
        val days = mins / (60 * 24)
        val hours = (mins / 60) % 24
        val remMins = mins % 60
        return when {
            days > 0 -> "${days}d ${hours}h"
            hours > 0 -> "${hours}h ${remMins}m"
            else -> "${remMins}m"
        }
    }

    fun formatTargetCountdown(targetDateIso: String, today: LocalDate = LocalDate.now()): String? {
        val clean = targetDateIso.trim()
        if (clean.isEmpty()) return null
        val target = runCatching { LocalDate.parse(clean) }.getOrNull() ?: return null
        val days = ChronoUnit.DAYS.between(today, target)
        return when {
            days == 0L -> "Today!"
            days == 1L -> "Tomorrow"
            days > 1L -> "${days}d left"
            days == -1L -> "Yesterday"
            else -> "${-days}d ago"
        }
    }
}

/** Deterministic runtime state for the Focus / Countdown timer widget. */
class WidgetTimerRuntime {
    var running: Boolean = false
        private set
    var completedSessions: Int = 0
        private set
    private var lastMinutes: Int = 25
    private var storedRemainingMs: Long = 25 * 60_000L
    private var startedAtMs: Long = 0L

    fun syncConfig(minutes: Int) {
        val clamped = minutes.coerceIn(1, 180)
        if (!running && storedRemainingMs == lastMinutes * 60_000L && clamped != lastMinutes) {
            storedRemainingMs = clamped * 60_000L
        }
        lastMinutes = clamped
    }

    fun toggle(nowMs: Long, config: TimerWidgetConfig) {
        syncConfig(config.durationMinutes)
        val rem = remainingMs(nowMs, config)
        if (running) {
            storedRemainingMs = rem
            running = false
        } else {
            storedRemainingMs = if (rem <= 0L) config.durationMinutes.coerceIn(1, 180) * 60_000L else rem
            startedAtMs = nowMs
            running = true
        }
    }

    fun reset(config: TimerWidgetConfig) {
        val clamped = config.durationMinutes.coerceIn(1, 180)
        lastMinutes = clamped
        running = false
        storedRemainingMs = clamped * 60_000L
        startedAtMs = 0L
    }

    fun remainingMs(nowMs: Long, config: TimerWidgetConfig): Long {
        syncConfig(config.durationMinutes)
        if (!running) return storedRemainingMs.coerceAtLeast(0L)
        val elapsed = (nowMs - startedAtMs).coerceAtLeast(0L)
        val left = (storedRemainingMs - elapsed).coerceAtLeast(0L)
        if (left == 0L) {
            running = false
            storedRemainingMs = 0L
            completedSessions++
        }
        return left
    }

    fun endTimeLabel(nowMs: Long, nowWallMs: Long, config: TimerWidgetConfig, is24h: Boolean = true): String {
        val total = config.durationMinutes.coerceIn(1, 180) * 60_000L
        val rem = remainingMs(nowMs, config)
        if (!running) {
            if (rem <= 0L) return "Done"
            if (rem < total) return "Paused"
        }
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = nowWallMs + rem }
        val h = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val m = cal.get(java.util.Calendar.MINUTE)
        return if (is24h) String.format(Locale.US, "Ends %02d:%02d", h, m)
        else {
            val h12 = ((h + 11) % 12) + 1
            val suffix = if (h < 12) "am" else "pm"
            String.format(Locale.US, "Ends %d:%02d%s", h12, m, suffix)
        }
    }

    fun progress(nowMs: Long, config: TimerWidgetConfig): Float {
        val total = (config.durationMinutes.coerceIn(1, 180) * 60_000L).toFloat()
        val left = remainingMs(nowMs, config).toFloat()
        return ((total - left) / total).coerceIn(0f, 1f)
    }

    fun statusLabel(nowMs: Long, config: TimerWidgetConfig): String {
        val total = config.durationMinutes.coerceIn(1, 180) * 60_000L
        val left = remainingMs(nowMs, config)
        return when {
            running -> "Running"
            left <= 0L -> "Done"
            left < total -> "Paused"
            else -> "Ready"
        }
    }
}

/** Reads device telemetry (with short cache TTL so 120Hz animations allocate nothing) and paints all 5 widgets. */
class RearWidgetsRenderer(private val context: Context) {

    val timerRuntime = WidgetTimerRuntime()
    private val fitnessRenderer = MainScreensRenderer()

    private val rectTmp = RectF()
    private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
    }
    private val bgSkyPaint = Paint()
    private val bgEffectPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastSkyKey = 0L
    private var lastSkyY = Float.NaN
    private var lastSkyH = Float.NaN
    private var lastSkyShader: LinearGradient? = null
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val skyBitmapCache = HashMap<Int, android.graphics.Bitmap?>()
    private val dstRect = RectF()
    private var activeFace: PanelType.Face? = null
    private var activeFallbackTypeface: Typeface? = null
    private var activeBold = false
    private var cachedToday: LocalDate = LocalDate.now()
    private var cachedTodayMs: Long = 0L

    private fun skyBitmap(resId: Int): android.graphics.Bitmap? =
        skyBitmapCache.getOrPut(resId) {
            runCatching { android.graphics.BitmapFactory.decodeResource(context.resources, resId) }.getOrNull()
        }

    private fun todayCached(nowMs: Long): LocalDate {
        if (nowMs - cachedTodayMs !in 0L..60_000L) {
            cachedTodayMs = nowMs
            cachedToday = LocalDate.now()
        }
        return cachedToday
    }

    private fun applyFont(face: PanelType.Face?, fallback: Typeface?, bold: Boolean) {
        if (face != null) {
            if (face !== activeFace || bold != activeBold) {
                face.set(textPaint, if (bold) PanelType.TITLE else PanelType.BODY)
                activeFace = face
                activeFallbackTypeface = null
                activeBold = bold
            }
        } else {
            if (activeFace != null || fallback !== activeFallbackTypeface || bold != activeBold) {
                textPaint.fontVariationSettings = null
                textPaint.typeface = Typeface.create(fallback, if (bold) Typeface.BOLD else Typeface.NORMAL)
                activeFace = null
                activeFallbackTypeface = fallback
                activeBold = bold
            }
        }
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glyphPath = Path()
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    val timerToggleBounds = RectF()
    val timerResetBounds = RectF()
    val noteCounterBounds = RectF()
    var noteTapCount: Int = 0
        private set

    fun incrementNoteCounter() {
        noteTapCount++
    }

    fun resetNoteCounter() {
        noteTapCount = 0
    }

    private var lastChargeSampleMs = -10_000L
    private var cachedCharge = ChargingSnapshot(78, true, 24.6f, 2750, 8950, 32.4f, "Fast AC", "Good", 3900, 26, 42, "Li-poly")
    private var lastSysSampleMs = -10_000L
    private var cachedSys = SystemSnapshot(6.2f, 16f, 39, 184f, 512f, 64, 51_840_000L, 9.8f, 8, 2.6f, 120, "16")
    private val xiaomiWeatherCache = HashMap<Int, Drawable?>()

    private fun xiaomiWeatherDrawable(sample: WeatherReading): Drawable? {
        val resId = when (sample.condition) {
            Condition.CLEAR_DAY -> R.drawable.xiaomi_weather_clear
            Condition.CLEAR_NIGHT -> R.drawable.xiaomi_weather_clear_night
            Condition.PARTLY -> if (sample.isDay) R.drawable.xiaomi_weather_cloudy else R.drawable.xiaomi_weather_cloudy_night
            Condition.OVERCAST -> R.drawable.xiaomi_weather_overcast
            Condition.FOG -> if (sample.isDay) R.drawable.xiaomi_weather_fog else R.drawable.xiaomi_weather_fog_night
            Condition.DRIZZLE -> R.drawable.xiaomi_weather_light_rain
            Condition.RAIN -> R.drawable.xiaomi_weather_moderate_rain
            Condition.SHOWERS -> R.drawable.xiaomi_weather_heavy_rain
            Condition.SNOW -> R.drawable.xiaomi_weather_light_snow
            Condition.THUNDER -> R.drawable.xiaomi_weather_thunder_storm
        }
        return xiaomiWeatherCache.getOrPut(resId) {
            runCatching { ContextCompat.getDrawable(context, resId)?.mutate() }.getOrNull()
        }
    }

    fun chargingSnapshot(nowMs: Long): ChargingSnapshot {
        if (nowMs - lastChargeSampleMs in 0L..900L) return cachedCharge
        lastChargeSampleMs = nowMs
        cachedCharge = readChargingSnapshot()
        return cachedCharge
    }

    fun systemSnapshot(nowMs: Long): SystemSnapshot {
        if (nowMs - lastSysSampleMs in 0L..1900L) return cachedSys
        lastSysSampleMs = nowMs
        cachedSys = readSystemSnapshot()
        return cachedSys
    }

    private fun readChargingSnapshot(): ChargingSnapshot = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else 72
        val pluggedInt = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val plugged = pluggedInt != 0
        val mv = (intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0).coerceAtLeast(0)
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val bm = context.getSystemService(BatteryManager::class.java)
        val rawCurrent = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        val absCur = abs(rawCurrent.toLong())
        val ma = (if (absCur > 12_000L || (!plugged && absCur > 2_500L)) absCur / 1000L else absCur).toInt()
        val watts = if (mv > 0 && ma > 0) (ma * mv) / 1_000_000f else 0f
        val statusInt = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val statusLabel = when {
            statusInt == BatteryManager.BATTERY_STATUS_FULL -> "Full"
            pluggedInt == BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
            pluggedInt == BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            pluggedInt == BatteryManager.BATTERY_PLUGGED_AC -> if (watts >= 18f) "Fast AC" else "AC"
            plugged -> "Charging"
            else -> "Discharging"
        }
        val healthLabel = when (intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD)) {
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Warm"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Weak"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Overvolt"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
            else -> "Good"
        }
        val capUah = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: 0
        val capMah = if (capUah > 10_000) capUah / 1000 else capUah.coerceAtLeast(0)
        val etaMs = if (plugged && android.os.Build.VERSION.SDK_INT >= 28) {
            runCatching { bm?.computeChargeTimeRemaining() ?: -1L }.getOrDefault(-1L)
        } else -1L
        val etaMin = if (etaMs > 0L) (etaMs / 60_000L).toInt().coerceAtLeast(1) else -1
        val cycles = if (android.os.Build.VERSION.SDK_INT >= 34) {
            intent?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, 0)?.coerceAtLeast(0) ?: 0
        } else 0
        val tech = intent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY).orEmpty()
        ChargingSnapshot(pct, plugged, watts, ma, mv, tempTenths / 10f, statusLabel, healthLabel, capMah, etaMin, cycles, tech)
    }.getOrDefault(cachedCharge)

    private fun readSystemSnapshot(): SystemSnapshot = runCatching {
        val am = context.getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalGb = (memInfo.totalMem / (1024f * 1024f * 1024f)).coerceAtLeast(1f)
        val availGb = (memInfo.availMem / (1024f * 1024f * 1024f)).coerceIn(0f, totalGb)
        val usedGb = (totalGb - availGb).coerceAtLeast(0f)
        val ramPct = ((usedGb / totalGb) * 100f).roundToInt().coerceIn(0, 100)

        val stat = StatFs(Environment.getDataDirectory().path)
        val stTotal = (stat.totalBytes / (1024f * 1024f * 1024f)).coerceAtLeast(1f)
        val stFree = (stat.availableBytes / (1024f * 1024f * 1024f)).coerceIn(0f, stTotal)
        val stPct = (((stTotal - stFree) / stTotal) * 100f).roundToInt().coerceIn(0, 100)

        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val curKhz = runCatching {
            java.io.File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq").readText().trim().toLong()
        }.getOrDefault(0L)
        val cpuGhz = if (curKhz > 0L) curKhz / 1_000_000f else 0f
        val hz = runCatching {
            context.display?.refreshRate?.roundToInt() ?: 120
        }.getOrDefault(120)
        val osVer = android.os.Build.VERSION.RELEASE.orEmpty().ifEmpty { "16" }

        SystemSnapshot(usedGb, totalGb, ramPct, stFree, stTotal, stPct, SystemClock.elapsedRealtime(), availGb, cores, cpuGhz, hz, osVer)
    }.getOrDefault(cachedSys)

    /**
     * Exact stock Xiaomi HyperOS weather widget sky backdrop (ported directly from Xiaomi's
     * HyperOS `maml_weather_2x2` manifest.xml: 5-stop S0..S15 + Day/Night gradient tables,
     * stock `light/6..10` & `light/cloudy/6..10` solar glow overlays, stock `cloud1..6` layers,
     * stock `rain`, `snow`, and `star1..3` textures, plus subtle thunderstorm flash).
     * Fades seamlessly toward pure OLED black as [fadeToBlack] approaches 1 (AOD).
     */
    fun drawWeatherBackdrop(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        reading: WeatherReading?,
        fadeToBlack: Float,
        nowMs: Long,
    ) {
        val cal = java.util.Calendar.getInstance()
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val minute = cal.get(java.util.Calendar.MINUTE)
        val cond = reading?.condition ?: if (hour in 6..19) Condition.CLEAR_DAY else Condition.CLEAR_NIGHT
        val isDay = reading?.isDay ?: (cond != Condition.CLEAR_NIGHT && hour in 6..19)
        val slot = xiaomiTimeSlot(hour, minute, isDay)

        val (colors5, poses5) = xiaomiSkyGradient(cond, isDay, slot)
        val skyFade = (1f - fadeToBlack).coerceIn(0f, 1f)
        val fadeByte = (skyFade * 255f).roundToInt().coerceIn(0, 255)
        val skyKey = (cond.ordinal.toLong() shl 24) or ((if (isDay) 1L else 0L) shl 20) or
            (slot.toLong() shl 12) or fadeByte.toLong()

        if (lastSkyShader == null || skyKey != lastSkyKey ||
            abs(top - lastSkyY) > 0.5f || abs(height - lastSkyH) > 0.5f
        ) {
            lastSkyKey = skyKey
            lastSkyY = top
            lastSkyH = height
            val scaled = IntArray(5) { idx -> scaleRgb(colors5[idx], skyFade) }
            lastSkyShader = LinearGradient(
                left, top, left, top + height,
                scaled, poses5, Shader.TileMode.CLAMP,
            )
        }
        bgSkyPaint.shader = lastSkyShader
        canvas.drawRect(left, top, left + width, top + height, bgSkyPaint)

        if (skyFade <= 0.02f) return
        val tSec = (nowMs % 600_000L) / 1000f
        canvas.save()
        canvas.clipRect(left, top, left + width, top + height)

        // 1. Stock Xiaomi solar glow overlay (light/6..10.png or light/cloudy/6..10.png during S6..S10).
        if ((cond == Condition.CLEAR_DAY || cond == Condition.PARTLY) && isDay && slot in 6..10) {
            val lightRes = when (slot) {
                6 -> if (cond == Condition.PARTLY) R.drawable.xiaomi_sky_light_cloudy_6 else R.drawable.xiaomi_sky_light_6
                7 -> if (cond == Condition.PARTLY) R.drawable.xiaomi_sky_light_cloudy_7 else R.drawable.xiaomi_sky_light_7
                8 -> if (cond == Condition.PARTLY) R.drawable.xiaomi_sky_light_cloudy_8 else R.drawable.xiaomi_sky_light_8
                9 -> if (cond == Condition.PARTLY) R.drawable.xiaomi_sky_light_cloudy_9 else R.drawable.xiaomi_sky_light_9
                else -> if (cond == Condition.PARTLY) R.drawable.xiaomi_sky_light_cloudy_10 else R.drawable.xiaomi_sky_light_10
            }
            skyBitmap(lightRes)?.let { bmp ->
                bitmapPaint.alpha = (255f * skyFade).roundToInt().coerceIn(0, 255)
                dstRect.set(left, top, left + width, top + height)
                canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
            }
        }

        // 2. Stock Xiaomi cloud layer (cloud1..6.png) matching exact manifest.xml cloud mapping & gentle drift.
        val cloudRes = when (cond) {
            Condition.CLEAR_DAY -> if (slot in 6..11) R.drawable.xiaomi_sky_cloud_1 else R.drawable.xiaomi_sky_cloud_2
            Condition.CLEAR_NIGHT -> R.drawable.xiaomi_sky_cloud_2
            Condition.PARTLY, Condition.OVERCAST, Condition.FOG -> R.drawable.xiaomi_sky_cloud_3
            Condition.DRIZZLE, Condition.RAIN, Condition.SHOWERS -> R.drawable.xiaomi_sky_cloud_4
            Condition.THUNDER -> R.drawable.xiaomi_sky_cloud_5
            Condition.SNOW -> R.drawable.xiaomi_sky_cloud_6
        }
        skyBitmap(cloudRes)?.let { bmp ->
            val drift = (kotlin.math.sin(tSec * 0.22f) * width * 0.045f)
            val aspectW = maxOf(width * 1.12f, height * (bmp.width.toFloat() / bmp.height.coerceAtLeast(1)))
            val cx = left + width * 0.5f + drift
            bitmapPaint.alpha = (235f * skyFade).roundToInt().coerceIn(0, 255)
            dstRect.set(cx - aspectW * 0.5f, top, cx + aspectW * 0.5f, top + height)
            canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        }

        // 3. Stock Xiaomi lower atmospheric textures (star1..3, rain, snow, + thunder flash).
        when (cond) {
            Condition.CLEAR_NIGHT -> {
                val stars = arrayOf(
                    skyBitmap(R.drawable.xiaomi_sky_star_1),
                    skyBitmap(R.drawable.xiaomi_sky_star_2),
                    skyBitmap(R.drawable.xiaomi_sky_star_3),
                )
                val baseUnit = minOf(width, height) / 150f
                for (i in 0 until 26) {
                    val bmp = stars[i % 3] ?: continue
                    val sx = left + width * (((i * 73 + 17) % 97) / 97f)
                    val sy = top + height * 0.78f * (((i * 41 + 11) % 89) / 89f)
                    val sz = (0.22f + ((i * 29) % 50) / 100f) * 24f * baseUnit.coerceIn(0.6f, 2.2f)
                    val baseA = 0.45f + ((i * 19) % 45) / 100f
                    val twinkle = if (i % 4 == 0) 0.35f + 0.65f * (0.5f + 0.5f * kotlin.math.sin(tSec * 2.2f + i)) else 1f
                    bitmapPaint.alpha = (255f * baseA * twinkle * skyFade).roundToInt().coerceIn(0, 255)
                    dstRect.set(sx - sz * 0.5f, sy - sz * 0.5f, sx + sz * 0.5f, sy + sz * 0.5f)
                    canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
                }
            }
            Condition.DRIZZLE, Condition.RAIN, Condition.SHOWERS, Condition.THUNDER -> {
                if (cond == Condition.THUNDER) {
                    val flash = Lightning.flash(System.currentTimeMillis()).coerceAtLeast(0f)
                    if (flash > 0.04f) {
                        bgEffectPaint.style = Paint.Style.FILL
                        bgEffectPaint.color = applyAlpha(0xFFDCEBFF.toInt(), (0.36f * flash * skyFade).coerceAtMost(0.42f))
                        canvas.drawRect(left, top, left + width, top + height, bgEffectPaint)
                    }
                }
                val rainBmp = skyBitmap(R.drawable.xiaomi_sky_rain)
                val count = when (cond) {
                    Condition.DRIZZLE -> 36
                    Condition.RAIN -> 64
                    else -> 92
                }
                val baseSpeed = when (cond) {
                    Condition.DRIZZLE -> 260f
                    Condition.RAIN -> 360f
                    else -> 440f
                }
                val unit = (minOf(width, height) / 180f).coerceIn(0.7f, 2.2f)
                for (i in 0 until count) {
                    val sc = 0.55f + ((i * 37) % 180) / 100f
                    val rx = left + width * (((i * 73 + 13) % 101) / 101f)
                    val dropH = 11f * sc * unit
                    val dropW = (1.35f * sc * unit).coerceIn(1.1f, 3.2f)
                    val ry = top + (((i * 89f + tSec * baseSpeed * (0.65f + sc * 0.45f)) % (height + dropH * 2f)) - dropH)
                    val alpha = (0.32f + ((i * 23) % 28) / 100f) * skyFade
                    if (rainBmp != null) {
                        bitmapPaint.alpha = (255f * alpha).roundToInt().coerceIn(0, 255)
                        dstRect.set(rx, ry, rx + dropW, ry + dropH)
                        canvas.drawBitmap(rainBmp, null, dstRect, bitmapPaint)
                    } else {
                        bgEffectPaint.style = Paint.Style.FILL
                        bgEffectPaint.color = applyAlpha(0xFFE6F0FF.toInt(), alpha)
                        canvas.drawRect(rx, ry, rx + dropW, ry + dropH, bgEffectPaint)
                    }
                }
            }
            Condition.SNOW -> {
                val snowBmp = skyBitmap(R.drawable.xiaomi_sky_snow)
                val unit = (minOf(width, height) / 180f).coerceIn(0.65f, 2.0f)
                for (i in 0 until 64) {
                    val sc = 0.45f + ((i * 29) % 120) / 100f
                    val sz = 6.5f * sc * unit
                    val baseX = left + width * (((i * 61 + 19) % 101) / 101f)
                    val sway = kotlin.math.sin(tSec * (1.2f + (i % 5) * 0.25f) + i * 1.1f) * 10f * unit
                    val x = left + (((baseX - left + sway) % width) + width) % width
                    val y = top + (((i * 79f + tSec * (48f + sc * 34f)) % (height + sz * 2f)) - sz)
                    val alpha = (0.34f + ((i * 31) % 44) / 100f) * skyFade
                    if (snowBmp != null) {
                        bitmapPaint.alpha = (255f * alpha).roundToInt().coerceIn(0, 255)
                        dstRect.set(x - sz * 0.5f, y - sz * 0.5f, x + sz * 0.5f, y + sz * 0.5f)
                        canvas.drawBitmap(snowBmp, null, dstRect, bitmapPaint)
                    } else {
                        bgEffectPaint.style = Paint.Style.FILL
                        bgEffectPaint.color = applyAlpha(0xFFFFFFFF.toInt(), alpha)
                        canvas.drawCircle(x, y, sz * 0.5f, bgEffectPaint)
                    }
                }
            }
            else -> Unit
        }
        bitmapPaint.alpha = 255
        canvas.restore()
    }

    /** Maps current clock time into Xiaomi's 16 sky phases S0..S15 from manifest.xml. */
    private fun xiaomiTimeSlot(hour: Int, minute: Int, isDay: Boolean): Int {
        if (!isDay) {
            return when {
                hour in 19..20 -> 15
                hour == 5 -> 2
                hour == 4 -> 1
                else -> 0
            }
        }
        val h = hour + minute / 60f
        return when {
            h < 6.0f -> 3
            h < 7.0f -> 4
            h < 8.0f -> 5
            h < 10.0f -> 6
            h < 12.0f -> 7
            h < 14.5f -> 8
            h < 16.5f -> 9
            h < 17.5f -> 10
            h < 18.2f -> 11
            h < 18.8f -> 12
            h < 19.4f -> 13
            else -> 14
        }
    }

    /** Exact 5-stop Xiaomi HyperOS sky gradient colors & anchor positions from manifest.xml. */
    private fun xiaomiSkyGradient(cond: Condition, isDay: Boolean, slot: Int): Pair<IntArray, FloatArray> {
        return when (cond) {
            Condition.CLEAR_DAY, Condition.CLEAR_NIGHT, Condition.PARTLY -> {
                val s = if (cond == Condition.CLEAR_NIGHT) 0 else slot.coerceIn(0, 15)
                intArrayOf(
                    XIAOMI_CLEAR_TOP[s],
                    XIAOMI_CLEAR_MID1[s],
                    XIAOMI_CLEAR_MID2[s],
                    XIAOMI_CLEAR_MID3[s],
                    XIAOMI_CLEAR_BOT[s],
                ) to floatArrayOf(0f, XIAOMI_CLEAR_P1[s], XIAOMI_CLEAR_P2[s], XIAOMI_CLEAR_P3[s], 1f)
            }
            Condition.OVERCAST -> if (isDay) {
                intArrayOf(0xFF3E5382.toInt(), 0xFF475E8B.toInt(), 0xFF576D95.toInt(), 0xFF657899.toInt(), 0xFF7D8794.toInt()) to
                    floatArrayOf(0f, 0.3201f, 0.5901f, 0.8001f, 1f)
            } else {
                intArrayOf(0xFF0A0D1F.toInt(), 0xFF111428.toInt(), 0xFF181D38.toInt(), 0xFF21284A.toInt(), 0xFF373E60.toInt()) to
                    floatArrayOf(0f, 0.2101f, 0.4201f, 0.6301f, 1f)
            }
            Condition.FOG, Condition.DRIZZLE, Condition.RAIN, Condition.SHOWERS, Condition.THUNDER -> if (isDay && cond != Condition.THUNDER) {
                intArrayOf(0xFF496285.toInt(), 0xFF546D89.toInt(), 0xFF60788D.toInt(), 0xFF6E8591.toInt(), 0xFF809596.toInt()) to
                    floatArrayOf(0f, 0.2301f, 0.4601f, 0.7101f, 1f)
            } else {
                intArrayOf(0xFF0A0D1F.toInt(), 0xFF111428.toInt(), 0xFF181D38.toInt(), 0xFF21284A.toInt(), 0xFF373E60.toInt()) to
                    floatArrayOf(0f, 0.2101f, 0.4201f, 0.6301f, 1f)
            }
            Condition.SNOW -> if (isDay) {
                intArrayOf(0xFF415296.toInt(), 0xFF5968AA.toInt(), 0xFF6D7CBF.toInt(), 0xFF99A0D2.toInt(), 0xFFC4C2E6.toInt()) to
                    floatArrayOf(0f, 0.1901f, 0.4001f, 0.6901f, 1f)
            } else {
                intArrayOf(0xFF252B42.toInt(), 0xFF2B3049.toInt(), 0xFF353A53.toInt(), 0xFF40455B.toInt(), 0xFF545260.toInt()) to
                    floatArrayOf(0f, 0.3201f, 0.5901f, 0.8001f, 1f)
            }
        }
    }

    companion object {
        const val CAROUSEL_GAP = 24f
        // Exact Xiaomi HyperOS manifest.xml S0..S15 5-stop clear/partly sky colors & stop positions.
        val XIAOMI_CLEAR_TOP = intArrayOf(
            0xFF0F1226.toInt(), 0xFF10152C.toInt(), 0xFF181D4A.toInt(), 0xFF252654.toInt(),
            0xFF2F2D8A.toInt(), 0xFF1B4496.toInt(), 0xFF2C53AB.toInt(), 0xFF2C53AB.toInt(),
            0xFF2750AB.toInt(), 0xFF2750AB.toInt(), 0xFF3660BF.toInt(), 0xFF323C85.toInt(),
            0xFF4B427E.toInt(), 0xFF403669.toInt(), 0xFF2E2457.toInt(), 0xFF14153F.toInt(),
        )
        val XIAOMI_CLEAR_MID1 = intArrayOf(
            0xFF111428.toInt(), 0xFF161D3E.toInt(), 0xFF242A61.toInt(), 0xFF303066.toInt(),
            0xFF464596.toInt(), 0xFF4666BF.toInt(), 0xFF4571D0.toInt(), 0xFF406DCF.toInt(),
            0xFF3A69CF.toInt(), 0xFF5183E2.toInt(), 0xFF5A88E8.toInt(), 0xFF4C559E.toInt(),
            0xFF6B5BA3.toInt(), 0xFF6E5C97.toInt(), 0xFF403075.toInt(), 0xFF1C1E47.toInt(),
        )
        val XIAOMI_CLEAR_MID2 = intArrayOf(
            0xFF171B33.toInt(), 0xFF1C2651.toInt(), 0xFF3A3D7C.toInt(), 0xFF423F7A.toInt(),
            0xFF7869B2.toInt(), 0xFF647ADE.toInt(), 0xFF5587ED.toInt(), 0xFF588BF5.toInt(),
            0xFF5388F5.toInt(), 0xFF6EA6FB.toInt(), 0xFF7F9EDB.toInt(), 0xFF7D82C7.toInt(),
            0xFF9175A1.toInt(), 0xFF9C708C.toInt(), 0xFF594B89.toInt(), 0xFF292B59.toInt(),
        )
        val XIAOMI_CLEAR_MID3 = intArrayOf(
            0xFF1D2340.toInt(), 0xFF222D61.toInt(), 0xFF514D7F.toInt(), 0xFF5F548C.toInt(),
            0xFFA283BF.toInt(), 0xFF909CE0.toInt(), 0xFF88BBFC.toInt(), 0xFF88C4FC.toInt(),
            0xFF88C4FC.toInt(), 0xFF88C4FC.toInt(), 0xFFB6C4D7.toInt(), 0xFFB896B0.toInt(),
            0xFFD9959A.toInt(), 0xFFDF7F69.toInt(), 0xFF796094.toInt(), 0xFF3F3E73.toInt(),
        )
        val XIAOMI_CLEAR_BOT = intArrayOf(
            0xFF373E60.toInt(), 0xFF39467E.toInt(), 0xFF665C81.toInt(), 0xFF996E83.toInt(),
            0xFFE5A8B8.toInt(), 0xFFD6B6CF.toInt(), 0xFFDFE3CF.toInt(), 0xFFCFE1E3.toInt(),
            0xFF9CD5EF.toInt(), 0xFF9CD5EF.toInt(), 0xFFE0DAC9.toInt(), 0xFFFFAB87.toInt(),
            0xFFFF8D63.toInt(), 0xFFEE7C58.toInt(), 0xFFDA714E.toInt(), 0xFF554F8B.toInt(),
        )
        val XIAOMI_CLEAR_P1 = floatArrayOf(0.21f, 0.25f, 0.32f, 0.32f, 0.24f, 0.29f, 0.45f, 0.34f, 0.42f, 0.58f, 0.52f, 0.33f, 0.40f, 0.49f, 0.27f, 0.32f)
        val XIAOMI_CLEAR_P2 = floatArrayOf(0.42f, 0.46f, 0.59f, 0.59f, 0.61f, 0.57f, 0.60f, 0.62f, 0.67f, 0.76f, 0.74f, 0.50f, 0.60f, 0.75f, 0.55f, 0.55f)
        val XIAOMI_CLEAR_P3 = floatArrayOf(0.63f, 0.65f, 0.80f, 0.80f, 0.77f, 0.80f, 0.91f, 0.90f, 0.90f, 0.93f, 0.92f, 0.69f, 0.78f, 0.94f, 0.70f, 0.81f)
    }

    private fun scaleRgb(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).roundToInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private data class MeasuredMetric(val label: String, val color: Int, val width: Float)
    private data class MetricRow(val items: List<MeasuredMetric>, val totalTextWidth: Float)
    private data class MetricPlan(
        val rows: List<MetricRow>,
        val fontSize: Float,
        val lineHeight: Float,
        val rowGap: Float,
        val totalHeight: Float,
    ) {
        companion object {
            val EMPTY = MetricPlan(emptyList(), 0f, 0f, 0f, 0f)
        }
    }

    /** Report whether the animated Weather backdrop is currently visible on the fullscreen widgets page. */
    fun isWeatherBackdropVisible(config: PanelConfig, nowMs: Long, carouselFloat: Float): Boolean {
        if (!config.widgets.fullscreen || !config.widgets.fullscreenWeatherBg) return false
        val charge = chargingSnapshot(nowMs)
        val visible = WidgetLayout.visibleIds(config.widgets, charge.plugged)
        val weatherIdx = visible.indexOf(WidgetId.WEATHER)
        if (weatherIdx < 0) return false
        return if (config.widgets.fullscreenCarousel) {
            abs(weatherIdx - carouselFloat) <= 1.15f
        } else {
            true
        }
    }

    /**
     * Draw the Fullscreen Widgets page base backdrop (`fullscreenBgColor`), and apply the dynamic
     * animated Weather sky ONLY over the Weather widget (clipped per-tile in All-Together mode, or
     * sliding with the Weather page in Swipe L/R Carousel mode so sibling widgets keep solid color).
     */
    fun drawFullscreenPageBackdrop(
        canvas: Canvas,
        config: PanelConfig,
        reading: WeatherReading?,
        topOffset: Float,
        panelW: Float,
        panelH: Float,
        fadeToBlack: Float,
        nowMs: Long,
        carouselFloat: Float,
        screenCornerRadius: Float = 97f,
    ) {
        val baseBg = config.widgets.fullscreenBgColor
        val scaledBase = scaleRgb(baseBg, 1f - fadeToBlack.coerceIn(0f, 1f))
        val charge = chargingSnapshot(nowMs)
        val visible = WidgetLayout.visibleIds(config.widgets, charge.plugged)

        if (config.widgets.fullscreenCarousel && visible.isNotEmpty()) {
            // Pure black behind the sliding screen-rounded cards so the gap between pages matches the bezel.
            cardFillPaint.color = 0xFF000000.toInt()
            canvas.drawRect(0f, topOffset, panelW, topOffset + panelH, cardFillPaint)

            val slideSpan = panelW + CAROUSEL_GAP
            val r = screenCornerRadius.coerceAtLeast(0f)
            visible.forEachIndexed { idx, id ->
                val delta = idx - carouselFloat
                if (abs(delta) > 1.15f) return@forEachIndexed
                val slideX = delta * slideSpan
                rectTmp.set(slideX, topOffset, slideX + panelW, topOffset + panelH)
                glyphPath.rewind()
                glyphPath.addRoundRect(rectTmp, r, r, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(glyphPath)
                if (id == WidgetId.WEATHER && config.widgets.fullscreenWeatherBg && fadeToBlack < 0.996f) {
                    drawWeatherBackdrop(
                        canvas = canvas,
                        left = slideX,
                        top = topOffset,
                        width = panelW,
                        height = panelH,
                        reading = reading,
                        fadeToBlack = fadeToBlack,
                        nowMs = nowMs,
                    )
                } else if (id == WidgetId.FITNESS) {
                    canvas.save()
                    canvas.translate(slideX, topOffset)
                    fitnessRenderer.drawMiFitnessScreen(
                        canvas = canvas,
                        config = config.copy(fitnessColorPreset = config.widgets.fitness.colorPreset),
                        typeface = null,
                        cornerRadius = r,
                        is24h = !config.twelveHour(android.text.format.DateFormat.is24HourFormat(context)),
                        fadeToBlack = fadeToBlack,
                    )
                    canvas.restore()
                } else {
                    cardFillPaint.color = scaledBase
                    canvas.drawRect(rectTmp, cardFillPaint)
                }
                canvas.restore()
            }
            return
        }

        cardFillPaint.color = scaledBase
        canvas.drawRect(0f, topOffset, panelW, topOffset + panelH, cardFillPaint)

        if (!config.widgets.fullscreenWeatherBg || fadeToBlack >= 0.996f) return
        if (!visible.contains(WidgetId.WEATHER)) return

        val weatherBox = WidgetLayout.resolveFullscreenSlots(config.widgets, charge.plugged)
            .firstOrNull { it.id == WidgetId.WEATHER } ?: return
        val radius = config.widgets.weather.frame.cornerRadius.coerceIn(4f, 36f)
        glyphPath.rewind()
        rectTmp.set(
            weatherBox.left,
            topOffset + weatherBox.top,
            weatherBox.right,
            topOffset + weatherBox.bottom,
        )
        glyphPath.addRoundRect(rectTmp, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(glyphPath)
        drawWeatherBackdrop(
            canvas = canvas,
            left = weatherBox.left,
            top = topOffset + weatherBox.top,
            width = weatherBox.width,
            height = weatherBox.height,
            reading = reading,
            fadeToBlack = fadeToBlack,
            nowMs = nowMs,
        )
        canvas.restore()
    }

    fun resolveBoxes(config: PanelConfig, nowMs: Long): List<WidgetBox> {
        val charge = chargingSnapshot(nowMs)
        return WidgetLayout.resolveSlots(config.widgets, charge.plugged, config.analogClock)
    }

    fun hasActiveWidgets(config: PanelConfig, nowMs: Long, aodBlend: Float): Boolean {
        if (config.widgets.fullscreen) return true
        if (!config.widgets.anyEnabled()) return false
        val charge = chargingSnapshot(nowMs)
        val boxes = WidgetLayout.resolveSlots(config.widgets, charge.plugged, config.analogClock)
        return boxes.any { box ->
            val frame = WidgetLayout.frameFor(box.id, config.widgets)
            frame.showOnAod || aodBlend < 0.996f
        }
    }

    fun draw(
        canvas: Canvas,
        config: PanelConfig,
        typeface: Typeface?,
        weather: WeatherReading?,
        pageAlpha: Float,
        aodBlend: Float,
        nowMs: Long,
        fullscreen: Boolean = false,
        carouselFloat: Float = 0f,
        face: PanelType.Face? = null,
        topClearance: Float = 0f,
        screenCornerRadius: Float = 97f,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
    ) {
        timerToggleBounds.setEmpty()
        timerResetBounds.setEmpty()
        noteCounterBounds.setEmpty()
        if (pageAlpha <= 0.004f) return
        if (!fullscreen && !config.widgets.anyEnabled()) return

        val charge = chargingSnapshot(nowMs)
        val carouselMode = fullscreen && config.widgets.fullscreenCarousel
        if (carouselMode) {
            drawCarouselWidgets(canvas, config, charge, face, typeface, weather, pageAlpha, aodBlend, nowMs, carouselFloat, screenCornerRadius, drawGlassBackground)
            return
        }

        val boxes = if (fullscreen) {
            WidgetLayout.resolveFullscreenSlots(config.widgets, charge.plugged)
        } else {
            WidgetLayout.resolveSlots(config.widgets, charge.plugged, config.analogClock, topClearance = topClearance)
        }
        if (boxes.isEmpty()) {
            if (fullscreen) drawEmptyFullscreenHint(canvas, face, typeface, pageAlpha, aodBlend)
            return
        }

        val sys by lazy(LazyThreadSafetyMode.NONE) { systemSnapshot(nowMs) }
        val fahrenheit = config.temperatureUnit == TemperatureUnit.FAHRENHEIT

        for (box in boxes) {
            drawSingleBox(canvas, box, config, charge, sys, face, typeface, weather, pageAlpha, aodBlend, nowMs, fullscreen, fahrenheit, recordTouchBounds = true, drawGlassBackground = drawGlassBackground)
        }
    }

    private fun drawCarouselWidgets(
        canvas: Canvas,
        config: PanelConfig,
        charge: ChargingSnapshot,
        face: PanelType.Face?,
        typeface: Typeface?,
        weather: WeatherReading?,
        pageAlpha: Float,
        aodBlend: Float,
        nowMs: Long,
        carouselFloat: Float,
        screenCornerRadius: Float,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
    ) {
        val visible = WidgetLayout.visibleIds(config.widgets, charge.plugged)
        if (visible.isEmpty()) {
            drawEmptyFullscreenHint(canvas, face, typeface, pageAlpha, aodBlend)
            return
        }
        val sys by lazy(LazyThreadSafetyMode.NONE) { systemSnapshot(nowMs) }
        val fahrenheit = config.temperatureUnit == TemperatureUnit.FAHRENHEIT
        val hasMultiple = visible.size > 1
        val panelW = Panel.WIDTH.toFloat()
        val panelH = Panel.HEIGHT.toFloat()
        val slideSpan = panelW + CAROUSEL_GAP
        val r = screenCornerRadius.coerceAtLeast(0f)

        visible.forEachIndexed { idx, id ->
            val delta = idx - carouselFloat
            if (abs(delta) > 1.15f) return@forEachIndexed
            val slideX = delta * slideSpan
            val frame = WidgetLayout.frameFor(id, config.widgets)
            val heroBox = WidgetLayout.carouselHeroBox(id, frame, hasMultiple)
            rectTmp.set(slideX, 0f, slideX + panelW, panelH)
            glyphPath.rewind()
            glyphPath.addRoundRect(rectTmp, r, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(glyphPath)
            canvas.translate(slideX, 0f)
            // Only record touch hit-bounds for the currently centered carousel card so off-screen siblings don't overwrite them.
            drawSingleBox(canvas, heroBox, config, charge, sys, face, typeface, weather, pageAlpha, aodBlend, nowMs, true, fahrenheit, recordTouchBounds = abs(delta) < 0.25f, drawGlassBackground = drawGlassBackground)
            canvas.restore()
        }

        if (hasMultiple) {
            val dotY = 540f
            val centerIdx = carouselFloat.coerceIn(0f, (visible.size - 1).toFloat())
            val cx = (WidgetLayout.SAFE_LEFT + WidgetLayout.SAFE_RIGHT) * 0.5f
            val step = 18f
            val startX = cx - (visible.size - 1) * step * 0.5f
            for (i in visible.indices) {
                val focus = (1f - abs(i - centerIdx)).coerceIn(0f, 1f)
                val dotW = 6f + focus * 10f
                val dx = startX + i * step
                barPaint.color = withAlpha(0xFFFFFFFF.toInt(), pageAlpha * (0.32f + focus * 0.62f) * (1f - 0.25f * aodBlend))
                rectTmp.set(dx - dotW * 0.5f, dotY - 3f, dx + dotW * 0.5f, dotY + 3f)
                canvas.drawRoundRect(rectTmp, 3f, 3f, barPaint)
            }
        }
    }

    private fun drawEmptyFullscreenHint(
        canvas: Canvas,
        face: PanelType.Face?,
        typeface: Typeface?,
        pageAlpha: Float,
        aodBlend: Float,
    ) {
        val emptyAlpha = (pageAlpha * (1f - 0.30f * aodBlend)).coerceIn(0f, 1f)
        val fScale = face?.scale ?: 1f
        applyFont(face, typeface, bold = false)
        textPaint.textSize = 34f * fScale
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = withAlpha(0xCCFFFFFF.toInt(), emptyAlpha)
        val cx = (WidgetLayout.SAFE_LEFT + WidgetLayout.SAFE_RIGHT) * 0.5f
        canvas.drawText("No widgets enabled", cx, Panel.HEIGHT * 0.46f, textPaint)
        textPaint.textSize = 18f * fScale
        textPaint.color = withAlpha(0x88FFFFFF.toInt(), emptyAlpha)
        canvas.drawText("Turn on any widget in the Widgets tab", cx, Panel.HEIGHT * 0.46f + 36f, textPaint)
    }

    private fun drawSingleBox(
        canvas: Canvas,
        box: WidgetBox,
        config: PanelConfig,
        charge: ChargingSnapshot,
        sys: SystemSnapshot,
        face: PanelType.Face?,
        typeface: Typeface?,
        weather: WeatherReading?,
        pageAlpha: Float,
        aodBlend: Float,
        nowMs: Long,
        fullscreen: Boolean,
        fahrenheit: Boolean,
        recordTouchBounds: Boolean,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
    ) {
        val frame = WidgetLayout.frameFor(box.id, config.widgets)
        val aodFactor = when {
            fullscreen -> if (frame.showOnAod) 1f else (1f - 0.28f * aodBlend)
            frame.showOnAod -> 1f
            else -> 1f - aodBlend
        }
        val alpha = (pageAlpha * aodFactor).coerceIn(0f, 1f)
        if (alpha <= 0.004f) return

        // Draw stock Xiaomi sky backdrop directly inside non-fullscreen Weather widget cards too when enabled!
        if (!fullscreen && box.id == WidgetId.WEATHER && config.widgets.fullscreenWeatherBg && config.widgets.showBoxes && frame.style != WidgetStyle.MINIMAL) {
            val radius = frame.cornerRadius.coerceIn(4f, 36f)
            glyphPath.rewind()
            rectTmp.set(box.left, box.top, box.right, box.bottom)
            glyphPath.addRoundRect(rectTmp, radius, radius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(glyphPath)
            drawWeatherBackdrop(
                canvas = canvas,
                left = box.left,
                top = box.top,
                width = box.width,
                height = box.height,
                reading = weather,
                fadeToBlack = (1f - alpha).coerceIn(0f, 1f),
                nowMs = nowMs,
            )
            canvas.restore()
        }

        val isFullscreenWeatherSky = fullscreen && config.widgets.fullscreenCarousel &&
            box.id == WidgetId.WEATHER && config.widgets.fullscreenWeatherBg
        if (!isFullscreenWeatherSky) {
            drawCardFrame(canvas, box, frame, alpha, config.widgets.showBoxes, drawGlassBackground)
        }

        // Adaptive inner padding: compact on narrow 3-col tiles, generous on fullscreen hero cards.
        val isAllTogetherGrid = fullscreen && !config.widgets.fullscreenCarousel
        val padX = if (isAllTogetherGrid) {
            (box.width * 0.055f).coerceIn(10f, 18f)
        } else {
            minOf(frame.padding.coerceIn(8f, 22f), box.width * 0.06f)
        }
        val padY = if (isAllTogetherGrid) {
            (box.height * 0.052f).coerceIn(10f, 18f)
        } else {
            minOf(frame.padding.coerceIn(8f, 20f), box.height * 0.06f)
        }
        val innerL = box.left + padX
        val innerT = box.top + padY
        val innerR = box.right - padX
        val innerB = box.bottom - padY
        if (innerR <= innerL + 10f || innerB <= innerT + 10f) return

        val innerW = innerR - innerL
        val innerH = innerB - innerT
        val sx = (innerW / 228f).coerceIn(0.65f, 2.35f)
        val sy = (innerH / 118f).coerceIn(0.65f, 2.55f)
        val fScale = face?.scale ?: 1f
        val userScaleBoost = if (isAllTogetherGrid) {
            0.92f + 0.10f * frame.scale.coerceIn(0.75f, 1.35f)
        } else {
            0.88f + 0.16f * frame.scale.coerceIn(0.75f, 1.35f)
        }
        val contentScale = (sx * 0.50f + sy * 0.50f) * userScaleBoost * fScale

        canvas.save()
        canvas.clipRect(box.left, box.top, box.right, box.bottom)
        when (box.id) {
            WidgetId.CHARGING -> drawChargingWidget(
                canvas, config.widgets.charging, charge, face, typeface, fahrenheit,
                alpha, contentScale, innerL, innerT, innerR, innerB, nowMs,
            )
            WidgetId.WEATHER -> drawWeatherWidget(
                canvas, config.widgets.weather, weather, config.theme, face, typeface, fahrenheit,
                !config.twelveHour(android.text.format.DateFormat.is24HourFormat(context)),
                alpha, contentScale, innerL, innerT, innerR, innerB,
            )
            WidgetId.SYSTEM -> drawSystemWidget(
                canvas, config.widgets.system, sys, charge.healthLabel, face, typeface,
                alpha, contentScale, innerL, innerT, innerR, innerB,
            )
            WidgetId.TIMER -> drawTimerWidget(
                canvas, config.widgets.timer, config.theme, face, typeface,
                !config.twelveHour(android.text.format.DateFormat.is24HourFormat(context)),
                alpha, contentScale, innerL, innerT, innerR, innerB, nowMs, recordTouchBounds,
            )
            WidgetId.NOTE -> drawNoteWidget(
                canvas, config.widgets.note, config.theme, face, typeface,
                alpha, contentScale, innerL, innerT, innerR, innerB, nowMs, recordTouchBounds,
            )
            WidgetId.FITNESS -> {
                if (!fullscreen || !config.widgets.fullscreenCarousel) {
                    val srcL = Panel.CUTOUT_RIGHT.toFloat()
                    val srcW = Panel.WIDTH.toFloat() - srcL
                    val srcH = Panel.HEIGHT.toFloat()
                    val sxFit = (box.width / srcW).coerceAtLeast(0.1f)
                    val syFit = (box.height / srcH).coerceAtLeast(0.1f)
                    canvas.save()
                    canvas.translate(box.left - srcL * sxFit, box.top)
                    canvas.scale(sxFit, syFit)
                    fitnessRenderer.drawMiFitnessScreen(
                        canvas = canvas,
                        config = config.copy(fitnessColorPreset = config.widgets.fitness.colorPreset),
                        typeface = typeface,
                        cornerRadius = (frame.cornerRadius / sxFit).coerceAtLeast(16f),
                        alpha = alpha,
                        is24h = !config.twelveHour(android.text.format.DateFormat.is24HourFormat(context)),
                    )
                    canvas.restore()
                }
            }
        }
        canvas.restore()
    }

    private fun drawCardFrame(
        canvas: Canvas,
        box: WidgetBox,
        frame: WidgetFrame,
        alpha: Float,
        showBoxes: Boolean,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
    ) {
        if (!showBoxes || frame.style == WidgetStyle.MINIMAL) return
        rectTmp.set(box.left, box.top, box.right, box.bottom)
        val radius = frame.cornerRadius.coerceIn(4f, 36f)
        val tint = applyAlpha(frame.cardColor, (Color.alpha(frame.cardColor) / 255f) * frame.cardAlpha * alpha)

        var glassDrawn = false
        when (frame.style) {
            WidgetStyle.GLASS -> {
                val glassTint = applyAlpha(frame.cardColor, (Color.alpha(frame.cardColor) / 255f) * frame.cardAlpha)
                val layer = if (alpha < 0.99f) {
                    canvas.saveLayerAlpha(rectTmp.left - 8f, rectTmp.top - 8f, rectTmp.right + 8f, rectTmp.bottom + 8f, (alpha * 255f).toInt().coerceIn(0, 255))
                } else -1
                try {
                    glassDrawn = drawGlassBackground(canvas, rectTmp, radius, glassTint, frame.borderOn)
                    if (!glassDrawn) {
                        cardFillPaint.color = glassTint
                        canvas.drawRoundRect(rectTmp, radius, radius, cardFillPaint)
                    }
                } finally {
                    if (layer >= 0) canvas.restoreToCount(layer)
                }
            }
            WidgetStyle.SOLID -> {
                cardFillPaint.color = tint
                canvas.drawRoundRect(rectTmp, radius, radius, cardFillPaint)
            }
            WidgetStyle.OUTLINE -> {
                val subtleFill = applyAlpha(frame.cardColor, 0.14f * frame.cardAlpha * alpha)
                if (Color.alpha(subtleFill) > 2) {
                    cardFillPaint.color = subtleFill
                    canvas.drawRoundRect(rectTmp, radius, radius, cardFillPaint)
                }
            }
            WidgetStyle.MINIMAL -> return
        }

        if ((frame.borderOn && !glassDrawn) || frame.style == WidgetStyle.OUTLINE) {
            cardBorderPaint.color = applyAlpha(frame.borderColor, (Color.alpha(frame.borderColor) / 255f) * alpha)
            canvas.drawRoundRect(rectTmp, radius, radius, cardBorderPaint)
        }
    }

    private fun drawChargingWidget(
        canvas: Canvas,
        cfg: ChargingWidgetConfig,
        snap: ChargingSnapshot,
        face: PanelType.Face?,
        typeface: Typeface?,
        fahrenheit: Boolean,
        alpha: Float,
        scale: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        nowMs: Long = 0L,
    ) {
        val w = r - l
        val h = b - t
        val hasHeader = cfg.showTitle || cfg.showStatus
        val hasHero = cfg.showPercent || cfg.showWattage
        val primaryMetrics = buildList {
            if (cfg.showCurrent) add(WidgetFormatters.formatCurrent(snap.currentMa, cfg.currentUnit) to cfg.currentColor)
            if (cfg.showVoltage) add(WidgetFormatters.formatVoltage(snap.voltageMv, cfg.voltageUnit) to cfg.voltageColor)
            if (cfg.showTemp) add(WidgetFormatters.formatBatteryTemp(snap.tempC, cfg.tempUnit, fahrenheit) to cfg.tempColor)
        }
        val extraMetrics = buildList {
            if (cfg.showTier) add(WidgetFormatters.formatSpeedTier(snap.watts, snap.plugged) to cfg.tierColor)
            if (cfg.showCapacity && snap.capacityMah > 0) add("${snap.capacityMah} mAh" to cfg.capacityColor)
            if (cfg.showEta) add(WidgetFormatters.formatEta(snap.etaMinutes, snap.plugged, snap.percent) to cfg.etaColor)
            if (cfg.showCycles) {
                val cycLabel = when {
                    snap.cycleCount > 0 -> "${snap.cycleCount} cycles"
                    snap.technology.isNotBlank() -> "${snap.technology} · ${snap.healthLabel}"
                    else -> "Health: ${snap.healthLabel}"
                }
                add(cycLabel to cfg.cyclesColor)
            }
        }
        val stackMetrics = cfg.layout == ChargingWidgetConfig.LAYOUT_STACK || (w < 190f && primaryMetrics.size > 1)

        val headerSz = (15f * scale).coerceIn(10f, h * 0.13f)
        val heroSz = (when (cfg.layout) {
            ChargingWidgetConfig.LAYOUT_COMPACT -> 26f
            else -> 38f
        } * scale).coerceAtMost(h * 0.34f)
        val barH = if (cfg.showBar) (10f * scale).coerceIn(6f, h * 0.085f) else 0f
        val metricSz = (14f * scale).coerceIn(10f, h * 0.11f)
        val gapMin = 5f * scale

        val showExtras = extraMetrics.isNotEmpty() && h >= 92f
        applyFont(face, typeface, bold = false)
        val extraPlan = if (showExtras) {
            planMetricRows(extraMetrics, w, (h * 0.32f).coerceAtLeast(16f), metricSz * 0.92f)
        } else {
            MetricPlan.EMPTY
        }
        val footerTop = b - extraPlan.totalHeight
        val bodyBottom = if (extraPlan.totalHeight > 0f) footerTop - gapMin else b

        val primaryPlan = if (!stackMetrics && primaryMetrics.isNotEmpty()) {
            planMetricRows(primaryMetrics, w, ((bodyBottom - t) * 0.36f).coerceAtLeast(16f), metricSz)
        } else {
            MetricPlan.EMPTY
        }

        val headerH = if (hasHeader) headerSz * 1.35f else 0f
        val heroH = if (hasHero) heroSz * 1.06f else 0f
        val metricsH = when {
            primaryMetrics.isEmpty() -> 0f
            stackMetrics -> primaryMetrics.size * (metricSz * 1.22f)
            else -> primaryPlan.totalHeight
        }
        val topBands = (if (hasHeader) 1 else 0) + (if (hasHero) 1 else 0) + (if (cfg.showBar) 1 else 0) +
            (if (primaryMetrics.isNotEmpty()) 1 else 0)
        val availUpper = (bodyBottom - t).coerceAtLeast(16f)
        val upperContent = headerH + heroH + barH + metricsH
        val flexGap = if (topBands > 1) ((availUpper - upperContent).coerceAtLeast(0f) / (topBands - 1)).coerceIn(3f, 26f * scale) else 0f

        var curY = t
        if (hasHeader && curY + headerSz <= bodyBottom + 1f) {
            // Left title + signature status pill badge with live glowing dot on the right.
            val titleText = if (cfg.showTitle) cfg.titleText.ifEmpty { "Power" } else ""
            val statusText = if (cfg.showStatus) snap.statusLabel else ""
            val pillH = (headerSz * 1.28f).coerceAtLeast(16f)
            var pillW = 0f
            if (statusText.isNotEmpty() && w >= 155f) {
                applyFont(face, typeface, bold = true)
                val pillTextSz = (headerSz * 0.78f).coerceAtLeast(9f)
                textPaint.textSize = pillTextSz
                val dotR = (pillH * 0.19f).coerceIn(2.2f, 4.5f)
                val tw = textPaint.measureText(statusText)
                pillW = (tw + dotR * 2f + pillH * 0.85f).coerceAtMost(w * 0.56f)
                val pillL = r - pillW
                val accentCol = if (snap.plugged) cfg.barFillColor else cfg.statusColor
                rectTmp.set(pillL, curY, r, curY + pillH)
                barPaint.color = withAlpha(accentCol, alpha * 0.22f)
                canvas.drawRoundRect(rectTmp, pillH * 0.5f, pillH * 0.5f, barPaint)
                // Live pulsing dot when charging.
                val pulse = if (snap.plugged) 0.65f + 0.35f * kotlin.math.sin((nowMs % 1800L) / 1800.0 * Math.PI * 2.0).toFloat() else 0.85f
                barPaint.color = withAlpha(accentCol, alpha * pulse)
                canvas.drawCircle(pillL + pillH * 0.38f, curY + pillH * 0.5f, dotR, barPaint)
                textPaint.textAlign = Paint.Align.RIGHT
                textPaint.color = withAlpha(cfg.statusColor, alpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(
                    ellipsize(statusText, (pillW - dotR * 2f - pillH * 0.65f).coerceAtLeast(18f)),
                    r - pillH * 0.32f,
                    curY + pillH * 0.5f - (fm.ascent + fm.descent) * 0.5f,
                    textPaint,
                )
            }
            if (titleText.isNotEmpty()) {
                applyFont(face, typeface, bold = true)
                val titleAvail = (w - pillW - (if (pillW > 0f) 8f else 0f)).coerceAtLeast(24f)
                val tSz = fitTextSize(titleText, titleAvail, headerSz, minSize = 9.5f)
                textPaint.textSize = tSz
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = withAlpha(cfg.titleColor, alpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(ellipsize(titleText, titleAvail), l, curY + pillH * 0.5f - (fm.ascent + fm.descent) * 0.5f, textPaint)
            } else if (pillW == 0f && statusText.isNotEmpty()) {
                drawLeftRightRow(canvas, "", cfg.titleColor, true, statusText, cfg.statusColor, true, face, typeface, l, r, curY, headerSz, 9.5f, alpha)
            }
            curY += pillH + flexGap
        }

        if (hasHero && curY + 14f <= bodyBottom) {
            val pctStr = "${snap.percent.coerceIn(0, 100)}%"
            val wText = WidgetFormatters.formatWatts(snap.watts, snap.plugged)
            val maxHeroSz = heroSz.coerceAtMost((bodyBottom - curY) * if (cfg.showBar || primaryMetrics.isNotEmpty()) 0.58f else 0.92f)
            val barTightGap = if (cfg.showBar) minOf(flexGap, 12f * scale) else flexGap
            curY += drawLeftRightRow(
                canvas = canvas,
                leftText = if (cfg.showPercent) pctStr else "",
                leftColor = cfg.percentColor,
                leftBold = true,
                rightText = if (cfg.showWattage) wText else "",
                rightColor = cfg.wattageColor,
                rightBold = true,
                face = face,
                typeface = typeface,
                l = l,
                r = r,
                topY = curY,
                desiredSize = maxHeroSz,
                minSize = 14f,
                alpha = alpha,
                rightScale = if (cfg.showPercent) 0.66f else 1f,
            ) + barTightGap
        }

        if (cfg.showBar && curY + barH <= bodyBottom - (if (primaryMetrics.isNotEmpty()) 14f else 0f)) {
            val barR = barH * 0.5f
            val pctFrac = (snap.percent / 100f).coerceIn(0.03f, 1f)
            val fillR = l + w * pctFrac
            val fillCol = when {
                snap.plugged -> cfg.barFillColor
                snap.percent <= 20 -> 0xFFF87171.toInt()
                snap.percent <= 45 -> 0xFFFBBF24.toInt()
                else -> cfg.barFillColor
            }
            rectTmp.set(l, curY, r, curY + barH)
            barPaint.color = withAlpha(cfg.barTrackColor, alpha)
            canvas.drawRoundRect(rectTmp, barR, barR, barPaint)

            rectTmp.set(l, curY, fillR, curY + barH)
            barPaint.color = withAlpha(fillCol, alpha)
            canvas.drawRoundRect(rectTmp, barR, barR, barPaint)

            // Unique quirk: luminous energy pulse wave gliding smoothly across the filled bar while charging.
            if (snap.plugged && fillR - l > barH * 1.5f) {
                val fillW = fillR - l
                val phase = ((nowMs % 1_650L) / 1_650f)
                val pulseX = l + (phase * (fillW + fillW * 0.6f) - fillW * 0.3f)
                val pulseHalf = (fillW * 0.24f).coerceIn(14f, 68f)
                glyphPath.rewind()
                glyphPath.addRoundRect(rectTmp, barR, barR, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(glyphPath)
                barPaint.shader = LinearGradient(
                    pulseX - pulseHalf, curY, pulseX + pulseHalf, curY,
                    intArrayOf(0x00FFFFFF, withAlpha(0xFFFFFFFF.toInt(), alpha * 0.55f), 0x00FFFFFF),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(rectTmp, barPaint)
                barPaint.shader = null
                canvas.restore()
            }
            curY += barH + flexGap
        }

        if (primaryMetrics.isNotEmpty() && curY + 10f <= bodyBottom) {
            applyFont(face, typeface, bold = false)
            if (stackMetrics) {
                val mSz = metricSz.coerceAtMost(((bodyBottom - curY).coerceAtLeast(12f)) / primaryMetrics.size * 0.80f).coerceAtLeast(9.5f)
                textPaint.textSize = mSz
                val rowStep = mSz * 1.22f
                primaryMetrics.forEachIndexed { idx, (label, color) ->
                    val baseline = curY + idx * rowStep + mSz * 0.90f
                    if (baseline <= bodyBottom + 1f) {
                        textPaint.textAlign = Paint.Align.LEFT
                        textPaint.color = withAlpha(color, alpha)
                        canvas.drawText(ellipsize(label, w), l, baseline, textPaint)
                    }
                }
            } else {
                val finalPrimary = planMetricRows(primaryMetrics, w, (bodyBottom - curY).coerceAtLeast(12f), metricSz)
                val py = if (extraPlan.totalHeight <= 0f) (bodyBottom - finalPrimary.totalHeight).coerceAtLeast(curY) else curY
                drawMetricPlan(canvas, finalPrimary, l, r, py, alpha)
            }
        }

        if (extraPlan.totalHeight > 0f) {
            applyFont(face, typeface, bold = false)
            drawMetricPlan(canvas, extraPlan, l, r, footerTop, alpha)
        }
    }

    private fun drawLeftRightRow(
        canvas: Canvas,
        leftText: String,
        leftColor: Int,
        leftBold: Boolean,
        rightText: String,
        rightColor: Int,
        rightBold: Boolean,
        face: PanelType.Face?,
        typeface: Typeface?,
        l: Float,
        r: Float,
        topY: Float,
        desiredSize: Float,
        minSize: Float,
        alpha: Float,
        rightScale: Float = 1f,
    ): Float {
        val w = (r - l).coerceAtLeast(20f)
        var sz = desiredSize.coerceAtLeast(minSize)
        if (leftText.isNotEmpty() && rightText.isNotEmpty()) {
            while (sz > minSize) {
                applyFont(face, typeface, bold = leftBold)
                textPaint.textSize = sz
                val lw = textPaint.measureText(leftText)
                applyFont(face, typeface, bold = rightBold)
                textPaint.textSize = sz * rightScale
                val rw = textPaint.measureText(rightText)
                if (lw + rw + 8f <= w) break
                sz = (sz * 0.90f).coerceAtLeast(minSize)
            }
        } else if (leftText.isNotEmpty()) {
            applyFont(face, typeface, bold = leftBold)
            sz = fitTextSize(leftText, w, sz, minSize)
        } else if (rightText.isNotEmpty()) {
            applyFont(face, typeface, bold = rightBold)
            sz = fitTextSize(rightText, w, sz * rightScale, minSize) / rightScale
        }

        applyFont(face, typeface, bold = leftBold)
        textPaint.textSize = sz
        val fmRow = textPaint.fontMetrics
        val baseline = topY - fmRow.ascent
        var rightReserve = 0f
        if (rightText.isNotEmpty()) {
            val rSz = (sz * rightScale).coerceAtLeast(9f)
            applyFont(face, typeface, bold = rightBold)
            textPaint.textSize = rSz
            textPaint.textAlign = if (leftText.isEmpty()) Paint.Align.LEFT else Paint.Align.RIGHT
            textPaint.color = withAlpha(rightColor, alpha)
            val drawnRight = if (leftText.isEmpty()) ellipsize(rightText, w) else ellipsize(rightText, w * 0.56f)
            rightReserve = textPaint.measureText(drawnRight) + 8f
            canvas.drawText(drawnRight, if (leftText.isEmpty()) l else r, baseline, textPaint)
        }
        if (leftText.isNotEmpty()) {
            val availL = (w - rightReserve).coerceAtLeast(18f)
            applyFont(face, typeface, bold = leftBold)
            textPaint.textSize = sz
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = withAlpha(leftColor, alpha)
            canvas.drawText(ellipsize(leftText, availL), l, baseline, textPaint)
        }
        return (fmRow.descent - fmRow.ascent).coerceAtLeast(sz * 1.12f)
    }

    private fun planMetricRows(
        items: List<Pair<String, Int>>,
        maxWidth: Float,
        maxHeight: Float,
        desiredSize: Float,
        minSize: Float = 9.5f,
    ): MetricPlan {
        if (items.isEmpty() || maxWidth <= 20f || maxHeight <= 8f) return MetricPlan.EMPTY
        val itemGap = 10f
        val clampedDesired = desiredSize.coerceAtLeast(minSize)
        var sz = clampedDesired

        fun packAt(fontSize: Float): MetricPlan {
            textPaint.textSize = fontSize
            val lineH = fontSize * 1.16f
            val rowGap = fontSize * 0.22f
            val measured = items.map { (lbl, col) -> MeasuredMetric(lbl, col, textPaint.measureText(lbl)) }
            val rows = mutableListOf<MetricRow>()
            var cur = mutableListOf<MeasuredMetric>()
            var curTextW = 0f
            for (m in measured) {
                val needed = if (cur.isEmpty()) m.width else curTextW + itemGap * cur.size + m.width
                if (cur.isNotEmpty() && needed > maxWidth) {
                    rows += MetricRow(cur.toList(), curTextW)
                    cur = mutableListOf(m)
                    curTextW = m.width
                } else {
                    cur += m
                    curTextW += m.width
                }
            }
            if (cur.isNotEmpty()) rows += MetricRow(cur.toList(), curTextW)
            val totalH = rows.size * lineH + (rows.size - 1).coerceAtLeast(0) * rowGap
            return MetricPlan(rows, fontSize, lineH, rowGap, totalH)
        }

        var plan = packAt(sz)
        while ((plan.totalHeight > maxHeight + 1f || plan.rows.any { row -> row.items.any { it.width > maxWidth } }) && sz > minSize) {
            sz = (sz * 0.88f).coerceAtLeast(minSize)
            plan = packAt(sz)
        }

        // Guarantee rows never exceed maxHeight even in compact cards.
        val maxRows = ((maxHeight + plan.rowGap) / (plan.lineHeight + plan.rowGap)).toInt().coerceAtLeast(1)
        if (plan.rows.size > maxRows) {
            val evenRows = MutableList(maxRows) { mutableListOf<MeasuredMetric>() }
            val perRow = (items.size + maxRows - 1) / maxRows
            textPaint.textSize = plan.fontSize
            items.forEachIndexed { idx, (lbl, col) ->
                val bucket = (idx / perRow).coerceAtMost(maxRows - 1)
                evenRows[bucket] += MeasuredMetric(lbl, col, textPaint.measureText(lbl))
            }
            val packed = evenRows.filter { it.isNotEmpty() }.map { rList ->
                MetricRow(rList, rList.sumOf { it.width.toDouble() }.toFloat())
            }
            val totalH = packed.size * plan.lineHeight + (packed.size - 1).coerceAtLeast(0) * plan.rowGap
            return plan.copy(rows = packed, totalHeight = totalH)
        }
        return plan
    }

    private fun drawMetricPlan(
        canvas: Canvas,
        plan: MetricPlan,
        l: Float,
        r: Float,
        topY: Float,
        alpha: Float,
        centered: Boolean = false,
    ) {
        if (plan.rows.isEmpty()) return
        val w = (r - l).coerceAtLeast(20f)
        textPaint.textSize = plan.fontSize
        val fm = textPaint.fontMetrics
        val minGap = 6f
        plan.rows.forEachIndexed { rowIdx, row ->
            val y = topY + rowIdx * (plan.lineHeight + plan.rowGap) - fm.ascent
            val k = row.items.size
            if (k == 1) {
                val item = row.items[0]
                textPaint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
                textPaint.color = withAlpha(item.color, alpha)
                canvas.drawText(ellipsize(item.label, w), if (centered) (l + r) * 0.5f else l, y, textPaint)
            } else {
                val maxTextBudget = (w - minGap * (k - 1)).coerceAtLeast(20f)
                val fits = row.totalTextWidth <= maxTextBudget
                val gap = if (fits) (if (centered) minOf(18f, (w - row.totalTextWidth) / (k - 1)) else (w - row.totalTextWidth) / (k - 1)) else minGap
                var curX = if (centered && fits) (l + r - (row.totalTextWidth + gap * (k - 1))) * 0.5f else l
                row.items.forEachIndexed { colIdx, item ->
                    val cellMax = if (fits) {
                        item.width + 2f
                    } else {
                        ((maxTextBudget * (item.width / row.totalTextWidth.coerceAtLeast(1f)))).coerceAtLeast(14f)
                    }
                    val drawn = if (fits) item.label else ellipsize(item.label, cellMax)
                    textPaint.color = withAlpha(item.color, alpha)
                    if (!centered && colIdx == k - 1 && fits) {
                        textPaint.textAlign = Paint.Align.RIGHT
                        canvas.drawText(drawn, r, y, textPaint)
                    } else {
                        textPaint.textAlign = Paint.Align.LEFT
                        canvas.drawText(drawn, curX, y, textPaint)
                        curX += (if (fits) item.width else textPaint.measureText(drawn)) + gap
                    }
                }
            }
        }
    }

    private fun drawWeatherWidget(
        canvas: Canvas,
        cfg: WeatherWidgetConfig,
        reading: WeatherReading?,
        theme: PanelTheme,
        face: PanelType.Face?,
        typeface: Typeface?,
        fahrenheit: Boolean,
        is24h: Boolean,
        alpha: Float,
        scale: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
    ) {
        val isSample = reading == null
        val sample = reading ?: WeatherReading(21.5f, 1, true, "Local", 0L, 25f, 15f, 22f, 54, 12f, 1015)
        val wide = r - l
        val tall = b - t
        val tempStr = WidgetFormatters.formatWeatherTemp(sample.temperatureC, cfg.unitOverride, fahrenheit, cfg.tempDecimals)
        // Extra details (feels-like, humidity, wind, pressure) — in Xiaomi style, H/L is shown in the hero right stack!
        val extraDetails = buildList {
            if (cfg.showFeelsLike) {
                val flVal = sample.feelsLikeC ?: if (isSample) sample.temperatureC else null
                if (flVal != null) {
                    val fl = WidgetFormatters.formatTempShort(flVal, cfg.unitOverride, fahrenheit)
                    add("Feels $fl" to cfg.feelsLikeColor)
                }
            }
            if (cfg.showHumidity) {
                val hum = sample.humidityPct ?: if (isSample) 55 else null
                if (hum != null) add("Hum $hum%" to cfg.humidityColor)
            }
            if (cfg.showWind) {
                val wind = sample.windKmh ?: if (isSample) 12f else null
                if (wind != null) add(WidgetFormatters.formatWind(wind, cfg.windUnit) to cfg.windColor)
            }
            if (cfg.showPressure) {
                val pres = sample.pressureHpa ?: if (isSample) 1014 else null
                if (pres != null) add("$pres hPa" to cfg.pressureColor)
            }
        }
        val weatherDetails = buildList {
            if (cfg.showHighLow) {
                val hiVal = sample.highC ?: if (isSample) sample.temperatureC + 3.5f else null
                val loVal = sample.lowC ?: if (isSample) sample.temperatureC - 5.5f else null
                if (hiVal != null && loVal != null) {
                    val hi = WidgetFormatters.formatTempShort(hiVal, cfg.unitOverride, fahrenheit)
                    val lo = WidgetFormatters.formatTempShort(loVal, cfg.unitOverride, fahrenheit)
                    add("H:$hi L:$lo" to cfg.highLowColor)
                }
            }
            addAll(extraDetails)
        }
        val detSz = (13f * scale).coerceIn(10f, tall * 0.11f)
        val showExtraRow = weatherDetails.isNotEmpty() && tall >= 94f
        applyFont(face, typeface, bold = false)
        val detPlan = if (showExtraRow) {
            planMetricRows(weatherDetails, wide, (tall * 0.34f).coerceAtLeast(16f), detSz)
        } else {
            MetricPlan.EMPTY
        }
        val detTop = b - detPlan.totalHeight
        val aboveDetBottom = if (detPlan.totalHeight > 0f) detTop - 5f * scale else b

        if (cfg.layout == WeatherWidgetConfig.LAYOUT_XIAOMI) {
            // 1:1 Xiaomi HyperOS subscreencenter rear weather proportions, fully configurable:
            // Top row: City name (left, ~32px) + translucent time pill (right, ~42px tall)
            // Upper-mid hero: Giant temperature (left, up to ~150px) + right-aligned [icon + Condition (~32px)] / [High / Low (~30px)]
            // Lower bottom strip (anchored down near bottom): 4-column hourly forecast (time ~26px -> icon ~52px -> temp ~32px).
            val isHeroTall = tall >= 320f && wide >= 360f
            val padTop = if (isHeroTall) (tall * 0.055f).coerceIn(14f, 34f) else (tall * 0.025f).coerceIn(2f, 14f)
            var curY = t + padTop
            val headerSz = if (isHeroTall) (tall * 0.105f).coerceIn(36f, 54f) else (21f * scale).coerceIn(14f, minOf(38f, tall * 0.16f))
            val pillH = if (isHeroTall) (headerSz * 1.12f).coerceIn(38f, 52f) else (headerSz * 1.30f).coerceIn(22f, 40f)
            val pillText = if (cfg.showFreshness) {
                WidgetFormatters.formatFreshness(sample.fetchedAt, System.currentTimeMillis())
            } else {
                java.text.SimpleDateFormat(if (is24h) "HH:mm" else "h:mm", Locale.getDefault()).format(java.util.Date())
            }
            val showTopPill = wide >= 175f
            var pillW = 0f
            if (showTopPill && pillText.isNotBlank()) {
                applyFont(face, typeface, bold = true)
                val pSz = (headerSz * 0.76f + 2f).coerceIn(12f, 30f)
                textPaint.textSize = pSz
                val tw = textPaint.measureText(pillText)
                pillW = (tw + pillH * 1.05f).coerceAtMost(wide * 0.44f)
                rectTmp.set(r - pillW, curY, r, curY + pillH)
                barPaint.color = withAlpha(0xFFFFFFFF.toInt(), alpha * 0.22f)
                canvas.drawRoundRect(rectTmp, pillH * 0.5f, pillH * 0.5f, barPaint)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = withAlpha(if (cfg.showFreshness) cfg.freshnessColor else 0xF5FFFFFF.toInt(), alpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(
                    ellipsize(pillText, (pillW - pillH * 0.5f).coerceAtLeast(20f)),
                    r - pillW * 0.5f,
                    curY + pillH * 0.5f - (fm.ascent + fm.descent) * 0.5f,
                    textPaint,
                )
            }
            val displayPlace = sample.place.substringBefore(',').trim()
            if (cfg.showPlace && displayPlace.isNotBlank()) {
                applyFont(face, typeface, bold = true)
                val availPlaceW = (wide - pillW - (if (pillW > 0f) 12f else 0f)).coerceAtLeast(32f)
                val pSz = fitTextSize(displayPlace, availPlaceW, headerSz, minSize = 10.5f)
                textPaint.textSize = pSz
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = withAlpha(cfg.placeColor, alpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(ellipsize(displayPlace, availPlaceW), l, curY + pillH * 0.5f - (fm.ascent + fm.descent) * 0.5f, textPaint)
            }
            curY += pillH + (if (isHeroTall) tall * 0.032f else tall * 0.025f).coerceIn(4f, 18f)

            // Optional extra details footer (only if user explicitly turned on Feels/Humidity/Wind/Pressure).
            applyFont(face, typeface, bold = false)
            val xPlan = if (extraDetails.isNotEmpty() && tall >= 100f) {
                planMetricRows(extraDetails, wide, (tall * 0.16f).coerceAtLeast(16f), (12.5f * scale).coerceIn(9.5f, 20f))
            } else {
                MetricPlan.EMPTY
            }
            val padBottom = if (isHeroTall && xPlan.totalHeight <= 0f) (tall * 0.035f).coerceIn(8f, 22f) else 0f
            val bottomLimit = (if (xPlan.totalHeight > 0f) b - xPlan.totalHeight - 6f else b) - padBottom

            // Anchor 4-column hourly forecast lower & larger near the bottom just like the Xiaomi screenshot.
            val showHourly = (bottomLimit - curY) >= 170f && wide >= 220f
            val hourlyH = if (showHourly) {
                if (isHeroTall) ((bottomLimit - curY) * 0.42f).coerceIn(145f, 205f)
                else ((bottomLimit - curY) * 0.46f).coerceIn(90f, 175f)
            } else 0f
            val hourlyTop = bottomLimit - hourlyH
            val midGap = if (showHourly) (if (isHeroTall) tall * 0.055f else tall * 0.035f).coerceIn(6f, 34f) else 0f
            val heroBottom = if (showHourly) hourlyTop - midGap else bottomLimit
            val heroH = (heroBottom - curY).coerceAtLeast(36f)
            val heroMidY = curY + heroH * 0.50f

            // Right-side stack: 1:1 text-to-icon-to-subtext scale ([icon + Condition] above [High / Low]).
            val condSz = if (isHeroTall) (headerSz * 1.02f).coerceIn(24f, 36f) else (18f * scale).coerceIn(11f, minOf(30f, heroH * 0.34f))
            val hlSz = if (isHeroTall) (condSz * 0.94f).coerceIn(22f, 34f) else (condSz * 0.92f).coerceIn(10.5f, minOf(28f, heroH * 0.32f))
            val iconSz = if (cfg.showIcon) (condSz * 1.42f).coerceIn(18f, 52f) else 0f

            val hiVal = sample.highC ?: if (isSample) sample.temperatureC + 3.5f else null
            val loVal = sample.lowC ?: if (isSample) sample.temperatureC - 5.5f else null
            val hasHL = cfg.showHighLow && hiVal != null && loVal != null
            val hasCondRow = cfg.showCondition || cfg.showIcon
            val rightStackW: Float

            if (hasCondRow || hasHL) {
                applyFont(face, typeface, bold = true)
                textPaint.textSize = condSz
                val condW = if (cfg.showCondition) textPaint.measureText(sample.condition.word) else 0f
                val iconGap = (condSz * 0.36f).coerceIn(6f, 14f)
                val row1W = condW + (if (iconSz > 0f) iconSz + (if (condW > 0f) iconGap else 0f) else 0f)
                val hiStr = if (hasHL) WidgetFormatters.formatTempShort(hiVal!!, cfg.unitOverride, fahrenheit) else ""
                val loStr = if (hasHL) WidgetFormatters.formatTempShort(loVal!!, cfg.unitOverride, fahrenheit) else ""
                textPaint.textSize = hlSz
                val slashW = textPaint.measureText(" / ")
                val row2W = if (hasHL) textPaint.measureText(hiStr) + slashW + textPaint.measureText(loStr) else 0f
                rightStackW = maxOf(row1W, row2W).coerceAtMost(wide * 0.56f)

                val stackGap = (heroH * 0.14f).coerceIn(5f, 18f)
                val row1H = maxOf(iconSz, if (cfg.showCondition) condSz * 1.1f else 0f)
                val row2H = if (hasHL) hlSz * 1.1f else 0f
                val totalStackH = row1H + (if (hasCondRow && hasHL) stackGap else 0f) + row2H
                var sy = heroMidY - totalStackH * 0.5f

                if (hasCondRow) {
                    val r1Cy = sy + row1H * 0.5f
                    if (cfg.showCondition) {
                        applyFont(face, typeface, bold = true)
                        val maxCondW = (rightStackW - (if (iconSz > 0f) iconSz + iconGap else 0f)).coerceAtLeast(24f)
                        val fittedCondSz = fitTextSize(sample.condition.word, maxCondW, condSz, 10f)
                        textPaint.textSize = fittedCondSz
                        textPaint.textAlign = Paint.Align.RIGHT
                        textPaint.color = withAlpha(cfg.conditionColor, alpha)
                        val fm = textPaint.fontMetrics
                        val drawnWord = ellipsize(sample.condition.word, maxCondW)
                        val drawnW = textPaint.measureText(drawnWord)
                        canvas.drawText(drawnWord, r, r1Cy - (fm.ascent + fm.descent) * 0.5f, textPaint)
                        if (iconSz > 0f) {
                            drawWeatherIcon(canvas, cfg, sample, theme, r - drawnW - iconGap - iconSz, r1Cy - iconSz * 0.5f, iconSz, alpha)
                        }
                    } else if (iconSz > 0f) {
                        drawWeatherIcon(canvas, cfg, sample, theme, r - iconSz, r1Cy - iconSz * 0.5f, iconSz, alpha)
                    }
                    sy += row1H + stackGap
                }

                if (hasHL) {
                    val r2Cy = sy + row2H * 0.5f
                    applyFont(face, typeface, bold = true)
                    textPaint.textSize = hlSz
                    val fm = textPaint.fontMetrics
                    val base = r2Cy - (fm.ascent + fm.descent) * 0.5f
                    val loW = textPaint.measureText(loStr)
                    val slW = textPaint.measureText(" / ")
                    textPaint.textAlign = Paint.Align.RIGHT
                    textPaint.color = withAlpha(cfg.highLowColor, alpha)
                    canvas.drawText(loStr, r, base, textPaint)
                    textPaint.color = withAlpha(cfg.highLowColor, alpha * 0.48f)
                    canvas.drawText(" / ", r - loW, base, textPaint)
                    textPaint.color = withAlpha(cfg.highLowColor, alpha)
                    canvas.drawText(hiStr, r - loW - slW, base, textPaint)
                }
            } else {
                rightStackW = 0f
            }

            // Left-side hero temperature (massive crisp numeral with degree symbol, 1:1 to Xiaomi's "3°").
            if (cfg.showTemp) {
                val heroTempDisplay = if (cfg.tempDecimals) {
                    tempStr.replace("°C", "°").replace("°F", "°")
                } else {
                    WidgetFormatters.formatTempShort(sample.temperatureC, cfg.unitOverride, fahrenheit)
                }
                applyFont(face, typeface, bold = true)
                val availTempW = (wide - rightStackW - (if (rightStackW > 0f) 14f else 0f)).coerceAtLeast(48f)
                val desiredTempSz = if (isHeroTall) (heroH * 1.16f).coerceIn(84f, 176f) else (heroH * 1.02f).coerceIn(30f, 132f)
                val tempSize = fitTextSize(heroTempDisplay, availTempW, desiredTempSz, minSize = 18f)
                textPaint.textSize = tempSize
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = withAlpha(cfg.tempColor, alpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(heroTempDisplay, l, heroMidY - (fm.ascent + fm.descent) * 0.5f, textPaint)
            }

            // Bottom 4-column hourly forecast strip (larger, anchored lower toward the bottom edge).
            if (showHourly) {
                val points: List<HourlyForecast> = if (sample.hourly.size >= 4) {
                    sample.hourly.take(4)
                } else {
                    val cal = java.util.Calendar.getInstance()
                    val baseHr = cal.get(java.util.Calendar.HOUR_OF_DAY)
                    List(4) { idx ->
                        val hr = (baseHr + idx + 1) % 24
                        val hrStr = if (is24h) String.format(Locale.US, "%02d:00", hr) else {
                            val h12 = if (hr % 12 == 0) 12 else hr % 12
                            "${h12}${if (hr < 12) "a" else "p"}"
                        }
                        val isHrDay = hr in 6..18
                        HourlyForecast(hrStr, sample.temperatureC, sample.code, isHrDay)
                    }
                }
                val colW = wide / 4f
                val hrSz = if (isHeroTall) (hourlyH * 0.225f + 2f).coerceIn(24f, 36f) else (hourlyH * 0.23f + 2f).coerceIn(15f, 28f)
                val hrIconSz = if (isHeroTall) (hourlyH * 0.34f).coerceIn(36f, 56f) else (hourlyH * 0.34f).coerceIn(22f, 48f)
                val hrTempSz = if (isHeroTall) (hourlyH * 0.21f).coerceIn(22f, 34f) else (hourlyH * 0.24f).coerceIn(13f, 30f)
                // Anchor the 3-row hourly block neatly toward the bottom of hourlyH.
                val rowGap1 = (hourlyH * 0.08f).coerceIn(6f, 16f)
                val rowGap2 = (hourlyH * 0.09f).coerceIn(6f, 18f)
                val totalBlockH = hrSz * 1.10f + rowGap1 + hrIconSz + rowGap2 + hrTempSz * 1.10f
                val hrTopY = (bottomLimit - totalBlockH).coerceAtLeast(hourlyTop)
                val iconY = hrTopY + hrSz * 1.10f + rowGap1
                val tempY = iconY + hrIconSz + rowGap2

                points.forEachIndexed { idx, hp ->
                    val cx = l + colW * (idx + 0.5f)
                    // Hour label in soft muted translucent white (1:1 scale with temps).
                    applyFont(face, typeface, bold = true)
                    textPaint.textSize = hrSz
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.color = withAlpha(0xFFFFFFFF.toInt(), alpha * 0.50f)
                    val hfm = textPaint.fontMetrics
                    canvas.drawText(hp.hourLabel, cx, hrTopY - hfm.ascent, textPaint)

                    // Colored weather icon.
                    val fakeReading = sample.copy(temperatureC = hp.temperatureC, code = hp.code, isDay = hp.isDay)
                    drawWeatherIcon(canvas, cfg, fakeReading, theme, cx - hrIconSz * 0.5f, iconY, hrIconSz, alpha)

                    // Predicted temperature.
                    applyFont(face, typeface, bold = true)
                    textPaint.textSize = hrTempSz
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.color = withAlpha(cfg.tempColor, alpha)
                    val tfm = textPaint.fontMetrics
                    val tStr = WidgetFormatters.formatTempShort(hp.temperatureC, cfg.unitOverride, fahrenheit)
                    canvas.drawText(tStr, cx, tempY - tfm.ascent, textPaint)
                }
            }

            if (xPlan.totalHeight > 0f) {
                applyFont(face, typeface, bold = false)
                drawMetricPlan(canvas, xPlan, l, r, b - xPlan.totalHeight, alpha)
            }
            return
        }

        val footerOn = (cfg.showPlace && sample.place.isNotBlank()) || cfg.showFreshness
        val footerSize = if (footerOn) (14f * scale).coerceIn(10.5f, tall * 0.12f) else 0f
        val footerH = if (footerOn) footerSize * 1.15f else 0f
        val footerTop = if (footerOn) (aboveDetBottom - footerH).coerceAtLeast(t + 16f) else aboveDetBottom
        val upperLimit = if (footerOn) footerTop - 4f * scale else aboveDetBottom
        val upperH = (upperLimit - t).coerceAtLeast(16f)

        val desiredTempSize = (when (cfg.layout) {
            WeatherWidgetConfig.LAYOUT_LARGE_TEMP -> 40f
            WeatherWidgetConfig.LAYOUT_COMPACT -> 26f
            else -> 32f
        } * scale).coerceAtMost(upperH * (if (cfg.showCondition) 0.56f else 0.85f))
        val iconSize = (when (cfg.layout) {
            WeatherWidgetConfig.LAYOUT_COMPACT -> 28f
            else -> 38f
        } * scale).coerceAtMost(minOf(upperH * 0.56f, wide * 0.30f))

        applyFont(face, typeface, bold = true)
        val availTempW = if (cfg.showIcon) (wide - iconSize - 8f).coerceAtLeast(36f) else wide
        val tempSize = fitTextSize(tempStr, availTempW, desiredTempSize, minSize = 14f)
        val topRowH = maxOf(if (cfg.showIcon) iconSize else 0f, if (cfg.showTemp) tempSize else 0f)
        val condSize = if (cfg.showCondition) fitTextSize(sample.condition.word, wide, (16.5f * scale).coerceAtMost(tall * 0.14f), 11f) else 0f
        val condH = if (cfg.showCondition) condSize * 1.16f else 0f
        val gap = if (topRowH > 0f && condH > 0f) ((upperH - topRowH - condH).coerceAtLeast(3f) * 0.45f) else 0f

        var curY = t
        if (cfg.showIcon) {
            drawWeatherIcon(canvas, cfg, sample, theme, l, curY + (topRowH - iconSize) * 0.5f, iconSize, alpha)
        }
        if (cfg.showTemp) {
            applyFont(face, typeface, bold = true)
            textPaint.textSize = tempSize
            textPaint.color = withAlpha(cfg.tempColor, alpha)
            val fm = textPaint.fontMetrics
            val tempBase = curY + topRowH * 0.5f - (fm.ascent + fm.descent) * 0.5f
            if (cfg.showIcon) {
                textPaint.textAlign = Paint.Align.RIGHT
                canvas.drawText(tempStr, r, tempBase, textPaint)
            } else {
                textPaint.textAlign = Paint.Align.LEFT
                canvas.drawText(tempStr, l, tempBase, textPaint)
            }
        }
        curY += topRowH + gap

        if (cfg.showCondition && curY + condSize <= upperLimit + 1f) {
            applyFont(face, typeface, bold = true)
            textPaint.textSize = condSize
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = withAlpha(cfg.conditionColor, alpha)
            canvas.drawText(ellipsize(sample.condition.word, wide), l, curY + condSize * 0.90f, textPaint)
        }

        if (footerOn && footerTop + footerSize * 0.8f <= aboveDetBottom + 2f) {
            val fresh = if (cfg.showFreshness) WidgetFormatters.formatFreshness(sample.fetchedAt, System.currentTimeMillis()) else ""
            drawLeftRightRow(
                canvas = canvas,
                leftText = if (cfg.showPlace && sample.place.isNotBlank()) sample.place else "",
                leftColor = cfg.placeColor,
                leftBold = false,
                rightText = fresh,
                rightColor = cfg.freshnessColor,
                rightBold = false,
                face = face,
                typeface = typeface,
                l = l,
                r = r,
                topY = footerTop,
                desiredSize = footerSize,
                minSize = 10f,
                alpha = alpha,
            )
        }

        if (detPlan.totalHeight > 0f) {
            applyFont(face, typeface, bold = false)
            drawMetricPlan(canvas, detPlan, l, r, detTop, alpha)
        }
    }

    private fun drawSystemWidget(
        canvas: Canvas,
        cfg: SystemWidgetConfig,
        snap: SystemSnapshot,
        batteryHealth: String,
        face: PanelType.Face?,
        typeface: Typeface?,
        alpha: Float,
        scale: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
    ) {
        val w = r - l
        val h = b - t
        val hasHeader = cfg.showTitle || cfg.showHealth
        val hasBars = cfg.showBars && cfg.layout == SystemWidgetConfig.LAYOUT_BARS
        val sysDetails = buildList {
            if (cfg.showRamFree) add(String.format(Locale.US, "%.1f GB free", snap.ramFreeGb) to cfg.ramFreeColor)
            if (cfg.showCpu) {
                val cpuText = if (snap.cpuGhz > 0.2f) String.format(Locale.US, "%dc · %.1f GHz", snap.cpuCores, snap.cpuGhz) else "${snap.cpuCores} cores"
                add(cpuText to cfg.cpuColor)
            }
            if (cfg.showDisplayInfo) add("${snap.refreshHz} Hz" to cfg.displayColor)
            if (cfg.showOsInfo) add("Android ${snap.androidVersion}" to cfg.osColor)
        }
        val showSysDetails = sysDetails.isNotEmpty() && h >= 92f
        val uptimeSz = if (cfg.showUptime) (13f * scale).coerceIn(10f, h * 0.115f) else 0f
        val uptimeH = if (cfg.showUptime) uptimeSz * 1.15f else 0f
        val gapMin = 4f * scale
        val uptimeTop = b - uptimeH
        val detMaxBottom = if (cfg.showUptime) uptimeTop - gapMin else b

        val detSz = (13f * scale).coerceIn(10f, h * 0.11f)
        applyFont(face, typeface, bold = false)
        val detPlan = if (showSysDetails && detMaxBottom - t > 38f) {
            planMetricRows(sysDetails, w, ((detMaxBottom - t) * 0.42f).coerceAtLeast(16f), detSz)
        } else {
            MetricPlan.EMPTY
        }
        val detTop = detMaxBottom - detPlan.totalHeight
        val bodyBottom = if (detPlan.totalHeight > 0f) detTop - gapMin else detMaxBottom

        val headerSz = if (hasHeader) (15f * scale).coerceAtMost(h * 0.13f) else 0f
        val availUpper = (bodyBottom - t).coerceAtLeast(16f)
        val rowCount = (if (cfg.showRam) 1 else 0) + (if (cfg.showStorage) 1 else 0)
        val rawRowSz = (15f * scale).coerceIn(10.5f, h * 0.135f)
        val rawBarH = if (hasBars) (7f * scale).coerceIn(4.5f, h * 0.065f) else 0f
        val headerH = if (hasHeader) headerSz * 1.15f else 0f
        val rawRowH = rawRowSz * 1.16f + (if (hasBars) rawBarH + 4f else 0f)
        val upperNeeded = headerH + rowCount * rawRowH + gapMin * (rowCount + if (hasHeader) 0 else -1).coerceAtLeast(0)
        val shrink = if (upperNeeded > availUpper && upperNeeded > 1f) (availUpper / upperNeeded).coerceIn(0.65f, 1f) else 1f
        val rowTextSz = (rawRowSz * shrink).coerceAtLeast(9.5f)
        val barH = (rawBarH * shrink).coerceAtLeast(3.5f)
        val bands = (if (hasHeader) 1 else 0) + rowCount
        val actRowH = rowTextSz * 1.16f + (if (hasBars) barH + 4f else 0f)
        val contentH = (if (hasHeader) headerH * shrink else 0f) + rowCount * actRowH
        val gap = if (bands > 1) ((availUpper - contentH).coerceAtLeast(0f) / (bands - 1)).coerceIn(2.5f, 20f * scale) else 0f

        var curY = t
        if (hasHeader && curY + headerSz * shrink <= bodyBottom + 1f) {
            curY += drawLeftRightRow(
                canvas = canvas,
                leftText = if (cfg.showTitle) cfg.titleText.ifEmpty { "System" } else "",
                leftColor = cfg.titleColor,
                leftBold = true,
                rightText = if (cfg.showHealth) batteryHealth else "",
                rightColor = cfg.healthColor,
                rightBold = true,
                face = face,
                typeface = typeface,
                l = l,
                r = r,
                topY = curY,
                desiredSize = headerSz * shrink,
                minSize = 9.5f,
                alpha = alpha,
            ) + gap
        }

        val useDualGauges = hasBars && cfg.showRam && cfg.showStorage && (bodyBottom - curY) >= 120f && w >= 245f
        if (useDualGauges) {
            // Unique quirk: side-by-side luminous 270° radial telemetry gauges for RAM & Storage on tall/hero cards!
            val gaugeZoneH = (bodyBottom - curY).coerceAtLeast(100f)
            val halfW = (w - 14f) * 0.5f
            val rGauge = minOf(halfW * 0.44f, gaugeZoneH * 0.43f).coerceIn(28f, 92f)
            val cy = curY + gaugeZoneH * 0.50f
            val strokeW = (rGauge * 0.19f).coerceIn(5f, 14f)

            fun drawGauge(cx: Float, title: String, pct: Int, subVal: String, arcCol: Int, textCol: Int) {
                val frac = (pct / 100f).coerceIn(0.02f, 1f)
                rectTmp.set(cx - rGauge, cy - rGauge, cx + rGauge, cy + rGauge)
                ringPaint.strokeWidth = strokeW
                ringPaint.strokeCap = Paint.Cap.ROUND
                ringPaint.color = withAlpha(cfg.barTrackColor, alpha)
                canvas.drawArc(rectTmp, 135f, 270f, false, ringPaint)
                ringPaint.color = withAlpha(arcCol, alpha)
                canvas.drawArc(rectTmp, 135f, 270f * frac, false, ringPaint)
                // Glowing tip dot at the active arc head.
                val endRad = Math.toRadians(135.0 + 270.0 * frac)
                val tipX = cx + (Math.cos(endRad) * rGauge).toFloat()
                val tipY = cy + (Math.sin(endRad) * rGauge).toFloat()
                barPaint.color = withAlpha(0xFFFFFFFF.toInt(), alpha * 0.92f)
                canvas.drawCircle(tipX, tipY, strokeW * 0.36f, barPaint)

                // Centered bold percentage + label underneath.
                applyFont(face, typeface, bold = true)
                val pctStr = "$pct%"
                textPaint.textSize = fitTextSize(pctStr, rGauge * 1.45f, rGauge * 0.54f, 12f)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = withAlpha(textCol, alpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(pctStr, cx, cy - (fm.ascent + fm.descent) * 0.35f, textPaint)

                applyFont(face, typeface, bold = false)
                val subSz = (rGauge * 0.24f).coerceIn(9.5f, 18f)
                textPaint.textSize = subSz
                textPaint.color = withAlpha(textCol, alpha * 0.78f)
                canvas.drawText(ellipsize(title, rGauge * 1.4f), cx, cy + rGauge * 0.42f, textPaint)
                canvas.drawText(ellipsize(subVal, halfW), cx, cy + rGauge + subSz * 0.48f, textPaint)
            }

            val ramSub = if (snap.ramTotalGb > 0.1f) String.format(Locale.US, "%.1f/%.0f GB", snap.ramUsedGb, snap.ramTotalGb) else "${snap.ramUsedPct}%"
            val stSub = String.format(Locale.US, "%.0f GB free", snap.storageFreeGb)
            drawGauge(l + halfW * 0.5f, "RAM", snap.ramUsedPct, ramSub, cfg.ramBarColor, cfg.ramColor)
            drawGauge(r - halfW * 0.5f, "Storage", snap.storageUsedPct, stSub, cfg.storageBarColor, cfg.storageColor)
        } else {
            val fullRowNeeded = rowTextSz * 1.15f + (if (hasBars) barH + 2f else 0f)
            if (cfg.showRam && curY + rowTextSz <= bodyBottom + 1f) {
                val ramVal = if (cfg.ramFormat == "GB" && snap.ramTotalGb > 0.1f) {
                    String.format(Locale.US, "%.1f/%.0f GB", snap.ramUsedGb, snap.ramTotalGb)
                } else {
                    "${snap.ramUsedPct}%"
                }
                val fitsBar = hasBars && curY + fullRowNeeded <= bodyBottom + 1f
                curY = drawLabeledMetricRow(
                    canvas, "RAM", ramVal, snap.ramUsedPct / 100f, cfg.ramColor,
                    fitsBar, cfg.ramBarColor, cfg.barTrackColor, face, typeface, alpha,
                    rowTextSz, barH, gap, l, curY, r,
                )
            }

            if (cfg.showStorage && curY + rowTextSz <= bodyBottom + 1f) {
                val stVal = if (cfg.storageFormat == "PCT") {
                    "${snap.storageUsedPct}%"
                } else {
                    String.format(Locale.US, "%.0f GB free", snap.storageFreeGb)
                }
                val fitsBar = hasBars && curY + fullRowNeeded <= bodyBottom + 1f
                curY = drawLabeledMetricRow(
                    canvas, "Storage", stVal, snap.storageUsedPct / 100f, cfg.storageColor,
                    fitsBar, cfg.storageBarColor, cfg.barTrackColor, face, typeface, alpha,
                    rowTextSz, barH, gap, l, curY, r,
                )
            }
        }

        if (detPlan.totalHeight > 0f) {
            applyFont(face, typeface, bold = false)
            drawMetricPlan(canvas, detPlan, l, r, detTop, alpha)
        }

        if (cfg.showUptime && uptimeTop + uptimeSz * 0.85f <= b + 2f) {
            applyFont(face, typeface, bold = false)
            textPaint.textSize = uptimeSz
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = withAlpha(cfg.uptimeColor, alpha)
            canvas.drawText(ellipsize("Up ${WidgetFormatters.formatUptime(snap.uptimeMs)}", w), l, uptimeTop + uptimeSz * 0.90f, textPaint)
        }
    }

    private fun drawLabeledMetricRow(
        canvas: Canvas,
        label: String,
        value: String,
        frac: Float,
        textColor: Int,
        showBar: Boolean,
        barColor: Int,
        trackColor: Int,
        face: PanelType.Face?,
        typeface: Typeface?,
        alpha: Float,
        textSz: Float,
        barH: Float,
        gapAfter: Float,
        l: Float,
        t: Float,
        r: Float,
    ): Float {
        val rowEnd = drawLeftRightRow(
            canvas = canvas,
            leftText = label,
            leftColor = textColor,
            leftBold = true,
            rightText = value,
            rightColor = textColor,
            rightBold = true,
            face = face,
            typeface = typeface,
            l = l,
            r = r,
            topY = t,
            desiredSize = textSz,
            minSize = 9.5f,
            alpha = alpha,
        )
        var nextY = t + rowEnd + 2f
        if (showBar) {
            rectTmp.set(l, nextY, r, nextY + barH)
            barPaint.color = withAlpha(trackColor, alpha)
            canvas.drawRoundRect(rectTmp, barH * 0.5f, barH * 0.5f, barPaint)
            rectTmp.set(l, nextY, l + (r - l) * frac.coerceIn(0.03f, 1f), nextY + barH)
            barPaint.color = withAlpha(barColor, alpha)
            canvas.drawRoundRect(rectTmp, barH * 0.5f, barH * 0.5f, barPaint)
            nextY += barH
        }
        return nextY + gapAfter
    }

    private fun drawTimerWidget(
        canvas: Canvas,
        cfg: TimerWidgetConfig,
        theme: PanelTheme,
        face: PanelType.Face?,
        typeface: Typeface?,
        is24h: Boolean,
        alpha: Float,
        scale: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        nowMs: Long,
        recordTouchBounds: Boolean,
    ) {
        val remMs = timerRuntime.remainingMs(nowMs, cfg)
        val prog = timerRuntime.progress(nowMs, cfg)
        val status = timerRuntime.statusLabel(nowMs, cfg)
        val w = r - l
        val h = b - t

        val hasHeader = cfg.showTitle || cfg.showStatus
        val headerSz = if (hasHeader) (15f * scale).coerceAtMost(h * 0.135f) else 0f
        val barProgress = cfg.showProgress && cfg.progressStyle == TimerWidgetConfig.PROGRESS_BAR
        val ringProgress = cfg.showProgress && cfg.progressStyle == TimerWidgetConfig.PROGRESS_RING
        val barH = if (barProgress) (7.5f * scale).coerceIn(5f, h * 0.08f) else 0f

        var curY = t
        if (hasHeader) {
            curY += drawLeftRightRow(
                canvas = canvas,
                leftText = if (cfg.showTitle) cfg.titleText.ifEmpty { "Focus" } else "",
                leftColor = cfg.titleColor,
                leftBold = true,
                rightText = if (cfg.showStatus) status else "",
                rightColor = cfg.statusColor,
                rightBold = true,
                face = face,
                typeface = typeface,
                l = l,
                r = r,
                topY = curY,
                desiredSize = headerSz,
                minSize = 9.5f,
                alpha = alpha,
            ) + 4f * scale
        }

        val timerExtras = buildList {
            if (cfg.showEndTime) add(timerRuntime.endTimeLabel(nowMs, System.currentTimeMillis(), cfg, is24h = is24h) to cfg.endTimeColor)
            if (cfg.showPercent) add("${(prog * 100f).roundToInt()}% done" to cfg.percentColor)
            if (cfg.showSessions) add("Sessions: ${timerRuntime.completedSessions}" to cfg.sessionsColor)
            if (cfg.showGoalBadge) add("${cfg.durationMinutes}m goal" to cfg.goalColor)
        }
        val showTimerExtras = timerExtras.isNotEmpty() && h >= 92f
        val extraSz = (13.5f * scale).coerceIn(10f, h * 0.11f)
        applyFont(face, typeface, bold = false)
        val extraPlan = if (showTimerExtras) {
            planMetricRows(timerExtras, w, (h * 0.30f).coerceAtLeast(16f), extraSz)
        } else {
            MetricPlan.EMPTY
        }
        val extrasTop = b - extraPlan.totalHeight
        val barTop = if (barProgress) (extrasTop - (if (extraPlan.totalHeight > 0f) 5f * scale else 0f) - barH) else extrasTop
        val midTop = curY
        val midBottom = (barTop - 4f * scale).coerceAtLeast(midTop + 16f)
        val midH = (midBottom - midTop).coerceAtLeast(16f)
        val midCy = (midTop + midBottom) * 0.5f

        val stackControlsBelow = cfg.showControls && w < 192f && midH >= 92f
        val rawRingSize = if (ringProgress) minOf(midH * (if (stackControlsBelow) 0.48f else 0.86f), w * 0.28f, 84f * scale).coerceAtLeast(24f) else 0f
        val rawBtnSize = if (cfg.showControls) (30f * scale).coerceIn(20f, minOf(w * 0.20f, midH * 0.56f)) else 0f
        val sideAllowance = w * 0.56f
        val rawSideSum = (if (rawRingSize > 0f) rawRingSize + 8f else 0f) + (if (!stackControlsBelow && rawBtnSize > 0f) rawBtnSize * 2f + 14f else 0f)
        val sideFactor = if (rawSideSum > sideAllowance && rawSideSum > 1f) sideAllowance / rawSideSum else 1f
        val ringSize = rawRingSize * sideFactor
        val btnSize = rawBtnSize * sideFactor
        val controlsReserve = if (!stackControlsBelow && btnSize > 0f) btnSize * 2f + 14f else 0f
        val ringReserve = if (ringSize > 0f) ringSize + 10f else 0f
        val rowCy = if (stackControlsBelow) midTop + (midH - btnSize - 10f) * 0.5f else midCy

        if (ringSize > 0f) {
            val radius = ringSize * 0.42f
            val rcx = l + ringSize * 0.48f
            // Unique quirk: precision 24-tick radial focus dial + glowing arc head dot + live pulse when running.
            val tickOuter = radius + (ringSize * 0.08f).coerceIn(2f, 6f)
            val tickInner = radius + (ringSize * 0.02f).coerceIn(0.8f, 2f)
            ringPaint.strokeWidth = (radius * 0.05f).coerceIn(1.1f, 2.2f)
            for (k in 0 until 24) {
                val ang = Math.toRadians(-90.0 + k * 15.0)
                val lit = (k / 24f) <= prog
                ringPaint.color = withAlpha(if (lit) cfg.progressColor else cfg.trackColor, alpha * if (lit) 0.72f else 0.42f)
                val cosA = Math.cos(ang).toFloat()
                val sinA = Math.sin(ang).toFloat()
                canvas.drawLine(rcx + cosA * tickInner, rowCy + sinA * tickInner, rcx + cosA * tickOuter, rowCy + sinA * tickOuter, ringPaint)
            }
            ringPaint.strokeWidth = (radius * 0.22f).coerceIn(3f, 9f)
            ringPaint.strokeCap = Paint.Cap.ROUND
            ringPaint.color = withAlpha(cfg.trackColor, alpha)
            canvas.drawCircle(rcx, rowCy, radius, ringPaint)
            val pulse = if (timerRuntime.running) 0.80f + 0.20f * kotlin.math.sin((nowMs % 1600L) / 1600.0 * Math.PI * 2.0).toFloat() else 1f
            ringPaint.color = withAlpha(cfg.progressColor, alpha * pulse)
            rectTmp.set(rcx - radius, rowCy - radius, rcx + radius, rowCy + radius)
            canvas.drawArc(rectTmp, -90f, prog * 360f, false, ringPaint)
            if (prog > 0.01f) {
                val headRad = Math.toRadians(-90.0 + prog * 360.0)
                val hx = rcx + (Math.cos(headRad) * radius).toFloat()
                val hy = rowCy + (Math.sin(headRad) * radius).toFloat()
                barPaint.color = withAlpha(0xFFFFFFFF.toInt(), alpha * 0.95f)
                canvas.drawCircle(hx, hy, ringPaint.strokeWidth * 0.36f, barPaint)
            }
        }

        if (cfg.showTime) {
            val timeStr = WidgetFormatters.formatClockCountdown(remMs)
            applyFont(face, typeface, bold = true)
            val availW = (w - ringReserve - controlsReserve - 6f).coerceAtLeast(28f)
            val timeSz = fitTextSize(timeStr, availW, minOf(40f * scale, midH * (if (stackControlsBelow) 0.48f else 0.76f)), minSize = 12f)
            textPaint.textSize = timeSz
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = withAlpha(cfg.timeColor, alpha)
            val fm = textPaint.fontMetrics
            canvas.drawText(ellipsize(timeStr, availW), l + ringReserve, rowCy - (fm.ascent + fm.descent) * 0.5f, textPaint)
        }

        if (cfg.showControls && btnSize >= 12f) {
            val btnGap = 10f
            val btnTop: Float
            val playL: Float
            val resetL: Float
            if (stackControlsBelow) {
                val totalBtnW = btnSize * 2f + btnGap
                playL = l + (w - totalBtnW) * 0.5f
                resetL = playL + btnSize + btnGap
                btnTop = midBottom - btnSize - 2f
            } else {
                resetL = r - btnSize
                playL = resetL - btnSize - btnGap
                btnTop = rowCy - btnSize * 0.5f
            }
            if (recordTouchBounds) {
                val padHit = 5f
                timerResetBounds.set(resetL - padHit, btnTop - 6f, resetL + btnSize + padHit, btnTop + btnSize + 6f)
                timerToggleBounds.set(playL - padHit, btnTop - 6f, playL + btnSize + padHit, btnTop + btnSize + 6f)
            }

            // Circular tactile pill backgrounds so Play/Pause & Reset look unmistakably interactive.
            barPaint.color = withAlpha(if (timerRuntime.running) cfg.progressColor else cfg.controlsColor, alpha * 0.22f)
            canvas.drawCircle(playL + btnSize * 0.5f, btnTop + btnSize * 0.5f, btnSize * 0.5f, barPaint)
            barPaint.color = withAlpha(cfg.controlsColor, alpha * 0.16f)
            canvas.drawCircle(resetL + btnSize * 0.5f, btnTop + btnSize * 0.5f, btnSize * 0.5f, barPaint)

            val controlInk = withAlpha(cfg.controlsColor, alpha)
            val icon = if (timerRuntime.running) PanelIcons.PAUSE else PanelIcons.PLAY
            Glyphs.draw(canvas, icon, theme, playL + btnSize * 0.22f, btnTop + btnSize * 0.22f, btnSize * 0.56f, controlInk, iconPaint, false)

            // Crisp Reset circular arrow with arrowhead
            val strokeW = (btnSize * 0.10f).coerceIn(2f, 4f)
            ringPaint.strokeWidth = strokeW
            ringPaint.color = controlInk
            val rcx = resetL + btnSize * 0.5f
            val rcy = btnTop + btnSize * 0.5f
            val rr = btnSize * 0.26f
            rectTmp.set(rcx - rr, rcy - rr, rcx + rr, rcy + rr)
            canvas.drawArc(rectTmp, -40f, 290f, false, ringPaint)
            val tipAngle = Math.toRadians(-40.0)
            val tx = rcx + (Math.cos(tipAngle) * rr).toFloat()
            val ty = rcy + (Math.sin(tipAngle) * rr).toFloat()
            val head = rr * 0.44f
            canvas.drawLine(tx, ty, tx - head * 0.95f, ty - head * 0.15f, ringPaint)
            canvas.drawLine(tx, ty, tx + head * 0.10f, ty - head * 0.95f, ringPaint)
        } else if (cfg.tapToToggle && recordTouchBounds) {
            timerToggleBounds.set(l, t, r, b)
        }

        if (barProgress && barTop >= curY + 12f) {
            rectTmp.set(l, barTop, r, barTop + barH)
            barPaint.color = withAlpha(cfg.trackColor, alpha)
            canvas.drawRoundRect(rectTmp, barH * 0.5f, barH * 0.5f, barPaint)
            rectTmp.set(l, barTop, l + w * prog.coerceIn(0.02f, 1f), barTop + barH)
            barPaint.color = withAlpha(cfg.progressColor, alpha)
            canvas.drawRoundRect(rectTmp, barH * 0.5f, barH * 0.5f, barPaint)
        }
        if (extraPlan.totalHeight > 0f) {
            applyFont(face, typeface, bold = false)
            drawMetricPlan(canvas, extraPlan, l, r, extrasTop, alpha)
        }
    }

    private fun drawNoteWidget(
        canvas: Canvas,
        cfg: NoteWidgetConfig,
        theme: PanelTheme,
        face: PanelType.Face?,
        typeface: Typeface?,
        alpha: Float,
        scale: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        nowMs: Long,
        recordTouchBounds: Boolean,
    ) {
        val h = b - t
        var textL = l
        if (cfg.showAccentStrip) {
            val stripW = (4f * scale).coerceIn(3f, 8f)
            rectTmp.set(l, t + 2f, l + stripW, b - 2f)
            barPaint.color = withAlpha(cfg.accentColor, alpha)
            canvas.drawRoundRect(rectTmp, stripW * 0.5f, stripW * 0.5f, barPaint)
            textL += stripW + (8f * scale).coerceIn(7f, 16f)
        }

        val today = todayCached(nowMs)
        val centered = cfg.alignment == "CENTER"
        val countdown = if (cfg.showCountdown) WidgetFormatters.formatTargetCountdown(cfg.targetDateIso, today) else null
        val availW = (r - textL).coerceAtLeast(32f)
        val centerX = (textL + r) * 0.5f

        val noteFooter = buildList {
            if (cfg.showDateBadge) {
                val label = String.format(
                    Locale.US,
                    "%s, %s %d",
                    today.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() },
                    today.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() },
                    today.dayOfMonth,
                )
                add(label to cfg.dateBadgeColor)
            }
            if (cfg.showExtraLine && cfg.extraText.isNotBlank()) {
                add(cfg.extraText to cfg.extraColor)
            }
            if (cfg.showTapCounter) {
                val lbl = cfg.counterLabel.ifEmpty { "Count" }
                add("$lbl: $noteTapCount" to cfg.counterColor)
            }
        }
        if (cfg.showTapCounter && recordTouchBounds) {
            noteCounterBounds.set(l, t, r, b)
        }
        val fSz = (13.5f * scale).coerceIn(10f, h * 0.12f)
        applyFont(face, typeface, bold = false)
        val footerPlan = if (noteFooter.isNotEmpty() && h >= 92f) {
            planMetricRows(noteFooter, availW, (h * 0.34f).coerceAtLeast(16f), fSz)
        } else {
            MetricPlan.EMPTY
        }
        val footerTop = b - footerPlan.totalHeight
        val bodyBottom = if (footerPlan.totalHeight > 0f) footerTop - 5f * scale else b

        val glyphSize = if (cfg.showGlyph && cfg.glyph != NoteWidgetConfig.GLYPH_NONE) {
            (24f * scale).coerceIn(16f, minOf(h * 0.25f, availW * 0.22f))
        } else 0f

        var curY = t
        val topBadgeSz = (14f * scale).coerceIn(10.5f, h * 0.135f)
        val hasTopUtility = glyphSize > 0f || countdown != null

        var countdownW = 0f
        if (centered && hasTopUtility) {
            val drawnCd = if (countdown != null) {
                applyFont(face, typeface, bold = true)
                textPaint.textSize = topBadgeSz
                ellipsize(countdown, availW * 0.55f)
            } else ""
            val cdW = if (drawnCd.isNotEmpty()) textPaint.measureText(drawnCd) else 0f
            val gapU = if (glyphSize > 0f && cdW > 0f) 8f * scale else 0f
            val totalU = glyphSize + gapU + cdW
            val startU = centerX - totalU * 0.5f
            val rowH = maxOf(glyphSize, topBadgeSz)
            if (glyphSize > 0f) {
                drawNoteGlyph(canvas, cfg.glyph, theme, startU, curY + (rowH - glyphSize) * 0.5f, glyphSize, withAlpha(cfg.glyphColor, alpha))
            }
            if (drawnCd.isNotEmpty()) {
                applyFont(face, typeface, bold = true)
                textPaint.textSize = topBadgeSz
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = withAlpha(cfg.countdownColor, alpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(drawnCd, startU + glyphSize + gapU, curY + rowH * 0.5f - (fm.ascent + fm.descent) * 0.5f, textPaint)
            }
        } else {
            if (glyphSize > 0f) {
                drawNoteGlyph(canvas, cfg.glyph, theme, textL, curY + 2f, glyphSize, withAlpha(cfg.glyphColor, alpha))
            }
            if (countdown != null) {
                applyFont(face, typeface, bold = true)
                val pillTextSz = (topBadgeSz * 0.86f).coerceAtLeast(9.5f)
                textPaint.textSize = pillTextSz
                val drawnCd = ellipsize(countdown, availW * 0.46f)
                val pillPadX = (pillTextSz * 0.65f).coerceIn(6f, 12f)
                val pillH = (pillTextSz * 1.48f).coerceAtLeast(16f)
                val pillW = textPaint.measureText(drawnCd) + pillPadX * 2f
                // Unique quirk: tinted countdown pill badge.
                rectTmp.set(r - pillW, curY, r, curY + pillH)
                barPaint.color = withAlpha(cfg.countdownColor, alpha * 0.20f)
                canvas.drawRoundRect(rectTmp, pillH * 0.5f, pillH * 0.5f, barPaint)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = withAlpha(cfg.countdownColor, alpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(drawnCd, r - pillW * 0.5f, curY + pillH * 0.5f - (fm.ascent + fm.descent) * 0.5f, textPaint)
                countdownW = pillW + 8f * scale
            }
        }

        val headSzDesired = (20f * scale).coerceAtMost(h * 0.22f)
        val subSzDesired = (14.5f * scale).coerceIn(11f, h * 0.15f)
        val separateTopRow = hasTopUtility && (h >= 170f || centered)
        val headIndent = if (glyphSize > 0f && !separateTopRow) glyphSize + 8f * scale else 0f
        if (separateTopRow) {
            curY += maxOf(glyphSize, topBadgeSz) + 8f * scale
        }

        if (cfg.showHeadline && cfg.headline.isNotBlank() && curY + 12f <= bodyBottom) {
            applyFont(face, typeface, bold = true)
            val cdReserve = if (!separateTopRow) countdownW else 0f
            val headW = (r - (textL + headIndent) - cdReserve).coerceAtLeast(24f)
            val fittedHead = fitTextSize(cfg.headline, headW, headSzDesired.coerceAtMost(bodyBottom - curY), minSize = 12f)
            textPaint.textSize = fittedHead
            textPaint.color = withAlpha(cfg.headlineColor, alpha)
            val headX = if (centered) centerX else textL + headIndent
            textPaint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
            canvas.drawText(ellipsize(cfg.headline, headW), headX, curY + fittedHead * 0.90f, textPaint)
            val rowEnd = if (!separateTopRow) maxOf(curY + maxOf(glyphSize, fittedHead * 1.18f), curY + topBadgeSz * 1.18f) else curY + fittedHead * 1.22f
            curY = rowEnd + ((bodyBottom - rowEnd - subSzDesired * 1.15f).coerceAtLeast(4f) * 0.25f)
        } else if (!separateTopRow && hasTopUtility) {
            curY += maxOf(glyphSize, topBadgeSz) + 6f * scale
        }

        val hasHeadlineText = cfg.showHeadline && cfg.headline.isNotBlank()
        val hasSubtextText = cfg.showSubtext && cfg.subtext.isNotBlank()
        val effectiveSubtext = if (!hasHeadlineText && !hasSubtextText && !hasTopUtility && noteFooter.isEmpty()) {
            "Add a note in Widgets"
        } else {
            cfg.subtext
        }
        val showBodyText = (hasSubtextText || (!hasHeadlineText && effectiveSubtext.isNotBlank())) && curY + subSzDesired * 0.95f <= bodyBottom + 1f
        if (showBodyText) {
            applyFont(face, typeface, bold = false)
            textPaint.textSize = subSzDesired
            textPaint.color = withAlpha(cfg.subtextColor, alpha * if (hasSubtextText) 1f else 0.65f)
            textPaint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
            val sx = if (centered) centerX else textL
            val lineStep = subSzDesired * 1.24f
            val maxLines = ((bodyBottom - curY) / lineStep).toInt().coerceIn(1, 4)
            var rem = effectiveSubtext.trim()
            var lineIdx = 0
            while (rem.isNotEmpty() && lineIdx < maxLines) {
                val yBase = curY + subSzDesired * 0.90f + lineIdx * lineStep
                if (lineIdx == maxLines - 1 || textPaint.measureText(rem) <= availW) {
                    canvas.drawText(ellipsize(rem, availW), sx, yBase, textPaint)
                    break
                }
                val breakIdx = textPaint.breakText(rem, true, availW, null).coerceAtLeast(1)
                val splitAt = rem.lastIndexOf(' ', breakIdx).takeIf { it > 0 } ?: breakIdx
                canvas.drawText(rem.substring(0, splitAt).trimEnd(), sx, yBase, textPaint)
                rem = rem.substring(splitAt).trimStart()
                lineIdx++
            }
        }

        if (footerPlan.totalHeight > 0f) {
            applyFont(face, typeface, bold = false)
            drawMetricPlan(canvas, footerPlan, textL, r, footerTop, alpha, centered = centered)
        }
    }

    private fun drawWeatherIcon(
        canvas: Canvas,
        cfg: WeatherWidgetConfig,
        sample: WeatherReading,
        theme: PanelTheme,
        x: Float,
        y: Float,
        size: Float,
        alpha: Float,
    ) {
        if (cfg.iconStyle == WeatherWidgetConfig.ICON_XIAOMI) {
            val d = xiaomiWeatherDrawable(sample)
            if (d != null) {
                d.setBounds(x.roundToInt(), y.roundToInt(), (x + size).roundToInt(), (y + size).roundToInt())
                d.alpha = (alpha * 255f).roundToInt().coerceIn(0, 255)
                d.draw(canvas)
                return
            }
        }
        val icon = WeatherLine.icon(sample.condition.iconName)
        Glyphs.draw(canvas, icon, theme, x, y, size, withAlpha(cfg.iconColor, alpha), iconPaint, false)
    }

    private fun fitTextSize(
        sample: String,
        maxWidth: Float,
        desiredSize: Float,
        minSize: Float = 10f,
    ): Float {
        var size = desiredSize.coerceAtLeast(minSize)
        if (maxWidth <= 1f || sample.isEmpty()) return size
        textPaint.textSize = size
        val measured = textPaint.measureText(sample)
        if (measured > maxWidth) {
            size = (size * (maxWidth / measured)).coerceAtLeast(minSize)
        }
        return size
    }

    private fun drawNoteGlyph(
        canvas: Canvas,
        glyph: String,
        theme: PanelTheme,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
    ) {
        when (glyph) {
            NoteWidgetConfig.GLYPH_BOLT -> {
                Glyphs.draw(canvas, PanelIcons.CHARGING, theme, x, y, size, color, iconPaint, false)
                return
            }
            NoteWidgetConfig.GLYPH_CALENDAR -> {
                Glyphs.draw(canvas, PanelIcons.CALENDAR, theme, x, y, size, color, iconPaint, false)
                return
            }
        }
        glyphPath.rewind()
        val cx = x + size * 0.5f
        val cy = y + size * 0.5f
        val r = size * 0.44f
        when (glyph) {
            NoteWidgetConfig.GLYPH_HEART -> {
                glyphPath.moveTo(cx, cy + r * 0.78f)
                glyphPath.cubicTo(cx - r * 1.2f, cy + r * 0.05f, cx - r * 0.95f, cy - r * 0.95f, cx, cy - r * 0.30f)
                glyphPath.cubicTo(cx + r * 0.95f, cy - r * 0.95f, cx + r * 1.2f, cy + r * 0.05f, cx, cy + r * 0.78f)
            }
            NoteWidgetConfig.GLYPH_CHECK -> {
                glyphPath.moveTo(cx - r * 0.7f, cy + r * 0.05f)
                glyphPath.lineTo(cx - r * 0.15f, cy + r * 0.6f)
                glyphPath.lineTo(cx + r * 0.75f, cy - r * 0.55f)
                ringPaint.strokeWidth = size * 0.14f
                ringPaint.color = color
                canvas.drawPath(glyphPath, ringPaint)
                return
            }
            NoteWidgetConfig.GLYPH_PIN -> {
                cardFillPaint.color = color
                canvas.drawCircle(cx, cy - r * 0.25f, r * 0.48f, cardFillPaint)
                ringPaint.strokeWidth = size * 0.13f
                ringPaint.color = color
                canvas.drawLine(cx, cy + r * 0.15f, cx, cy + r * 0.85f, ringPaint)
                return
            }
            else -> { // STAR
                for (i in 0 until 10) {
                    val angle = Math.toRadians((-90 + i * 36).toDouble())
                    val rad = if (i % 2 == 0) r else r * 0.44f
                    val px = cx + (Math.cos(angle) * rad).toFloat()
                    val py = cy + (Math.sin(angle) * rad).toFloat()
                    if (i == 0) glyphPath.moveTo(px, py) else glyphPath.lineTo(px, py)
                }
                glyphPath.close()
            }
        }
        cardFillPaint.color = color
        canvas.drawPath(glyphPath, cardFillPaint)
    }

    private fun ellipsize(text: String, maxWidth: Float): String {
        if (textPaint.measureText(text) <= maxWidth) return text
        val ellipW = textPaint.measureText("…")
        val target = (maxWidth - ellipW).coerceAtLeast(0f)
        var end = text.length
        while (end > 1 && textPaint.measureText(text, 0, end) > target) end--
        return text.substring(0, end).trimEnd() + "…"
    }

    private fun withAlpha(color: Int, factor: Float): Int {
        val baseA = Color.alpha(color) / 255f
        return applyAlpha(color, baseA * factor)
    }

    private fun applyAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (a shl 24)
    }
}
