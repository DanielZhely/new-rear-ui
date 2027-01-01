package com.newrearui.launcher.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalTileAddTest {

    @Test fun `accepts a quiet or confirmed tile add`() {
        assertTrue(PortalTileAdd.accepted(0, ""))
        assertTrue(PortalTileAdd.accepted(0, "   "))
        assertTrue(PortalTileAdd.accepted(0, "Tile added: com.newrearui.launcher.dev/com.newrearui.launcher.service.PortalTileService\n"))
    }

    @Test fun `rejects non zero exits even with a success looking line`() {
        assertFalse(PortalTileAdd.accepted(1, "Tile added: x"))
        assertFalse(PortalTileAdd.accepted(-1, ""))
    }

    @Test fun `rejects failures printed on stdout`() {
        assertFalse(PortalTileAdd.accepted(0, "Error: java.lang.SecurityException: permission denied"))
        assertFalse(PortalTileAdd.accepted(0, "Add tile requires a component name."))
        assertFalse(PortalTileAdd.accepted(0, "Invalid component name: foo"))
        assertFalse(PortalTileAdd.accepted(0, "Unknown command: add-tile"))
        assertFalse(PortalTileAdd.accepted(0, "cmd: Can't find service: statusbar"))
        assertFalse(PortalTileAdd.accepted(0, "Failure calling service statusbar: Broken pipe"))
        assertFalse(PortalTileAdd.accepted(0, "Permission Denial: addTile"))
    }

    @Test fun `rejects capitalized Invalid under Turkish locale`() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale("tr", "TR"))
            assertFalse(PortalTileAdd.accepted(0, "Invalid component name: foo"))
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }
}
