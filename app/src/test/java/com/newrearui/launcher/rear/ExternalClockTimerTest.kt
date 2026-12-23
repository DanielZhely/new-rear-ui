package com.newrearui.launcher.rear

import com.newrearui.launcher.data.WidgetFrame
import com.newrearui.launcher.data.WidgetsConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalClockTimerTest {

    @Test fun `default widget order matches 1 Mi Fitness through 7 Focus timer with 4 Clock timer`() {
        val defaults = WidgetLayout.orderedIds(WidgetsConfig())
        assertEquals(
            listOf(
                WidgetId.FITNESS,
                WidgetId.WEATHER,
                WidgetId.CHARGING,
                WidgetId.CLOCK_TIMER,
                WidgetId.SYSTEM,
                WidgetId.NOTE,
                WidgetId.TIMER,
            ),
            defaults,
        )
    }

    @Test fun `active front clock timer forces Clock timer into slot 0 even when disabled while Focus timer stays separate`() {
        val cfg = WidgetsConfig(
            fitness = com.newrearui.launcher.data.FitnessWidgetConfig(frame = WidgetFrame(enabled = true)),
            weather = com.newrearui.launcher.data.WeatherWidgetConfig(frame = WidgetFrame(enabled = true)),
            clockTimer = com.newrearui.launcher.data.ClockTimerWidgetConfig(frame = WidgetFrame(enabled = false)),
            timer = com.newrearui.launcher.data.TimerWidgetConfig(frame = WidgetFrame(enabled = true)),
        )
        assertEquals(listOf(WidgetId.FITNESS, WidgetId.WEATHER, WidgetId.TIMER), WidgetLayout.visibleIds(cfg, false, externalTimerActive = false))
        assertEquals(listOf(WidgetId.CLOCK_TIMER, WidgetId.FITNESS, WidgetId.WEATHER, WidgetId.TIMER), WidgetLayout.visibleIds(cfg, false, externalTimerActive = true))
        val slots = WidgetLayout.resolveFullscreenSlots(cfg, false, externalTimerActive = true)
        assertEquals(WidgetId.CLOCK_TIMER, slots.first().id)
    }

    @Test fun `parses Xiaomi subscreencenter timer JSON across running paused and ringing states`() {
        val nowWall = 1_798_000_000_000L
        val nowElapsed = 500_000L

        // Running (`maml_type = -1`, `timer_type = 0`)
        val runningJson = """
            {"business":"timer","maml_config":{
              "timer_type":0,"maml_type":-1,
              "timer_when":"${nowWall + 125_000L}",
              "timer_system_current":"0",
              "timer_total":"300000",
              "timer_rear_content":"Pasta"
            }}
        """.trimIndent()
        val running = ExternalClockTimer.fromRearParamJson(runningJson, "com.android.deskclock", "k1", nowWall, nowElapsed)
        assertNotNull(running)
        assertTrue(running!!.active)
        assertTrue(running.running)
        assertFalse(running.ringing)
        assertEquals("Pasta", running.label)
        assertEquals(300_000L, running.totalMs)
        assertEquals(125_000L, running.remainingMs(nowElapsed))

        // Paused (`maml_type = -2`)
        val pausedJson = """
            {"business":"timer","maml_config":{
              "timer_type":0,"maml_type":-2,
              "timer_when":"${nowWall + 90_000L}",
              "timer_system_current":"$nowWall",
              "timer_total":"300000",
              "timer_rear_content":"Pasta"
            }}
        """.trimIndent()
        val paused = ExternalClockTimer.fromRearParamJson(pausedJson, "com.android.deskclock", "k1", nowWall + 50_000L, nowElapsed + 50_000L)!!
        assertFalse(paused.running)
        assertFalse(paused.ringing)
        assertEquals(90_000L, paused.remainingMs(nowElapsed + 100_000L))

        // Ringing (`timer_type = 1`)
        val ringJson = """
            {"business":"timer","maml_config":{
              "timer_type":1,"maml_type":-1,
              "timer_total":"300000",
              "timer_alert_title":"Time's up"
            }}
        """.trimIndent()
        val ringing = ExternalClockTimer.fromRearParamJson(ringJson, "com.android.deskclock", "k1", nowWall, nowElapsed)!!
        assertTrue(ringing.ringing)
        assertFalse(ringing.running)
        assertEquals("Time's up", ringing.alertTitle)
        assertEquals(1f, ringing.progress(nowElapsed), 0.001f)
    }

    @Test fun `ignores non-timer miui rear params such as incall`() {
        val incallJson = """{"business":"incall","maml_config":{"speaker":1}}"""
        assertNull(ExternalClockTimer.fromRearParamJson(incallJson, "com.android.incallui", "k2", 1_798_000_000_000L, 1000L))
    }

    @Test fun `timer stopped message normalizes to ringing alert with dismissible state and black default bg`() {
        assertEquals(0xFF000000.toInt(), WidgetsConfig().fullscreenBgColor)
        assertEquals(listOf(5, 10, 20, 30, 50, 60, 90, 120), WidgetsConfig.ALLOWED_ALARM_LEAD_MINUTES)
        val nowWall = 1_798_000_000_000L
        val stoppedJson = """
            {"business":"timer","maml_config":{
              "timer_type":0,"maml_type":-2,
              "timer_when":"$nowWall",
              "timer_system_current":"$nowWall",
              "timer_total":"60000",
              "timer_alert_title":"Timer stopped"
            }}
        """.trimIndent()
        val parsed = ExternalClockTimer.fromRearParamJson(stoppedJson, "com.android.deskclock", "k3", nowWall, 5000L)!!
        assertTrue(parsed.ringing)
        assertEquals("Time's up", parsed.alertTitle)
    }

    @Test fun `parses Xiaomi subscreencenter alarm JSON cleanly`() {
        val alarmJson = """
            {"business":"alarm","maml_config":{
              "alarm_id":42,"alarm_is_repeat":true,"alarm_type":0,
              "alarm_time":"1798010000000","alarm_label":"Wake up"
            }}
        """.trimIndent()
        val alarm = ExternalClockAlarm.fromRearParamJson(alarmJson, "com.android.deskclock", "a1")!!
        assertTrue(alarm.active)
        assertTrue(alarm.ringing)
        assertEquals(42, alarm.alarmId)
        assertTrue(alarm.isRepeat)
        assertEquals("Wake up", alarm.label)
        assertTrue(ExternalClockAlarm.isRealClockPackage("com.android.deskclock"))
        assertTrue(ExternalClockAlarm.isRealClockPackage("com.google.android.deskclock"))
        assertFalse(ExternalClockAlarm.isRealClockPackage("com.miui.securitycenter"))
        assertFalse(ExternalClockAlarm.isRealClockPackage(""))
    }

    @Test fun `active clock timer maximizes card space and progresses monotonically for depleting liquid`() {
        val fullHero = WidgetLayout.carouselHeroBox(WidgetId.CLOCK_TIMER, WidgetFrame(scale = 1.0f), hasMultiple = true, maximize = true)
        assertEquals(WidgetLayout.SAFE_LEFT, fullHero.left, 0.01f)
        assertEquals(WidgetLayout.SAFE_RIGHT, fullHero.right, 0.01f)

        val twoCfg = WidgetsConfig(
            fitness = com.newrearui.launcher.data.FitnessWidgetConfig(frame = WidgetFrame(enabled = true)),
            clockTimer = com.newrearui.launcher.data.ClockTimerWidgetConfig(frame = WidgetFrame(enabled = true)),
        )
        val twoSlots = WidgetLayout.resolveFullscreenSlots(twoCfg, chargingPlugged = false, externalTimerActive = true)
        assertEquals(WidgetId.CLOCK_TIMER, twoSlots[0].id)
        assertEquals(WidgetLayout.SAFE_RIGHT - WidgetLayout.SAFE_LEFT, twoSlots[0].width, 0.1f)

        val timer = ExternalClockTimer(
            active = true,
            running = true,
            endElapsedMs = 100_000L,
            totalMs = 60_000L,
        )
        assertEquals(0f, timer.progress(40_000L), 0.001f)
        assertEquals(0.5f, timer.progress(70_000L), 0.001f)
        assertEquals(1f, timer.progress(100_000L), 0.001f)
    }

    @Test fun `dismissPendingAlarm suppresses matching pending trigger while allowing ringing override`() {
        val trigger = 1_798_010_000_000L
        assertTrue(ExternalClockAlarm.isPendingSuppressed(trigger, trigger, ringing = false))
        assertFalse(ExternalClockAlarm.isPendingSuppressed(trigger + 60_000L, trigger, ringing = false))
        assertFalse(ExternalClockAlarm.isPendingSuppressed(trigger, trigger, ringing = true))
        assertFalse(ExternalClockAlarm.isPendingSuppressed(0L, 0L, ringing = false))
    }
}
