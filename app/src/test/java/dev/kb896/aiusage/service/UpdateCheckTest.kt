package dev.kb896.aiusage.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {
    @Test
    fun `a release is newer only when its numbers are, and a dev build counts by its base`() {
        assertTrue(UpdateCheck.newer("v0.7.4", "0.7.3"))
        assertFalse(UpdateCheck.newer("v0.7.3", "0.7.3"))
        assertFalse(UpdateCheck.newer("v0.7.4", "0.7.4-dev"))
        assertTrue(UpdateCheck.newer("v0.7.5", "0.7.4-dev"))
        assertTrue(UpdateCheck.newer("v1.0.0", "0.9.12"))
        assertFalse(UpdateCheck.newer("v0.7", "0.7.1"))
    }

    @Test
    fun `project beta tags compare in release order`() {
        assertTrue(UpdateCheck.newer("beta4", "beta3"))
        assertFalse(UpdateCheck.newer("beta2", "beta3"))
        assertFalse(UpdateCheck.newer("beta3", "beta3"))
        assertTrue(UpdateCheck.newer("beta1", "alpha"))
        assertTrue(UpdateCheck.newer("v1.0.0", "beta3"))
        assertFalse(UpdateCheck.newer("unknown", "beta3"))
    }

    @Test
    fun `parses the latest GitHub release and rejects links outside this repository`() {
        val release = UpdateCheck.parseRelease(
            """{"tag_name":"beta4","name":"Beta 4","body":"- Fixes","html_url":"https://github.com/DanielZhely/new-rear-ui/releases/tag/beta4"}""",
        )
        assertEquals("beta4", release.tag)
        assertEquals("Beta 4", release.name)
        assertEquals("- Fixes", release.notes)

        try {
            UpdateCheck.parseRelease(
                """{"tag_name":"beta4","html_url":"https://example.com/release"}""",
            )
            throw AssertionError("Unexpected release URL was accepted")
        } catch (_: java.io.IOException) {
            // A release response must not be able to redirect users to an unrelated host.
        }
    }

    @Test
    fun `release notes lose their markdown`() {
        val p = UpdateCheck.plain("## What\n\n- The **panel** dims, see `pm` and [the site](https://example.com).\n* Two")
        assertEquals("What\n\n• The panel dims, see pm and the site.\n• Two", p)
    }
}
