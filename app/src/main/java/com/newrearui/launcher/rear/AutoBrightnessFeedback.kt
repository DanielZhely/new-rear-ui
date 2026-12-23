package com.newrearui.launcher.rear

import android.content.Context
import android.os.VibrationEffect
import android.os.VibratorManager

internal object AutoBrightnessFeedback {
    fun vibrate(context: Context) {
        val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        if (vibrator.hasVibrator()) {
            vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 40, 70, 40), -1))
        }
    }
}
