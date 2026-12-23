package com.newrearui.launcher.rear

import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.WidgetFrame
import com.newrearui.launcher.data.WidgetsConfig
import org.junit.Assert.*
import org.junit.Test

class WidgetOrderTest {
    @Test fun savedOrderSurvivesInactiveWidgetAndRoundTrip() {
        val base = WidgetsConfig()
        val ordered = WidgetId.entries.reversed()
        val widgets = base.copy(
            order = ordered.map { it.name },
            weather = base.weather.copy(frame = WidgetFrame(enabled = true)),
            fitness = base.fitness.copy(frame = WidgetFrame(enabled = true)),
        )
        val loaded = PanelConfig.decode(PanelConfig.encode(PanelConfig(widgets = widgets, activeMainScreen = PanelConfig.MAIN_SCREEN_WEATHER)))
        assertEquals(ordered, WidgetLayout.orderedIds(loaded.widgets))
        assertEquals(listOf(WidgetId.FITNESS), WidgetLayout.visibleIds(loaded.effectiveWidgets, false))
        val clock = loaded.copy(activeMainScreen = PanelConfig.MAIN_SCREEN_CLOCK)
        assertEquals(listOf(WidgetId.FITNESS, WidgetId.WEATHER), WidgetLayout.visibleIds(clock.effectiveWidgets, false))
    }

    @Test fun incompleteOrInvalidOrderStillIncludesEachWidgetExactlyOnce() {
        val widgets = WidgetsConfig(order = listOf("FITNESS", "unknown", "FITNESS"), showBoxes = true).sanitized()
        val ids = WidgetLayout.orderedIds(widgets)
        assertEquals(WidgetId.FITNESS, ids.first())
        assertEquals(WidgetId.entries.toSet(), ids.toSet())
        assertEquals(7, ids.size)
        assertFalse(widgets.showBoxes)
    }
}
