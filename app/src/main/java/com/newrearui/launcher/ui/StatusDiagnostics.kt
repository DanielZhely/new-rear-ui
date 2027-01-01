package com.newrearui.launcher.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.location.LocationManager
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.newrearui.launcher.data.BackdropKind
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelFont
import com.newrearui.launcher.face.FaceStore
import com.newrearui.launcher.rear.ShizukuBridge
import com.newrearui.launcher.service.RearPanelService
import com.newrearui.launcher.service.RelayWatch
import java.io.File
import kotlin.math.roundToInt

/**
 * Raw behind-the-scenes telemetry gathered off the UI thread by [StatusDiagnostics.probe].
 * Keeping the data model separate from Android APIs lets [StatusDiagnostics.evaluate] be
 * exhaustively unit-tested on the JVM.
 */
internal data class StatusSnapshot(
    val shizukuRunning: Boolean = true,
    val shizukuGranted: Boolean = true,
    val shellServiceBound: Boolean = true,
    val rearDisplayId: Int = 1,
    val rearRefreshHz: Int = 120,
    val panelShownRequested: Boolean = true,
    val setupIncomplete: Boolean = false,
    /** Live `IRearService.panelAlive()` result; null when bridge isn't bound yet. */
    val panelAlive: Boolean? = true,
    val pocketed: Boolean = false,
    val rearBrightness: Int? = null,
    val bgServiceRunning: Boolean = true,
    val batteryUnrestricted: Boolean = true,
    val powerSaveMode: Boolean = false,
    val notifAccessGranted: Boolean = true,
    val notifNeeded: Boolean = true,
    val relayConnected: Boolean = true,
    /** `true` = visible conflict, `false` = hidden/suspended, `null` = not installed on device. */
    val xiaomiRearAppVisible: Boolean? = false,
    val weatherNeedsLocation: Boolean = false,
    val locationPermissionGranted: Boolean = true,
    val locationServiceEnabled: Boolean = true,
    val weatherPlaceUnresolved: Boolean = false,
    val fitnessNeedsActivityPerm: Boolean = false,
    val activityPermGranted: Boolean = true,
    val faceEnrolled: Boolean = false,
    val cameraPermGranted: Boolean = true,
    val quickTileNeedsDndPolicy: Boolean = false,
    val dndPolicyGranted: Boolean = true,
    val missingAssetLabels: List<String> = emptyList(),
    val lowStorage: Boolean = false,
    val loaded: Boolean = false,
)

internal enum class StatusFixAction {
    OPEN_SHIZUKU,
    GRANT_SHIZUKU,
    REBIND_BRIDGE,
    OPEN_SETUP,
    SHOW_OR_HIDE_PANEL,
    ENSURE_PANEL_ON_REAR,
    ALLOW_NOTIF_ACCESS,
    REBIND_NOTIF_RELAY,
    START_BG_SERVICE,
    OPEN_BATTERY_SETTINGS,
    OPEN_POWER_SAVER_SETTINGS,
    OPEN_LOCATION_SETTINGS,
    OPEN_DND_POLICY_SETTINGS,
    REQUEST_ACTIVITY_PERMISSION,
    REQUEST_LOCATION_PERMISSION,
    REQUEST_CAMERA_PERMISSION,
    REPAIR_ASSETS,
}

internal data class EvaluatedCheck(
    val id: String,
    val title: String,
    val summary: String,
    val detail: String,
    val ok: Boolean,
    val weight: Int,
    val icon: StatusIconKind,
    val accent: Color,
    val actionLabel: String = "Fix",
    val isPermission: Boolean = false,
    val fixAction: StatusFixAction? = null,
)

internal object StatusDiagnostics {

    private const val LOW_STORAGE_BYTES = 100L * 1024L * 1024L

    /** Finds human-readable names of missing/unreadable active wallpaper, video, art, or font files. */
    internal fun findMissingAssets(
        config: PanelConfig,
        readable: (String?) -> Boolean = { path ->
            !path.isNullOrBlank() && File(path).let { it.isFile && it.canRead() }
        },
    ): List<String> = buildList {
        if (config.backdropKind == BackdropKind.IMAGE && !readable(config.backdrop.imagePath)) {
            add("wallpaper")
        }
        if (config.backdropKind == BackdropKind.VIDEO && !readable(config.video.clipPath)) {
            add("video backdrop")
        }
        if (config.art.imagePath != null && !readable(config.art.imagePath)) {
            add("custom art")
        }
        fun checkFont(font: PanelFont?, label: String) {
            if (font != null && font.files.any { !readable(it.path) }) add(label)
        }
        checkFont(config.font, "panel font")
        checkFont(config.fitnessMainScreenFont, "fitness font")
        checkFont(config.widgets.font, "widget font")
        val widgetFonts = listOf(
            config.widgets.charging.frame.font,
            config.widgets.weather.frame.font,
            config.widgets.clockTimer.frame.font,
            config.widgets.system.frame.font,
            config.widgets.timer.frame.font,
            config.widgets.note.frame.font,
            config.widgets.fitness.frame.font,
        )
        if (widgetFonts.any { f -> f != null && f.files.any { !readable(it.path) } }) {
            add("widget card font")
        }
    }

    /** Runs full behind-the-scenes telemetry probing. Call off the main thread (`Dispatchers.IO`). */
    fun probe(
        context: Context,
        bridge: ShizukuBridge,
        config: PanelConfig,
        status: ShizukuBridge.Status,
        showLabel: String,
        hasNotificationAccess: Boolean,
    ): StatusSnapshot {
        val power = context.getSystemService(PowerManager::class.java)
        val dm = context.getSystemService(DisplayManager::class.java)
        val nm = context.getSystemService(NotificationManager::class.java)
        val lm = context.getSystemService(LocationManager::class.java)

        val steps = runCatching { Setup.steps(context, status.granted, status.running) }.getOrDefault(emptyList())
        val batteryUnrestricted = steps.firstOrNull { it.title == "No battery restrictions" }?.satisfied
            ?: (power?.isIgnoringBatteryOptimizations(context.packageName) == true)
        val powerSaveMode = runCatching { power?.isPowerSaveMode == true }.getOrDefault(false)

        val xiaomiVisible = runCatching { Setup.xiaomiRearAppInstalled(context) }.getOrNull()
        val rearHz = if (status.rearDisplayId >= 0) {
            runCatching { dm?.getDisplay(status.rearDisplayId)?.mode?.refreshRate?.roundToInt() ?: 0 }.getOrDefault(0)
        } else 0

        val shellBound = status.running && status.granted && bridge.isServiceBound()
        val panelAlive = if (shellBound) runCatching { bridge.panelAlive() }.getOrNull() else null
        val rearBrightness = if (shellBound) runCatching { bridge.rearBrightness() }.getOrNull() else null
        val pocketed = runCatching { bridge.isPocketed() }.getOrDefault(false)

        val weatherActive = config.weather != "off" ||
            config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER ||
            PanelConfig.MAIN_SCREEN_WEATHER in config.enabledMainScreens ||
            config.widgets.weather.frame.enabled
        val weatherNeedsLocation = weatherActive && config.weatherUseDevice
        val hasLocationPerm =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val locationEnabled = runCatching { lm?.isLocationEnabled != false }.getOrDefault(true)
        val weatherPlaceUnresolved = weatherActive && !config.weatherUseDevice &&
            config.weatherPlace.isNotBlank() && config.weatherPlaceLabel.isEmpty()

        val fitnessActive = config.activeMainScreen == PanelConfig.MAIN_SCREEN_MI_FITNESS ||
            PanelConfig.MAIN_SCREEN_MI_FITNESS in config.enabledMainScreens ||
            config.widgets.fitness.frame.enabled
        val activityPermGranted =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

        val faceEnrolled = runCatching { FaceStore(context).enrolled() }.getOrDefault(false)
        val cameraPermGranted =
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        val quickTileNeedsDnd = config.primaryQuickTile == PanelConfig.QUICK_TILE_SILENT ||
            config.primaryQuickTile == PanelConfig.QUICK_TILE_DND
        val dndGranted = runCatching { nm?.isNotificationPolicyAccessGranted == true }.getOrDefault(true)

        val missingAssets = findMissingAssets(config)
        val lowStorage = runCatching { context.filesDir.usableSpace in 1L until LOW_STORAGE_BYTES }.getOrDefault(false)

        return StatusSnapshot(
            shizukuRunning = status.running,
            shizukuGranted = status.granted,
            shellServiceBound = shellBound,
            rearDisplayId = status.rearDisplayId,
            rearRefreshHz = rearHz,
            panelShownRequested = showLabel != "Show on the back" && showLabel != "Setup",
            setupIncomplete = showLabel == "Setup",
            panelAlive = panelAlive,
            pocketed = pocketed,
            rearBrightness = rearBrightness,
            bgServiceRunning = RearPanelService.isRunning,
            batteryUnrestricted = batteryUnrestricted,
            powerSaveMode = powerSaveMode,
            notifAccessGranted = hasNotificationAccess,
            notifNeeded = config.showNotifications || config.showMedia,
            relayConnected = RelayWatch.connected,
            xiaomiRearAppVisible = xiaomiVisible,
            weatherNeedsLocation = weatherNeedsLocation,
            locationPermissionGranted = hasLocationPerm,
            locationServiceEnabled = locationEnabled,
            weatherPlaceUnresolved = weatherPlaceUnresolved,
            fitnessNeedsActivityPerm = fitnessActive,
            activityPermGranted = activityPermGranted,
            faceEnrolled = faceEnrolled,
            cameraPermGranted = cameraPermGranted,
            quickTileNeedsDndPolicy = quickTileNeedsDnd,
            dndPolicyGranted = dndGranted,
            missingAssetLabels = missingAssets,
            lowStorage = lowStorage,
            loaded = true,
        )
    }

    /** Evaluates raw telemetry into 8 deep HyperOS status cards with weighted penalties & exact repairs. */
    fun evaluate(s: StatusSnapshot): List<EvaluatedCheck> {
        val ready = s.shizukuRunning && s.shizukuGranted && s.rearDisplayId >= 0

        // 1. Shizuku & privileged shell bridge (live Binder liveness check)
        val shizukuCheck = when {
            !s.shizukuRunning -> EvaluatedCheck(
                id = "shizuku_bridge",
                title = "Shizuku bridge",
                summary = "Service stopped — tap to start",
                detail = "Shizuku isn't running, so TergoUI cannot access the rear display or keep its shell service alive. Open Shizuku and start Wireless Debugging.",
                ok = false,
                weight = 35,
                icon = StatusIconKind.SHIZUKU,
                accent = Color(0xFF3A8BFF),
                actionLabel = "Open Shizuku",
                fixAction = StatusFixAction.OPEN_SHIZUKU,
            )
            !s.shizukuGranted -> EvaluatedCheck(
                id = "shizuku_bridge",
                title = "Shizuku bridge",
                summary = "Permission denied — tap to allow",
                detail = "Shizuku is running, but permission for TergoUI is not granted yet.",
                ok = false,
                weight = 25,
                icon = StatusIconKind.SHIZUKU,
                accent = Color(0xFF3A8BFF),
                actionLabel = "Allow Shizuku",
                isPermission = true,
                fixAction = StatusFixAction.GRANT_SHIZUKU,
            )
            s.loaded && !s.shellServiceBound -> EvaluatedCheck(
                id = "shizuku_bridge",
                title = "Shizuku bridge",
                summary = "Shell IPC unbound — tap to bind",
                detail = "Shizuku is authorized, but the privileged :rear shell service isn't currently bound to this process.",
                ok = false,
                weight = 18,
                icon = StatusIconKind.SHIZUKU,
                accent = Color(0xFF3A8BFF),
                actionLabel = "Rebind bridge",
                fixAction = StatusFixAction.REBIND_BRIDGE,
            )
            else -> EvaluatedCheck(
                id = "shizuku_bridge",
                title = "Shizuku bridge",
                summary = "Binder connected & active",
                detail = "Shizuku is running and the privileged :rear Binder connection is responsive.",
                ok = true,
                weight = 35,
                icon = StatusIconKind.SHIZUKU,
                accent = Color(0xFF3A8BFF),
            )
        }

        // 2. Rear Panel & live Display 1 placement verification
        val panelCheck = when {
            s.rearDisplayId < 0 -> EvaluatedCheck(
                id = "rear_panel",
                title = "Rear panel",
                summary = "Rear display not detected",
                detail = "Android's DisplayManager didn't report a secondary rear display on this device.",
                ok = false,
                weight = 40,
                icon = StatusIconKind.REAR_PANEL,
                accent = Color(0xFF8E95A3),
            )
            s.setupIncomplete -> EvaluatedCheck(
                id = "rear_panel",
                title = "Rear panel",
                summary = "Setup incomplete — tap to finish",
                detail = "Required setup steps are unfinished, so the rear panel is blocked from launching.",
                ok = false,
                weight = 20,
                icon = StatusIconKind.REAR_PANEL,
                accent = Color(0xFF8E95A3),
                actionLabel = "Open setup",
                fixAction = StatusFixAction.OPEN_SETUP,
            )
            !s.panelShownRequested -> EvaluatedCheck(
                id = "rear_panel",
                title = "Rear panel",
                summary = "Hidden — tap to show on back",
                detail = "TergoUI is currently hidden from the rear display.",
                ok = false,
                weight = 15,
                icon = StatusIconKind.REAR_PANEL,
                accent = Color(0xFF8E95A3),
                actionLabel = "Show on back",
                fixAction = if (ready) StatusFixAction.SHOW_OR_HIDE_PANEL else null,
            )
            s.loaded && s.shellServiceBound && s.panelAlive == false -> EvaluatedCheck(
                id = "rear_panel",
                title = "Rear panel",
                summary = "Panel detached — tap to restore",
                detail = "RearActivity isn't currently placed on Display #${s.rearDisplayId}. Restoring will bring TergoUI back to the rear screen.",
                ok = false,
                weight = 20,
                icon = StatusIconKind.REAR_PANEL,
                accent = Color(0xFF8E95A3),
                actionLabel = "Restore panel",
                fixAction = StatusFixAction.ENSURE_PANEL_ON_REAR,
            )
            else -> EvaluatedCheck(
                id = "rear_panel",
                title = "Rear panel",
                summary = if (s.pocketed) "Live · pocket shield active" else "Live on display #${s.rearDisplayId}",
                detail = "Rear panel activity is alive and attached to Display #${s.rearDisplayId}.",
                ok = true,
                weight = 20,
                icon = StatusIconKind.REAR_PANEL,
                accent = Color(0xFF8E95A3),
            )
        }

        // 3. Notification access + live HyperOS NotificationListenerService binding check
        val notifCheck = when {
            !s.notifNeeded -> EvaluatedCheck(
                id = "notif_relay",
                title = "Notif relay",
                summary = "Mirroring & media turned off",
                detail = "Both notification mirroring and rear media controls are disabled.",
                ok = true,
                weight = 15,
                icon = StatusIconKind.NOTIFICATIONS,
                accent = Color(0xFF4C8BF5),
            )
            !s.notifAccessGranted -> EvaluatedCheck(
                id = "notif_relay",
                title = "Notif relay",
                summary = "Access off — tap to allow",
                detail = "Notification Access is disabled, so notifications and playback controls cannot mirror to the rear screen.",
                ok = false,
                weight = 15,
                icon = StatusIconKind.NOTIFICATIONS,
                accent = Color(0xFF4C8BF5),
                actionLabel = "Allow access",
                isPermission = true,
                fixAction = StatusFixAction.ALLOW_NOTIF_ACCESS,
            )
            s.loaded && !s.relayConnected -> EvaluatedCheck(
                id = "notif_relay",
                title = "Notif relay",
                summary = "Listener dropped — tap to rebind",
                detail = "Notification Access is granted, but HyperOS unbound NotificationRelay from Android's listener service.",
                ok = false,
                weight = 15,
                icon = StatusIconKind.NOTIFICATIONS,
                accent = Color(0xFF4C8BF5),
                actionLabel = "Rebind relay",
                fixAction = StatusFixAction.REBIND_NOTIF_RELAY,
            )
            else -> EvaluatedCheck(
                id = "notif_relay",
                title = "Notif relay",
                summary = "Listener bound & streaming",
                detail = "NotificationRelay is connected and forwarding active alerts and media sessions.",
                ok = true,
                weight = 15,
                icon = StatusIconKind.NOTIFICATIONS,
                accent = Color(0xFF4C8BF5),
            )
        }

        // 4. Background foreground-service + rear brightness sanity check
        val bgServiceCheck = when {
            s.loaded && !s.bgServiceRunning -> EvaluatedCheck(
                id = "bg_service",
                title = "Core daemon",
                summary = "Service stopped — tap to restart",
                detail = "RearPanelService is not running, so sensor watches, weather polling, and AOD automation are paused.",
                ok = false,
                weight = 20,
                icon = StatusIconKind.PERMISSION,
                accent = Color(0xFF2EC872),
                actionLabel = "Start service",
                fixAction = StatusFixAction.START_BG_SERVICE,
            )
            s.loaded && s.rearBrightness == 0 -> EvaluatedCheck(
                id = "bg_service",
                title = "Core daemon",
                summary = "Rear brightness is at 0%",
                detail = "Rear screen brightness is currently set to 0%, making the panel appear very dim.",
                ok = false,
                weight = 6,
                icon = StatusIconKind.PERMISSION,
                accent = Color(0xFF2EC872),
            )
            else -> EvaluatedCheck(
                id = "bg_service",
                title = "Core daemon",
                summary = "Watchdog & relay running",
                detail = "Foreground daemon, proximity/flip watches, and bridge watchdog are running.",
                ok = true,
                weight = 20,
                icon = StatusIconKind.PERMISSION,
                accent = Color(0xFF2EC872),
            )
        }

        // 5. Battery optimization + Battery Saver (60Hz cap / AOD throttling)
        val batteryCheck = when {
            s.loaded && !s.batteryUnrestricted -> EvaluatedCheck(
                id = "battery_power",
                title = "Battery",
                summary = "Restricted — may freeze panel",
                detail = "HyperOS battery optimization can kill TergoUI in the background and freeze the rear AOD/relay.",
                ok = false,
                weight = 15,
                icon = StatusIconKind.BATTERY,
                accent = Color(0xFF34C759),
                actionLabel = "Set unrestricted",
                isPermission = true,
                fixAction = StatusFixAction.OPEN_BATTERY_SETTINGS,
            )
            s.loaded && s.powerSaveMode -> EvaluatedCheck(
                id = "battery_power",
                title = "Battery",
                summary = "Battery saver caps rear at 60Hz",
                detail = "System Battery Saver is enabled, which restricts rear display refresh rate from 120Hz down to 60Hz.",
                ok = false,
                weight = 8,
                icon = StatusIconKind.BATTERY,
                accent = Color(0xFF34C759),
                actionLabel = "Power settings",
                fixAction = StatusFixAction.OPEN_POWER_SAVER_SETTINGS,
            )
            else -> EvaluatedCheck(
                id = "battery_power",
                title = "Battery",
                summary = "Unrestricted · full speed",
                detail = "No battery restrictions or 60Hz power-saver caps are active.",
                ok = true,
                weight = 15,
                icon = StatusIconKind.BATTERY,
                accent = Color(0xFF34C759),
            )
        }

        // 6. Display hardware & Xiaomi subscreencenter conflict check
        val displayConflictCheck = when {
            s.xiaomiRearAppVisible == true -> EvaluatedCheck(
                id = "xiaomi_display",
                title = "Xiaomi app",
                summary = "Visible — tap to hide conflict",
                detail = "Stock com.xiaomi.subscreencenter is active and will hijack the rear display away from TergoUI.",
                ok = false,
                weight = 15,
                icon = StatusIconKind.XIAOMI_APP,
                accent = Color(0xFFFF7A30),
                actionLabel = "Hide Xiaomi app",
                fixAction = StatusFixAction.SHOW_OR_HIDE_PANEL,
            )
            s.rearDisplayId < 0 -> EvaluatedCheck(
                id = "xiaomi_display",
                title = "Rear display",
                summary = "Unsupported or unavailable",
                detail = "Could not detect Display #1 hardware on this phone.",
                ok = false,
                weight = 20,
                icon = StatusIconKind.DISPLAY,
                accent = Color(0xFF38BDF8),
            )
            else -> {
                val hzSuffix = if (s.rearRefreshHz > 0) " · ${s.rearRefreshHz}Hz" else ""
                val prefix = if (s.xiaomiRearAppVisible == false) "Conflict hidden" else "Display ready"
                EvaluatedCheck(
                    id = "xiaomi_display",
                    title = "Rear display",
                    summary = "$prefix$hzSuffix",
                    detail = "Display #${s.rearDisplayId} active${if (s.rearRefreshHz > 0) " at ${s.rearRefreshHz}Hz" else ""}, stock rear launcher out of the way.",
                    ok = true,
                    weight = 15,
                    icon = StatusIconKind.DISPLAY,
                    accent = Color(0xFF38BDF8),
                )
            }
        }

        // 7. Conditional feature permissions (Weather location, Fitness steps, Face camera, Silent/DND)
        data class FeatureIssue(
            val shortMsg: String,
            val longDetail: String,
            val actionLabel: String,
            val isPermission: Boolean,
            val action: StatusFixAction,
        )
        val featureIssues = mutableListOf<FeatureIssue>()
        val optionalHints = mutableListOf<FeatureIssue>()
        if (s.loaded) {
            if (s.fitnessNeedsActivityPerm && !s.activityPermGranted) {
                optionalHints += FeatureIssue(
                    shortMsg = "Optional: Activity for steps",
                    longDetail = "Physical Activity permission is off (optional — needed only if you want Mi Fitness step counting).",
                    actionLabel = "Allow Activity",
                    isPermission = true,
                    action = StatusFixAction.REQUEST_ACTIVITY_PERMISSION,
                )
            }
            if (s.faceEnrolled && !s.cameraPermGranted) {
                optionalHints += FeatureIssue(
                    shortMsg = "Optional: Camera for face unlock",
                    longDetail = "Camera permission is off (optional — needed only for Rear Face Unlock).",
                    actionLabel = "Allow Camera",
                    isPermission = true,
                    action = StatusFixAction.REQUEST_CAMERA_PERMISSION,
                )
            }
            if (s.weatherNeedsLocation && !s.locationPermissionGranted) {
                featureIssues += FeatureIssue(
                    shortMsg = "Location perm needed for weather",
                    longDetail = "Location permission is denied while 'Use phone location' is enabled for Rear Weather.",
                    actionLabel = "Allow Location",
                    isPermission = true,
                    action = StatusFixAction.REQUEST_LOCATION_PERMISSION,
                )
            } else if (s.weatherNeedsLocation && !s.locationServiceEnabled) {
                featureIssues += FeatureIssue(
                    shortMsg = "GPS/Location is turned off",
                    longDetail = "System Location services are turned off, so automatic local weather cannot update.",
                    actionLabel = "Turn on Location",
                    isPermission = false,
                    action = StatusFixAction.OPEN_LOCATION_SETTINGS,
                )
            } else if (s.weatherPlaceUnresolved) {
                featureIssues += FeatureIssue(
                    shortMsg = "Weather city not found",
                    longDetail = "Your typed weather city hasn't resolved to coordinates yet. Check the place name under Weather.",
                    actionLabel = "Open setup",
                    isPermission = false,
                    action = StatusFixAction.OPEN_SETUP,
                )
            }
            if (s.quickTileNeedsDndPolicy && !s.dndPolicyGranted) {
                featureIssues += FeatureIssue(
                    shortMsg = "DND access needed for silent tile",
                    longDetail = "Do Not Disturb access is off — required for the rear Quick Settings Silent/DND toggle to change ringer mode.",
                    actionLabel = "Allow DND",
                    isPermission = true,
                    action = StatusFixAction.OPEN_DND_POLICY_SETTINGS,
                )
            }
        }
        val featureCheck = if (featureIssues.isNotEmpty()) {
            val first = featureIssues.first()
            val extra = if (featureIssues.size > 1) " (+${featureIssues.size - 1} more)" else ""
            val combinedDetail = featureIssues.joinToString("\n• ", prefix = if (featureIssues.size > 1) "• " else "") { it.longDetail }
            EvaluatedCheck(
                id = "feature_perms",
                title = "Feature perms",
                summary = "${first.shortMsg}$extra",
                detail = combinedDetail,
                ok = false,
                weight = (featureIssues.size * 8).coerceAtMost(18),
                icon = StatusIconKind.SETUP,
                accent = Color(0xFF6366F1),
                actionLabel = first.actionLabel,
                isPermission = first.isPermission,
                fixAction = first.action,
            )
        } else {
            val opt = optionalHints.firstOrNull()
            EvaluatedCheck(
                id = "feature_perms",
                title = "Feature perms",
                summary = opt?.shortMsg ?: "All active features ready",
                detail = opt?.longDetail ?: "Camera, Activity, Location, and DND permissions match all enabled features.",
                ok = true,
                weight = 0,
                icon = StatusIconKind.SETUP,
                accent = Color(0xFF6366F1),
                actionLabel = opt?.actionLabel ?: "Fix",
                isPermission = opt?.isPermission ?: false,
                fixAction = opt?.action,
            )
        }

        // 8. Custom assets, fonts & storage integrity check
        val assetsCheck = when {
            s.missingAssetLabels.isNotEmpty() -> {
                val names = s.missingAssetLabels.joinToString(", ")
                EvaluatedCheck(
                    id = "assets_integrity",
                    title = "Assets & fonts",
                    summary = "Missing ${s.missingAssetLabels.take(2).joinToString(", ")} — tap to fix",
                    detail = "Referenced custom files ($names) are missing or unreadable on storage and can be cleaned up cleanly.",
                    ok = false,
                    weight = 12,
                    icon = StatusIconKind.ASSETS,
                    accent = Color(0xFFA855F7),
                    actionLabel = "Repair files",
                    fixAction = StatusFixAction.REPAIR_ASSETS,
                )
            }
            s.lowStorage -> EvaluatedCheck(
                id = "assets_integrity",
                title = "Assets & fonts",
                summary = "Low storage (<100MB free)",
                detail = "Internal storage has under 100MB free, which can block saving screenshots, clips, or config updates.",
                ok = false,
                weight = 8,
                icon = StatusIconKind.ASSETS,
                accent = Color(0xFFA855F7),
            )
            else -> EvaluatedCheck(
                id = "assets_integrity",
                title = "Assets & fonts",
                summary = "All files & fonts verified",
                detail = "All active wallpapers, videos, artwork, custom fonts, and free storage verified.",
                ok = true,
                weight = 12,
                icon = StatusIconKind.ASSETS,
                accent = Color(0xFFA855F7),
            )
        }

        return listOf(
            shizukuCheck,
            panelCheck,
            notifCheck,
            bgServiceCheck,
            batteryCheck,
            displayConflictCheck,
            featureCheck,
            assetsCheck,
        )
    }

    fun score(checks: List<EvaluatedCheck>): Int {
        if (checks.isEmpty()) return 100
        val penalty = checks.sumOf { if (it.ok) 0 else it.weight }
        return (100 - penalty).coerceIn(0, 100)
    }
}
