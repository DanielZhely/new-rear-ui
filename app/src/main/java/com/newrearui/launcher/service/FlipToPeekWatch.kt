package com.newrearui.launcher.service

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.rear.RearActivity
import com.newrearui.launcher.rear.ShizukuBridge
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dual-proximity Flip-to-peek watcher running in [RearPanelService]'s foreground process
 * (so wake-up proximity sensors still fire while the rear screen and `:rear` process are off).
 *
 * Active ONLY when Always-on display is OFF and Flip-to-peek is ON.
 * Uses the front wake-up proximity sensor ([Sensor.TYPE_PROXIMITY]) and rear wake-up proximity
 * sensor (`xiaomi.sensor.proxmity_back`). When front == 0 and rear > front, wakes the rear
 * screen in exact AOD look for [durationMs] (5..30s). Flipping back (front > 0 or rear covered)
 * immediately sleeps the rear screen until front == 0 and rear > front again.
 */
class FlipToPeekWatch(
    private val context: Context,
    private val bridge: ShizukuBridge,
) {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val handler = Handler(Looper.getMainLooper())
    private val mode = FlipToPeekMode()
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "flip-to-peek").apply { isDaemon = true }
    }
    private val wakeLock by lazy {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NewRearUi:flip-peek")
            .apply { setReferenceCounted(false) }
    }
    private val wakeToken = AtomicInteger(0)
    private var peekStarted = false

    private fun current(token: Int) = wakeToken.get() == token && enabled && !stopped

    @Synchronized private fun signalPeek(token: Int, start: Boolean): Boolean {
        if (!current(token) || (!start && !peekStarted)) return false
        peekStarted = start
        val action = if (start) RearActivity.ACTION_FLIP_PEEK_START else RearActivity.ACTION_FLIP_PEEK_END
        context.sendBroadcast(Intent(action).setPackage(context.packageName))
        return true
    }

    @Synchronized private fun invalidatePeek(end: Boolean) {
        wakeToken.incrementAndGet()
        if (peekStarted && end) {
            context.sendBroadcast(Intent(RearActivity.ACTION_FLIP_PEEK_END).setPackage(context.packageName))
        }
        peekStarted = false
        if (wakeLock.isHeld) runCatching { wakeLock.release() }
    }

    /**
     * Prefer Xiaomi's hardware `xiaomi.sensor.nonui` wake-up sensor (which HyperOS SystemUI
     * already keeps active 24/7 for front pocket/face-down detection). Holding Android's
     * ultrasonic `android.sensor.proximity` wake-up sensor continuously on HyperOS conflicts
     * with front-screen AOD; only fall back to `TYPE_PROXIMITY` on devices without `nonui`.
     */
    private var frontUsesNonUi = false
    private val frontSensor: Sensor? by lazy {
        val all = sensors.getSensorList(Sensor.TYPE_ALL)
        val nonUi = all.filter { it.stringType == "xiaomi.sensor.nonui" }
        val pickedNonUi = nonUi.firstOrNull { it.isWakeUpSensor } ?: nonUi.firstOrNull()
        if (pickedNonUi != null) {
            frontUsesNonUi = true
            Log.i(TAG, "front sensor (NonUi): ${pickedNonUi.name} (${pickedNonUi.stringType}), wake-up ${pickedNonUi.isWakeUpSensor}")
            pickedNonUi
        } else {
            frontUsesNonUi = false
            (sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY, true)
                ?: sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)).also {
                if (it == null) Log.w(TAG, "no front proximity sensor — flip-to-peek unavailable")
                else Log.i(TAG, "front proximity sensor: ${it.name} (${it.stringType}), wake-up ${it.isWakeUpSensor}, range ${it.maximumRange}")
            }
        }
    }

    private val rearSensor: Sensor? by lazy {
        val all = sensors.getSensorList(Sensor.TYPE_ALL)
        val rear = Regex("(?i)prox.*(back|rear|sub)|(back|rear|sub).*prox")
        val backs = all.filter { it.stringType == "xiaomi.sensor.proxmity_back" }
            .ifEmpty { all.filter { rear.containsMatchIn(it.stringType) || rear.containsMatchIn(it.name) } }
        (backs.firstOrNull { it.isWakeUpSensor } ?: backs.firstOrNull()).also {
            if (it == null) Log.w(TAG, "no rear proximity sensor — flip-to-peek unavailable")
            else Log.i(TAG, "rear proximity sensor: ${it.name} (${it.stringType}), wake-up ${it.isWakeUpSensor}, range ${it.maximumRange}")
        }
    }

    @Volatile private var enabled = false
    @Volatile private var durationMs = PanelConfig.FLIP_TO_PEEK_DEFAULT_SECONDS * 1_000L
    private var watching = false
    @Volatile private var stopped = false

    fun syncConfig(config: PanelConfig) {
        if (stopped) return
        val nextEnabled = !config.alwaysOn && config.flipToPeek
        durationMs = PanelConfig.normalizeFlipToPeekSeconds(config.flipToPeekSeconds) * 1_000L
        if (nextEnabled == enabled) {
            if (enabled && !watching) watch(true)
            return
        }
        enabled = nextEnabled
        if (!nextEnabled) {
            handler.removeCallbacks(due)
            mode.reset()
            watch(false)
            invalidatePeek(end = true)
        } else {
            mode.reset()
            watch(true)
        }
    }

    /** Called when the user explicitly unlocks out of Flip-to-peek AOD into the interactive panel. */
    fun onUserUnlocked() {
        if (stopped || !enabled) return
        invalidatePeek(end = false)
        mode.onUserUnlocked()
        schedule()
    }

    fun stop() {
        if (stopped) return
        stopped = true
        enabled = false
        handler.removeCallbacks(due)
        mode.reset()
        watch(false)
        invalidatePeek(end = true)
        worker.shutdownNow()
    }

    private fun watch(on: Boolean) {
        if (on == watching) return
        val f = frontSensor
        val r = rearSensor
        if (on && (f == null || r == null)) {
            Log.w(TAG, "flip-to-peek requires both front and rear proximity sensors (front=${f != null}, rear=${r != null})")
            return
        }
        watching = on
        if (on) {
            // Hardware NonUi already debounces face-down in the sensor hub -> 0ms software settle.
            mode.setSettleMs(if (frontUsesNonUi) 0L else 80L)
            sensors.registerListener(frontListener, f, SensorManager.SENSOR_DELAY_FASTEST)
            sensors.registerListener(rearListener, r, SensorManager.SENSOR_DELAY_FASTEST)
            Log.i(TAG, "flip-to-peek: watching dual sensors (${durationMs / 1000}s, nonUi=$frontUsesNonUi)")
        } else {
            watching = false
            sensors.unregisterListener(frontListener)
            sensors.unregisterListener(rearListener)
            Log.i(TAG, "flip-to-peek: stopped watching")
        }
    }

    private val frontListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (stopped || !enabled || !watching || e.values.firstOrNull()?.isFinite() != true) return
            // NonUi reports >0 (1.0/2.0) when front is covered/face-down and 0.0 when uncovered;
            // normalize to proximity distance (0f = covered, 5f = open) for FlipToPeekMode.
            val proxValue = if (frontUsesNonUi) {
                if (e.values[0] > 0.5f) 0f else 5f
            } else {
                e.values[0]
            }
            act(mode.readingFront(proxValue, SystemClock.uptimeMillis(), durationMs))
            schedule()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val rearListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (stopped || !enabled || !watching || e.values.firstOrNull()?.isFinite() != true) return
            act(mode.readingRear(e.values[0], SystemClock.uptimeMillis(), durationMs))
            schedule()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val due = Runnable {
        if (stopped || !enabled) return@Runnable
        act(mode.due(SystemClock.uptimeMillis(), durationMs))
        schedule()
    }

    private fun schedule() {
        handler.removeCallbacks(due)
        val at = mode.nextDueAt()
        if (at >= 0L && watching && enabled) {
            handler.postAtTime(due, at)
        }
    }

    private fun act(action: FlipToPeekMode.Act) {
        if (stopped) return
        when (action) {
            FlipToPeekMode.Act.PEEK_START -> startPeek()
            FlipToPeekMode.Act.PEEK_SLEEP_FLIPPED_BACK -> sleepPeek("flipped back")
            FlipToPeekMode.Act.PEEK_SLEEP_TIMEOUT -> sleepPeek("timeout (${durationMs / 1000}s)")
            FlipToPeekMode.Act.NONE -> Unit
        }
    }

    private fun startPeek() {
        if (worker.isShutdown) return
        val secs = durationMs / 1000L
        Log.i(TAG, "flip-to-peek: face-down (front=0, rear>0) — waking rear in static AOD mode for ${secs}s")
        val token = wakeToken.incrementAndGet()
        wakeLock.acquire(WAKE_HOLD_MS)
        runCatching {
            worker.execute {
                try {
                    if (!current(token)) return@execute
                    if (bridge.guestOnTop() == true || bridge.isPocketed()) {
                        Log.i(TAG, "flip-to-peek: skipped (guestOnTop or pocketed)")
                        signalPeek(token, start = false)
                        handler.post {
                            if (current(token)) {
                                mode.onUserUnlocked()
                                schedule()
                            }
                        }
                        return@execute
                    }
                    // Enter static AOD just before waking, only after both guards pass.
                    if (!signalPeek(token, start = true)) return@execute
                    bridge.setDozing(false)
                    if (!current(token)) return@execute
                    bridge.wake("flip-to-peek")
                    // Re-confirm in case :rear resumed right after the wake.
                    signalPeek(token, start = true)
                } finally {
                    if (wakeToken.get() == token && wakeLock.isHeld) {
                        runCatching { wakeLock.release() }
                    }
                }
            }
        }.onFailure {
            if (wakeToken.get() == token && wakeLock.isHeld) {
                runCatching { wakeLock.release() }
            }
        }
    }

    private fun sleepIfStillCurrent(token: Int): Boolean {
        if (!current(token)) return false
        bridge.setDozing(true)
        if (!current(token) || !bridge.sleepDisplay()) {
            bridge.setDozing(false)
            return false
        }
        return true
    }

    private fun sleepPeek(reason: String) {
        if (worker.isShutdown) return
        Log.i(TAG, "flip-to-peek: $reason — turning rear screen off")
        val token = wakeToken.incrementAndGet()
        wakeLock.acquire(WAKE_HOLD_MS)
        runCatching {
            worker.execute {
                try {
                    if (!signalPeek(token, start = false)) return@execute
                    if (bridge.guestOnTop() == true || bridge.isPocketed()) return@execute
                    sleepIfStillCurrent(token)
                } finally {
                    if (wakeToken.get() == token && wakeLock.isHeld) {
                        runCatching { wakeLock.release() }
                    }
                }
            }
        }.onFailure {
            if (wakeToken.get() == token && wakeLock.isHeld) {
                runCatching { wakeLock.release() }
            }
        }
    }

    private companion object {
        const val TAG = "NewRearUiFlipPeek"
        const val WAKE_HOLD_MS = 3_000L
    }
}
