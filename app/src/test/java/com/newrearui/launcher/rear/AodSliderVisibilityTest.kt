package com.newrearui.launcher.rear

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AodSliderVisibilityTest {
    @Test fun `bottom badges hide only when AOD slider is double-tap revealed and return after retraction`() {
        val view = RearDialView(ApplicationProvider.getApplicationContext())
        view.config = view.config.copy(aodNoticePlacement = "bottom")
        view.aod = true
        val now = android.os.SystemClock.uptimeMillis()
        assertFalse(view.bottomBadgesHiddenBySlider(now))
        view.lock()
        assertFalse("bottom icons stay visible in AOD until double-tap shows slider", view.bottomBadgesHiddenBySlider(now))
        view.revealAodLock()
        assertTrue(view.bottomBadgesHiddenBySlider(now))
        assertTrue(view.bottomBadgesHiddenBySlider(now + 2_000))
        view.unlock()
        assertTrue(view.bottomBadgesHiddenBySlider(now + 100))
        assertFalse(view.bottomBadgesHiddenBySlider(now + 3_000))
    }

    @Test fun `a faded slider allows bottom badges and other placements remain independent`() {
        val view = RearDialView(ApplicationProvider.getApplicationContext())
        view.config = view.config.copy(aodNoticePlacement = "bottom")
        view.aod = true
        view.lock()
        view.revealAodLock()
        view.sleepSliderAlpha = 0f
        assertFalse(view.bottomBadgesHiddenBySlider(android.os.SystemClock.uptimeMillis()))
        view.sleepSliderAlpha = 1f
        view.config = view.config.copy(aodNoticePlacement = "top")
        assertFalse(view.bottomBadgesHiddenBySlider(android.os.SystemClock.uptimeMillis()))
    }

    @Test fun `entering AOD clears a leftover double-tap slider fade`() {
        val view = RearDialView(ApplicationProvider.getApplicationContext())
        view.sleepSliderAlpha = 0f
        view.aod = true
        view.lock()
        assertTrue(view.isLocked)
        assertEquals(1f, view.sleepSliderAlpha, 0f)
    }

    @Test fun `a fresh lock cannot inherit an invisible but active slider`() {
        val view = RearDialView(ApplicationProvider.getApplicationContext())
        view.sleepSliderAlpha = 0f
        view.lock()
        assertEquals(1f, view.sleepSliderAlpha, 0f)
    }

    @Test fun `camera badges are larger and squeeze both clock and weather layout proportionally`() {
        assertTrue(AodBadges.ICON > 40f)

        val view = RearDialView(ApplicationProvider.getApplicationContext())
        val baseLeft = view.cameraContentLeft(0f)
        val midLeft = view.cameraContentLeft(0.5f)
        val fullLeft = view.cameraContentLeft(1f)
        assertEquals(com.newrearui.launcher.Panel.CUTOUT_RIGHT.toFloat(), baseLeft, 0.01f)
        assertTrue("expected squeezed left > baseLeft", fullLeft > baseLeft + 40f)
        assertEquals((baseLeft + fullLeft) * 0.5f, midLeft, 0.01f)

        val weatherInset = view.cameraWidgetLeftInset(1f)
        assertTrue(weatherInset > 40f)
        val normalBox = WidgetLayout.carouselHeroBox(WidgetId.WEATHER, com.newrearui.launcher.data.WidgetFrame(enabled = true), hasMultiple = false, leftInset = 0f)
        val squeezedBox = WidgetLayout.carouselHeroBox(WidgetId.WEATHER, com.newrearui.launcher.data.WidgetFrame(enabled = true), hasMultiple = false, leftInset = weatherInset)
        assertTrue("expected squeezed weather left > normal left", squeezedBox.left > normalBox.left + 30f)
        assertTrue("expected squeezed weather right inside SAFE_RIGHT", squeezedBox.right <= WidgetLayout.SAFE_RIGHT + 0.01f)
        assertTrue("expected squeezed weather width < normal width", squeezedBox.width < normalBox.width - 30f)

        view.config = view.config.copy(aodNoticePlacement = "top")
        val topBox = WidgetLayout.carouselHeroBox(WidgetId.WEATHER, com.newrearui.launcher.data.WidgetFrame(enabled = true), hasMultiple = false, topInset = 80f)
        assertTrue("expected top-squashed weather top > normal top", topBox.top > normalBox.top + 60f)
        assertTrue("expected top-squashed weather height < normal height", topBox.height < normalBox.height - 60f)

        val bottomBox = WidgetLayout.carouselHeroBox(WidgetId.WEATHER, com.newrearui.launcher.data.WidgetFrame(enabled = true), hasMultiple = false, bottomInset = 90f)
        assertTrue("expected bottom-squashed weather bottom < normal bottom", bottomBox.bottom < normalBox.bottom - 70f)
        assertTrue("expected bottom-squashed weather height < normal height", bottomBox.height < normalBox.height - 70f)
    }
}
