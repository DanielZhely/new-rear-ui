package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeKeyParserTest {

    @Test
    fun findsHardwareVolumeInputDevices() {
        val dump = """
            add device 1: /dev/input/event10
              name:     "canoe-mtp-snd-card Button Jack"
              events:
                KEY (0001): KEY_VOLUMEDOWN KEY_VOLUMEUP KEY_MEDIA
            add device 4: /dev/input/event7
              name:     "Xiaomi_Touch_Input_1"
              events:
                ABS (0003): ABS_MT_POSITION_X
            add device 8: /dev/input/event3
              name:     "pmic_resin"
              events:
                KEY (0001): KEY_VOLUMEDOWN
            add device 11: /dev/input/event0
              name:     "gpio-keys"
              events:
                KEY (0001): KEY_VOLUMEUP
        """.trimIndent()

        assertEquals(
            listOf("/dev/input/event10", "/dev/input/event3", "/dev/input/event0"),
            VolumeKeyParser.devices(dump),
        )
    }

    @Test
    fun parsesVolumeUpAndDownKeyEvents() {
        assertEquals(1, VolumeKeyParser.parseDirection("/dev/input/event0: 0001 0073 00000001"))
        assertEquals(1, VolumeKeyParser.parseDirection("0001 0073 00000002"))
        assertEquals(0, VolumeKeyParser.parseDirection("/dev/input/event0: 0001 0073 00000000"))
        assertEquals(-1, VolumeKeyParser.parseDirection("/dev/input/event3: 0001 0072 00000001"))
        assertEquals(-1, VolumeKeyParser.parseDirection("0001 0072 00000002"))
        assertEquals(0, VolumeKeyParser.parseDirection("/dev/input/event3: 0001 0072 00000000"))
        assertEquals(0, VolumeKeyParser.parseDirection("/dev/input/event0: 0000 0000 00000000"))
        assertEquals(0, VolumeKeyParser.parseDirection("/dev/input/event2: 0001 0074 00000001"))
    }
}
