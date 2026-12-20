package dev.kb896.aiusage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.kb896.aiusage.Panel
import dev.kb896.aiusage.R
import dev.kb896.aiusage.data.ArtConfig
import dev.kb896.aiusage.data.ArtImport
import dev.kb896.aiusage.data.BackdropKind
import dev.kb896.aiusage.data.GlassReactivity
import dev.kb896.aiusage.data.GlassStyle
import dev.kb896.aiusage.data.PanelConfig
import dev.kb896.aiusage.data.RearTimeout
import dev.kb896.aiusage.rear.Parallax
import dev.kb896.aiusage.ui.video.RearSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.miuixShape
import kotlin.math.roundToInt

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
    data class RearReport(val text: String) : ActiveDialog()
    data class ChoicePicker(
        val title: String,
        val options: List<String>,
        val selected: Int,
        val onSelect: (Int) -> Unit,
    ) : ActiveDialog()
}

/** Hosts whichever MiuiX dialog is currently open. */
@Composable
fun MiuixDialogHost(activity: MainActivity) {
    val dialog = activity.activeDialog.value ?: return
    val dismiss = { activity.activeDialog.value = null }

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
    }
}

/** Shared MiuiX dialog container built with standard Compose Dialog + MiuiX [Card]. */
@Composable
fun MiuixDialogShell(
    title: String,
    cancelable: Boolean = true,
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
                .padding(horizontal = 16.dp, vertical = 24.dp),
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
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
private fun MiuixConfirmDialog(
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
                        hue = next[0]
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
    MiuixDialogShell(
        title = "Get set up",
        cancelable = allDone,
        onDismiss = onDismiss,
        buttons = {
            MiuixButton(
                text = "Done",
                enabled = allDone,
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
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
            value = style.blur.coerceIn(0f, 24f),
            range = 0f..24f,
            isModified = kotlin.math.abs(style.blur - GlassStyle.DEFAULT.blur) > 0.25f,
            onReset = { commit(style.copy(blur = GlassStyle.DEFAULT.blur)) },
            onPreviewChange = { b -> style = style.copy(blur = b.roundToInt().toFloat()) },
            onChangeFinished = { b -> commit(style.copy(blur = b.roundToInt().toFloat().coerceIn(0f, 24f))) },
        )
        MiuixSliderRow(
            label = "Curve",
            valueText = { "${it.roundToInt()}%" },
            value = (style.refraction * 100f).coerceIn(20f, 200f),
            range = 20f..200f,
            isModified = kotlin.math.abs(style.refraction - GlassStyle.DEFAULT.refraction) > 0.02f,
            onReset = { commit(style.copy(refraction = GlassStyle.DEFAULT.refraction)) },
            onPreviewChange = { p -> style = style.copy(refraction = (p.roundToInt() / 100f).coerceIn(0.2f, 2f)) },
            onChangeFinished = { p -> commit(style.copy(refraction = (p.roundToInt() / 100f).coerceIn(0.2f, 2f))) },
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
    var opacity by remember(spec) { mutableFloatStateOf(spec.initialOpacity.coerceIn(0f, 1f)) }
    var behind by remember(spec) { mutableIntStateOf(spec.initialBehind) }
    var pickingBehind by remember(spec) { mutableStateOf(false) }
    var committed by remember(spec) { mutableStateOf(false) }
    val cropRef = remember(spec) { mutableStateOf<ArtCropView?>(null) }

    fun cancelAndClose() {
        if (spec.pending && !committed) {
            ArtImport.clear(activity, ArtImport.Slot.BACKGROUND_PENDING)
        }
        onDismiss()
    }

    DisposableEffect(spec) {
        onDispose {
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
                        val view = cropRef.value ?: return@MiuixButton
                        committed = true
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
                            if (opacity < 1f) next.copy(background = behind) else next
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

@Composable
private fun MiuixConfigTransferDialog(
    activity: MainActivity,
    onDismiss: () -> Unit,
) {
    var jsonInput by remember { mutableStateOf("") }
    MiuixDialogShell(
        title = "Export / Import settings",
        onDismiss = onDismiss,
        buttons = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(text = "Cancel", onClick = onDismiss, modifier = Modifier.weight(1f))
                MiuixButton(
                    text = "Import",
                    onClick = {
                        val trimmed = jsonInput.trim()
                        val valid = runCatching { Json.parseToJsonElement(trimmed) is JsonObject }.getOrDefault(false)
                        if (!valid) {
                            Toast.makeText(activity, "Paste a valid JSON settings export first", Toast.LENGTH_SHORT).show()
                        } else {
                            val imported = PanelConfig.decode(trimmed)
                            activity.writeConfig { imported }
                            Toast.makeText(activity, "Settings imported", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Text(
            text = "Copy your current setup to share or back up, or paste an exported JSON below.",
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        MiuixButton(
            text = "Copy current settings JSON",
            onClick = {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val raw = PanelConfig.encode(activity.uiConfigState.value)
                cm.setPrimaryClip(ClipData.newPlainText("New Rear UI settings", raw))
                Toast.makeText(activity, "Copied settings JSON to clipboard", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth(),
        )
        TextField(
            value = jsonInput,
            onValueChange = { jsonInput = it },
            label = "Paste exported JSON",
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
            filtered.forEach { (pkg, label) ->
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
