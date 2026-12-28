package com.newrearui.launcher.data

import org.junit.Assert.*
import org.junit.Test

class ClockProfilesTest {
    private val first = PanelConfig.DEFAULT.copy(
        clockFace = PanelConfig.FACE_DUAL, clockDualGlassOpacity = .71f, clock12h = true,
        clockOffsetX = 12f, infoClockColor = 123, infoBattery = true, batteryPctScale = 1.2f,
        infoDate = true, dateRotation = 5f, showCameraInfo = true, cameraInfoColor = 7,
    ).sanitized()

    @Test fun oldSettingsBecomeTheFirstProfileWithoutLosingTheirLayout() {
        val old = PanelConfig.decode("""{"clockFace":"dual","clockScale":1.1,"infoDate":true}""")
        assertEquals(1, old.clockProfiles.entries.size)
        assertEquals(1.1f, old.clockScale, 0f)
        assertEquals(true, old.infoDate)
        val copy = old.addClockProfile("Bedside", "Night")
        assertEquals(ClockLayout.from(old), ClockLayout.from(copy))
        assertEquals(1, copy.clockProfiles.active)
    }

    @Test fun profilesKeepSeparateClockEditsAcrossRestartsWithoutRevertingOtherSettings() {
        val next = first.addClockProfile(" Evening ", " My other layout ").copy(
            clockFace = PanelConfig.FACE_DIGITAL, clockDualGlassOpacity = .3f, clock12h = false,
            clockVertical = true, verticalClockX = .4f, clockOffsetX = 0f, infoClockColor = 456,
            infoBattery = false, batteryPctScale = .9f, dateRotation = -6f, infoDate = false,
            showCameraInfo = false, cameraInfoColor = 15, fontColor = 22,
        ).sanitized()
        val back = PanelConfig.decode(PanelConfig.encode(next)).selectClockProfile(0)
        assertEquals(ClockLayout.from(first), ClockLayout.from(back))
        assertEquals(22, back.fontColor)
        assertEquals("Evening", back.clockProfiles.entries[1].name)
        assertEquals("My other layout", back.clockProfiles.entries[1].description)
        val restored = PanelConfig.decode(PanelConfig.encode(back)).selectClockProfile(1)
        assertEquals(ClockLayout.from(next), ClockLayout.from(restored))
    }

    @Test fun renamingAndRemovingDoNotOverwriteASurvivingProfile() {
        val third = first.addClockProfile("Second", "").copy(clockScale = .8f)
            .addClockProfile("Third", "").copy(clockScale = 1.4f)
        val renamed = third.editClockProfile(1, "Work", "Smaller clock")
        assertEquals("Work", renamed.clockProfiles.entries[1].name)
        val removed = renamed.removeClockProfile(0)
        assertEquals(1, removed.clockProfiles.active)
        assertEquals(1.4f, removed.clockScale, 0f)
        val last = removed.removeClockProfile(1)
        assertEquals(.8f, last.clockScale, 0f)
        assertSame(last, last.removeClockProfile(0))
    }

    @Test fun invalidNamesIndicesAndDamagedImportsCannotEraseTheActiveClock() {
        assertSame(first, first.addClockProfile("  ", ""))
        assertSame(first, first.addClockProfile(" default ", ""))
        assertSame(first, first.selectClockProfile(-1))
        assertEquals(ClockProfiles.DEFAULT, ClockProfiles(9, emptyList()).sanitized())
        val damaged = ClockProfiles(77, listOf(ClockProfile(" "), ClockProfile("B"))).sanitized()
        assertEquals(1, damaged.active)
        assertEquals("Clock 1", damaged.entries[0].name)
        assertNull(damaged.entries[1].layout)
    }

    @Test fun onlyTheActiveLayoutCrossesToTheRear() {
        val config = first.addClockProfile("Private title", "Private subtitle").copy(clockScale = 1.3f)
        val payload = StatePayload.encode(PanelState.EMPTY, config)
        assertFalse(payload.contains("Private title"))
        assertFalse(payload.contains("Private subtitle"))
        assertEquals(ClockLayout.from(config), ClockLayout.from(StatePayload.decode(payload).config))
    }
}
