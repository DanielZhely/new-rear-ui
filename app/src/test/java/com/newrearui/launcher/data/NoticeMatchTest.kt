package com.newrearui.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Matching the front: which of the back's cards stay, given what is on the front now. */
class NoticeMatchTest {
    @Test fun `cards whose notification left the front go`() {
        assertEquals(listOf(true, false, true), NoticeMatch.keep(listOf("a", "b", "c"), setOf("a", "c", "z")))
    }

    @Test fun `a card with no key goes too, there being nothing on the front it is`() {
        assertEquals(listOf(false, false), NoticeMatch.keep(listOf("", "b"), emptySet()))
        assertEquals(listOf(false, true), NoticeMatch.keep(listOf("", "b"), setOf("b")))
    }
}
