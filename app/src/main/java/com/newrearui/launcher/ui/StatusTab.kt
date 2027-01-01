package com.newrearui.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.newrearui.launcher.Panel
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class StatusCheck(
    val title: String,
    val summary: String,
    val ok: Boolean,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
)

@Composable
private fun rememberStatusChecks(activity: MainActivity): List<StatusCheck> {
    val status = activity.uiShizukuState.value
    val config = activity.uiConfigState.value
    val showLabel = activity.uiShowLabel.value
    val hasNotificationAccess = activity.uiHasNotificationAccess.value
    val tick = activity.uiStatusTick.value
    val steps = remember(status, tick) {
        Setup.steps(activity, status.granted, status.running)
    }
    fun step(title: String) = steps.firstOrNull { it.title == title }

    val batteryOk = step("No battery restrictions")?.satisfied == true
    val notifNeeded = config.showNotifications || config.showMedia
    val notifOk = hasNotificationAccess || !notifNeeded
    val xiaomiApp = Setup.xiaomiRearAppInstalled(activity)
    val panelOk = status.ready && showLabel != "Show on the back" && showLabel != "Setup"

    return buildList {
        add(
            StatusCheck(
                title = "Shizuku service",
                summary = if (status.running) "Running" else "Not running — needed to place the rear panel",
                ok = status.running,
                actionLabel = if (!status.running) "Open" else null,
                action = {
                    step("Shizuku running")?.let { activity.handleSetupStepClick(it) }
                        ?: activity.toastForStatus("Open Shizuku from its app to start it")
                },
            ),
        )
        add(
            StatusCheck(
                title = "Shizuku permission",
                summary = when {
                    status.granted -> "Granted"
                    status.running -> "Not granted — allow this app to use Shizuku"
                    else -> "Waiting for Shizuku to run"
                },
                ok = status.granted,
                actionLabel = if (status.running && !status.granted) "Allow" else null,
                action = {
                    step("Allow this app in Shizuku")?.let { activity.handleSetupStepClick(it) }
                        ?: activity.graphPub.bridge.requestPermission(activity)
                },
            ),
        )
        add(
            StatusCheck(
                title = "Rear display",
                summary = if (status.rearDisplayId >= 0) "Detected" else "Not found — unsupported phone or display unavailable",
                ok = status.rearDisplayId >= 0,
            ),
        )
        add(
            StatusCheck(
                title = "Battery optimization",
                summary = if (batteryOk) "Unrestricted" else "Restricted — the panel may freeze in the background",
                ok = batteryOk,
                actionLabel = if (!batteryOk) "Open" else null,
                action = { step("No battery restrictions")?.let { activity.handleSetupStepClick(it) } },
            ),
        )
        add(
            StatusCheck(
                title = "Notification access",
                summary = when {
                    hasNotificationAccess -> "Allowed"
                    !notifNeeded -> "Not needed — notifications and media are off"
                    else -> "Off — notifications and media won't mirror to the back"
                },
                ok = notifOk,
                actionLabel = if (!hasNotificationAccess && notifNeeded) "Allow" else null,
                action = { activity.discloseNotificationAccessPub() },
            ),
        )
        if (xiaomiApp != null) {
            add(
                StatusCheck(
                    title = "Xiaomi rear-screen app",
                    summary = if (xiaomiApp) "Visible — it can take the rear display over" else "Hidden — out of the way",
                    ok = !xiaomiApp,
                    actionLabel = if (xiaomiApp) "Hide" else null,
                    action = { activity.onShowHideClicked() },
                ),
            )
        }
        add(
            StatusCheck(
                title = "Rear panel",
                summary = when {
                    panelOk -> "Placed and running"
                    showLabel == "Setup" -> "Setup is incomplete"
                    showLabel == "Show on the back" -> "Hidden — show it on the back"
                    else -> "Not ready — Shizuku needs to be connected"
                },
                ok = panelOk,
                actionLabel = when {
                    showLabel == "Setup" -> "Setup"
                    showLabel == "Show on the back" && status.ready -> "Show"
                    else -> null
                },
                action = {
                    if (showLabel == "Setup") {
                        activity.activeDialog.value = ActiveDialog.SetupChecklist
                    } else {
                        activity.onShowHideClicked()
                    }
                },
            ),
        )
    }
}

internal fun LazyListScope.statusTabItems(activity: MainActivity) {
    item(key = "status_overview") {
        val checks = rememberStatusChecks(activity)
        val issues = checks.count { !it.ok }
        val allGood = issues == 0
        MiuixSectionCard(title = "Status") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (allGood) "✓" else "!",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (allGood) Color(0xFF2E7D32) else Color(Panel.Palette.CRIT),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (allGood) {
                                "Everything looks good"
                            } else {
                                "$issues ${if (issues == 1) "issue needs" else "issues need"} attention"
                            },
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (allGood) {
                                "Rear panel, Shizuku, permissions and settings are healthy."
                            } else {
                                "Tap Heal to fix the first issue, or use a check below."
                            },
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MiuixButton(
                        text = "Re-check",
                        onClick = { activity.refreshStatusPub() },
                        modifier = Modifier.weight(1f),
                    )
                    MiuixButton(
                        text = "Heal",
                        primary = true,
                        onClick = { activity.healStatusPub() },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    item(key = "status_checks") {
        val checks = rememberStatusChecks(activity)
        MiuixSectionCard(title = "Health checks") {
            checks.forEach { check ->
                BasicComponent(
                    title = "${if (check.ok) "✓" else "!"}  ${check.title}",
                    summary = check.summary,
                    endActions = {
                        if (!check.ok && check.actionLabel != null) {
                            Text(
                                text = check.actionLabel,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.primary,
                            )
                        }
                    },
                    onClick = {
                        if (!check.ok && check.actionLabel != null) check.action?.invoke()
                    },
                )
            }
        }
    }

    item(key = "status_backup") {
        MiuixSectionCard(title = "Backup & restore") {
            BasicComponent(
                title = "Backup settings",
                summary = "Copy settings JSON or save it to a file",
                endActions = {
                    Text(
                        text = "Backup",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.primary,
                    )
                },
                onClick = { activity.activeDialog.value = ActiveDialog.ConfigTransfer },
            )
            BasicComponent(
                title = "Restore settings",
                summary = "Paste JSON or choose a backup file to restore",
                endActions = {
                    Text(
                        text = "Restore",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.primary,
                    )
                },
                onClick = { activity.activeDialog.value = ActiveDialog.ConfigTransfer },
            )
            Text(
                text = "Backups include appearance, widgets, clock, media, apps and AOD settings. " +
                    "Photos, videos and fonts stay on this phone and are not embedded in the JSON. " +
                    "Restoring replaces all current settings.",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }

    item(key = "status_tools") {
        MiuixSectionCard(title = "Setup & troubleshooting") {
            BasicComponent(
                title = "Setup & permissions",
                summary = "Review Shizuku, notification access, battery and autostart steps",
                endActions = {
                    Text(
                        text = "Open",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.primary,
                    )
                },
                onClick = { activity.activeDialog.value = ActiveDialog.SetupChecklist },
            )
            BasicComponent(
                title = "Troubleshooting & reset",
                summary = "Copy rear diagnostics report or reset all settings to defaults",
                endActions = {
                    Text(
                        text = "Open",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.primary,
                    )
                },
                onClick = { activity.activeDialog.value = ActiveDialog.Advanced },
            )
        }
    }
}
