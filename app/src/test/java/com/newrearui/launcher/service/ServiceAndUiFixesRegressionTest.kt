package com.newrearui.launcher.service

import com.newrearui.launcher.rear.PortalAction
import com.newrearui.launcher.rear.RearDialView
import com.newrearui.launcher.ui.PanelPreviewView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceAndUiFixesRegressionTest {

    @Test fun `PortalAction honours AOD suppression and allows notices over dozing guest`() {
        assertFalse(PortalAction.rearTouchEnabled(panelAod = true, dozing = true, guestOnTop = true, cameraUp = false))
        assertTrue(PortalAction.rearTouchEnabled(panelAod = false, dozing = true, guestOnTop = true, cameraUp = false))
        assertFalse(PortalAction.rearTouchEnabled(panelAod = true, dozing = false, guestOnTop = false, cameraUp = false))
        assertTrue(
            PortalAction.noticesOpen(
                panelAod = false,
                dozing = true,
                pocketed = false,
                guestOnTop = true,
                blocked = false,
            ),
        )
        assertFalse(
            PortalAction.noticesOpen(
                panelAod = true,
                dozing = false,
                pocketed = false,
                guestOnTop = true,
                blocked = false,
            ),
        )
        assertFalse(
            PortalAction.noticesOpen(
                panelAod = false,
                dozing = false,
                pocketed = true,
                guestOnTop = true,
                blocked = false,
            ),
        )
    }

    @Test fun `PanelPreviewView resolveShownMirror keeps AOD page override and clears slider on auto widgets`() {
        val base = RearDialView.Mirror(
            page = RearDialView.PAGE_READOUT,
            aod = false,
            locked = false,
            ringsClosed = false,
            tableGlow = false,
            corner = 97f,
        )
        val widgetsAod = PanelPreviewView.resolveShownMirror(
            base = base,
            pageShown = RearDialView.PAGE_WIDGETS_AUTO,
            aodShown = true,
            skipWakeSlider = false,
        )
        assertEquals(RearDialView.PAGE_WIDGETS_AUTO, widgetsAod.page)
        assertTrue(widgetsAod.aod)
        assertFalse(widgetsAod.locked)

        val clockAod = PanelPreviewView.resolveShownMirror(
            base = base,
            pageShown = RearDialView.PAGE_NOTICES,
            aodShown = true,
            skipWakeSlider = false,
        )
        assertEquals(RearDialView.PAGE_NOTICES, clockAod.page)
        assertTrue(clockAod.aod)
        assertTrue(clockAod.locked)
    }

    @Test fun `PanelPreviewView shouldShowNoticePreview honours force even when noticesOverApps is off`() {
        assertFalse(PanelPreviewView.shouldShowNoticePreview(requested = true, force = false, noticesOverApps = false))
        assertTrue(PanelPreviewView.shouldShowNoticePreview(requested = true, force = true, noticesOverApps = false))
        assertFalse(PanelPreviewView.shouldShowNoticePreview(requested = false, force = true, noticesOverApps = true))
    }
}
