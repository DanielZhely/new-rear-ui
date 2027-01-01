package com.newrearui.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    @Test fun rotationAndMusicCoverOptionsAreDiscoverable() {
        for ((words, id) in listOf("rotate app" to "portal_rotation", "soft corners" to "media_icon",
            "music background" to "media_background")) {
            assertEquals(words, id, SettingsSearch.search(words).first().entry.id)
        }
    }
    @Test fun clockPresetsLeadToTheProfileSwitcher() {
        assertEquals("clock_profiles", SettingsSearch.search("clock presets").first().entry.id)
    }

    @Test fun `no step 0 toggle banner remains and primary toggles still surface on broad queries`() {
        assertTrue(SettingsSearch.ENTRIES.none { it.summary.contains("Step 0", ignoreCase = true) })
        assertEquals("notif_enable", SettingsSearch.search("notifications").first().entry.id)
        assertEquals("design_theme", SettingsSearch.search("glass").first().entry.id)
        assertEquals("aod_toggle", SettingsSearch.search("aod").first().entry.id)
        assertEquals("unlock_slider", SettingsSearch.search("unlock slider").first().entry.id)
        assertEquals("clock_enable", SettingsSearch.search("clock").first().entry.id)
        assertEquals("media_enable", SettingsSearch.search("music").first().entry.id)
        assertEquals("widgets_overview", SettingsSearch.search("widgets").first().entry.id)

        val unlockIds = SettingsSearch.search("turn on unlock slider").map { it.entry.id }
        assertEquals("unlock_slider", unlockIds.first())
        assertFalse("glass_per_other should not clutter unlock toggle search: $unlockIds", "glass_per_other" in unlockIds)
    }

    @Test fun `mi fitness color search surfaces all 4 color presets directly on screens and widgets`() {
        val fitnessColorIds = SettingsSearch.search("mi fitness color").map { it.entry.id }
        assertTrue("expected fitness_colors near top in $fitnessColorIds", "fitness_colors" in fitnessColorIds.take(2))
        assertTrue("expected widget_fitness_colors near top in $fitnessColorIds", "widget_fitness_colors" in fitnessColorIds.take(3))

        val amberResults = SettingsSearch.search("amber green purple blue")
        assertTrue(amberResults.take(2).any { it.entry.id == "fitness_colors" })
        assertTrue(amberResults.take(3).any { it.entry.id == "widget_fitness_colors" })
    }

    @Test fun `widget and nested color sub-settings appear cleanly and target expansion`() {
        val wattResults = SettingsSearch.search("charging wattage color")
        assertEquals("widget_charging_fields", wattResults.first().entry.id)

        val ramResults = SettingsSearch.search("ram storage bar color")
        assertEquals("widget_system_fields", ramResults.first().entry.id)

        val ringResults = SettingsSearch.search("playback ring color")
        assertEquals("media_colors", ringResults.first().entry.id)

        val metalResults = SettingsSearch.search("metal chrome tint color")
        assertEquals("shader_colors", metalResults.first().entry.id)

        val frameResults = SettingsSearch.search("widget card corner radius border")
        assertEquals("widgets_frame_layout", frameResults.first().entry.id)
        assertEquals(1, frameResults.first().entry.widgetSectionTab)
    }

    @Test fun `customization intent still surfaces styling and colors directly`() {
        val blurIds = SettingsSearch.search("glass blur curve prism").map { it.entry.id }
        assertEquals("glass_style", blurIds.first())

        val colorIds = SettingsSearch.search("notification white text color").map { it.entry.id }
        assertEquals("notif_colors", colorIds.first())
    }

    @Test fun `finds timeout even from vague symptom phrasing and typos`() {
        val ids = SettingsSearch.search("why back scrn turns off too quik").map { it.entry.id }
        assertTrue("expected rear_timeout in $ids", "rear_timeout" in ids.take(3))
    }

    @Test fun `finds glass material from misspelt transparency and frost slang`() {
        val ids = SettingsSearch.search("transparnt frostyy glas blru").map { it.entry.id }
        assertTrue("expected glass_style in $ids", "glass_style" in ids.take(3))
    }

    @Test fun `finds notification privacy from described intent`() {
        val ids = SettingsSearch.search("hid msg txt pepole behind me").map { it.entry.id }
        assertTrue("expected notif_privacy in $ids", "notif_privacy" in ids.take(3))
    }

    @Test fun `finds app drawer text color and dome from casual query`() {
        val textIds = SettingsSearch.search("wite words in app drawr").map { it.entry.id }
        assertTrue("expected portal_style in $textIds", "portal_style" in textIds.take(3))

        val domeIds = SettingsSearch.search("3d globe icons").map { it.entry.id }
        assertTrue("expected portal_style in $domeIds", "portal_style" in domeIds.take(3))
    }

    @Test fun `finds media vinyl and lyrics from colloquial terms`() {
        val ids = SettingsSearch.search("spining cd cover karaoke wordz").map { it.entry.id }
        assertTrue("expected media_controls in $ids", "media_controls" in ids.take(3))
    }

    @Test fun `finds unlock slider color and text from rough description`() {
        val ids = SettingsSearch.search("swipe bar bottom lock txt color").map { it.entry.id }
        assertTrue("expected unlock_slider_colors in $ids", "unlock_slider_colors" in ids.take(3))
    }

    @Test fun `finds vertical clock position from abbreviation and typo`() {
        val ids = SettingsSearch.search("stacked clk sidewayz pos").map { it.entry.id }
        assertTrue("expected clock_vertical in $ids", "clock_vertical" in ids.take(3))
    }

    @Test fun `finds timer and shizuku recovery from severely mistyped queries`() {
        val timerIds = SettingsSearch.search("pomdoro cntdown").map { it.entry.id }
        assertTrue("expected widget_timer in $timerIds", "widget_timer" in timerIds.take(3))

        val shizukuIds = SettingsSearch.search("shzuku broken adb").map { it.entry.id }
        assertTrue("expected recovery_status in $shizukuIds", "recovery_status" in shizukuIds.take(3))
    }

    @Test fun `weather rain effects and video fade index to general backdrop`() {
        val rainIds = SettingsSearch.search("rain thunder storm").map { it.entry.id }
        assertTrue("expected backdrop_effects in $rainIds", "backdrop_effects" in rainIds.take(2))
    }

    @Test fun `Flex Mode AON and Flip-to-peek index to AOD tab and removed entries are gone`() {
        val flex = SettingsSearch.search("flex mode aon").first().entry
        assertEquals("aod_flex_mode", flex.id)
        assertEquals(SettingsSearch.TAB_AOD, flex.tab)

        val flip = SettingsSearch.search("flip to peek 30s").first().entry
        assertEquals("flip_to_peek", flip.id)
        assertEquals(SettingsSearch.TAB_AOD, flip.tab)

        val timeout = SettingsSearch.ENTRIES.first { it.id == "rear_timeout" }
        assertEquals(SettingsSearch.TAB_AOD, timeout.tab)

        assertTrue(SettingsSearch.ENTRIES.none { it.id == "live_activities" || it.id == "charge_wattage" })
    }

    @Test fun `setup checklist and troubleshooting reset are discoverable on Status tab`() {
        val reset = SettingsSearch.search("reset all settings").first().entry
        assertEquals("reset_troubleshoot", reset.id)
        assertEquals(SettingsSearch.TAB_STATUS, reset.tab)
        assertEquals("status_tools", reset.sectionKey)

        val setup = SettingsSearch.search("setup permissions checklist").first().entry
        assertEquals("setup_perms", setup.id)
        assertEquals(SettingsSearch.TAB_STATUS, setup.tab)
        assertEquals("status_tools", setup.sectionKey)
    }
}
