package io.github.mazengomaa.heatblend.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ForbiddenWordsTest {
    // Command words that write calibration, flash or firmware.
    private val words = listOf(0x0805, 0x8201, 0xC201, 0x0801, 0x0B01, 0x0E01, 0x0114, 0xC108, 0xC203, 0xC109, 0x0E0D)

    private val ic = RegexOption.IGNORE_CASE

    /** Between two bytes: a comma, with spaces, line ends and comments around it. */
    private val blank = """(?:\s|//[^\n]*\n|/\*(?:[^*]|\*(?!/))*\*/)*"""
    private val comma = "$blank,$blank"
    private val conv = """(?:u|\.toU?Byte\(\))?"""

    private fun hexByte(v: Int) = "0x0*%x(?![0-9a-f])$conv".format(v)
    private fun decByte(v: Int) = "(?:$v${if (v > 127) "|-${256 - v}" else ""})(?![0-9.])$conv"

    /** On the wire a command starts with the low byte, then the high byte. */
    private val patterns: Map<Int, List<Regex>> = words.associateWith { w ->
        val hi = w shr 8
        val lo = w and 0xFF
        val anyLo = "(?:${hexByte(lo)}|${decByte(lo)})"
        val anyHi = "(?:${hexByte(hi)}|${decByte(hi)})"
        listOf(
            Regex("0x0*%x(?![0-9a-f])".format(w), ic),
            Regex("(?<![0-9a-z_.])${hexByte(lo)}$comma$anyHi", ic),
            Regex("(?<![0-9a-z_.-])$anyLo$comma${hexByte(hi)}", ic),
            // Two decimal numbers are common in layout code: only as the start of a longer list, as a command header is.
            Regex("[(\\[{]$blank${decByte(lo)}$comma${decByte(hi)}$comma", ic),
        )
    }

    private fun hits(text: String): List<Pair<Int, Int>> = words.flatMap { w ->
        patterns.getValue(w).flatMap { p -> p.findAll(text).map { w to text.take(it.range.first).count { c -> c == '\n' } + 1 } }
    }.distinct()

    @Test
    fun mainSourcesContainNoForbiddenWords() {
        val files = File("src/main").walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java", "cpp", "h", "c", "xml") }
            .filter { "third_party" !in it.invariantSeparatorsPath }.toList()
        assertTrue("only ${files.size} files read", files.size > 50 && files.any { it.extension == "cpp" })
        val found = files.flatMap { f -> hits(f.readText()).map { (w, line) -> "${f.path}:$line: 0x%04X".format(w) } }
        assertTrue("forbidden command words in main sources:\n" + found.joinToString("\n"), found.isEmpty())
    }

    private fun assertFound(form: (hi: Int, lo: Int) -> String) {
        for (w in words) {
            val text = "val a = 1\n" + form(w shr 8, w and 0xFF)
            assertTrue("0x%04X not found in: $text".format(w), hits(text).any { it.first == w })
        }
    }

    @Test fun findsTheWord() = assertFound { hi, lo -> "send(0x%02X%02x)".format(hi, lo) }
    @Test fun findsShortHex() = assertFound { hi, lo -> "send(0x%x)".format(hi shl 8 or lo) }
    @Test fun findsHexPairs() = assertFound { hi, lo -> "bytes(0x%02x, 0x%02X, 0, 0)".format(lo, hi) }
    @Test fun findsShortHexPairs() = assertFound { hi, lo -> "bytes(0x%x,0x%x)".format(lo, hi) }
    @Test fun findsConvertedPairs() = assertFound { hi, lo -> "byteArrayOf(0x%02X.toByte(), 0x%02X.toByte())".format(lo, hi) }
    @Test fun findsDecimalPairs() = assertFound { hi, lo -> "bytes($lo, $hi, 0, 0)" }
    @Test fun findsSignedDecimalPairs() = assertFound { hi, lo -> "{ ${lo.toByte()}, ${hi.toByte()}, 0, 0 }" }
    @Test fun findsMixedPairs() {
        assertFound { hi, lo -> "bytes(0x%02x, $hi)".format(lo) }
        assertFound { hi, lo -> "bytes($lo, 0x%02x)".format(hi) }
    }
    @Test fun findsPairsSplitOverLines() {
        assertFound { hi, lo -> "bytes(\n    0x%02x, // low\n    0x%02x,\n)".format(lo, hi) }
        assertFound { hi, lo -> "bytes(\n    $lo /* low */,\n    $hi,\n    0)" }
    }

    @Test
    fun leavesOtherNumbersAlone() {
        for (ok in listOf("Color(0x08051D00)", "0x18050", "padding(5, 8)", "f(15, 8, 0)", "f(5, 80, 0)", "f(1.5, 8, 0)", "bytes(0x0D, 0xC1, 0)")) {
            assertEquals(ok, emptyList<Pair<Int, Int>>(), hits(ok))
        }
    }

    @Test
    fun saysTheLine() = assertEquals(listOf(0x0805 to 3), hits("a\nb\nc(0x805)"))
}
