package com.newrearui.launcher.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.newrearui.launcher.data.ConfigStore
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * Tracks real daily phone steps using Android's low-power hardware [Sensor.TYPE_STEP_COUNTER],
 * accumulating today's steps and 12 two-hour buckets (`00:00..24:00`) into [ConfigStore].
 */
class PhoneStepTracker(
    private val context: Context,
    private val wallNow: () -> Long = System::currentTimeMillis,
    private val elapsedNow: () -> Long = SystemClock::elapsedRealtime,
    private val dayNow: () -> String = { java.time.Instant.ofEpochMilli(wallNow()).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() },
    private val hourNow: () -> Int = { Calendar.getInstance().apply { timeInMillis = wallNow() }.get(Calendar.HOUR_OF_DAY) },
    private val bootCountNow: () -> Int = {
        android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
    },
    private val onStepsUpdated: (steps: Int, buckets: List<Int>) -> Unit,
) : SensorEventListener {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val stepSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
    @Volatile private var registered = false
    private var sensorThread: android.os.HandlerThread? = null
    private var lastSensorNanos = -1L

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED

    @Synchronized fun start() {
        refreshDay()
        if (registered || stepSensor == null || !hasPermission()) return
        // Deliver step samples on a thread of their own: each one writes the config and
        // pushes a payload, which must not run on the main thread shared with the UI.
        val thread = android.os.HandlerThread("phone-steps").apply { start() }
        // Set registered before registerListener so the immediate cached step-counter
        // callback on phone-steps is never dropped before this call returns.
        registered = true
        val ok = try {
            sensorManager?.registerListener(
                this, stepSensor, SensorManager.SENSOR_DELAY_NORMAL, android.os.Handler(thread.looper),
            ) == true
        } catch (_: SecurityException) {
            false // Permission changed while registering.
        }
        if (ok) {
            sensorThread = thread
        } else {
            registered = false
            thread.quitSafely()
        }
    }

    @Synchronized fun stop() {
        if (!registered) return
        registered = false
        sensorManager?.unregisterListener(this)
        sensorThread?.quitSafely()
        sensorThread = null
    }

    fun refreshIfPermitted() {
        refreshDay()
        if (hasPermission()) {
            start()
            if (registered) runCatching { sensorManager?.flush(this) }
        } else {
            stop()
        }
    }

    @Synchronized fun resetToday() {
        val today = dayNow()
        prefs.edit()
            .putString(KEY_DAY, today)
            .putString(KEY_BUCKETS, "0,0,0,0,0,0,0,0,0,0,0,0")
            .apply()
        val zeros = List(12) { 0 }
        persistToConfig(0, zeros)
        onStepsUpdated(0, zeros)
    }

    // The polling worker also checks midnight. It must not clear buckets between
    // recording a sensor sample and publishing its new total.
    @Synchronized fun refreshDay() {
        val today = dayNow()
        val previous = prefs.getString(KEY_DAY, null)
        if (previous == today) return
        val sampleDay = prefs.getString(KEY_SAMPLE_DAY, previous)
        val editor = prefs.edit().putString(KEY_DAY, today)
        if (previous != null && today < previous) {
            // Clock or timezone moved backward across midnight: keep today's buckets synced
            // without poisoning sampleDay against the shifted local date.
            editor.putString(KEY_SAMPLE_DAY, today).apply()
            return
        }
        editor.putString(KEY_SAMPLE_DAY, sampleDay)
            .putString(KEY_BUCKETS, "0,0,0,0,0,0,0,0,0,0,0,0").apply()
        val zeros = List(12) { 0 }
        persistToConfig(0, zeros)
        onStepsUpdated(0, zeros)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!registered || event.sensor.type != Sensor.TYPE_STEP_COUNTER || event.timestamp <= lastSensorNanos) return
        val value = event.values.firstOrNull()?.takeIf { it.isFinite() && it >= 0f } ?: return
        lastSensorNanos = event.timestamp
        recordSteps(value.roundToInt())
    }

    @Synchronized internal fun recordSteps(raw: Int) {
        if (raw < 0) return
        val today = dayNow()
        val bootCount = runCatching(bootCountNow).getOrDefault(-1)
        val elapsed = elapsedNow()
        val savedDay = prefs.getString(KEY_DAY, null)
        val sampleDay = prefs.getString(KEY_SAMPLE_DAY, savedDay)
        val savedBoot = prefs.getInt(KEY_BOOT_COUNT, -1)
        val lastElapsed = prefs.getLong(KEY_LAST_ELAPSED, -1L)
        val lastRaw = prefs.getInt(KEY_LAST_RAW, -1)
        val clockBack = savedDay != null && today < savedDay
        val buckets = if (savedDay == today || clockBack) loadBuckets() else IntArray(12)
        val baselineSameDay = sampleDay == today || (clockBack && sampleDay == savedDay)
        val newCounter = raw < lastRaw ||
            (bootCount >= 0 && savedBoot >= 0 && bootCount != savedBoot) ||
            (lastElapsed >= 0L && elapsed < lastElapsed)
        val delta = when {
            // A cumulative sample spanning midnight cannot tell which steps were today.
            // Establish today's baseline rather than importing yesterday's backlog.
            lastRaw < 0 || !baselineSameDay -> 0
            newCounter -> raw
            else -> (raw - lastRaw).coerceAtLeast(0)
        }

        if (delta > 0) {
            val hour = hourNow().coerceIn(0, 23)
            val bucketIdx = (hour / 2).coerceIn(0, 11)
            buckets[bucketIdx] = (buckets[bucketIdx].toLong() + delta).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

        val totalToday = buckets.sumOf { it.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val bucketList = buckets.toList()

        val changed = delta > 0 || savedDay != today || lastRaw < 0
        prefs.edit()
            .putString(KEY_DAY, today)
            .putString(KEY_SAMPLE_DAY, today)
            .putInt(KEY_BOOT_COUNT, bootCount)
            .putLong(KEY_LAST_ELAPSED, elapsed)
            .putInt(KEY_LAST_RAW, raw)
            .putString(KEY_BUCKETS, buckets.joinToString(","))
            .apply()

        if (changed) {
            persistToConfig(totalToday, bucketList)
            onStepsUpdated(totalToday, bucketList)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun loadBuckets(): IntArray {
        val raw = prefs.getString(KEY_BUCKETS, null).orEmpty()
        if (raw.isEmpty()) return IntArray(12)
        val parts = raw.split(',')
        return IntArray(12) { idx -> parts.getOrNull(idx)?.toIntOrNull()?.coerceAtLeast(0) ?: 0 }
    }

    private fun persistToConfig(steps: Int, buckets: List<Int>) {
        ConfigStore(context).update { cur ->
            if (cur.fitnessSteps != steps || cur.fitnessStepBuckets != buckets) {
                cur.copy(fitnessSteps = steps, fitnessStepBuckets = buckets)
            } else {
                cur
            }
        }
    }

    companion object {
        private const val PREFS = "phone_step_tracker"
        private const val KEY_DAY = "day"
        private const val KEY_SAMPLE_DAY = "sample_day"
        private const val KEY_BOOT_COUNT = "boot_count"
        private const val KEY_LAST_ELAPSED = "last_elapsed"
        private const val KEY_LAST_RAW = "last_raw"
        private const val KEY_BUCKETS = "buckets"

        fun hasPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
                PackageManager.PERMISSION_GRANTED
    }
}
