package com.newrearui.launcher.ui

import android.os.Build
import android.provider.Settings
import com.newrearui.launcher.rear.HapticCue
import com.newrearui.launcher.rear.RearHaptics
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.newrearui.launcher.service.RearPanelService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal enum class StatusIconKind {
    SHIZUKU,
    PERMISSION,
    DISPLAY,
    BATTERY,
    NOTIFICATIONS,
    XIAOMI_APP,
    REAR_PANEL,
    SETUP,
    ASSETS,
}

internal data class StatusCheck(
    val id: String,
    val title: String,
    val summary: String,
    val detail: String,
    val ok: Boolean,
    val weight: Int,
    val icon: StatusIconKind,
    val accent: Color,
    val isPermission: Boolean = false,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
)

internal fun computeStatusScore(checks: List<StatusCheck>): Int {
    if (checks.isEmpty()) return 100
    val penalty = checks.sumOf { if (it.ok) 0 else it.weight }
    return (100 - penalty).coerceIn(0, 100)
}

@Composable
internal fun rememberStatusChecks(activity: MainActivity): Pair<List<StatusCheck>, Boolean> {
    val status = activity.uiShizukuState.value
    val config = activity.uiConfigState.value
    val showLabel = activity.uiShowLabel.value
    val hasNotificationAccess = activity.uiHasNotificationAccess.value
    val tick = activity.uiStatusTick.value
    val scope = rememberCoroutineScope()

    var snapshot by remember {
        mutableStateOf(
            StatusSnapshot(
                shizukuRunning = status.running,
                shizukuGranted = status.granted,
                rearDisplayId = status.rearDisplayId,
                panelShownRequested = showLabel != "Show on the back" && showLabel != "Setup",
                setupIncomplete = showLabel == "Setup",
                notifAccessGranted = hasNotificationAccess,
                notifNeeded = config.showNotifications || config.showMedia,
                loaded = false,
            ),
        )
    }

    LaunchedEffect(status, config, showLabel, hasNotificationAccess, tick) {
        snapshot = withContext(Dispatchers.IO) {
            StatusDiagnostics.probe(
                context = activity,
                bridge = activity.graphPub.bridge,
                config = config,
                status = status,
                showLabel = showLabel,
                hasNotificationAccess = hasNotificationAccess,
            )
        }
    }

    fun dispatchFix(fix: StatusFixAction) {
        when (fix) {
            StatusFixAction.OPEN_SHIZUKU -> {
                val step = Setup.steps(activity, status.granted, status.running).firstOrNull { it.title == "Shizuku running" }
                step?.let { activity.handleSetupStepClick(it) }
                    ?: activity.toastForStatus("Open Shizuku from its app to start it")
            }
            StatusFixAction.GRANT_SHIZUKU -> {
                val step = Setup.steps(activity, status.granted, status.running).firstOrNull { it.title == "Allow this app in Shizuku" }
                step?.let { activity.handleSetupStepClick(it) }
                    ?: activity.graphPub.bridge.requestPermission(activity)
            }
            StatusFixAction.REBIND_BRIDGE -> {
                activity.graphPub.bridge.bind()
                activity.toastForStatus("Rebinding Shizuku shell service…")
                scope.launch {
                    delay(850)
                    activity.refreshStatusPub()
                }
            }
            StatusFixAction.OPEN_SETUP -> {
                activity.activeDialog.value = ActiveDialog.SetupChecklist
            }
            StatusFixAction.SHOW_OR_HIDE_PANEL -> {
                activity.onShowHideClicked()
            }
            StatusFixAction.ENSURE_PANEL_ON_REAR -> {
                activity.toastForStatus("Restoring rear panel on Display #${status.rearDisplayId}…")
                scope.launch(Dispatchers.IO) {
                    runCatching { activity.graphPub.bridge.ensureOnRear() }
                    delay(650)
                    withContext(Dispatchers.Main) { activity.refreshStatusPub() }
                }
            }
            StatusFixAction.ALLOW_NOTIF_ACCESS -> {
                activity.discloseNotificationAccessPub()
            }
            StatusFixAction.REBIND_NOTIF_RELAY -> {
                activity.rebindNotificationRelayPub()
            }
            StatusFixAction.START_BG_SERVICE -> {
                RearPanelService.start(activity)
                activity.toastForStatus("Starting background service…")
                scope.launch {
                    delay(650)
                    activity.refreshStatusPub()
                }
            }
            StatusFixAction.OPEN_BATTERY_SETTINGS -> {
                val step = Setup.steps(activity, status.granted, status.running).firstOrNull { it.title == "No battery restrictions" }
                if (step != null) {
                    activity.handleSetupStepClick(step)
                } else {
                    activity.openSystemSettingPub(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                }
            }
            StatusFixAction.OPEN_POWER_SAVER_SETTINGS -> {
                activity.openSystemSettingPub(Settings.ACTION_BATTERY_SAVER_SETTINGS)
            }
            StatusFixAction.OPEN_LOCATION_SETTINGS -> {
                activity.openSystemSettingPub(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            }
            StatusFixAction.OPEN_DND_POLICY_SETTINGS -> {
                activity.openSystemSettingPub(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            }
            StatusFixAction.REQUEST_ACTIVITY_PERMISSION -> {
                activity.requestActivityRecognition()
            }
            StatusFixAction.REQUEST_LOCATION_PERMISSION -> {
                activity.requestLocationPermissionPub()
            }
            StatusFixAction.REQUEST_CAMERA_PERMISSION -> {
                activity.requestCameraPermissionPub()
            }
            StatusFixAction.REPAIR_ASSETS -> {
                activity.repairBrokenAssetsPub()
            }
        }
    }

    val evaluated = remember(snapshot) { StatusDiagnostics.evaluate(snapshot) }
    val checks = evaluated.map { e ->
        StatusCheck(
            id = e.id,
            title = e.title,
            summary = e.summary,
            detail = e.detail,
            ok = e.ok,
            weight = e.weight,
            icon = e.icon,
            accent = e.accent,
            isPermission = e.isPermission,
            actionLabel = e.actionLabel,
            action = e.fixAction?.let { fix -> { dispatchFix(fix) } },
        )
    }
    return checks to snapshot.loaded
}

/** Handles tapping Fix or an issue card: tells what's wrong on the front and directly asks if it's a permission. */
private fun handleStatusFixClick(
    activity: MainActivity,
    checks: List<StatusCheck>,
    specific: StatusCheck? = null,
) {
    val failing = checks.filter { !it.ok }
    val target = specific ?: failing.firstOrNull() ?: return
    val allDetails = if (specific != null || failing.size <= 1) {
        target.detail
    } else {
        failing.joinToString("\n\n") { "• ${it.title}: ${it.detail}" }
    }
    val dialogTitle = if (specific != null) {
        "${target.title} — what's wrong"
    } else if (failing.size == 1) {
        "${target.title} — what's wrong"
    } else {
        "${failing.size} issues detected"
    }
    val fixFn = target.action
    if (target.isPermission && fixFn != null) {
        // Tell the user clearly on the front UI AND ask for the permission immediately!
        activity.activeDialog.value = ActiveDialog.StatusIssue(
            title = dialogTitle,
            detail = allDetails,
            fixLabel = target.actionLabel ?: "Grant permission",
            isPermission = true,
            onFix = fixFn,
        )
        fixFn()
    } else if (fixFn != null) {
        activity.activeDialog.value = ActiveDialog.StatusIssue(
            title = dialogTitle,
            detail = allDetails,
            fixLabel = target.actionLabel ?: "Fix now",
            isPermission = false,
            onFix = fixFn,
        )
    } else {
        activity.activeDialog.value = ActiveDialog.StatusIssue(
            title = dialogTitle,
            detail = allDetails,
            fixLabel = "Re-check",
            isPermission = false,
            onFix = { activity.refreshStatusPub() },
        )
    }
}

internal fun LazyListScope.statusTabItems(
    activity: MainActivity,
    checks: List<StatusCheck>,
    envLoaded: Boolean,
    scanNonce: Int,
    onRequestScan: () -> Unit,
    entranceTick: Int,
) {
    item(key = "status_overview") {
        StatusHeroSection(
            activity = activity,
            checks = checks,
            envLoaded = envLoaded,
            scanNonce = scanNonce,
            onRequestScan = onRequestScan,
        )
    }

    val failing = checks.filter { !it.ok }
    if (failing.isNotEmpty()) {
        item(key = "status_issue_banner") {
            StatusIssueSummaryCard(
                failing = failing,
                entranceTick = entranceTick,
                onTapFix = { check -> handleStatusFixClick(activity, checks, check) },
            )
        }
    }

    item(key = "status_checks") {
        StatusTileGrid(
            checks = checks,
            entranceTick = entranceTick,
            onTapIssue = { check -> handleStatusFixClick(activity, checks, check) },
        )
    }

    item(key = "status_tools") {
        StatusCommonToolsCard(
            activity = activity,
            entranceTick = entranceTick,
        )
    }
}

private val HyperOsOrange = Color(0xFFFF5E14)
private val HyperOsRed = Color(0xFFFF3B30)
private val HyperOsGreen = Color(0xFF22C970)
private val SmoothEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val CycleEase = CubicBezierEasing(0.20f, 0.0f, 0.18f, 1.0f)

private const val TRAIL_STEP = 0.044f
private const val PHASE_END = 1f + 4f * TRAIL_STEP

private fun smoothstep01(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

@Composable
private fun StatusHeroSection(
    activity: MainActivity,
    checks: List<StatusCheck>,
    envLoaded: Boolean,
    scanNonce: Int,
    onRequestScan: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val issues = checks.count { !it.ok }
    val targetScore = remember(checks) { computeStatusScore(checks) }

    var scanning by remember { mutableStateOf(true) }
    val phaseAnim = remember { Animatable(0f) }
    val buttonAnim = remember { Animatable(0f) }

    LaunchedEffect(scanNonce) {
        scanning = true
        phaseAnim.snapTo(0f)
        buttonAnim.snapTo(0f)
        // Graceful, unhurried 3D sweep with a long gentle deceleration as all 4 trails land on the outer edge.
        phaseAnim.animateTo(
            targetValue = PHASE_END,
            animationSpec = tween(durationMillis = 1900, easing = CycleEase),
        )
        scanning = false
        buttonAnim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        )
    }

    val phase = phaseAnim.value
    val trailStep = TRAIL_STEP * smoothstep01(0f, 0.14f, phase)
    // Gentle crossfade into the static ring over the final glide so it never snaps.
    val settle = smoothstep01(PHASE_END - 0.12f, PHASE_END, phase)
    val buttonReveal = buttonAnim.value

    val displayedScore by animateIntAsState(
        targetValue = if (scanning && !envLoaded) 88 else targetScore,
        animationSpec = tween(durationMillis = 480, easing = SmoothEase),
        label = "statusScore",
    )

    val rawAccent = when {
        targetScore >= 100 -> HyperOsGreen
        targetScore >= 60 -> HyperOsOrange
        else -> HyperOsRed
    }
    val accent by animateColorAsState(
        targetValue = rawAccent,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "statusAccent",
    )

    val orbEntrance by animateFloatAsState(
        targetValue = 1f,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 280f),
        label = "orbEntrance",
    )

    val onOrbPrimary = if (dark) Color.White else MiuixTheme.colorScheme.onSurface
    val onOrbSecondary = if (dark) Color.White.copy(alpha = 0.56f) else MiuixTheme.colorScheme.onSurfaceVariantSummary

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 4.dp),
    ) {
        // Top-right hexagon settings/troubleshooting button (matches HyperOS Security top-right icon).
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(40.dp)
                .clip(CircleShape)
                .clickable { activity.activeDialog.value = ActiveDialog.Advanced },
            contentAlignment = Alignment.Center,
        ) {
            HexagonSettingsIcon(
                color = if (dark) Color.White.copy(alpha = 0.88f) else MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }

        // Centered 3D HyperOS AGSL Orb
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(top = 12.dp, bottom = 2.dp)
                .size(280.dp)
                .graphicsLayer {
                    val s = 0.93f + 0.07f * orbEntrance
                    scaleX = s
                    scaleY = s
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    if (!scanning) {
                        RearHaptics.play(activity, HapticCue.CLICK)
                        activity.refreshStatusPub()
                        onRequestScan()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            HyperOsStatusOrbCanvas(
                accent = accent,
                phase = phase,
                trail = trailStep,
                settle = settle,
                dark = dark,
                modifier = Modifier.fillMaxSize(),
            )

            // Single centered Column inside the orb so Score, Subtitle, and Fix/Re-check pill have tight equal spacing!
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .graphicsLayer {
                        translationY = 4.dp.toPx() * buttonReveal
                    },
            ) {
                Text(
                    text = displayedScore.toString(),
                    style = TextStyle(
                        fontSize = 62.sp,
                        lineHeight = 64.sp,
                        fontWeight = FontWeight.Normal,
                        color = onOrbPrimary,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                    ),
                    maxLines = 1,
                )
                Spacer(Modifier.height(6.dp))
                AnimatedContent(
                    targetState = when {
                        scanning -> "Scanning…"
                        issues == 0 -> "Everything looks good"
                        issues == 1 -> "1 issue detected"
                        else -> "$issues issues detected"
                    },
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                    transitionSpec = {
                        fadeIn(tween(200)) togetherWith fadeOut(tween(140))
                    },
                    label = "statusSubtitle",
                ) { subtitle ->
                    Text(
                        text = subtitle,
                        style = TextStyle(
                            fontSize = 13.5.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Normal,
                            color = onOrbSecondary,
                            textAlign = TextAlign.Center,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                Spacer(Modifier.height(6.dp))

                // Reserve compact vertical space cleanly via alpha/scale transition so text nudges gently, matching score↔subtitle spacing!
                val pillLabel = if (issues > 0) "Fix" else "Re-check"
                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            alpha = buttonReveal
                            val sc = 0.88f + 0.12f * buttonReveal
                            scaleX = sc
                            scaleY = sc
                        }
                        .clip(CircleShape)
                        .background(
                            accent.copy(alpha = if (dark) 0.22f else 0.15f),
                        )
                        .clickable(enabled = buttonReveal > 0.5f) {
                            RearHaptics.play(activity, if (issues > 0) HapticCue.CONFIRM else HapticCue.CLICK)
                            if (issues > 0) {
                                handleStatusFixClick(activity, checks)
                            } else {
                                activity.refreshStatusPub()
                                onRequestScan()
                            }
                        }
                        .padding(horizontal = 20.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = pillLabel,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusIssueSummaryCard(
    failing: List<StatusCheck>,
    entranceTick: Int,
    onTapFix: (StatusCheck) -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val first = failing.first()
    val bg = if (dark) HyperOsOrange.copy(alpha = 0.12f) else HyperOsOrange.copy(alpha = 0.10f)
    val border = HyperOsOrange.copy(alpha = if (dark) 0.28f else 0.32f)
    val shape = RoundedCornerShape(18.dp)

    StaggeredEntrance(key = entranceTick, delayMs = 20) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bg)
                .border(width = 0.8.dp, color = border, shape = shape)
                .clickable { onTapFix(first) }
                .padding(horizontal = 15.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(HyperOsRed),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (failing.size == 1) first.title else "${failing.size} issues detected",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HyperOsOrange,
                    maxLines = 1,
                )
                Text(
                    text = first.detail,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = first.actionLabel ?: "Fix",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = HyperOsOrange,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HyperOsStatusOrbCanvas(
    accent: Color,
    phase: Float,
    trail: Float,
    settle: Float,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    val brightAccent = remember(accent) {
        Color(
            red = (accent.red + (1f - accent.red) * 0.42f).coerceIn(0f, 1f),
            green = (accent.green + (1f - accent.green) * 0.42f).coerceIn(0f, 1f),
            blue = (accent.blue + (1f - accent.blue) * 0.28f).coerceIn(0f, 1f),
            alpha = 1f,
        )
    }
    val deepAccent = remember(accent) {
        Color(
            red = accent.red * 0.42f,
            green = accent.green * 0.42f,
            blue = accent.blue * 0.42f,
            alpha = 1f,
        )
    }
    val runtimeShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { StatusOrbShader.create() }.getOrNull()
        } else {
            null
        }
    }
    val shaderPaint = remember(runtimeShader) {
        if (runtimeShader != null) {
            android.graphics.Paint().apply {
                isAntiAlias = true
                shader = runtimeShader
            }
        } else {
            null
        }
    }

    Canvas(modifier = modifier) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtimeShader != null && shaderPaint != null) {
            StatusOrbShader.update(
                shader = runtimeShader,
                width = size.width,
                height = size.height,
                phase = phase,
                trail = trail,
                settle = settle,
                dark = dark,
                accent = accent,
                bright = brightAccent,
            )
            shaderPaint.shader = runtimeShader
            drawContext.canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, shaderPaint)
            return@Canvas
        }

        // Software/Canvas fallback for pre-Android 13 or JVM unit-test environments.
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val radius = size.minDimension * 0.415f
        val scanWeight = (1f - settle).coerceIn(0f, 1f)
        val clampedU = phase.coerceIn(0f, 1f)
        val env = smoothstep01(0f, 0.14f, clampedU) * smoothstep01(1f, 0.88f, clampedU)
        val rollZ = clampedU * 2f * PI.toFloat() * 0.70f
        val tiltX = env * (0.46f * PI.toFloat() + 0.10f * PI.toFloat() * sin(2f * PI.toFloat() * clampedU))

        drawCircle(
            brush = Brush.radialGradient(
                0.0f to accent.copy(alpha = if (dark) 0.08f + 0.08f * settle else 0.04f + 0.05f * settle),
                0.76f to accent.copy(alpha = if (dark) 0.14f + 0.14f * settle else 0.08f + 0.08f * settle),
                1.0f to Color.Transparent,
                center = Offset(cx, cy),
                radius = radius * 1.24f,
            ),
            radius = radius * 1.24f,
            center = Offset(cx, cy),
        )
        if (scanWeight > 0.01f) {
            drawOrbRibbonPass(
                cx = cx,
                cy = cy,
                radius = radius,
                tiltX = tiltX,
                rollZ = rollZ,
                bandHalf = 0.36f * env + 0.04f,
                frontPass = false,
                accent = deepAccent,
                brightAccent = accent,
                alphaScale = scanWeight * 0.85f,
            )
        }
        val sphereCenter = Offset(cx - radius * 0.24f, cy - radius * 0.28f)
        val bodyHi = if (dark) Color(0xFF2B282A) else Color(0xFFEAECEF)
        val bodyMid = if (dark) Color(0xFF141315) else Color(0xFFF6F7F9)
        val bodyEdge = if (dark) Color(0xFF060608) else Color(0xFFE1E4E9)
        val sphereAlpha = if (dark) (0.94f - 0.24f * settle) else (0.96f - 0.14f * settle)
        drawCircle(
            brush = Brush.radialGradient(
                0.0f to bodyHi.copy(alpha = sphereAlpha),
                0.55f to bodyMid.copy(alpha = sphereAlpha),
                1.0f to bodyEdge.copy(alpha = sphereAlpha),
                center = sphereCenter,
                radius = radius * 1.28f,
            ),
            radius = radius,
            center = Offset(cx, cy),
        )
        if (scanWeight > 0.01f) {
            drawOrbRibbonPass(
                cx = cx,
                cy = cy,
                radius = radius,
                tiltX = tiltX,
                rollZ = rollZ,
                bandHalf = 0.38f * env + 0.04f,
                frontPass = true,
                accent = accent,
                brightAccent = brightAccent,
                alphaScale = scanWeight,
            )
        }
        if (settle > 0.02f) {
            val strokePx = 6.dp.toPx()
            drawCircle(
                color = accent.copy(alpha = 0.32f * settle),
                radius = radius,
                center = Offset(cx, cy),
                style = Stroke(width = strokePx * 2.2f),
            )
            drawCircle(
                color = accent.copy(alpha = settle),
                radius = radius,
                center = Offset(cx, cy),
                style = Stroke(width = strokePx),
            )
        }
    }
}

private fun DrawScope.drawOrbRibbonPass(
    cx: Float,
    cy: Float,
    radius: Float,
    tiltX: Float,
    rollZ: Float,
    bandHalf: Float,
    frontPass: Boolean,
    accent: Color,
    brightAccent: Color,
    alphaScale: Float,
) {
    val cosT = cos(tiltX)
    val sinT = sin(tiltX)
    val cosR = cos(rollZ)
    val sinR = sin(rollZ)
    val steps = 72
    val twoPi = 2f * PI.toFloat()

    val layers = 5
    val path = Path()
    for (layer in 0 until layers) {
        val frac = layer.toFloat() / (layers - 1).toFloat()
        val phi = -bandHalf + frac * (bandHalf * 1.45f)
        val cosP = cos(phi)
        val sinP = sin(phi)
        val isLeadingEdge = layer == layers - 1
        val layerAlpha = when {
            isLeadingEdge -> 0.96f * alphaScale
            layer == layers - 2 -> 0.62f * alphaScale
            layer == layers - 3 -> 0.38f * alphaScale
            layer == layers - 4 -> 0.21f * alphaScale
            else -> 0.10f * alphaScale
        }
        val strokeWidth = if (isLeadingEdge) 5.dp.toPx() else 4.dp.toPx()
        val strokeColor = if (isLeadingEdge) brightAccent.copy(alpha = layerAlpha) else accent.copy(alpha = layerAlpha)

        path.reset()
        var started = false
        for (i in 0..steps) {
            val theta = (i.toFloat() / steps) * twoPi
            val x0 = radius * cosP * cos(theta)
            val y0 = radius * cosP * sin(theta)
            val z0 = radius * sinP

            val y1 = y0 * cosT - z0 * sinT
            val z1 = y0 * sinT + z0 * cosT
            val x2 = x0 * cosR - y1 * sinR
            val y2 = x0 * sinR + y1 * cosR

            val onThisSide = if (frontPass) z1 >= -radius * 0.04f else z1 <= radius * 0.04f
            if (onThisSide) {
                val px = cx + x2
                val py = cy + y2
                if (!started) {
                    path.moveTo(px, py)
                    started = true
                } else {
                    path.lineTo(px, py)
                }
            } else {
                started = false
            }
        }
        drawPath(
            path = path,
            color = strokeColor,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun StatusTileGrid(
    checks: List<StatusCheck>,
    entranceTick: Int,
    onTapIssue: (StatusCheck) -> Unit,
) {
    val rows = remember(checks) { checks.chunked(2) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        rows.forEachIndexed { rowIndex, pair ->
            StaggeredEntrance(
                key = entranceTick,
                delayMs = 35 + rowIndex * 34,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    pair.forEach { check ->
                        StatusCheckTile(
                            check = check,
                            onClick = { if (!check.ok) onTapIssue(check) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCheckTile(
    check: StatusCheck,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = isSystemInDarkTheme()
    val cardBg = if (dark) Color(0xFF1A1B1E) else MiuixTheme.colorScheme.surfaceContainer
    val cardBorder = if (!check.ok) {
        HyperOsOrange.copy(alpha = if (dark) 0.22f else 0.30f)
    } else {
        if (dark) Color.White.copy(alpha = 0.04f) else MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.35f)
    }
    val titleColor = if (!check.ok) HyperOsOrange else MiuixTheme.colorScheme.onSurface
    val summaryColor = if (!check.ok) {
        HyperOsOrange.copy(alpha = if (dark) 0.85f else 0.90f)
    } else {
        MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    val shape = RoundedCornerShape(22.dp)

    Column(
        modifier = modifier
            .heightIn(min = 122.dp)
            .clip(shape)
            .background(cardBg)
            .border(width = 0.8.dp, color = cardBorder, shape = shape)
            .clickable(enabled = !check.ok, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            StatusTileIcon(
                kind = check.icon,
                tint = check.accent,
                modifier = Modifier.size(26.dp),
            )
            if (!check.ok) {
                Box(
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(HyperOsRed),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = check.title,
                fontSize = 16.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = check.summary,
                fontSize = 12.5.sp,
                lineHeight = 16.5.sp,
                color = summaryColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusCommonToolsCard(
    activity: MainActivity,
    entranceTick: Int,
) {
    val dark = isSystemInDarkTheme()
    val cardBg = if (dark) Color(0xFF1A1B1E) else MiuixTheme.colorScheme.surfaceContainer
    val cardBorder = if (dark) Color.White.copy(alpha = 0.04f) else MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.35f)
    val shape = RoundedCornerShape(22.dp)

    StaggeredEntrance(
        key = entranceTick,
        delayMs = 175,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(cardBg)
                .border(width = 0.8.dp, color = cardBorder, shape = shape)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Common tools",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "JSON & repair",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                CommonToolButton(
                    label = "Backup",
                    tint = Color(0xFF7C6BFF),
                    icon = ToolIconKind.BACKUP,
                    onClick = { activity.activeDialog.value = ActiveDialog.ConfigTransfer },
                    modifier = Modifier.weight(1f),
                )
                CommonToolButton(
                    label = "Restore",
                    tint = Color(0xFF3A9BFF),
                    icon = ToolIconKind.RESTORE,
                    onClick = { activity.activeDialog.value = ActiveDialog.ConfigTransfer },
                    modifier = Modifier.weight(1f),
                )
                CommonToolButton(
                    label = "Setup",
                    tint = Color(0xFF2ECC71),
                    icon = ToolIconKind.SETUP,
                    onClick = { activity.activeDialog.value = ActiveDialog.SetupChecklist },
                    modifier = Modifier.weight(1f),
                )
                CommonToolButton(
                    label = "Reset",
                    tint = Color(0xFFFF7043),
                    icon = ToolIconKind.RESET,
                    onClick = { activity.activeDialog.value = ActiveDialog.Advanced },
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                text = "Backups save settings JSON; photos, videos and fonts stay on this phone.",
                fontSize = 11.5.sp,
                lineHeight = 15.5.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

private enum class ToolIconKind { BACKUP, RESTORE, SETUP, RESET }

@Composable
private fun CommonToolButton(
    label: String,
    tint: Color,
    icon: ToolIconKind,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(modifier = Modifier.size(26.dp)) {
            val w = size.width
            val h = size.height
            val sw = 2.3.dp.toPx()
            when (icon) {
                ToolIconKind.BACKUP -> {
                    drawRoundRect(
                        color = tint.copy(alpha = 0.22f),
                        topLeft = Offset(w * 0.12f, h * 0.50f),
                        size = Size(w * 0.76f, h * 0.38f),
                        cornerRadius = CornerRadius(5.dp.toPx()),
                    )
                    drawLine(tint, Offset(w * 0.5f, h * 0.62f), Offset(w * 0.5f, h * 0.16f), strokeWidth = sw, cap = StrokeCap.Round)
                    val arrow = Path().apply {
                        moveTo(w * 0.30f, h * 0.34f)
                        lineTo(w * 0.50f, h * 0.14f)
                        lineTo(w * 0.70f, h * 0.34f)
                    }
                    drawPath(arrow, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawLine(tint, Offset(w * 0.20f, h * 0.84f), Offset(w * 0.80f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
                }
                ToolIconKind.RESTORE -> {
                    drawRoundRect(
                        color = tint.copy(alpha = 0.22f),
                        topLeft = Offset(w * 0.12f, h * 0.50f),
                        size = Size(w * 0.76f, h * 0.38f),
                        cornerRadius = CornerRadius(5.dp.toPx()),
                    )
                    drawLine(tint, Offset(w * 0.5f, h * 0.14f), Offset(w * 0.5f, h * 0.62f), strokeWidth = sw, cap = StrokeCap.Round)
                    val arrow = Path().apply {
                        moveTo(w * 0.30f, h * 0.44f)
                        lineTo(w * 0.50f, h * 0.64f)
                        lineTo(w * 0.70f, h * 0.44f)
                    }
                    drawPath(arrow, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawLine(tint, Offset(w * 0.20f, h * 0.84f), Offset(w * 0.80f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
                }
                ToolIconKind.SETUP -> {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.18f, h * 0.18f),
                        size = Size(w * 0.64f, h * 0.72f),
                        cornerRadius = CornerRadius(5.dp.toPx()),
                    )
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.34f, h * 0.08f),
                        size = Size(w * 0.32f, h * 0.16f),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                    )
                    val check = Path().apply {
                        moveTo(w * 0.35f, h * 0.56f)
                        lineTo(w * 0.46f, h * 0.67f)
                        lineTo(w * 0.67f, h * 0.44f)
                    }
                    drawPath(check, Color(0xFF14161A), style = Stroke(2.3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                ToolIconKind.RESET -> {
                    drawArc(
                        color = tint,
                        startAngle = -50f,
                        sweepAngle = 290f,
                        useCenter = false,
                        topLeft = Offset(w * 0.14f, h * 0.14f),
                        size = Size(w * 0.72f, h * 0.72f),
                        style = Stroke(width = sw, cap = StrokeCap.Round),
                    )
                    val head = Path().apply {
                        moveTo(w * 0.72f, h * 0.12f)
                        lineTo(w * 0.84f, h * 0.30f)
                        lineTo(w * 0.64f, h * 0.32f)
                    }
                    drawPath(head, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
        Text(
            text = label,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StaggeredEntrance(
    key: Int,
    delayMs: Int,
    content: @Composable () -> Unit,
) {
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        if (delayMs > 0) delay(delayMs.toLong())
        progress.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 310f),
        )
    }
    Box(
        modifier = Modifier.graphicsLayer {
            val p = progress.value
            alpha = p.coerceIn(0f, 1f)
            translationY = (1f - p) * 22.dp.toPx()
        },
    ) {
        content()
    }
}

@Composable
private fun HexagonSettingsIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val r = size.minDimension * 0.42f
        val hex = Path()
        for (i in 0 until 6) {
            val angle = (PI / 3.0 * i - PI / 2.0)
            val px = cx + (r * cos(angle)).toFloat()
            val py = cy + (r * sin(angle)).toFloat()
            if (i == 0) hex.moveTo(px, py) else hex.lineTo(px, py)
        }
        hex.close()
        drawPath(hex, color, style = Stroke(width = 1.9.dp.toPx(), join = StrokeJoin.Round))
        drawCircle(color, radius = r * 0.34f, center = Offset(cx, cy), style = Stroke(width = 1.9.dp.toPx()))
    }
}

@Composable
private fun StatusTileIcon(
    kind: StatusIconKind,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val darkCut = Color(0xFF1A1B1E)
        when (kind) {
            StatusIconKind.SHIZUKU -> {
                val bolt = Path().apply {
                    moveTo(w * 0.56f, h * 0.08f)
                    lineTo(w * 0.22f, h * 0.55f)
                    lineTo(w * 0.48f, h * 0.55f)
                    lineTo(w * 0.42f, h * 0.92f)
                    lineTo(w * 0.78f, h * 0.44f)
                    lineTo(w * 0.52f, h * 0.44f)
                    close()
                }
                drawPath(bolt, tint)
            }
            StatusIconKind.PERMISSION -> {
                drawCircle(tint, radius = w * 0.42f, center = Offset(w * 0.5f, h * 0.5f))
                drawLine(
                    color = darkCut,
                    start = Offset(w * 0.50f, h * 0.50f),
                    end = Offset(w * 0.74f, h * 0.24f),
                    strokeWidth = 2.4.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            StatusIconKind.BATTERY -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.37f, h * 0.07f),
                    size = Size(w * 0.26f, h * 0.11f),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.22f, h * 0.18f),
                    size = Size(w * 0.56f, h * 0.74f),
                    cornerRadius = CornerRadius(5.dp.toPx()),
                )
                drawLine(
                    color = darkCut,
                    start = Offset(w * 0.36f, h * 0.55f),
                    end = Offset(w * 0.64f, h * 0.55f),
                    strokeWidth = 2.0.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            StatusIconKind.NOTIFICATIONS -> {
                val bell = Path().apply {
                    moveTo(w * 0.50f, h * 0.12f)
                    cubicTo(w * 0.28f, h * 0.12f, w * 0.22f, h * 0.32f, w * 0.22f, h * 0.54f)
                    lineTo(w * 0.14f, h * 0.72f)
                    lineTo(w * 0.86f, h * 0.72f)
                    lineTo(w * 0.78f, h * 0.54f)
                    cubicTo(w * 0.78f, h * 0.32f, w * 0.72f, h * 0.12f, w * 0.50f, h * 0.12f)
                    close()
                }
                drawPath(bell, tint)
                drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.50f, h * 0.84f))
            }
            StatusIconKind.DISPLAY -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.20f),
                    size = Size(w * 0.80f, h * 0.60f),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                )
                drawCircle(darkCut, radius = w * 0.09f, center = Offset(w * 0.29f, h * 0.39f))
                drawCircle(darkCut, radius = w * 0.09f, center = Offset(w * 0.29f, h * 0.61f))
            }
            StatusIconKind.REAR_PANEL -> {
                val gap = w * 0.10f
                val cell = w * 0.35f
                val pad = w * 0.10f
                val cr = CornerRadius(3.5.dp.toPx())
                drawRoundRect(tint, Offset(pad, pad), Size(cell, cell), cr)
                drawRoundRect(tint, Offset(pad + cell + gap, pad), Size(cell, cell), cr)
                drawRoundRect(tint, Offset(pad, pad + cell + gap), Size(cell, cell), cr)
                drawRoundRect(tint, Offset(pad + cell + gap, pad + cell + gap), Size(cell, cell), cr)
            }
            StatusIconKind.XIAOMI_APP -> {
                val shield = Path().apply {
                    moveTo(w * 0.50f, h * 0.08f)
                    lineTo(w * 0.84f, h * 0.22f)
                    lineTo(w * 0.84f, h * 0.54f)
                    cubicTo(w * 0.84f, h * 0.74f, w * 0.68f, h * 0.86f, w * 0.50f, h * 0.93f)
                    cubicTo(w * 0.32f, h * 0.86f, w * 0.16f, h * 0.74f, w * 0.16f, h * 0.54f)
                    lineTo(w * 0.16f, h * 0.22f)
                    close()
                }
                drawPath(shield, tint)
                val diamond = Path().apply {
                    moveTo(w * 0.50f, h * 0.32f)
                    lineTo(w * 0.64f, h * 0.50f)
                    lineTo(w * 0.50f, h * 0.68f)
                    lineTo(w * 0.36f, h * 0.50f)
                    close()
                }
                drawPath(diamond, darkCut)
            }
            StatusIconKind.SETUP -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.16f, h * 0.14f),
                    size = Size(w * 0.68f, h * 0.74f),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                )
                val check = Path().apply {
                    moveTo(w * 0.33f, h * 0.52f)
                    lineTo(w * 0.45f, h * 0.64f)
                    lineTo(w * 0.68f, h * 0.38f)
                }
                drawPath(check, darkCut, style = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            StatusIconKind.ASSETS -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.16f),
                    size = Size(w * 0.76f, h * 0.68f),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                )
                drawCircle(darkCut, radius = w * 0.09f, center = Offset(w * 0.34f, h * 0.38f))
                val hills = Path().apply {
                    moveTo(w * 0.22f, h * 0.72f)
                    lineTo(w * 0.44f, h * 0.48f)
                    lineTo(w * 0.58f, h * 0.62f)
                    lineTo(w * 0.68f, h * 0.52f)
                    lineTo(w * 0.80f, h * 0.72f)
                    close()
                }
                drawPath(hills, darkCut)
            }
        }
    }
}
