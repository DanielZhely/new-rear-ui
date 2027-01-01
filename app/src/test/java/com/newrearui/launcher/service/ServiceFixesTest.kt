package com.newrearui.launcher.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceFixesTest {

    @Test fun `delayed notice retries wake only when rear display is dark or dozing`() {
        assertFalse(noticeNeedsAnotherWake(displayOn = true, dozing = false))
        assertTrue(noticeNeedsAnotherWake(displayOn = false, dozing = false))
        assertTrue(noticeNeedsAnotherWake(displayOn = true, dozing = true))
        assertTrue(noticeNeedsAnotherWake(displayOn = null, dozing = false))
    }
}
