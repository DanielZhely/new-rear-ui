package com.newrearui.launcher.data

import com.newrearui.launcher.Panel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class DataFixesRegressionTest {

    @Test fun `rewriteLegacyColors updates formatted color fields without corrupting non-color ints`() {
        val formattedJson = """
            {
              "titleColor": ${0xFFB5BD68.toInt()},
              "weatherLon": -136.0,
              "weatherLat": 45.0,
              "shaderRotation": ${0xFFB5BD68.toInt()},
              "rampColors": [
                ${0xFFB5BD68.toInt()},
                ${0xFF28FF85.toInt()}
              ]
            }
        """.trimIndent()
        val decoded = PanelConfig.decode(formattedJson)
        assertEquals(Panel.Palette.WORK, decoded.titleColor)
        assertEquals(-136.0, decoded.weatherLon!!, 0.0001)
        assertEquals(45.0, decoded.weatherLat!!, 0.0001)
        assertEquals(0xFFB5BD68.toInt(), decoded.shaderRotation)
        assertEquals(listOf(Panel.Palette.WORK, Panel.Palette.WORK), decoded.rampColors)
    }

    @Test fun `sanitized clamps NaN and Infinity floats and preserves activeMainScreen invariant`() {
        val dirty = PanelConfig.DEFAULT.copy(
            enabledMainScreens = listOf(PanelConfig.MAIN_SCREEN_CLOCK, PanelConfig.MAIN_SCREEN_WEATHER),
            activeMainScreen = PanelConfig.MAIN_SCREEN_MI_FITNESS,
            verticalClockX = Float.NaN,
            lockSliderColor = 0xFF3399FF.toInt(),
            bends = BendsConfig(
                scale = Float.POSITIVE_INFINITY,
                frequency = Float.NEGATIVE_INFINITY,
                bandWidth = Float.NaN,
            ),
            ringLayout = RingLayout(cx = 9999, cyFirst = -500, cySecond = 9999, radius = 9999, stroke = -10),
            video = VideoConfig(panX = Float.NaN, easeInMs = -100, easeOutMs = 999_999),
        )
        val clean = dirty.sanitized()
        assertEquals(PanelConfig.MAIN_SCREEN_CLOCK, clean.activeMainScreen)
        assertEquals(0.5f, clean.verticalClockX, 0.0001f)
        assertEquals(0xFF3399FF.toInt(), clean.lockSliderColor)
        assertTrue(clean.bends.scale.isFinite() && clean.bends.frequency.isFinite() && clean.bends.bandWidth.isFinite())
        assertTrue(clean.ringLayout.cx in 1..Panel.WIDTH)
        assertTrue(clean.ringLayout.stroke >= 1)
        assertEquals(0, clean.video.easeInWallMs)
        assertEquals(VideoConfig.MAX_EASE_MS, clean.video.easeOutWallMs)
    }

    @Test fun `StockConfig isWhite masks out alpha channel`() {
        assertTrue(StockConfig(preset = "tint", tint = 0x80FFFFFF.toInt()).isWhite)
        assertFalse(StockConfig(preset = "tint", tint = 0xFFFEFFFF.toInt()).isWhite)
    }

    @Test fun `StatePayload encode handles non-finite weather floats safely`() {
        val nanMain = WeatherReading(
            temperatureC = Float.NaN,
            code = 0,
            isDay = true,
            place = "Test",
            fetchedAt = 1_000L,
        )
        assertNull(StatePayload.decode(StatePayload.encode(PanelState.EMPTY, PanelConfig.DEFAULT, nanMain)).weather)

        val partialDirty = WeatherReading(
            temperatureC = 21f,
            code = 1,
            isDay = true,
            place = "Test",
            fetchedAt = 1_000L,
            highC = Float.POSITIVE_INFINITY,
            lowC = Float.NEGATIVE_INFINITY,
            feelsLikeC = Float.NaN,
            windKmh = Float.POSITIVE_INFINITY,
            hourly = listOf(
                HourlyForecast("12:00", Float.NaN, 0, true),
                HourlyForecast("13:00", 22f, 0, true),
            ),
        )
        val decoded = StatePayload.decode(StatePayload.encode(PanelState.EMPTY, PanelConfig.DEFAULT, partialDirty)).weather!!
        assertEquals(21f, decoded.temperatureC, 0.01f)
        assertNull(decoded.highC)
        assertNull(decoded.lowC)
        assertNull(decoded.feelsLikeC)
        assertNull(decoded.windKmh)
        assertEquals(1, decoded.hourly.size)
        assertEquals("13:00", decoded.hourly.first().hourLabel)
    }

    @Test fun `UpgradeIdentity previousListener matches shortened component names`() {
        val pkg = "com.newrearui.launcher"
        val shortComp = "$pkg/.service.NotificationRelay"
        val fullComp = "$pkg/com.newrearui.launcher.service.NotificationRelay"
        val oldComp = "$pkg/.old.NotificationRelay"
        assertNull(UpgradeIdentity.previousListener(fullComp, pkg, shortComp))
        assertEquals(oldComp, UpgradeIdentity.previousListener("$oldComp:other/com.example.Svc", pkg, shortComp))
    }

    @Test fun `Lrc parser allows horizontal space between stacked tags and 4-digit millis`() {
        val parsed = Lrc.parse("[00:01.00] [00:02.1234] Hello\n")
        assertEquals(2, parsed.lines.size)
        assertEquals(1000L, parsed.lines[0].atMs)
        assertEquals(2123L, parsed.lines[1].atMs)
        assertEquals("Hello", parsed.lines[0].text)
    }

    @Test fun `NoticeMatch rejects empty activeKey and PortalApps pinned ignores blank packages`() {
        assertFalse(NoticeMatch.matches("pkg.b", ""))
        assertTrue(NoticeMatch.matches("k1", "k1"))

        val pinned = PortalApps.pinned(listOf("com.example.app"), "   ", on = true)
        assertEquals(listOf("com.example.app"), pinned)
    }

    @Test fun `OnceLatch fires strictly once under concurrent calls`() {
        val latch = OnceLatch()
        val fired = AtomicInteger(0)
        val start = CountDownLatch(1)
        val done = CountDownLatch(8)
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) {
                pool.submit {
                    start.await()
                    latch.fire {
                        fired.incrementAndGet()
                        true
                    }
                    done.countDown()
                }
            }
            start.countDown()
            done.await()
            assertEquals(1, fired.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun `LyricsCache with limit zero does not retain entries`() {
        val dir = kotlin.io.path.createTempDirectory("lyricscache").toFile()
        try {
            val cache = LyricsCache(dir, limit = 0)
            cache.put("Artist", "Title", 180L, LyricsCache.Entry.Sheet("[00:01.00] Hi"))
            assertEquals(0, dir.listFiles()?.size ?: 0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `readable rear text defaults to white and persists custom colors`() {
        val defaults = PanelConfig()
        assertEquals(0xFFFFFFFF.toInt(), defaults.titleColor)
        assertEquals(0xFFFFFFFF.toInt(), defaults.extrasColor)
        assertEquals(0xFFFFFFFF.toInt(), defaults.portalTextColor)
        assertEquals(0xFFFFFFFF.toInt(), defaults.widgets.charging.titleColor)
        assertEquals(0xFFFFFFFF.toInt(), defaults.widgets.system.titleColor)
        assertEquals(null, defaults.notificationBodyColor)
        assertEquals(null, defaults.lockTextColor)

        val custom = PanelConfig(
            notificationBodyColor = 0xFF112233.toInt(),
            portalTextColor = 0xFF445566.toInt(),
            lockTextColor = 0xFF778899.toInt(),
        )
        val decoded = PanelConfig.decode(PanelConfig.encode(custom))
        assertEquals(0xFF112233.toInt(), decoded.notificationBodyColor)
        assertEquals(0xFF112233.toInt(), decoded.notificationBodyTint)
        assertEquals(0xFF445566.toInt(), decoded.portalTextColor)
        assertEquals(0xFF778899.toInt(), decoded.lockTextColor)
        assertTrue(0xFF112233.toInt() in decoded.usedColours())
        assertTrue(0xFF445566.toInt() in decoded.usedColours())
        assertTrue(0xFF778899.toInt() in decoded.usedColours())
    }

    @Test fun `PanelConfig sanitizes negative video trim, coordinates, units, banner and recovers partial JSON`() {
        val v = VideoConfig(trimStartMs = -1000L, trimEndMs = -500L).sanitized()
        assertEquals(0L, v.trimStartMs)
        assertEquals(0L, v.trimEndMs)

        val bad = PanelConfig(
            weatherLat = Double.NaN,
            weatherLon = 250.0,
            temperatureUnit = "C",
            noticeBannerSeconds = 99,
            domeScale = Float.NaN,
            portalApps = listOf("", "com.a", "com.a"),
            portalDpi = mapOf("" to 200, "com.a" to 9999),
            portalWidth = mapOf("" to 200, "com.b" to -5, "com.c" to 4000),
            widgets = WidgetsConfig(note = NoteWidgetConfig(targetDateIso = " 2026-12-31")),
        )
        val encoded = PanelConfig.encode(bad)
        val decoded = PanelConfig.decode(encoded)
        assertEquals(null, decoded.weatherLat)
        assertEquals(null, decoded.weatherLon)
        assertEquals("c", decoded.temperatureUnit)
        assertEquals(12, decoded.noticeBannerSeconds)
        assertEquals(1f, decoded.domeScale, 0.001f)
        assertEquals(listOf("com.a"), decoded.portalApps)
        assertEquals(mapOf("com.a" to 600), decoded.portalDpi)
        assertEquals(mapOf("com.c" to com.newrearui.launcher.Panel.WIDTH), decoded.portalWidth)
        assertEquals("2026-12-31", decoded.widgets.note.targetDateIso)

        // Corrupting one field preserves the remaining valid fields instead of resetting to DEFAULT.
        val partialJson = """{"title":"CUSTOM TITLE","widgets":"corrupted_string","weatherLat":42.5,"weatherLon":23.3}"""
        val partial = PanelConfig.decode(partialJson)
        assertEquals("CUSTOM TITLE", partial.title)
        assertEquals(42.5, partial.weatherLat ?: 0.0, 0.001)
    }

    @Test fun `Lrc strips UTF-8 BOM, WeatherReading rejects fetchedAt 0, UpgradeIdentity trims tiles`() {
        val parsed = Lrc.parse("\uFEFF[00:01.00] First line\n[00:02.00] Second line")
        assertEquals("First line", parsed.lines[parsed.indexAt(1500L)].text)
        assertFalse(WeatherReading(20f, 0, true, "City", fetchedAt = 0L).isFresh(1000L))
        assertEquals("f", TemperatureUnit.resolve(" F "))
        assertEquals(
            "wifi,custom(p/p.PortalTileService)",
            UpgradeIdentity.tiles("wifi, custom(p/.PortalTileService)", "p", "p/p.PortalTileService"),
        )
        assertTrue(PowerSchedule.inWindow(-30, 23 * 60, 7 * 60))
    }
}
