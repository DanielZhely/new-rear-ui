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

enum class WidgetId { CHARGING, WEATHER, SYSTEM, TIMER, NOTE }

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
    }

    fun frameFor(id: WidgetId, widgets: WidgetsConfig): WidgetFrame = when (id) {
        WidgetId.CHARGING -> widgets.charging.frame
        WidgetId.WEATHER -> widgets.weather.frame
        WidgetId.SYSTEM -> widgets.system.frame
        WidgetId.TIMER -> widgets.timer.frame
        WidgetId.NOTE -> widgets.note.frame
    }

    fun resolveSlots(
        widgets: WidgetsConfig,
        chargingPlugged: Boolean,
        analogClock: Boolean,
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
            slotBounds(id, slot, scale)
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
        val minX = 314f
        val maxX = 886f
        val minY = 22f
        val maxY = if (hasMultiple) 522f else 550f
        val scale = frame.scale.coerceIn(0.75f, 1.35f)
        val factor = (0.88f + (scale - 0.75f) * 0.20f).coerceIn(0.88f, 1.0f)
        val w = (maxX - minX) * factor
        val h = (maxY - minY) * factor
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        return WidgetBox(id, WidgetSlot.AUTO, cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
    }

    /** Arrange enabled widgets cleanly across the entire rear display right of the cameras. */
    fun resolveFullscreenSlots(
        widgets: WidgetsConfig,
        chargingPlugged: Boolean,
    ): List<WidgetBox> {
        val visible = WidgetId.entries.filter { isWidgetVisible(it, widgets, chargingPlugged) }
        if (visible.isEmpty()) return emptyList()

        val minX = 314f
        val maxX = 886f
        val minY = 22f
        val maxY = 550f
        val gap = 14f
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
            else -> listOf(
                floatArrayOf(minX, minY, minX + thirdW, minY + halfH),
                floatArrayOf(minX + thirdW + gap, minY, minX + thirdW * 2f + gap, minY + halfH),
                floatArrayOf(minX + thirdW * 2f + gap * 2f, minY, maxX, minY + halfH),
                floatArrayOf(minX, minY + halfH + gap, minX + halfW, maxY),
                floatArrayOf(minX + halfW + gap, minY + halfH + gap, maxX, maxY),
            )
        }

        return visible.mapIndexed { idx, id ->
            val r = rects[idx]
            val scale = frameFor(id, widgets).scale.coerceIn(0.75f, 1.35f)
            val baseW = r[2] - r[0]
            val baseH = r[3] - r[1]
            val factor = (0.85f + (scale - 0.75f) * 0.25f).coerceIn(0.85f, 1.0f)
            val w = baseW * factor
            val h = baseH * factor
            val cx = (r[0] + r[2]) * 0.5f
            val cy = (r[1] + r[3]) * 0.5f
            WidgetBox(id, WidgetSlot.AUTO, cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
        }
    }

    /** Compute scaled slot rectangle clamped cleanly inside rear display bounds right of cameras. */
    fun slotBounds(id: WidgetId, slot: WidgetSlot, scale: Float): WidgetBox {
        val (baseL, baseT, baseR, baseB) = when (slot) {
            WidgetSlot.TOP_LEFT -> floatArrayOf(310f, 16f, 594f, 164f)
            WidgetSlot.TOP_CENTER -> floatArrayOf(406f, 16f, 794f, 152f)
            WidgetSlot.TOP_RIGHT -> floatArrayOf(606f, 16f, 890f, 164f)
            WidgetSlot.BOTTOM_LEFT -> floatArrayOf(310f, 412f, 594f, 554f)
            WidgetSlot.BOTTOM_CENTER -> floatArrayOf(406f, 420f, 794f, 554f)
            WidgetSlot.BOTTOM_RIGHT -> floatArrayOf(606f, 412f, 890f, 554f)
            WidgetSlot.LEFT_RAIL -> floatArrayOf(306f, 178f, 456f, 396f)
            WidgetSlot.RIGHT_RAIL -> floatArrayOf(744f, 178f, 892f, 396f)
            WidgetSlot.AUTO -> floatArrayOf(310f, 16f, 594f, 164f)
        }
        val baseW = baseR - baseL
        val baseH = baseB - baseT
        val scaledW = (baseW * scale).coerceAtMost(SAFE_RIGHT - SAFE_LEFT)
        val scaledH = (baseH * scale).coerceAtMost(SAFE_BOTTOM - SAFE_TOP)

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
        minutes >= 60 -> "~${minutes / 60}h ${minutes % 60}m"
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
        val rem = remainingMs(nowMs, config)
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

    private val rectTmp = RectF()
    private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
    }
    private val bgSkyPaint = Paint()
    private val bgEffectPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastSkyTop = 0
    private var lastSkyBottom = 0
    private var lastSkyY = Float.NaN
    private var lastSkyH = Float.NaN
    private var lastSkyShader: LinearGradient? = null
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
        val ma = (if (absCur > 25_000L) absCur / 1000L else absCur).toInt()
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
     * Animated HyperOS sky backdrop matching current weather conditions & day/night phase.
     * Fades seamlessly toward pure OLED black as [fadeToBlack] approaches 1 (AOD / wake blackout).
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
        val cond = reading?.condition ?: run {
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            if (hour in 6..19) Condition.CLEAR_DAY else Condition.CLEAR_NIGHT
        }
        val isDay = reading?.isDay ?: (cond != Condition.CLEAR_NIGHT)
        val (baseTop, baseBottom) = when (cond) {
            Condition.CLEAR_DAY -> 0xFF1560D4.toInt() to 0xFF53AEFF.toInt()
            Condition.CLEAR_NIGHT -> 0xFF060B1D.toInt() to 0xFF162854.toInt()
            Condition.PARTLY -> if (isDay) 0xFF2860A8.toInt() to 0xFF72A3D6.toInt() else 0xFF121E3A.toInt() to 0xFF29416B.toInt()
            Condition.OVERCAST -> if (isDay) 0xFF3E4F66.toInt() to 0xFF728397.toInt() else 0xFF1E2634.toInt() to 0xFF384457.toInt()
            Condition.FOG -> if (isDay) 0xFF3E5562.toInt() to 0xFF8196A1.toInt() else 0xFF1D2830.toInt() to 0xFF3B4B55.toInt()
            Condition.DRIZZLE, Condition.RAIN, Condition.SHOWERS -> 0xFF152642.toInt() to 0xFF304B70.toInt()
            Condition.SNOW -> if (isDay) 0xFF2B4B6E.toInt() to 0xFF7397BC.toInt() else 0xFF17273E.toInt() to 0xFF344E6E.toInt()
            Condition.THUNDER -> 0xFF0E1325.toInt() to 0xFF262D4D.toInt()
        }

        val skyFade = (1f - fadeToBlack).coerceIn(0f, 1f)
        val topCol = scaleRgb(baseTop, skyFade)
        val botCol = scaleRgb(baseBottom, skyFade)

        if (lastSkyShader == null || topCol != lastSkyTop || botCol != lastSkyBottom ||
            abs(top - lastSkyY) > 0.5f || abs(height - lastSkyH) > 0.5f
        ) {
            lastSkyTop = topCol
            lastSkyBottom = botCol
            lastSkyY = top
            lastSkyH = height
            lastSkyShader = LinearGradient(left, top, left, top + height, topCol, botCol, Shader.TileMode.CLAMP)
        }
        bgSkyPaint.shader = lastSkyShader
        canvas.drawRect(left, top, left + width, top + height, bgSkyPaint)

        if (skyFade <= 0.02f) return
        val tSec = (nowMs % 600_000L) / 1000f
        canvas.save()
        canvas.clipRect(left, top, left + width, top + height)

        when (cond) {
            Condition.CLEAR_DAY -> {
                val sunCx = left + width * 0.84f
                val sunCy = top + height * 0.20f
                val pulse = 1f + 0.06f * kotlin.math.sin(tSec * 1.1f)
                val radius = height * 0.58f * pulse
                bgGlowPaint.shader = RadialGradient(
                    sunCx, sunCy, radius,
                    intArrayOf(
                        applyAlpha(0xFFFFF1A8.toInt(), 0.42f * skyFade),
                        applyAlpha(0xFFFFCA5C.toInt(), 0.16f * skyFade),
                        0,
                    ),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(sunCx, sunCy, radius, bgGlowPaint)
                bgGlowPaint.shader = null
            }
            Condition.CLEAR_NIGHT -> {
                bgEffectPaint.style = Paint.Style.FILL
                for (i in 0 until 20) {
                    val sx = left + width * (0.34f + ((i * 37) % 64) / 100f)
                    val sy = top + height * (0.07f + ((i * 53) % 82) / 100f)
                    val twinkle = 0.25f + 0.70f * (0.5f + 0.5f * kotlin.math.sin(tSec * (1.2f + (i % 5) * 0.35f) + i))
                    bgEffectPaint.color = applyAlpha(0xFFEAF2FF.toInt(), twinkle * skyFade)
                    canvas.drawCircle(sx, sy, if (i % 4 == 0) 2.6f else 1.7f, bgEffectPaint)
                }
            }
            Condition.PARTLY, Condition.OVERCAST -> {
                bgEffectPaint.style = Paint.Style.FILL
                val count = if (cond == Condition.OVERCAST) 7 else 5
                val cloudAlpha = if (cond == Condition.OVERCAST) 0.16f else 0.14f
                for (i in 0 until count) {
                    val span = width + 260f
                    val speed = 8f + (i % 3) * 4f
                    val px = left + ((i * 190f + tSec * speed) % span) - 130f
                    val py = top + height * (0.14f + (i % 4) * 0.18f)
                    val rw = 140f + (i % 3) * 55f
                    val rh = 58f + (i % 2) * 26f
                    bgEffectPaint.color = applyAlpha(0xFFFFFFFF.toInt(), cloudAlpha * skyFade)
                    rectTmp.set(px, py, px + rw, py + rh)
                    canvas.drawRoundRect(rectTmp, rh * 0.5f, rh * 0.5f, bgEffectPaint)
                }
            }
            Condition.FOG -> {
                bgEffectPaint.style = Paint.Style.FILL
                for (i in 0 until 5) {
                    val drift = 36f * kotlin.math.sin(tSec * 0.35f + i * 1.4f)
                    val fy = top + height * (0.22f + i * 0.16f)
                    val fh = height * 0.15f
                    bgEffectPaint.color = applyAlpha(0xFFEAF3F7.toInt(), (0.09f + (i % 2) * 0.04f) * skyFade)
                    rectTmp.set(left + width * 0.24f + drift, fy, left + width * 1.05f + drift, fy + fh)
                    canvas.drawRoundRect(rectTmp, fh * 0.5f, fh * 0.5f, bgEffectPaint)
                }
            }
            Condition.DRIZZLE, Condition.RAIN, Condition.SHOWERS, Condition.THUNDER -> {
                if (cond == Condition.THUNDER) {
                    val cycle = tSec % 4.6f
                    val flash = when {
                        cycle in 0.12f..0.22f -> 0.42f
                        cycle in 0.28f..0.38f -> 0.25f
                        else -> 0f
                    }
                    if (flash > 0f) {
                        bgEffectPaint.style = Paint.Style.FILL
                        bgEffectPaint.color = applyAlpha(0xFFD6E4FF.toInt(), flash * skyFade)
                        canvas.drawRect(left, top, left + width, top + height, bgEffectPaint)
                    }
                }
                val drops = if (cond == Condition.DRIZZLE) 18 else 30
                val dropSpeed = if (cond == Condition.DRIZZLE) 340f else 540f
                val dropLen = if (cond == Condition.DRIZZLE) 22f else 34f
                bgEffectPaint.style = Paint.Style.STROKE
                bgEffectPaint.strokeCap = Paint.Cap.ROUND
                bgEffectPaint.strokeWidth = 2.0f
                for (i in 0 until drops) {
                    val xSeed = ((i * 73) % 68) / 100f + 0.30f
                    val x = left + width * xSeed
                    val yOff = ((i * 97f + tSec * (dropSpeed + (i % 4) * 45f)) % (height + dropLen * 2f)) - dropLen
                    val y = top + yOff
                    bgEffectPaint.color = applyAlpha(0xFFDCEBFF.toInt(), (0.16f + (i % 3) * 0.08f) * skyFade)
                    canvas.drawLine(x, y, x - dropLen * 0.22f, y + dropLen, bgEffectPaint)
                }
            }
            Condition.SNOW -> {
                bgEffectPaint.style = Paint.Style.FILL
                for (i in 0 until 24) {
                    val xBase = left + width * (0.31f + ((i * 41) % 67) / 100f)
                    val sway = 14f * kotlin.math.sin(tSec * 1.4f + i)
                    val yOff = ((i * 83f + tSec * (55f + (i % 3) * 18f)) % (height + 24f)) - 12f
                    val rad = 2.4f + (i % 3) * 1.3f
                    bgEffectPaint.color = applyAlpha(0xFFFFFFFF.toInt(), (0.34f + (i % 3) * 0.16f) * skyFade)
                    canvas.drawCircle(xBase + sway, top + yOff, rad, bgEffectPaint)
                }
            }
        }

        canvas.restore()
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
    ) {
        val baseBg = config.widgets.fullscreenBgColor
        cardFillPaint.color = scaleRgb(baseBg, 1f - fadeToBlack.coerceIn(0f, 1f))
        canvas.drawRect(0f, topOffset, panelW, topOffset + panelH, cardFillPaint)

        if (!config.widgets.fullscreenWeatherBg || fadeToBlack >= 0.996f) return
        val charge = chargingSnapshot(nowMs)
        val visible = WidgetLayout.visibleIds(config.widgets, charge.plugged)
        if (!visible.contains(WidgetId.WEATHER)) return

        if (config.widgets.fullscreenCarousel) {
            val weatherIdx = visible.indexOf(WidgetId.WEATHER)
            val delta = weatherIdx - carouselFloat
            if (abs(delta) > 1.15f) return
            val slideLeft = delta * panelW
            val clipL = maxOf(0f, slideLeft)
            val clipR = minOf(panelW, slideLeft + panelW)
            if (clipR <= clipL + 1f) return
            canvas.save()
            canvas.clipRect(clipL, topOffset, clipR, topOffset + panelH)
            drawWeatherBackdrop(
                canvas = canvas,
                left = 0f,
                top = topOffset,
                width = panelW,
                height = panelH,
                reading = reading,
                fadeToBlack = fadeToBlack,
                nowMs = nowMs,
            )
            canvas.restore()
        } else {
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
            drawCarouselWidgets(canvas, config, charge, typeface, weather, pageAlpha, aodBlend, nowMs, carouselFloat, drawGlassBackground)
            return
        }

        val boxes = if (fullscreen) {
            WidgetLayout.resolveFullscreenSlots(config.widgets, charge.plugged)
        } else {
            WidgetLayout.resolveSlots(config.widgets, charge.plugged, config.analogClock)
        }
        if (boxes.isEmpty()) {
            if (fullscreen) drawEmptyFullscreenHint(canvas, typeface, pageAlpha, aodBlend)
            return
        }

        val sys by lazy(LazyThreadSafetyMode.NONE) { systemSnapshot(nowMs) }
        val fahrenheit = config.temperatureUnit == TemperatureUnit.FAHRENHEIT

        for (box in boxes) {
            drawSingleBox(canvas, box, config, charge, sys, typeface, weather, pageAlpha, aodBlend, nowMs, fullscreen, fahrenheit, drawGlassBackground)
        }
    }

    private fun drawCarouselWidgets(
        canvas: Canvas,
        config: PanelConfig,
        charge: ChargingSnapshot,
        typeface: Typeface?,
        weather: WeatherReading?,
        pageAlpha: Float,
        aodBlend: Float,
        nowMs: Long,
        carouselFloat: Float,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
    ) {
        val visible = WidgetLayout.visibleIds(config.widgets, charge.plugged)
        if (visible.isEmpty()) {
            drawEmptyFullscreenHint(canvas, typeface, pageAlpha, aodBlend)
            return
        }
        val sys by lazy(LazyThreadSafetyMode.NONE) { systemSnapshot(nowMs) }
        val fahrenheit = config.temperatureUnit == TemperatureUnit.FAHRENHEIT
        val hasMultiple = visible.size > 1
        val slideSpan = 600f

        canvas.save()
        canvas.clipRect(WidgetLayout.SAFE_LEFT, 0f, WidgetLayout.SAFE_RIGHT, Panel.HEIGHT.toFloat())
        visible.forEachIndexed { idx, id ->
            val delta = idx - carouselFloat
            if (abs(delta) > 1.15f) return@forEachIndexed
            val frame = WidgetLayout.frameFor(id, config.widgets)
            val heroBox = WidgetLayout.carouselHeroBox(id, frame, hasMultiple)
            canvas.save()
            canvas.translate(delta * slideSpan, 0f)
            drawSingleBox(canvas, heroBox, config, charge, sys, typeface, weather, pageAlpha, aodBlend, nowMs, true, fahrenheit, drawGlassBackground)
            canvas.restore()
        }
        canvas.restore()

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
        typeface: Typeface?,
        pageAlpha: Float,
        aodBlend: Float,
    ) {
        val emptyAlpha = (pageAlpha * (1f - 0.30f * aodBlend)).coerceIn(0f, 1f)
        textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
        textPaint.textSize = 34f
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = withAlpha(0xCCFFFFFF.toInt(), emptyAlpha)
        val cx = (WidgetLayout.SAFE_LEFT + WidgetLayout.SAFE_RIGHT) * 0.5f
        canvas.drawText("No widgets enabled", cx, Panel.HEIGHT * 0.46f, textPaint)
        textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
        textPaint.textSize = 18f
        textPaint.color = withAlpha(0x88FFFFFF.toInt(), emptyAlpha)
        canvas.drawText("Turn on any widget in the Widgets tab", cx, Panel.HEIGHT * 0.46f + 36f, textPaint)
    }

    private fun drawSingleBox(
        canvas: Canvas,
        box: WidgetBox,
        config: PanelConfig,
        charge: ChargingSnapshot,
        sys: SystemSnapshot,
        typeface: Typeface?,
        weather: WeatherReading?,
        pageAlpha: Float,
        aodBlend: Float,
        nowMs: Long,
        fullscreen: Boolean,
        fahrenheit: Boolean,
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

        drawCardFrame(canvas, box, frame, alpha, config.widgets.showBoxes, drawGlassBackground)

        val pad = frame.padding.coerceIn(6f, 24f) * frame.scale
        val innerL = box.left + pad
        val innerT = box.top + pad
        val innerR = box.right - pad
        val innerB = box.bottom - pad
        if (innerR <= innerL + 10f || innerB <= innerT + 10f) return

        val innerW = innerR - innerL
        val innerH = innerB - innerT
        val sx = (innerW / 248f).coerceIn(0.62f, 2.15f)
        val sy = (innerH / 120f).coerceIn(0.62f, 2.65f)
        val contentScale = (sx * 0.55f + sy * 0.45f) * frame.scale

        canvas.save()
        canvas.clipRect(box.left, box.top, box.right, box.bottom)
        when (box.id) {
            WidgetId.CHARGING -> drawChargingWidget(
                canvas, config.widgets.charging, charge, typeface, fahrenheit,
                alpha, contentScale, innerL, innerT, innerR, innerB,
            )
            WidgetId.WEATHER -> drawWeatherWidget(
                canvas, config.widgets.weather, weather, config.theme, typeface, fahrenheit,
                alpha, contentScale, innerL, innerT, innerR, innerB,
            )
            WidgetId.SYSTEM -> drawSystemWidget(
                canvas, config.widgets.system, sys, charge.healthLabel, typeface,
                alpha, contentScale, innerL, innerT, innerR, innerB,
            )
            WidgetId.TIMER -> drawTimerWidget(
                canvas, config.widgets.timer, config.theme, typeface,
                alpha, contentScale, innerL, innerT, innerR, innerB, nowMs,
            )
            WidgetId.NOTE -> drawNoteWidget(
                canvas, config.widgets.note, config.theme, typeface,
                alpha, contentScale, innerL, innerT, innerR, innerB,
            )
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

        when (frame.style) {
            WidgetStyle.GLASS -> {
                if (alpha >= 0.99f) {
                    val drawn = drawGlassBackground(canvas, rectTmp, radius, tint, frame.borderOn)
                    if (!drawn) {
                        cardFillPaint.color = tint
                        canvas.drawRoundRect(rectTmp, radius, radius, cardFillPaint)
                    }
                } else {
                    cardFillPaint.color = tint
                    canvas.drawRoundRect(rectTmp, radius, radius, cardFillPaint)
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

        if (frame.borderOn || frame.style == WidgetStyle.OUTLINE) {
            cardBorderPaint.color = applyAlpha(frame.borderColor, (Color.alpha(frame.borderColor) / 255f) * alpha)
            canvas.drawRoundRect(rectTmp, radius, radius, cardBorderPaint)
        }
    }

    private fun drawChargingWidget(
        canvas: Canvas,
        cfg: ChargingWidgetConfig,
        snap: ChargingSnapshot,
        typeface: Typeface?,
        fahrenheit: Boolean,
        alpha: Float,
        scale: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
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
        val stackMetrics = cfg.layout == ChargingWidgetConfig.LAYOUT_STACK || (w < 195f && primaryMetrics.size > 1)

        val headerSz = (15f * scale).coerceAtMost(h * 0.13f)
        val heroSz = (when (cfg.layout) {
            ChargingWidgetConfig.LAYOUT_COMPACT -> 24f
            else -> 31f
        } * scale).coerceAtMost(h * 0.28f)
        val barH = if (cfg.showBar) (7.5f * scale).coerceIn(5f, h * 0.065f) else 0f
        val metricSz = (13.5f * scale).coerceIn(10f, h * 0.105f)
        val gapMin = 4f * scale

        val showExtras = extraMetrics.isNotEmpty() && h >= 115f
        textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
        val extraPlan = if (showExtras) {
            planMetricRows(extraMetrics, w, (h * 0.34f).coerceAtLeast(18f), metricSz * 0.92f)
        } else {
            MetricPlan.EMPTY
        }
        val footerTop = b - extraPlan.totalHeight
        val bodyBottom = if (extraPlan.totalHeight > 0f) footerTop - gapMin else b

        val primaryPlan = if (!stackMetrics && primaryMetrics.isNotEmpty()) {
            planMetricRows(primaryMetrics, w, ((bodyBottom - t) * 0.42f).coerceAtLeast(16f), metricSz)
        } else {
            MetricPlan.EMPTY
        }

        val headerH = if (hasHeader) headerSz * 1.15f else 0f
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
        val flexGap = if (topBands > 1) ((availUpper - upperContent).coerceAtLeast(0f) / (topBands - 1)).coerceAtLeast(3f) else 0f

        var curY = t
        if (hasHeader && curY + headerSz <= bodyBottom + 1f) {
            curY += drawLeftRightRow(
                canvas = canvas,
                leftText = if (cfg.showTitle) cfg.titleText.ifEmpty { "Power" } else "",
                leftColor = cfg.titleColor,
                leftBold = true,
                rightText = if (cfg.showStatus) snap.statusLabel else "",
                rightColor = cfg.statusColor,
                rightBold = true,
                typeface = typeface,
                l = l,
                r = r,
                topY = curY,
                desiredSize = headerSz,
                minSize = 9.5f,
                alpha = alpha,
            ) + flexGap
        }

        if (hasHero && curY + 14f <= bodyBottom) {
            val pctStr = "${snap.percent}%"
            val wText = WidgetFormatters.formatWatts(snap.watts, snap.plugged)
            val maxHeroSz = heroSz.coerceAtMost((bodyBottom - curY) * if (cfg.showBar || primaryMetrics.isNotEmpty()) 0.56f else 0.92f)
            curY += drawLeftRightRow(
                canvas = canvas,
                leftText = if (cfg.showPercent) pctStr else "",
                leftColor = cfg.percentColor,
                leftBold = true,
                rightText = if (cfg.showWattage) wText else "",
                rightColor = cfg.wattageColor,
                rightBold = true,
                typeface = typeface,
                l = l,
                r = r,
                topY = curY,
                desiredSize = maxHeroSz,
                minSize = 14f,
                alpha = alpha,
                rightScale = if (cfg.showPercent) 0.72f else 1f,
            ) + flexGap
        }

        if (cfg.showBar && curY + barH <= bodyBottom - (if (primaryMetrics.isNotEmpty()) 14f else 0f)) {
            val barR = barH * 0.5f
            rectTmp.set(l, curY, r, curY + barH)
            barPaint.color = withAlpha(cfg.barTrackColor, alpha)
            canvas.drawRoundRect(rectTmp, barR, barR, barPaint)
            val fillR = l + w * (snap.percent / 100f).coerceIn(0.03f, 1f)
            rectTmp.set(l, curY, fillR, curY + barH)
            barPaint.color = withAlpha(cfg.barFillColor, alpha)
            canvas.drawRoundRect(rectTmp, barR, barR, barPaint)
            curY += barH + flexGap
        }

        if (primaryMetrics.isNotEmpty() && curY + 10f <= bodyBottom) {
            textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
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
            textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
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
                textPaint.typeface = Typeface.create(typeface, if (leftBold) Typeface.BOLD else Typeface.NORMAL)
                textPaint.textSize = sz
                val lw = textPaint.measureText(leftText)
                textPaint.typeface = Typeface.create(typeface, if (rightBold) Typeface.BOLD else Typeface.NORMAL)
                textPaint.textSize = sz * rightScale
                val rw = textPaint.measureText(rightText)
                if (lw + rw + 8f <= w) break
                sz = (sz * 0.90f).coerceAtLeast(minSize)
            }
        } else if (leftText.isNotEmpty()) {
            textPaint.typeface = Typeface.create(typeface, if (leftBold) Typeface.BOLD else Typeface.NORMAL)
            sz = fitTextSize(leftText, w, sz, minSize)
        } else if (rightText.isNotEmpty()) {
            textPaint.typeface = Typeface.create(typeface, if (rightBold) Typeface.BOLD else Typeface.NORMAL)
            sz = fitTextSize(rightText, w, sz * rightScale, minSize) / rightScale
        }

        val baseline = topY + sz * 0.90f
        var rightReserve = 0f
        if (rightText.isNotEmpty()) {
            val rSz = (sz * rightScale).coerceAtLeast(9f)
            textPaint.typeface = Typeface.create(typeface, if (rightBold) Typeface.BOLD else Typeface.NORMAL)
            textPaint.textSize = rSz
            textPaint.textAlign = if (leftText.isEmpty()) Paint.Align.LEFT else Paint.Align.RIGHT
            textPaint.color = withAlpha(rightColor, alpha)
            val drawnRight = if (leftText.isEmpty()) ellipsize(rightText, w) else ellipsize(rightText, w * 0.56f)
            rightReserve = textPaint.measureText(drawnRight) + 8f
            canvas.drawText(drawnRight, if (leftText.isEmpty()) l else r, baseline, textPaint)
        }
        if (leftText.isNotEmpty()) {
            val availL = (w - rightReserve).coerceAtLeast(18f)
            textPaint.typeface = Typeface.create(typeface, if (leftBold) Typeface.BOLD else Typeface.NORMAL)
            textPaint.textSize = sz
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = withAlpha(leftColor, alpha)
            canvas.drawText(ellipsize(leftText, availL), l, baseline, textPaint)
        }
        return sz * 1.15f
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
    ) {
        if (plan.rows.isEmpty()) return
        val w = (r - l).coerceAtLeast(20f)
        textPaint.textSize = plan.fontSize
        val minGap = 6f
        plan.rows.forEachIndexed { rowIdx, row ->
            val y = topY + rowIdx * (plan.lineHeight + plan.rowGap) + plan.fontSize * 0.90f
            val k = row.items.size
            if (k == 1) {
                val item = row.items[0]
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = withAlpha(item.color, alpha)
                canvas.drawText(ellipsize(item.label, w), l, y, textPaint)
            } else {
                val maxTextBudget = (w - minGap * (k - 1)).coerceAtLeast(20f)
                val fits = row.totalTextWidth <= maxTextBudget
                val gap = if (fits) (w - row.totalTextWidth) / (k - 1) else minGap
                var curX = l
                row.items.forEachIndexed { colIdx, item ->
                    val cellMax = if (fits) {
                        item.width + 2f
                    } else {
                        ((maxTextBudget * (item.width / row.totalTextWidth.coerceAtLeast(1f)))).coerceAtLeast(14f)
                    }
                    val drawn = if (fits) item.label else ellipsize(item.label, cellMax)
                    textPaint.color = withAlpha(item.color, alpha)
                    if (colIdx == k - 1 && fits) {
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
        typeface: Typeface?,
        fahrenheit: Boolean,
        alpha: Float,
        scale: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
    ) {
        val sample = reading ?: WeatherReading(21.5f, 1, true, "Local", 0L, 25f, 15f, 22f, 54, 12f, 1015)
        val wide = r - l
        val tall = b - t
        val tempStr = WidgetFormatters.formatWeatherTemp(sample.temperatureC, cfg.unitOverride, fahrenheit, cfg.tempDecimals)
        val weatherDetails = buildList {
            if (cfg.showHighLow) {
                val hi = WidgetFormatters.formatTempShort(sample.highC ?: (sample.temperatureC + 3.5f), cfg.unitOverride, fahrenheit)
                val lo = WidgetFormatters.formatTempShort(sample.lowC ?: (sample.temperatureC - 5.5f), cfg.unitOverride, fahrenheit)
                add("H:$hi L:$lo" to cfg.highLowColor)
            }
            if (cfg.showFeelsLike) {
                val fl = WidgetFormatters.formatTempShort(sample.feelsLikeC ?: sample.temperatureC, cfg.unitOverride, fahrenheit)
                add("Feels $fl" to cfg.feelsLikeColor)
            }
            if (cfg.showHumidity) add("Hum ${sample.humidityPct ?: 55}%" to cfg.humidityColor)
            if (cfg.showWind) add(WidgetFormatters.formatWind(sample.windKmh ?: 12f, cfg.windUnit) to cfg.windColor)
            if (cfg.showPressure) add("${sample.pressureHpa ?: 1014} hPa" to cfg.pressureColor)
        }
        val detSz = (13f * scale).coerceIn(10f, tall * 0.11f)
        val showExtraRow = weatherDetails.isNotEmpty() && tall >= 115f
        textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
        val detPlan = if (showExtraRow) {
            planMetricRows(weatherDetails, wide, (tall * 0.34f).coerceAtLeast(16f), detSz)
        } else {
            MetricPlan.EMPTY
        }
        val detTop = b - detPlan.totalHeight
        val aboveDetBottom = if (detPlan.totalHeight > 0f) detTop - 5f * scale else b

        if (cfg.layout == WeatherWidgetConfig.LAYOUT_XIAOMI) {
            // Xiaomi HyperOS subscreen / 2x2 widget structure: hero temperature at top-left,
            // location beneath it, colored HyperOS weather icon + condition, and detailed metrics.
            val hasCondRow = cfg.showIcon || cfg.showCondition || cfg.showFreshness
            val iconSize = if (cfg.showIcon) (28f * scale).coerceIn(18f, minOf(tall * 0.25f, wide * 0.26f)) else 0f
            val condSz = if (cfg.showCondition || cfg.showFreshness) (15f * scale).coerceIn(10.5f, tall * 0.125f) else 0f
            val botH = if (hasCondRow) maxOf(iconSize, condSz * 1.15f) else 0f
            val botTop = if (hasCondRow) (aboveDetBottom - botH).coerceAtLeast(t + 16f) else aboveDetBottom
            val upperLimit = if (hasCondRow) botTop - 4f * scale else aboveDetBottom

            val desiredTempSz = (44f * scale).coerceAtMost((upperLimit - t).coerceAtLeast(18f) * if (cfg.showPlace) 0.64f else 0.90f)
            textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
            val tempSize = if (cfg.showTemp) fitTextSize(tempStr, wide, desiredTempSz, minSize = 18f) else 0f
            val placeSz = if (cfg.showPlace && sample.place.isNotBlank()) (15.5f * scale).coerceIn(11f, tall * 0.13f) else 0f

            var topY = t
            if (cfg.showTemp && topY + tempSize * 0.85f <= upperLimit) {
                textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
                textPaint.textSize = tempSize
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = withAlpha(cfg.tempColor, alpha)
                canvas.drawText(tempStr, l, topY + tempSize * 0.86f, textPaint)
                topY += tempSize * 1.00f + 3f * scale
            }
            if (placeSz > 0f && topY + placeSz * 0.92f <= upperLimit) {
                textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
                textPaint.textSize = placeSz
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = withAlpha(cfg.placeColor, alpha)
                canvas.drawText(ellipsize(sample.place, wide), l, topY + placeSz * 0.88f, textPaint)
            }

            if (hasCondRow && botTop + botH * 0.5f <= aboveDetBottom + 2f) {
                var botX = l
                if (cfg.showIcon) {
                    drawWeatherIcon(canvas, cfg, sample, theme, l, botTop + (botH - iconSize) * 0.5f, iconSize, alpha)
                    botX += iconSize + 8f * scale
                }
                val fresh = if (cfg.showFreshness) WidgetFormatters.formatFreshness(sample.fetchedAt, System.currentTimeMillis()) else ""
                var freshW = 0f
                if (cfg.showFreshness) {
                    textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
                    textPaint.textSize = condSz * 0.86f
                    textPaint.textAlign = Paint.Align.RIGHT
                    textPaint.color = withAlpha(cfg.freshnessColor, alpha)
                    val shownFresh = ellipsize(fresh, (r - botX).coerceAtLeast(24f) * 0.45f)
                    freshW = textPaint.measureText(shownFresh) + 8f * scale
                    canvas.drawText(shownFresh, r, botTop + botH * 0.66f, textPaint)
                }
                if (cfg.showCondition) {
                    val condAvail = (r - botX - freshW).coerceAtLeast(22f)
                    textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
                    textPaint.textSize = fitTextSize(sample.condition.word, condAvail, condSz, 10f)
                    textPaint.textAlign = Paint.Align.LEFT
                    textPaint.color = withAlpha(cfg.conditionColor, alpha)
                    canvas.drawText(ellipsize(sample.condition.word, condAvail), botX, botTop + botH * 0.68f, textPaint)
                }
            }
            if (detPlan.totalHeight > 0f) {
                textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
                drawMetricPlan(canvas, detPlan, l, r, detTop, alpha)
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
        } * scale).coerceAtMost(minOf(upperH * 0.56f, wide * 0.32f))

        textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
        val availTempW = if (cfg.showIcon && wide >= 115f) (wide - iconSize - 10f).coerceAtLeast(44f) else wide
        val tempSize = fitTextSize(tempStr, availTempW, desiredTempSize, minSize = 16f)
        val topRowH = maxOf(if (cfg.showIcon) iconSize else 0f, if (cfg.showTemp) tempSize else 0f)
        val condSize = if (cfg.showCondition) fitTextSize(sample.condition.word, wide, (16.5f * scale).coerceAtMost(tall * 0.14f), 11f) else 0f
        val condH = if (cfg.showCondition) condSize * 1.16f else 0f
        val gap = if (topRowH > 0f && condH > 0f) ((upperH - topRowH - condH).coerceAtLeast(3f) * 0.5f) else 0f

        var curY = t
        if (cfg.showIcon) {
            drawWeatherIcon(canvas, cfg, sample, theme, l, curY + (topRowH - iconSize) * 0.5f, iconSize, alpha)
        }
        if (cfg.showTemp) {
            textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
            textPaint.textSize = tempSize
            textPaint.color = withAlpha(cfg.tempColor, alpha)
            if (cfg.showIcon && wide >= 115f) {
                textPaint.textAlign = Paint.Align.RIGHT
                canvas.drawText(tempStr, r, curY + topRowH * 0.85f, textPaint)
            } else {
                textPaint.textAlign = Paint.Align.LEFT
                canvas.drawText(tempStr, l, curY + topRowH * 0.85f, textPaint)
            }
        }
        curY += topRowH + gap

        if (cfg.showCondition && curY + condSize <= upperLimit + 1f) {
            textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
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
            textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
            drawMetricPlan(canvas, detPlan, l, r, detTop, alpha)
        }
    }

    private fun drawSystemWidget(
        canvas: Canvas,
        cfg: SystemWidgetConfig,
        snap: SystemSnapshot,
        batteryHealth: String,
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
        val showSysDetails = sysDetails.isNotEmpty() && h >= 115f
        val uptimeSz = if (cfg.showUptime) (13f * scale).coerceIn(10f, h * 0.115f) else 0f
        val uptimeH = if (cfg.showUptime) uptimeSz * 1.15f else 0f
        val gapMin = 4f * scale
        val uptimeTop = b - uptimeH
        val detMaxBottom = if (cfg.showUptime) uptimeTop - gapMin else b

        val detSz = (13f * scale).coerceIn(10f, h * 0.11f)
        textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
        val detPlan = if (showSysDetails && detMaxBottom - t > 40f) {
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
        val shrink = if (upperNeeded > availUpper && upperNeeded > 1f) (availUpper / upperNeeded).coerceIn(0.68f, 1f) else 1f
        val rowTextSz = (rawRowSz * shrink).coerceAtLeast(10f)
        val barH = (rawBarH * shrink).coerceAtLeast(4f)
        val bands = (if (hasHeader) 1 else 0) + rowCount
        val actRowH = rowTextSz * 1.16f + (if (hasBars) barH + 4f else 0f)
        val contentH = (if (hasHeader) headerH * shrink else 0f) + rowCount * actRowH
        val gap = if (bands > 1) ((availUpper - contentH).coerceAtLeast(0f) / (bands - 1)).coerceAtLeast(3f) else 0f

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
                typeface = typeface,
                l = l,
                r = r,
                topY = curY,
                desiredSize = headerSz * shrink,
                minSize = 9.5f,
                alpha = alpha,
            ) + gap
        }

        if (cfg.showRam && curY + rowTextSz <= bodyBottom + 1f) {
            val ramVal = if (cfg.ramFormat == "GB") {
                String.format(Locale.US, "%.1f/%.0f GB", snap.ramUsedGb, snap.ramTotalGb)
            } else {
                "${snap.ramUsedPct}%"
            }
            curY = drawLabeledMetricRow(
                canvas, "RAM", ramVal, snap.ramUsedPct / 100f, cfg.ramColor,
                hasBars, cfg.ramBarColor, cfg.barTrackColor, typeface, alpha,
                rowTextSz, barH, gap, l, curY, r,
            )
        }

        if (cfg.showStorage && curY + rowTextSz <= bodyBottom + 1f) {
            val stVal = if (cfg.storageFormat == "PCT") {
                "${snap.storageUsedPct}%"
            } else {
                String.format(Locale.US, "%.0f GB free", snap.storageFreeGb)
            }
            curY = drawLabeledMetricRow(
                canvas, "Storage", stVal, snap.storageUsedPct / 100f, cfg.storageColor,
                hasBars, cfg.storageBarColor, cfg.barTrackColor, typeface, alpha,
                rowTextSz, barH, gap, l, curY, r,
            )
        }

        if (detPlan.totalHeight > 0f) {
            textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
            drawMetricPlan(canvas, detPlan, l, r, detTop, alpha)
        }

        if (cfg.showUptime && uptimeTop + uptimeSz * 0.85f <= b + 2f) {
            textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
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
            typeface = typeface,
            l = l,
            r = r,
            topY = t,
            desiredSize = textSz,
            minSize = 10f,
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
        typeface: Typeface?,
        alpha: Float,
        scale: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        nowMs: Long,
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
            if (cfg.showEndTime) add(timerRuntime.endTimeLabel(nowMs, System.currentTimeMillis(), cfg) to cfg.endTimeColor)
            if (cfg.showPercent) add("${(prog * 100f).roundToInt()}% done" to cfg.percentColor)
            if (cfg.showSessions) add("Sessions: ${timerRuntime.completedSessions}" to cfg.sessionsColor)
            if (cfg.showGoalBadge) add("${cfg.durationMinutes}m goal" to cfg.goalColor)
        }
        val showTimerExtras = timerExtras.isNotEmpty() && h >= 115f
        val extraSz = (13.5f * scale).coerceIn(10f, h * 0.11f)
        textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
        val extraPlan = if (showTimerExtras) {
            planMetricRows(timerExtras, w, (h * 0.30f).coerceAtLeast(16f), extraSz)
        } else {
            MetricPlan.EMPTY
        }
        val extrasTop = b - extraPlan.totalHeight
        val barTop = if (barProgress) (extrasTop - (if (extraPlan.totalHeight > 0f) 6f * scale else 0f) - barH) else extrasTop
        val midTop = curY
        val midBottom = (barTop - 4f * scale).coerceAtLeast(midTop + 18f)
        val midH = (midBottom - midTop).coerceAtLeast(18f)
        val midCy = (midTop + midBottom) * 0.5f

        val rawRingSize = if (ringProgress) minOf(midH * 0.84f, w * 0.24f, 64f * scale).coerceAtLeast(22f) else 0f
        val rawBtnSize = if (cfg.showControls) (26f * scale).coerceIn(18f, minOf(w * 0.17f, midH * 0.64f)) else 0f
        // Ensure ring + buttons together leave comfortable horizontal space for countdown text.
        val sideAllowance = w * 0.56f
        val rawSideSum = (if (rawRingSize > 0f) rawRingSize + 8f else 0f) + (if (rawBtnSize > 0f) rawBtnSize * 2f + 12f else 0f)
        val sideFactor = if (rawSideSum > sideAllowance && rawSideSum > 1f) sideAllowance / rawSideSum else 1f
        val ringSize = rawRingSize * sideFactor
        val btnSize = rawBtnSize * sideFactor
        val controlsReserve = if (btnSize > 0f) btnSize * 2f + 12f else 0f
        val ringReserve = if (ringSize > 0f) ringSize + 8f else 0f

        if (ringSize > 0f) {
            val radius = ringSize * 0.43f
            val rcx = l + ringSize * 0.48f
            ringPaint.strokeWidth = (radius * 0.24f).coerceIn(3f, 8f)
            ringPaint.color = withAlpha(cfg.trackColor, alpha)
            canvas.drawCircle(rcx, midCy, radius, ringPaint)
            ringPaint.color = withAlpha(cfg.progressColor, alpha)
            rectTmp.set(rcx - radius, midCy - radius, rcx + radius, midCy + radius)
            canvas.drawArc(rectTmp, -90f, prog * 360f, false, ringPaint)
        }

        if (cfg.showTime) {
            val timeStr = WidgetFormatters.formatClockCountdown(remMs)
            textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
            val availW = (w - ringReserve - controlsReserve - 4f).coerceAtLeast(28f)
            val timeSz = fitTextSize(timeStr, availW, minOf(32f * scale, midH * 0.72f), minSize = 12f)
            textPaint.textSize = timeSz
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = withAlpha(cfg.timeColor, alpha)
            canvas.drawText(timeStr, l + ringReserve, midCy + timeSz * 0.34f, textPaint)
        }

        if (cfg.showControls && btnSize >= 12f) {
            val resetL = r - btnSize
            val playL = resetL - btnSize - 8f
            val btnTop = midCy - btnSize * 0.5f
            timerResetBounds.set(resetL - 8f, btnTop - 8f, resetL + btnSize + 8f, btnTop + btnSize + 8f)
            timerToggleBounds.set(playL - 8f, btnTop - 8f, playL + btnSize + 8f, btnTop + btnSize + 8f)

            val controlInk = withAlpha(cfg.controlsColor, alpha)
            val icon = if (timerRuntime.running) PanelIcons.PAUSE else PanelIcons.PLAY
            Glyphs.draw(canvas, icon, theme, playL + btnSize * 0.16f, btnTop + btnSize * 0.16f, btnSize * 0.68f, controlInk, iconPaint, false)

            ringPaint.strokeWidth = (btnSize * 0.11f).coerceIn(2f, 4.5f)
            ringPaint.color = controlInk
            val rcx = resetL + btnSize * 0.5f
            val rcy = btnTop + btnSize * 0.5f
            val rr = btnSize * 0.31f
            rectTmp.set(rcx - rr, rcy - rr, rcx + rr, rcy + rr)
            canvas.drawArc(rectTmp, -35f, 285f, false, ringPaint)
        } else if (cfg.tapToToggle) {
            timerToggleBounds.set(l, t, r, b)
        }

        if (barProgress && barTop >= midBottom) {
            rectTmp.set(l, barTop, r, barTop + barH)
            barPaint.color = withAlpha(cfg.trackColor, alpha)
            canvas.drawRoundRect(rectTmp, barH * 0.5f, barH * 0.5f, barPaint)
            rectTmp.set(l, barTop, l + w * prog.coerceIn(0.02f, 1f), barTop + barH)
            barPaint.color = withAlpha(cfg.progressColor, alpha)
            canvas.drawRoundRect(rectTmp, barH * 0.5f, barH * 0.5f, barPaint)
        }
        if (extraPlan.totalHeight > 0f) {
            textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
            drawMetricPlan(canvas, extraPlan, l, r, extrasTop, alpha)
        }
    }

    private fun drawNoteWidget(
        canvas: Canvas,
        cfg: NoteWidgetConfig,
        theme: PanelTheme,
        typeface: Typeface?,
        alpha: Float,
        scale: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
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

        val centered = cfg.alignment == "CENTER"
        val countdown = if (cfg.showCountdown) WidgetFormatters.formatTargetCountdown(cfg.targetDateIso) else null
        val availW = (r - textL).coerceAtLeast(32f)

        val noteFooter = buildList {
            if (cfg.showDateBadge) {
                val today = LocalDate.now()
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
        if (cfg.showTapCounter) {
            noteCounterBounds.set(l, t, r, b)
        }
        val fSz = (13.5f * scale).coerceIn(10f, h * 0.12f)
        textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
        val footerPlan = if (noteFooter.isNotEmpty() && h >= 105f) {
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

        if (glyphSize > 0f) {
            drawNoteGlyph(canvas, cfg.glyph, theme, textL, curY + 2f, glyphSize, withAlpha(cfg.glyphColor, alpha))
        }
        var countdownW = 0f
        if (countdown != null) {
            textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
            textPaint.textSize = topBadgeSz
            textPaint.textAlign = Paint.Align.RIGHT
            textPaint.color = withAlpha(cfg.countdownColor, alpha)
            val drawnCd = ellipsize(countdown, availW * 0.45f)
            countdownW = textPaint.measureText(drawnCd) + 8f * scale
            canvas.drawText(drawnCd, r, curY + topBadgeSz * 0.92f, textPaint)
        }

        val headSzDesired = (20f * scale).coerceAtMost(h * 0.22f)
        val subSzDesired = (14.5f * scale).coerceIn(11f, h * 0.15f)
        val separateTopRow = hasTopUtility && (h >= 180f || centered)
        val headIndent = if (glyphSize > 0f && !separateTopRow) glyphSize + 8f * scale else 0f
        if (separateTopRow) {
            curY += maxOf(glyphSize, topBadgeSz) + 8f * scale
        }

        if (cfg.showHeadline && cfg.headline.isNotBlank() && curY + 12f <= bodyBottom) {
            textPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
            val cdReserve = if (!separateTopRow) countdownW else 0f
            val headW = (r - (textL + headIndent) - cdReserve).coerceAtLeast(24f)
            val fittedHead = fitTextSize(cfg.headline, headW, headSzDesired.coerceAtMost(bodyBottom - curY), minSize = 12f)
            textPaint.textSize = fittedHead
            textPaint.color = withAlpha(cfg.headlineColor, alpha)
            val headX = if (centered) (textL + r) * 0.5f else textL + headIndent
            textPaint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
            canvas.drawText(ellipsize(cfg.headline, headW), headX, curY + fittedHead * 0.90f, textPaint)
            val rowEnd = if (!separateTopRow) maxOf(curY + maxOf(glyphSize, fittedHead * 1.18f), curY + topBadgeSz * 1.18f) else curY + fittedHead * 1.22f
            curY = rowEnd + ((bodyBottom - rowEnd - subSzDesired * 1.15f).coerceAtLeast(4f) * 0.25f)
        } else if (!separateTopRow && hasTopUtility) {
            curY += maxOf(glyphSize, topBadgeSz) + 6f * scale
        }

        if (cfg.showSubtext && cfg.subtext.isNotBlank() && curY + subSzDesired * 0.95f <= bodyBottom + 1f) {
            textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
            textPaint.textSize = subSzDesired
            textPaint.color = withAlpha(cfg.subtextColor, alpha)
            textPaint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
            val sx = if (centered) (textL + r) * 0.5f else textL
            canvas.drawText(ellipsize(cfg.subtext, availW), sx, curY + subSzDesired * 0.90f, textPaint)
        }

        if (footerPlan.totalHeight > 0f) {
            textPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
            drawMetricPlan(canvas, footerPlan, textL, r, footerTop, alpha)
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
        var end = text.length
        while (end > 1 && textPaint.measureText(text, 0, end) + 10f > maxWidth) end--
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
