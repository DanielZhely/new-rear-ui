package com.newrearui.launcher.ui

import androidx.compose.ui.graphics.Color
import com.newrearui.launcher.data.BackdropKind
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelFont
import com.newrearui.launcher.data.PanelFontFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusScoreTest {

    private fun check(id: String, ok: Boolean, weight: Int) = StatusCheck(
        id = id,
        title = id,
        summary = "",
        detail = "",
        ok = ok,
        weight = weight,
        icon = StatusIconKind.SHIZUKU,
        accent = Color.White,
    )

    @Test fun `all healthy checks score 100`() {
        val checks = listOf(
            check("shizuku", ok = true, weight = 35),
            check("perm", ok = true, weight = 25),
            check("battery", ok = true, weight = 15),
        )
        assertEquals(100, computeStatusScore(checks))
        assertEquals(100, computeStatusScore(emptyList()))
    }

    @Test fun `deducts failing check weights and clamps to zero`() {
        val partial = listOf(
            check("shizuku", ok = true, weight = 35),
            check("battery", ok = false, weight = 15),
            check("notifs", ok = false, weight = 15),
        )
        assertEquals(70, computeStatusScore(partial))

        val severe = listOf(
            check("shizuku", ok = false, weight = 35),
            check("perm", ok = false, weight = 25),
            check("display", ok = false, weight = 40),
            check("battery", ok = false, weight = 15),
        )
        assertEquals(0, computeStatusScore(severe))
    }

    @Test fun `deep BTS diagnostics detect subtle runtime failures even when basic permissions pass`() {
        val healthy = StatusDiagnostics.evaluate(StatusSnapshot(loaded = true))
        assertEquals(8, healthy.size)
        assertEquals(100, StatusDiagnostics.score(healthy))
        assertTrue(healthy.all { it.ok })

        // Subtle BTS issues: shell IPC unbound, panel detached, HyperOS dropped listener,
        // battery saver active, background daemon dead, missing feature perms, missing assets.
        val degraded = StatusDiagnostics.evaluate(
            StatusSnapshot(
                loaded = true,
                shizukuRunning = true,
                shizukuGranted = true,
                shellServiceBound = false,
                panelAlive = false,
                notifAccessGranted = true,
                notifNeeded = true,
                relayConnected = false,
                bgServiceRunning = false,
                batteryUnrestricted = true,
                powerSaveMode = true,
                weatherNeedsLocation = true,
                locationPermissionGranted = false,
                faceEnrolled = true,
                cameraPermGranted = false,
                missingAssetLabels = listOf("wallpaper", "panel font"),
            ),
        )

        val byId = degraded.associateBy { it.id }
        assertFalse(byId["shizuku_bridge"]!!.ok)
        assertEquals(StatusFixAction.REBIND_BRIDGE, byId["shizuku_bridge"]!!.fixAction)

        assertFalse(byId["notif_relay"]!!.ok)
        assertEquals(StatusFixAction.REBIND_NOTIF_RELAY, byId["notif_relay"]!!.fixAction)

        assertFalse(byId["bg_service"]!!.ok)
        assertEquals(StatusFixAction.START_BG_SERVICE, byId["bg_service"]!!.fixAction)

        assertFalse(byId["battery_power"]!!.ok)
        assertEquals(StatusFixAction.OPEN_POWER_SAVER_SETTINGS, byId["battery_power"]!!.fixAction)

        assertFalse(byId["feature_perms"]!!.ok)
        assertEquals(StatusFixAction.REQUEST_LOCATION_PERMISSION, byId["feature_perms"]!!.fixAction)
        assertTrue(byId["feature_perms"]!!.isPermission)

        // Activity and Face Camera are optional: missing them keeps score at 100 without blocking.
        val optionalOnly = StatusDiagnostics.evaluate(
            StatusSnapshot(
                loaded = true,
                fitnessNeedsActivityPerm = true,
                activityPermGranted = false,
                faceEnrolled = true,
                cameraPermGranted = false,
            ),
        )
        assertEquals(100, StatusDiagnostics.score(optionalOnly))
        assertTrue(optionalOnly.first { it.id == "feature_perms" }.ok)

        assertFalse(byId["assets_integrity"]!!.ok)
        assertEquals(StatusFixAction.REPAIR_ASSETS, byId["assets_integrity"]!!.fixAction)

        assertTrue(StatusDiagnostics.score(degraded) < 50)
    }

    @Test fun `findMissingAssets flags broken active wallpaper video and font files`() {
        val missingFont = PanelFont(
            name = "Broken",
            files = listOf(PanelFontFile(weight = 400, path = "/missing/font.ttf")),
        )
        val cfg = PanelConfig.DEFAULT.copy(
            backdropKind = BackdropKind.IMAGE,
            backdrop = PanelConfig.DEFAULT.backdrop.copy(imagePath = "/missing/wall.png"),
            font = missingFont,
        )
        val missing = StatusDiagnostics.findMissingAssets(cfg) { false }
        assertTrue("wallpaper" in missing)
        assertTrue("panel font" in missing)
    }
}
