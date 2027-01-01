package com.newrearui.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.newrearui.launcher.Panel
import com.newrearui.launcher.R
import com.newrearui.launcher.data.ArtConfig
import com.newrearui.launcher.data.ArtImport
import com.newrearui.launcher.data.BackdropKind
import com.newrearui.launcher.data.GlassReactivity
import com.newrearui.launcher.data.GlassStyle
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelFont
import com.newrearui.launcher.data.PanelTheme
import com.newrearui.launcher.data.PortalApps
import com.newrearui.launcher.data.RearTimeout
import com.newrearui.launcher.data.VideoConfig
import com.newrearui.launcher.rear.GuestWidth
import com.newrearui.launcher.rear.PanelType
import com.newrearui.launcher.rear.WidgetId
import com.newrearui.launcher.rear.WidgetLayout
import com.newrearui.launcher.rear.Parallax
import com.newrearui.launcher.rear.RearDensity
import com.newrearui.launcher.rear.RearGeometry
import com.newrearui.launcher.ui.video.ClipExport
import com.newrearui.launcher.ui.video.RearSize
import com.newrearui.launcher.ui.video.TrimBar
import com.newrearui.launcher.ui.video.TrimRange
import com.newrearui.launcher.ui.video.VideoCrop
import com.newrearui.launcher.ui.video.VideoCropView
import com.newrearui.launcher.ui.video.VideoFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.miuixShape
import kotlin.math.roundToInt

private fun Float.finiteIn(min: Float, max: Float, fallback: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

/** Active dialog descriptor driven cleanly from [MainActivity] / Compose state. */
sealed class ActiveDialog {
    data class ColorPicker(val initial: Int, val onPick: (Int) -> Unit) : ActiveDialog()
    data class PrivacyDisclosure(
        val access: Privacy.Access,
        val lead: String? = null,
        val next: String? = null,
        val onCancel: () -> Unit = {},
        val onConfirm: () -> Unit,
    ) : ActiveDialog()
    data class PrivacyNotice(val onDone: () -> Unit) : ActiveDialog()
    data object SetupChecklist : ActiveDialog()
    data object Advanced : ActiveDialog()
    data object ResetConfirm : ActiveDialog()
    data object GlassSettings : ActiveDialog()
    data class CropBackdrop(
        val path: String,
        val bitmap: Bitmap,
        val pending: Boolean,
        val initialPanX: Float,
        val initialPanY: Float,
        val initialZoom: Float,
        val initialOpacity: Float,
        val initialBehind: Int,
        val movingParallax: Boolean,
    ) : ActiveDialog()
    data object Credits : ActiveDialog()
    data object MediaHelp : ActiveDialog()
    data object ConfirmRemoveXiaomiApp : ActiveDialog()
    data object ConfirmNeverTimeout : ActiveDialog()
    data object ConfigTransfer : ActiveDialog()
    data class AppFilterPicker(
        val title: String,
        val initial: Set<String>,
        val onSave: (Set<String>) -> Unit,
    ) : ActiveDialog()
    data class StatusIssue(
        val title: String,
        val detail: String,
        val fixLabel: String,
        val isPermission: Boolean,
        val onFix: () -> Unit,
    ) : ActiveDialog()
    data class RearReport(val text: String) : ActiveDialog()
    data class ChoicePicker(
        val title: String,
        val options: List<String>,
        val selected: Int,
        val onSelect: (Int) -> Unit,
    ) : ActiveDialog()
    data object AppPicker : ActiveDialog()
    data class FontPicker(
        val forWidgets: Boolean = false,
        val targetWidget: WidgetId? = null,
        val forMiFitnessScreen: Boolean = false,
    ) : ActiveDialog()
    data class CropArtwork(
        val path: String,
        val bitmap: Bitmap,
        val pending: Boolean,
        val initialPanX: Float,
        val initialPanY: Float,
        val initialZoom: Float,
    ) : ActiveDialog()
    data class VideoEditor(
        val source: Uri,
        val durationMs: Long,
        val initial: VideoConfig,
        val initialBehind: Int,
    ) : ActiveDialog()
}

/** Hosts whichever MiuiX dialog is currently open. */
@Composable
fun MiuixDialogHost(activity: MainActivity) {
    val dialog = activity.activeDialog.value ?: return
    val dismiss = { activity.activeDialog.value = null }

    key(dialog) {
        when (dialog) {
            is ActiveDialog.ColorPicker -> MiuixColorPickerDialog(
                initial = dialog.initial,
                usedColours = activity.uiConfigState.value.usedColours(),
                onDismiss = dismiss,
                onPick = { picked ->
                    dismiss()
                    dialog.onPick(picked)
                },
            )
            is ActiveDialog.PrivacyNotice -> MiuixPrivacyNoticeDialog(
                onDismiss = {
                    activity.markPrivacyNoticeSeen()
                    dismiss()
                    dialog.onDone()
                },
            )
            is ActiveDialog.PrivacyDisclosure -> MiuixPrivacyDiscloseDialog(
                access = dialog.access,
                lead = dialog.lead,
                next = dialog.next,
                onCancel = {
                    dismiss()
                    dialog.onCancel()
                },
                onContinue = {
                    dismiss()
                    dialog.onConfirm()
                },
            )
            ActiveDialog.SetupChecklist -> MiuixSetupDialog(
                activity = activity,
                steps = activity.uiSetupSteps.value,
                onDismiss = dismiss,
            )
            ActiveDialog.Advanced -> MiuixAdvancedDialog(
                activity = activity,
                onDismiss = dismiss,
                onRequestResetConfirm = {
                    dismiss()
                    activity.activeDialog.value = ActiveDialog.ResetConfirm
                },
            )
            ActiveDialog.ResetConfirm -> MiuixResetConfirmDialog(
                onCancel = dismiss,
                onConfirmReset = {
                    dismiss()
                    activity.resetEverythingPub()
                },
            )
            ActiveDialog.GlassSettings -> MiuixGlassSettingsDialog(activity = activity, onDismiss = dismiss)
            is ActiveDialog.CropBackdrop -> MiuixCropBackdropDialog(
                activity = activity,
                spec = dialog,
                onDismiss = dismiss,
            )
            ActiveDialog.Credits -> MiuixCreditsDialog(
                onOpenUrl = { url ->
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                },
                onDismiss = dismiss,
            )
            ActiveDialog.MediaHelp -> MiuixMediaGuideDialog(onDismiss = dismiss)
            ActiveDialog.ConfirmRemoveXiaomiApp -> MiuixConfirmDialog(
                title = "Remove Xiaomi's rear-screen app?",
                message = "It is hidden for your user, not deleted — it stays on the system partition, " +
                    "and this row restores it with one tap. Without it out of the way HyperOS " +
                    "keeps putting its own screen back over the panel.",
                confirmText = "Remove",
                danger = true,
                onCancel = dismiss,
                onConfirm = {
                    dismiss()
                    activity.setXiaomiRearAppPub(installed = false)
                },
            )
            ActiveDialog.ConfirmNeverTimeout -> MiuixConfirmDialog(
                title = "Keep rear screen always on?",
                message = "Setting the timeout to Never keeps the rear OLED display lit indefinitely until you turn it off or cover it. " +
                    "This can cause heavy battery drainage and permanent screen damage (burn-in).",
                confirmText = "Enable Never",
                danger = true,
                onCancel = dismiss,
                onConfirm = {
                    dismiss()
                    activity.writeConfig { it.copy(rearTimeoutSeconds = RearTimeout.NEVER) }
                },
            )
            ActiveDialog.ConfigTransfer -> MiuixConfigTransferDialog(
                activity = activity,
                onDismiss = dismiss,
            )
            is ActiveDialog.AppFilterPicker -> MiuixAppFilterDialog(
                activity = activity,
                title = dialog.title,
                initial = dialog.initial,
                onDismiss = dismiss,
                onSave = { picked ->
                    dismiss()
                    dialog.onSave(picked)
                },
            )
            is ActiveDialog.StatusIssue -> MiuixDialogShell(
                title = dialog.title,
                onDismiss = dismiss,
                buttons = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MiuixButton(
                            text = "Close",
                            onClick = dismiss,
                            modifier = Modifier.weight(1f),
                        )
                        MiuixButton(
                            text = dialog.fixLabel,
                            primary = true,
                            onClick = {
                                dismiss()
                                dialog.onFix()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                },
            ) {
                Text(
                    text = dialog.detail,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            is ActiveDialog.RearReport -> MiuixDialogShell(
                title = "Rear-display report — copied",
                onDismiss = dismiss,
                buttons = {
                    MiuixButton(text = "OK", onClick = dismiss, modifier = Modifier.fillMaxWidth())
                },
            ) {
                Text(
                    text = dialog.text,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            is ActiveDialog.ChoicePicker -> MiuixDialogShell(
                title = dialog.title,
                onDismiss = dismiss,
                buttons = {
                    MiuixButton(text = "Cancel", onClick = dismiss, modifier = Modifier.fillMaxWidth())
                },
            ) {
                dialog.options.forEachIndexed { i, option ->
                    BasicComponent(
                        title = option,
                        summary = if (i == dialog.selected) "Selected" else null,
                        onClick = {
                            dismiss()
                            if (i != dialog.selected) dialog.onSelect(i)
                        },
                    )
                }
            }
            ActiveDialog.AppPicker -> MiuixAppPickerDialog(
                activity = activity,
                onDismiss = dismiss,
            )
            is ActiveDialog.FontPicker -> MiuixFontPickerDialog(
                activity = activity,
                forWidgets = dialog.forWidgets,
                targetWidget = dialog.targetWidget,
                forMiFitnessScreen = dialog.forMiFitnessScreen,
                onDismiss = dismiss,
            )
            is ActiveDialog.CropArtwork -> MiuixCropArtworkDialog(
                activity = activity,
                spec = dialog,
                onDismiss = dismiss,
            )
            is ActiveDialog.VideoEditor -> MiuixVideoEditorDialog(
                activity = activity,
                spec = dialog,
                onDismiss = dismiss,
            )
        }
    }
}

/** Shared MiuiX dialog container built with standard Compose Dialog + MiuiX [Card]. */
@Composable
fun MiuixDialogShell(
    title: String,
    cancelable: Boolean = true,
    scrollableContent: Boolean = true,
    onDismiss: () -> Unit,
    buttons: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = { if (cancelable) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = cancelable,
            dismissOnClickOutside = cancelable,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Card(
            cornerRadius = 24.dp,
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(12.dp))
                val contentMod = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 460.dp)
                    .let { if (scrollableContent) it.verticalScroll(rememberScrollState()) else it }
                Column(
                    modifier = contentMod,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content,
                )
                Spacer(Modifier.height(16.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = buttons,
                )
            }
        }
    }
}

@Composable
internal fun MiuixConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    danger: Boolean = false,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    MiuixDialogShell(
        title = title,
        onDismiss = onCancel,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(text = "Cancel", onClick = onCancel, modifier = Modifier.weight(1f))
                MiuixButton(
                    text = confirmText,
                    danger = danger,
                    primary = !danger,
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Text(
            text = message,
            fontSize = 14.sp,
            color = if (danger) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
internal fun MiuixColorPickerDialog(
    initial: Int,
    usedColours: List<Int>,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    val hsv = remember(initial) { FloatArray(3).also { AndroidColor.colorToHSV(initial, it) } }
    var hue by remember(initial) { mutableFloatStateOf(hsv[0]) }
    var sat by remember(initial) { mutableFloatStateOf(hsv[1]) }
    var value by remember(initial) { mutableFloatStateOf(hsv[2]) }
    var hexText by remember(initial) { mutableStateOf(formatHex(initial)) }
    var satValView by remember { mutableStateOf<ColorField.SatVal?>(null) }
    var hueView by remember { mutableStateOf<ColorField.Hue?>(null) }

    fun currentColor(): Int = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value)) or (0xFF shl 24)

    MiuixDialogShell(
        title = "Pick a color",
        onDismiss = onDismiss,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(text = "Cancel", onClick = onDismiss, modifier = Modifier.weight(1f))
                MiuixButton(
                    text = "Use it",
                    onClick = { onPick(parseHex(hexText) ?: currentColor()) },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color(currentColor()))
                    .border(1.dp, MiuixTheme.colorScheme.dividerLine, CircleShape),
            )
            TextField(
                value = hexText,
                onValueChange = { raw ->
                    val clipped = raw.take(7)
                    hexText = clipped
                    parseHex(clipped)?.let { parsed ->
                        val next = FloatArray(3).also { AndroidColor.colorToHSV(parsed, it) }
                        if (next[1] > 0f) hue = next[0]
                        sat = next[1]
                        value = next[2]
                        satValView?.let { it.hue = hue; it.place(sat, value) }
                        hueView?.hue = hue
                    }
                },
                label = "#RRGGBB",
                modifier = Modifier.weight(1f),
            )
        }

        AndroidView(
            factory = { ctx ->
                val sv = ColorField.SatVal(ctx)
                sv.hue = hue
                sv.place(sat, value)
                sv.onPick = { s, v ->
                    sat = s
                    value = v
                    hexText = formatHex(currentColor())
                }
                satValView = sv
                sv
            },
            update = { sv ->
                if (sv.hue != hue) sv.hue = hue
                sv.place(sat, value)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp),
        )

        AndroidView(
            factory = { ctx ->
                val hb = ColorField.Hue(ctx)
                hb.hue = hue
                hb.onPick = { h ->
                    hue = h
                    satValView?.hue = h
                    hexText = formatHex(currentColor())
                }
                hueView = hb
                hb
            },
            update = { hb ->
                if (hb.hue != hue) hb.hue = hue
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
        )

        val themeSwatches = listOf(
            // Rich wallpaper bases & accents
            0xFF000000.toInt(), 0xFF1D1F21.toInt(), 0xFF0D0A14.toInt(), 0xFF5B37B7.toInt(),
            0xFF060B14.toInt(), 0xFF1759A8.toInt(), 0xFF136F75.toInt(), 0xFF2D6E3E.toInt(),
            0xFF9C5B10.toInt(), 0xFFA64123.toInt(), 0xFF9B2B55.toInt(), 0xFF3482FF.toInt(),
            // Crisp text & clock tints
            0xFFFFFFFF.toInt(), 0xFFEADDFF.toInt(), 0xFFD1E4FF.toInt(), 0xFFBDF4F5.toInt(),
            0xFFC8F2C2.toInt(), 0xFFFFE7BA.toInt(), 0xFFFFE0D4.toInt(), 0xFFFFD9E5.toInt(),
        )
        Text(
            text = "Theme & wallpaper palette",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.78f),
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            themeSwatches.forEach { preset ->
                val selected = (preset or (0xFF shl 24)) == currentColor()
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(preset))
                        .border(
                            width = if (selected) 2.5.dp else 1.dp,
                            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.dividerLine,
                            shape = CircleShape,
                        )
                        .clickable {
                            val next = FloatArray(3).also { AndroidColor.colorToHSV(preset, it) }
                            hue = next[0]
                            sat = next[1]
                            value = next[2]
                            hexText = formatHex(currentColor())
                            satValView?.let { it.hue = hue; it.place(sat, value) }
                            hueView?.hue = hue
                        },
                )
            }
        }

        if (usedColours.isNotEmpty()) {
            Text(
                text = "On the panel",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.78f),
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                usedColours.forEach { preset ->
                    val selected = (preset or (0xFF shl 24)) == currentColor()
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(preset))
                            .border(
                                width = if (selected) 2.5.dp else 1.dp,
                                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.dividerLine,
                                shape = CircleShape,
                            )
                            .clickable {
                                val next = FloatArray(3).also { AndroidColor.colorToHSV(preset, it) }
                                hue = next[0]
                                sat = next[1]
                                value = next[2]
                                hexText = formatHex(currentColor())
                                satValView?.let { it.hue = hue; it.place(sat, value) }
                                hueView?.hue = hue
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun MiuixPrivacyNoticeDialog(
    onDismiss: () -> Unit,
) {
    MiuixDialogShell(
        title = "Your privacy",
        onDismiss = onDismiss,
        buttons = {
            MiuixButton(text = "OK", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        },
    ) {
        Text(
            text = Privacy.NOTICE,
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun MiuixPrivacyDiscloseDialog(
    access: Privacy.Access,
    lead: String?,
    next: String?,
    onCancel: () -> Unit,
    onContinue: () -> Unit,
) {
    MiuixDialogShell(
        title = access.title,
        onDismiss = onCancel,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(text = "Cancel", onClick = onCancel, modifier = Modifier.weight(1f))
                MiuixButton(text = "Continue", onClick = onContinue, modifier = Modifier.weight(1f))
            }
        },
    ) {
        Text(
            text = listOfNotNull(lead, access.text, next).joinToString("\n\n"),
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun MiuixSetupDialog(
    activity: MainActivity,
    steps: List<Setup.Step>,
    onDismiss: () -> Unit,
) {
    val allDone = Setup.allDone(steps)
    val blockedHardware = !allDone && steps.any { it.satisfied == false && it.open == null && it.kind == Setup.Kind.OPEN }
    MiuixDialogShell(
        title = "Get set up",
        cancelable = allDone || blockedHardware,
        onDismiss = onDismiss,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (blockedHardware) {
                    MiuixButton(
                        text = "Close",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                }
                MiuixButton(
                    text = "Done",
                    enabled = allDone,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        steps.forEach { step ->
            if (step.satisfied == null && step.open == null) {
                Text(
                    text = step.why,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            } else {
                val done = step.satisfied == true
                val mark = if (done) "✓  " else ""
                val actionable = step.open != null || step.kind != Setup.Kind.OPEN
                val enabled = if (step.kind == Setup.Kind.XIAOMI_APP) true else !done && actionable
                BasicComponent(
                    title = "$mark${step.title}",
                    summary = step.why,
                    enabled = enabled,
                    onClick = { activity.handleSetupStepClick(step) },
                )
            }
        }
    }
}

@Composable
private fun MiuixAdvancedDialog(
    activity: MainActivity,
    onDismiss: () -> Unit,
    onRequestResetConfirm: () -> Unit,
) {
    MiuixDialogShell(
        title = "Troubleshooting & reset",
        onDismiss = onDismiss,
        buttons = {
            MiuixButton(text = "Done", primary = true, onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        },
    ) {
        Text(
            text = "Diagnostics capture display IDs and rear-service state via Shizuku so issues can be debugged.",
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        BasicComponent(
            title = "Copy rear-display report",
            summary = "Gather rear-display status and copy it to the clipboard",
            onClick = { activity.copyRearReportPub() },
        )
        Spacer(Modifier.height(4.dp))
        MiuixButton(
            text = "Reset every setting to its default",
            danger = true,
            onClick = onRequestResetConfirm,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun MiuixResetConfirmDialog(
    onCancel: () -> Unit,
    onConfirmReset: () -> Unit,
) {
    var secondsLeft by remember { mutableIntStateOf(5) }
    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1_000L)
            secondsLeft -= 1
        }
    }
    MiuixDialogShell(
        title = "Reset every setting?",
        onDismiss = onCancel,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(text = "Cancel", onClick = onCancel, modifier = Modifier.weight(1f))
                MiuixButton(
                    text = if (secondsLeft > 0) "Reset ($secondsLeft)" else "Reset",
                    danger = true,
                    enabled = secondsLeft <= 0,
                    onClick = onConfirmReset,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Text(
            text = "Appearance, backgrounds, notifications, clock, media, portal and always-on " +
                "settings all go back to their defaults. This cannot be undone.",
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun MiuixGlassSettingsDialog(
    activity: MainActivity,
    onDismiss: () -> Unit,
) {
    val config = activity.uiConfigState.value
    var style by remember { mutableStateOf(config.glassStyle ?: GlassStyle.DEFAULT) }
    var pickingTint by remember { mutableStateOf(false) }
    var pickingOutline by remember { mutableStateOf(false) }
    val labRef = remember { mutableStateOf<GlassSettings.LabView?>(null) }

    DisposableEffect(Unit) {
        onDispose { labRef.value?.release() }
    }

    fun commit(next: GlassStyle) {
        style = next
        activity.writeConfig { it.copy(glassStyle = next) }
    }

    MiuixDialogShell(
        title = "Glass settings",
        onDismiss = onDismiss,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(
                    text = "Reset",
                    onClick = { commit(GlassStyle.DEFAULT) },
                    modifier = Modifier.weight(1f),
                )
                MiuixButton(
                    text = "Done",
                    primary = true,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        AndroidView(
            factory = { ctx ->
                GlassSettings.LabView(ctx, config).also {
                    it.style = style
                    labRef.value = it
                }
            },
            update = { it.style = style },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "Drag the glass disc across the strip to test how it refracts.",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        val modes = GlassReactivity.entries
        MiuixPillsRow(
            label = "Luminance reactivity",
            options = listOf("None", "Global", "Shard"),
            selectedIndex = style.reactivity.ordinal,
            onSelect = { i -> commit(style.copy(reactivity = modes[i])) },
        )
        MiuixSliderRow(
            label = "Blur",
            valueText = { "${it.roundToInt()} px" },
            value = style.blur.coerceIn(0f, 64f),
            range = 0f..64f,
            isModified = kotlin.math.abs(style.blur - GlassStyle.DEFAULT.blur) > 0.25f,
            onReset = { commit(style.copy(blur = GlassStyle.DEFAULT.blur)) },
            onPreviewChange = { b -> style = style.copy(blur = b.roundToInt().toFloat().coerceIn(0f, 64f)) },
            onChangeFinished = { b -> commit(style.copy(blur = b.roundToInt().toFloat().coerceIn(0f, 64f))) },
        )
        MiuixSliderRow(
            label = "Curve",
            valueText = { "${it.roundToInt()}%" },
            value = (style.refraction * 100f).coerceIn(0f, 400f),
            range = 0f..400f,
            isModified = kotlin.math.abs(style.refraction - GlassStyle.DEFAULT.refraction) > 0.02f,
            onReset = { commit(style.copy(refraction = GlassStyle.DEFAULT.refraction)) },
            onPreviewChange = { p -> style = style.copy(refraction = (p.roundToInt() / 100f).coerceIn(0f, 4f)) },
            onChangeFinished = { p -> commit(style.copy(refraction = (p.roundToInt() / 100f).coerceIn(0f, 4f))) },
        )
        MiuixSliderRow(
            label = "Transparency",
            valueText = { "${it.roundToInt()}%" },
            value = (style.intensity * 100f).coerceIn(0f, 100f),
            range = 0f..100f,
            isModified = kotlin.math.abs(style.intensity - GlassStyle.DEFAULT.intensity) > 0.005f,
            onReset = { commit(style.copy(intensity = GlassStyle.DEFAULT.intensity)) },
            onPreviewChange = { p -> style = style.copy(intensity = (p / 100f).coerceIn(0f, 1f)) },
            onChangeFinished = { p -> commit(style.copy(intensity = (p / 100f).coerceIn(0f, 1f))) },
        )
        MiuixColorRow(
            title = "Tint color",
            color = style.color,
            onClick = { pickingTint = true },
        )
        MiuixSliderRow(
            label = "Outline",
            valueText = { "${it.roundToInt()}%" },
            value = (style.outline * 100f).coerceIn(0f, 200f),
            range = 0f..200f,
            isModified = kotlin.math.abs(style.outline - GlassStyle.DEFAULT.outline) > 0.02f,
            onReset = { commit(style.copy(outline = GlassStyle.DEFAULT.outline)) },
            onPreviewChange = { p -> style = style.copy(outline = (p.roundToInt() / 100f).coerceIn(0f, 2f)) },
            onChangeFinished = { p -> commit(style.copy(outline = (p.roundToInt() / 100f).coerceIn(0f, 2f))) },
        )
        MiuixColorRow(
            title = "Outline color",
            color = style.outlineColor,
            onClick = { pickingOutline = true },
        )
    }

    if (pickingTint) {
        MiuixColorPickerDialog(
            initial = style.color,
            usedColours = activity.uiConfigState.value.usedColours(),
            onDismiss = { pickingTint = false },
            onPick = { c ->
                pickingTint = false
                commit(style.copy(color = c or (0xFF shl 24)))
            },
        )
    }

    if (pickingOutline) {
        MiuixColorPickerDialog(
            initial = style.outlineColor,
            usedColours = activity.uiConfigState.value.usedColours(),
            onDismiss = { pickingOutline = false },
            onPick = { c ->
                pickingOutline = false
                commit(style.copy(outlineColor = c or (0xFF shl 24)))
            },
        )
    }
}

@Composable
private fun MiuixCropBackdropDialog(
    activity: MainActivity,
    spec: ActiveDialog.CropBackdrop,
    onDismiss: () -> Unit,
) {
    var opacity by remember(spec) { mutableFloatStateOf(spec.initialOpacity.finiteIn(0f, 1f, 1f)) }
    var behind by remember(spec) { mutableIntStateOf(spec.initialBehind) }
    var pickingBehind by remember(spec) { mutableStateOf(false) }
    var committed by remember(spec) { mutableStateOf(false) }
    var submitting by remember(spec) { mutableStateOf(false) }
    val cropRef = remember(spec) { mutableStateOf<ArtCropView?>(null) }

    fun cancelAndClose() {
        if (spec.pending && !committed) {
            ArtImport.clear(activity, ArtImport.Slot.BACKGROUND_PENDING)
        }
        onDismiss()
    }

    DisposableEffect(spec) {
        onDispose {
            cropRef.value?.setImage(null, 0f, 0f, 1f)
            cropRef.value = null
            if (!spec.bitmap.isRecycled) spec.bitmap.recycle()
            if (spec.pending && !committed) {
                ArtImport.clear(activity, ArtImport.Slot.BACKGROUND_PENDING)
            }
        }
    }

    MiuixDialogShell(
        title = "Adjust background",
        onDismiss = ::cancelAndClose,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(text = "Cancel", onClick = ::cancelAndClose, modifier = Modifier.weight(1f))
                MiuixButton(
                    text = "Use it",
                    primary = true,
                    onClick = {
                        if (submitting) return@MiuixButton
                        val view = cropRef.value ?: return@MiuixButton
                        submitting = true
                        val finalPath = if (spec.pending) {
                            ArtImport.promote(activity, ArtImport.Slot.BACKGROUND_PENDING, ArtImport.Slot.BACKGROUND)
                                ?: run {
                                    Toast.makeText(activity, "Could not keep that image", Toast.LENGTH_SHORT).show()
                                    onDismiss()
                                    return@MiuixButton
                                }
                        } else {
                            spec.path
                        }
                        committed = true
                        activity.writeConfig { cur ->
                            val next = cur.copy(
                                backdrop = ArtConfig(
                                    imagePath = finalPath,
                                    panX = view.panX,
                                    panY = view.panY,
                                    zoom = view.zoom,
                                    opacity = opacity,
                                ),
                                backdropKind = BackdropKind.IMAGE,
                            )
                            val withOpacity = if (opacity < 1f) next.copy(background = behind) else next
                            // The fixed background file was replaced in place, so the config alone
                            // looks unchanged: drop the auto glass colour to seed it from the new art.
                            if (spec.pending && withOpacity.glassWallpaperAuto) {
                                withOpacity.copy(glassWallpaperOpaqueColor = null)
                            } else {
                                withOpacity
                            }
                        }
                        Toast.makeText(activity, "Background set", Toast.LENGTH_SHORT).show()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Text(
            text = "Drag to move, pinch to zoom.",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        AndroidView(
            factory = { ctx ->
                ArtCropView(ctx).apply {
                    regionAspect = ArtCropView.PANEL_ASPECT
                    displayAspect = RearSize.pixels(activity).let { (w, h) -> w.toFloat() / h }
                    regionCorner = RearSize.cornerShare(activity)
                    margin = if (spec.movingParallax) Parallax.MARGIN else 0f
                    setImage(spec.bitmap, spec.initialPanX, spec.initialPanY, spec.initialZoom)
                    ground = behind
                    imageAlpha = opacity
                    cropRef.value = this
                }
            },
            update = { view ->
                view.ground = behind
                view.imageAlpha = opacity
            },
            modifier = Modifier
                .fillMaxWidth()
                .clip(miuixShape(16.dp)),
        )
        MiuixSliderRow(
            label = "Opacity",
            valueText = { "${it.roundToInt()}%" },
            value = opacity * 100f,
            range = 0f..100f,
            onPreviewChange = { p ->
                opacity = (p / 100f).coerceIn(0f, 1f)
            },
            onChange = { p ->
                opacity = (p / 100f).coerceIn(0f, 1f)
            },
        )
        if (opacity < 0.995f) {
            MiuixColorRow(
                title = "Color behind",
                color = behind,
                onClick = { pickingBehind = true },
            )
        }
    }

    if (pickingBehind) {
        MiuixColorPickerDialog(
            initial = behind,
            usedColours = activity.uiConfigState.value.usedColours(),
            onDismiss = { pickingBehind = false },
            onPick = { picked ->
                pickingBehind = false
                behind = picked
            },
        )
    }
}

@Composable
private fun MiuixCreditsDialog(
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    MiuixDialogShell(
        title = "Credits",
        onDismiss = onDismiss,
        buttons = {
            MiuixButton(text = "Close", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        },
    ) {
        Credits.PEOPLE.forEach { person ->
            BasicComponent(
                title = person.name,
                summary = person.why,
                onClick = { onOpenUrl(person.url) },
            )
        }
    }
}

@Composable
private fun MiuixMediaGuideDialog(onDismiss: () -> Unit) {
    MiuixDialogShell(
        title = "How to use the media page",
        onDismiss = onDismiss,
        buttons = {
            MiuixButton(text = "Done", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        },
    ) {
        Image(
            painter = painterResource(R.drawable.media_guide),
            contentDescription = "Media gestures guide",
            contentScale = ContentScale.FillWidth,
            modifier = Modifier
                .fillMaxWidth()
                .clip(miuixShape(18.dp)),
        )
        MediaGuide.GESTURES.forEach { line ->
            Text(
                text = "·  $line",
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

private fun parseHex(raw: String?): Int? {
    val text = raw?.trim()?.removePrefix("#") ?: return null
    if (text.length != 6) return null
    return try {
        AndroidColor.parseColor("#$text") or (0xFF shl 24)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun formatHex(colour: Int): String = String.format("#%06X", colour and 0xFFFFFF)

internal sealed interface SettingsBackupResult {
    data class Ok(val config: PanelConfig) : SettingsBackupResult
    data class Error(val message: String) : SettingsBackupResult
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
internal fun parseSettingsBackupJson(
    raw: String,
    validFile: (String?) -> Boolean = { path ->
        !path.isNullOrBlank() && java.io.File(path).let { it.isFile && it.canRead() }
    },
): SettingsBackupResult {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return SettingsBackupResult.Error("Paste or choose a settings backup first")
    val obj = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
        ?: return SettingsBackupResult.Error("That is not a valid settings JSON backup")
    val descriptor = PanelConfig.serializer().descriptor
    val knownKeys = (0 until descriptor.elementsCount).mapTo(HashSet()) { descriptor.getElementName(it) }
    if (obj.isEmpty() || obj.keys.none { it in knownKeys }) {
        return SettingsBackupResult.Error("That JSON has no TergoUI settings in it")
    }
    val rawImported = runCatching { PanelConfig.decode(trimmed) }.getOrNull()
        ?: return SettingsBackupResult.Error("Could not read that settings backup")
    fun safeFont(font: com.newrearui.launcher.data.PanelFont?): com.newrearui.launcher.data.PanelFont? =
        font?.takeIf { f -> f.files.all { validFile(it.path) } }
    fun safeFrame(frame: com.newrearui.launcher.data.WidgetFrame): com.newrearui.launcher.data.WidgetFrame =
        frame.copy(font = safeFont(frame.font))
    val safeBackdrop = rawImported.backdrop.let { b ->
        if (b.imagePath != null && !validFile(b.imagePath)) b.copy(imagePath = null) else b
    }
    val safeArt = rawImported.art.let { a ->
        if (a.imagePath != null && !validFile(a.imagePath)) ArtConfig() else a
    }
    val safeVideo = rawImported.video.let { v ->
        val clip = v.clipPath?.takeIf(validFile)
        val rev = if (clip != null) v.reversePath?.takeIf(validFile) else null
        v.copy(clipPath = clip, reversePath = rev)
    }
    val safeWidgets = rawImported.widgets.let { w ->
        w.copy(
            font = safeFont(w.font),
            charging = w.charging.copy(frame = safeFrame(w.charging.frame)),
            weather = w.weather.copy(frame = safeFrame(w.weather.frame)),
            clockTimer = w.clockTimer.copy(frame = safeFrame(w.clockTimer.frame)),
            system = w.system.copy(frame = safeFrame(w.system.frame)),
            timer = w.timer.copy(frame = safeFrame(w.timer.frame)),
            note = w.note.copy(frame = safeFrame(w.note.frame)),
            fitness = w.fitness.copy(frame = safeFrame(w.fitness.frame)),
        )
    }
    val safeKind = when (rawImported.backdropKind) {
        BackdropKind.IMAGE -> if (safeBackdrop.imagePath != null) BackdropKind.IMAGE else BackdropKind.SHADER
        BackdropKind.VIDEO -> if (safeVideo.clipPath != null) BackdropKind.VIDEO else BackdropKind.SHADER
        else -> rawImported.backdropKind
    }
    val imported = rawImported.copy(
        backdrop = safeBackdrop,
        art = safeArt,
        video = safeVideo,
        font = safeFont(rawImported.font),
        fitnessMainScreenFont = safeFont(rawImported.fitnessMainScreenFont),
        widgets = safeWidgets,
        backdropKind = safeKind,
    ).sanitized()
    return SettingsBackupResult.Ok(imported)
}

private fun applySettingsJson(activity: MainActivity, raw: String): String? =
    when (val res = parseSettingsBackupJson(raw)) {
        is SettingsBackupResult.Ok -> {
            activity.writeConfig { res.config }
            null
        }
        is SettingsBackupResult.Error -> res.message
    }

@Composable
private fun MiuixConfigTransferDialog(
    activity: MainActivity,
    onDismiss: () -> Unit,
) {
    var jsonInput by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                val raw = PanelConfig.encode(activity.uiConfigState.value)
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        activity.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                            out.write(raw.toByteArray(Charsets.UTF_8))
                        } ?: error("no output stream")
                    }.isSuccess
                }
                Toast.makeText(
                    activity,
                    if (saved) "Settings backup saved" else "Could not save the backup",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        activity.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    }.getOrNull()
                }
                if (text.isNullOrBlank()) {
                    Toast.makeText(activity, "Could not read that file", Toast.LENGTH_SHORT).show()
                } else {
                    jsonInput = text
                    Toast.makeText(activity, "Backup loaded — tap Restore", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    MiuixDialogShell(
        title = "Backup & restore settings",
        onDismiss = onDismiss,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(text = "Close", onClick = onDismiss, modifier = Modifier.weight(1f))
                MiuixButton(
                    text = "Restore",
                    primary = true,
                    onClick = {
                        val error = applySettingsJson(activity, jsonInput)
                        if (error != null) {
                            Toast.makeText(activity, error, Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(activity, "Settings restored", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Text(
            text = "Back up your current setup as JSON, or restore from a backup you saved earlier. " +
                "Photos, videos and fonts are not embedded in the backup and stay on this phone.",
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Text(
            text = "Backup",
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MiuixButton(
                text = "Copy JSON",
                onClick = {
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val raw = PanelConfig.encode(activity.uiConfigState.value)
                    cm.setPrimaryClip(ClipData.newPlainText("TergoUI settings", raw))
                    Toast.makeText(activity, "Copied settings JSON to clipboard", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.weight(1f),
            )
            MiuixButton(
                text = "Save to file",
                onClick = {
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
                        .format(java.util.Date())
                    saveLauncher.launch("tergo-settings-$stamp.json")
                },
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = "Restore",
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        MiuixButton(
            text = "Choose backup file",
            onClick = { openLauncher.launch(arrayOf("*/*")) },
            modifier = Modifier.fillMaxWidth(),
        )
        TextField(
            value = jsonInput,
            onValueChange = { jsonInput = it },
            label = "Or paste backup JSON here",
            singleLine = false,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp, max = 180.dp),
        )
    }
}

@Composable
private fun MiuixAppFilterDialog(
    activity: MainActivity,
    title: String,
    initial: Set<String>,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit,
) {
    var selected by remember(initial) { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<Pair<String, String>>?>(null) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = activity.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { info ->
                    val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                    val label = info.loadLabel(pm).toString().ifBlank { pkg }
                    pkg to label
                }
                .distinctBy { it.first }
                .sortedBy { it.second.lowercase() }
        }
    }

    val filtered = remember(apps, query) {
        val list = apps.orEmpty()
        val q = query.trim().lowercase()
        if (q.isEmpty()) list else list.filter { it.second.lowercase().contains(q) || it.first.lowercase().contains(q) }
    }

    MiuixDialogShell(
        title = title,
        scrollableContent = false,
        onDismiss = onDismiss,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(
                    text = "Clear (${selected.size})",
                    onClick = { selected = emptySet() },
                    modifier = Modifier.weight(1f),
                )
                MiuixButton(
                    text = "Done",
                    onClick = { onSave(selected) },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        TextField(
            value = query,
            onValueChange = { query = it },
            label = "Search apps",
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (apps == null) {
            Text(
                text = "Loading apps…",
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else if (filtered.isEmpty()) {
            Text(
                text = "No matching apps",
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) {
                items(filtered, key = { it.first }) { (pkg, label) ->
                    val isChecked = pkg in selected
                    MiuixSwitchRow(
                        title = label,
                        summary = pkg,
                        checked = isChecked,
                        onCheckedChange = { on ->
                            selected = if (on) selected + pkg else selected - pkg
                        },
                    )
                }
            }
        }
    }
}

private fun drawableToImageBitmap(drawable: Drawable, sizePx: Int): ImageBitmap {
    val bmp = Bitmap.createBitmap(sizePx.coerceAtLeast(1), sizePx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    try {
        val c = AndroidCanvas(bmp)
        drawable.setBounds(0, 0, c.width, c.height)
        drawable.draw(c)
        return bmp.asImageBitmap()
    } catch (t: Throwable) {
        bmp.recycle()
        throw t
    }
}

@Composable
private fun MiuixAppPickerDialog(
    activity: MainActivity,
    onDismiss: () -> Unit,
) {
    val config = activity.uiConfigState.value
    val pinned = config.portalApps
    val onlySelected = config.portalOnlySelected
    val dark = isSystemInDarkTheme()
    val bubbleBg = lerp(MiuixTheme.colorScheme.surfaceContainer, MiuixTheme.colorScheme.secondary, 0.50f)
    val selectedBubbleBg = lerp(bubbleBg, MiuixTheme.colorScheme.primary, 0.14f)
    val bubbleShape = remember { RoundedCornerShape(16.dp) }

    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppPicker.App>?>(null) }
    var editingApp by remember { mutableStateOf<AppPicker.App?>(null) }
    val iconCache = remember { mutableStateMapOf<String, ImageBitmap?>() }
    val ownedIcons = remember { mutableListOf<ImageBitmap>() }
    val iconPx = with(LocalDensity.current) { 38.dp.roundToPx() }

    DisposableEffect(Unit) {
        onDispose {
            ownedIcons.forEach { it.asAndroidBitmap().takeIf { bmp -> !bmp.isRecycled }?.recycle() }
            ownedIcons.clear()
        }
    }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { AppPicker.launchable(activity) }
    }

    val arranged = remember(apps, pinned, query) {
        val list = apps ?: return@remember emptyList()
        AppPicker.arranged(list, pinned, query)
    }

    val editingNow = editingApp
    if (editingNow != null) {
        MiuixPortalAppSettingsDialog(
            activity = activity,
            pkg = editingNow.pkg,
            label = editingNow.label,
            icon = iconCache[editingNow.pkg],
            onDismiss = { editingApp = null },
        )
        return
    }

    val limitNote = when {
        pinned.size >= PortalApps.MAX -> "${pinned.size} of ${PortalApps.MAX} max selected — remove one to add another"
        onlySelected && pinned.isEmpty() -> "0 selected — toggle apps below to show them in the rear drawer"
        onlySelected -> "${pinned.size} selected · Only selected apps appear on back"
        pinned.isEmpty() -> "Showing all apps alphabetically · Toggle apps to pin to top"
        else -> "${pinned.size} pinned first · All other apps follow"
    }

    MiuixDialogShell(
        title = if (onlySelected) "Selected apps" else "Rear apps",
        scrollableContent = false,
        onDismiss = onDismiss,
        buttons = {
            MiuixButton(
                text = "Done",
                primary = true,
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        MiuixPillsRow(
            label = "Rear drawer shows",
            subtitle = limitNote,
            options = listOf("All apps", "Selected only"),
            selectedIndex = if (onlySelected) 1 else 0,
            onSelect = { i -> activity.writeConfig { it.copy(portalOnlySelected = i == 1) } },
        )
        TextField(
            value = query,
            onValueChange = { query = it },
            label = "Search apps",
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        when {
            apps == null -> {
                Text(
                    text = "Loading installed apps…",
                    fontSize = 13.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(vertical = 18.dp),
                )
            }
            arranged.isEmpty() -> {
                Text(
                    text = if (query.isBlank()) "No launchable apps found." else "No app matches “${query.trim()}”.",
                    fontSize = 13.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(vertical = 18.dp),
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(arranged, key = { it.pkg }) { app ->
                        val pinIdx = pinned.indexOf(app.pkg)
                        val isPinned = pinIdx >= 0
                        val hasCustomDpi = config.portalDpi.containsKey(app.pkg)
                        val hasCustomWidth = config.portalWidth.containsKey(app.pkg) || app.pkg in config.portalConfined

                        LaunchedEffect(app.pkg) {
                            if (!iconCache.containsKey(app.pkg)) {
                                var made: ImageBitmap? = null
                                val loaded = try {
                                    withContext(Dispatchers.IO) {
                                        runCatching {
                                            val dr = activity.packageManager.getApplicationIcon(app.pkg)
                                            drawableToImageBitmap(dr, iconPx)
                                        }.getOrNull().also { made = it }
                                    }
                                } catch (e: CancellationException) {
                                    made?.asAndroidBitmap()?.takeIf { !it.isRecycled }?.recycle()
                                    throw e
                                }
                                if (loaded != null) ownedIcons += loaded
                                iconCache[app.pkg] = loaded
                            }
                        }

                        val rowBg by animateColorAsState(
                            targetValue = if (isPinned) selectedBubbleBg else bubbleBg,
                            animationSpec = tween(durationMillis = 180),
                            label = "appPickerRowBg",
                        )
                        val borderCol by animateColorAsState(
                            targetValue = when {
                                isPinned -> MiuixTheme.colorScheme.primary.copy(alpha = 0.42f)
                                dark -> Color.White.copy(alpha = 0.08f)
                                else -> Color.Black.copy(alpha = 0.06f)
                            },
                            animationSpec = tween(durationMillis = 180),
                            label = "appPickerRowBorder",
                        )

                        Row(
                            modifier = Modifier
                                .animateItem()
                                .fillMaxWidth()
                                .clip(bubbleShape)
                                .background(rowBg)
                                .border(1.dp, borderCol, bubbleShape)
                                .clickable { editingApp = app }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            val bmp = iconCache[app.pkg]
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (dark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.05f),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp,
                                        contentDescription = app.label,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = app.label,
                                    fontSize = 14.5.sp,
                                    fontWeight = if (isPinned) FontWeight.SemiBold else FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val detail = buildString {
                                    if (isPinned) append("#${pinIdx + 1}")
                                    else append(if (onlySelected) "Hidden" else "In full list")
                                    if (hasCustomDpi) append(" · ${config.portalDpi[app.pkg]} dpi")
                                    if (hasCustomWidth) append(" · Custom width")
                                }
                                Text(
                                    text = detail,
                                    fontSize = 11.5.sp,
                                    color = if (isPinned) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (isPinned && query.isBlank() && pinIdx > 0) {
                                MiuixRoundActionButton(
                                    dark = dark,
                                    onClick = {
                                        activity.writeConfig { c ->
                                            c.copy(portalApps = PortalApps.movedUp(c.portalApps, app.pkg))
                                        }
                                    },
                                ) { fg ->
                                    val w = size.width
                                    val h = size.height
                                    val stroke = 2.dp.toPx()
                                    drawLine(fg, Offset(w * 0.22f, h * 0.66f), Offset(w * 0.50f, h * 0.30f), stroke, StrokeCap.Round)
                                    drawLine(fg, Offset(w * 0.78f, h * 0.66f), Offset(w * 0.50f, h * 0.30f), stroke, StrokeCap.Round)
                                }
                            }

                            MiuixRoundActionButton(
                                dark = dark,
                                onClick = { editingApp = app },
                            ) { fg ->
                                val w = size.width
                                val h = size.height
                                val stroke = 1.65.dp.toPx()
                                drawLine(fg, Offset(w * 0.14f, h * 0.32f), Offset(w * 0.86f, h * 0.32f), stroke, StrokeCap.Round)
                                drawLine(fg, Offset(w * 0.14f, h * 0.68f), Offset(w * 0.86f, h * 0.68f), stroke, StrokeCap.Round)
                                drawCircle(fg, radius = 2.2.dp.toPx(), center = Offset(w * 0.36f, h * 0.32f))
                                drawCircle(fg, radius = 2.2.dp.toPx(), center = Offset(w * 0.66f, h * 0.68f))
                            }

                            Switch(
                                checked = isPinned,
                                onCheckedChange = { turnOn ->
                                    var refused = false
                                    activity.writeConfig { cur ->
                                        val next = PortalApps.pinned(cur.portalApps, app.pkg, turnOn)
                                        if (turnOn && app.pkg !in next) {
                                            refused = true
                                            cur
                                        } else if (turnOn) {
                                            cur.copy(portalApps = next)
                                        } else {
                                            cur.copy(
                                                portalApps = next,
                                                portalDpi = cur.portalDpi - app.pkg,
                                                portalRotation = cur.portalRotation - app.pkg,
                                                portalWidth = cur.portalWidth - app.pkg,
                                                portalConfined = cur.portalConfined - app.pkg,
                                            )
                                        }
                                    }
                                    if (refused) activity.toastPub("Up to ${PortalApps.MAX} apps can be selected")
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiuixRoundActionButton(
    dark: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.drawscope.DrawScope.(Color) -> Unit,
) {
    val bg = if (dark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.06f)
    val fg = MiuixTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.9f else 0.35f)
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(16.dp)) {
            icon(fg)
        }
    }
}

@Composable
private fun MiuixPortalAppSettingsDialog(
    activity: MainActivity,
    pkg: String,
    label: String,
    icon: ImageBitmap?,
    onDismiss: () -> Unit,
) {
    val config = activity.uiConfigState.value
    val cleanLabel = label.trim()
    val defaultDpi = remember(pkg) { RearDensity.appDefault(pkg) }
    val curDpi = config.portalDpi[pkg]
    val rear = remember { RearGeometry.of(activity) }
    val widthMin = remember(rear) { GuestWidth.min(rear) }
    val widthFull = remember(rear) { GuestWidth.full(rear) }
    val curWidth = GuestWidth.clamp(rear, config.portalWidth[pkg])
    val confined = pkg in config.portalConfined
    val isPinned = pkg in config.portalApps

    var sliderDpi by remember(pkg, curDpi, defaultDpi) {
        mutableFloatStateOf((curDpi ?: defaultDpi ?: 450).toFloat())
    }
    var sliderWidth by remember(pkg, curWidth, widthFull) {
        mutableFloatStateOf((curWidth ?: widthFull).toFloat())
    }

    MiuixDialogShell(
        title = cleanLabel,
        onDismiss = onDismiss,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isPinned) {
                    MiuixButton(
                        text = if (config.portalOnlySelected) "Remove" else "Unpin",
                        danger = true,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            activity.writeConfig { cur ->
                                cur.copy(
                                    portalApps = PortalApps.pinned(cur.portalApps, pkg, on = false),
                                    portalDpi = cur.portalDpi - pkg,
                                    portalRotation = cur.portalRotation - pkg,
                                    portalWidth = cur.portalWidth - pkg,
                                    portalConfined = cur.portalConfined - pkg,
                                )
                            }
                            onDismiss()
                        },
                    )
                }
                MiuixButton(
                    text = "Done",
                    primary = true,
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss,
                )
            }
        },
    ) {
        if (icon != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(bottom = 4.dp),
            ) {
                Image(
                    bitmap = icon,
                    contentDescription = cleanLabel,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
                Text(
                    text = if (defaultDpi != null) {
                        "Built-in rear density is $defaultDpi dpi. Customize DPI and width independently."
                    } else {
                        "Adjust rear density and window size while $cleanLabel runs on the back."
                    },
                    fontSize = 12.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        MiuixSliderRow(
            label = "Rear DPI",
            valueText = { v ->
                val snapped = RearDensity.clamp(v.roundToInt())
                when {
                    curDpi != null -> "$snapped dpi"
                    defaultDpi != null -> "Built-in · $snapped dpi"
                    else -> "Default"
                }
            },
            value = sliderDpi,
            range = RearDensity.MIN.toFloat()..RearDensity.MAX.toFloat(),
            isModified = curDpi != null,
            onReset = {
                sliderDpi = (defaultDpi ?: 450).toFloat()
                activity.writeConfig { c -> c.copy(portalDpi = c.portalDpi - pkg) }
            },
            onPreviewChange = { v -> sliderDpi = v },
            onChangeFinished = { v ->
                val chosen = RearDensity.clamp(v.roundToInt())
                sliderDpi = chosen.toFloat()
                activity.writeConfig { c -> c.copy(portalDpi = c.portalDpi + (pkg to chosen)) }
            },
        )

        MiuixPillsRow(
            label = "App rotation",
            options = listOf("0°", "90°", "180°", "270°"),
            selectedIndex = config.portalRotation[pkg] ?: 0,
            onSelect = { rotation ->
                activity.writeConfig { c ->
                    c.copy(portalRotation = if (rotation == 0) c.portalRotation - pkg else c.portalRotation + (pkg to rotation))
                }
            },
        )

        if (widthFull > widthMin) {
            MiuixSliderRow(
                label = "Width right of cameras",
                valueText = { v -> GuestWidth.label(rear, v.roundToInt()) },
                value = sliderWidth.coerceIn(widthMin.toFloat(), widthFull.toFloat()),
                range = widthMin.toFloat()..widthFull.toFloat(),
                isModified = curWidth != null,
                onReset = {
                    sliderWidth = widthFull.toFloat()
                    activity.writeConfig { c -> c.copy(portalWidth = c.portalWidth - pkg) }
                },
                onPreviewChange = { v -> sliderWidth = v },
                onChangeFinished = { v ->
                    val chosen = GuestWidth.clamp(rear, v.roundToInt())
                    sliderWidth = (chosen ?: widthFull).toFloat()
                    activity.writeConfig { c ->
                        if (chosen == null) c.copy(portalWidth = c.portalWidth - pkg)
                        else c.copy(portalWidth = c.portalWidth + (pkg to chosen), portalConfined = c.portalConfined + pkg)
                    }
                },
            )
        }

        MiuixSwitchRow(
            title = "Keep right of cameras",
            summary = "Runs beside the camera cutout; soft keyboard opens on front screen",
            checked = confined,
            onCheckedChange = { on ->
                activity.writeConfig { c ->
                    c.copy(portalConfined = if (on) c.portalConfined + pkg else c.portalConfined - pkg)
                }
            },
        )
    }
}

private data class FontChoiceItem(
    val key: String,
    val name: String,
    val font: PanelFont?,
    val group: String,
    val typeface: Typeface?,
    val isImported: Boolean = false,
)

@Composable
private fun MiuixFontPickerDialog(
    activity: MainActivity,
    forWidgets: Boolean,
    targetWidget: WidgetId? = null,
    forMiFitnessScreen: Boolean = false,
    onDismiss: () -> Unit,
) {
    val config = activity.uiConfigState.value
    val theme = config.theme
    val current = when {
        forMiFitnessScreen -> config.fitnessMainScreenFont
        targetWidget != null -> WidgetLayout.frameFor(targetWidget, config.widgets).font
        forWidgets -> config.widgets.font
        else -> config.font
    }
    val res = activity.resources
    val dark = isSystemInDarkTheme()
    val bubbleBg = lerp(MiuixTheme.colorScheme.surfaceContainer, MiuixTheme.colorScheme.secondary, 0.50f)
    val selectedBubbleBg = lerp(bubbleBg, MiuixTheme.colorScheme.primary, 0.14f)
    val bubbleShape = remember { RoundedCornerShape(16.dp) }

    var confirmRemove by remember { mutableStateOf<PanelFont?>(null) }
    var systemFonts by remember { mutableStateOf<List<FontChoiceItem>?>(null) }

    var importedList by remember { mutableStateOf<List<PanelFont>>(emptyList()) }
    LaunchedEffect(activity.importedFontsRevision.value) {
        importedList = withContext(Dispatchers.IO) { PanelFonts.imported(activity) }
    }

    val staticItems = remember(theme, current, importedList, forWidgets, targetWidget, forMiFitnessScreen, config.font, config.widgets.font) {
        val out = mutableListOf<FontChoiceItem>()
        val inheritedFont = when {
            targetWidget != null -> config.widgets.font ?: config.font
            forWidgets || forMiFitnessScreen -> config.font
            else -> null
        }
        val ownTp = runCatching { PanelType.face(res, theme, inheritedFont).typeface(PanelType.MEDIA) }.getOrNull()
        val defaultName = when {
            forMiFitnessScreen -> "Match panel font (${config.font?.name ?: "Theme default"})"
            targetWidget == WidgetId.WEATHER -> "Default (Xiaomi / global widget font)"
            targetWidget != null -> "Match widget font (${(config.widgets.font ?: config.font)?.name ?: "Theme default"})"
            forWidgets -> "Match panel font (${config.font?.name ?: "Theme default"})"
            theme == PanelTheme.ORIGINAL -> PanelType.ANDROID_CLOCK_NAME
            else -> "Theme default"
        }
        out += FontChoiceItem("default", defaultName, null, "Built-in", ownTp)
        for (f in PanelFonts.bundled) {
            val tp = runCatching { PanelType.face(res, theme, f).typeface(PanelType.MEDIA) }.getOrNull()
            out += FontChoiceItem("bundled:${f.name}", f.name, f, "Built-in", tp)
        }
        for (f in importedList) {
            val tp = runCatching { PanelType.face(res, theme, f).typeface(PanelType.MEDIA) }.getOrNull()
            out += FontChoiceItem("imported:${f.name}", f.name, f, "Imported", tp, isImported = true)
        }
        out
    }

    LaunchedEffect(theme) {
        systemFonts = withContext(Dispatchers.IO) {
            PanelFonts.system()
                .filterNot { theme == PanelTheme.ORIGINAL && it.name.equals(PanelType.ANDROID_CLOCK_NAME, ignoreCase = true) }
                .map { f ->
                    val tp = runCatching { PanelType.face(res, theme, f).typeface(PanelType.MEDIA) }.getOrNull()
                    FontChoiceItem("sys:${f.name}", f.name, f, "On this phone", tp)
                }
        }
    }

    val removePending = confirmRemove
    if (removePending != null) {
        MiuixConfirmDialog(
            title = "Remove ${removePending.name}?",
            message = "Its font files will be deleted from the app.",
            confirmText = "Remove",
            danger = true,
            onCancel = { confirmRemove = null },
            onConfirm = {
                val target = removePending
                confirmRemove = null
                activity.removeFontPub(target)
            },
        )
        return
    }

    fun select(font: PanelFont?) {
        when {
            forMiFitnessScreen -> activity.setMiFitnessFontPub(font)
            forWidgets -> activity.setWidgetFontPub(font, targetWidget)
            else -> activity.setFontPub(font)
        }
        onDismiss()
    }

    val dialogTitle = when {
        forMiFitnessScreen -> "Mi Fitness screen font"
        targetWidget != null -> "${targetWidget.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }} font"
        forWidgets -> "Widget font"
        else -> "Font"
    }
    MiuixDialogShell(
        title = dialogTitle,
        scrollableContent = false,
        onDismiss = onDismiss,
        buttons = {
            MiuixButton(text = "Close", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(bubbleShape)
                .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.14f))
                .border(1.dp, MiuixTheme.colorScheme.primary.copy(alpha = 0.35f), bubbleShape)
                .clickable {
                    onDismiss()
                    activity.importFontPub(forWidgets, targetWidget, forMiFitnessScreen)
                }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "+ Import a font file",
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "TTF / OTF",
                fontSize = 11.5.sp,
                color = MiuixTheme.colorScheme.primary.copy(alpha = 0.8f),
            )
        }

        val allItems = staticItems + systemFonts.orEmpty()
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            items(allItems, key = { it.key }) { item ->
                val chosen = PanelFonts.sameChoice(item.font, current)
                val borderCol = when {
                    chosen -> MiuixTheme.colorScheme.primary.copy(alpha = 0.45f)
                    dark -> Color.White.copy(alpha = 0.08f)
                    else -> Color.Black.copy(alpha = 0.06f)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(bubbleShape)
                        .background(if (chosen) selectedBubbleBg else bubbleBg)
                        .border(1.dp, borderCol, bubbleShape)
                        .clickable { select(item.font) }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.name,
                            fontSize = 16.sp,
                            fontFamily = item.typeface?.let { FontFamily(it) } ?: FontFamily.Default,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = item.group,
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    if (item.isImported && item.font != null) {
                        Text(
                            text = "Remove",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFFFF6B6B),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { confirmRemove = item.font }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    if (chosen) {
                        Text(
                            text = "Active",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    }
                }
            }
            if (systemFonts == null) {
                item(key = "loading_fonts") {
                    Text(
                        text = "Loading phone fonts…",
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MiuixCropArtworkDialog(
    activity: MainActivity,
    spec: ActiveDialog.CropArtwork,
    onDismiss: () -> Unit,
) {
    var committed by remember(spec) { mutableStateOf(false) }
    var submitting by remember(spec) { mutableStateOf(false) }
    val cropRef = remember(spec) { mutableStateOf<ArtCropView?>(null) }

    fun cancelAndClose() {
        if (spec.pending && !committed) {
            ArtImport.clear(activity, ArtImport.Slot.ART_PENDING)
        }
        onDismiss()
    }

    DisposableEffect(spec) {
        onDispose {
            cropRef.value?.setImage(null, 0f, 0f, 1f)
            cropRef.value = null
            if (!spec.bitmap.isRecycled) spec.bitmap.recycle()
            if (spec.pending && !committed) {
                ArtImport.clear(activity, ArtImport.Slot.ART_PENDING)
            }
        }
    }

    MiuixDialogShell(
        title = "Adjust artwork",
        onDismiss = ::cancelAndClose,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(text = "Cancel", onClick = ::cancelAndClose, modifier = Modifier.weight(1f))
                MiuixButton(
                    text = "Use it",
                    primary = true,
                    onClick = {
                        if (submitting) return@MiuixButton
                        val view = cropRef.value ?: return@MiuixButton
                        submitting = true
                        val accepted = if (spec.pending) {
                            ArtImport.promote(activity, ArtImport.Slot.ART_PENDING, ArtImport.Slot.ART)
                                ?: run {
                                    activity.toastPub("Could not save that image")
                                    onDismiss()
                                    return@MiuixButton
                                }
                        } else {
                            spec.path
                        }
                        committed = true
                        activity.writeConfig {
                            it.copy(
                                art = ArtConfig(
                                    imagePath = accepted,
                                    panX = view.panX,
                                    panY = view.panY,
                                    zoom = view.zoom,
                                ),
                            )
                        }
                        activity.toastPub("Artwork set")
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Text(
            text = "Drag to move, pinch to zoom.",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        AndroidView(
            factory = { ctx ->
                ArtCropView(ctx).apply {
                    setImage(spec.bitmap, spec.initialPanX, spec.initialPanY, spec.initialZoom)
                    cropRef.value = this
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .clip(miuixShape(16.dp)),
        )
    }
}

@Composable
private fun MiuixVideoEditorDialog(
    activity: MainActivity,
    spec: ActiveDialog.VideoEditor,
    onDismiss: () -> Unit,
) {
    var opacity by remember(spec) { mutableFloatStateOf(spec.initial.opacity.finiteIn(0f, 1f, 1f)) }
    var behind by remember(spec) { mutableIntStateOf(spec.initialBehind) }
    var pickingBehind by remember(spec) { mutableStateOf(false) }
    var exporting by remember(spec) { mutableStateOf(false) }
    var progressPct by remember(spec) { mutableIntStateOf(0) }
    var errorMsg by remember(spec) { mutableStateOf<String?>(null) }
    var unplayable by remember(spec) { mutableStateOf(false) }

    val frameRef = remember(spec) { mutableStateOf<VideoCropView?>(null) }
    val trimRef = remember(spec) { mutableStateOf<TrimBar?>(null) }
    val initialRange = remember(spec) {
        TrimRange.initial(spec.initial.trimStartMs, spec.initial.trimEndMs, spec.durationMs)
    }
    val export = remember(spec) { ClipExport(activity) }

    DisposableEffect(spec) {
        onDispose {
            if (exporting) export.cancel()
            frameRef.value?.release()
            frameRef.value = null
            trimRef.value = null
        }
    }

    MiuixDialogShell(
        title = "Adjust video background",
        cancelable = !exporting,
        onDismiss = {
            if (exporting) {
                exporting = false
                export.cancel()
            }
            onDismiss()
        },
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(
                    text = "Cancel",
                    onClick = {
                        if (exporting) {
                            exporting = false
                            export.cancel()
                        }
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                )
                MiuixButton(
                    text = if (exporting) "Trimming $progressPct%" else "Use it",
                    primary = true,
                    enabled = !exporting && !unplayable,
                    onClick = {
                        if (exporting) return@MiuixButton
                        val frame = frameRef.value ?: return@MiuixButton
                        val trim = trimRef.value ?: return@MiuixButton
                        val size = frame.videoSize ?: run {
                            errorMsg = "Still reading video size — wait a moment or pick another clip"
                            return@MiuixButton
                        }
                        exporting = true
                        errorMsg = null
                        progressPct = 0
                        val submitted = spec.initial.copy(
                            originalUri = spec.source.toString(),
                            trimStartMs = trim.startMs,
                            trimEndMs = trim.endMs,
                            panX = frame.panX,
                            panY = frame.panY,
                            zoom = frame.zoom,
                            opacity = opacity,
                            margin = Parallax.MARGIN,
                        )
                        val submittedGround = behind
                        val crop = VideoCrop.forPan(frame.placement(), size.first, size.second, submitted.panX, submitted.panY, submitted.zoom)
                        export.start(
                            spec.source,
                            submitted.trimStartMs,
                            submitted.trimEndMs,
                            crop,
                            onProgress = { if (!activity.isFinishing && !activity.isDestroyed) progressPct = it },
                            onDone = { clip, reverse, cells ->
                                exporting = false
                                if (activity.isFinishing || activity.isDestroyed) {
                                    VideoFiles.discard(clip)
                                    reverse?.let(VideoFiles::discard)
                                    return@start
                                }
                                val previous = activity.uiConfigState.value.video.originalUri
                                VideoFiles.hold(activity, spec.source)
                                activity.writeConfig {
                                    it.copy(
                                        video = submitted.copy(
                                            clipPath = clip.path,
                                            reversePath = reverse?.path,
                                            luminance = cells,
                                        ),
                                        background = submittedGround,
                                        backdropKind = BackdropKind.VIDEO,
                                    )
                                }
                                if (previous != submitted.originalUri) VideoFiles.release(activity, previous)
                                VideoFiles.keepOnly(activity, clip.path, reverse?.path)
                                activity.toastPub("Background set")
                                onDismiss()
                            },
                            onError = { why ->
                                exporting = false
                                if (!activity.isFinishing && !activity.isDestroyed) errorMsg = why
                            },
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Text(
            text = "Drag to move, pinch to zoom, and trim the clip range below.",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        AndroidView(
            factory = { ctx ->
                VideoCropView(ctx).apply {
                    ground = behind
                    videoAlpha = opacity
                    setVideo(spec.source, spec.initial.panX, spec.initial.panY, spec.initial.zoom)
                    loopRange(initialRange.first, initialRange.second)
                    onFailed = {
                        unplayable = true
                        errorMsg = "This video can't be played on this phone"
                    }
                    frameRef.value = this
                }
            },
            update = { view ->
                view.ground = behind
                view.videoAlpha = opacity
            },
            modifier = Modifier
                .fillMaxWidth()
                .clip(miuixShape(16.dp)),
        )
        AndroidView(
            factory = { ctx ->
                TrimBar(ctx).apply {
                    setVideo(spec.source, spec.durationMs, spec.initial.trimStartMs, spec.initial.trimEndMs)
                    onScrub = { pos -> frameRef.value?.seek(pos) }
                    onRange = { s, e -> frameRef.value?.loopRange(s, e) }
                    frameRef.value?.loopRange(startMs, endMs)
                    trimRef.value = this
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        MiuixSliderRow(
            label = "Opacity",
            valueText = { "${it.roundToInt()}%" },
            value = opacity * 100f,
            range = 0f..100f,
            onPreviewChange = { p -> opacity = (p / 100f).coerceIn(0f, 1f) },
            onChange = { p -> opacity = (p / 100f).coerceIn(0f, 1f) },
        )
        if (opacity < 0.995f) {
            MiuixColorRow(
                title = "Color behind",
                color = behind,
                onClick = { pickingBehind = true },
            )
        }
        errorMsg?.let { msg ->
            Text(
                text = msg,
                fontSize = 12.5.sp,
                color = Color(0xFFFF6B6B),
            )
        }
    }

    if (pickingBehind) {
        MiuixColorPickerDialog(
            initial = behind,
            usedColours = activity.uiConfigState.value.usedColours(),
            onDismiss = { pickingBehind = false },
            onPick = { c ->
                pickingBehind = false
                behind = c
            },
        )
    }
}
