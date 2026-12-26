package com.newrearui.launcher.data

import org.junit.Assert.*
import org.junit.Test

class UpgradeIdentityTest {
    @Test fun `transfer only this app's previous notification listener`() {
        val pkg = "com.newrearui.launcher.dev"
        val current = "$pkg/com.newrearui.launcher.service.NotificationRelay"
        val previous = "$pkg/previous.namespace.service.NotificationRelay"
        assertEquals(previous, UpgradeIdentity.previousListener("other.app/.Listener:$previous", pkg, current))
        assertNull(UpgradeIdentity.previousListener("other.app/.NotificationRelay", pkg, current))
        assertNull(UpgradeIdentity.previousListener("$previous:$current", pkg, current))
        assertNull(UpgradeIdentity.previousListener("null", pkg, current))
    }

    @Test fun `custom panel titles survive an upgrade`() {
        assertEquals("My rear display", UpgradeIdentity.title("My rear display"))
        assertEquals("TERGOUI", UpgradeIdentity.title("LUMINABACK"))
        assertEquals("TERGOUI", UpgradeIdentity.title("NEW REAR UI"))
        assertEquals("TERGOUI", UpgradeIdentity.title("CLAUDE USAGE"))
        assertEquals("TERGOUI", PanelConfig().title)
    }

    @Test fun `existing tile keeps its position and other apps tiles are untouched`() {
        val pkg = "com.newrearui.launcher.dev"
        val current = "$pkg/com.newrearui.launcher.service.PortalTileService"
        val before = "wifi,custom($pkg/previous.namespace.service.PortalTileService),custom(other.app/.PortalTileService),bt"
        val after = "wifi,custom($current),custom(other.app/.PortalTileService),bt"
        assertEquals(after, UpgradeIdentity.tiles(before, pkg, current))
        assertEquals(after, UpgradeIdentity.tiles(after, pkg, current))
        assertEquals("wifi,bt", UpgradeIdentity.tiles("wifi,bt", pkg, current))
    }
}
