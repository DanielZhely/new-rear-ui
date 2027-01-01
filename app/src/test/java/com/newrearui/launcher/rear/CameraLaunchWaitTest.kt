package com.newrearui.launcher.rear

import org.junit.Assert.*
import org.junit.Test

class CameraLaunchWaitTest {
    private val panel = "com.newrearui.launcher.dev"
    private val camera = "com.android.camera"

    private fun dump(focus0: String?, focus1: String?, task1: Int = 6176): String = buildString {
        appendLine("  Display: mDisplayId=0 (organized)")
        if (focus0 != null) appendLine("  mFocusedApp=ActivityRecord{1 u0 $focus0/.Main t500}")
        appendLine("  Display: mDisplayId=1 (organized)")
        if (focus1 != null) appendLine("  mFocusedApp=ActivityRecord{2 u0 $focus1/.Camera t$task1}")
    }

    private inner class Fixture(
        start: String? = panel,
        startTask: Int? = 6176,
        waitable: Boolean = true,
        private val dumps: List<String>,
        private val validAfterSleep: (Int) -> Boolean = { true },
    ) {
        val slept = ArrayList<Long>()
        var clock = 0L
        var polls = 0
        val result = CameraLaunchWait.await(
            displayId = 1,
            focused = start,
            task = startTask,
            panelPkg = panel,
            cameraPkg = camera,
            waitable = waitable,
            valid = { clock == 0L || validAfterSleep(polls) },
            now = { clock },
            sleep = { slept += it; clock += it },
            dump = { polls++; dumps[minOf(polls - 1, dumps.lastIndex)] },
        )
    }

    @Test fun panelInFocusWhileCameraStartsWaitsForTheCamera() {
        val f = Fixture(
            dumps = listOf(
                dump(camera, panel),
                dump(camera, panel),
                dump(camera, camera, task1 = 72093),
            ),
        )
        assertEquals(camera, f.result.pkg)
        assertEquals(72093, f.result.task)
        assertTrue(f.result.waited)
        assertEquals(3, f.polls)
        assertEquals(CameraLaunchWait.POLL_MS * 3, f.clock)
    }

    @Test fun cameraNeverTakingFocusGivesUpAtTheDeadline() {
        val panelOnly = dump(camera, panel)
        val f = Fixture(dumps = listOf(panelOnly))
        assertEquals(panel, f.result.pkg)
        assertEquals(6176, f.result.task)
        assertTrue(f.result.waited)
        assertTrue(f.clock >= CameraLaunchWait.FOCUS_MS)
        assertTrue(f.clock <= CameraLaunchWait.FOCUS_MS + CameraLaunchWait.POLL_MS)
    }

    @Test fun cameraAlreadyFocusedOrNotWaitablePollsNothing() {
        val focused = Fixture(start = camera, startTask = 72093, dumps = listOf(dump(null, camera, 72093)))
        assertEquals(camera, focused.result.pkg)
        assertEquals(72093, focused.result.task)
        assertFalse(focused.result.waited)
        assertEquals(0, focused.polls)

        val notWaitable = Fixture(waitable = false, dumps = listOf(dump(null, camera)))
        assertEquals(panel, notWaitable.result.pkg)
        assertFalse(notWaitable.result.waited)
        assertEquals(0, notWaitable.polls)
    }

    @Test fun anotherAppTakingFocusEndsTheWaitAtOnce() {
        val f = Fixture(
            dumps = listOf(
                dump(null, panel),
                dump(null, "com.miui.securitycenter", task1 = 73000),
                dump(null, camera, task1 = 72093),
            ),
        )
        assertEquals("com.miui.securitycenter", f.result.pkg)
        assertEquals(73000, f.result.task)
        assertTrue(f.result.waited)
        assertEquals(2, f.polls)
    }

    @Test fun invalidLaunchStopsWaitingEarly() {
        val f = Fixture(
            dumps = listOf(dump(null, camera, 72093)),
            validAfterSleep = { false },
        )
        assertEquals(panel, f.result.pkg)
        assertTrue(f.result.waited)
        assertEquals(1, f.slept.size)
        assertEquals(0, f.polls)
    }
}
