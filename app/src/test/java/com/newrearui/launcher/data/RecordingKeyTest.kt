package com.newrearui.launcher.data

import org.junit.Assert.*
import org.junit.Test

class RecordingKeyTest {
    @Test fun `spaces in title and artist cannot identify another recording`() {
        assertNotEquals(RecordingKey.of("Love Me", "Do", 120), RecordingKey.of("Love", "Me Do", 120))
    }
    @Test fun `delimiters inside metadata also remain unambiguous`() {
        assertNotEquals(RecordingKey.of("a:1", "b", 120), RecordingKey.of("a", "1:b", 120))
        assertEquals(RecordingKey.of("Track", "Artist", 120), RecordingKey.of("Track", "Artist", 120))
    }
}
