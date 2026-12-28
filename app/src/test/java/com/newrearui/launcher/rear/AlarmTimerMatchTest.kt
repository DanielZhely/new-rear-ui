package com.newrearui.launcher.rear

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.data.PanelConfig
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmTimerMatchTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = System.currentTimeMillis()
    private val timer = ExternalClockTimer(
        active = true, running = false, pausedRemainingMs = 300_000,
        endElapsedMs = SystemClock.elapsedRealtime() + 300_000,
        pkg = "com.android.deskclock",
    )

    private fun renderer(): RearWidgetsRenderer {
        val op = PendingIntent.getBroadcast(context, 0,
            Intent("test.alarm").setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE)
        context.getSystemService(AlarmManager::class.java)
            .setAlarmClock(AlarmManager.AlarmClockInfo(now + 300_000, null), op)
        return RearWidgetsRenderer(context)
    }

    @Test fun pausedTimerCannotHideAnUnrelatedAlarmWithTheSameRemainingTime() {
        val renderer = renderer()
        assertTrue(renderer.resolvedAlarm(PanelConfig.DEFAULT, now).active)
        renderer.setExternalClockTimer(timer)
        assertTrue(renderer.resolvedAlarm(PanelConfig.DEFAULT, now).active)
        assertTrue(renderer.hasPendingAlarmWithin(now))
    }

    @Test fun clearingAPausedTimerDoesNotSuppressAnAlarm() {
        val renderer = renderer()
        renderer.setExternalClockTimer(timer)
        renderer.setExternalClockTimer(ExternalClockTimer.INACTIVE)
        assertTrue(renderer.resolvedAlarm(PanelConfig.DEFAULT, now).active)
    }

    @Test fun cancellingAPausedTimerFromTheRearKeepsTheAlarm() {
        val renderer = renderer()
        renderer.setExternalClockTimer(timer)
        renderer.cancelExternalTimerOptimistic(PanelConfig.DEFAULT)
        assertTrue(renderer.resolvedAlarm(PanelConfig.DEFAULT, now).active)
    }

    @Test fun activeCountdownStillDoesNotDuplicateItsOwnWakeAlarm() {
        val renderer = renderer()
        renderer.setExternalClockTimer(timer.copy(running = true))
        assertFalse(renderer.resolvedAlarm(PanelConfig.DEFAULT, now).active)
        assertFalse(renderer.hasPendingAlarmWithin(now))
    }
}
