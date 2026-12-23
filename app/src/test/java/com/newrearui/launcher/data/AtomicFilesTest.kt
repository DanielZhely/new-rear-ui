package com.newrearui.launcher.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AtomicFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `a failed replacement keeps the complete original and removes its partial temporary file`() {
        val file = File(tmp.root, "image.png").apply { writeText("original") }
        try {
            AtomicFiles.write(file) { it.write("partial".toByteArray()); throw IOException("storage interrupted") }
            fail("failure was swallowed")
        } catch (_: IOException) { }
        assertEquals("original", file.readText())
        assertEquals(listOf("image.png"), tmp.root.listFiles()!!.map { it.name })
    }

    @Test fun `readers see the old complete file until the new write commits`() {
        val file = File(tmp.root, "sheet").apply { writeText("original") }
        AtomicFiles.write(file) {
            it.write("replacement".toByteArray())
            assertEquals("original", file.readText())
        }
        assertEquals("replacement", file.readText())
    }
}
