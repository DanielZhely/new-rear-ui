package com.newrearui.launcher.rear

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RearWidgetsTest {

    @Test fun `small battery currents and unavailable sensors keep correct units`() {
        assertEquals(0, WidgetFormatters.currentMilliAmps(Int.MIN_VALUE))
        assertEquals(4, WidgetFormatters.currentMilliAmps(-4000))
        assertEquals(2750, WidgetFormatters.currentMilliAmps(2_750_000))
        assertEquals("--", WidgetFormatters.formatBatteryTemp(Float.NaN, "F", true))
    }

    @Test fun `forecast hours follow the selected clock format`() {
        assertEquals("12am", WidgetFormatters.forecastHour("00:00", false))
        assertEquals("12pm", WidgetFormatters.forecastHour("12:00", false))
        assertEquals("1:30pm", WidgetFormatters.forecastHour("13:30", false))
        assertEquals("13:00", WidgetFormatters.forecastHour("13:00", true))
        assertEquals("--", WidgetFormatters.forecastHour("--", false))
    }

    @Test fun `changing a timer duration preserves time spent before and after pause`() {
        val timer = WidgetTimerRuntime()
        val cfg = TimerWidgetConfig(durationMinutes = 10)
        timer.toggle(0L, cfg)
        timer.toggle(60_000L, cfg)
        val shorter = cfg.copy(durationMinutes = 5)
        assertEquals(240_000L, timer.remainingMs(90_000L, shorter))
        timer.toggle(90_000L, shorter)
        assertEquals(480_000L, timer.remainingMs(150_000L, cfg))
    }

    @Test fun `a delayed pause at expiry counts once and does not restart`() {
        val timer = WidgetTimerRuntime()
        val cfg = TimerWidgetConfig(durationMinutes = 1)
        timer.toggle(0L, cfg)
        timer.toggle(61_000L, cfg)
        assertFalse(timer.running)
        assertEquals("Done", timer.statusLabel(62_000L, cfg))
        assertEquals(1, timer.completedSessions)
        assertEquals(120_000L, timer.remainingMs(63_000L, cfg.copy(durationMinutes = 2)))
    }

    @Test fun `widgets config round-trips cleanly and clamps out-of-range fields`() {
        val raw = PanelConfig(
            widgets = WidgetsConfig(
                charging = ChargingWidgetConfig(
                    frame = WidgetFrame(
                        enabled = true,
                        slot = WidgetSlot.BOTTOM_RIGHT,
                        style = WidgetStyle.SOLID,
                        scale = 4.0f,
                        cornerRadius = 99f,
                        cardAlpha = -0.5f,
                        padding = 2f,
                    ),
                    layout = "INVALID",
                    currentUnit = "A",
                    voltageUnit = "mV",
                    tempUnit = "F",
                ),
                timer = TimerWidgetConfig(
                    frame = WidgetFrame(enabled = true),
                    durationMinutes = 999,
                    progressStyle = "UNKNOWN",
                ),
                note = NoteWidgetConfig(
                    frame = WidgetFrame(enabled = true),
                    headline = "A".repeat(80),
                    targetDateIso = "2027-01-15",
                ),
            ),
        )
        val decoded = PanelConfig.decode(PanelConfig.encode(raw))
        val ch = decoded.widgets.charging
        assertTrue(ch.frame.enabled)
        assertEquals(WidgetSlot.BOTTOM_RIGHT, ch.frame.slot)
        assertEquals(WidgetStyle.SOLID, ch.frame.style)
        assertEquals(1.35f, ch.frame.scale, 0.001f)
        assertEquals(36f, ch.frame.cornerRadius, 0.001f)
        assertEquals(0f, ch.frame.cardAlpha, 0.001f)
        assertEquals(6f, ch.frame.padding, 0.001f)
        assertEquals(ChargingWidgetConfig.LAYOUT_GRID, ch.layout)
        assertEquals("A", ch.currentUnit)
        assertEquals("mV", ch.voltageUnit)
        assertEquals("F", ch.tempUnit)
        assertEquals(180, decoded.widgets.timer.durationMinutes)
        assertEquals(TimerWidgetConfig.PROGRESS_BAR, decoded.widgets.timer.progressStyle)
        assertEquals(36, decoded.widgets.note.headline.length)
        assertEquals("2027-01-15", decoded.widgets.note.targetDateIso)
    }

    @Test fun `legacy json without widgets key keeps all 5 widgets safely off`() {
        val decoded = PanelConfig.decode("""{"title":"LEGACY","showClock":true}""")
        assertFalse(decoded.widgets.anyEnabled())
    }

    @Test fun `auto placement gives all 5 widgets non-overlapping in-bounds slots`() {
        val allOn = WidgetsConfig(
            charging = ChargingWidgetConfig(frame = WidgetFrame(enabled = true, slot = WidgetSlot.AUTO)),
            weather = WeatherWidgetConfig(frame = WidgetFrame(enabled = true, slot = WidgetSlot.AUTO)),
            system = SystemWidgetConfig(frame = WidgetFrame(enabled = true, slot = WidgetSlot.AUTO)),
            timer = TimerWidgetConfig(frame = WidgetFrame(enabled = true, slot = WidgetSlot.AUTO)),
            note = NoteWidgetConfig(frame = WidgetFrame(enabled = true, slot = WidgetSlot.AUTO)),
        )
        for (analog in listOf(false, true)) {
            val boxes = WidgetLayout.resolveSlots(allOn, chargingPlugged = true, analogClock = analog)
            assertEquals(5, boxes.size)
            for (b in boxes) {
                assertTrue(b.left >= WidgetLayout.SAFE_LEFT)
                assertTrue(b.right <= WidgetLayout.SAFE_RIGHT)
                assertTrue(b.top >= WidgetLayout.SAFE_TOP)
                assertTrue(b.bottom <= WidgetLayout.SAFE_BOTTOM)
            }
            for (i in boxes.indices) {
                for (j in i + 1 until boxes.size) {
                    val a = boxes[i]
                    val b = boxes[j]
                    val overlaps = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
                    assertFalse("Boxes ${a.id} (${a.slot}) and ${b.id} (${b.slot}) overlapped", overlaps)
                }
            }
        }
    }

    @Test fun `charging widget respects onlyWhileCharging flag`() {
        val cfg = WidgetsConfig(
            charging = ChargingWidgetConfig(
                frame = WidgetFrame(enabled = true),
                onlyWhileCharging = true,
            ),
        )
        assertTrue(WidgetLayout.resolveSlots(cfg, chargingPlugged = false, analogClock = false).isEmpty())
        assertEquals(1, WidgetLayout.resolveSlots(cfg, chargingPlugged = true, analogClock = false).size)
    }

    @Test fun `explicit top center prevents auto widget from overlapping top left`() {
        val cfg = WidgetsConfig(
            note = NoteWidgetConfig(frame = WidgetFrame(enabled = true, slot = WidgetSlot.TOP_CENTER)),
            weather = WeatherWidgetConfig(frame = WidgetFrame(enabled = true, slot = WidgetSlot.AUTO)),
        )
        val boxes = WidgetLayout.resolveSlots(cfg, chargingPlugged = true, analogClock = false)
        assertEquals(2, boxes.size)
        val noteBox = boxes.first { it.id == WidgetId.NOTE }
        val weatherBox = boxes.first { it.id == WidgetId.WEATHER }
        assertEquals(WidgetSlot.TOP_CENTER, noteBox.slot)
        assertFalse(weatherBox.slot == WidgetSlot.TOP_LEFT || weatherBox.slot == WidgetSlot.TOP_RIGHT || weatherBox.slot == WidgetSlot.TOP_CENTER)
    }

    @Test fun `formatters handle charging units, weather decimals, countdown dates and uptime`() {
        assertEquals("33.5 W", WidgetFormatters.formatWatts(33.5f, plugged = true))
        assertEquals("Idle", WidgetFormatters.formatWatts(0f, plugged = false))
        assertEquals("2750 mA", WidgetFormatters.formatCurrent(-2750, "mA"))
        assertEquals("2.75 A", WidgetFormatters.formatCurrent(-2750, "A"))
        assertEquals("8.95 V", WidgetFormatters.formatVoltage(8950, "V"))
        assertEquals("8950 mV", WidgetFormatters.formatVoltage(8950, "mV"))
        assertEquals("32.4°C", WidgetFormatters.formatBatteryTemp(32.4f, "C", globalFahrenheit = true))
        assertEquals("90°F", WidgetFormatters.formatBatteryTemp(32.4f, "F", globalFahrenheit = false))
        assertEquals("21.5°C", WidgetFormatters.formatWeatherTemp(21.5f, "AUTO", globalFahrenheit = false, decimals = true))
        assertEquals("05:00", WidgetFormatters.formatClockCountdown(300_000L))
        assertEquals("1:05:00", WidgetFormatters.formatClockCountdown(3_900_000L))
        assertEquals("1d 2h", WidgetFormatters.formatUptime((26 * 60) * 60_000L))

        val baseDay = LocalDate.of(2026, 12, 14)
        assertEquals("Today!", WidgetFormatters.formatTargetCountdown("2026-12-14", baseDay))
        assertEquals("Tomorrow", WidgetFormatters.formatTargetCountdown("2026-12-15", baseDay))
        assertEquals("17d left", WidgetFormatters.formatTargetCountdown("2026-12-31", baseDay))
        assertEquals("2d ago", WidgetFormatters.formatTargetCountdown("2026-12-12", baseDay))
        assertNull(WidgetFormatters.formatTargetCountdown("invalid", baseDay))
    }

    @Test fun `timer runtime toggles, counts down, pauses, finishes, and resets`() {
        val cfg = TimerWidgetConfig(durationMinutes = 10)
        val runtime = WidgetTimerRuntime()
        assertEquals("Ready", runtime.statusLabel(1000L, cfg))
        assertEquals(600_000L, runtime.remainingMs(1000L, cfg))

        runtime.toggle(1000L, cfg)
        assertTrue(runtime.running)
        assertEquals("Running", runtime.statusLabel(61_000L, cfg))
        assertEquals(540_000L, runtime.remainingMs(61_000L, cfg))

        runtime.toggle(61_000L, cfg)
        assertFalse(runtime.running)
        assertEquals("Paused", runtime.statusLabel(120_000L, cfg))
        assertEquals(540_000L, runtime.remainingMs(120_000L, cfg))

        runtime.toggle(120_000L, cfg)
        assertEquals(0L, runtime.remainingMs(700_000L, cfg))
        assertFalse(runtime.running)
        assertEquals("Done", runtime.statusLabel(700_000L, cfg))

        runtime.reset(cfg)
        assertFalse(runtime.running)
        assertEquals("Ready", runtime.statusLabel(800_000L, cfg))
        assertEquals(600_000L, runtime.remainingMs(800_000L, cfg))
    }

    @Test fun `fullscreen mode config round-trips and arranges 1 to 5 widgets without overlap`() {
        val cfg = PanelConfig(
            widgets = WidgetsConfig(
                fullscreen = true,
                fullscreenBgColor = 0xFF1A2233.toInt(),
                charging = ChargingWidgetConfig(frame = WidgetFrame(enabled = true)),
                weather = WeatherWidgetConfig(frame = WidgetFrame(enabled = true)),
                system = SystemWidgetConfig(frame = WidgetFrame(enabled = true)),
                timer = TimerWidgetConfig(frame = WidgetFrame(enabled = true)),
                note = NoteWidgetConfig(frame = WidgetFrame(enabled = true)),
            ),
        )
        val decoded = PanelConfig.decode(PanelConfig.encode(cfg))
        assertTrue(decoded.widgets.fullscreen)
        assertTrue(decoded.widgets.fullscreenCarousel)
        assertFalse(decoded.widgets.showBoxes)
        assertTrue(decoded.widgets.fullscreenWeatherBg)
        assertEquals(WeatherWidgetConfig.LAYOUT_XIAOMI, decoded.widgets.weather.layout)
        assertEquals(WeatherWidgetConfig.ICON_XIAOMI, decoded.widgets.weather.iconStyle)
        assertEquals(0xFF1A2233.toInt(), decoded.widgets.fullscreenBgColor)

        assertEquals("HyperCharge", WidgetFormatters.formatSpeedTier(60f, true))
        assertEquals("~45m left", WidgetFormatters.formatEta(45, true, 50))
        assertEquals("14 km/h", WidgetFormatters.formatWind(14f, "KMH"))
        assertEquals("9 mph", WidgetFormatters.formatWind(14f, "MPH"))

        val hero = WidgetLayout.carouselHeroBox(WidgetId.WEATHER, decoded.widgets.weather.frame, hasMultiple = true)
        assertTrue(hero.width >= 480f)
        assertTrue(hero.height >= 400f)
        assertEquals(600f, hero.centerX, 0.01f)

        val boxes = WidgetLayout.resolveFullscreenSlots(decoded.widgets, chargingPlugged = true)
        assertEquals(5, boxes.size)
        for (i in boxes.indices) {
            assertTrue(boxes[i].left >= WidgetLayout.SAFE_LEFT)
            assertTrue(boxes[i].right <= WidgetLayout.SAFE_RIGHT)
            assertTrue(boxes[i].top >= WidgetLayout.SAFE_TOP)
            assertTrue(boxes[i].bottom <= WidgetLayout.SAFE_BOTTOM)
            for (j in i + 1 until boxes.size) {
                val a = boxes[i]
                val b = boxes[j]
                val overlaps = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
                assertFalse("Fullscreen boxes ${a.id} and ${b.id} overlapped", overlaps)
            }
        }

        // All 6 widgets enabled in All-Together fullscreen grid must place cleanly in 3x2 without overflow/overlap.
        val allSix = decoded.widgets.copy(
            fitness = com.newrearui.launcher.data.FitnessWidgetConfig(frame = WidgetFrame(enabled = true)),
        )
        val sixBoxes = WidgetLayout.resolveFullscreenSlots(allSix, chargingPlugged = true)
        assertEquals(6, sixBoxes.size)
        assertEquals(600f, (sixBoxes.minOf { it.left } + sixBoxes.maxOf { it.right }) * 0.5f, 0.01f)
        for (i in sixBoxes.indices) {
            for (j in i + 1 until sixBoxes.size) {
                val a = sixBoxes[i]
                val b = sixBoxes[j]
                val overlaps = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
                assertFalse("All-6 fullscreen boxes ${a.id} and ${b.id} overlapped", overlaps)
            }
        }

        // Left & right rail slots sit symmetrically around the usable area center (600f).
        val leftRail = WidgetLayout.slotBounds(WidgetId.SYSTEM, WidgetSlot.LEFT_RAIL, 1f)
        val rightRail = WidgetLayout.slotBounds(WidgetId.TIMER, WidgetSlot.RIGHT_RAIL, 1f)
        assertEquals(leftRail.width, rightRail.width, 0.01f)
        assertEquals(600f, (leftRail.left + rightRail.right) * 0.5f, 0.01f)
    }

    @Test fun `widget font, top clearance, dynamic glass tint, and flagship parallel springs work cleanly`() {
        val wFont = com.newrearui.launcher.data.PanelFont("CustomWidget", bundled = "departure")
        val cfg = PanelConfig(widgets = WidgetsConfig(font = wFont))
        val decoded = PanelConfig.decode(PanelConfig.encode(cfg))
        assertEquals(wFont, decoded.widgets.font)

        assertEquals("~2h", WidgetFormatters.formatEta(120, plugged = true, percent = 50))
        assertEquals("~2h 15m", WidgetFormatters.formatEta(135, plugged = true, percent = 50))

        val cleared = WidgetLayout.slotBounds(WidgetId.WEATHER, WidgetSlot.TOP_LEFT, 1f, topClearance = 60f)
        assertTrue(cleared.top >= 60f)

        // Dynamic glass surface tint stays visible over dark, mid, and bright backdrops.
        val midTint = SheetTint.surfaceOf(glass = true, style = null, local = 0.5f, mean = 0.5f)
        assertTrue((midTint ushr 24) > 0)

        // PhysicsSpring conserves momentum and settles smoothly to target.
        val sp = PhysicsSpring(stiffness = 380f, dampingRatio = 0.86f)
        sp.snap(0f, 0L)
        sp.retarget(100f, 0L, addVelocity = 200f)
        var t = 0L
        repeat(60) {
            t += 16L
            sp.step(t)
        }
        assertEquals(100f, sp.value, 0.5f)

        // SheetMotion.interactiveAt unlocks mid-flight taps once past 35% open.
        val motion = SheetMotion()
        motion.settle(PortalSheet.OPEN, 0L)
        assertTrue(motion.interactiveAt(140L) != null)
    }
    @Test fun `legacy clock widgets migrate to the drawer without losing enabled cards`() {
        val config = PanelConfig(widgets = WidgetsConfig(
            fullscreen = false,
            fullscreenCarousel = false,
            weather = WeatherWidgetConfig(frame = WidgetFrame(enabled = true)),
        ))
        val loaded = PanelConfig.decode(PanelConfig.encode(config))
        assertTrue(loaded.widgets.fullscreen)
        assertTrue(loaded.effectiveWidgets.fullscreen)
        assertFalse(loaded.widgets.fullscreenCarousel)
        assertTrue(loaded.widgets.weather.frame.enabled)
    }

    @Test fun `matching main screen suppresses only its widget and preserves saved enablement`() {
        val saved = WidgetsConfig(
            weather = WeatherWidgetConfig(frame = WidgetFrame(enabled = true)),
            fitness = com.newrearui.launcher.data.FitnessWidgetConfig(frame = WidgetFrame(enabled = true)),
            system = SystemWidgetConfig(frame = WidgetFrame(enabled = true)),
        )
        val weather = PanelConfig(widgets = saved, activeMainScreen = PanelConfig.MAIN_SCREEN_WEATHER)
        assertEquals(listOf(WidgetId.FITNESS, WidgetId.SYSTEM), WidgetLayout.visibleIds(weather.effectiveWidgets, false))
        val fitness = weather.copy(activeMainScreen = PanelConfig.MAIN_SCREEN_MI_FITNESS)
        assertEquals(listOf(WidgetId.WEATHER, WidgetId.SYSTEM), WidgetLayout.visibleIds(fitness.effectiveWidgets, false))
        val clock = fitness.copy(activeMainScreen = PanelConfig.MAIN_SCREEN_CLOCK)
        assertEquals(listOf(WidgetId.FITNESS, WidgetId.WEATHER, WidgetId.SYSTEM), WidgetLayout.visibleIds(clock.effectiveWidgets, false))
        val restored = PanelConfig.decode(PanelConfig.encode(weather))
        assertTrue(restored.widgets.weather.frame.enabled)
        assertTrue(restored.widgets.fitness.frame.enabled)
        assertFalse(restored.effectiveWidgets.weather.frame.enabled)
    }



}
