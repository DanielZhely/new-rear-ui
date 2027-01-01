package com.newrearui.launcher.rear

import android.content.Context
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import java.util.concurrent.Executors
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Tactile cues used across TergoUI's own UI (rear panel, overlays, toolbox, and front settings).
 * Guest apps emit their own haptics untouched.
 */
enum class HapticCue(val effectId: Int, val minCooldownMs: Long) {
    TICK(VibrationEffect.EFFECT_TICK, 24L),
    CLICK(VibrationEffect.EFFECT_CLICK, 32L),
    CONFIRM(VibrationEffect.EFFECT_DOUBLE_CLICK, 50L),
    THUD(VibrationEffect.EFFECT_HEAVY_CLICK, 50L),
}

/**
 * Lightweight, non-blocking haptic helper using prebaked rich-tap hardware effects with
 * cooldown throttling, discrete step trackers, and threshold latches with hysteresis.
 */
object RearHaptics {

    private const val SETTING_CACHE_MS = 1_500L

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tgo-haptics").apply { isDaemon = true }
    }
    private val touchAttrs = VibrationAttributes.Builder()
        .setUsage(VibrationAttributes.USAGE_TOUCH)
        .build()

    @Volatile private var cachedVibrator: Vibrator? = null
    @Volatile private var checkedEnabledAt = 0L
    @Volatile private var cachedEnabled = true
    private val lastPlayedAt = LongArray(HapticCue.entries.size)
    private val playLock = Any()

    /** Warms the vibrator reference off the caller thread. */
    fun warm(context: Context?) {
        val app = context?.applicationContext ?: context ?: return
        runCatching {
            worker.execute {
                vibratorOf(app)
                systemEnabled(app, SystemClock.uptimeMillis())
            }
        }
    }

    /** Plays [cue] asynchronously if system touch feedback is enabled and cooldown elapsed. */
    fun play(context: Context?, cue: HapticCue) {
        val app = context?.applicationContext ?: context ?: return
        val now = SystemClock.uptimeMillis()
        synchronized(playLock) {
            val idx = cue.ordinal
            if (now - lastPlayedAt[idx] < cue.minCooldownMs) return
            lastPlayedAt[idx] = now
        }
        runCatching {
            worker.execute {
                val vib = vibratorOf(app) ?: return@execute
                if (!vib.hasVibrator() || !systemEnabled(app, now)) return@execute
                runCatching {
                    vib.vibrate(VibrationEffect.createPredefined(cue.effectId), touchAttrs)
                }
            }
        }
    }

    private fun vibratorOf(context: Context): Vibrator? {
        cachedVibrator?.let { return it }
        val v = runCatching {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        }.getOrNull() ?: runCatching {
            context.getSystemService(Vibrator::class.java)
        }.getOrNull()
        if (v != null) cachedVibrator = v
        return v
    }

    private fun systemEnabled(context: Context, now: Long): Boolean {
        if (now - checkedEnabledAt < SETTING_CACHE_MS) return cachedEnabled
        val enabled = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
        }.getOrDefault(true)
        checkedEnabledAt = now
        cachedEnabled = enabled
        return enabled
    }

    /**
     * Tracks discrete step crossings along a continuous slider or scrub range so ticks fire
     * only when crossing a detent, never on every touch frame.
     */
    class StepTracker {
        private var lastStep = Int.MIN_VALUE

        fun reset() {
            lastStep = Int.MIN_VALUE
        }

        fun primeFraction(fraction: Float, steps: Int = 12) {
            val clamped = fraction.coerceIn(0f, 1f)
            lastStep = (clamped * steps).roundToInt()
        }

        /** True when [fraction] in `[0, 1]` moves into a new bucket out of [steps]. */
        fun crossedFraction(fraction: Float, steps: Int = 12): Boolean {
            if (steps <= 0) return false
            val bucket = (fraction.coerceIn(0f, 1f) * steps).roundToInt()
            if (lastStep == Int.MIN_VALUE) {
                lastStep = bucket
                return false
            }
            if (bucket == lastStep) return false
            lastStep = bucket
            return true
        }

        /** True when [value] moves into a new discrete [stepSize] bucket. */
        fun crossedValue(value: Float, stepSize: Float): Boolean {
            if (stepSize <= 0f) return false
            val bucket = floor((value / stepSize + 0.5f).toDouble()).toInt()
            if (lastStep == Int.MIN_VALUE) {
                lastStep = bucket
                return false
            }
            if (bucket == lastStep) return false
            lastStep = bucket
            return true
        }
    }

    /**
     * One-shot edge-latch with hysteresis: fires true once when crossing >= [armAt], and only
     * resets after dropping below [disarmBelow] so jitter around the threshold never double-ticks.
     */
    class ThresholdLatch(private val armAt: Float, private val disarmBelow: Float) {
        private var armed = false

        fun reset() {
            armed = false
        }

        fun update(value: Float): Boolean {
            if (!armed) {
                if (value >= armAt) {
                    armed = true
                    return true
                }
            } else if (value < disarmBelow) {
                armed = false
            }
            return false
        }
    }
}
