package com.newrearui.launcher.rear

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelLaunchTest {
    private val self = 10432

    @Test fun `own app and the placing shell are trusted`() {
        assertTrue(PanelLaunch.trusted(self, "com.newrearui.launcher.dev", self, "com.newrearui.launcher.dev"))
        assertTrue(PanelLaunch.trusted(2000, "com.android.shell", self, "com.newrearui.launcher.dev"))
        assertTrue(PanelLaunch.trusted(-1, "com.android.shell", self, "com.newrearui.launcher.dev"))
        assertTrue(PanelLaunch.trusted(-1, "com.newrearui.launcher.dev", self, "com.newrearui.launcher.dev"))
    }

    @Test fun `another app is not trusted even with a plausible package`() {
        assertFalse(PanelLaunch.trusted(10500, "com.example.evil", self, "com.newrearui.launcher.dev"))
        assertFalse(PanelLaunch.trusted(-1, null, self, "com.newrearui.launcher.dev"))
        assertFalse(PanelLaunch.trusted(-1, "com.android.shell.evil", self, "com.newrearui.launcher.dev"))
    }
}
