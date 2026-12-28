package com.newrearui.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.newrearui.launcher.data.ClockProfiles
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.addClockProfile
import com.newrearui.launcher.data.editClockProfile
import com.newrearui.launcher.data.removeClockProfile
import com.newrearui.launcher.data.selectClockProfile
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun MiuixClockProfiles(activity: MainActivity, config: PanelConfig) {
    val profiles = config.clockProfiles
    val colors = MiuixTheme.colorScheme
    val row = rememberLazyListState(initialFirstVisibleItemIndex = profiles.active)
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(profiles.active, profiles.entries.size) {
        row.animateScrollToItem(profiles.active)
    }
    MiuixSectionCard(title = "Clock profiles") {
        LazyRow(
            state = row,
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(profiles.entries) { index, entry ->
                val active = profiles.active == index
                val face = entry.layout?.clockFace ?: config.clockFace
                val style = CLOCK_STYLE_OPTIONS.firstOrNull { it.first == face }?.second ?: "Digital"
                val shape = RoundedCornerShape(16.dp)
                val ink = if (active) colors.primary else colors.onSurfaceVariantSummary
                Column(
                    modifier = Modifier
                        .then(if (profiles.entries.size == 1) Modifier.fillParentMaxWidth() else Modifier.width(206.dp))
                        .clip(shape)
                        .background(if (active) colors.primary.copy(alpha = 0.10f) else colors.surfaceContainer)
                        .border(1.dp, ink.copy(alpha = if (active) 0.6f else 0.10f), shape)
                        .selectable(selected = active, role = Role.RadioButton) {
                            if (!active) activity.writeConfig { it.selectClockProfile(index) }
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = if (active) "Active · $style" else style, color = ink, fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.description.ifEmpty { if (active) "Changes save automatically" else "Tap to switch" },
                        fontSize = 13.sp, color = colors.onSurfaceVariantSummary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MiuixButton("Edit profile", { editing = profiles.active }, modifier = Modifier.weight(1f))
            MiuixButton(
                "New profile", { editing = -1 }, modifier = Modifier.weight(1f),
                primary = true, enabled = profiles.entries.size < ClockProfiles.LIMIT,
            )
        }
    }
    editing?.let { index ->
        if (index == -1 || index in profiles.entries.indices) {
            ClockProfileDialog(activity, profiles, index) { editing = null }
        }
    }
}

@Composable
private fun ClockProfileDialog(activity: MainActivity, profiles: ClockProfiles, index: Int, dismiss: () -> Unit) {
    val entry = profiles.entries.getOrNull(index)
    val creating = entry == null
    val colors = MiuixTheme.colorScheme
    var name by rememberSaveable(index) { mutableStateOf(entry?.name.orEmpty()) }
    var description by rememberSaveable(index) { mutableStateOf(entry?.description.orEmpty()) }
    var confirming by rememberSaveable(index) { mutableStateOf(false) }
    val available = profiles.nameAvailable(name, index)
    if (confirming && entry != null) {
        MiuixConfirmDialog(
            title = "Delete profile?",
            message = "“${entry.name}” and its clock settings will be deleted.",
            confirmText = "Delete", danger = true, onCancel = { confirming = false },
            onConfirm = {
                activity.writeConfig { it.removeClockProfile(index) }
                dismiss()
            },
        )
        return
    }
    MiuixDialogShell(
        title = if (creating) "New clock profile" else "Edit clock profile",
        onDismiss = dismiss,
        buttons = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MiuixButton("Cancel", dismiss, modifier = Modifier.weight(1f))
                MiuixButton(
                    text = if (creating) "Create" else "Save",
                    modifier = Modifier.weight(1f), enabled = available, primary = true,
                    onClick = {
                        activity.writeConfig {
                            if (creating) it.addClockProfile(name, description)
                            else it.editClockProfile(index, name, description)
                        }
                        dismiss()
                    },
                )
            }
        },
    ) {
        if (creating) Text(
            "Start with a copy of “${profiles.entries[profiles.active].name}”. Changes will save to the new profile.",
            color = colors.onSurfaceVariantSummary, fontSize = 14.sp,
        )
        TextField(
            value = name, label = "Profile name", singleLine = true, modifier = Modifier.fillMaxWidth(),
            onValueChange = { name = it.take(ClockProfiles.NAME_LIMIT) },
        )
        if (name.isNotBlank() && !available) {
            Text("Choose a different name. This one is in use.", color = colors.primary, fontSize = 13.sp)
        }
        TextField(
            value = description, label = "Description (optional)", singleLine = false,
            modifier = Modifier.fillMaxWidth().heightIn(max = 132.dp),
            onValueChange = { description = it.take(ClockProfiles.DESCRIPTION_LIMIT) },
        )
        if (!creating && profiles.entries.size > 1) {
            MiuixButton("Delete profile", { confirming = true }, modifier = Modifier.fillMaxWidth(), danger = true)
        }
    }
}
