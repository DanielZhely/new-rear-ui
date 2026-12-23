package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

class FontFileInfoTest {
    private fun shipped(name: String) = File("src/main/res/font/$name")

    @Test
    fun `Outfit reports its variable face and complete clock glyphs`() {
        val info = FontFileInfo.read(shipped("outfit.ttf"))!!
        assertEquals("Outfit", info.family)
        assertTrue(info.variable)
        assertFalse(info.italic)
        assertTrue(info.hasClockGlyphs)
    }

    @Test
    fun `Departure Mono reads as a static family`() {
        val info = FontFileInfo.read(shipped("departure_mono.otf"))!!
        assertEquals("Departure Mono", info.family)
        assertFalse(info.variable)
        assertTrue(info.hasClockGlyphs)
    }

    @Test
    fun `anything that is not a font is null`() {
        val junk = File.createTempFile("not-a-font", ".ttf").apply { writeText("hello, this is not a font file at all") }
        assertNull(FontFileInfo.read(junk))
        junk.delete()
    }

    @Test
    fun `clock glyph validation requires all digits and the colon`() {
        val complete = syntheticFont()
        val missingDigit = syntheticFont(missing = '7')
        val missingColon = syntheticFont(missing = ':')
        try {
            assertTrue(FontFileInfo.read(complete)!!.hasClockGlyphs)
            assertFalse(FontFileInfo.read(missingDigit)!!.hasClockGlyphs)
            assertFalse(FontFileInfo.read(missingColon)!!.hasClockGlyphs)
        } finally {
            complete.delete()
            missingDigit.delete()
            missingColon.delete()
        }
    }

    private fun syntheticFont(missing: Char? = null): File {
        val characters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789:"
            .filter { it != missing }
            .map(Char::code)
            .sorted()
        val segments = characters + 0xFFFF
        val cmapSubtable = bytes {
            writeShort(4)
            writeShort(16 + 8 * segments.size)
            writeShort(0)
            writeShort(2 * segments.size)
            val power = Integer.highestOneBit(segments.size)
            writeShort(2 * power)
            writeShort(Integer.numberOfTrailingZeros(power))
            writeShort(2 * segments.size - 2 * power)
            segments.forEach(::writeShort)
            writeShort(0)
            segments.forEach(::writeShort)
            segments.forEachIndexed { index, code ->
                writeShort(if (code == 0xFFFF) 1 else index + 1 - code)
            }
            repeat(segments.size) { writeShort(0) }
        }
        val cmap = bytes {
            writeShort(0)
            writeShort(1)
            writeShort(3)
            writeShort(1)
            writeInt(12)
            write(cmapSubtable)
        }
        val familyName = "Test Font".toByteArray(Charsets.UTF_16BE)
        val name = bytes {
            writeShort(0)
            writeShort(1)
            writeShort(18)
            writeShort(3)
            writeShort(1)
            writeShort(0x409)
            writeShort(16)
            writeShort(familyName.size)
            writeShort(0)
            write(familyName)
        }
        val os2 = ByteArray(64).also {
            it[4] = 1
            it[5] = 0x90.toByte()
        }
        val tables = sortedMapOf("OS/2" to os2, "cmap" to cmap, "name" to name)
        val firstTable = 12 + tables.size * 16
        var nextOffset = firstTable
        val offsets = tables.mapValues { (_, data) ->
            nextOffset.also { nextOffset = (nextOffset + data.size + 3) and -4 }
        }
        val font = bytes {
            writeInt(0x00010000)
            writeShort(tables.size)
            writeShort(0)
            writeShort(0)
            writeShort(0)
            tables.forEach { (tag, data) ->
                write(tag.toByteArray(Charsets.ISO_8859_1))
                writeInt(0)
                writeInt(offsets.getValue(tag))
                writeInt(data.size)
            }
            tables.forEach { (tag, data) ->
                while (size() < offsets.getValue(tag)) writeByte(0)
                write(data)
            }
        }
        return File.createTempFile("clock-glyphs", ".ttf").apply { writeBytes(font) }
    }

    private fun bytes(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().use { buffer ->
            DataOutputStream(buffer).use(write)
            buffer.toByteArray()
        }
}
