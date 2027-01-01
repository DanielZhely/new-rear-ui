package com.newrearui.launcher.rear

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
import com.newrearui.launcher.Panel
import com.newrearui.launcher.R
import com.newrearui.launcher.data.ChargingWidgetConfig
import com.newrearui.launcher.data.ClockTimerWidgetConfig
import com.newrearui.launcher.data.Condition
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.NoteWidgetConfig
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme
import com.newrearui.launcher.data.SystemWidgetConfig
import com.newrearui.launcher.data.TemperatureUnit
import com.newrearui.launcher.data.TimerWidgetConfig
import com.newrearui.launcher.data.WeatherReading
import com.newrearui.launcher.data.WeatherWidgetConfig
import com.newrearui.launcher.data.WidgetFrame
import com.newrearui.launcher.data.WidgetSlot
import com.newrearui.launcher.data.WidgetStyle
import com.newrearui.launcher.data.WidgetsConfig
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

enum class WidgetId { CHARGING, WEATHER, SYSTEM, TIMER, NOTE, FITNESS, CLOCK_TIMER }

/** Live timer synced from the front Android/Xiaomi Clock app; overrides Focus timer into slot 0. */
data class ExternalClockTimer(
    val active: Boolean = false,
    val running: Boolean = false,
    val ringing: Boolean = false,
    val endElapsedMs: Long = 0L,
    val pausedRemainingMs: Long = 0L,
    val totalMs: Long = 0L,
    val label: String = "Timer",
    val alertTitle: String = "Time's up",
    val pkg: String = "",
    val key: String = "",
    val toggleActionIndex: Int = -1,
    val stopActionIndex: Int = -1,
) {
    fun remainingMs(nowElapsedMs: Long): Long {
        if (!active || ringing) return 0L
        return if (running) (endElapsedMs - nowElapsedMs).coerceAtLeast(0L) else pausedRemainingMs.coerceAtLeast(0L)
    }

    fun progress(nowElapsedMs: Long): Float {
        if (!active) return 0f
        if (ringing) return 1f
        val total = totalMs.coerceAtLeast(1L)
        val rem = remainingMs(nowElapsedMs).coerceIn(0L, total)
        return ((total - rem).toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }

    fun optimisticToggle(nowElapsedMs: Long): ExternalClockTimer {
        if (!active || ringing) return this
        return if (running) {
            copy(running = false, pausedRemainingMs = remainingMs(nowElapsedMs))
        } else {
            copy(running = true, endElapsedMs = nowElapsedMs + pausedRemainingMs.coerceAtLeast(0L))
        }
    }

    companion object {
        val INACTIVE = ExternalClockTimer()

        fun fromRearParamJson(
            jsonStr: String,
            pkg: String,
            key: String,
            nowWallMs: Long,
            nowElapsedMs: Long,
            fallbackTitle: String = "Timer",
            toggleActionIndex: Int = -1,
            stopActionIndex: Int = -1,
            previousTotalMs: Long = 0L,
        ): ExternalClockTimer? {
            val root = runCatching { Json.parseToJsonElement(jsonStr).jsonObject }.getOrNull() ?: return null
            val maml = root["maml_config"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return null
            val business = root["business"]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
            val hasTimerFields = "timer_when" in maml || "timer_total" in maml || "timer_type" in maml
            if (business != "timer" && !("deskclock" in pkg && hasTimerFields)) return null

            fun numField(fieldName: String): Long? =
                maml[fieldName]?.let { el ->
                    runCatching { el.jsonPrimitive.let { p -> p.longOrNull ?: p.contentOrNull?.trim()?.toLongOrNull() } }.getOrNull()
                }
            fun strField(fieldName: String): String =
                maml[fieldName]?.let { el -> runCatching { el.jsonPrimitive.contentOrNull?.trim() }.getOrNull() }.orEmpty()

            val timerType = numField("timer_type")?.toInt() ?: 0
            val mamlType = numField("maml_type")?.toInt() ?: -1
            val timerWhen = numField("timer_when") ?: 0L
            val timerSysCur = numField("timer_system_current") ?: 0L
            val timerTotal = numField("timer_total") ?: 0L

            val finishedZero = mamlType == -2 && timerWhen > 0L && timerSysCur > 0L && (timerWhen - timerSysCur) <= 0L
            val ringing = timerType == 1 || finishedZero
            if (!ringing && mamlType !in setOf(-1, -2) && timerWhen <= 0L) return null
            val running = !ringing && mamlType == -1

            var endElapsedMs = 0L
            var pausedRemainingMs = 0L
            if (!ringing) {
                if (running) {
                    endElapsedMs = when {
                        timerWhen >= 1_000_000_000_000L -> nowElapsedMs + (timerWhen - nowWallMs)
                        timerWhen > 0L -> timerWhen
                        else -> nowElapsedMs + timerTotal.coerceAtLeast(0L)
                    }
                } else {
                    pausedRemainingMs = when {
                        timerWhen > 0L && timerSysCur > 0L -> (timerWhen - timerSysCur).coerceAtLeast(0L)
                        timerTotal > 0L -> timerTotal
                        else -> 0L
                    }
                }
            }
            val liveRem = if (running) (endElapsedMs - nowElapsedMs).coerceAtLeast(0L) else pausedRemainingMs
            val resolvedTotal = maxOf(timerTotal, previousTotalMs, liveRem, 1L)
            val label = strField("timer_rear_content").ifBlank { fallbackTitle }.ifBlank { "Timer" }
            val rawAlert = strField("timer_alert_title")
            val alertTitle = if (rawAlert.isBlank() || rawAlert.contains("stopped", true)) "Time's up" else rawAlert

            return ExternalClockTimer(
                active = true,
                running = running,
                ringing = ringing,
                endElapsedMs = endElapsedMs,
                pausedRemainingMs = pausedRemainingMs,
                totalMs = resolvedTotal,
                label = label,
                alertTitle = alertTitle,
                pkg = pkg,
                key = key,
                toggleActionIndex = toggleActionIndex,
                stopActionIndex = stopActionIndex,
            )
        }

        fun fromClockChronometer(
            whenMs: Long,
            running: Boolean,
            ringing: Boolean,
            nowWallMs: Long,
            nowElapsedMs: Long,
            label: String,
            alertTitle: String,
            pkg: String,
            key: String,
            pausedRemainingFallbackMs: Long = 0L,
            previousTotalMs: Long = 0L,
            toggleActionIndex: Int = -1,
            stopActionIndex: Int = -1,
        ): ExternalClockTimer {
            val endElapsed = if (running && !ringing) {
                when {
                    whenMs >= 1_000_000_000_000L -> nowElapsedMs + (whenMs - nowWallMs)
                    whenMs > 0L -> whenMs
                    else -> nowElapsedMs + pausedRemainingFallbackMs.coerceAtLeast(0L)
                }
            } else 0L
            val pausedRem = if (!running && !ringing) pausedRemainingFallbackMs.coerceAtLeast(0L) else 0L
            val liveRem = if (running && !ringing) (endElapsed - nowElapsedMs).coerceAtLeast(0L) else pausedRem
            val resolvedTotal = maxOf(previousTotalMs, liveRem, 1L)
            return ExternalClockTimer(
                active = true,
                running = running && !ringing,
                ringing = ringing,
                endElapsedMs = endElapsed,
                pausedRemainingMs = pausedRem,
                totalMs = resolvedTotal,
                label = label.ifBlank { "Timer" },
                alertTitle = alertTitle.ifBlank { "Time's up" },
                pkg = pkg,
                key = key,
                toggleActionIndex = toggleActionIndex,
                stopActionIndex = stopActionIndex,
            )
        }
    }
}

/** Ringing or upcoming Clock alarm rendered with ripped Xiaomi `subscreencenter` alarm artwork. */
data class ExternalClockAlarm(
    val active: Boolean = false,
    val ringing: Boolean = false,
    val triggerWallMs: Long = 0L,
    val label: String = "Alarm",
    val alarmId: Int = 0,
    val isRepeat: Boolean = false,
    val pkg: String = "",
    val key: String = "",
    val snoozeActionIndex: Int = -1,
    val dismissActionIndex: Int = -1,
) {
    fun formatTime(is24h: Boolean): String {
        if (triggerWallMs <= 0L) return "--:--"
        return formatAlarmTime(triggerWallMs, is24h)
    }

    fun countdownSubtext(nowWallMs: Long): String {
        if (ringing) return "Ringing"
        val diff = (triggerWallMs - nowWallMs).coerceAtLeast(0L)
        val mins = kotlin.math.ceil(diff / 60_000.0).toInt().coerceAtLeast(1)
        return when {
            diff <= 60_000L -> "In under 1 min"
            mins >= 60 -> {
                val h = mins / 60
                val m = mins % 60
                if (m == 0) "In ${h}h" else "In ${h}h ${m}m"
            }
            else -> "In $mins min"
        }
    }

    companion object {
        val INACTIVE = ExternalClockAlarm()
        private var fmtLocale: Locale? = null
        private var fmtTz: String? = null
        private var fmt24: java.text.SimpleDateFormat? = null
        private var fmt12: java.text.SimpleDateFormat? = null

        private fun formatAlarmTime(wallMs: Long, is24h: Boolean): String {
            val loc = Locale.getDefault()
            val tz = java.util.TimeZone.getDefault().id
            if (fmtLocale != loc || fmtTz != tz) {
                fmtLocale = loc
                fmtTz = tz
                fmt24 = java.text.SimpleDateFormat("HH:mm", loc)
                fmt12 = java.text.SimpleDateFormat("h:mm", loc)
            }
            return (if (is24h) fmt24 else fmt12)!!.format(java.util.Date(wallMs))
        }

        private val CLOCK_ALARM_PACKAGES = setOf(
            "com.android.deskclock",
            "com.google.android.deskclock",
            "com.miui.clock",
            "com.samsung.android.app.clockpackage",
            "com.oneplus.deskclock",
            "com.coloros.alarmclock",
        )

        /** Suppress a previously dismissed pending trigger until a different alarm arrives or it begins ringing. */
        fun isPendingSuppressed(triggerWallMs: Long, dismissedWallMs: Long, ringing: Boolean): Boolean =
            !ringing && triggerWallMs > 0L && triggerWallMs == dismissedWallMs

        /** Filter out Xiaomi `com.miui.securitycenter` memory-clean tasks & non-clock background alarms. */
        fun isRealClockPackage(pkg: String): Boolean {
            if (pkg.isBlank()) return false
            val lower = pkg.lowercase(Locale.ROOT)
            if ("securitycenter" in lower || "powercenter" in lower || "powerinsight" in lower) return false
            return lower in CLOCK_ALARM_PACKAGES || "deskclock" in lower || "alarmclock" in lower || lower.endsWith(".clock")
        }

        fun fromRearParamJson(
            jsonStr: String,
            pkg: String,
            key: String,
            fallbackLabel: String = "Alarm",
            snoozeActionIndex: Int = -1,
            dismissActionIndex: Int = -1,
        ): ExternalClockAlarm? {
            val root = runCatching { Json.parseToJsonElement(jsonStr).jsonObject }.getOrNull() ?: return null
            val maml = root["maml_config"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return null
            val business = root["business"]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
            if (business == "timer" || "timer_when" in maml || "timer_total" in maml) return null
            val hasAlarmFields = "alarm_time" in maml || "alarm_type" in maml || "alarm_id" in maml
            if (business != "alarm" && !("deskclock" in pkg && hasAlarmFields)) return null

            fun numField(name: String): Long? =
                maml[name]?.let { el ->
                    runCatching { el.jsonPrimitive.let { p -> p.longOrNull ?: p.contentOrNull?.trim()?.toLongOrNull() } }.getOrNull()
                }
            fun strField(name: String): String =
                maml[name]?.let { el -> runCatching { el.jsonPrimitive.contentOrNull?.trim() }.getOrNull() }.orEmpty()
            fun boolField(name: String): Boolean =
                maml[name]?.let { el -> runCatching { el.jsonPrimitive.contentOrNull }.getOrNull() }?.let {
                    it == "true" || it == "1"
                } ?: false

            val alarmType = numField("alarm_type")?.toInt() ?: -1
            val alarmId = numField("alarm_id")?.toInt() ?: 0
            val isRepeat = boolField("alarm_is_repeat")
            val timeRaw = if (alarmType == 1) strField("snooze_alarm_time").ifBlank { strField("alarm_time") } else strField("alarm_time")
            val triggerWallMs = timeRaw.toLongOrNull() ?: 0L
            val labelRaw = if (alarmType == 1) {
                strField("snooze_alarm_content").ifBlank { strField("alarm_label") }
            } else {
                strField("alarm_label")
            }
            val ringing = alarmType == 0
            return ExternalClockAlarm(
                active = true,
                ringing = ringing,
                triggerWallMs = triggerWallMs,
                label = labelRaw.ifBlank { fallbackLabel }.ifBlank { "Alarm" },
                alarmId = alarmId,
                isRepeat = isRepeat,
                pkg = pkg,
                key = key,
                snoozeActionIndex = snoozeActionIndex,
                dismissActionIndex = dismissActionIndex,
            )
        }
    }
}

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

    fun orderedIds(widgets: WidgetsConfig, externalTimerActive: Boolean = false): List<WidgetId> {
        val base = (widgets.order.mapNotNull { name -> WidgetId.entries.firstOrNull { it.name == name } } + WidgetId.entries).distinct()
        return if (externalTimerActive) listOf(WidgetId.CLOCK_TIMER) + base.filter { it != WidgetId.CLOCK_TIMER } else base
    }

    fun isWidgetVisible(
        id: WidgetId,
        widgets: WidgetsConfig,
        chargingPlugged: Boolean,
        externalTimerActive: Boolean = false,
    ): Boolean = when (id) {
        WidgetId.CHARGING -> widgets.charging.frame.enabled && (!widgets.charging.onlyWhileCharging || chargingPlugged)
        WidgetId.WEATHER -> widgets.weather.frame.enabled
        WidgetId.CLOCK_TIMER -> widgets.clockTimer.frame.enabled || externalTimerActive
        WidgetId.SYSTEM -> widgets.system.frame.enabled
        WidgetId.TIMER -> widgets.timer.frame.enabled
        WidgetId.NOTE -> widgets.note.frame.enabled
        WidgetId.FITNESS -> widgets.fitness.frame.enabled
    }

    fun frameFor(id: WidgetId, widgets: WidgetsConfig): WidgetFrame = when (id) {
        WidgetId.CHARGING -> widgets.charging.frame
        WidgetId.WEATHER -> widgets.weather.frame
        WidgetId.CLOCK_TIMER -> widgets.clockTimer.frame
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
        externalTimerActive: Boolean = false,
    ): List<WidgetBox> {
        val visible = orderedIds(widgets, externalTimerActive).filter {
            isWidgetVisible(it, widgets, chargingPlugged, externalTimerActive)
        }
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

    fun visibleIds(
        widgets: WidgetsConfig,
        chargingPlugged: Boolean,
        externalTimerActive: Boolean = false,
    ): List<WidgetId> = orderedIds(widgets, externalTimerActive).filter {
        isWidgetVisible(it, widgets, chargingPlugged, externalTimerActive)
    }

    /** Fullscreen single-widget hero box used when horizontal carousel swipe is active. */
    fun carouselHeroBox(
        id: WidgetId,
        frame: WidgetFrame,
        hasMultiple: Boolean,
        leftInset: Float = 0f,
        topInset: Float = 0f,
        bottomInset: Float = 0f,
        maximize: Boolean = false,
        maximizeProgress: Float = if (maximize) 1f else 0f,
    ): WidgetBox {
        val minX = (SAFE_LEFT + leftInset.coerceAtLeast(0f)).coerceAtMost(SAFE_RIGHT - 160f)
        val maxX = SAFE_RIGHT
        val minY = (SAFE_TOP + topInset.coerceAtLeast(0f)).coerceAtMost(SAFE_BOTTOM - 160f)
        val baseMaxY = if (hasMultiple) 526f else SAFE_BOTTOM
        val maxY = minOf(baseMaxY, SAFE_BOTTOM - bottomInset.coerceAtLeast(0f)).coerceAtLeast(minY + 140f)
        val scale = frame.scale.coerceIn(0.75f, 1.35f)
        val baseFactor = (0.94f + (scale - 0.75f) * 0.10f).coerceIn(0.94f, 1.0f)
        val factor = baseFactor + (1.0f - baseFactor) * maximizeProgress.coerceIn(0f, 1f)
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
        leftInset: Float = 0f,
        topInset: Float = 0f,
        bottomInset: Float = 0f,
        externalTimerActive: Boolean = false,
    ): List<WidgetBox> {
        val visible = orderedIds(widgets, externalTimerActive).filter {
            isWidgetVisible(it, widgets, chargingPlugged, externalTimerActive)
        }
        if (visible.isEmpty()) return emptyList()

        val minX = (SAFE_LEFT + leftInset.coerceAtLeast(0f)).coerceAtMost(SAFE_RIGHT - 160f)
        val maxX = SAFE_RIGHT
        val minY = (SAFE_TOP + topInset.coerceAtLeast(0f)).coerceAtMost(SAFE_BOTTOM - 140f)
        val maxY = (SAFE_BOTTOM - bottomInset.coerceAtLeast(0f)).coerceAtLeast(minY + 140f)
        val gap = 10f
        val fullW = maxX - minX
        val fullH = maxY - minY
        val halfW = (fullW - gap) * 0.5f
        val halfH = (fullH - gap) * 0.5f
        val thirdW = (fullW - gap * 2f) / 3f

        val rects = when (visible.size) {
            1 -> listOf(floatArrayOf(minX, minY, maxX, maxY))
            2 -> if (externalTimerActive) {
                // Wide top card so an active timer expands across the full display width.
                listOf(
                    floatArrayOf(minX, minY, maxX, minY + halfH),
                    floatArrayOf(minX, minY + halfH + gap, maxX, maxY),
                )
            } else {
                listOf(
                    floatArrayOf(minX, minY, minX + halfW, maxY),
                    floatArrayOf(minX + halfW + gap, minY, maxX, maxY),
                )
            }
            3 -> if (externalTimerActive) {
                listOf(
                    floatArrayOf(minX, minY, maxX, minY + halfH),
                    floatArrayOf(minX, minY + halfH + gap, minX + halfW, maxY),
                    floatArrayOf(minX + halfW + gap, minY + halfH + gap, maxX, maxY),
                )
            } else {
                listOf(
                    floatArrayOf(minX, minY, minX + halfW, minY + halfH),
                    floatArrayOf(minX + halfW + gap, minY, maxX, minY + halfH),
                    floatArrayOf(minX, minY + halfH + gap, maxX, maxY),
                )
            }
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
            6 -> listOf(
                floatArrayOf(minX, minY, minX + thirdW, minY + halfH),
                floatArrayOf(minX + thirdW + gap, minY, minX + thirdW * 2f + gap, minY + halfH),
                floatArrayOf(minX + thirdW * 2f + gap * 2f, minY, maxX, minY + halfH),
                floatArrayOf(minX, minY + halfH + gap, minX + thirdW, maxY),
                floatArrayOf(minX + thirdW + gap, minY + halfH + gap, minX + thirdW * 2f + gap, maxY),
                floatArrayOf(minX + thirdW * 2f + gap * 2f, minY + halfH + gap, maxX, maxY),
            )
            else -> {
                val quarterW = (fullW - gap * 3f) / 4f
                listOf(
                    floatArrayOf(minX, minY, minX + quarterW, minY + halfH),
                    floatArrayOf(minX + quarterW + gap, minY, minX + quarterW * 2f + gap, minY + halfH),
                    floatArrayOf(minX + quarterW * 2f + gap * 2f, minY, minX + quarterW * 3f + gap * 2f, minY + halfH),
                    floatArrayOf(minX + quarterW * 3f + gap * 3f, minY, maxX, minY + halfH),
                    floatArrayOf(minX, minY + halfH + gap, minX + thirdW, maxY),
                    floatArrayOf(minX + thirdW + gap, minY + halfH + gap, minX + thirdW * 2f + gap, maxY),
                    floatArrayOf(minX + thirdW * 2f + gap * 2f, minY + halfH + gap, maxX, maxY),
                )
            }
        }

        // Keep every card flush to its exact grid cell so edges and gutters stay 100% aligned.
        return visible.take(rects.size).mapIndexed { idx, id ->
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

    // BatteryManager reports microamps and uses Int.MIN_VALUE for unsupported properties.
    fun currentMilliAmps(microAmps: Int): Int =
        if (microAmps == Int.MIN_VALUE) 0 else abs(microAmps) / 1000

    fun formatCurrent(ma: Int, unit: String): String {
        val absMa = abs(ma.toLong())
        return if (unit == "A") String.format(Locale.US, "%.2f A", absMa / 1000f)
        else "$absMa mA"
    }

    fun formatVoltage(mv: Int, unit: String): String {
        if (mv <= 0) return "--"
        return if (unit == "mV") "$mv mV"
        else String.format(Locale.US, "%.2f V", mv / 1000f)
    }

    fun formatBatteryTemp(tempC: Float, tempUnit: String, globalFahrenheit: Boolean): String {
        if (!tempC.isFinite()) return "--"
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

    fun forecastHour(label: String, is24h: Boolean): String {
        if (is24h) return label
        val hour = label.substringBefore(':').toIntOrNull()?.takeIf { it in 0..23 } ?: return label
        val minutes = label.substringAfter(':', "00")
        val suffix = if (hour < 12) "am" else "pm"
        val time = (hour + 11) % 12 + 1
        return if (minutes == "00") "$time$suffix" else "$time:$minutes$suffix"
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
    private val endCal = java.util.Calendar.getInstance()
    private var storedRemainingMs: Long = 25 * 60_000L
    private var startedAtMs: Long = 0L

    @Synchronized
    fun syncConfig(minutes: Int) {
        val duration = minutes.coerceIn(1, 180)
        if (duration == lastMinutes) return
        val oldTotal = lastMinutes * 60_000L
        val newTotal = duration * 60_000L
        // Preserve time already spent, including the portion before a pause.
        storedRemainingMs = if (!running && storedRemainingMs == 0L) newTotal
        else (storedRemainingMs + newTotal - oldTotal).coerceAtLeast(0L)
        lastMinutes = duration
    }

    @Synchronized
    fun toggle(nowMs: Long, config: TimerWidgetConfig) {
        val wasRunning = running
        val rem = remainingMs(nowMs, config)
        if (wasRunning) {
            storedRemainingMs = rem
            running = false
        } else {
            storedRemainingMs = if (rem <= 0L) config.durationMinutes.coerceIn(1, 180) * 60_000L else rem
            startedAtMs = nowMs
            running = true
        }
    }

    @Synchronized
    fun reset(config: TimerWidgetConfig) {
        val clamped = config.durationMinutes.coerceIn(1, 180)
        lastMinutes = clamped
        running = false
        storedRemainingMs = clamped * 60_000L
        startedAtMs = 0L
    }

    @Synchronized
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

    @Synchronized
    fun endTimeLabel(nowMs: Long, nowWallMs: Long, config: TimerWidgetConfig, is24h: Boolean = true): String {
        val total = config.durationMinutes.coerceIn(1, 180) * 60_000L
        val rem = remainingMs(nowMs, config)
        if (!running) {
            if (rem <= 0L) return "Done"
            if (rem < total) return "Paused"
        }
        endCal.timeInMillis = nowWallMs + rem
        val h = endCal.get(java.util.Calendar.HOUR_OF_DAY)
        val m = endCal.get(java.util.Calendar.MINUTE)
        return if (is24h) String.format(Locale.US, "Ends %02d:%02d", h, m)
        else {
            val h12 = ((h + 11) % 12) + 1
            val suffix = if (h < 12) "am" else "pm"
            String.format(Locale.US, "Ends %d:%02d%s", h12, m, suffix)
        }
    }

    @Synchronized
    fun progress(nowMs: Long, config: TimerWidgetConfig): Float {
        val total = (config.durationMinutes.coerceIn(1, 180) * 60_000L).toFloat()
        val left = remainingMs(nowMs, config).toFloat()
        return ((total - left) / total).coerceIn(0f, 1f)
    }

    @Synchronized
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

private class CachedAsset<T : Any>(val value: T?)
private class SkyGradientPlan(val colors: IntArray, val positions: FloatArray)

/** Reads device telemetry (with short cache TTL so 120Hz animations allocate nothing) and paints all 5 widgets. */
class RearWidgetsRenderer(private val context: Context) {

    val timerRuntime = WidgetTimerRuntime()
    private var frontClockTimer: ExternalClockTimer = ExternalClockTimer.INACTIVE
    private var localRearTimer: ExternalClockTimer = ExternalClockTimer.INACTIVE
    private var notificationAlarm: ExternalClockAlarm = ExternalClockAlarm.INACTIVE
    var localPresetMinutes: Int = 5
        private set
    private var localPresetInitialized = false
    @Volatile private var lastAlarmPollMs = -10_000L
    @Volatile private var cachedNextAlarmMs = 0L
    @Volatile private var cachedNextAlarmPkg = ""
    private val alarmRefreshing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val alarmCacheGen = java.util.concurrent.atomic.AtomicInteger(0)

    val externalClockTimer: ExternalClockTimer
        get() = resolvedTimer()

    val externalClockAlarm: ExternalClockAlarm
        get() = notificationAlarm

    fun setExternalClockTimer(state: ExternalClockTimer) {
        if (frontClockTimer.active && frontClockTimer.running && !frontClockTimer.ringing && !state.active) {
            val nowMono = SystemClock.elapsedRealtime()
            recentTimerEndWallMs = System.currentTimeMillis() + frontClockTimer.remainingMs(nowMono)
            recentTimerClearedAtMono = nowMono
            recentTimerPkg = frontClockTimer.pkg
        }
        frontClockTimer = state
        clearAlarmPollCache()
    }

    fun setExternalClockAlarm(state: ExternalClockAlarm) {
        if (state.active && (!notificationAlarm.active ||
                state.triggerWallMs != notificationAlarm.triggerWallMs ||
                state.key != notificationAlarm.key)
        ) {
            dismissedPendingAlarmWallMs = 0L
        }
        notificationAlarm = state
        clearAlarmPollCache()
    }

    fun clearAlarmPollCache() {
        alarmCacheGen.incrementAndGet()
        lastAlarmPollMs = -10_000L
        cachedNextAlarmMs = 0L
        cachedNextAlarmPkg = ""
    }

    private var recentTimerEndWallMs = 0L
    private var recentTimerClearedAtMono = 0L
    private var recentTimerPkg = ""

    private var dismissingAlarm: ExternalClockAlarm = ExternalClockAlarm.INACTIVE
    private var alarmDismissStartMs = 0L
    private var dismissingTimer: ExternalClockTimer = ExternalClockTimer.INACTIVE
    private var timerDismissStartMs = 0L

    fun triggerAlarmDismiss(alarm: ExternalClockAlarm, nowUptimeMs: Long = SystemClock.uptimeMillis()) {
        if (!alarm.ringing && alarm.triggerWallMs > 0L) dismissPendingAlarm(alarm.triggerWallMs)
        dismissingAlarm = alarm
        alarmDismissStartMs = nowUptimeMs
        notificationAlarm = ExternalClockAlarm.INACTIVE
        clearAlarmPollCache()
    }

    fun cancelExternalTimerOptimistic(config: PanelConfig, nowUptimeMs: Long = SystemClock.uptimeMillis()) {
        val cur = resolvedTimer(SystemClock.elapsedRealtime())
        if (!cur.active) return
        val nowMono = SystemClock.elapsedRealtime()
        if (cur.running && !cur.ringing) {
            recentTimerEndWallMs = System.currentTimeMillis() + cur.remainingMs(nowMono)
            recentTimerClearedAtMono = nowMono
            recentTimerPkg = cur.pkg
        }
        if (!config.effectiveWidgets.clockTimer.frame.enabled && !isLocalRearTimerActive()) {
            dismissingTimer = cur
            timerDismissStartMs = nowUptimeMs
            frontClockTimer = ExternalClockTimer.INACTIVE
            timerMorphValue = 0f
            timerMorphFrom = 0f
            timerMorphTarget = 0f
            timerMorphStartMs = 0L
        } else {
            cancelPulseAtMs = nowUptimeMs
            if (isLocalRearTimerActive()) localRearTimer = ExternalClockTimer.INACTIVE
            else frontClockTimer = ExternalClockTimer.INACTIVE
        }
        clearAlarmPollCache()
    }

    private fun alarmDismissFraction(nowUptimeMs: Long): Float {
        if (!dismissingAlarm.active || alarmDismissStartMs == 0L) return -1f
        val t = (nowUptimeMs - alarmDismissStartMs).coerceAtLeast(0L) / ALARM_DISMISS_MS.toFloat()
        if (t >= 1f) {
            dismissingAlarm = ExternalClockAlarm.INACTIVE
            alarmDismissStartMs = 0L
            return -1f
        }
        return t.coerceIn(0f, 1f)
    }

    private fun timerDismissFraction(nowUptimeMs: Long): Float {
        if (!dismissingTimer.active || timerDismissStartMs == 0L) return -1f
        val t = (nowUptimeMs - timerDismissStartMs).coerceAtLeast(0L) / ALARM_DISMISS_MS.toFloat()
        if (t >= 1f) {
            dismissingTimer = ExternalClockTimer.INACTIVE
            timerDismissStartMs = 0L
            return -1f
        }
        return t.coerceIn(0f, 1f)
    }

    fun initPresetFromConfig(config: PanelConfig) {
        if (!localPresetInitialized) {
            localPresetInitialized = true
            localPresetMinutes = config.effectiveWidgets.clockTimer.defaultMinutes.coerceIn(1, 180)
            presetPrevMinutes = localPresetMinutes
            for (i in presetChipValues.indices) {
                chipGlowAlpha[i] = if (localPresetMinutes == presetChipValues[i]) 1f else 0f
            }
        }
    }

    fun setLocalPresetMinutesValue(minutes: Int) {
        localPresetInitialized = true
        val clamped = minutes.coerceIn(1, 180)
        if (clamped != localPresetMinutes) {
            presetPrevMinutes = localPresetMinutes
            presetAnimAtMs = SystemClock.uptimeMillis()
            localPresetMinutes = clamped
        }
    }

    fun adjustLocalPresetMinutes(delta: Int, config: PanelConfig) {
        initPresetFromConfig(config)
        val now = SystemClock.uptimeMillis()
        if (delta < 0) minusPulseAtMs = now else if (delta > 0) plusPulseAtMs = now
        setLocalPresetMinutesValue(localPresetMinutes + delta)
    }

    fun startLocalRearTimer(config: PanelConfig, nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        initPresetFromConfig(config)
        startPulseAtMs = SystemClock.uptimeMillis()
        val totalMs = localPresetMinutes.coerceIn(1, 180) * 60_000L
        localRearTimer = ExternalClockTimer(
            active = true,
            running = true,
            ringing = false,
            endElapsedMs = nowElapsedMs + totalMs,
            pausedRemainingMs = totalMs,
            totalMs = totalMs,
            label = config.effectiveWidgets.clockTimer.titleText.ifBlank { "Timer" },
            alertTitle = "Time's up",
            pkg = LOCAL_REAR_TIMER_PKG,
            key = "",
        )
    }

    fun toggleLocalOrExternalTimer(nowElapsedMs: Long = SystemClock.elapsedRealtime()): ExternalClockTimer? {
        togglePulseAtMs = SystemClock.uptimeMillis()
        if (frontClockTimer.active) {
            val toggled = frontClockTimer.optimisticToggle(nowElapsedMs)
            frontClockTimer = toggled
            return toggled
        }
        if (localRearTimer.active && !localRearTimer.ringing) {
            localRearTimer = localRearTimer.optimisticToggle(nowElapsedMs)
        }
        return null
    }

    fun isLocalRearTimerActive(): Boolean = !frontClockTimer.active && localRearTimer.active

    fun dismissOrCancelLocalRearTimer() {
        cancelPulseAtMs = SystemClock.uptimeMillis()
        localRearTimer = ExternalClockTimer.INACTIVE
    }

    private var timerMorphStartMs = 0L
    private var timerMorphFrom = 0f
    private var timerMorphTarget = 0f
    private var timerMorphValue = 0f
    private var timerMorphInitialized = false

    private var runBlendStartMs = 0L
    private var runBlendFrom = 1f
    private var runBlendTarget = 1f
    private var runBlendValue = 1f
    private var runBlendInitialized = false

    private var ringBlendStartMs = 0L
    private var ringBlendFrom = 0f
    private var ringBlendTarget = 0f
    private var ringBlendValue = 0f
    private var ringBlendInitialized = false

    private var lastTimerStepNowMs = -1L
    private var presetPrevMinutes = 5
    private var presetAnimAtMs = 0L
    private var minusPulseAtMs = 0L
    private var plusPulseAtMs = 0L
    private var startPulseAtMs = 0L
    private var togglePulseAtMs = 0L
    private var cancelPulseAtMs = 0L
    private val presetChipValues = intArrayOf(1, 5, 10)
    private val chipGlowAlpha = floatArrayOf(0f, 1f, 0f)
    private var lastChipStepMs = 0L
    private var wavePhaseSec = 0f
    private var lastWavePhaseMs = 0L
    private var lastActiveTimeText = "05:00"
    private var lastTimerWasRunning = true
    private var lastTimerProgress = 0f
    private var countdownPrevStr = ""
    private var countdownCurStr = ""
    private var countdownChangeAtMs = 0L
    private var countdownWasActive = false
    private var currentPanelAspect = 1f
    private var dismissedPendingAlarmWallMs = 0L
    private val tmpDigitBounds = android.graphics.Rect()
    private val tmpColonBounds = android.graphics.Rect()

    fun dismissPendingAlarm(triggerWallMs: Long) {
        if (triggerWallMs > 0L) dismissedPendingAlarmWallMs = triggerWallMs
    }

    private fun evalEaseTween(from: Float, target: Float, startMs: Long, nowMs: Long, durMs: Float): Float {
        if (abs(from - target) < 0.001f || startMs == 0L) return target
        val t = ((nowMs - startMs).coerceAtLeast(0L) / durMs).coerceIn(0f, 1f)
        return from + (target - from) * Tween.hyperOsEaseOut(t)
    }

    private fun tapPunch(pulseAtMs: Long, nowMs: Long): Float {
        if (pulseAtMs == 0L) return 1f
        val elapsed = (nowMs - pulseAtMs).coerceAtLeast(0L)
        if (elapsed >= 200L) return 1f
        val t = elapsed / 200f
        return 1f - 0.12f * kotlin.math.sin(t * Math.PI.toFloat()) * (1f - t)
    }

    /** Advance timer morph/blend transitions once per frame before carousel slots are resolved. */
    fun stepTransitions(nowUptimeMs: Long, allowExternalOverrides: Boolean = true) {
        if (allowExternalOverrides) {
            stepTimerTransitions(resolvedTimer(), nowUptimeMs)
        }
    }

    private fun stepTimerTransitions(timer: ExternalClockTimer, nowUptimeMs: Long) {
        if (nowUptimeMs == lastTimerStepNowMs) return
        lastTimerStepNowMs = nowUptimeMs

        val wantActive = if (timer.active) 1f else 0f
        if (!timerMorphInitialized) {
            timerMorphInitialized = true
            timerMorphFrom = wantActive
            timerMorphTarget = wantActive
            timerMorphValue = wantActive
            timerMorphStartMs = 0L
        } else if (abs(wantActive - timerMorphTarget) > 0.01f) {
            timerMorphFrom = timerMorphValue
            timerMorphTarget = wantActive
            timerMorphStartMs = nowUptimeMs
        }
        timerMorphValue = evalEaseTween(timerMorphFrom, timerMorphTarget, timerMorphStartMs, nowUptimeMs, 480f)

        val wantRun = if (!timer.active || timer.running || timer.ringing) 1f else 0.42f
        if (!runBlendInitialized) {
            runBlendInitialized = true
            runBlendFrom = wantRun
            runBlendTarget = wantRun
            runBlendValue = wantRun
            runBlendStartMs = 0L
        } else if (abs(wantRun - runBlendTarget) > 0.01f) {
            runBlendFrom = runBlendValue
            runBlendTarget = wantRun
            runBlendStartMs = nowUptimeMs
        }
        runBlendValue = evalEaseTween(runBlendFrom, runBlendTarget, runBlendStartMs, nowUptimeMs, 260f)

        val wantRing = if (timer.active && timer.ringing) 1f else 0f
        if (!ringBlendInitialized) {
            ringBlendInitialized = true
            ringBlendFrom = wantRing
            ringBlendTarget = wantRing
            ringBlendValue = wantRing
            ringBlendStartMs = 0L
        } else if (abs(wantRing - ringBlendTarget) > 0.01f) {
            ringBlendFrom = ringBlendValue
            ringBlendTarget = wantRing
            ringBlendStartMs = nowUptimeMs
        }
        ringBlendValue = evalEaseTween(ringBlendFrom, ringBlendTarget, ringBlendStartMs, nowUptimeMs, 340f)

        val chipDt = if (lastChipStepMs == 0L) 0f else ((nowUptimeMs - lastChipStepMs).coerceIn(0L, 64L)) / 1000f
        lastChipStepMs = nowUptimeMs
        val chipAlphaLerp = if (chipDt > 0f) (1f - kotlin.math.exp(-chipDt * 14f)) else 1f
        for (i in presetChipValues.indices) {
            val target = if (localPresetMinutes == presetChipValues[i]) 1f else 0f
            chipGlowAlpha[i] += (target - chipGlowAlpha[i]) * chipAlphaLerp
        }

        val waveDt = if (lastWavePhaseMs == 0L) 0f else ((nowUptimeMs - lastWavePhaseMs).coerceIn(0L, 64L)) / 1000f
        lastWavePhaseMs = nowUptimeMs
        if (timerMorphValue > 0.004f && !timer.ringing) {
            val speedScale = (runBlendValue - 0.30f).coerceAtLeast(0.10f) / 0.70f
            wavePhaseSec = (wavePhaseSec + waveDt * speedScale * 0.22f) % 100f
        }

        if (timer.active && !timer.ringing) {
            lastTimerWasRunning = timer.running
            val nowEl = SystemClock.elapsedRealtime()
            val remMs = timer.remainingMs(nowEl)
            val totalSecs = kotlin.math.ceil(remMs / 1000.0).toLong().coerceAtLeast(0L)
            val newStr = formatTimerDigits(totalSecs)
            lastActiveTimeText = newStr
            if (!countdownWasActive) {
                countdownWasActive = true
                countdownPrevStr = newStr
                countdownCurStr = newStr
                countdownChangeAtMs = 0L
            } else if (newStr != countdownCurStr) {
                if (countdownCurStr.length == newStr.length) {
                    countdownPrevStr = countdownCurStr
                    countdownChangeAtMs = nowUptimeMs
                } else {
                    countdownPrevStr = newStr
                    countdownChangeAtMs = 0L
                }
                countdownCurStr = newStr
            }
        } else if (!timer.active) {
            countdownWasActive = false
            countdownPrevStr = ""
            countdownCurStr = ""
            countdownChangeAtMs = 0L
        }
    }

    fun hasActiveTimerTransitions(nowUptimeMs: Long): Boolean {
        val morphBusy = abs(timerMorphValue - timerMorphTarget) > 0.0005f
        val runBusy = abs(runBlendValue - runBlendTarget) > 0.002f
        val ringBusy = abs(ringBlendValue - ringBlendTarget) > 0.002f
        val presetBusy = presetAnimAtMs != 0L && (nowUptimeMs - presetAnimAtMs) in 0L..270L
        val countdownSlideBusy = countdownChangeAtMs != 0L && (nowUptimeMs - countdownChangeAtMs) in 0L..260L
        val dismissBusy = (dismissingAlarm.active && alarmDismissStartMs != 0L && (nowUptimeMs - alarmDismissStartMs) < ALARM_DISMISS_MS) ||
            (dismissingTimer.active && timerDismissStartMs != 0L && (nowUptimeMs - timerDismissStartMs) < ALARM_DISMISS_MS)
        val pulseBusy =
            (minusPulseAtMs != 0L && (nowUptimeMs - minusPulseAtMs) in 0L..210L) ||
                (plusPulseAtMs != 0L && (nowUptimeMs - plusPulseAtMs) in 0L..210L) ||
                (startPulseAtMs != 0L && (nowUptimeMs - startPulseAtMs) in 0L..210L) ||
                (togglePulseAtMs != 0L && (nowUptimeMs - togglePulseAtMs) in 0L..210L) ||
                (cancelPulseAtMs != 0L && (nowUptimeMs - cancelPulseAtMs) in 0L..210L)
        var chipBusy = false
        for (i in presetChipValues.indices) {
            val target = if (localPresetMinutes == presetChipValues[i]) 1f else 0f
            if (abs(chipGlowAlpha[i] - target) > 0.01f) chipBusy = true
        }
        return morphBusy || runBusy || ringBusy || presetBusy || countdownSlideBusy || dismissBusy || pulseBusy || chipBusy
    }

    /** Returns true the first frame a running local rear timer hits 0 and transitions to ringing. */
    fun tickLocalTimer(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean {
        val loc = localRearTimer
        if (loc.active && loc.running && !loc.ringing && loc.remainingMs(nowElapsedMs) <= 0L) {
            localRearTimer = loc.copy(running = false, ringing = true, pausedRemainingMs = 0L)
            return true
        }
        return false
    }

    fun isAnyRinging(config: PanelConfig, nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean =
        resolvedAlarm(config).ringing || resolvedTimer(nowElapsedMs).ringing

    fun resolvedTimer(nowElapsedMs: Long = SystemClock.elapsedRealtime()): ExternalClockTimer {
        val front = frontClockTimer
        if (front.active) {
            return if (front.running && !front.ringing && front.remainingMs(nowElapsedMs) <= 0L) {
                front.copy(running = false, ringing = true, pausedRemainingMs = 0L)
            } else {
                front
            }
        }
        val loc = localRearTimer
        if (loc.active) {
            return if (loc.running && !loc.ringing && loc.remainingMs(nowElapsedMs) <= 0L) {
                loc.copy(running = false, ringing = true, pausedRemainingMs = 0L)
            } else {
                loc
            }
        }
        return ExternalClockTimer.INACTIVE
    }

    fun resolvedAlarm(config: PanelConfig, nowWallMs: Long = System.currentTimeMillis()): ExternalClockAlarm {
        val notif = notificationAlarm
        val leadMs = config.effectiveWidgets.upcomingAlarmLeadMinutes.coerceIn(5, 120) * 60_000L
        if (notif.active) {
            if (notif.ringing) {
                dismissedPendingAlarmWallMs = 0L
                return notif
            }
            if (config.effectiveWidgets.upcomingAlarmEnabled &&
                (notif.triggerWallMs <= 0L || (notif.triggerWallMs - nowWallMs) in 0L..leadMs) &&
                !ExternalClockAlarm.isPendingSuppressed(notif.triggerWallMs, dismissedPendingAlarmWallMs, notif.ringing)
            ) {
                return notif
            }
        }
        if (!config.effectiveWidgets.upcomingAlarmEnabled) return ExternalClockAlarm.INACTIVE
        val nowMono = SystemClock.elapsedRealtime()
        fun readAlarmClock(refWallMs: Long): Pair<Long, String> {
            val am = runCatching { context.getSystemService(android.app.AlarmManager::class.java) }.getOrNull()
            val next = runCatching { am?.nextAlarmClock }.getOrNull()
            val nextPkg = next?.showIntent?.creatorPackage.orEmpty()
            val allowAlarmClock = next != null && next.triggerTime > refWallMs &&
                (ExternalClockAlarm.isRealClockPackage(nextPkg) || next.showIntent == null)
            val ms = if (allowAlarmClock) next?.triggerTime ?: 0L else 0L
            return ms to (if (ms > 0L) nextPkg else "")
        }
        if (lastAlarmPollMs < 0L) {
            val gen = alarmCacheGen.get()
            lastAlarmPollMs = nowMono
            val (ms, pkg) = readAlarmClock(nowWallMs)
            if (alarmCacheGen.get() == gen) {
                cachedNextAlarmMs = ms
                cachedNextAlarmPkg = pkg
            }
        } else if (nowMono - lastAlarmPollMs > 500L && alarmRefreshing.compareAndSet(false, true)) {
            val gen = alarmCacheGen.get()
            lastAlarmPollMs = nowMono
            runCatching {
                snapshotExecutor().execute {
                    try {
                        val (ms, pkg) = readAlarmClock(System.currentTimeMillis())
                        if (alarmCacheGen.get() == gen) {
                            cachedNextAlarmMs = ms
                            cachedNextAlarmPkg = pkg
                        }
                    } finally {
                        alarmRefreshing.set(false)
                    }
                }
            }.onFailure { alarmRefreshing.set(false) }
        }
        val trigger = cachedNextAlarmMs
        // Ignore AlarmManager.nextAlarmClock entries scheduled for a running (or just-cancelled) Timer.
        val activeTimer = resolvedTimer(nowMono)
        val timerExpectedEndWall = if (activeTimer.active && activeTimer.running && !activeTimer.ringing) {
            nowWallMs + activeTimer.remainingMs(nowMono)
        } else 0L
        val matchesRunningTimer = trigger > 0L && timerExpectedEndWall > 0L &&
            (cachedNextAlarmPkg.isEmpty() || cachedNextAlarmPkg == activeTimer.pkg) &&
            abs(trigger - timerExpectedEndWall) <= 25_000L
        val matchesJustCancelledTimer = trigger > 0L && recentTimerEndWallMs > 0L &&
            (nowMono - recentTimerClearedAtMono) in 0L..2_500L &&
            (cachedNextAlarmPkg.isEmpty() || cachedNextAlarmPkg == recentTimerPkg) &&
            abs(trigger - recentTimerEndWallMs) <= 25_000L
        if (matchesRunningTimer || matchesJustCancelledTimer) return ExternalClockAlarm.INACTIVE

        if (trigger > 0L && trigger != dismissedPendingAlarmWallMs && dismissedPendingAlarmWallMs > 0L && trigger > dismissedPendingAlarmWallMs) {
            dismissedPendingAlarmWallMs = 0L
        }
        val delta = trigger - nowWallMs
        return if (trigger > 0L && delta in 1L..leadMs &&
            !ExternalClockAlarm.isPendingSuppressed(trigger, dismissedPendingAlarmWallMs, false)
        ) {
            ExternalClockAlarm(
                active = true,
                ringing = false,
                triggerWallMs = trigger,
                label = "Alarm",
                pkg = cachedNextAlarmPkg,
            )
        } else {
            ExternalClockAlarm.INACTIVE
        }
    }

    fun hasPendingAlarmWithin(nowWallMs: Long = System.currentTimeMillis(), maxLeadMs: Long = 120 * 60_000L): Boolean {
        val notif = notificationAlarm
        if (notif.active) {
            return notif.ringing || (
                (notif.triggerWallMs <= 0L || (notif.triggerWallMs - nowWallMs) in 0L..maxLeadMs) &&
                    !ExternalClockAlarm.isPendingSuppressed(notif.triggerWallMs, dismissedPendingAlarmWallMs, notif.ringing)
                )
        }
        val trigger = cachedNextAlarmMs
        if (trigger <= nowWallMs || (trigger - nowWallMs) > maxLeadMs) return false
        val nowMono = SystemClock.elapsedRealtime()
        val activeTimer = resolvedTimer(nowMono)
        val timerExpectedEndWall = if (activeTimer.active && activeTimer.running && !activeTimer.ringing) {
            nowWallMs + activeTimer.remainingMs(nowMono)
        } else 0L
        val matchesRunningTimer = timerExpectedEndWall > 0L &&
            (cachedNextAlarmPkg.isEmpty() || cachedNextAlarmPkg == activeTimer.pkg) &&
            abs(trigger - timerExpectedEndWall) <= 25_000L
        val matchesJustCancelledTimer = recentTimerEndWallMs > 0L &&
            (nowMono - recentTimerClearedAtMono) in 0L..2_500L &&
            (cachedNextAlarmPkg.isEmpty() || cachedNextAlarmPkg == recentTimerPkg) &&
            abs(trigger - recentTimerEndWallMs) <= 25_000L
        if (matchesRunningTimer || matchesJustCancelledTimer) return false
        return !ExternalClockAlarm.isPendingSuppressed(trigger, dismissedPendingAlarmWallMs, false)
    }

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
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rippleMatrix = android.graphics.Matrix()
    private var rippleShaderSrc: android.graphics.Bitmap? = null
    private var rippleShader: android.graphics.BitmapShader? = null
    private var lastSkyKey = 0L
    private var lastSkyY = Float.NaN
    private var lastSkyH = Float.NaN
    private var lastSkyShader: LinearGradient? = null
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val skyBitmapCache = HashMap<Int, CachedAsset<android.graphics.Bitmap>>()
    private val timerAssetCache = HashMap<String, CachedAsset<android.graphics.Bitmap>>()
    private val alarmAssetCache = HashMap<String, CachedAsset<android.graphics.Bitmap>>()
    private val skyCalendar: java.util.Calendar = java.util.Calendar.getInstance()
    private val skyGradientPlans = HashMap<Int, SkyGradientPlan>()
    private val skyScaledColors = IntArray(5)
    private val skyStars = arrayOfNulls<android.graphics.Bitmap>(3)
    private val dstRect = RectF()
    private var activeFace: PanelType.Face? = null
    private var activeFallbackTypeface: Typeface? = null
    private var activeBold = false
    private var cachedToday: LocalDate = LocalDate.now()
    private var cachedTodayMs: Long = 0L

    private fun timerAsset(name: String): android.graphics.Bitmap? {
        timerAssetCache[name]?.let { return it.value }
        val decoded = runCatching {
            context.assets.open("xiaomi_timer/$name").use { stream ->
                android.graphics.BitmapFactory.decodeStream(stream)
            }
        }.getOrNull()
        timerAssetCache[name] = CachedAsset<android.graphics.Bitmap>(decoded)
        return decoded
    }

    private fun alarmAsset(name: String): android.graphics.Bitmap? {
        alarmAssetCache[name]?.let { return it.value }
        val decoded = runCatching {
            context.assets.open("xiaomi_alarm/$name").use { stream ->
                android.graphics.BitmapFactory.decodeStream(stream)
            }
        }.getOrNull()
        alarmAssetCache[name] = CachedAsset<android.graphics.Bitmap>(decoded)
        return decoded
    }

    private fun skyBitmap(resId: Int): android.graphics.Bitmap? {
        skyBitmapCache[resId]?.let { return it.value }
        val decoded = runCatching { android.graphics.BitmapFactory.decodeResource(context.resources, resId) }.getOrNull()
        skyBitmapCache[resId] = CachedAsset<android.graphics.Bitmap>(decoded)
        return decoded
    }

    private fun todayCached(@Suppress("UNUSED_PARAMETER") nowMs: Long): LocalDate {
        val wall = System.currentTimeMillis()
        if (cachedTodayMs == 0L || wall < cachedTodayMs || wall - cachedTodayMs > 1_000L) {
            cachedTodayMs = wall
            val today = LocalDate.now()
            if (today != cachedToday) cachedToday = today
        }
        return cachedToday
    }

    private var forceWeatherMiSans = false
    private var activeMiSans = false
    private var last24hCheckMs = Long.MIN_VALUE
    private var cachedPhone24h = true
    private fun isPhone24h(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - last24hCheckMs > 5_000L || last24hCheckMs == Long.MIN_VALUE) {
            last24hCheckMs = now
            cachedPhone24h = android.text.format.DateFormat.is24HourFormat(context)
        }
        return cachedPhone24h
    }
    private val xiaomiWeatherFontFile: java.io.File? by lazy {
        listOf("/system/fonts/MiSansLatinVF.ttf", "/system/fonts/MiSansVF.ttf")
            .map { java.io.File(it) }
            .firstOrNull { it.exists() }
    }
    private val xiaomiWeatherRegular: Typeface? by lazy {
        val f = xiaomiWeatherFontFile ?: return@lazy null
        runCatching {
            Typeface.Builder(f).setFontVariationSettings("'wght' 440").build()
        }.getOrElse { runCatching { Typeface.createFromFile(f) }.getOrNull() }
    }
    private val xiaomiWeatherBold: Typeface? by lazy {
        val f = xiaomiWeatherFontFile ?: return@lazy null
        runCatching {
            Typeface.Builder(f).setFontVariationSettings("'wght' 530").build()
        }.getOrElse { xiaomiWeatherRegular }
    }
    private val fallbackTypefaceCache = HashMap<Pair<Typeface?, Boolean>, Typeface>(8)
    private fun cachedFallbackTypeface(fallback: Typeface?, bold: Boolean): Typeface {
        if (fallbackTypefaceCache.size > 32) fallbackTypefaceCache.clear()
        return fallbackTypefaceCache.getOrPut(fallback to bold) {
            Typeface.create(fallback, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun applyFont(face: PanelType.Face?, fallback: Typeface?, bold: Boolean) {
        if (forceWeatherMiSans) {
            if (activeMiSans && bold == activeBold) return
            val target = if (bold) xiaomiWeatherBold else xiaomiWeatherRegular
            textPaint.fontVariationSettings = null
            textPaint.typeface = target ?: cachedFallbackTypeface(Typeface.SANS_SERIF, bold)
            activeMiSans = true
            activeFace = null
            activeFallbackTypeface = textPaint.typeface
            activeBold = bold
            return
        }
        activeMiSans = false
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
                textPaint.typeface = cachedFallbackTypeface(fallback, bold)
                activeFace = null
                activeFallbackTypeface = fallback
                activeBold = bold
            }
        }
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pulseShader: LinearGradient? = null
    private var pulseShaderAlpha = -1
    private val pulseMatrix = android.graphics.Matrix()
    private val weatherFmtDate = java.util.Date()
    private var weatherFmtLocale: Locale? = null
    private var weatherFmtTz: String? = null
    private var weatherFmt24: java.text.SimpleDateFormat? = null
    private var weatherFmt12: java.text.SimpleDateFormat? = null

    private fun weatherClockString(is24h: Boolean): String {
        val loc = Locale.getDefault()
        val tz = java.util.TimeZone.getDefault().id
        if (weatherFmtLocale != loc || weatherFmtTz != tz) {
            weatherFmtLocale = loc
            weatherFmtTz = tz
            weatherFmt24 = java.text.SimpleDateFormat("HH:mm", loc)
            weatherFmt12 = java.text.SimpleDateFormat("h:mm", loc)
        }
        weatherFmtDate.time = System.currentTimeMillis()
        return (if (is24h) weatherFmt24 else weatherFmt12)!!.format(weatherFmtDate)
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glyphPath = Path()
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    val timerToggleBounds = RectF()
    val timerResetBounds = RectF()
    val weatherClockPillBounds = RectF()
    val extTimerToggleBounds = RectF()
    val extTimerResetBounds = RectF()
    val extAlarmSnoozeBounds = RectF()
    val extAlarmDismissBounds = RectF()
    val localMinusBounds = RectF()
    val localPlusBounds = RectF()
    val localStartBounds = RectF()
    val localPreset1Bounds = RectF()
    val localPreset2Bounds = RectF()
    val localPreset3Bounds = RectF()
    val noteCounterBounds = RectF()
    var noteTapCount: Int = 0
        private set

    fun incrementNoteCounter() {
        noteTapCount++
    }

    fun resetNoteCounter() {
        noteTapCount = 0
    }

    @Volatile private var lastChargeSampleMs = -10_000L
    @Volatile private var cachedCharge = ChargingSnapshot(-1, false, 0f, 0, 0, Float.NaN, "Unknown", "Unknown")
    @Volatile private var lastSysSampleMs = -10_000L
    @Volatile private var cachedSys = SystemSnapshot(6.2f, 16f, 39, 184f, 512f, 64, 51_840_000L, 9.8f, 8, 2.6f, 120, "16")
    private val chargeRefreshing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val sysRefreshing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val snapshotWorkerLock = Any()
    @Volatile private var snapshotWorker: java.util.concurrent.ExecutorService? = null

    private fun snapshotExecutor(): java.util.concurrent.ExecutorService {
        snapshotWorker?.let { return it }
        synchronized(snapshotWorkerLock) {
            snapshotWorker?.let { return it }
            val created = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "rear-widget-snap").apply { isDaemon = true }
            }
            snapshotWorker = created
            return created
        }
    }

    /** Shuts down the snapshot worker; a later snapshot request recreates it after reattach. */
    fun release() {
        val worker = synchronized(snapshotWorkerLock) {
            val current = snapshotWorker
            snapshotWorker = null
            current
        }
        worker?.shutdownNow()
        alarmRefreshing.set(false)
        chargeRefreshing.set(false)
        sysRefreshing.set(false)
    }

    private val xiaomiWeatherCache = HashMap<Int, CachedAsset<Drawable>>()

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
        xiaomiWeatherCache[resId]?.let { return it.value }
        val drawable = runCatching { ContextCompat.getDrawable(context, resId)?.mutate() }.getOrNull()
        xiaomiWeatherCache[resId] = CachedAsset<Drawable>(drawable)
        return drawable
    }

    fun chargingSnapshot(@Suppress("UNUSED_PARAMETER") nowMs: Long = SystemClock.elapsedRealtime()): ChargingSnapshot {
        val tickMs = SystemClock.elapsedRealtime()
        if (lastChargeSampleMs < 0L) {
            lastChargeSampleMs = tickMs
            cachedCharge = readChargingSnapshot()
            return cachedCharge
        }
        if (tickMs - lastChargeSampleMs > 900L && chargeRefreshing.compareAndSet(false, true)) {
            lastChargeSampleMs = tickMs
            runCatching {
                snapshotExecutor().execute {
                    try {
                        cachedCharge = readChargingSnapshot()
                    } finally {
                        chargeRefreshing.set(false)
                    }
                }
            }.onFailure { chargeRefreshing.set(false) }
        }
        return cachedCharge
    }

    fun systemSnapshot(@Suppress("UNUSED_PARAMETER") nowMs: Long = SystemClock.elapsedRealtime()): SystemSnapshot {
        val tickMs = SystemClock.elapsedRealtime()
        if (lastSysSampleMs < 0L) {
            lastSysSampleMs = tickMs
            cachedSys = readSystemSnapshot()
            return cachedSys
        }
        if (tickMs - lastSysSampleMs > 1900L && sysRefreshing.compareAndSet(false, true)) {
            lastSysSampleMs = tickMs
            runCatching {
                snapshotExecutor().execute {
                    try {
                        cachedSys = readSystemSnapshot()
                    } finally {
                        sysRefreshing.set(false)
                    }
                }
            }.onFailure { sysRefreshing.set(false) }
        }
        return cachedSys
    }

    private fun readChargingSnapshot(): ChargingSnapshot = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
        val pluggedInt = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val plugged = pluggedInt != 0
        val mv = (intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0).coerceAtLeast(0)
        val tempC = if (intent?.hasExtra(BatteryManager.EXTRA_TEMPERATURE) == true) {
            intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        } else Float.NaN
        val bm = context.getSystemService(BatteryManager::class.java)
        val rawCurrent = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        val ma = WidgetFormatters.currentMilliAmps(rawCurrent)
        val watts = if (mv > 0 && ma > 0) ma.toFloat() * mv / 1_000_000f else 0f
        val statusInt = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val statusLabel = when {
            intent == null -> "Unknown"
            statusInt == BatteryManager.BATTERY_STATUS_NOT_CHARGING && plugged -> "Not charging"
            statusInt == BatteryManager.BATTERY_STATUS_FULL -> "Full"
            pluggedInt == BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
            pluggedInt == BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            pluggedInt == BatteryManager.BATTERY_PLUGGED_AC -> if (watts >= 18f) "Fast AC" else "AC"
            plugged -> "Charging"
            else -> "Discharging"
        }
        val healthLabel = when (intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)) {
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Warm"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Weak"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Overvolt"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Failure"
            else -> "Unknown"
        }
        val capUah = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: 0
        val capMah = capUah.coerceAtLeast(0) / 1000
        val etaMs = if (plugged && android.os.Build.VERSION.SDK_INT >= 28) {
            runCatching { bm?.computeChargeTimeRemaining() ?: -1L }.getOrDefault(-1L)
        } else -1L
        val etaMin = if (etaMs > 0L) (etaMs / 60_000L).toInt().coerceAtLeast(1) else -1
        val cycles = if (android.os.Build.VERSION.SDK_INT >= 34) {
            intent?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, 0)?.coerceAtLeast(0) ?: 0
        } else 0
        val tech = intent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY).orEmpty()
        ChargingSnapshot(pct, plugged, watts, ma, mv, tempC, statusLabel, healthLabel, capMah, etaMin, cycles, tech)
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
            context.display?.refreshRate?.roundToInt() ?: 0
        }.getOrDefault(0)
        val osVer = android.os.Build.VERSION.RELEASE.orEmpty().ifEmpty { "--" }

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
        skyCalendar.timeInMillis = System.currentTimeMillis()
        val hour = skyCalendar.get(java.util.Calendar.HOUR_OF_DAY)
        val minute = skyCalendar.get(java.util.Calendar.MINUTE)
        val cond = reading?.condition ?: if (hour in 6..19) Condition.CLEAR_DAY else Condition.CLEAR_NIGHT
        val isDay = reading?.isDay ?: (cond != Condition.CLEAR_NIGHT && hour in 6..19)
        val slot = xiaomiTimeSlot(hour, minute, isDay)

        val plan = xiaomiSkyGradient(cond, isDay, slot)
        val colors5 = plan.colors
        val poses5 = plan.positions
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
            for (idx in 0 until 5) skyScaledColors[idx] = scaleRgb(colors5[idx], skyFade)
            lastSkyShader = LinearGradient(
                left, top, left, top + height,
                skyScaledColors, poses5, Shader.TileMode.CLAMP,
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
                skyStars[0] = skyBitmap(R.drawable.xiaomi_sky_star_1)
                skyStars[1] = skyBitmap(R.drawable.xiaomi_sky_star_2)
                skyStars[2] = skyBitmap(R.drawable.xiaomi_sky_star_3)
                val baseUnit = minOf(width, height) / 150f
                for (i in 0 until 26) {
                    val bmp = skyStars[i % 3] ?: continue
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
    private fun xiaomiSkyGradient(cond: Condition, isDay: Boolean, slot: Int): SkyGradientPlan {
        val s = slot.coerceIn(0, 15)
        val key = (cond.ordinal shl 6) or ((if (isDay) 1 else 0) shl 5) or s
        skyGradientPlans[key]?.let { return it }
        val plan = when (cond) {
            Condition.CLEAR_DAY, Condition.CLEAR_NIGHT, Condition.PARTLY -> {
                val clearSlot = if (cond == Condition.CLEAR_NIGHT) 0 else s
                SkyGradientPlan(
                    intArrayOf(
                        XIAOMI_CLEAR_TOP[clearSlot],
                        XIAOMI_CLEAR_MID1[clearSlot],
                        XIAOMI_CLEAR_MID2[clearSlot],
                        XIAOMI_CLEAR_MID3[clearSlot],
                        XIAOMI_CLEAR_BOT[clearSlot],
                    ),
                    floatArrayOf(0f, XIAOMI_CLEAR_P1[clearSlot], XIAOMI_CLEAR_P2[clearSlot], XIAOMI_CLEAR_P3[clearSlot], 1f),
                )
            }
            Condition.OVERCAST -> if (isDay) {
                SkyGradientPlan(
                    intArrayOf(0xFF3E5382.toInt(), 0xFF475E8B.toInt(), 0xFF576D95.toInt(), 0xFF657899.toInt(), 0xFF7D8794.toInt()),
                    floatArrayOf(0f, 0.3201f, 0.5901f, 0.8001f, 1f),
                )
            } else {
                SkyGradientPlan(
                    intArrayOf(0xFF0A0D1F.toInt(), 0xFF111428.toInt(), 0xFF181D38.toInt(), 0xFF21284A.toInt(), 0xFF373E60.toInt()),
                    floatArrayOf(0f, 0.2101f, 0.4201f, 0.6301f, 1f),
                )
            }
            Condition.FOG, Condition.DRIZZLE, Condition.RAIN, Condition.SHOWERS, Condition.THUNDER -> if (isDay && cond != Condition.THUNDER) {
                SkyGradientPlan(
                    intArrayOf(0xFF496285.toInt(), 0xFF546D89.toInt(), 0xFF60788D.toInt(), 0xFF6E8591.toInt(), 0xFF809596.toInt()),
                    floatArrayOf(0f, 0.2301f, 0.4601f, 0.7101f, 1f),
                )
            } else {
                SkyGradientPlan(
                    intArrayOf(0xFF0A0D1F.toInt(), 0xFF111428.toInt(), 0xFF181D38.toInt(), 0xFF21284A.toInt(), 0xFF373E60.toInt()),
                    floatArrayOf(0f, 0.2101f, 0.4201f, 0.6301f, 1f),
                )
            }
            Condition.SNOW -> if (isDay) {
                SkyGradientPlan(
                    intArrayOf(0xFF415296.toInt(), 0xFF5968AA.toInt(), 0xFF6D7CBF.toInt(), 0xFF99A0D2.toInt(), 0xFFC4C2E6.toInt()),
                    floatArrayOf(0f, 0.1901f, 0.4001f, 0.6901f, 1f),
                )
            } else {
                SkyGradientPlan(
                    intArrayOf(0xFF252B42.toInt(), 0xFF2B3049.toInt(), 0xFF353A53.toInt(), 0xFF40455B.toInt(), 0xFF545260.toInt()),
                    floatArrayOf(0f, 0.3201f, 0.5901f, 0.8001f, 1f),
                )
            }
        }
        skyGradientPlans[key] = plan
        return plan
    }

    companion object {
        const val CAROUSEL_GAP = 24f
        const val ALARM_SLOT_KEY = "ALARM"
        const val LOCAL_REAR_TIMER_PKG = "local.rear.timer"
        private const val ALARM_DISMISS_MS = 380L
        private const val XIAOMI_BTN_PAUSE = 0
        private const val XIAOMI_BTN_PLAY = 1
        private const val XIAOMI_BTN_CLOSE = 2
        private const val XIAOMI_BTN_MINUS = 3
        private const val XIAOMI_BTN_PLUS = 4
        private const val XIAOMI_BTN_SNOOZE = 5
        private const val XIAOMI_BTN_STOP = 6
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

    /** Ordered slot keys currently shown in the fullscreen carousel (prepending transient ALARM when ringing or within lead window). */
    fun carouselSlotKeys(config: PanelConfig, nowMs: Long, allowExternalOverrides: Boolean = true): List<String> {
        val charge = chargingSnapshot(nowMs)
        val extActive = allowExternalOverrides &&
            (resolvedTimer().active || (config.effectiveWidgets.clockTimer.frame.enabled && timerMorphValue > 0.004f))
        val alarmActive = allowExternalOverrides && resolvedAlarm(config).active
        val ids = WidgetLayout.visibleIds(config.effectiveWidgets, charge.plugged, extActive)
        return (if (alarmActive) listOf(ALARM_SLOT_KEY) else emptyList()) + ids.map { it.name }
    }

    /** Report whether the animated Weather backdrop is currently visible on the fullscreen widgets page. */
    fun isWeatherBackdropVisible(config: PanelConfig, nowMs: Long, carouselFloat: Float): Boolean {
        if (!config.effectiveWidgets.fullscreen || !config.effectiveWidgets.fullscreenWeatherBg) return false
        val slots = carouselSlotKeys(config, nowMs)
        val weatherIdx = slots.indexOf(WidgetId.WEATHER.name)
        if (weatherIdx < 0) return false
        return if (config.effectiveWidgets.fullscreenCarousel) {
            abs(weatherIdx - carouselFloat) * (Panel.WIDTH + CAROUSEL_GAP) < Panel.WIDTH
        } else {
            true
        }
    }

    /** Report whether the Xiaomi live timer wave backdrop is currently visible on the widgets page. */
    fun isExternalTimerBackdropVisible(config: PanelConfig, nowMs: Long, carouselFloat: Float): Boolean {
        val timer = resolvedTimer()
        if (!timer.active && timerMorphValue <= 0.004f) return false
        if (timer.active && !timer.running && !timer.ringing && timerMorphValue >= 0.996f && abs(runBlendValue - runBlendTarget) <= 0.002f) {
            return false
        }
        val slots = carouselSlotKeys(config, nowMs)
        val idx = slots.indexOf(WidgetId.CLOCK_TIMER.name)
        if (idx < 0) return false
        return if (config.effectiveWidgets.fullscreen && config.effectiveWidgets.fullscreenCarousel) {
            abs(idx - carouselFloat) * (Panel.WIDTH + CAROUSEL_GAP) < Panel.WIDTH
        } else {
            true
        }
    }

    /**
     * Draw the Fullscreen Widgets page base backdrop (`fullscreenBgColor`), and apply the dynamic
     * animated Weather / Xiaomi Timer / Alarm sky cleanly per slot.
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
        allowExternalOverrides: Boolean = true,
        fitnessTypeface: Typeface? = null,
        leftInset: Float = 0f,
        topInset: Float = 0f,
        bottomInset: Float = 0f,
        drawWeatherSky: Boolean = false,
        contentAlpha: Float = 1f,
    ) {
        val baseBg = config.effectiveWidgets.fullscreenBgColor
        val hasCustomBg = (baseBg and 0x00FFFFFF) != 0
        val scaledBase = scaleRgb(baseBg, 1f - fadeToBlack.coerceIn(0f, 1f))
        val charge = chargingSnapshot(nowMs)
        val timer = if (allowExternalOverrides) resolvedTimer() else ExternalClockTimer.INACTIVE
        if (allowExternalOverrides) stepTimerTransitions(timer, nowMs)
        val extActive = timer.active || (config.effectiveWidgets.clockTimer.frame.enabled && timerMorphValue > 0.004f)
        val extBackdropOn = allowExternalOverrides && (extActive || timerMorphValue > 0.004f)
        val alarm = if (allowExternalOverrides) resolvedAlarm(config) else ExternalClockAlarm.INACTIVE
        val visible = WidgetLayout.visibleIds(config.effectiveWidgets, charge.plugged, extActive)

        if (config.effectiveWidgets.fullscreenCarousel && (visible.isNotEmpty() || alarm.active)) {
            val slots = carouselSlotKeys(config, nowMs, allowExternalOverrides)
            val slideSpan = panelW + CAROUSEL_GAP
            val r = screenCornerRadius.coerceAtLeast(0f)
            slots.forEachIndexed { idx, slotKey ->
                val delta = idx - carouselFloat
                if (abs(delta) * slideSpan >= panelW) return@forEachIndexed
                val slideX = delta * slideSpan
                rectTmp.set(slideX, topOffset, slideX + panelW, topOffset + panelH)
                canvas.save()
                if (r > 0.5f) {
                    glyphPath.rewind()
                    glyphPath.addRoundRect(rectTmp, r, r, Path.Direction.CW)
                    canvas.clipPath(glyphPath)
                }
                when {
                    slotKey == ALARM_SLOT_KEY -> drawXiaomiAlarmBackdrop(
                        canvas = canvas,
                        left = slideX,
                        top = topOffset,
                        width = panelW,
                        height = panelH,
                        theme = config.theme,
                        palette = config.materialYouColors,
                        ringing = alarm.ringing,
                        alpha = 1f,
                        aodBlend = fadeToBlack,
                    )
                    slotKey == WidgetId.WEATHER.name && drawWeatherSky && config.effectiveWidgets.fullscreenWeatherBg && fadeToBlack < 0.996f ->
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
                    slotKey == WidgetId.CLOCK_TIMER.name && extBackdropOn ->
                        drawXiaomiTimerBackdrop(
                            canvas = canvas,
                            left = slideX,
                            top = topOffset,
                            width = panelW,
                            height = panelH,
                            timer = timer,
                            theme = config.theme,
                            palette = config.materialYouColors,
                            alpha = 1f,
                            aodBlend = fadeToBlack,
                            nowMs = nowMs,
                        )
                    slotKey == WidgetId.FITNESS.name -> {
                        canvas.save()
                        canvas.translate(slideX, topOffset)
                        fitnessRenderer.drawMiFitnessScreen(
                            canvas = canvas,
                            config = config.copy(fitnessColorPreset = config.effectiveWidgets.fitness.colorPreset),
                            typeface = fitnessTypeface,
                            cornerRadius = r,
                            is24h = !config.twelveHour(isPhone24h()),
                            fadeToBlack = fadeToBlack,
                            leftInset = leftInset,
                            topInset = topInset,
                            bottomInset = bottomInset,
                            fitnessCfg = config.effectiveWidgets.fitness,
                            drawBackground = true,
                            contentAlpha = contentAlpha,
                        )
                        canvas.restore()
                    }
                    hasCustomBg && fadeToBlack < 0.996f -> {
                        val tintA = (0.36f * (1f - fadeToBlack) * contentAlpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
                        if (tintA > 0) {
                            cardFillPaint.color = (scaledBase and 0x00FFFFFF) or (tintA shl 24)
                            canvas.drawRect(rectTmp, cardFillPaint)
                        }
                    }
                }
                canvas.restore()
            }
            return
        }

        if (alarm.ringing) {
            drawXiaomiAlarmBackdrop(
                canvas = canvas,
                left = 0f,
                top = topOffset,
                width = panelW,
                height = panelH,
                theme = config.theme,
                palette = config.materialYouColors,
                ringing = true,
                alpha = 1f,
                aodBlend = fadeToBlack,
            )
            return
        }

        if (hasCustomBg && fadeToBlack < 0.996f) {
            val tintA = (0.36f * (1f - fadeToBlack) * contentAlpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
            if (tintA > 0) {
                cardFillPaint.color = (scaledBase and 0x00FFFFFF) or (tintA shl 24)
                canvas.drawRect(0f, topOffset, panelW, topOffset + panelH, cardFillPaint)
            }
        }

        val slots = WidgetLayout.resolveFullscreenSlots(config.effectiveWidgets, charge.plugged, leftInset, topInset, bottomInset, externalTimerActive = extActive)
        if (extBackdropOn && visible.contains(WidgetId.CLOCK_TIMER)) {
            val timerBox = slots.firstOrNull { it.id == WidgetId.CLOCK_TIMER }
            if (timerBox != null) {
                val radius = config.effectiveWidgets.clockTimer.frame.cornerRadius.coerceIn(4f, 36f)
                glyphPath.rewind()
                rectTmp.set(timerBox.left, topOffset + timerBox.top, timerBox.right, topOffset + timerBox.bottom)
                glyphPath.addRoundRect(rectTmp, radius, radius, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(glyphPath)
                drawXiaomiTimerBackdrop(
                    canvas = canvas,
                    left = timerBox.left,
                    top = topOffset + timerBox.top,
                    width = timerBox.width,
                    height = timerBox.height,
                    timer = timer,
                    theme = config.theme,
                    palette = config.materialYouColors,
                    alpha = 1f,
                    aodBlend = fadeToBlack,
                    nowMs = nowMs,
                )
                canvas.restore()
            }
        }

        if (!drawWeatherSky || !config.effectiveWidgets.fullscreenWeatherBg || fadeToBlack >= 0.996f) return
        if (!visible.contains(WidgetId.WEATHER)) return

        val weatherBox = slots.firstOrNull { it.id == WidgetId.WEATHER } ?: return
        val radius = config.effectiveWidgets.weather.frame.cornerRadius.coerceIn(4f, 36f)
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
        return WidgetLayout.resolveSlots(config.effectiveWidgets, charge.plugged, config.analogClock, externalTimerActive = resolvedTimer().active)
    }

    fun hasActiveWidgets(config: PanelConfig, nowMs: Long, aodBlend: Float): Boolean {
        if (config.effectiveWidgets.fullscreen) return true
        val extActive = resolvedTimer().active
        val alarmActive = resolvedAlarm(config).active
        if (!config.effectiveWidgets.anyEnabled() && !extActive && !alarmActive) return false
        val charge = chargingSnapshot(nowMs)
        val boxes = WidgetLayout.resolveSlots(config.effectiveWidgets, charge.plugged, config.analogClock, externalTimerActive = extActive)
        return alarmActive || boxes.any { box ->
            val frame = WidgetLayout.frameFor(box.id, config.effectiveWidgets)
            (box.id == WidgetId.CLOCK_TIMER && extActive) || frame.showOnAod || aodBlend < 0.996f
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
        leftInset: Float = 0f,
        topInset: Float = 0f,
        bottomInset: Float = 0f,
        panelAspect: Float = 1f,
        allowExternalOverrides: Boolean = true,
        faceResolver: ((com.newrearui.launcher.data.PanelFont?) -> PanelType.Face?)? = null,
        recordTouchBounds: Boolean = true,
        preserveWeatherPillBounds: Boolean = false,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
    ) {
        currentPanelAspect = panelAspect.takeIf { it > 0.05f } ?: 1f
        initPresetFromConfig(config)
        if (recordTouchBounds) {
            timerToggleBounds.setEmpty()
            timerResetBounds.setEmpty()
            if (!preserveWeatherPillBounds) weatherClockPillBounds.setEmpty()
            extTimerToggleBounds.setEmpty()
            extTimerResetBounds.setEmpty()
            extAlarmSnoozeBounds.setEmpty()
            extAlarmDismissBounds.setEmpty()
            localMinusBounds.setEmpty()
            localPlusBounds.setEmpty()
            localStartBounds.setEmpty()
            localPreset1Bounds.setEmpty()
            localPreset2Bounds.setEmpty()
            localPreset3Bounds.setEmpty()
            noteCounterBounds.setEmpty()
        }
        if (pageAlpha <= 0.004f) return
        val timer = if (allowExternalOverrides) resolvedTimer() else ExternalClockTimer.INACTIVE
        if (allowExternalOverrides) stepTimerTransitions(timer, nowMs)
        val extActive = timer.active
        val alarm = if (allowExternalOverrides) resolvedAlarm(config) else ExternalClockAlarm.INACTIVE
        if (!fullscreen && !config.effectiveWidgets.anyEnabled() && !extActive && !alarm.active && timerMorphValue <= 0.004f) return

        val charge = chargingSnapshot(nowMs)
        val carouselMode = fullscreen && config.effectiveWidgets.fullscreenCarousel
        if (carouselMode) {
            drawCarouselWidgets(canvas, config, charge, alarm, timer, face, typeface, weather, pageAlpha, aodBlend, nowMs, carouselFloat, screenCornerRadius, leftInset, topInset, bottomInset, faceResolver, recordTouchBounds, drawGlassBackground)
            return
        }

        val is24h = !config.twelveHour(isPhone24h())
        if (fullscreen && (alarm.ringing || (alarm.active && !config.effectiveWidgets.fullscreenCarousel))) {
            val heroBox = WidgetLayout.carouselHeroBox(WidgetId.CLOCK_TIMER, WidgetFrame(), hasMultiple = false, leftInset, topInset, bottomInset, maximize = true)
            if (!alarm.ringing) {
                drawXiaomiAlarmBackdrop(canvas, 0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), config.theme, config.materialYouColors, false, pageAlpha, aodBlend)
            }
            drawExternalXiaomiAlarmWidget(canvas, alarm, config.theme, config.materialYouColors, is24h, pageAlpha, aodBlend, heroBox.left + 6f, heroBox.top + 6f, heroBox.right - 6f, heroBox.bottom - 6f, recordTouchBounds = recordTouchBounds, drawGlassBackground = drawGlassBackground)
            return
        }

        val boxes = if (fullscreen) {
            WidgetLayout.resolveFullscreenSlots(config.effectiveWidgets, charge.plugged, leftInset, topInset, bottomInset, externalTimerActive = extActive)
        } else {
            WidgetLayout.resolveSlots(config.effectiveWidgets, charge.plugged, config.analogClock, topClearance = topClearance, externalTimerActive = extActive)
        }
        val baseBoxes = if (fullscreen && (leftInset > 0f || topInset > 0f || bottomInset > 0f)) {
            WidgetLayout.resolveFullscreenSlots(config.effectiveWidgets, charge.plugged, 0f, 0f, 0f, externalTimerActive = extActive)
        } else {
            emptyList()
        }
        if (boxes.isEmpty()) {
            if (fullscreen) {
                if (alarm.active) {
                    val heroBox = WidgetLayout.carouselHeroBox(WidgetId.CLOCK_TIMER, WidgetFrame(), hasMultiple = false, leftInset, topInset, bottomInset, maximize = true)
                    drawXiaomiAlarmBackdrop(canvas, 0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat(), config.theme, config.materialYouColors, alarm.ringing, pageAlpha, aodBlend)
                    drawExternalXiaomiAlarmWidget(canvas, alarm, config.theme, config.materialYouColors, is24h, pageAlpha, aodBlend, heroBox.left + 6f, heroBox.top + 6f, heroBox.right - 6f, heroBox.bottom - 6f, recordTouchBounds = recordTouchBounds, drawGlassBackground = drawGlassBackground)
                } else {
                    drawEmptyFullscreenHint(canvas, face, typeface, pageAlpha, aodBlend)
                }
            }
            return
        }

        val fahrenheit = config.temperatureUnit == TemperatureUnit.FAHRENHEIT

        for (box in boxes) {
            val baseBox = baseBoxes.firstOrNull { it.id == box.id }
            drawSingleBox(canvas, box, baseBox, config, charge, timer, face, typeface, weather, pageAlpha, aodBlend, nowMs, fullscreen, fahrenheit, recordTouchBounds = recordTouchBounds, faceResolver = faceResolver, drawGlassBackground = drawGlassBackground)
        }
    }

    private fun drawCarouselWidgets(
        canvas: Canvas,
        config: PanelConfig,
        charge: ChargingSnapshot,
        alarm: ExternalClockAlarm,
        timer: ExternalClockTimer,
        face: PanelType.Face?,
        typeface: Typeface?,
        weather: WeatherReading?,
        pageAlpha: Float,
        aodBlend: Float,
        nowMs: Long,
        carouselFloat: Float,
        screenCornerRadius: Float,
        leftInset: Float,
        topInset: Float,
        bottomInset: Float,
        faceResolver: ((com.newrearui.launcher.data.PanelFont?) -> PanelType.Face?)? = null,
        recordTouchBounds: Boolean = true,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
    ) {
        val visible = WidgetLayout.visibleIds(config.effectiveWidgets, charge.plugged, timer.active || (config.effectiveWidgets.clockTimer.frame.enabled && timerMorphValue > 0.004f))
        val dismissAlarmFrac = if (!alarm.active) alarmDismissFraction(nowMs) else -1f
        val dismissTimerFrac = if (!timer.active) timerDismissFraction(nowMs) else -1f
        val totalSlots = (if (alarm.active) 1 else 0) + visible.size
        if (totalSlots == 0 && dismissAlarmFrac < 0f && dismissTimerFrac < 0f) {
            drawEmptyFullscreenHint(canvas, face, typeface, pageAlpha, aodBlend)
            return
        }
        val fahrenheit = config.temperatureUnit == TemperatureUnit.FAHRENHEIT
        val hasMultiple = totalSlots > 1
        val panelW = Panel.WIDTH.toFloat()
        val panelH = Panel.HEIGHT.toFloat()
        val slideSpan = panelW + CAROUSEL_GAP
        val r = screenCornerRadius.coerceAtLeast(0f)
        val is24h = !config.twelveHour(isPhone24h())

        val slotList: List<WidgetId?> = (if (alarm.active) listOf<WidgetId?>(null) else emptyList()) + visible
        slotList.forEachIndexed { idx, idOrAlarm ->
            val delta = idx - carouselFloat
            if (abs(delta) * slideSpan >= panelW) return@forEachIndexed
            val slideX = delta * slideSpan
            rectTmp.set(slideX, 0f, slideX + panelW, panelH)
            glyphPath.rewind()
            glyphPath.addRoundRect(rectTmp, r, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(glyphPath)
            canvas.translate(slideX, 0f)
            var slotAlpha = pageAlpha
            if (idx == 0 && (dismissAlarmFrac >= 0f || dismissTimerFrac >= 0f)) {
                val f = maxOf(dismissAlarmFrac, dismissTimerFrac).coerceIn(0f, 1f)
                val revE = Tween.hyperOsEaseOut(f)
                val s = 0.94f + 0.06f * revE
                val pivX = (WidgetLayout.SAFE_LEFT + panelW) * 0.5f
                val pivY = panelH * 0.5f
                canvas.translate(0f, 16f * (1f - revE))
                canvas.scale(s, s, pivX, pivY)
                slotAlpha *= revE
            }
            if (idOrAlarm == null) {
                val heroBox = WidgetLayout.carouselHeroBox(WidgetId.CLOCK_TIMER, WidgetFrame(), hasMultiple, leftInset, topInset, bottomInset, maximize = true)
                drawExternalXiaomiAlarmWidget(
                    canvas = canvas,
                    alarm = alarm,
                    theme = config.theme,
                    palette = config.materialYouColors,
                    is24h = is24h,
                    alpha = slotAlpha,
                    aodBlend = aodBlend,
                    l = heroBox.left + 6f,
                    t = heroBox.top + 6f,
                    r = heroBox.right - 6f,
                    b = heroBox.bottom - 6f,
                    recordTouchBounds = recordTouchBounds && abs(delta) < 0.25f,
                    drawGlassBackground = drawGlassBackground,
                )
            } else {
                val frame = WidgetLayout.frameFor(idOrAlarm, config.effectiveWidgets)
                val maxProg = if (idOrAlarm == WidgetId.CLOCK_TIMER) timerMorphValue else 0f
                val heroBox = WidgetLayout.carouselHeroBox(idOrAlarm, frame, hasMultiple, leftInset, topInset, bottomInset, maximizeProgress = maxProg)
                val baseHeroBox = if (leftInset > 0f || topInset > 0f || bottomInset > 0f) {
                    WidgetLayout.carouselHeroBox(idOrAlarm, frame, hasMultiple, 0f, 0f, 0f, maximizeProgress = maxProg)
                } else {
                    heroBox
                }
                val activeSlot = recordTouchBounds && abs(delta) < 0.25f
                drawSingleBox(canvas, heroBox, baseHeroBox, config, charge, timer, face, typeface, weather, slotAlpha, aodBlend, nowMs, true, fahrenheit, recordTouchBounds = activeSlot, faceResolver = faceResolver, drawGlassBackground = drawGlassBackground)
                if (activeSlot && slideX != 0f && !weatherClockPillBounds.isEmpty) {
                    weatherClockPillBounds.offset(slideX, 0f)
                }
            }
            canvas.restore()
        }
        if (dismissAlarmFrac in 0f..0.999f) {
            val e = Tween.hyperOsEaseOut(dismissAlarmFrac)
            val outAlpha = (pageAlpha * (1f - e) * (1f - e * 0.25f)).coerceIn(0f, 1f)
            if (outAlpha > 0.004f) {
                val outScale = 1f - 0.12f * e
                val pivX = (WidgetLayout.SAFE_LEFT + panelW) * 0.5f
                val pivY = panelH * 0.5f
                val heroBox = WidgetLayout.carouselHeroBox(WidgetId.CLOCK_TIMER, WidgetFrame(), hasMultiple, leftInset, topInset, bottomInset, maximize = true)
                val layer = canvas.saveLayerAlpha(0f, 0f, panelW, panelH, (outAlpha * 255f).roundToInt().coerceIn(0, 255))
                canvas.translate(0f, -26f * e)
                canvas.scale(outScale, outScale, pivX, pivY)
                rectTmp.set(0f, 0f, panelW, panelH)
                glyphPath.rewind()
                glyphPath.addRoundRect(rectTmp, r, r, Path.Direction.CW)
                canvas.clipPath(glyphPath)
                drawXiaomiAlarmBackdrop(
                    canvas = canvas,
                    left = 0f,
                    top = 0f,
                    width = panelW,
                    height = panelH,
                    theme = config.theme,
                    palette = config.materialYouColors,
                    ringing = dismissingAlarm.ringing,
                    alpha = 1f,
                    aodBlend = aodBlend,
                )
                drawExternalXiaomiAlarmWidget(
                    canvas = canvas,
                    alarm = dismissingAlarm,
                    theme = config.theme,
                    palette = config.materialYouColors,
                    is24h = is24h,
                    alpha = 1f,
                    aodBlend = aodBlend,
                    l = heroBox.left + 6f,
                    t = heroBox.top + 6f,
                    r = heroBox.right - 6f,
                    b = heroBox.bottom - 6f,
                    recordTouchBounds = false,
                    drawGlassBackground = drawGlassBackground,
                )
                canvas.restoreToCount(layer)
            }
        }
        if (dismissTimerFrac in 0f..0.999f) {
            val e = Tween.hyperOsEaseOut(dismissTimerFrac)
            val outAlpha = (pageAlpha * (1f - e) * (1f - e * 0.25f)).coerceIn(0f, 1f)
            if (outAlpha > 0.004f) {
                val outScale = 1f - 0.12f * e
                val pivX = (WidgetLayout.SAFE_LEFT + panelW) * 0.5f
                val pivY = panelH * 0.5f
                val heroBox = WidgetLayout.carouselHeroBox(WidgetId.CLOCK_TIMER, WidgetFrame(), hasMultiple, leftInset, topInset, bottomInset, maximize = true)
                val layer = canvas.saveLayerAlpha(0f, 0f, panelW, panelH, (outAlpha * 255f).roundToInt().coerceIn(0, 255))
                canvas.translate(0f, -26f * e)
                canvas.scale(outScale, outScale, pivX, pivY)
                rectTmp.set(0f, 0f, panelW, panelH)
                glyphPath.rewind()
                glyphPath.addRoundRect(rectTmp, r, r, Path.Direction.CW)
                canvas.clipPath(glyphPath)
                drawXiaomiTimerBackdrop(
                    canvas = canvas,
                    left = 0f,
                    top = 0f,
                    width = panelW,
                    height = panelH,
                    timer = dismissingTimer,
                    theme = config.theme,
                    palette = config.materialYouColors,
                    alpha = 1f,
                    aodBlend = aodBlend,
                    nowMs = nowMs,
                    morphOverride = 1f,
                )
                drawUnifiedClockTimerWidget(
                    canvas = canvas,
                    timer = dismissingTimer,
                    cfg = config.effectiveWidgets.clockTimer,
                    theme = config.theme,
                    palette = config.materialYouColors,
                    face = face,
                    typeface = typeface,
                    alpha = 1f,
                    aodBlend = aodBlend,
                    scale = 1f,
                    nowMs = nowMs,
                    l = heroBox.left + 6f,
                    t = heroBox.top + 6f,
                    r = heroBox.right - 6f,
                    b = heroBox.bottom - 6f,
                    recordTouchBounds = false,
                    drawGlassBackground = drawGlassBackground,
                    morphOverride = 1f,
                )
                canvas.restoreToCount(layer)
            }
        }

        val dotVis = (1f - aodBlend).coerceIn(0f, 1f)
        if (hasMultiple && dotVis > 0.004f) {
            val dotY = (540f - bottomInset.coerceAtLeast(0f)).coerceAtLeast(200f)
            val centerIdx = carouselFloat.coerceIn(0f, (totalSlots - 1).toFloat())
            val minX = (WidgetLayout.SAFE_LEFT + leftInset.coerceAtLeast(0f)).coerceAtMost(WidgetLayout.SAFE_RIGHT - 160f)
            val cx = (minX + WidgetLayout.SAFE_RIGHT) * 0.5f
            val step = 18f
            val startX = cx - (totalSlots - 1) * step * 0.5f
            for (i in 0 until totalSlots) {
                val focus = (1f - abs(i - centerIdx)).coerceIn(0f, 1f)
                val dotW = 6f + focus * 10f
                val dx = startX + i * step
                barPaint.color = withAlpha(0xFFFFFFFF.toInt(), pageAlpha * (0.32f + focus * 0.62f) * dotVis)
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
        canvas.drawText("No widgets to show", cx, Panel.HEIGHT * 0.46f, textPaint)
        textPaint.textSize = 18f * fScale
        textPaint.color = withAlpha(0x88FFFFFF.toInt(), emptyAlpha)
        canvas.drawText("Turn on any widget in the Widgets tab", cx, Panel.HEIGHT * 0.46f + 36f, textPaint)
    }

    private fun drawSingleBox(
        canvas: Canvas,
        box: WidgetBox,
        baseBox: WidgetBox?,
        config: PanelConfig,
        charge: ChargingSnapshot,
        extTimer: ExternalClockTimer,
        face: PanelType.Face?,
        typeface: Typeface?,
        weather: WeatherReading?,
        pageAlpha: Float,
        aodBlend: Float,
        nowMs: Long,
        fullscreen: Boolean,
        fahrenheit: Boolean,
        recordTouchBounds: Boolean,
        faceResolver: ((com.newrearui.launcher.data.PanelFont?) -> PanelType.Face?)? = null,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
    ) {
        val isExtXiaomiTimer = box.id == WidgetId.CLOCK_TIMER && (extTimer.active || timerMorphValue > 0.004f)
        val frame = WidgetLayout.frameFor(box.id, config.effectiveWidgets)
        val aodFactor = when {
            isExtXiaomiTimer -> 1f
            fullscreen -> if (frame.showOnAod) 1f else (1f - 0.28f * aodBlend)
            frame.showOnAod -> 1f
            else -> 1f - aodBlend
        }
        val alpha = (pageAlpha * aodFactor).coerceIn(0f, 1f)
        if (alpha <= 0.004f) return

        // Draw stock Xiaomi sky backdrop directly inside non-fullscreen Weather widget cards too when enabled!
        if (!fullscreen && box.id == WidgetId.WEATHER && config.effectiveWidgets.fullscreenWeatherBg && config.effectiveWidgets.showBoxes && frame.style != WidgetStyle.MINIMAL) {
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

        if (!fullscreen && isExtXiaomiTimer) {
            val radius = frame.cornerRadius.coerceIn(4f, 36f)
            glyphPath.rewind()
            rectTmp.set(box.left, box.top, box.right, box.bottom)
            glyphPath.addRoundRect(rectTmp, radius, radius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(glyphPath)
            drawXiaomiTimerBackdrop(
                canvas = canvas,
                left = box.left,
                top = box.top,
                width = box.width,
                height = box.height,
                timer = extTimer,
                theme = config.theme,
                palette = config.materialYouColors,
                alpha = alpha,
                aodBlend = aodBlend,
                nowMs = nowMs,
            )
            canvas.restore()
        }

        val isFullscreenBackdropCard = fullscreen && (
            box.id == WidgetId.FITNESS ||
                (box.id == WidgetId.WEATHER && config.effectiveWidgets.fullscreenWeatherBg)
            )
        if (!isFullscreenBackdropCard) {
            val frameAlpha = if (isExtXiaomiTimer) alpha * (1f - timerMorphValue).coerceIn(0f, 1f) else alpha
            if (frameAlpha > 0.004f) {
                drawCardFrame(canvas, box, frame, frameAlpha, config.effectiveWidgets.showBoxes, drawGlassBackground)
            }
        }

        // Adaptive inner padding: compact on narrow 3-col tiles, generous on fullscreen hero cards.
        val isAllTogetherGrid = fullscreen && !config.effectiveWidgets.fullscreenCarousel
        val padX = when {
            box.id == WidgetId.CLOCK_TIMER -> 6f
            isAllTogetherGrid -> (box.width * 0.055f).coerceIn(10f, 18f)
            else -> minOf(frame.padding.coerceIn(8f, 22f), box.width * 0.06f)
        }
        val padY = when {
            box.id == WidgetId.CLOCK_TIMER -> 6f
            isAllTogetherGrid -> (box.height * 0.052f).coerceIn(10f, 18f)
            else -> minOf(frame.padding.coerceIn(8f, 20f), box.height * 0.06f)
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
        if ((config.effectiveWidgets.showBoxes || isExtXiaomiTimer) && frame.style != WidgetStyle.MINIMAL) {
            val radius = frame.cornerRadius.coerceIn(4f, 36f)
            glyphPath.rewind()
            rectTmp.set(box.left, box.top, box.right, box.bottom)
            glyphPath.addRoundRect(rectTmp, radius, radius, Path.Direction.CW)
            canvas.clipPath(glyphPath)
        } else {
            canvas.clipRect(box.left, box.top, box.right, box.bottom)
        }
        val squeezeActive = box.id != WidgetId.CLOCK_TIMER && box.id != WidgetId.FITNESS &&
            baseBox != null && (abs(baseBox.width - box.width) > 0.5f || abs(baseBox.height - box.height) > 0.5f)
        val drawL: Float
        val drawT: Float
        val drawR: Float
        val drawB: Float
        val drawScale: Float
        val squeezeSaved: Int
        var squeezeScale = 1f
        var squeezeOffsetX = 0f
        var squeezeOffsetY = 0f
        if (squeezeActive && baseBox != null) {
            val bPadX = if (isAllTogetherGrid) (baseBox.width * 0.055f).coerceIn(10f, 18f) else minOf(frame.padding.coerceIn(8f, 22f), baseBox.width * 0.06f)
            val bPadY = if (isAllTogetherGrid) (baseBox.height * 0.052f).coerceIn(10f, 18f) else minOf(frame.padding.coerceIn(8f, 20f), baseBox.height * 0.06f)
            drawL = baseBox.left + bPadX
            drawT = baseBox.top + bPadY
            drawR = baseBox.right - bPadX
            drawB = baseBox.bottom - bPadY
            val bW = (drawR - drawL).coerceAtLeast(20f)
            val bH = (drawB - drawT).coerceAtLeast(20f)
            val bSx = (bW / 228f).coerceIn(0.65f, 2.35f)
            val bSy = (bH / 118f).coerceIn(0.65f, 2.55f)
            drawScale = (bSx * 0.50f + bSy * 0.50f) * userScaleBoost * fScale
            val uniScale = minOf(innerW / bW, innerH / bH).coerceIn(0.35f, 1f)
            val inCx = (innerL + innerR) * 0.5f
            val inCy = (innerT + innerB) * 0.5f
            val drawCx = (drawL + drawR) * 0.5f
            val drawCy = (drawT + drawB) * 0.5f
            squeezeScale = uniScale
            squeezeOffsetX = inCx - drawCx * uniScale
            squeezeOffsetY = inCy - drawCy * uniScale
            squeezeSaved = canvas.save()
            canvas.translate(inCx, inCy)
            canvas.scale(uniScale, uniScale)
            canvas.translate(-drawCx, -drawCy)
        } else {
            drawL = innerL
            drawT = innerT
            drawR = innerR
            drawB = innerB
            drawScale = contentScale
            squeezeSaved = -1
        }
        val widgetFace = frame.font?.let { faceResolver?.invoke(it) } ?: face
        val widgetTypeface = widgetFace?.typeface(PanelType.BODY) ?: typeface
        try {
            when (box.id) {
                WidgetId.CHARGING -> drawChargingWidget(
                    canvas, config.effectiveWidgets.charging, charge, widgetFace, widgetTypeface, fahrenheit,
                    alpha, drawScale, drawL, drawT, drawR, drawB, nowMs,
                )
                WidgetId.WEATHER -> drawWeatherWidget(
                    canvas, config.effectiveWidgets.weather, weather, config.theme, widgetFace, widgetTypeface, fahrenheit,
                    !config.twelveHour(isPhone24h()),
                    alpha, drawScale, drawL, drawT, drawR, drawB, recordTouchBounds,
                )
                WidgetId.SYSTEM -> drawSystemWidget(
                    canvas, config.effectiveWidgets.system, systemSnapshot(nowMs), charge.healthLabel, widgetFace, widgetTypeface,
                    alpha, drawScale, drawL, drawT, drawR, drawB,
                )
                WidgetId.TIMER -> drawTimerWidget(
                    canvas, config.effectiveWidgets.timer, config.theme, widgetFace, widgetTypeface,
                    !config.twelveHour(isPhone24h()),
                    alpha, drawScale, drawL, drawT, drawR, drawB, nowMs, recordTouchBounds,
                )
                WidgetId.CLOCK_TIMER -> drawUnifiedClockTimerWidget(
                    canvas, extTimer, config.effectiveWidgets.clockTimer, config.theme, config.materialYouColors,
                    widgetFace, widgetTypeface, alpha, aodBlend, contentScale, nowMs, innerL, innerT, innerR, innerB,
                    recordTouchBounds, drawGlassBackground,
                )
                WidgetId.NOTE -> drawNoteWidget(
                    canvas, config.effectiveWidgets.note, config.theme, widgetFace, widgetTypeface,
                    alpha, drawScale, drawL, drawT, drawR, drawB, nowMs, recordTouchBounds,
                )
                WidgetId.FITNESS -> {
                    if (!fullscreen || !config.effectiveWidgets.fullscreenCarousel) {
                        val srcL = Panel.CUTOUT_RIGHT.toFloat()
                        val srcW = Panel.WIDTH.toFloat() - srcL
                        val srcH = Panel.HEIGHT.toFloat()
                        val fit = minOf(box.width / srcW, box.height / srcH).coerceAtLeast(0.1f)
                        val drawW = srcW * fit
                        val drawH = srcH * fit
                        canvas.save()
                        canvas.translate(
                            box.left + (box.width - drawW) * 0.5f - srcL * fit,
                            box.top + (box.height - drawH) * 0.5f,
                        )
                        canvas.scale(fit, fit)
                        fitnessRenderer.drawMiFitnessScreen(
                            canvas = canvas,
                            config = config.copy(fitnessColorPreset = config.effectiveWidgets.fitness.colorPreset),
                            typeface = widgetTypeface,
                            cornerRadius = (frame.cornerRadius / fit).coerceAtLeast(16f),
                            alpha = if (fullscreen) pageAlpha.coerceIn(0f, 1f) else alpha,
                            fadeToBlack = aodBlend,
                            is24h = !config.twelveHour(isPhone24h()),
                            fitnessCfg = config.effectiveWidgets.fitness,
                            drawBackground = true,
                        )
                        canvas.restore()
                    }
                }
            }
            if (squeezeActive && recordTouchBounds) {
                fun mapSqueeze(rect: RectF) {
                    if (!rect.isEmpty) {
                        rect.set(
                            rect.left * squeezeScale + squeezeOffsetX,
                            rect.top * squeezeScale + squeezeOffsetY,
                            rect.right * squeezeScale + squeezeOffsetX,
                            rect.bottom * squeezeScale + squeezeOffsetY,
                        )
                    }
                }
                if (box.id == WidgetId.TIMER) {
                    mapSqueeze(timerToggleBounds)
                    mapSqueeze(timerResetBounds)
                } else if (box.id == WidgetId.NOTE) {
                    mapSqueeze(noteCounterBounds)
                } else if (box.id == WidgetId.WEATHER) {
                    mapSqueeze(weatherClockPillBounds)
                }
            }
        } finally {
            if (squeezeSaved >= 0) canvas.restoreToCount(squeezeSaved)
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

        val headerSz = (15f * scale).coerceAtLeast(10f).coerceAtMost(h * 0.13f)
        val heroSz = (when (cfg.layout) {
            ChargingWidgetConfig.LAYOUT_COMPACT -> 26f
            else -> 38f
        } * scale).coerceAtMost(h * 0.34f)
        val barH = if (cfg.showBar) (10f * scale).coerceAtLeast(6f).coerceAtMost(h * 0.085f) else 0f
        val metricSz = (14f * scale).coerceAtLeast(10f).coerceAtMost(h * 0.11f)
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
            if (titleText.isNotEmpty() && pillW == 0f && statusText.isNotEmpty()) {
                drawLeftRightRow(canvas, titleText, cfg.titleColor, true, statusText, cfg.statusColor, true, face, typeface, l, r, curY, headerSz, 9.5f, alpha)
            } else if (titleText.isNotEmpty()) {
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
            val pctStr = if (snap.percent < 0) "--" else "${snap.percent.coerceAtMost(100)}%"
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
            val pctFrac = (snap.percent / 100f).coerceIn(0f, 1f)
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
                val pulseAlpha = (alpha * 0.55f * 255f).toInt().coerceIn(0, 255)
                if (pulseShader == null || pulseAlpha != pulseShaderAlpha) {
                    pulseShaderAlpha = pulseAlpha
                    pulseShader = LinearGradient(
                        -1f, 0f, 1f, 0f,
                        intArrayOf(0x00FFFFFF, (pulseAlpha shl 24) or 0x00FFFFFF, 0x00FFFFFF),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                pulseMatrix.setScale(pulseHalf, 1f)
                pulseMatrix.postTranslate(pulseX, curY)
                pulseShader?.setLocalMatrix(pulseMatrix)
                glyphPath.rewind()
                glyphPath.addRoundRect(rectTmp, barR, barR, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(glyphPath)
                barPaint.shader = pulseShader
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
                sz = (sz * 0.96f).coerceAtLeast(minSize)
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
        val itemGap = 16f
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
            sz = (sz * 0.97f).coerceAtLeast(minSize)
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
                val gap = if (fits) (if (centered) minOf(22f, (w - row.totalTextWidth) / (k - 1)) else (w - row.totalTextWidth) / (k - 1)) else minGap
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
        recordTouchBounds: Boolean = false,
    ) {
        val prevForceWeather = forceWeatherMiSans
        forceWeatherMiSans = (cfg.layout == WeatherWidgetConfig.LAYOUT_XIAOMI && cfg.frame.font == null)
        try {
        val isSample = reading == null
        val sample = reading ?: WeatherReading(21.5f, 1, true, "Sample", 0L, 25f, 15f, 22f, 54, 12f, 1015)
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
        val detSz = (13f * scale).coerceAtLeast(10f).coerceAtMost(tall * 0.11f)
        val showExtraRow = weatherDetails.isNotEmpty() && tall >= 94f
        applyFont(face, typeface, bold = false)
        val detPlan = if (cfg.layout != WeatherWidgetConfig.LAYOUT_XIAOMI && showExtraRow) {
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
            val isHeroTall = tall >= 240f && wide >= 280f
            val padTop = if (isHeroTall) (tall * 0.052f).coerceIn(8f, 34f) else (tall * 0.025f).coerceIn(2f, 14f)
            var curY = t + padTop
            val headerSz = if (isHeroTall) (tall * 0.105f).coerceIn(22f, 54f) else (21f * scale).coerceAtLeast(14f).coerceAtMost(minOf(38f, tall * 0.16f))
            val pillH = if (isHeroTall) (headerSz * 1.12f).coerceIn(38f, 52f) else (headerSz * 1.30f).coerceIn(22f, 40f)
            val pillText = if (cfg.showFreshness) {
                WidgetFormatters.formatFreshness(sample.fetchedAt, System.currentTimeMillis())
            } else {
                weatherClockString(is24h)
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
                if (recordTouchBounds) {
                    weatherClockPillBounds.set(r - pillW - 44f, (curY - 38f).coerceAtLeast(0f), r + 36f, curY + pillH + 40f)
                }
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
            if (showTopPill || (cfg.showPlace && displayPlace.isNotBlank())) curY += pillH + (if (isHeroTall) tall * 0.032f else tall * 0.025f).coerceIn(4f, 18f)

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
            val showHourly = sample.hourly.isNotEmpty() && (bottomLimit - curY) >= 170f && wide >= 220f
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
                val points = sample.hourly.take(4)
                val colW = wide / points.size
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
                    canvas.drawText(WidgetFormatters.forecastHour(hp.hourLabel, is24h), cx, hrTopY - hfm.ascent, textPaint)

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
                drawMetricPlan(canvas, xPlan, l, r, b - xPlan.totalHeight, alpha, centered = true)
            }
            return
        }

        val footerOn = (cfg.showPlace && sample.place.isNotBlank()) || cfg.showFreshness
        val footerSize = if (footerOn) (14f * scale).coerceAtLeast(10.5f).coerceAtMost(tall * 0.12f) else 0f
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
        } finally {
            forceWeatherMiSans = prevForceWeather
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
            if (cfg.showDisplayInfo && snap.refreshHz > 0) add("${snap.refreshHz} Hz" to cfg.displayColor)
            if (cfg.showOsInfo) add("Android ${snap.androidVersion}" to cfg.osColor)
        }
        val showSysDetails = sysDetails.isNotEmpty() && h >= 92f
        val uptimeSz = if (cfg.showUptime) (13f * scale).coerceAtLeast(10f).coerceAtMost(h * 0.115f) else 0f
        val uptimeH = if (cfg.showUptime) uptimeSz * 1.15f else 0f
        val gapMin = 4f * scale
        val uptimeTop = b - uptimeH
        val detMaxBottom = if (cfg.showUptime) uptimeTop - gapMin else b

        val detSz = (13f * scale).coerceAtLeast(10f).coerceAtMost(h * 0.11f)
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
        val rawRowSz = (15f * scale).coerceAtLeast(10.5f).coerceAtMost(h * 0.135f)
        val rawBarH = if (hasBars) (7f * scale).coerceAtLeast(4.5f).coerceAtMost(h * 0.065f) else 0f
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
        val ramValue = if (cfg.ramFormat == "GB" && snap.ramTotalGb > 0.1f) {
            String.format(Locale.US, "%.1f/%.0f GB", snap.ramUsedGb, snap.ramTotalGb)
        } else "${snap.ramUsedPct}%"
        val storageValue = if (cfg.storageFormat == "PCT") "${snap.storageUsedPct}%"
            else String.format(Locale.US, "%.0f GB free", snap.storageFreeGb)
        if (useDualGauges) {
            // Unique quirk: side-by-side luminous 270° radial telemetry gauges for RAM & Storage on tall/hero cards!
            val gaugeZoneH = (bodyBottom - curY).coerceAtLeast(100f)
            val halfW = (w - 14f) * 0.5f
            val rGauge = minOf(halfW * 0.44f, gaugeZoneH * 0.43f).coerceIn(28f, 92f)
            val cy = curY + gaugeZoneH * 0.50f
            val strokeW = (rGauge * 0.19f).coerceIn(5f, 14f)

            fun drawGauge(cx: Float, title: String, pct: Int, value: String, arcCol: Int, textCol: Int) {
                val frac = (pct / 100f).coerceIn(0f, 1f)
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

                // Keep the selected units in the center of the gauge.
                applyFont(face, typeface, bold = true)
                val maxGaugeTextW = rGauge * 1.56f
                textPaint.textSize = fitTextSize(value, maxGaugeTextW, rGauge * 0.54f, 8f)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = withAlpha(textCol, alpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(ellipsize(value, maxGaugeTextW), cx, cy - (fm.ascent + fm.descent) * 0.35f, textPaint)

                applyFont(face, typeface, bold = false)
                val subSz = (rGauge * 0.24f).coerceIn(9.5f, 18f)
                textPaint.textSize = subSz
                textPaint.color = withAlpha(textCol, alpha * 0.78f)
                canvas.drawText(ellipsize(title, rGauge * 1.4f), cx, cy + rGauge * 0.42f, textPaint)
                if (value != "$pct%") {
                    canvas.drawText("$pct%", cx, cy + rGauge + subSz * 0.48f, textPaint)
                }
            }

            drawGauge(l + halfW * 0.5f, "RAM", snap.ramUsedPct, ramValue, cfg.ramBarColor, cfg.ramColor)
            drawGauge(r - halfW * 0.5f, "Storage", snap.storageUsedPct, storageValue, cfg.storageBarColor, cfg.storageColor)
        } else {
            val fullRowNeeded = rowTextSz * 1.15f + (if (hasBars) barH + 2f else 0f)
            if (cfg.showRam && curY + rowTextSz <= bodyBottom + 1f) {
                val fitsBar = hasBars && curY + fullRowNeeded <= bodyBottom + 1f
                curY = drawLabeledMetricRow(
                    canvas, "RAM", ramValue, snap.ramUsedPct / 100f, cfg.ramColor,
                    fitsBar, cfg.ramBarColor, cfg.barTrackColor, face, typeface, alpha,
                    rowTextSz, barH, gap, l, curY, r,
                )
            }

            if (cfg.showStorage && curY + rowTextSz <= bodyBottom + 1f) {
                val fitsBar = hasBars && curY + fullRowNeeded <= bodyBottom + 1f
                curY = drawLabeledMetricRow(
                    canvas, "Storage", storageValue, snap.storageUsedPct / 100f, cfg.storageColor,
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
            rectTmp.set(l, nextY, l + (r - l) * frac.coerceIn(0f, 1f), nextY + barH)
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
        val timerNow = SystemClock.elapsedRealtime()
        val remMs = timerRuntime.remainingMs(timerNow, cfg)
        val prog = timerRuntime.progress(timerNow, cfg)
        val status = timerRuntime.statusLabel(timerNow, cfg)
        val w = r - l
        val h = b - t

        val hasHeader = cfg.showTitle || cfg.showStatus
        val headerSz = if (hasHeader) (15f * scale).coerceAtMost(h * 0.135f) else 0f
        val barProgress = cfg.showProgress && cfg.progressStyle == TimerWidgetConfig.PROGRESS_BAR
        val ringProgress = cfg.showProgress && cfg.progressStyle == TimerWidgetConfig.PROGRESS_RING
        val barH = if (barProgress) (7.5f * scale).coerceAtLeast(5f).coerceAtMost(h * 0.08f) else 0f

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
            if (cfg.showEndTime) add(timerRuntime.endTimeLabel(timerNow, System.currentTimeMillis(), cfg, is24h = is24h) to cfg.endTimeColor)
            if (cfg.showPercent) {
                val percent = if (remMs == 0L) 100 else (prog * 100f).toInt().coerceAtMost(99)
                add("$percent% done" to cfg.percentColor)
            }
            if (cfg.showSessions) add("Sessions: ${timerRuntime.completedSessions}" to cfg.sessionsColor)
            if (cfg.showGoalBadge) add("${cfg.durationMinutes}m goal" to cfg.goalColor)
        }
        val showTimerExtras = timerExtras.isNotEmpty() && h >= 92f
        val extraSz = (13.5f * scale).coerceAtLeast(10f).coerceAtMost(h * 0.11f)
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
        val rawBtnSize = if (cfg.showControls) (30f * scale).coerceAtLeast(20f).coerceAtMost(minOf(w * 0.20f, midH * 0.56f)) else 0f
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
            rectTmp.set(l, barTop, l + w * prog, barTop + barH)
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
        val fSz = (13.5f * scale).coerceAtLeast(10f).coerceAtMost(h * 0.12f)
        applyFont(face, typeface, bold = false)
        val footerPlan = if (noteFooter.isNotEmpty() && h >= 92f) {
            planMetricRows(noteFooter, availW, (h * 0.34f).coerceAtLeast(16f), fSz)
        } else {
            MetricPlan.EMPTY
        }
        val footerTop = b - footerPlan.totalHeight
        val bodyBottom = if (footerPlan.totalHeight > 0f) footerTop - 5f * scale else b

        val glyphSize = if (cfg.showGlyph && cfg.glyph != NoteWidgetConfig.GLYPH_NONE) {
            (24f * scale).coerceAtLeast(16f).coerceAtMost(minOf(h * 0.25f, availW * 0.22f))
        } else 0f

        var curY = t
        val topBadgeSz = (14f * scale).coerceAtLeast(10.5f).coerceAtMost(h * 0.135f)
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
        val subSzDesired = (14.5f * scale).coerceAtLeast(11f).coerceAtMost(h * 0.15f)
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
        val showPlaceholder = !hasHeadlineText && !hasSubtextText && !hasTopUtility && noteFooter.isEmpty()
        val effectiveSubtext = if (showPlaceholder) {
            "Add a note in Widgets"
        } else {
            cfg.subtext
        }
        val showBodyText = (hasSubtextText || showPlaceholder) && curY + subSzDesired * 0.95f <= bodyBottom + 1f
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
        var measured = textPaint.measureText(sample)
        if (measured > maxWidth) {
            size = (size * (maxWidth / measured) * 0.98f).coerceAtLeast(minSize)
            textPaint.textSize = size
            measured = textPaint.measureText(sample)
            if (measured > maxWidth && size > minSize) {
                size = (size * (maxWidth / measured) * 0.97f).coerceAtLeast(minSize)
            }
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
        if (text.length > 160) return ellipsize(text.take(160), maxWidth)
        if (textPaint.measureText(text) <= maxWidth) return text
        val ellipW = textPaint.measureText("…")
        val target = (maxWidth - ellipW).coerceAtLeast(0f)
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (textPaint.measureText(text, 0, mid) <= target) lo = mid else hi = mid - 1
        }
        return text.substring(0, lo).trimEnd() + "…"
    }

    private var matYouTimerBgColor = 0
    private var matYouTimerBgFilter: android.graphics.ColorMatrixColorFilter? = null
    private var matYouTimerRippleColor = 0
    private var matYouTimerRippleFilter: android.graphics.ColorMatrixColorFilter? = null

    private fun luminanceColorFilter(targetColor: Int): android.graphics.ColorMatrixColorFilter {
        val r = Color.red(targetColor) / 255f
        val g = Color.green(targetColor) / 255f
        val b = Color.blue(targetColor) / 255f
        return android.graphics.ColorMatrixColorFilter(
            floatArrayOf(
                0.2126f * r, 0.7152f * r, 0.0722f * r, 0f, 0f,
                0.2126f * g, 0.7152f * g, 0.0722f * g, 0f, 0f,
                0.2126f * b, 0.7152f * b, 0.0722f * b, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }

    /** Xiaomi timer background: seamless depleting liquid (Material You tinted when Material You theme is active), warm glow when ringing, pure OLED black when idle or AOD. */
    private fun drawXiaomiTimerBackdrop(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        timer: ExternalClockTimer,
        theme: PanelTheme,
        palette: MaterialYouPalette,
        alpha: Float,
        aodBlend: Float,
        nowMs: Long,
        morphOverride: Float = -1f,
    ) {
        if (width <= 2f || height <= 2f || alpha <= 0.004f) return
        val aodT = aodBlend.coerceIn(0f, 1f)
        val morph = (if (morphOverride >= 0f) morphOverride else timerMorphValue).coerceIn(0f, 1f)
        val baseBlackAlpha = (alpha * morph).coerceIn(0f, 1f)
        if (baseBlackAlpha > 0.004f) {
            cardFillPaint.color = applyAlpha(0xFF000000.toInt(), baseBlackAlpha)
            rectTmp.set(left, top, left + width, top + height)
            canvas.drawRect(rectTmp, cardFillPaint)
        }

        val awakeAlpha = (alpha * morph * (1f - aodT)).coerceIn(0f, 1f)
        if (awakeAlpha <= 0.004f) return

        val ringB = if (morphOverride >= 0f) {
            if (timer.ringing) 1f else 0f
        } else {
            ringBlendValue.coerceIn(0f, 1f)
        }
        val oceanAlpha = awakeAlpha * (1f - ringB) * (0.45f + 0.55f * if (morphOverride >= 0f) 1f else runBlendValue)
        val alarmAlpha = awakeAlpha * ringB
        val isMatYou = theme == PanelTheme.MATERIAL_YOU

        // Match the Material You palette when Material You theme is active; keep blue ocean liquid on HyperOS / Glass.
        if (oceanAlpha > 0.004f) {
            val bgTint = if (isMatYou) RampColor.lerp(palette.wallpaperPrimary, palette.primaryContainer, 0.45f) else 0
            val rippleTint = if (isMatYou) RampColor.lerp(palette.primary, 0xFFFFFFFF.toInt(), 0.16f) else 0
            val bgFilter = if (isMatYou) {
                matYouTimerBgFilter?.takeIf { matYouTimerBgColor == bgTint }
                    ?: luminanceColorFilter(bgTint).also {
                        matYouTimerBgColor = bgTint
                        matYouTimerBgFilter = it
                    }
            } else null
            val rippleFilter = if (isMatYou) {
                matYouTimerRippleFilter?.takeIf { matYouTimerRippleColor == rippleTint }
                    ?: luminanceColorFilter(rippleTint).also {
                        matYouTimerRippleColor = rippleTint
                        matYouTimerRippleFilter = it
                    }
            } else null

            val bgOcean = timerAsset("bg.webp")
            if (bgOcean != null) {
                bitmapPaint.colorFilter = bgFilter
                bitmapPaint.alpha = (oceanAlpha * 255f).roundToInt().coerceIn(0, 255)
                dstRect.set(left, top, left + width, top + height)
                canvas.drawBitmap(bgOcean, null, dstRect, bitmapPaint)
                bitmapPaint.colorFilter = null
            } else {
                val baseFill = if (isMatYou) RampColor.lerp(palette.surface, palette.wallpaperPrimary, 0.32f) else 0xFF0B142C.toInt()
                cardFillPaint.color = scaleRgb(baseFill, oceanAlpha)
                canvas.drawRect(rectTmp, cardFillPaint)
            }

            // Depleting liquid wave: retains last progress on Cancel so wave retracts smoothly with morph instead of snapping to bottom.
            val ripple = timerAsset("ripple.webp")
            if (ripple != null) {
                val prog = if (timer.active) timer.progress(SystemClock.elapsedRealtime()).also { lastTimerProgress = it } else lastTimerProgress
                val tileW = width
                val tileH = maxOf(height * 0.44f, tileW * (ripple.height.toFloat() / ripple.width.coerceAtLeast(1)))
                val fullTop = top - height * 0.04f
                val emptyTop = top + height * 0.99f
                val targetWaveTop = fullTop + (emptyTop - fullTop) * prog
                val restTop = top + height * 1.02f
                val waveTop = restTop + (targetWaveTop - restTop) * morph
                if (waveTop < top + height - 1f) {
                    val shift = (wavePhaseSec % 1f) * tileW
                    val shader = rippleShader?.takeIf { rippleShaderSrc === ripple }
                        ?: android.graphics.BitmapShader(ripple, Shader.TileMode.REPEAT, Shader.TileMode.CLAMP).also {
                            rippleShader = it
                            rippleShaderSrc = ripple
                        }
                    rippleMatrix.reset()
                    rippleMatrix.setScale(tileW / ripple.width.coerceAtLeast(1), tileH / ripple.height.coerceAtLeast(1))
                    rippleMatrix.postTranslate(left + shift, waveTop)
                    shader.setLocalMatrix(rippleMatrix)
                    ripplePaint.shader = shader
                    ripplePaint.colorFilter = rippleFilter
                    ripplePaint.alpha = (oceanAlpha * 255f).roundToInt().coerceIn(0, 255)
                    canvas.save()
                    canvas.clipRect(left, waveTop.coerceAtLeast(top), left + width, top + height)
                    canvas.drawRect(left, waveTop, left + width, top + height, ripplePaint)
                    canvas.restore()
                    ripplePaint.shader = null
                    ripplePaint.colorFilter = null
                }
            }
        }

        if (alarmAlpha > 0.004f) {
            if (isMatYou) {
                val blended = RampColor.lerp(palette.surface, palette.wallpaperPrimary, 0.48f)
                cardFillPaint.color = scaleRgb(blended, alarmAlpha)
                canvas.drawRect(rectTmp, cardFillPaint)
            } else {
                val bgAlarm = alarmAsset("bg.webp")
                if (bgAlarm != null) {
                    bitmapPaint.colorFilter = null
                    bitmapPaint.alpha = (alarmAlpha * 255f).roundToInt().coerceIn(0, 255)
                    dstRect.set(left, top, left + width, top + height)
                    canvas.drawBitmap(bgAlarm, null, dstRect, bitmapPaint)
                } else {
                    cardFillPaint.color = scaleRgb(0xFF281208.toInt(), alarmAlpha)
                    canvas.drawRect(rectTmp, cardFillPaint)
                }
            }
        }
        bitmapPaint.alpha = 255
    }

    private var lastTimerDigitsSecs = Long.MIN_VALUE
    private var lastTimerDigitsText = ""

    private fun formatTimerDigits(totalSecs: Long): String {
        val clamped = totalSecs.coerceAtLeast(0L)
        if (clamped == lastTimerDigitsSecs) return lastTimerDigitsText
        val hrs = clamped / 3600L
        val mins = (clamped % 3600L) / 60L
        val secs = clamped % 60L
        val text = if (hrs > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
        lastTimerDigitsSecs = clamped
        lastTimerDigitsText = text
        return text
    }

    private fun blendArgb(fromColor: Int, toColor: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(fromColor) + (Color.alpha(toColor) - Color.alpha(fromColor)) * t).roundToInt()
        val r = (Color.red(fromColor) + (Color.red(toColor) - Color.red(fromColor)) * t).roundToInt()
        val g = (Color.green(fromColor) + (Color.green(toColor) - Color.green(fromColor)) * t).roundToInt()
        val b = (Color.blue(fromColor) + (Color.blue(toColor) - Color.blue(fromColor)) * t).roundToInt()
        return Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    }

    /**
     * Unified HyperOS-animated Timer card (`4 · Timer`):
     * - Smooth rolling digits & preset glow when adjusting minutes with `-` / `+` / `1m·5m·10m`
     * - Fluid spring/ease morph from Setter -> full-size Hero Countdown on `Start` (and back on `Cancel`)
     * - Centered cleanly in AOD; smoothly shifts upward while animated controls emerge on wake.
     * - Full Material You tonal palette sync when [PanelTheme.MATERIAL_YOU] is selected.
     */
    private fun drawUnifiedClockTimerWidget(
        canvas: Canvas,
        timer: ExternalClockTimer,
        cfg: ClockTimerWidgetConfig,
        theme: PanelTheme,
        palette: MaterialYouPalette,
        face: PanelType.Face?,
        typeface: Typeface?,
        alpha: Float,
        aodBlend: Float,
        scale: Float,
        nowMs: Long,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        recordTouchBounds: Boolean,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
        morphOverride: Float = -1f,
    ) {
        val w = (r - l).coerceAtLeast(24f)
        val h = (b - t).coerceAtLeast(24f)
        val cx = (l + r) * 0.5f
        val cy = (t + b) * 0.5f
        val aodT = aodBlend.coerceIn(0f, 1f)
        val ctrlE = (1f - aodT).coerceIn(0f, 1f)
        val s = minOf(w / 215f, h / 198f).coerceIn(0.45f, 3.4f)

        val morph = (if (morphOverride >= 0f) morphOverride else if (aodT > 0.5f && timer.active) 1f else timerMorphValue).coerceIn(0f, 1f)
        val ringB = if (morphOverride >= 0f) {
            if (timer.ringing) 1f else 0f
        } else {
            if (aodT > 0.5f && timer.ringing) 1f else ringBlendValue.coerceIn(0f, 1f)
        }
        val controlsAlpha = (alpha * ctrlE).coerceIn(0f, 1f)
        val isMatYou = theme == PanelTheme.MATERIAL_YOU
        val accentRole = if (isMatYou) palette.primary else cfg.accentColor
        val onAccentRole = if (isMatYou) palette.onPrimary else 0xFFFFFFFF.toInt()
        val setterTitleRole = if (isMatYou) palette.onSurface else cfg.titleColor
        val setterIconRole = if (isMatYou) palette.primary else cfg.iconColor
        val setterDigitsRole = if (isMatYou) palette.onSurface else cfg.placeholderTimeColor
        val setterStatusRole = if (isMatYou) palette.onSurfaceVariant else cfg.statusColor

        // Setter geometry measurements (`morph == 0`)
        val centeredSetter = cfg.alignment == "CENTER"
        val isMinimal = cfg.layout == ClockTimerWidgetConfig.LAYOUT_MINIMAL || h < 76f
        val isCompact = cfg.layout == ClockTimerWidgetConfig.LAYOUT_COMPACT && !isMinimal

        val setterHeaderSz = (16f * scale).coerceIn(11f, minOf(30f, h * 0.14f).coerceAtLeast(11f))
        val setterHeaderH = if (cfg.showTitle || cfg.showIcon || (cfg.showStatus && isCompact)) {
            maxOf(if (cfg.showIcon) (setterHeaderSz * 1.18f).coerceIn(13f, 34f) else 0f, setterHeaderSz * 1.1f) + 6f * scale
        } else 0f

        val setterSecs = localPresetMinutes.coerceIn(1, 180) * 60L
        val setterStr = formatTimerDigits(setterSecs)
        val showBottomActionBar = cfg.showControls && !isMinimal && h >= 132f && w >= 190f
        val showChips = cfg.showPresets && !isMinimal && h >= 170f && w >= 220f
        val actionBarH = if (showBottomActionBar) (44f * scale).coerceIn(36f, 68f) else 0f
        val chipsH = if (showChips) (30f * scale).coerceIn(25f, 46f) else 0f
        val bottomStackH = (if (actionBarH > 0f) actionBarH + 4f * scale else 0f) +
            (if (chipsH > 0f) chipsH + 8f * scale else 0f)
        val setterMidTop = t + (2f * scale).coerceAtMost(h * 0.03f) + setterHeaderH
        val setterMidBottom = (b - bottomStackH).coerceAtLeast(setterMidTop + 26f)
        val setterMidH = (setterMidBottom - setterMidTop).coerceAtLeast(26f)
        val setterMidCy = (setterMidTop + setterMidBottom) * 0.5f

        val maxAdj = minOf(w * 0.19f, setterMidH * 0.60f, 76f).coerceAtLeast(16f)
        val adjBtnSz = if (cfg.showControls && !isMinimal && h >= 80f) {
            (46f * scale).coerceIn(minOf(32f, maxAdj), maxAdj)
        } else 0f
        val inlineStartSz = if (cfg.showControls && !showBottomActionBar && h >= 80f && !isMinimal) adjBtnSz else 0f
        val setterGap = (12f * scale).coerceIn(6f, 26f)
        val setterTimeMaxW = (w - (adjBtnSz * 2f + inlineStartSz + setterGap * 3f)).coerceAtLeast(24f)

        applyFont(face, typeface, bold = true)
        textPaint.fontFeatureSettings = "tnum"
        val setterTimeSz = if (cfg.showPlaceholderTime) {
            val maxHeroSz = if (isCompact) minOf(40f * scale, setterMidH * 0.70f) else minOf(58f * scale, setterMidH * 0.68f)
            fitTextSize(setterStr, setterTimeMaxW, maxHeroSz, minSize = 14f)
        } else 0f
        textPaint.textSize = setterTimeSz
        val setterTimeW = if (cfg.showPlaceholderTime) textPaint.measureText(setterStr) else 0f
        textPaint.fontFeatureSettings = null

        val setterStatusStr = if (cfg.showStatus && !isCompact) cfg.statusText.ifBlank { "Ready" } else ""
        val setterStatusSz = if (setterStatusStr.isNotBlank()) (13.5f * scale).coerceIn(10f, (setterMidH * 0.22f).coerceAtLeast(10f)) else 0f
        val setterVGap = (4f * scale).coerceIn(2f, 10f)
        val setterMainRowH = maxOf(setterTimeSz, adjBtnSz, inlineStartSz)
        val setterRowCy = if (setterStatusStr.isNotBlank()) setterMidCy - (setterStatusSz + setterVGap) * 0.4f else setterMidCy
        val setterGroupW = adjBtnSz + setterGap + setterTimeW + (if (setterTimeW > 0f) setterGap else 0f) + adjBtnSz +
            (if (inlineStartSz > 0f) setterGap + inlineStartSz else 0f)
        val setterGroupLeft = if (centeredSetter) cx - setterGroupW * 0.5f else l
        val setterDigitCx = if (adjBtnSz > 0f) setterGroupLeft + adjBtnSz + setterGap + setterTimeW * 0.5f else if (centeredSetter) cx else l + setterTimeW * 0.5f

        // Active timer string & edge-to-edge maximized geometry (`morph == 1`)
        val activeTimeStr = if (timer.active && !timer.ringing) {
            val remMs = timer.remainingMs(SystemClock.elapsedRealtime())
            val totalSecs = kotlin.math.ceil(remMs / 1000.0).toLong().coerceAtLeast(0L)
            formatTimerDigits(totalSecs).also { lastActiveTimeText = it }
        } else {
            lastActiveTimeText
        }

        val activeLabelSz = (15f * s).coerceIn(11f, 38f)
        val activeIconSz = (20f * s).coerceIn(13f, 48f)
        val activeHeaderH = maxOf(activeIconSz, activeLabelSz * 1.15f)

        val activeBtnSz = (64f * s).coerceIn(34f, minOf(w * 0.29f, h * 0.27f, 132f).coerceAtLeast(34f))
        val awakeBtnCy = b - 6f * s - activeBtnSz * 0.5f
        val awakeBtnTop = awakeBtnCy - activeBtnSz * 0.5f
        val activeBtnCy = awakeBtnCy + (1f - ctrlE) * 18f * s

        val awakeHeaderCy = t + 6f * s + activeHeaderH * 0.5f
        val awakeHeroTop = awakeHeaderCy + activeHeaderH * 0.5f + 4f * s
        val awakeHeroBottom = (awakeBtnTop - 6f * s).coerceAtLeast(awakeHeroTop + 36f)
        val awakeAvailHeroH = (awakeHeroBottom - awakeHeroTop).coerceAtLeast(36f)
        val awakeDigitCy = (awakeHeroTop + awakeHeroBottom) * 0.5f

        // AOD-centered geometry (`ctrlE = 0`): always measured in Xiaomi MiSans so activeDigitSz never jumps mid-morph at 0.5!
        val aodAvailHeroH = (h - activeHeaderH - 18f * s).coerceAtLeast(48f)
        try {
            forceWeatherMiSans = true
            applyFont(null, null, bold = true)
            textPaint.fontFeatureSettings = "tnum"
            val awakeDigitSz = fitTextSize(
                activeTimeStr,
                w * 0.96f,
                minOf(w * 0.46f, awakeAvailHeroH * 0.92f),
                minSize = 18f,
            )
            val aodDigitSz = fitTextSize(
                activeTimeStr,
                w * 0.96f,
                minOf(w * 0.48f, aodAvailHeroH * 0.88f),
                minSize = 18f,
            )
            val activeDigitSz = aodDigitSz + (awakeDigitSz - aodDigitSz) * ctrlE

            textPaint.textSize = aodDigitSz
            val aodFm = textPaint.fontMetrics
            val aodDigitH = (aodFm.descent - aodFm.ascent) * 0.82f
            val aodBlockGap = (10f * s).coerceIn(4f, 22f)
            val aodBlockH = activeHeaderH + aodBlockGap + aodDigitH
            val aodHeaderCy = cy - aodBlockH * 0.5f + activeHeaderH * 0.5f
            val aodDigitCy = cy + aodBlockH * 0.5f - aodDigitH * 0.5f
            textPaint.fontFeatureSettings = null
            forceWeatherMiSans = false

            val activeHeaderCy = aodHeaderCy + (awakeHeaderCy - aodHeaderCy) * ctrlE
            val heroDigitCy = aodDigitCy + (awakeDigitCy - aodDigitCy) * ctrlE

            // 1. Unified Header row (Setter header <-> Active sandglass/label <-> Ringing bell/label)
            val countdownHeadAlpha = alpha * (1f - ringB)
            if (countdownHeadAlpha > 0.01f) {
                val headLeftTitle = cfg.titleText.ifBlank { "Timer" }
                val activeHeadTarget = if (isMatYou) palette.primary else 0xEBFFFFFF.toInt()
                val activeIconTarget = if (isMatYou) palette.primary else 0xF2FFFFFF.toInt()
                val activeLabelCol = blendArgb(setterTitleRole, activeHeadTarget, morph)
                val activeIconCol = blendArgb(setterIconRole, activeIconTarget, morph)
                val showHeaderText = morph > 0.05f || cfg.showTitle
                val showHeaderIcon = morph > 0.05f || cfg.showIcon
                if (showHeaderText || showHeaderIcon) {
                    val hSz = setterHeaderSz + (activeLabelSz - setterHeaderSz) * morph
                    val setterIcoSz = if (cfg.showIcon) (setterHeaderSz * 1.18f).coerceIn(13f, 34f) else 0f
                    val iSz = setterIcoSz + (activeIconSz - setterIcoSz) * morph
                    val gap = (6f * scale) + (7f * s - 6f * scale) * morph
                    val headSwap = ((morph - 0.10f) / 0.80f).coerceIn(0f, 1f)
                    val setterHeadCy = t + (2f * scale).coerceAtMost(h * 0.03f) + maxOf(iSz, hSz) * 0.5f
                    val headCy = setterHeadCy + (activeHeaderCy - setterHeadCy) * morph

                    val drawHeaderPass = { useMiSans: Boolean, passAlpha: Float ->
                        if (passAlpha > 0.01f) {
                            forceWeatherMiSans = useMiSans
                            applyFont(if (useMiSans) null else face, if (useMiSans) null else typeface, bold = !useMiSans)
                            textPaint.textSize = hSz
                            val titleSample = if (showHeaderText) ellipsize(headLeftTitle, w * 0.72f) else ""
                            val tw = if (titleSample.isNotEmpty()) textPaint.measureText(titleSample) else 0f
                            val totalW = (if (iSz > 0f) iSz + (if (tw > 0f) gap else 0f) else 0f) + tw
                            val setterStartX = if (centeredSetter) cx - totalW * 0.5f else l
                            val activeStartX = cx - totalW * 0.5f
                            val startX = setterStartX + (activeStartX - setterStartX) * morph

                            if (iSz > 1f) {
                                val sand = timerAsset("sandglass.webp")
                                if (useMiSans && sand != null) {
                                    bitmapPaint.colorFilter = if (isMatYou) {
                                        android.graphics.PorterDuffColorFilter(withAlpha(activeIconCol, passAlpha), android.graphics.PorterDuff.Mode.SRC_IN)
                                    } else null
                                    bitmapPaint.alpha = (passAlpha * 255f).roundToInt().coerceIn(0, 255)
                                    dstRect.set(startX, headCy - iSz * 0.5f, startX + iSz, headCy + iSz * 0.5f)
                                    canvas.drawBitmap(sand, null, dstRect, bitmapPaint)
                                    bitmapPaint.colorFilter = null
                                    bitmapPaint.alpha = 255
                                } else {
                                    drawHourglassOrClock(canvas, theme, startX, headCy - iSz * 0.5f, iSz, withAlpha(activeIconCol, passAlpha))
                                }
                            }
                            if (titleSample.isNotEmpty()) {
                                val fm = textPaint.fontMetrics
                                textPaint.textAlign = Paint.Align.LEFT
                                textPaint.color = withAlpha(activeLabelCol, passAlpha)
                                val txStart = startX + if (iSz > 1f) iSz + gap else 0f
                                canvas.drawText(titleSample, txStart, headCy - (fm.ascent + fm.descent) * 0.5f, textPaint)
                            }
                            forceWeatherMiSans = false
                        }
                    }
                    if (headSwap <= 0.01f) {
                        drawHeaderPass(false, countdownHeadAlpha)
                    } else if (headSwap >= 0.99f) {
                        drawHeaderPass(true, countdownHeadAlpha)
                    } else {
                        drawHeaderPass(false, countdownHeadAlpha * (1f - headSwap))
                        drawHeaderPass(true, countdownHeadAlpha * headSwap)
                    }
                }
            }

            // Ringing bell header (`ringB`)
            val ringHeadAlpha = alpha * morph * ringB
            if (ringHeadAlpha > 0.01f) {
                forceWeatherMiSans = true
                val bellSz = (24f * s).coerceIn(14f, 58f)
                val labelSz = (16f * s).coerceIn(11f, 44f)
                val gap = (7f * s).coerceIn(3f, 18f)
                val labelText = timer.label.ifBlank { "Timer" }
                applyFont(null, null, bold = false)
                textPaint.textSize = labelSz
                val lw = textPaint.measureText(ellipsize(labelText, w * 0.7f))
                val rowLeft = cx - (bellSz + gap + lw) * 0.5f
                val badgeY = activeHeaderCy
                val bellBmp = alarmAsset("clock.webp")
                if (bellBmp != null) {
                    bitmapPaint.alpha = (ringHeadAlpha * 255f).roundToInt().coerceIn(0, 255)
                    dstRect.set(rowLeft, badgeY - bellSz * 0.5f, rowLeft + bellSz, badgeY + bellSz * 0.5f)
                    canvas.drawBitmap(bellBmp, null, dstRect, bitmapPaint)
                    bitmapPaint.alpha = 255
                }
                val lFm = textPaint.fontMetrics
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = withAlpha(0xFFCB8A77.toInt(), ringHeadAlpha)
                canvas.drawText(ellipsize(labelText, w * 0.75f), rowLeft + bellSz + gap, badgeY - (lFm.ascent + lFm.descent) * 0.5f, textPaint)
                forceWeatherMiSans = false
            }

            // 2. Setter controls (`-`, `+`, inline play, status, preset chips, `Start` capsule pill) fade/shrink cleanly before active buttons enter!
            val setterUiFade = Tween.easeInOut(((0.44f - morph) / 0.44f).coerceIn(0f, 1f))
            val setterControlsAlpha = alpha * setterUiFade
            if (setterControlsAlpha > 0.01f) {
                val canHitSetter = recordTouchBounds && !timer.active && morph < 0.35f
                val ctrlScale = 1f - 0.24f * (1f - setterUiFade)
                forceWeatherMiSans = false
                if (adjBtnSz > 0f) {
                    val minusCx = setterGroupLeft + adjBtnSz * 0.5f
                    val plusCx = setterGroupLeft + adjBtnSz + setterGap + setterTimeW + (if (setterTimeW > 0f) setterGap else 0f) + adjBtnSz * 0.5f
                    val minusS = adjBtnSz * ctrlScale * tapPunch(minusPulseAtMs, nowMs)
                    val plusS = adjBtnSz * ctrlScale * tapPunch(plusPulseAtMs, nowMs)
                    drawCircleThemedButton(canvas, minusCx, setterRowCy, minusS, setterControlsAlpha, theme, 0, XIAOMI_BTN_MINUS, drawGlassBackground, palette = palette)
                    drawCircleThemedButton(canvas, plusCx, setterRowCy, plusS, setterControlsAlpha, theme, 0, XIAOMI_BTN_PLUS, drawGlassBackground, palette = palette)
                    if (canHitSetter) {
                        val pad = adjBtnSz * 0.85f
                        localMinusBounds.set(minusCx - pad, setterRowCy - pad, minusCx + pad, setterRowCy + pad)
                        localPlusBounds.set(plusCx - pad, setterRowCy - pad, plusCx + pad, setterRowCy + pad)
                    }
                    if (inlineStartSz > 0f) {
                        val playCx = setterGroupLeft + setterGroupW - inlineStartSz * 0.5f
                        val playS = inlineStartSz * ctrlScale * tapPunch(startPulseAtMs, nowMs)
                        drawCircleThemedButton(canvas, playCx, setterRowCy, playS, setterControlsAlpha, theme, accentRole, XIAOMI_BTN_PLAY, drawGlassBackground, palette = palette, usePrimaryFill = true)
                        if (canHitSetter) {
                            val pad = inlineStartSz * 0.80f
                            localStartBounds.set(playCx - pad, setterRowCy - pad, playCx + pad, setterRowCy + pad)
                        }
                    }
                }
                if (setterStatusStr.isNotBlank()) {
                    val statusCy = setterRowCy + setterMainRowH * 0.5f + setterVGap + setterStatusSz * 0.55f
                    applyFont(face, typeface, bold = false)
                    textPaint.textSize = fitTextSize(setterStatusStr, w * 0.92f, setterStatusSz, minSize = 10f)
                    textPaint.textAlign = if (centeredSetter) Paint.Align.CENTER else Paint.Align.LEFT
                    textPaint.color = withAlpha(setterStatusRole, setterControlsAlpha)
                    val sFm = textPaint.fontMetrics
                    canvas.drawText(ellipsize(setterStatusStr, w * 0.94f), if (centeredSetter) cx else l, statusCy - (sFm.ascent + sFm.descent) * 0.5f, textPaint)
                }
                if (showChips) {
                    val chipW = minOf((w - 20f * scale) / 3f, 84f * scale) * (0.85f + 0.15f * setterUiFade)
                    val chipGap = (8f * scale).coerceIn(5f, 16f)
                    val chipsTotalW = chipW * 3f + chipGap * 2f
                    val chipStartX = if (centeredSetter) cx - chipsTotalW * 0.5f else l
                    val chipTop = b - actionBarH - (if (actionBarH > 0f) 10f * scale else 0f) - chipsH + (1f - setterUiFade) * 14f * scale
                    val labels = arrayOf("1m", "5m", "10m")
                    for (idx in presetChipValues.indices) {
                        val cl = chipStartX + idx * (chipW + chipGap)
                        rectTmp.set(cl, chipTop, cl + chipW, chipTop + chipsH)
                        val glow = chipGlowAlpha[idx].coerceIn(0f, 1f)
                        val glassTint = withAlpha(blendArgb(0x28FFFFFF, withAlpha(accentRole, 0.56f), glow), setterControlsAlpha)
                        val chipGlass = drawGlassBackground(canvas, rectTmp, chipsH * 0.5f, glassTint, true)
                        if (!chipGlass) {
                            val flatFill = if (isMatYou) {
                                blendArgb(palette.surfaceContainer, palette.primaryContainer, glow)
                            } else {
                                blendArgb(0x24FFFFFF, withAlpha(accentRole, 0.42f), glow)
                            }
                            barPaint.color = withAlpha(flatFill, setterControlsAlpha)
                            canvas.drawRoundRect(rectTmp, chipsH * 0.5f, chipsH * 0.5f, barPaint)
                        }
                        applyFont(face, typeface, bold = glow > 0.5f)
                        textPaint.textSize = (chipsH * 0.48f).coerceIn(11f, 20f)
                        textPaint.textAlign = Paint.Align.CENTER
                        val chipTextCol = if (isMatYou) blendArgb(palette.onSurfaceVariant, palette.onPrimaryContainer, glow) else 0xFFFFFFFF.toInt()
                        textPaint.color = withAlpha(chipTextCol, setterControlsAlpha)
                        val cFm = textPaint.fontMetrics
                        canvas.drawText(labels[idx], cl + chipW * 0.5f, chipTop + chipsH * 0.5f - (cFm.ascent + cFm.descent) * 0.5f, textPaint)
                        if (canHitSetter) {
                            val targetBounds = when (idx) {
                                0 -> localPreset1Bounds
                                1 -> localPreset2Bounds
                                else -> localPreset3Bounds
                            }
                            targetBounds.set(cl - 5f, chipTop - 5f, cl + chipW + 5f, chipTop + chipsH + 5f)
                        }
                    }
                }
                if (showBottomActionBar) {
                    val punch = tapPunch(startPulseAtMs, nowMs)
                    val pillW = minOf(w * 0.72f, 276f * scale).coerceAtLeast(126f) * ctrlScale * punch
                    val pillH = actionBarH * ctrlScale * punch
                    val pillCx = if (centeredSetter) cx else l + pillW * 0.5f
                    val pillCy = b - actionBarH * 0.5f - 2f * scale + (1f - setterUiFade) * 10f * scale
                    val pillL = pillCx - pillW * 0.5f
                    val pillT = pillCy - pillH * 0.5f
                    rectTmp.set(pillL, pillT, pillL + pillW, pillT + pillH)
                    val pillTint = withAlpha(accentRole, setterControlsAlpha * 0.62f)
                    val pillGlass = drawGlassBackground(canvas, rectTmp, pillH * 0.5f, pillTint, true)
                    if (!pillGlass) {
                        barPaint.color = when {
                            isMatYou -> withAlpha(palette.primary, setterControlsAlpha)
                            else -> withAlpha(accentRole, setterControlsAlpha * 0.42f)
                        }
                        canvas.drawRoundRect(rectTmp, pillH * 0.5f, pillH * 0.5f, barPaint)
                        if (!isMatYou) {
                            ringPaint.color = withAlpha(0x4DFFFFFF, setterControlsAlpha)
                            ringPaint.strokeWidth = 1.6f
                            canvas.drawRoundRect(rectTmp, pillH * 0.5f, pillH * 0.5f, ringPaint)
                        }
                    }
                    val labelText = "Start"
                    val iconR = pillH * 0.22f
                    applyFont(face, typeface, bold = true)
                    textPaint.textSize = (pillH * 0.46f).coerceIn(13f, 24f)
                    val tw = textPaint.measureText(labelText)
                    val gap = 8f * scale
                    val contentStartX = pillCx - (iconR * 1.6f + gap + tw) * 0.5f
                    val pCx = contentStartX + iconR * 0.8f
                    val startInk = if (!pillGlass && isMatYou) onAccentRole else 0xFFFFFFFF.toInt()
                    glyphPath.rewind()
                    glyphPath.moveTo(pCx - iconR * 0.65f, pillCy - iconR * 0.90f)
                    glyphPath.lineTo(pCx + iconR * 0.95f, pillCy)
                    glyphPath.lineTo(pCx - iconR * 0.65f, pillCy + iconR * 0.90f)
                    glyphPath.close()
                    barPaint.color = withAlpha(startInk, setterControlsAlpha)
                    canvas.drawPath(glyphPath, barPaint)
                    val sFm = textPaint.fontMetrics
                    textPaint.textAlign = Paint.Align.LEFT
                    textPaint.color = withAlpha(startInk, setterControlsAlpha)
                    canvas.drawText(labelText, contentStartX + iconR * 1.6f + gap, pillCy - (sFm.ascent + sFm.descent) * 0.5f, textPaint)
                    if (canHitSetter) {
                        localStartBounds.set(pillL - 8f, pillT - 8f, pillL + pillW + 8f, pillT + pillH + 8f)
                    }
                }
            }

            // 3. Morphed Hero Digits (smooth font crossfade during morph; zero mid-flight size snap!)
            val countdownDigitsAlpha = alpha * (1f - ringB) * (0.86f + 0.14f * runBlendValue)
            if (countdownDigitsAlpha > 0.01f && (morph > 0.01f || cfg.showPlaceholderTime)) {
                val curDigitCx = setterDigitCx + (cx - setterDigitCx) * morph
                val curDigitCy = setterRowCy + (heroDigitCy - setterRowCy) * morph
                val curDigitSz = setterTimeSz + (activeDigitSz - setterTimeSz) * morph
                val activeAwakeCol = if (isMatYou) palette.clockColor else 0xFFFFFFFF.toInt()
                val activeAodCol = if (isMatYou) palette.onPrimaryContainer else 0xFFE6EEFF.toInt()
                val activeDigitColor = blendArgb(activeAwakeCol, activeAodCol, aodT)
                val curDigitCol = blendArgb(setterDigitsRole, activeDigitColor, morph)

                val presetElapsed = if (presetAnimAtMs != 0L) (nowMs - presetAnimAtMs).coerceAtLeast(0L) else 10_000L
                val rollingPreset = morph < 0.25f && aodT < 0.1f && presetElapsed < 260L && presetPrevMinutes != localPresetMinutes
                val cdElapsed = if (countdownChangeAtMs != 0L) (nowMs - countdownChangeAtMs).coerceAtLeast(0L) else 10_000L
                val rollingCountdown = morph >= 0.35f && aodT <= 0.05f && cdElapsed < 240L &&
                    countdownPrevStr.isNotEmpty() && countdownPrevStr != activeTimeStr &&
                    countdownPrevStr.length == activeTimeStr.length

                val miSansWeight = ((morph - 0.12f) / 0.76f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
                val drawDigitLayer = { useMiSans: Boolean, layerAlpha: Float ->
                    if (layerAlpha > 0.01f) {
                        forceWeatherMiSans = useMiSans
                        applyFont(if (useMiSans) null else face, if (useMiSans) null else typeface, bold = true)
                        textPaint.fontFeatureSettings = "tnum"
                        textPaint.textAlign = Paint.Align.CENTER
                        when {
                            rollingPreset -> {
                                val oldStr = formatTimerDigits(presetPrevMinutes.coerceIn(1, 180) * 60L)
                                val rollEase = Tween.hyperOsEaseOut((presetElapsed / 260f).coerceIn(0f, 1f))
                                drawSlidingTabularDigits(
                                    canvas, oldStr, setterStr, rollEase,
                                    curDigitCx, curDigitCy, curDigitSz, curDigitCol, layerAlpha, l, r,
                                )
                            }
                            rollingCountdown -> {
                                val rollEase = Tween.hyperOsEaseOut((cdElapsed / 240f).coerceIn(0f, 1f))
                                drawSlidingTabularDigits(
                                    canvas, countdownPrevStr, activeTimeStr, rollEase,
                                    curDigitCx, curDigitCy, curDigitSz, curDigitCol, layerAlpha, l, r,
                                )
                            }
                            else -> {
                                if (activeTimeStr == setterStr && cfg.showPlaceholderTime) {
                                    drawSlidingTabularDigits(
                                        canvas, activeTimeStr, activeTimeStr, 1f,
                                        curDigitCx, curDigitCy, curDigitSz, curDigitCol, layerAlpha, l, r,
                                    )
                                } else {
                                    // Clean two-phase swap so active and setter digits never ghost over each other.
                                    val actA = layerAlpha * Tween.easeInOut(((morph - 0.46f) / 0.46f).coerceIn(0f, 1f))
                                    val setA = if (cfg.showPlaceholderTime) {
                                        layerAlpha * Tween.easeInOut(((0.42f - morph) / 0.42f).coerceIn(0f, 1f))
                                    } else 0f
                                    if (actA > 0.01f) {
                                        drawSlidingTabularDigits(
                                            canvas, activeTimeStr, activeTimeStr, 1f,
                                            curDigitCx, curDigitCy, curDigitSz, curDigitCol, actA, l, r,
                                        )
                                    }
                                    if (setA > 0.01f) {
                                        drawSlidingTabularDigits(
                                            canvas, setterStr, setterStr, 1f,
                                            curDigitCx, curDigitCy, curDigitSz, curDigitCol, setA, l, r,
                                        )
                                    }
                                }
                            }
                        }
                        textPaint.fontFeatureSettings = null
                        forceWeatherMiSans = false
                    }
                }
                if (miSansWeight <= 0.01f) {
                    drawDigitLayer(false, countdownDigitsAlpha)
                } else if (miSansWeight >= 0.99f || (face == null && typeface == null)) {
                    drawDigitLayer(true, countdownDigitsAlpha)
                } else {
                    drawDigitLayer(false, countdownDigitsAlpha * (1f - miSansWeight))
                    drawDigitLayer(true, countdownDigitsAlpha * miSansWeight)
                }
            }

            // 4. Ringing Headline (`Time's up`) crossfading smoothly in (`ringB`)
            val ringHeadlineAlpha = alpha * morph * ringB
            if (ringHeadlineAlpha > 0.01f) {
                forceWeatherMiSans = true
                try {
                    applyFont(null, null, bold = true)
                    val titleStr = timer.alertTitle.ifBlank { "Time's up" }
                    val ringScale = 0.90f + 0.10f * ringB
                    val desiredSz = fitTextSize(titleStr, w * 0.92f, minOf(w * 0.28f, awakeAvailHeroH * 0.55f), minSize = 18f)
                    textPaint.textSize = desiredSz * ringScale
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.color = withAlpha(0xFFE7C2AD.toInt(), ringHeadlineAlpha)
                    val fm = textPaint.fontMetrics
                    canvas.drawText(ellipsize(titleStr, w * 0.94f), cx, heroDigitCy - (fm.ascent + fm.descent) * 0.5f, textPaint)
                } finally {
                    forceWeatherMiSans = false
                }
            }

            // 5. Active Timer Circular Buttons (cleanly enter after setter controls finish fading out; hidden in AOD)
            val activeBtnsAppear = Tween.easeInOut(((morph - 0.48f) / 0.52f).coerceIn(0f, 1f))
            val activeCtrlsAlpha = controlsAlpha * activeBtnsAppear
            if (activeCtrlsAlpha > 0.01f) {
                val activeBtnsPauseAlpha = activeCtrlsAlpha * (1f - ringB)
                val spread = 0.72f + 0.28f * activeBtnsAppear
                val btnGrow = (0.86f + 0.14f * activeBtnsAppear) * (0.74f + 0.26f * ctrlE)
                val offset = minOf(84f * s, w * 0.26f) * spread

                if (activeBtnsPauseAlpha > 0.01f) {
                    val toggleCx = cx - offset
                    val cancelCx = cx + offset
                    val toggleS = activeBtnSz * btnGrow * tapPunch(togglePulseAtMs, nowMs)
                    val cancelS = activeBtnSz * btnGrow * tapPunch(cancelPulseAtMs, nowMs)
                    val showPause = if (timer.active) timer.running else lastTimerWasRunning
                    drawCircleThemedButton(
                        canvas, toggleCx, activeBtnCy, toggleS, activeBtnsPauseAlpha, theme,
                        tintColor = 0, kind = if (showPause) XIAOMI_BTN_PAUSE else XIAOMI_BTN_PLAY,
                        drawGlassBackground = drawGlassBackground, palette = palette, usePrimaryFill = !showPause,
                    )
                    drawCircleThemedButton(
                        canvas, cancelCx, activeBtnCy, cancelS, activeBtnsPauseAlpha, theme,
                        tintColor = 0, kind = XIAOMI_BTN_CLOSE, drawGlassBackground = drawGlassBackground, palette = palette,
                    )
                    if (recordTouchBounds && (timer.active || morph >= 0.35f) && !timer.ringing) {
                        val half = activeBtnSz * 0.66f
                        extTimerToggleBounds.set(toggleCx - half, activeBtnCy - half, toggleCx + half, activeBtnCy + half)
                        extTimerResetBounds.set(cancelCx - half, activeBtnCy - half, cancelCx + half, activeBtnCy + half)
                    }
                }

                val dismissAlpha = activeCtrlsAlpha * ringB
                if (dismissAlpha > 0.01f) {
                    val dismissS = activeBtnSz * (0.85f + 0.15f * ringB) * (0.74f + 0.26f * ctrlE) * tapPunch(cancelPulseAtMs, nowMs)
                    drawCircleThemedButton(
                        canvas, cx, activeBtnCy, dismissS, dismissAlpha, theme,
                        tintColor = 0xCC9A5A3A.toInt(), kind = XIAOMI_BTN_CLOSE, drawGlassBackground = drawGlassBackground, palette = palette, usePrimaryFill = true,
                    )
                    if (recordTouchBounds && timer.ringing) {
                        val half = activeBtnSz * 0.68f
                        extTimerResetBounds.set(cx - half, activeBtnCy - half, cx + half, activeBtnCy + half)
                    }
                }
            }
        } finally {
            textPaint.fontFeatureSettings = null
            forceWeatherMiSans = false
        }
    }

    /** Alarm backdrop: current Material You color on Material You theme, copper-orange when on HyperOS or Glass, pure black in AOD. */
    private fun drawXiaomiAlarmBackdrop(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        theme: PanelTheme,
        palette: MaterialYouPalette,
        ringing: Boolean,
        alpha: Float,
        aodBlend: Float,
    ) {
        if (width <= 2f || height <= 2f || alpha <= 0.004f) return
        val aodT = aodBlend.coerceIn(0f, 1f)
        cardFillPaint.color = applyAlpha(0xFF000000.toInt(), alpha)
        rectTmp.set(left, top, left + width, top + height)
        canvas.drawRect(rectTmp, cardFillPaint)

        val awakeAlpha = (alpha * (1f - aodT)).coerceIn(0f, 1f)
        if (awakeAlpha <= 0.004f) return
        if (theme == PanelTheme.MATERIAL_YOU) {
            val blended = RampColor.lerp(palette.surface, palette.wallpaperPrimary, if (ringing) 0.48f else 0.30f)
            cardFillPaint.color = scaleRgb(blended, awakeAlpha)
            canvas.drawRect(rectTmp, cardFillPaint)
            return
        }
        val bg = alarmAsset("bg.webp")
        if (bg != null) {
            bitmapPaint.alpha = (awakeAlpha * 255f).roundToInt().coerceIn(0, 255)
            dstRect.set(left, top, left + width, top + height)
            canvas.drawBitmap(bg, null, dstRect, bitmapPaint)
            bitmapPaint.alpha = 255
        } else {
            cardFillPaint.color = scaleRgb(0xFF281208.toInt(), awakeAlpha)
            canvas.drawRect(rectTmp, cardFillPaint)
        }
    }

    /** Per-character odometer slide-up animation with optical vertical colon alignment across all fonts. */
    private fun drawSlidingTabularDigits(
        canvas: Canvas,
        oldStr: String,
        newStr: String,
        progress: Float,
        cx: Float,
        cy: Float,
        fontSize: Float,
        color: Int,
        alpha: Float,
        clipL: Float,
        clipR: Float,
    ) {
        val ease = progress.coerceIn(0f, 1f)
        textPaint.textSize = fontSize
        textPaint.textAlign = Paint.Align.CENTER
        val fm = textPaint.fontMetrics
        val baselineOff = -(fm.ascent + fm.descent) * 0.5f
        textPaint.getTextBounds("0", 0, 1, tmpDigitBounds)
        textPaint.getTextBounds(":", 0, 1, tmpColonBounds)
        val colonVerticalAdjust = if (tmpDigitBounds.height() > 0 && tmpColonBounds.height() > 0) {
            tmpDigitBounds.exactCenterY() - tmpColonBounds.exactCenterY()
        } else 0f

        val slotW = textPaint.measureText("0")
        val colonW = textPaint.measureText(":")
        var totalW = 0f
        for (c in newStr) totalW += if (c == ':') colonW else slotW
        val digitH = tmpDigitBounds.height().toFloat().coerceAtLeast(fontSize * 0.68f)
        val travel = digitH * 0.82f
        val clipPadY = digitH * 0.64f
        canvas.save()
        canvas.clipRect(clipL, cy - clipPadY, clipR, cy + clipPadY)
        var x = cx - totalW * 0.5f
        for (i in newStr.indices) {
            val nc = newStr[i]
            val oc = oldStr.getOrNull(i)
            val cw = if (nc == ':') colonW else slotW
            val charCx = x + cw * 0.5f
            val extraY = if (nc == ':') colonVerticalAdjust else 0f
            if (oc == nc || oc == null || ease >= 0.999f) {
                textPaint.color = withAlpha(color, alpha)
                canvas.drawText(nc.toString(), charCx, cy + baselineOff + extraY, textPaint)
            } else {
                val outA = alpha * (1f - ease)
                if (outA > 0.01f) {
                    val outExtra = if (oc == ':') colonVerticalAdjust else 0f
                    textPaint.color = withAlpha(color, outA)
                    canvas.drawText(oc.toString(), charCx, cy - travel * ease + baselineOff + outExtra, textPaint)
                }
                val inA = alpha * ease
                if (inA > 0.01f) {
                    textPaint.color = withAlpha(color, inA)
                    canvas.drawText(nc.toString(), charCx, cy + travel * (1f - ease) + baselineOff + extraY, textPaint)
                }
            }
            x += cw
        }
        canvas.restore()
    }

    /** 1:1 Xiaomi `subscreencenter` alarm foreground: AOD-centered, animated awake shift + always-accessible Cancel under pending alarms. */
    private fun drawExternalXiaomiAlarmWidget(
        canvas: Canvas,
        alarm: ExternalClockAlarm,
        theme: PanelTheme,
        palette: MaterialYouPalette,
        is24h: Boolean,
        alpha: Float,
        aodBlend: Float,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        recordTouchBounds: Boolean,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
    ) {
        val w = (r - l).coerceAtLeast(24f)
        val h = (b - t).coerceAtLeast(24f)
        val cx = (l + r) * 0.5f
        val cy = (t + b) * 0.5f
        val s = minOf(w / 215f, h / 198f).coerceIn(0.45f, 3.4f)
        val aodT = aodBlend.coerceIn(0f, 1f)
        val ctrlE = (1f - aodT).coerceIn(0f, 1f)
        val controlsAlpha = (alpha * ctrlE).coerceIn(0f, 1f)
        val isMatYou = theme == PanelTheme.MATERIAL_YOU

        val btnSize = (64f * s).coerceIn(34f, minOf(w * 0.29f, h * 0.27f, 132f).coerceAtLeast(34f))
        val awakeBtnCy = b - 6f * s - btnSize * 0.5f
        val awakeBtnTop = awakeBtnCy - btnSize * 0.5f
        val btnCy = awakeBtnCy + (1f - ctrlE) * 18f * s

        forceWeatherMiSans = true
        try {
            val iconSz = (22f * s).coerceIn(13f, 52f)
            val labelSz = (16f * s).coerceIn(11f, 40f)
            val labelGap = (7f * s).coerceIn(3f, 18f)
            val subInfo = alarm.countdownSubtext(System.currentTimeMillis())
            val msgStr = if (alarm.ringing) alarm.label else "${alarm.label} · $subInfo"

            applyFont(null, null, bold = false)
            textPaint.textSize = labelSz
            val msgText = ellipsize(msgStr, (w - iconSz - labelGap).coerceAtLeast(24f))
            val msgW = textPaint.measureText(msgText)
            val rowLeft = cx - (iconSz + labelGap + msgW) * 0.5f
            val headerH = maxOf(iconSz, labelSz * 1.15f)

            val awakeHeaderCy = t + 6f * s + headerH * 0.5f
            val awakeHeroTop = awakeHeaderCy + headerH * 0.5f + 4f * s
            val awakeHeroBottom = (awakeBtnTop - 6f * s).coerceAtLeast(awakeHeroTop + 36f)
            val awakeAvailHeroH = (awakeHeroBottom - awakeHeroTop).coerceAtLeast(36f)
            val awakeDigitCy = (awakeHeroTop + awakeHeroBottom) * 0.5f

            val aodAvailHeroH = (h - headerH - 18f * s).coerceAtLeast(48f)
            val timeStr = alarm.formatTime(is24h)
            applyFont(null, null, bold = true)
            textPaint.fontFeatureSettings = "tnum"
            val awakeDigitSz = fitTextSize(timeStr, w * 0.96f, minOf(w * 0.45f, awakeAvailHeroH * 0.90f), minSize = 18f)
            val aodDigitSz = fitTextSize(timeStr, w * 0.96f, minOf(w * 0.48f, aodAvailHeroH * 0.88f), minSize = 18f)
            val digitSz = aodDigitSz + (awakeDigitSz - aodDigitSz) * ctrlE

            textPaint.textSize = aodDigitSz
            val aodFm = textPaint.fontMetrics
            val aodDigitH = (aodFm.descent - aodFm.ascent) * 0.82f
            val aodBlockGap = (10f * s).coerceIn(4f, 22f)
            val aodBlockH = headerH + aodBlockGap + aodDigitH
            val aodHeaderCy = cy - aodBlockH * 0.5f + headerH * 0.5f
            val aodDigitCy = cy + aodBlockH * 0.5f - aodDigitH * 0.5f
            textPaint.fontFeatureSettings = null

            val headerCy = aodHeaderCy + (awakeHeaderCy - aodHeaderCy) * ctrlE
            val digitCy = aodDigitCy + (awakeDigitCy - aodDigitCy) * ctrlE

            val bellBmp = alarmAsset("clock.webp")
            val labelCol = if (isMatYou) palette.primary else if (aodT > 0.5f) 0xFF8F766E.toInt() else 0xFFCB8A77.toInt()
            if (bellBmp != null) {
                bitmapPaint.colorFilter = if (isMatYou) {
                    android.graphics.PorterDuffColorFilter(withAlpha(labelCol, alpha), android.graphics.PorterDuff.Mode.SRC_IN)
                } else null
                bitmapPaint.alpha = (alpha * 255f).roundToInt().coerceIn(0, 255)
                dstRect.set(rowLeft, headerCy - iconSz * 0.5f, rowLeft + iconSz, headerCy + iconSz * 0.5f)
                canvas.drawBitmap(bellBmp, null, dstRect, bitmapPaint)
                bitmapPaint.colorFilter = null
                bitmapPaint.alpha = 255
            }
            applyFont(null, null, bold = false)
            textPaint.textSize = labelSz
            val lFm = textPaint.fontMetrics
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = withAlpha(labelCol, alpha)
            canvas.drawText(msgText, rowLeft + iconSz + labelGap, headerCy - (lFm.ascent + lFm.descent) * 0.5f, textPaint)

            // Giant edge-to-edge alarm digits with optical colon alignment (`:` never drops).
            applyFont(null, null, bold = true)
            textPaint.fontFeatureSettings = "tnum"
            val digitCol = if (isMatYou) {
                blendArgb(palette.clockColor, palette.onPrimaryContainer, aodT)
            } else {
                blendArgb(0xFFE7C2AD.toInt(), 0xFFBEAAA1.toInt(), aodT)
            }
            drawSlidingTabularDigits(canvas, timeStr, timeStr, 1f, cx, digitCy, digitSz, digitCol, alpha, l, r)
            textPaint.fontFeatureSettings = null

            if (controlsAlpha > 0.02f) {
                val btnGrow = 0.74f + 0.26f * ctrlE
                val drawBtnSz = btnSize * btnGrow
                if (alarm.ringing) {
                    val offset = minOf(84f * s, w * 0.26f)
                    val snoozeCx = cx - offset
                    val stopCx = cx + offset
                    drawCircleThemedButton(
                        canvas, snoozeCx, btnCy, drawBtnSz, controlsAlpha, theme,
                        tintColor = if (isMatYou) 0 else 0xAA8B4E24.toInt(), kind = XIAOMI_BTN_SNOOZE, drawGlassBackground = drawGlassBackground, palette = palette,
                    )
                    drawCircleThemedButton(
                        canvas, stopCx, btnCy, drawBtnSz, controlsAlpha, theme,
                        tintColor = if (isMatYou) 0 else 0xCC9A5A3A.toInt(), kind = XIAOMI_BTN_STOP, drawGlassBackground = drawGlassBackground, palette = palette, usePrimaryFill = true,
                    )
                    if (recordTouchBounds) {
                        val half = btnSize * 0.65f
                        extAlarmSnoozeBounds.set(snoozeCx - half, btnCy - half, snoozeCx + half, btnCy + half)
                        extAlarmDismissBounds.set(stopCx - half, btnCy - half, stopCx + half, btnCy + half)
                    }
                } else {
                    drawCircleThemedButton(
                        canvas, cx, btnCy, drawBtnSz, controlsAlpha, theme,
                        tintColor = if (isMatYou) 0 else 0xAA8B4E24.toInt(), kind = XIAOMI_BTN_CLOSE, drawGlassBackground = drawGlassBackground, palette = palette,
                    )
                    if (recordTouchBounds) {
                        val half = btnSize * 0.68f
                        extAlarmDismissBounds.set(cx - half, btnCy - half, cx + half, btnCy + half)
                    }
                }
            }
        } finally {
            textPaint.fontFeatureSettings = null
            forceWeatherMiSans = false
        }
    }

    private fun drawCircleThemedButton(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        size: Float,
        alpha: Float,
        theme: PanelTheme,
        tintColor: Int,
        kind: Int,
        drawGlassBackground: (Canvas, RectF, Float, Int, Boolean) -> Boolean,
        palette: MaterialYouPalette = MaterialYouPalette.DEFAULT,
        usePrimaryFill: Boolean = false,
    ) {
        val aspect = currentPanelAspect.takeIf { it > 0.05f } ?: 1f
        val halfY = size * 0.5f
        val halfX = halfY / aspect
        rectTmp.set(cx - halfX, cy - halfY, cx + halfX, cy + halfY)

        val isMatYou = theme == PanelTheme.MATERIAL_YOU
        val glassTint = when {
            tintColor != 0 -> withAlpha(tintColor, alpha)
            isMatYou -> withAlpha(if (usePrimaryFill) palette.primary else palette.primaryContainer, alpha)
            else -> withAlpha(0x38FFFFFF, alpha)
        }
        val glassDrawn = drawGlassBackground(canvas, rectTmp, minOf(halfX, halfY), glassTint, true)

        canvas.save()
        if (abs(aspect - 1f) > 0.002f) {
            canvas.scale(1f / aspect, 1f, cx, cy)
        }
        if (!glassDrawn) {
            val fillCol = when {
                isMatYou && usePrimaryFill -> withAlpha(palette.primary, alpha)
                isMatYou && tintColor != 0 -> withAlpha(blendArgb(palette.primaryContainer, tintColor, 0.35f), alpha * 0.94f)
                isMatYou -> withAlpha(palette.primaryContainer, alpha * 0.94f)
                tintColor != 0 -> withAlpha(tintColor, alpha * 0.36f)
                else -> withAlpha(0x2BFFFFFF, alpha)
            }
            barPaint.color = fillCol
            canvas.drawCircle(cx, cy, halfY, barPaint)
            ringPaint.color = if (isMatYou) withAlpha(palette.outline, alpha * 0.55f) else withAlpha(0x40FFFFFF, alpha)
            ringPaint.strokeWidth = (size * 0.03f).coerceIn(1.2f, 3.2f)
            canvas.drawCircle(cx, cy, halfY - ringPaint.strokeWidth * 0.5f, ringPaint)
        }

        val inkColor = if (!glassDrawn && isMatYou) {
            if (usePrimaryFill) palette.onPrimary else palette.onPrimaryContainer
        } else {
            0xFFFFFFFF.toInt()
        }
        val ink = withAlpha(inkColor, alpha * 0.96f)
        when (kind) {
            XIAOMI_BTN_PAUSE -> {
                val barW = (size * 0.105f).coerceIn(3f, 16f)
                val barH = (size * 0.34f).coerceIn(10f, 52f)
                val gap = (size * 0.135f).coerceIn(4f, 22f)
                val rad = barW * 0.5f
                barPaint.color = ink
                rectTmp.set(cx - gap * 0.5f - barW, cy - barH * 0.5f, cx - gap * 0.5f, cy + barH * 0.5f)
                canvas.drawRoundRect(rectTmp, rad, rad, barPaint)
                rectTmp.set(cx + gap * 0.5f, cy - barH * 0.5f, cx + gap * 0.5f + barW, cy + barH * 0.5f)
                canvas.drawRoundRect(rectTmp, rad, rad, barPaint)
            }
            XIAOMI_BTN_PLAY -> {
                val r = size * 0.21f
                val ox = size * 0.03f
                glyphPath.rewind()
                glyphPath.moveTo(cx + ox - r * 0.72f, cy - r * 0.95f)
                glyphPath.lineTo(cx + ox + r * 0.95f, cy)
                glyphPath.lineTo(cx + ox - r * 0.72f, cy + r * 0.95f)
                glyphPath.close()
                barPaint.color = ink
                canvas.drawPath(glyphPath, barPaint)
            }
            XIAOMI_BTN_MINUS -> {
                val bw = (size * 0.40f).coerceIn(10f, 52f)
                val bh = (size * 0.085f).coerceIn(2.5f, 8.5f)
                barPaint.color = ink
                rectTmp.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f)
                canvas.drawRoundRect(rectTmp, bh * 0.5f, bh * 0.5f, barPaint)
            }
            XIAOMI_BTN_PLUS -> {
                val bw = (size * 0.40f).coerceIn(10f, 52f)
                val bh = (size * 0.085f).coerceIn(2.5f, 8.5f)
                barPaint.color = ink
                rectTmp.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f)
                canvas.drawRoundRect(rectTmp, bh * 0.5f, bh * 0.5f, barPaint)
                rectTmp.set(cx - bh * 0.5f, cy - bw * 0.5f, cx + bh * 0.5f, cy + bw * 0.5f)
                canvas.drawRoundRect(rectTmp, bh * 0.5f, bh * 0.5f, barPaint)
            }
            XIAOMI_BTN_STOP -> {
                val sq = size * 0.19f
                barPaint.color = ink
                rectTmp.set(cx - sq, cy - sq, cx + sq, cy + sq)
                canvas.drawRoundRect(rectTmp, sq * 0.35f, sq * 0.35f, barPaint)
            }
            XIAOMI_BTN_SNOOZE -> {
                applyFont(null, null, bold = true)
                textPaint.textSize = (size * 0.33f).coerceIn(11f, 32f)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = ink
                val fm = textPaint.fontMetrics
                canvas.drawText("Zzz", cx, cy - (fm.ascent + fm.descent) * 0.5f, textPaint)
            }
            else -> {
                val xBmp = timerAsset("x.webp")
                if (xBmp != null) {
                    val xHalf = size * 0.20f
                    bitmapPaint.colorFilter = if (!glassDrawn && isMatYou) {
                        android.graphics.PorterDuffColorFilter(ink, android.graphics.PorterDuff.Mode.SRC_IN)
                    } else null
                    bitmapPaint.alpha = (alpha * 255f).roundToInt().coerceIn(0, 255)
                    dstRect.set(cx - xHalf, cy - xHalf, cx + xHalf, cy + xHalf)
                    canvas.drawBitmap(xBmp, null, dstRect, bitmapPaint)
                    bitmapPaint.colorFilter = null
                    bitmapPaint.alpha = 255
                } else {
                    ringPaint.color = ink
                    ringPaint.strokeWidth = (size * 0.08f).coerceIn(2.5f, 8f)
                    val d = size * 0.16f
                    canvas.drawLine(cx - d, cy - d, cx + d, cy + d, ringPaint)
                    canvas.drawLine(cx + d, cy - d, cx - d, cy + d, ringPaint)
                }
            }
        }
        canvas.restore()
    }



    private fun drawHourglassOrClock(
        canvas: Canvas,
        theme: PanelTheme,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
    ) {
        val sandglass = timerAsset("sandglass.webp")
        if (sandglass != null) {
            bitmapPaint.colorFilter = android.graphics.PorterDuffColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN)
            dstRect.set(x, y, x + size, y + size)
            canvas.drawBitmap(sandglass, null, dstRect, bitmapPaint)
            bitmapPaint.colorFilter = null
        } else {
            Glyphs.draw(canvas, PanelIcons.CLOCK, theme, x, y, size, color, iconPaint, false)
        }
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
