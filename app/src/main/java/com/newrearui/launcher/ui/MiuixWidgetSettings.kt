package com.newrearui.launcher.ui

import android.app.DatePickerDialog
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.newrearui.launcher.data.ChargingWidgetConfig
import com.newrearui.launcher.data.NoteWidgetConfig
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.SystemWidgetConfig
import com.newrearui.launcher.data.TimerWidgetConfig
import com.newrearui.launcher.data.WeatherWidgetConfig
import com.newrearui.launcher.data.WidgetFrame
import com.newrearui.launcher.data.WidgetSlot
import com.newrearui.launcher.data.WidgetStyle
import com.newrearui.launcher.data.WidgetsConfig
import com.newrearui.launcher.rear.WidgetId
import com.newrearui.launcher.rear.WidgetLayout
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.TextField
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

private val WIDGET_SLOTS = listOf(
    WidgetSlot.AUTO,
    WidgetSlot.TOP_LEFT,
    WidgetSlot.TOP_CENTER,
    WidgetSlot.TOP_RIGHT,
    WidgetSlot.BOTTOM_LEFT,
    WidgetSlot.BOTTOM_CENTER,
    WidgetSlot.BOTTOM_RIGHT,
    WidgetSlot.LEFT_RAIL,
    WidgetSlot.RIGHT_RAIL,
)

private val WIDGET_SLOT_LABELS = listOf(
    "Auto (no overlap)",
    "Top left",
    "Top center",
    "Top right",
    "Bottom left",
    "Bottom center",
    "Bottom right",
    "Left rail",
    "Right rail",
)

private fun slotLabel(slot: WidgetSlot): String {
    val idx = WIDGET_SLOTS.indexOf(slot).coerceAtLeast(0)
    return WIDGET_SLOT_LABELS[idx]
}

private fun modeAwarePrefix(widgets: WidgetsConfig, frame: WidgetFrame): String = when {
    widgets.fullscreen && widgets.fullscreenCarousel -> "Swipeable page"
    widgets.fullscreen -> "Fullscreen grid"
    else -> slotLabel(frame.slot)
}

private val WIDGET_STYLES = listOf(
    WidgetStyle.GLASS,
    WidgetStyle.SOLID,
    WidgetStyle.OUTLINE,
    WidgetStyle.MINIMAL,
)

private val WIDGET_STYLE_LABELS = listOf("Glass", "Solid", "Outline", "Minimal")

private fun widgetDisplayName(id: WidgetId): String = when (id) {
    WidgetId.CHARGING -> "Charging"
    WidgetId.WEATHER -> "Weather"
    WidgetId.CLOCK_TIMER -> "Clock Timer"
    WidgetId.SYSTEM -> "System"
    WidgetId.TIMER -> "Focus Timer"
    WidgetId.NOTE -> "Custom Note"
    WidgetId.FITNESS -> "Mi Fitness"
}

private fun isDevicePluggedIn(activity: MainActivity): Boolean {
    val intent = activity.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
    val plugged = intent?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0
    return plugged != 0
}

private fun visibleWidgetOrder(activity: MainActivity, widgets: WidgetsConfig): List<Pair<WidgetId, String>> =
    WidgetLayout.visibleIds(widgets.forMainScreen(activity.uiConfigState.value.activeMainScreen), isDevicePluggedIn(activity)).map { it to widgetDisplayName(it) }

private fun focusWidgetInPreview(activity: MainActivity, widgets: WidgetsConfig, id: WidgetId) {
    if (!widgets.fullscreen || !widgets.fullscreenCarousel) return
    val idx = visibleWidgetOrder(activity, widgets).indexOfFirst { it.first == id }
    if (idx >= 0) activity.setPreviewWidgetIndex(idx)
}

/**
 * Adds all 5 configurable rear-screen widget builders (Charging Data, Weather Card,
 * System Monitor, Focus Timer, Custom Note & Countdown) with streamlined, non-redundant controls.
 */
internal fun LazyListScope.rearWidgetConfigItems(
    activity: MainActivity,
    config: PanelConfig,
) {
    val widgets = config.widgets
    val activeWidgets = visibleWidgetOrder(activity, widgets)
    val enabledCount = listOf(
        widgets.charging.frame.enabled,
        widgets.weather.frame.enabled,
        widgets.clockTimer.frame.enabled,
        widgets.system.frame.enabled,
        widgets.timer.frame.enabled,
        widgets.note.frame.enabled,
        widgets.fitness.frame.enabled,
    ).count { it }
    val visibleCount = activeWidgets.size

    item(key = "widgets_rear_overview") {
        val updateWidgets: ((WidgetsConfig) -> WidgetsConfig) -> Unit = { edit ->
            activity.writeConfig { c -> c.copy(widgets = edit(c.widgets)) }
        }
        val modeIndex = if (widgets.fullscreenCarousel) 0 else 1
        val statusBadge = if (enabledCount == visibleCount) {
            "$enabledCount of 7 active"
        } else {
            "$enabledCount enabled · $visibleCount showing"
        }
        MiuixSectionCard(title = "Widget display · $statusBadge") {
            MiuixPillsRow(
                label = "Layout mode",
                options = listOf("Swipe pages", "All together"),
                selectedIndex = modeIndex,
                onSelect = { idx ->
                    updateWidgets {
                        it.copy(fullscreen = true, fullscreenCarousel = idx == 0)
                    }
                },
            )
            val panelFontLabel = config.font?.name ?: "Theme default"
            MiuixArrowRow(
                title = "Widget font",
                summary = widgets.font?.name ?: "Match panel font ($panelFontLabel)",
                onClick = { activity.openWidgetFontPickerPub() },
            )
            AnimatedVisibility(
                visible = widgets.fullscreen,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                MiuixColorRow(
                    title = "Page background color",
                    summary = "Backdrop for non-weather widgets (black by default)",
                    color = widgets.fullscreenBgColor,
                    onClick = {
                        activity.openColorPicker(widgets.fullscreenBgColor) { col ->
                            updateWidgets { it.copy(fullscreenBgColor = col) }
                        }
                    },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiuixButton(
                    text = "Enable all",
                    primary = enabledCount < 7,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        activity.writeConfig { c ->
                            c.copy(
                                widgets = c.widgets.copy(
                                    charging = c.widgets.charging.copy(frame = c.widgets.charging.frame.copy(enabled = true)),
                                    weather = c.widgets.weather.copy(frame = c.widgets.weather.frame.copy(enabled = true)),
                                    clockTimer = c.widgets.clockTimer.copy(frame = c.widgets.clockTimer.frame.copy(enabled = true)),
                                    system = c.widgets.system.copy(frame = c.widgets.system.frame.copy(enabled = true)),
                                    timer = c.widgets.timer.copy(frame = c.widgets.timer.frame.copy(enabled = true)),
                                    note = c.widgets.note.copy(frame = c.widgets.note.frame.copy(enabled = true)),
                                    fitness = c.widgets.fitness.copy(frame = c.widgets.fitness.frame.copy(enabled = true)),
                                ),
                            )
                        }
                    },
                )
                MiuixButton(
                    text = "Disable all",
                    enabled = enabledCount > 0,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        activity.uiExpandedWidgetId.value = null
                        activity.writeConfig { c ->
                            c.copy(
                                widgets = c.widgets.copy(
                                    charging = c.widgets.charging.copy(frame = c.widgets.charging.frame.copy(enabled = false)),
                                    weather = c.widgets.weather.copy(frame = c.widgets.weather.frame.copy(enabled = false)),
                                    clockTimer = c.widgets.clockTimer.copy(frame = c.widgets.clockTimer.frame.copy(enabled = false)),
                                    system = c.widgets.system.copy(frame = c.widgets.system.frame.copy(enabled = false)),
                                    timer = c.widgets.timer.copy(frame = c.widgets.timer.frame.copy(enabled = false)),
                                    note = c.widgets.note.copy(frame = c.widgets.note.frame.copy(enabled = false)),
                                    fitness = c.widgets.fitness.copy(frame = c.widgets.fitness.frame.copy(enabled = false)),
                                ),
                            )
                        }
                    },
                )
            }
        }
    }

    item(key = "widgets_alarms") {
        val updateWidgets: ((WidgetsConfig) -> WidgetsConfig) -> Unit = { edit ->
            activity.writeConfig { c -> c.copy(widgets = edit(c.widgets)) }
        }
        MiuixSectionCard(title = "Alarms") {
            MiuixSwitchRow(
                title = "Upcoming & ringing alarms",
                summary = "Show Xiaomi alarm card automatically before alarms ring or while ringing",
                checked = widgets.upcomingAlarmEnabled,
                onCheckedChange = { on -> updateWidgets { it.copy(upcomingAlarmEnabled = on) } },
            )
            AnimatedVisibility(visible = widgets.upcomingAlarmEnabled) {
                val leadOpts = com.newrearui.launcher.data.WidgetsConfig.ALLOWED_ALARM_LEAD_MINUTES
                val labels = leadOpts.map { m ->
                    when {
                        m < 60 -> "$m min"
                        m == 60 -> "1 hour"
                        m == 90 -> "1 hr 30 min"
                        else -> "2 hours"
                    }
                }
                val selectedIdx = leadOpts.indexOf(widgets.upcomingAlarmLeadMinutes).coerceAtLeast(0)
                MiuixArrowRow(
                    title = "Show before alarm",
                    summary = labels[selectedIdx],
                    onClick = {
                        activity.activeDialog.value = ActiveDialog.ChoicePicker(
                            title = "Show alarm before ring",
                            options = labels,
                            selected = selectedIdx,
                            onSelect = { idx ->
                                updateWidgets {
                                    it.copy(upcomingAlarmLeadMinutes = leadOpts.getOrElse(idx) { 60 })
                                }
                            },
                        )
                    },
                )
            }
        }
    }

    item(key = "widgets_order") {
        MiuixSectionCard(title = "Widget order") {
            Text(
                text = "Move widgets up or down. Applies to both Swipe pages and All together.",
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            WidgetOrderBubbleList(
                widgets = widgets,
                onCommitOrder = { next ->
                    activity.writeConfig { current ->
                        current.copy(widgets = current.widgets.copy(order = next.map { it.name }))
                    }
                },
            )
        }
    }

    // 1. MI FITNESS WIDGET
    item(key = "widget_1_fitness") {
        val ft = widgets.fitness
        fun update(transform: (com.newrearui.launcher.data.FitnessWidgetConfig) -> com.newrearui.launcher.data.FitnessWidgetConfig) {
            activity.writeConfig { cur -> cur.copy(widgets = cur.widgets.copy(fitness = transform(cur.widgets.fitness))) }
        }
        fun previewUpdate(transform: (com.newrearui.launcher.data.FitnessWidgetConfig) -> com.newrearui.launcher.data.FitnessWidgetConfig) {
            val current = activity.previewConfigForUi()
            activity.previewConfig(current.copy(widgets = current.widgets.copy(fitness = transform(current.widgets.fitness))))
        }
        WidgetConfigurableCard(
            activity = activity,
            id = WidgetId.FITNESS,
            title = "1 · Mi Fitness",
            summary = if (config.activeMainScreen == PanelConfig.MAIN_SCREEN_MI_FITNESS) {
                "Inactive · Mi Fitness is your main screen"
            } else if (ft.frame.enabled) "${modeAwarePrefix(widgets, ft.frame)} · Step count, dot-matrix & live clock" else "Off · Step count, activity dot-matrix & live clock",
            enabled = ft.frame.enabled,
            frame = ft.frame,
            defaultFrame = com.newrearui.launcher.data.FitnessWidgetConfig().frame,
            widgets = widgets,
            onToggle = { on ->
                update { it.copy(frame = it.frame.copy(enabled = on)) }
                if (on) focusWidgetInPreview(activity, widgets.copy(fitness = ft.copy(frame = ft.frame.copy(enabled = true))), WidgetId.FITNESS)
            },
            onFrameCommit = { edit -> update { it.copy(frame = edit(it.frame)) } },
            onFramePreview = { edit -> previewUpdate { it.copy(frame = edit(it.frame)) } },
        ) {
            MiuixFitnessColorPresetsRow(
                activePreset = ft.colorPreset,
                onSelectPreset = { idx ->
                    activity.writeConfig { cur ->
                        cur.copy(
                            fitnessColorPreset = idx,
                            widgets = cur.widgets.copy(fitness = cur.widgets.fitness.copy(colorPreset = idx)),
                        )
                    }
                },
            )
            val hasPerm = activity.uiHasActivityPermission.value
            BasicComponent(
                title = "Today's phone steps",
                summary = if (hasPerm) {
                    "${activity.uiConfigState.value.fitnessSteps} steps recorded today"
                } else {
                    "Grant physical activity permission to count live steps"
                },
                onClick = { activity.requestActivityRecognition() },
                endActions = {
                    Text(
                        text = if (hasPerm) "Sync" else "Grant",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.primary,
                    )
                },
            )
            MiuixSliderRow(
                label = "Daily step goal",
                valueText = { "${it.roundToInt()} steps" },
                value = activity.uiConfigState.value.fitnessStepsGoal.toFloat(),
                range = 2000f..20000f,
                onChangeFinished = { v -> activity.writeConfig { it.copy(fitnessStepsGoal = v.roundToInt()) } },
                onPreviewChange = { v -> activity.previewConfig(activity.previewConfigForUi().copy(fitnessStepsGoal = v.roundToInt())) },
            )
            WidgetGroupLabel("Text & labels")
            MiuixSwitchRow(
                title = "Show live clock",
                checked = ft.showClock,
                onCheckedChange = { on -> update { it.copy(showClock = on) } },
            )
            MiuixSwitchRow(
                title = "Show day & date",
                checked = ft.showDate,
                onCheckedChange = { on -> update { it.copy(showDate = on) } },
            )
            MiuixSwitchRow(
                title = "Show time axis (00:00 · 12:00 · 24:00)",
                checked = ft.showAxisLabels,
                onCheckedChange = { on -> update { it.copy(showAxisLabels = on) } },
            )
            MiuixColorRow(
                title = "Primary text color",
                color = ft.textColor,
                onClick = { activity.openColorPicker(ft.textColor) { col -> update { it.copy(textColor = col) } } },
            )
            MiuixColorRow(
                title = "Steps label color",
                color = ft.stepsLabelColor,
                onClick = { activity.openColorPicker(ft.stepsLabelColor) { col -> update { it.copy(stepsLabelColor = col) } } },
            )
        }
    }

    // 2. WEATHER CARD WIDGET
    item(key = "widget_2_weather") {
        val w = widgets.weather
        val update: ((WeatherWidgetConfig) -> WeatherWidgetConfig) -> Unit = { transform ->
            activity.writeConfig { c -> c.copy(widgets = c.widgets.copy(weather = transform(c.widgets.weather))) }
        }
        val previewUpdate: ((WeatherWidgetConfig) -> WeatherWidgetConfig) -> Unit = { transform ->
            val current = activity.previewConfigForUi()
            activity.previewConfig(current.copy(widgets = current.widgets.copy(weather = transform(current.widgets.weather))))
        }
        WidgetConfigurableCard(
            activity = activity,
            id = WidgetId.WEATHER,
            title = "2 · Weather card",
            summary = if (config.activeMainScreen == PanelConfig.MAIN_SCREEN_WEATHER) {
                "Inactive · Weather is your main screen"
            } else if (w.frame.enabled) "${modeAwarePrefix(widgets, w.frame)} · Icon, temp, condition & details" else "Off · Standalone forecast widget",
            enabled = w.frame.enabled,
            frame = w.frame,
            defaultFrame = WeatherWidgetConfig().frame,
            widgets = widgets,
            onToggle = { on ->
                update { it.copy(frame = it.frame.copy(enabled = on)) }
                if (on) focusWidgetInPreview(activity, widgets.copy(weather = w.copy(frame = w.frame.copy(enabled = true))), WidgetId.WEATHER)
            },
            onFrameCommit = { edit -> update { it.copy(frame = edit(it.frame)) } },
            onFramePreview = { edit -> previewUpdate { it.copy(frame = edit(it.frame)) } },
        ) {
            WidgetGroupLabel("Style & units")
            val layouts = listOf(
                WeatherWidgetConfig.LAYOUT_XIAOMI,
                WeatherWidgetConfig.LAYOUT_STANDARD,
                WeatherWidgetConfig.LAYOUT_COMPACT,
                WeatherWidgetConfig.LAYOUT_LARGE_TEMP,
            )
            MiuixPillsRow(
                label = "Layout",
                options = listOf("Forecast", "Standard", "Compact", "Large °"),
                selectedIndex = layouts.indexOf(w.layout).coerceAtLeast(0),
                onSelect = { idx -> update { it.copy(layout = layouts[idx]) } },
            )
            val iconStyles = listOf(WeatherWidgetConfig.ICON_XIAOMI, WeatherWidgetConfig.ICON_MONOCHROME)
            MiuixPillsRow(
                label = "Weather icon style",
                options = listOf("Color vector", "Monochrome"),
                selectedIndex = iconStyles.indexOf(w.iconStyle).coerceAtLeast(0),
                onSelect = { idx -> update { it.copy(iconStyle = iconStyles[idx]) } },
            )
            val units = listOf("AUTO", "C", "F")
            MiuixPillsRow(
                label = "Temperature unit",
                options = listOf("Auto", "°C", "°F"),
                selectedIndex = units.indexOf(w.unitOverride).coerceAtLeast(0),
                onSelect = { idx -> update { it.copy(unitOverride = units[idx]) } },
            )
            WidgetGroupLabel("Visible fields & colors")
            if (w.iconStyle == WeatherWidgetConfig.ICON_MONOCHROME) {
                MiuixSwitchWithColorRow(
                    title = "Weather icon",
                    checked = w.showIcon,
                    color = w.iconColor,
                    onCheckedChange = { on -> update { it.copy(showIcon = on) } },
                    onPickColor = { activity.openColorPicker(w.iconColor) { col -> update { it.copy(iconColor = col) } } },
                )
            } else {
                MiuixSwitchRow(
                    title = "Weather icon",
                    summary = "Multi-tone vector weather icon",
                    checked = w.showIcon,
                    onCheckedChange = { on -> update { it.copy(showIcon = on) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Temperature",
                checked = w.showTemp,
                color = w.tempColor,
                onCheckedChange = { on -> update { it.copy(showTemp = on) } },
                onPickColor = { activity.openColorPicker(w.tempColor) { col -> update { it.copy(tempColor = col) } } },
            )
            AnimatedVisibility(visible = w.showTemp) {
                MiuixSwitchRow(
                    title = "Decimal temperature",
                    summary = "Show tenths like 21.5° instead of 22°",
                    checked = w.tempDecimals,
                    onCheckedChange = { on -> update { it.copy(tempDecimals = on) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Condition text",
                checked = w.showCondition,
                color = w.conditionColor,
                onCheckedChange = { on -> update { it.copy(showCondition = on) } },
                onPickColor = { activity.openColorPicker(w.conditionColor) { col -> update { it.copy(conditionColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Place name",
                checked = w.showPlace,
                color = w.placeColor,
                onCheckedChange = { on -> update { it.copy(showPlace = on) } },
                onPickColor = { activity.openColorPicker(w.placeColor) { col -> update { it.copy(placeColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Updated age badge",
                summary = "Shows how fresh the reading is",
                checked = w.showFreshness,
                color = w.freshnessColor,
                onCheckedChange = { on -> update { it.copy(showFreshness = on) } },
                onPickColor = { activity.openColorPicker(w.freshnessColor) { col -> update { it.copy(freshnessColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Today's high & low",
                checked = w.showHighLow,
                color = w.highLowColor,
                onCheckedChange = { on -> update { it.copy(showHighLow = on) } },
                onPickColor = { activity.openColorPicker(w.highLowColor) { col -> update { it.copy(highLowColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Feels like temperature",
                checked = w.showFeelsLike,
                color = w.feelsLikeColor,
                onCheckedChange = { on -> update { it.copy(showFeelsLike = on) } },
                onPickColor = { activity.openColorPicker(w.feelsLikeColor) { col -> update { it.copy(feelsLikeColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Humidity percentage",
                checked = w.showHumidity,
                color = w.humidityColor,
                onCheckedChange = { on -> update { it.copy(showHumidity = on) } },
                onPickColor = { activity.openColorPicker(w.humidityColor) { col -> update { it.copy(humidityColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Wind speed",
                checked = w.showWind,
                color = w.windColor,
                onCheckedChange = { on -> update { it.copy(showWind = on) } },
                onPickColor = { activity.openColorPicker(w.windColor) { col -> update { it.copy(windColor = col) } } },
            )
            AnimatedVisibility(visible = w.showWind) {
                val windUnits = listOf("KMH", "MPH", "MS")
                MiuixPillsRow(
                    label = "Wind speed unit",
                    options = listOf("km/h", "mph", "m/s"),
                    selectedIndex = windUnits.indexOf(w.windUnit).coerceAtLeast(0),
                    onSelect = { idx -> update { it.copy(windUnit = windUnits[idx]) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Air pressure (hPa)",
                checked = w.showPressure,
                color = w.pressureColor,
                onCheckedChange = { on -> update { it.copy(showPressure = on) } },
                onPickColor = { activity.openColorPicker(w.pressureColor) { col -> update { it.copy(pressureColor = col) } } },
            )
        }
    }

    // 3. CHARGING DATA WIDGET
    item(key = "widget_3_charging") {
        val ch = widgets.charging
        val update: ((ChargingWidgetConfig) -> ChargingWidgetConfig) -> Unit = { transform ->
            activity.writeConfig { c -> c.copy(widgets = c.widgets.copy(charging = transform(c.widgets.charging))) }
        }
        val previewUpdate: ((ChargingWidgetConfig) -> ChargingWidgetConfig) -> Unit = { transform ->
            val current = activity.previewConfigForUi()
            activity.previewConfig(current.copy(widgets = current.widgets.copy(charging = transform(current.widgets.charging))))
        }
        WidgetConfigurableCard(
            activity = activity,
            id = WidgetId.CHARGING,
            title = "3 · Charging data",
            summary = if (ch.frame.enabled) "${modeAwarePrefix(widgets, ch.frame)} · %, W, mA, V, °C & health" else "Off · Live wattage, current, voltage & temp",
            enabled = ch.frame.enabled,
            frame = ch.frame,
            defaultFrame = ChargingWidgetConfig().frame,
            widgets = widgets,
            onToggle = { on ->
                update { it.copy(frame = it.frame.copy(enabled = on)) }
                if (on) focusWidgetInPreview(activity, widgets.copy(charging = ch.copy(frame = ch.frame.copy(enabled = true))), WidgetId.CHARGING)
            },
            onFrameCommit = { edit -> update { it.copy(frame = edit(it.frame)) } },
            onFramePreview = { edit -> previewUpdate { it.copy(frame = edit(it.frame)) } },
        ) {
            WidgetGroupLabel("Layout & behavior")
            MiuixSwitchRow(
                title = "Only show while charging",
                summary = "Hide automatically when unplugged",
                checked = ch.onlyWhileCharging,
                onCheckedChange = { on -> update { it.copy(onlyWhileCharging = on) } },
            )
            val layouts = listOf(
                ChargingWidgetConfig.LAYOUT_GRID,
                ChargingWidgetConfig.LAYOUT_STACK,
                ChargingWidgetConfig.LAYOUT_COMPACT,
            )
            MiuixPillsRow(
                label = "Layout",
                options = listOf("Grid", "Stack", "Compact"),
                selectedIndex = layouts.indexOf(ch.layout).coerceAtLeast(0),
                onSelect = { idx -> update { it.copy(layout = layouts[idx]) } },
            )
            WidgetGroupLabel("Visible fields & colors")
            MiuixSwitchWithColorRow(
                title = "Header title",
                checked = ch.showTitle,
                color = ch.titleColor,
                onCheckedChange = { on -> update { it.copy(showTitle = on) } },
                onPickColor = { activity.openColorPicker(ch.titleColor) { col -> update { it.copy(titleColor = col) } } },
            )
            AnimatedVisibility(visible = ch.showTitle) {
                InlineTextSetting(
                    label = "Title text",
                    value = ch.titleText,
                    maxLen = 20,
                    onCommit = { text -> update { it.copy(titleText = text) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Charging status",
                summary = "Fast AC, USB, Wireless, or Idle",
                checked = ch.showStatus,
                color = ch.statusColor,
                onCheckedChange = { on -> update { it.copy(showStatus = on) } },
                onPickColor = { activity.openColorPicker(ch.statusColor) { col -> update { it.copy(statusColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Battery percentage",
                checked = ch.showPercent,
                color = ch.percentColor,
                onCheckedChange = { on -> update { it.copy(showPercent = on) } },
                onPickColor = { activity.openColorPicker(ch.percentColor) { col -> update { it.copy(percentColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Live power (Watts)",
                checked = ch.showWattage,
                color = ch.wattageColor,
                onCheckedChange = { on -> update { it.copy(showWattage = on) } },
                onPickColor = { activity.openColorPicker(ch.wattageColor) { col -> update { it.copy(wattageColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Charge progress bar",
                checked = ch.showBar,
                color = ch.barFillColor,
                onCheckedChange = { on -> update { it.copy(showBar = on) } },
                onPickColor = { activity.openColorPicker(ch.barFillColor) { col -> update { it.copy(barFillColor = col) } } },
            )
            AnimatedVisibility(visible = ch.showBar) {
                MiuixColorRow(
                    title = "Progress track color",
                    color = ch.barTrackColor,
                    onClick = { activity.openColorPicker(ch.barTrackColor) { col -> update { it.copy(barTrackColor = col) } } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Electric current",
                checked = ch.showCurrent,
                color = ch.currentColor,
                onCheckedChange = { on -> update { it.copy(showCurrent = on) } },
                onPickColor = { activity.openColorPicker(ch.currentColor) { col -> update { it.copy(currentColor = col) } } },
            )
            AnimatedVisibility(visible = ch.showCurrent) {
                MiuixPillsRow(
                    label = "Current unit",
                    options = listOf("mA", "A"),
                    selectedIndex = if (ch.currentUnit == "A") 1 else 0,
                    onSelect = { idx -> update { it.copy(currentUnit = if (idx == 1) "A" else "mA") } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Battery voltage",
                checked = ch.showVoltage,
                color = ch.voltageColor,
                onCheckedChange = { on -> update { it.copy(showVoltage = on) } },
                onPickColor = { activity.openColorPicker(ch.voltageColor) { col -> update { it.copy(voltageColor = col) } } },
            )
            AnimatedVisibility(visible = ch.showVoltage) {
                MiuixPillsRow(
                    label = "Voltage unit",
                    options = listOf("V", "mV"),
                    selectedIndex = if (ch.voltageUnit == "mV") 1 else 0,
                    onSelect = { idx -> update { it.copy(voltageUnit = if (idx == 1) "mV" else "V") } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Battery temperature",
                checked = ch.showTemp,
                color = ch.tempColor,
                onCheckedChange = { on -> update { it.copy(showTemp = on) } },
                onPickColor = { activity.openColorPicker(ch.tempColor) { col -> update { it.copy(tempColor = col) } } },
            )
            AnimatedVisibility(visible = ch.showTemp) {
                val units = listOf("AUTO", "C", "F")
                MiuixPillsRow(
                    label = "Battery temp unit",
                    options = listOf("Auto", "°C", "°F"),
                    selectedIndex = units.indexOf(ch.tempUnit).coerceAtLeast(0),
                    onSelect = { idx -> update { it.copy(tempUnit = units[idx]) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Charging speed tier",
                summary = "HyperCharge, Fast PD, Standard, or Slow",
                checked = ch.showTier,
                color = ch.tierColor,
                onCheckedChange = { on -> update { it.copy(showTier = on) } },
                onPickColor = { activity.openColorPicker(ch.tierColor) { col -> update { it.copy(tierColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Remaining capacity (mAh)",
                checked = ch.showCapacity,
                color = ch.capacityColor,
                onCheckedChange = { on -> update { it.copy(showCapacity = on) } },
                onPickColor = { activity.openColorPicker(ch.capacityColor) { col -> update { it.copy(capacityColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Estimated time to full",
                checked = ch.showEta,
                color = ch.etaColor,
                onCheckedChange = { on -> update { it.copy(showEta = on) } },
                onPickColor = { activity.openColorPicker(ch.etaColor) { col -> update { it.copy(etaColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Cycles & battery health",
                checked = ch.showCycles,
                color = ch.cyclesColor,
                onCheckedChange = { on -> update { it.copy(showCycles = on) } },
                onPickColor = { activity.openColorPicker(ch.cyclesColor) { col -> update { it.copy(cyclesColor = col) } } },
            )
        }
    }

    // 4. TIMER WIDGET (settable directly on back screen -> Xiaomi 1:1 ripple & ringing UI)
    item(key = "widget_4_clock_timer") {
        val ct = widgets.clockTimer
        val update: ((com.newrearui.launcher.data.ClockTimerWidgetConfig) -> com.newrearui.launcher.data.ClockTimerWidgetConfig) -> Unit = { transform ->
            activity.writeConfig { c -> c.copy(widgets = c.widgets.copy(clockTimer = transform(c.widgets.clockTimer))) }
        }
        val previewUpdate: ((com.newrearui.launcher.data.ClockTimerWidgetConfig) -> com.newrearui.launcher.data.ClockTimerWidgetConfig) -> Unit = { transform ->
            val current = activity.previewConfigForUi()
            activity.previewConfig(current.copy(widgets = current.widgets.copy(clockTimer = transform(current.widgets.clockTimer))))
        }
        WidgetConfigurableCard(
            activity = activity,
            id = WidgetId.CLOCK_TIMER,
            title = "4 · Timer",
            summary = if (ct.frame.enabled) {
                "${modeAwarePrefix(widgets, ct.frame)} · ${ct.defaultMinutes} min · Set & run directly on back"
            } else {
                "Off · Adjustable countdown timer launched right from the rear screen"
            },
            enabled = ct.frame.enabled,
            frame = ct.frame,
            defaultFrame = com.newrearui.launcher.data.ClockTimerWidgetConfig().frame,
            widgets = widgets,
            onToggle = { on ->
                update { it.copy(frame = it.frame.copy(enabled = on)) }
                if (on) focusWidgetInPreview(activity, widgets.copy(clockTimer = ct.copy(frame = ct.frame.copy(enabled = true))), WidgetId.CLOCK_TIMER)
            },
            onFrameCommit = { edit -> update { it.copy(frame = edit(it.frame)) } },
            onFramePreview = { edit -> previewUpdate { it.copy(frame = edit(it.frame)) } },
        ) {
            WidgetGroupLabel("Setup & layout")
            MiuixSliderRow(
                label = "Default duration",
                valueText = { v -> "${v.roundToInt()} min" },
                value = ct.defaultMinutes.toFloat(),
                range = 1f..180f,
                isModified = ct.defaultMinutes != 5,
                onReset = { update { it.copy(defaultMinutes = 5) } },
                onPreviewChange = { v -> previewUpdate { it.copy(defaultMinutes = v.roundToInt().coerceIn(1, 180)) } },
                onChangeFinished = { v -> update { it.copy(defaultMinutes = v.roundToInt().coerceIn(1, 180)) } },
            )
            val layouts = listOf(
                com.newrearui.launcher.data.ClockTimerWidgetConfig.LAYOUT_DETAILED,
                com.newrearui.launcher.data.ClockTimerWidgetConfig.LAYOUT_COMPACT,
                com.newrearui.launcher.data.ClockTimerWidgetConfig.LAYOUT_MINIMAL,
            )
            MiuixPillsRow(
                label = "Layout",
                options = listOf("Detailed", "Compact", "Minimal"),
                selectedIndex = layouts.indexOf(ct.layout).coerceAtLeast(0),
                onSelect = { idx -> update { it.copy(layout = layouts[idx]) } },
            )
            MiuixPillsRow(
                label = "Alignment",
                options = listOf("Center", "Left"),
                selectedIndex = if (ct.alignment == "LEFT") 1 else 0,
                onSelect = { idx -> update { it.copy(alignment = if (idx == 1) "LEFT" else "CENTER") } },
            )
            WidgetGroupLabel("Visible fields & colors")
            MiuixSwitchWithColorRow(
                title = "Header title",
                checked = ct.showTitle,
                color = ct.titleColor,
                onCheckedChange = { on -> update { it.copy(showTitle = on) } },
                onPickColor = { activity.openColorPicker(ct.titleColor) { col -> update { it.copy(titleColor = col) } } },
            )
            AnimatedVisibility(visible = ct.showTitle) {
                InlineTextSetting(
                    label = "Title text",
                    value = ct.titleText,
                    maxLen = 24,
                    onCommit = { text -> update { it.copy(titleText = text) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Timer hourglass icon",
                checked = ct.showIcon,
                color = ct.iconColor,
                onCheckedChange = { on -> update { it.copy(showIcon = on) } },
                onPickColor = { activity.openColorPicker(ct.iconColor) { col -> update { it.copy(iconColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Countdown digits",
                checked = ct.showPlaceholderTime,
                color = ct.placeholderTimeColor,
                onCheckedChange = { on -> update { it.copy(showPlaceholderTime = on) } },
                onPickColor = { activity.openColorPicker(ct.placeholderTimeColor) { col -> update { it.copy(placeholderTimeColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "- / + & Start buttons",
                checked = ct.showControls,
                color = ct.controlsColor,
                onCheckedChange = { on -> update { it.copy(showControls = on) } },
                onPickColor = { activity.openColorPicker(ct.controlsColor) { col -> update { it.copy(controlsColor = col) } } },
            )
            MiuixSwitchRow(
                title = "Quick preset buttons (1m, 5m, 10m)",
                checked = ct.showPresets,
                onCheckedChange = { on -> update { it.copy(showPresets = on) } },
            )
            MiuixSwitchWithColorRow(
                title = "Status label",
                checked = ct.showStatus,
                color = ct.statusColor,
                onCheckedChange = { on -> update { it.copy(showStatus = on) } },
                onPickColor = { activity.openColorPicker(ct.statusColor) { col -> update { it.copy(statusColor = col) } } },
            )
            AnimatedVisibility(visible = ct.showStatus) {
                InlineTextSetting(
                    label = "Status text",
                    value = ct.statusText,
                    maxLen = 28,
                    onCommit = { text -> update { it.copy(statusText = text) } },
                )
            }
            MiuixColorRow(
                title = "Accent & button tint",
                color = ct.accentColor,
                onClick = { activity.openColorPicker(ct.accentColor) { col -> update { it.copy(accentColor = col) } } },
            )
        }
    }

    // 5. SYSTEM MONITOR WIDGET
    item(key = "widget_5_system") {
        val sys = widgets.system
        val update: ((SystemWidgetConfig) -> SystemWidgetConfig) -> Unit = { transform ->
            activity.writeConfig { c -> c.copy(widgets = c.widgets.copy(system = transform(c.widgets.system))) }
        }
        val previewUpdate: ((SystemWidgetConfig) -> SystemWidgetConfig) -> Unit = { transform ->
            val current = activity.previewConfigForUi()
            activity.previewConfig(current.copy(widgets = current.widgets.copy(system = transform(current.widgets.system))))
        }
        WidgetConfigurableCard(
            activity = activity,
            id = WidgetId.SYSTEM,
            title = "5 · System monitor",
            summary = if (sys.frame.enabled) "${modeAwarePrefix(widgets, sys.frame)} · RAM, storage, CPU & uptime" else "Off · Live RAM, storage & uptime meters",
            enabled = sys.frame.enabled,
            frame = sys.frame,
            defaultFrame = SystemWidgetConfig().frame,
            widgets = widgets,
            onToggle = { on ->
                update { it.copy(frame = it.frame.copy(enabled = on)) }
                if (on) focusWidgetInPreview(activity, widgets.copy(system = sys.copy(frame = sys.frame.copy(enabled = true))), WidgetId.SYSTEM)
            },
            onFrameCommit = { edit -> update { it.copy(frame = edit(it.frame)) } },
            onFramePreview = { edit -> previewUpdate { it.copy(frame = edit(it.frame)) } },
        ) {
            WidgetGroupLabel("Primary meters")
            MiuixSwitchWithColorRow(
                title = "Header title",
                checked = sys.showTitle,
                color = sys.titleColor,
                onCheckedChange = { on -> update { it.copy(showTitle = on) } },
                onPickColor = { activity.openColorPicker(sys.titleColor) { col -> update { it.copy(titleColor = col) } } },
            )
            AnimatedVisibility(visible = sys.showTitle) {
                InlineTextSetting(
                    label = "Title text",
                    value = sys.titleText,
                    maxLen = 20,
                    onCommit = { text -> update { it.copy(titleText = text) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "RAM metrics",
                checked = sys.showRam,
                color = sys.ramColor,
                onCheckedChange = { on -> update { it.copy(showRam = on) } },
                onPickColor = { activity.openColorPicker(sys.ramColor) { col -> update { it.copy(ramColor = col) } } },
            )
            AnimatedVisibility(visible = sys.showRam) {
                MiuixPillsRow(
                    label = "RAM format",
                    options = listOf("Percentage", "Used / Total GB"),
                    selectedIndex = if (sys.ramFormat == "GB") 1 else 0,
                    onSelect = { idx -> update { it.copy(ramFormat = if (idx == 1) "GB" else "PCT") } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Internal storage",
                checked = sys.showStorage,
                color = sys.storageColor,
                onCheckedChange = { on -> update { it.copy(showStorage = on) } },
                onPickColor = { activity.openColorPicker(sys.storageColor) { col -> update { it.copy(storageColor = col) } } },
            )
            AnimatedVisibility(visible = sys.showStorage) {
                MiuixPillsRow(
                    label = "Storage format",
                    options = listOf("Free GB", "Used %"),
                    selectedIndex = if (sys.storageFormat == "PCT") 1 else 0,
                    onSelect = { idx -> update { it.copy(storageFormat = if (idx == 1) "PCT" else "FREE") } },
                )
            }
            val barsOn = sys.showBars && sys.layout == SystemWidgetConfig.LAYOUT_BARS
            MiuixSwitchWithColorRow(
                title = "metrics progress bars",
                summary = if (barsOn) "Visual meter bars under RAM & Storage" else "Compact text only",
                checked = barsOn,
                color = sys.ramBarColor,
                onCheckedChange = { on ->
                    val mode = if (on) SystemWidgetConfig.LAYOUT_BARS else SystemWidgetConfig.LAYOUT_COMPACT
                    update { it.copy(showBars = on, layout = mode) }
                },
                onPickColor = { activity.openColorPicker(sys.ramBarColor) { col -> update { it.copy(ramBarColor = col) } } },
            )
            AnimatedVisibility(visible = barsOn) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    MiuixColorRow(
                        title = "Storage bar fill color",
                        color = sys.storageBarColor,
                        onClick = { activity.openColorPicker(sys.storageBarColor) { col -> update { it.copy(storageBarColor = col) } } },
                    )
                    MiuixColorRow(
                        title = "Bars track color",
                        color = sys.barTrackColor,
                        onClick = { activity.openColorPicker(sys.barTrackColor) { col -> update { it.copy(barTrackColor = col) } } },
                    )
                }
            }
            MiuixSwitchWithColorRow(
                title = "Device uptime",
                checked = sys.showUptime,
                color = sys.uptimeColor,
                onCheckedChange = { on -> update { it.copy(showUptime = on) } },
                onPickColor = { activity.openColorPicker(sys.uptimeColor) { col -> update { it.copy(uptimeColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Battery health badge",
                checked = sys.showHealth,
                color = sys.healthColor,
                onCheckedChange = { on -> update { it.copy(showHealth = on) } },
                onPickColor = { activity.openColorPicker(sys.healthColor) { col -> update { it.copy(healthColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Free RAM readout",
                checked = sys.showRamFree,
                color = sys.ramFreeColor,
                onCheckedChange = { on -> update { it.copy(showRamFree = on) } },
                onPickColor = { activity.openColorPicker(sys.ramFreeColor) { col -> update { it.copy(ramFreeColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "CPU cores & clock speed",
                checked = sys.showCpu,
                color = sys.cpuColor,
                onCheckedChange = { on -> update { it.copy(showCpu = on) } },
                onPickColor = { activity.openColorPicker(sys.cpuColor) { col -> update { it.copy(cpuColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Display refresh rate (Hz)",
                checked = sys.showDisplayInfo,
                color = sys.displayColor,
                onCheckedChange = { on -> update { it.copy(showDisplayInfo = on) } },
                onPickColor = { activity.openColorPicker(sys.displayColor) { col -> update { it.copy(displayColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Android OS version",
                checked = sys.showOsInfo,
                color = sys.osColor,
                onCheckedChange = { on -> update { it.copy(showOsInfo = on) } },
                onPickColor = { activity.openColorPicker(sys.osColor) { col -> update { it.copy(osColor = col) } } },
            )
        }
    }

    // 6. CUSTOM NOTE & EVENT COUNTDOWN WIDGET
    item(key = "widget_6_note") {
        val nt = widgets.note
        val update: ((NoteWidgetConfig) -> NoteWidgetConfig) -> Unit = { transform ->
            activity.writeConfig { c -> c.copy(widgets = c.widgets.copy(note = transform(c.widgets.note))) }
        }
        val previewUpdate: ((NoteWidgetConfig) -> NoteWidgetConfig) -> Unit = { transform ->
            val current = activity.previewConfigForUi()
            activity.previewConfig(current.copy(widgets = current.widgets.copy(note = transform(current.widgets.note))))
        }
        WidgetConfigurableCard(
            activity = activity,
            id = WidgetId.NOTE,
            title = "6 · Custom note & countdown",
            summary = if (nt.frame.enabled) "${modeAwarePrefix(widgets, nt.frame)} · Pinned note, icon & day countdown" else "Off · Custom headline, subtitle, badge & countdown",
            enabled = nt.frame.enabled,
            frame = nt.frame,
            defaultFrame = NoteWidgetConfig().frame,
            widgets = widgets,
            onToggle = { on ->
                update { it.copy(frame = it.frame.copy(enabled = on)) }
                if (on) focusWidgetInPreview(activity, widgets.copy(note = nt.copy(frame = nt.frame.copy(enabled = true))), WidgetId.NOTE)
            },
            onFrameCommit = { edit -> update { it.copy(frame = edit(it.frame)) } },
            onFramePreview = { edit -> previewUpdate { it.copy(frame = edit(it.frame)) } },
        ) {
            WidgetGroupLabel("Alignment & text")
            MiuixPillsRow(
                label = "Text alignment",
                options = listOf("Left", "Center"),
                selectedIndex = if (nt.alignment == "CENTER") 1 else 0,
                onSelect = { idx -> update { it.copy(alignment = if (idx == 1) "CENTER" else "LEFT") } },
            )
            MiuixSwitchWithColorRow(
                title = "Headline",
                checked = nt.showHeadline,
                color = nt.headlineColor,
                onCheckedChange = { on -> update { it.copy(showHeadline = on) } },
                onPickColor = { activity.openColorPicker(nt.headlineColor) { col -> update { it.copy(headlineColor = col) } } },
            )
            AnimatedVisibility(visible = nt.showHeadline) {
                InlineTextSetting(
                    label = "Headline text",
                    value = nt.headline,
                    maxLen = 36,
                    onCommit = { text -> update { it.copy(headline = text) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Subtitle / note",
                checked = nt.showSubtext,
                color = nt.subtextColor,
                onCheckedChange = { on -> update { it.copy(showSubtext = on) } },
                onPickColor = { activity.openColorPicker(nt.subtextColor) { col -> update { it.copy(subtextColor = col) } } },
            )
            AnimatedVisibility(visible = nt.showSubtext) {
                InlineTextSetting(
                    label = "Subtitle text",
                    value = nt.subtext,
                    maxLen = 56,
                    onCommit = { text -> update { it.copy(subtext = text) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Icon glyph",
                checked = nt.showGlyph,
                color = nt.glyphColor,
                onCheckedChange = { on -> update { it.copy(showGlyph = on) } },
                onPickColor = { activity.openColorPicker(nt.glyphColor) { col -> update { it.copy(glyphColor = col) } } },
            )
            AnimatedVisibility(visible = nt.showGlyph) {
                val glyphLabels = listOf("None", "Star", "Bolt", "Heart", "Pin", "Check", "Calendar")
                val selectedIdx = NoteWidgetConfig.GLYPHS.indexOf(nt.glyph).coerceAtLeast(0)
                MiuixArrowRow(
                    title = "Glyph shape",
                    summary = glyphLabels[selectedIdx],
                    onClick = {
                        activity.activeDialog.value = ActiveDialog.ChoicePicker(
                            title = "Note icon glyph",
                            options = glyphLabels,
                            selected = selectedIdx,
                            onSelect = { idx ->
                                update { it.copy(glyph = NoteWidgetConfig.GLYPHS.getOrElse(idx) { NoteWidgetConfig.GLYPH_STAR }) }
                            },
                        )
                    },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Accent side strip",
                checked = nt.showAccentStrip,
                color = nt.accentColor,
                onCheckedChange = { on -> update { it.copy(showAccentStrip = on) } },
                onPickColor = { activity.openColorPicker(nt.accentColor) { col -> update { it.copy(accentColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Date countdown badge",
                summary = if (nt.targetDateIso.isNotBlank()) "Target: ${nt.targetDateIso}" else "Tap below to pick a target date",
                checked = nt.showCountdown,
                color = nt.countdownColor,
                onCheckedChange = { on -> update { it.copy(showCountdown = on) } },
                onPickColor = { activity.openColorPicker(nt.countdownColor) { col -> update { it.copy(countdownColor = col) } } },
            )
            AnimatedVisibility(visible = nt.showCountdown) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MiuixButton(
                        text = if (nt.targetDateIso.isNotBlank()) nt.targetDateIso else "Pick target date",
                        primary = nt.targetDateIso.isBlank(),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val init = runCatching { LocalDate.parse(nt.targetDateIso) }
                                .getOrElse { LocalDate.now().plusDays(7) }
                            DatePickerDialog(
                                activity,
                                { _, y, m, d ->
                                    val iso = String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d)
                                    update { it.copy(targetDateIso = iso) }
                                },
                                init.year,
                                init.monthValue - 1,
                                init.dayOfMonth,
                            ).show()
                        },
                    )
                    if (nt.targetDateIso.isNotBlank()) {
                        MiuixButton(
                            text = "Clear",
                            onClick = { update { it.copy(targetDateIso = "") } },
                        )
                    }
                }
            }
            MiuixSwitchWithColorRow(
                title = "Today's date badge",
                checked = nt.showDateBadge,
                color = nt.dateBadgeColor,
                onCheckedChange = { on -> update { it.copy(showDateBadge = on) } },
                onPickColor = { activity.openColorPicker(nt.dateBadgeColor) { col -> update { it.copy(dateBadgeColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Extra footer line",
                checked = nt.showExtraLine,
                color = nt.extraColor,
                onCheckedChange = { on -> update { it.copy(showExtraLine = on) } },
                onPickColor = { activity.openColorPicker(nt.extraColor) { col -> update { it.copy(extraColor = col) } } },
            )
            AnimatedVisibility(visible = nt.showExtraLine) {
                InlineTextSetting(
                    label = "Footer line text",
                    value = nt.extraText,
                    maxLen = 48,
                    onCommit = { text -> update { it.copy(extraText = text) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Interactive tap counter",
                summary = "Tap the note widget on the rear screen to increment",
                checked = nt.showTapCounter,
                color = nt.counterColor,
                onCheckedChange = { on -> update { it.copy(showTapCounter = on) } },
                onPickColor = { activity.openColorPicker(nt.counterColor) { col -> update { it.copy(counterColor = col) } } },
            )
            AnimatedVisibility(visible = nt.showTapCounter) {
                InlineTextSetting(
                    label = "Counter label",
                    value = nt.counterLabel,
                    maxLen = 16,
                    onCommit = { text -> update { it.copy(counterLabel = text) } },
                )
            }
        }
    }

    // 7. INTERACTIVE FOCUS / COUNTDOWN TIMER WIDGET
    item(key = "widget_7_timer") {
        val tm = widgets.timer
        val update: ((TimerWidgetConfig) -> TimerWidgetConfig) -> Unit = { transform ->
            activity.writeConfig { c -> c.copy(widgets = c.widgets.copy(timer = transform(c.widgets.timer))) }
        }
        val previewUpdate: ((TimerWidgetConfig) -> TimerWidgetConfig) -> Unit = { transform ->
            val current = activity.previewConfigForUi()
            activity.previewConfig(current.copy(widgets = current.widgets.copy(timer = transform(current.widgets.timer))))
        }
        WidgetConfigurableCard(
            activity = activity,
            id = WidgetId.TIMER,
            title = "7 · Focus timer",
            summary = if (tm.frame.enabled) "${modeAwarePrefix(widgets, tm.frame)} · ${tm.durationMinutes} min interactive timer" else "Off · Tap on rear screen to start, pause or reset",
            enabled = tm.frame.enabled,
            frame = tm.frame,
            defaultFrame = TimerWidgetConfig().frame,
            widgets = widgets,
            onToggle = { on ->
                update { it.copy(frame = it.frame.copy(enabled = on)) }
                if (on) focusWidgetInPreview(activity, widgets.copy(timer = tm.copy(frame = tm.frame.copy(enabled = true))), WidgetId.TIMER)
            },
            onFrameCommit = { edit -> update { it.copy(frame = edit(it.frame)) } },
            onFramePreview = { edit -> previewUpdate { it.copy(frame = edit(it.frame)) } },
        ) {
            WidgetGroupLabel("Timer setup")
            MiuixSliderRow(
                label = "Timer duration",
                valueText = { v -> "${v.roundToInt()} min" },
                value = tm.durationMinutes.toFloat(),
                range = 1f..180f,
                isModified = tm.durationMinutes != 25,
                onReset = { update { it.copy(durationMinutes = 25) } },
                onPreviewChange = { v -> previewUpdate { it.copy(durationMinutes = v.roundToInt().coerceIn(1, 180)) } },
                onChangeFinished = { v -> update { it.copy(durationMinutes = v.roundToInt().coerceIn(1, 180)) } },
            )
            WidgetGroupLabel("Visible fields & colors")
            MiuixSwitchWithColorRow(
                title = "Header title",
                checked = tm.showTitle,
                color = tm.titleColor,
                onCheckedChange = { on -> update { it.copy(showTitle = on) } },
                onPickColor = { activity.openColorPicker(tm.titleColor) { col -> update { it.copy(titleColor = col) } } },
            )
            AnimatedVisibility(visible = tm.showTitle) {
                InlineTextSetting(
                    label = "Title text",
                    value = tm.titleText,
                    maxLen = 20,
                    onCommit = { text -> update { it.copy(titleText = text) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "Countdown clock (MM:SS)",
                checked = tm.showTime,
                color = tm.timeColor,
                onCheckedChange = { on -> update { it.copy(showTime = on) } },
                onPickColor = { activity.openColorPicker(tm.timeColor) { col -> update { it.copy(timeColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Progress indicator",
                checked = tm.showProgress,
                color = tm.progressColor,
                onCheckedChange = { on -> update { it.copy(showProgress = on) } },
                onPickColor = { activity.openColorPicker(tm.progressColor) { col -> update { it.copy(progressColor = col) } } },
            )
            AnimatedVisibility(visible = tm.showProgress) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    MiuixPillsRow(
                        label = "Progress style",
                        options = listOf("Bar", "Ring"),
                        selectedIndex = if (tm.progressStyle == TimerWidgetConfig.PROGRESS_RING) 1 else 0,
                        onSelect = { idx ->
                            val style = if (idx == 1) TimerWidgetConfig.PROGRESS_RING else TimerWidgetConfig.PROGRESS_BAR
                            update { it.copy(progressStyle = style) }
                        },
                    )
                    MiuixColorRow(
                        title = "Progress track color",
                        color = tm.trackColor,
                        onClick = { activity.openColorPicker(tm.trackColor) { col -> update { it.copy(trackColor = col) } } },
                    )
                }
            }
            MiuixSwitchWithColorRow(
                title = "Play / Pause & Reset buttons",
                checked = tm.showControls,
                color = tm.controlsColor,
                onCheckedChange = { on -> update { it.copy(showControls = on) } },
                onPickColor = { activity.openColorPicker(tm.controlsColor) { col -> update { it.copy(controlsColor = col) } } },
            )
            AnimatedVisibility(visible = !tm.showControls) {
                MiuixSwitchRow(
                    title = "Tap card to toggle",
                    summary = "Allow starting & pausing by tapping anywhere on the widget",
                    checked = tm.tapToToggle,
                    onCheckedChange = { on -> update { it.copy(tapToToggle = on) } },
                )
            }
            MiuixSwitchWithColorRow(
                title = "State badge",
                summary = "Shows Ready, Running, Paused, or Done",
                checked = tm.showStatus,
                color = tm.statusColor,
                onCheckedChange = { on -> update { it.copy(showStatus = on) } },
                onPickColor = { activity.openColorPicker(tm.statusColor) { col -> update { it.copy(statusColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Estimated end time",
                checked = tm.showEndTime,
                color = tm.endTimeColor,
                onCheckedChange = { on -> update { it.copy(showEndTime = on) } },
                onPickColor = { activity.openColorPicker(tm.endTimeColor) { col -> update { it.copy(endTimeColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Completion percentage",
                checked = tm.showPercent,
                color = tm.percentColor,
                onCheckedChange = { on -> update { it.copy(showPercent = on) } },
                onPickColor = { activity.openColorPicker(tm.percentColor) { col -> update { it.copy(percentColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Completed sessions count",
                checked = tm.showSessions,
                color = tm.sessionsColor,
                onCheckedChange = { on -> update { it.copy(showSessions = on) } },
                onPickColor = { activity.openColorPicker(tm.sessionsColor) { col -> update { it.copy(sessionsColor = col) } } },
            )
            MiuixSwitchWithColorRow(
                title = "Goal duration badge",
                checked = tm.showGoalBadge,
                color = tm.goalColor,
                onCheckedChange = { on -> update { it.copy(showGoalBadge = on) } },
                onPickColor = { activity.openColorPicker(tm.goalColor) { col -> update { it.copy(goalColor = col) } } },
            )
        }
    }
}

@Composable
private fun WidgetConfigurableCard(
    activity: MainActivity,
    id: WidgetId,
    title: String,
    summary: String,
    enabled: Boolean,
    frame: WidgetFrame,
    defaultFrame: WidgetFrame,
    widgets: WidgetsConfig,
    onToggle: (Boolean) -> Unit,
    onFrameCommit: ((WidgetFrame) -> WidgetFrame) -> Unit,
    onFramePreview: ((WidgetFrame) -> WidgetFrame) -> Unit,
    elementsContent: @Composable ColumnScope.() -> Unit,
) {
    val screen = activity.uiConfigState.value.activeMainScreen
    val inactive = (id == WidgetId.WEATHER && screen == PanelConfig.MAIN_SCREEN_WEATHER) ||
        (id == WidgetId.FITNESS && screen == PanelConfig.MAIN_SCREEN_MI_FITNESS)
    val active = enabled && !inactive
    val expanded = active && activity.uiExpandedWidgetId.value == id
    var prevActive by remember { mutableStateOf(active) }
    LaunchedEffect(active) {
        if (prevActive && !active && activity.uiExpandedWidgetId.value == id) {
            activity.uiExpandedWidgetId.value = null
        }
        prevActive = active
    }
    MiuixSectionCard(title = title) {
        if (inactive) {
            Text(text = summary, modifier = Modifier.padding(16.dp))
        } else MiuixSwitchRow(
            title = "Enable widget",
            summary = summary,
            checked = active,
            onCheckedChange = { on ->
                onToggle(on)
                if (on) {
                    activity.uiExpandedWidgetId.value = id
                    activity.uiWidgetSectionTab.value = 0
                } else if (activity.uiExpandedWidgetId.value == id) {
                    activity.uiExpandedWidgetId.value = null
                }
            },
        )
        AnimatedVisibility(
            visible = active,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                val secondTabLabel = when {
                    widgets.showBoxes && !widgets.fullscreen -> "Card & position"
                    widgets.showBoxes -> "Card & scale"
                    !widgets.fullscreen -> "Layout & position"
                    else -> "Scale & AOD"
                }
                MiuixArrowRow(
                    title = if (expanded) "Hide options" else "Customize widget",
                    summary = if (expanded) "Tap to collapse" else "Data fields, colors, scale & layout",
                    onClick = {
                        if (expanded) {
                            activity.uiExpandedWidgetId.value = null
                        } else {
                            activity.uiExpandedWidgetId.value = id
                            activity.uiWidgetSectionTab.value = 0
                            focusWidgetInPreview(activity, widgets, id)
                        }
                    },
                )
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        val defaultFontLabel = if (id == WidgetId.WEATHER) {
                            "Default (Xiaomi / global widget font)"
                        } else {
                            val gName = activity.uiConfigState.value.widgets.font?.name
                                ?: activity.uiConfigState.value.font?.name
                                ?: "Theme default"
                            "Match global ($gName)"
                        }
                        MiuixArrowRow(
                            title = "Widget text font",
                            summary = frame.font?.name ?: defaultFontLabel,
                            onClick = { activity.openWidgetFontPickerPub(id) },
                        )
                        MiuixPillsRow(
                            label = "Section",
                            options = listOf("Elements & colors", secondTabLabel),
                            selectedIndex = activity.uiWidgetSectionTab.value.coerceIn(0, 1),
                            onSelect = { idx -> activity.uiWidgetSectionTab.value = idx },
                        )
                        if (activity.uiWidgetSectionTab.value == 0) {
                            elementsContent()
                        } else {
                            WidgetFrameEditor(
                                activity = activity,
                                frame = frame,
                                defaultFrame = defaultFrame,
                                fullscreen = widgets.fullscreen,
                                showBoxes = widgets.showBoxes,
                                onCommit = onFrameCommit,
                                onPreview = onFramePreview,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetFrameEditor(
    activity: MainActivity,
    frame: WidgetFrame,
    defaultFrame: WidgetFrame,
    fullscreen: Boolean,
    showBoxes: Boolean,
    onCommit: ((WidgetFrame) -> WidgetFrame) -> Unit,
    onPreview: ((WidgetFrame) -> WidgetFrame) -> Unit,
) {
    if (!fullscreen) {
        WidgetGroupLabel("Placement & sizing")
        val slotIdx = WIDGET_SLOTS.indexOf(frame.slot).coerceAtLeast(0)
        MiuixArrowRow(
            title = "Widget position",
            summary = slotLabel(frame.slot),
            onClick = {
                activity.activeDialog.value = ActiveDialog.ChoicePicker(
                    title = "Widget position",
                    options = WIDGET_SLOT_LABELS,
                    selected = slotIdx,
                    onSelect = { idx ->
                        val chosen = WIDGET_SLOTS.getOrElse(idx) { WidgetSlot.AUTO }
                        onCommit { it.copy(slot = chosen) }
                    },
                )
            },
        )
    } else {
        WidgetGroupLabel("Sizing")
    }
    MiuixSliderRow(
        label = "Content scale",
        valueText = { v -> "${(v * 100f).roundToInt()}%" },
        value = frame.scale,
        range = 0.75f..1.35f,
        isModified = kotlin.math.abs(frame.scale - defaultFrame.scale) > 0.01f,
        onReset = { onCommit { it.copy(scale = defaultFrame.scale) } },
        onPreviewChange = { v -> onPreview { it.copy(scale = v) } },
        onChangeFinished = { v -> onCommit { it.copy(scale = v) } },
    )
    if (!fullscreen) {
        MiuixSliderRow(
            label = "Padding",
            valueText = { v -> "${v.roundToInt()} px" },
            value = frame.padding,
            range = 6f..24f,
            isModified = kotlin.math.abs(frame.padding - defaultFrame.padding) > 0.5f,
            onReset = { onCommit { it.copy(padding = defaultFrame.padding) } },
            onPreviewChange = { v -> onPreview { it.copy(padding = v) } },
            onChangeFinished = { v -> onCommit { it.copy(padding = v) } },
        )
    }
    if (showBoxes) {
        WidgetGroupLabel("Card frame")
        val styleIdx = WIDGET_STYLES.indexOf(frame.style).coerceAtLeast(0)
        MiuixPillsRow(
            label = "Card style",
            options = WIDGET_STYLE_LABELS,
            selectedIndex = styleIdx,
            onSelect = { idx -> onCommit { it.copy(style = WIDGET_STYLES[idx]) } },
        )
        AnimatedVisibility(visible = frame.style != WidgetStyle.MINIMAL) {
            Column(modifier = Modifier.fillMaxWidth()) {
                MiuixSliderRow(
                    label = "Corner radius",
                    valueText = { v -> "${v.roundToInt()} px" },
                    value = frame.cornerRadius,
                    range = 4f..36f,
                    isModified = kotlin.math.abs(frame.cornerRadius - defaultFrame.cornerRadius) > 0.5f,
                    onReset = { onCommit { it.copy(cornerRadius = defaultFrame.cornerRadius) } },
                    onPreviewChange = { v -> onPreview { it.copy(cornerRadius = v) } },
                    onChangeFinished = { v -> onCommit { it.copy(cornerRadius = v) } },
                )
                if (frame.style != WidgetStyle.GLASS) {
                    MiuixColorRow(
                        title = "Card background tint",
                        color = frame.cardColor,
                        onClick = { activity.openColorPicker(frame.cardColor) { col -> onCommit { it.copy(cardColor = col) } } },
                    )
                    MiuixSliderRow(
                        label = "Background opacity",
                        valueText = { v -> "${(v * 100f).roundToInt()}%" },
                        value = frame.cardAlpha,
                        range = 0f..1f,
                        isModified = kotlin.math.abs(frame.cardAlpha - defaultFrame.cardAlpha) > 0.02f,
                        onReset = { onCommit { it.copy(cardAlpha = defaultFrame.cardAlpha) } },
                        onPreviewChange = { v -> onPreview { it.copy(cardAlpha = v) } },
                        onChangeFinished = { v -> onCommit { it.copy(cardAlpha = v) } },
                    )
                }
                MiuixSwitchWithColorRow(
                    title = "Card border outline",
                    checked = frame.borderOn,
                    color = frame.borderColor,
                    onCheckedChange = { on -> onCommit { it.copy(borderOn = on) } },
                    onPickColor = { activity.openColorPicker(frame.borderColor) { col -> onCommit { it.copy(borderColor = col) } } },
                )
            }
        }
    }
    WidgetGroupLabel("Always-On Display")
    MiuixSwitchRow(
        title = "Keep visible in Always-On Display",
        summary = "Stay visible while display dims to AOD",
        checked = frame.showOnAod,
        onCheckedChange = { on -> onCommit { it.copy(showOnAod = on) } },
    )
}

@Composable
private fun WidgetGroupLabel(title: String) {
    Text(
        text = title.uppercase(),
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = MiuixTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
    )
}

@Composable
private fun WidgetOrderBubbleList(
    widgets: WidgetsConfig,
    onCommitOrder: (List<WidgetId>) -> Unit,
) {
    val persisted = WidgetLayout.orderedIds(widgets)
    val dark = isSystemInDarkTheme()
    val rowHeight = 56.dp
    val rowGap = 8.dp
    val rowStep = rowHeight + rowGap
    val rowStepPx = with(LocalDensity.current) { rowStep.toPx() }
    val totalHeight = (rowStep * persisted.size - rowGap).coerceAtLeast(rowHeight)

    var localOrder by remember { mutableStateOf(persisted) }
    var orderVersion by remember { mutableIntStateOf(0) }
    var committedVersion by remember { mutableIntStateOf(0) }
    var lastCommittedOrder by remember { mutableStateOf<List<WidgetId>?>(null) }
    var lastTapMs by remember { mutableLongStateOf(0L) }
    val perWidgetLastTap = remember { mutableStateMapOf<WidgetId, Long>() }
    val movePriority = remember { mutableStateMapOf<WidgetId, Long>() }
    var seqCounter by remember { mutableLongStateOf(0L) }
    val latestOrder by rememberUpdatedState(localOrder)
    val latestCommit by rememberUpdatedState(onCommitOrder)

    LaunchedEffect(persisted) {
        if (orderVersion == committedVersion && persisted != lastCommittedOrder && persisted != localOrder) {
            localOrder = persisted
        }
    }
    LaunchedEffect(orderVersion) {
        if (orderVersion > committedVersion) {
            // Wait until the crossing animation settles so writeConfig/IPC never stutters mid-glide.
            delay(260)
            committedVersion = orderVersion
            val committed = latestOrder
            lastCommittedOrder = committed
            latestCommit(committed)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (orderVersion > committedVersion) {
                committedVersion = orderVersion
                val committed = latestOrder
                lastCommittedOrder = committed
                latestCommit(committed)
            }
        }
    }
    LaunchedEffect(lastTapMs) {
        if (lastTapMs > 0L) {
            delay(360)
            if (SystemClock.uptimeMillis() - lastTapMs >= 340L) {
                movePriority.clear()
            }
        }
    }

    fun tryMove(id: WidgetId, delta: Int) {
        val now = SystemClock.uptimeMillis()
        val prevForWidget = perWidgetLastTap[id] ?: 0L
        // Prevent rapid accidental double-taps on the SAME widget while keeping OTHER widgets instant.
        if (now - prevForWidget < 320L) return
        val from = localOrder.indexOf(id)
        val to = from + delta
        if (from < 0 || to !in localOrder.indices) return
        perWidgetLastTap[id] = now
        lastTapMs = now
        movePriority[id] = ++seqCounter
        val next = localOrder.toMutableList()
        next.removeAt(from)
        next.add(to, id)
        localOrder = next
        orderVersion++
    }

    // Dark black bubble track matching the clock style selector inside the Gray 2 section card.
    val bubbleBg = if (dark) Color(0xFF121215) else Color(0xFFECEEF3)
    val borderCol = if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)
    val shape = remember { RoundedCornerShape(16.dp) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 14.dp)
            .height(totalHeight),
    ) {
        WidgetId.entries.forEach { id ->
            key(id) {
                val index = localOrder.indexOf(id).coerceAtLeast(0)
                val seq = movePriority[id] ?: 0L
                val yOffsetPx by animateFloatAsState(
                    targetValue = rowStepPx * index,
                    animationSpec = spring(
                        dampingRatio = 0.88f,
                        stiffness = 620f,
                    ),
                    label = "widgetOrderYPx",
                )
                val enabled = when (id) {
                    WidgetId.CHARGING -> widgets.charging.frame.enabled
                    WidgetId.WEATHER -> widgets.weather.frame.enabled
                    WidgetId.CLOCK_TIMER -> widgets.clockTimer.frame.enabled
                    WidgetId.SYSTEM -> widgets.system.frame.enabled
                    WidgetId.TIMER -> widgets.timer.frame.enabled
                    WidgetId.NOTE -> widgets.note.frame.enabled
                    WidgetId.FITNESS -> widgets.fitness.frame.enabled
                }
                Row(
                    modifier = Modifier
                        .graphicsLayer { translationY = yOffsetPx }
                        .zIndex(if (seq > 0L) 1f + (seq % 1000L) * 0.001f else 0f)
                        .fillMaxWidth()
                        .height(rowHeight)
                        .clip(shape)
                        .background(bubbleBg)
                        .border(1.dp, borderCol, shape)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(
                                if (enabled) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                                else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.12f),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        var shownRank by remember { mutableIntStateOf(index + 1) }
                        val targetRank = index + 1
                        val rankAlpha = remember { Animatable(1f) }
                        LaunchedEffect(targetRank) {
                            if (shownRank != targetRank) {
                                rankAlpha.animateTo(0f, tween(durationMillis = 70))
                                shownRank = targetRank
                            }
                            if (rankAlpha.value < 1f) {
                                rankAlpha.animateTo(1f, tween(durationMillis = 90))
                            }
                        }
                        Text(
                            text = "$shownRank",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (enabled) MiuixTheme.colorScheme.primary
                            else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.graphicsLayer { alpha = rankAlpha.value },
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = widgetDisplayName(id),
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                        Text(
                            text = if (enabled) "Shown in widgets" else "Hidden (disabled)",
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                    WidgetMoveArrowButton(
                        up = true,
                        enabled = index > 0,
                        dark = dark,
                        onClick = { tryMove(id, -1) },
                    )
                    WidgetMoveArrowButton(
                        up = false,
                        enabled = index < localOrder.lastIndex,
                        dark = dark,
                        onClick = { tryMove(id, 1) },
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetMoveArrowButton(
    up: Boolean,
    enabled: Boolean,
    dark: Boolean,
    onClick: () -> Unit,
) {
    val bg by animateColorAsState(
        targetValue = if (enabled) {
            if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.07f)
        } else {
            if (dark) Color.White.copy(alpha = 0.04f) else Color.Black.copy(alpha = 0.04f)
        },
        animationSpec = tween(durationMillis = 200),
        label = "widgetArrowBg",
    )
    val fg by animateColorAsState(
        targetValue = if (enabled) {
            MiuixTheme.colorScheme.onSurface
        } else {
            MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.35f)
        },
        animationSpec = tween(durationMillis = 200),
        label = "widgetArrowFg",
    )
    val xMorph by animateFloatAsState(
        targetValue = if (!enabled) 1f else 0f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "widgetArrowXMorph",
    )
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(14.dp)) {
            val w = size.width
            val h = size.height
            val strokeW = lerpFloat(2.0.dp.toPx(), 1.85.dp.toPx(), xMorph)
            val t = xMorph
            val aStartX: Float
            val aStartY: Float
            val aEndX: Float
            val aEndY: Float
            val bStartX: Float
            val bStartY: Float
            val bEndX: Float
            val bEndY: Float
            if (up) {
                aStartX = lerpFloat(0.20f, 0.27f, t) * w
                aStartY = lerpFloat(0.64f, 0.73f, t) * h
                aEndX = lerpFloat(0.50f, 0.73f, t) * w
                aEndY = lerpFloat(0.31f, 0.27f, t) * h
                bStartX = lerpFloat(0.80f, 0.73f, t) * w
                bStartY = lerpFloat(0.64f, 0.73f, t) * h
                bEndX = lerpFloat(0.50f, 0.27f, t) * w
                bEndY = lerpFloat(0.31f, 0.27f, t) * h
            } else {
                aStartX = lerpFloat(0.20f, 0.27f, t) * w
                aStartY = lerpFloat(0.36f, 0.27f, t) * h
                aEndX = lerpFloat(0.50f, 0.73f, t) * w
                aEndY = lerpFloat(0.69f, 0.73f, t) * h
                bStartX = lerpFloat(0.80f, 0.73f, t) * w
                bStartY = lerpFloat(0.36f, 0.27f, t) * h
                bEndX = lerpFloat(0.50f, 0.27f, t) * w
                bEndY = lerpFloat(0.69f, 0.73f, t) * h
            }
            drawLine(
                color = fg,
                start = Offset(aStartX, aStartY),
                end = Offset(aEndX, aEndY),
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = fg,
                start = Offset(bStartX, bStartY),
                end = Offset(bEndX, bEndY),
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun InlineTextSetting(
    label: String,
    value: String,
    maxLen: Int,
    onCommit: (String) -> Unit,
) {
    var draft by remember { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    val latestValue = rememberUpdatedState(value)
    val latestCommit = rememberUpdatedState(onCommit)
    LaunchedEffect(value, focused) {
        if (!focused && value != draft) draft = value
    }
    fun flushPending() {
        val text = pending ?: return
        pending = null
        if (text != latestValue.value) latestCommit.value(text)
    }
    LaunchedEffect(pending) {
        val text = pending ?: return@LaunchedEffect
        delay(250)
        if (pending == text) {
            pending = null
            if (text != latestValue.value) latestCommit.value(text)
        }
    }
    DisposableEffect(Unit) {
        onDispose { flushPending() }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        TextField(
            value = draft,
            onValueChange = { typed ->
                val clean = typed.take(maxLen)
                draft = clean
                pending = clean
            },
            label = label,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { state ->
                    val wasFocused = focused
                    focused = state.isFocused
                    if (wasFocused && !state.isFocused) flushPending()
                },
        )
    }
}
