package com.newrearui.launcher.rear

import java.io.File
import java.io.RandomAccessFile

/**
 * What a font file says about itself: its family's name, its weight, whether it is
 * italic and whether it carries a weight axis — read from the file's own tables, since
 * Android hands out font files but not their names.
 *
 * Only the tables that say so are read (the directory, `name`, `OS/2`, `fvar`), a few
 * kilobytes of a file that may be megabytes. A collection (.ttc) is read at [index].
 * Anything that does not parse as a TrueType or OpenType font is null.
 */
data class FontFileInfo(
    val family: String,
    val weight: Int,
    val italic: Boolean,
    /** A variable font with a `wght` axis: one file, every weight. */
    val variable: Boolean,
    /** Whether the font itself has the letters and digits used by the clock. */
    val hasClockGlyphs: Boolean,
) {
    companion object {
        fun read(file: File, index: Int = 0): FontFileInfo? = try {
            RandomAccessFile(file, "r").use { read(it, index) }
        } catch (_: Exception) {
            null
        }

        private fun read(f: RandomAccessFile, index: Int): FontFileInfo? {
            var offset = 0L
            if (tag(f, 0) == "ttcf") {
                f.seek(8)
                val count = f.readInt()
                if (index !in 0 until count) return null
                f.seek(12L + 4L * index)
                offset = f.readInt().toLong() and 0xFFFFFFFFL
            }
            f.seek(offset)
            val version = f.readInt()
            if (version != 0x00010000 && version != 0x4F54544F /* OTTO */ && version != 0x74727565 /* true */) return null
            val tables = f.readUnsignedShort()
            val at = HashMap<String, Long>()
            for (i in 0 until tables) {
                val entry = offset + 12 + 16L * i
                val name = tag(f, entry)
                f.seek(entry + 8)
                at[name] = f.readInt().toLong() and 0xFFFFFFFFL
            }
            val family = at["name"]?.let { familyName(f, it) } ?: return null
            var weight = 400
            var italic = false
            at["OS/2"]?.let {
                f.seek(it + 4); weight = f.readUnsignedShort().coerceIn(1, 1000)
                f.seek(it + 62); italic = f.readUnsignedShort() and 1 != 0
            }
            val variable = at["fvar"]?.let { hasWeightAxis(f, it) } ?: false
            val hasClockGlyphs = at["cmap"]?.let { hasClockGlyphs(f, it) } ?: false
            return FontFileInfo(family, weight, italic, variable, hasClockGlyphs)
        }

        private fun tag(f: RandomAccessFile, at: Long): String {
            f.seek(at)
            val b = ByteArray(4); f.readFully(b)
            return String(b, Charsets.ISO_8859_1)
        }

        /**
         * The typographic family (name 16) over the legacy one (name 1), which splits a
         * family by weight ("Roboto Black"); Windows English first, then any Windows
         * Unicode entry, then Macintosh Roman.
         */
        private fun familyName(f: RandomAccessFile, table: Long): String? {
            f.seek(table + 2)
            val count = f.readUnsignedShort()
            val strings = table + f.readUnsignedShort()
            data class Entry(val platform: Int, val encoding: Int, val language: Int, val id: Int, val length: Int, val offset: Int)
            val entries = (0 until count).map {
                Entry(f.readUnsignedShort(), f.readUnsignedShort(), f.readUnsignedShort(),
                    f.readUnsignedShort(), f.readUnsignedShort(), f.readUnsignedShort())
            }
            fun text(e: Entry): String? {
                f.seek(strings + e.offset)
                val b = ByteArray(e.length); f.readFully(b)
                val s = when (e.platform) {
                    3, 0 -> String(b, Charsets.UTF_16BE)
                    1 -> String(b, Charsets.ISO_8859_1)
                    else -> return null
                }.trim()
                return s.ifEmpty { null }
            }
            for (id in intArrayOf(16, 1)) {
                val ofId = entries.filter { it.id == id }
                val pick = ofId.firstOrNull { it.platform == 3 && it.language == 0x409 }
                    ?: ofId.firstOrNull { it.platform == 3 || it.platform == 0 }
                    ?: ofId.firstOrNull { it.platform == 1 && it.encoding == 0 }
                pick?.let(::text)?.let { return it }
            }
            return null
        }

        private fun hasWeightAxis(f: RandomAccessFile, table: Long): Boolean {
            f.seek(table + 4)
            val axesAt = table + f.readUnsignedShort()
            f.seek(table + 8)
            val axes = f.readUnsignedShort()
            val size = f.readUnsignedShort()
            return (0 until axes).any { tag(f, axesAt + size.toLong() * it) == "wght" }
        }

        private val CLOCK_CHARACTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789:"

        private fun hasClockGlyphs(f: RandomAccessFile, table: Long): Boolean {
            if (table < 0 || table + 4 > f.length()) return false
            f.seek(table)
            if (f.readUnsignedShort() != 0) return false
            val count = f.readUnsignedShort()
            if (count > 4096) return false
            val subtables = (0 until count).mapNotNull {
                f.seek(table + 4L + 8L * it)
                f.readUnsignedShort()
                f.readUnsignedShort()
                val offset = f.readInt().toLong() and 0xFFFFFFFFL
                val subtable = table + offset
                if (subtable + 2 > f.length()) return@mapNotNull null
                f.seek(subtable)
                val format = f.readUnsignedShort()
                if (format == 4 || format == 12) subtable to format else null
            }.sortedByDescending { it.second }
            return subtables.any { (subtable, format) ->
                CLOCK_CHARACTERS.all { hasGlyph(f, subtable, format, it.code) }
            }
        }

        private fun hasGlyph(f: RandomAccessFile, table: Long, format: Int, codePoint: Int): Boolean =
            when (format) {
                4 -> hasGlyphFormat4(f, table, codePoint)
                12 -> hasGlyphFormat12(f, table, codePoint)
                else -> false
            }

        private fun hasGlyphFormat4(f: RandomAccessFile, table: Long, codePoint: Int): Boolean {
            if (codePoint > 0xFFFF || table + 8 > f.length()) return false
            f.seek(table + 2)
            val length = f.readUnsignedShort()
            val end = table + length
            if (length < 16 || end > f.length()) return false
            f.seek(table + 6)
            val segCountX2 = f.readUnsignedShort()
            if (segCountX2 == 0 || segCountX2 % 2 != 0) return false
            val segCount = segCountX2 / 2
            if (16L + 8L * segCount > length) return false
            val endCodes = table + 14
            val startCodes = table + 16 + 2L * segCount
            val deltas = table + 16 + 4L * segCount
            val ranges = table + 16 + 6L * segCount
            for (i in 0 until segCount) {
                f.seek(endCodes + 2L * i)
                val segmentEnd = f.readUnsignedShort()
                if (codePoint > segmentEnd) continue
                f.seek(startCodes + 2L * i)
                val segmentStart = f.readUnsignedShort()
                if (codePoint < segmentStart) return false
                f.seek(deltas + 2L * i)
                val delta = f.readUnsignedShort()
                f.seek(ranges + 2L * i)
                val rangeOffset = f.readUnsignedShort()
                if (rangeOffset == 0) return (codePoint + delta) and 0xFFFF != 0
                val glyphAt = ranges + 2L * i + rangeOffset + 2L * (codePoint - segmentStart)
                if (glyphAt + 2 > end) return false
                f.seek(glyphAt)
                val glyph = f.readUnsignedShort()
                return glyph != 0 && ((glyph + delta) and 0xFFFF) != 0
            }
            return false
        }

        private fun hasGlyphFormat12(f: RandomAccessFile, table: Long, codePoint: Int): Boolean {
            if (table + 16 > f.length()) return false
            f.seek(table + 4)
            val length = f.readInt().toLong() and 0xFFFFFFFFL
            val end = table + length
            if (length < 16 || end > f.length()) return false
            f.seek(table + 12)
            val groups = f.readInt().toLong() and 0xFFFFFFFFL
            if (groups > (length - 16) / 12) return false
            var low = 0L
            var high = groups - 1
            while (low <= high) {
                val middle = (low + high) / 2
                f.seek(table + 16 + 12 * middle)
                val start = f.readInt().toLong() and 0xFFFFFFFFL
                val finish = f.readInt().toLong() and 0xFFFFFFFFL
                val firstGlyph = f.readInt().toLong() and 0xFFFFFFFFL
                when {
                    codePoint.toLong() < start -> high = middle - 1
                    codePoint.toLong() > finish -> low = middle + 1
                    else -> return firstGlyph + codePoint - start != 0L
                }
            }
            return false
        }
    }
}
