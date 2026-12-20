package dev.kb896.aiusage.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.kb896.aiusage.data.ConfigStore
import java.time.LocalDate
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * Tracks real daily phone steps using Android's low-power hardware [Sensor.TYPE_STEP_COUNTER],
 * accumulating today's steps and 12 two-hour buckets (`00:00..24:00`) into [ConfigStore].
 */
class PhoneStepTracker(
    private val context: Context,
    private val onStepsUpdated: (steps: Int, buckets: List<Int>) -> Unit,
) : SensorEventListener {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val stepSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
    private var registered = false

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED

    fun start() {
        if (registered || stepSensor == null || !hasPermission()) return
        registered = sensorManager?.registerListener(this, stepSensor, SensorManager.SENSOR_DELAY_NORMAL) == true
    }

    fun stop() {
        if (!registered) return
        sensorManager?.unregisterListener(this)
        registered = false
    }

    fun refreshIfPermitted() {
        if (hasPermission()) {
            start()
            sensorManager?.flush(this)
        } else {
            stop()
        }
    }

    fun resetToday() {
        val today = LocalDate.now().toString()
        prefs.edit()
            .putString(KEY_DAY, today)
            .putString(KEY_BUCKETS, "0,0,0,0,0,0,0,0,0,0,0,0")
            .apply()
        val zeros = List(12) { 0 }
        persistToConfig(0, zeros)
        onStepsUpdated(0, zeros)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_STEP_COUNTER) return
        val raw = event.values.firstOrNull()?.roundToInt()?.coerceAtLeast(0) ?: return
        val today = LocalDate.now().toString()
        val bootId = (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000L

        val savedDay = prefs.getString(KEY_DAY, null)
        val savedBoot = prefs.getLong(KEY_BOOT_ID, -1L)
        val lastRaw = prefs.getInt(KEY_LAST_RAW, -1)

        val buckets = if (savedDay == today) loadBuckets() else IntArray(12)
        val delta = when {
            lastRaw < 0 -> 0
            // Reboot detected (hardware counter resets to 0 on reboot)
            raw < lastRaw || (savedBoot > 0 && kotlin.math.abs(bootId - savedBoot) > 5L) -> raw
            else -> (raw - lastRaw).coerceAtLeast(0)
        }

        if (delta > 0) {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            val bucketIdx = (hour / 2).coerceIn(0, 11)
            buckets[bucketIdx] = (buckets[bucketIdx] + delta).coerceAtLeast(0)
        }

        val totalToday = buckets.sum().coerceAtLeast(0)
        val bucketList = buckets.toList()

        val changed = delta > 0 || savedDay != today || lastRaw < 0
        prefs.edit()
            .putString(KEY_DAY, today)
            .putLong(KEY_BOOT_ID, bootId)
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
        val store = ConfigStore(context)
        val cur = store.load()
        if (cur.fitnessSteps != steps || cur.fitnessStepBuckets != buckets) {
            store.save(cur.copy(fitnessSteps = steps, fitnessStepBuckets = buckets))
        }
    }

    companion object {
        private const val PREFS = "phone_step_tracker"
        private const val KEY_DAY = "day"
        private const val KEY_BOOT_ID = "boot_id"
        private const val KEY_LAST_RAW = "last_raw"
        private const val KEY_BUCKETS = "buckets"

        fun hasPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
                PackageManager.PERMISSION_GRANTED
    }
}
