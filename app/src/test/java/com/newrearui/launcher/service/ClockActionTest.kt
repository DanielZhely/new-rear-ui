package com.newrearui.launcher.service

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockActionTest {
    @Test fun reorderedActionsUseTheLiveButton() {
        val timer = listOf("Cancel", "Pause")
        assertEquals(1, ClockAction.PAUSE.index(timer, 0))
        assertEquals(0, ClockAction.END_TIMER.index(timer, 1))
        val alarm = listOf("Dismiss", "Snooze 10 minutes")
        assertEquals(1, ClockAction.SNOOZE.index(alarm, 0))
        assertEquals(0, ClockAction.DISMISS_ALARM.index(alarm, 1))
    }

    @Test fun missingButtonCannotTurnPauseIntoResumeOrStop() {
        val buttons = listOf("Stop", "Resume")
        assertEquals(-1, ClockAction.PAUSE.index(buttons, 0))
        assertEquals(-1, ClockAction.SNOOZE.index(buttons, 1))
        assertEquals(-1, ClockAction.RESUME.index(listOf("Restart"), 0))
        assertEquals(0, ClockAction.RESUME.index(listOf("Continue"), -1))
    }
}
