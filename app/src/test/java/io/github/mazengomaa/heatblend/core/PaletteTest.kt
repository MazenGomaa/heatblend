package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteTest {
    private fun luma(c: Int): Int =
        (299 * ((c shr 16) and 255) + 587 * ((c shr 8) and 255) + 114 * (c and 255)) / 1000

    @Test fun lutIsMonotonicInBrightness() {
        val l = Palettes.IRON
        assertEquals(256, l.size)
        for (i in 0 until 255) assertTrue("at $i", luma(l[i + 1]) >= luma(l[i]) - 2)
        for (c in l) assertEquals(0xFF, c ushr 24)
    }

    @Test fun colorizeMapsEndpoints() {
        val raw = shortArrayOf(1000, 2000, 3000, 500)
        val out = IntArray(4)
        colorize(raw, 1000, 2000, Palettes.IRON, out)
        assertEquals(Palettes.IRON[0], out[0])
        assertEquals(Palettes.IRON[255], out[1])
        assertEquals(Palettes.IRON[255], out[2])
        assertEquals(Palettes.IRON[0], out[3])
    }

    @Test fun colorTableGivesTheSameColoursAsColorize() {
        val rnd = java.util.Random(5)
        val table = ColorTable()
        val want = IntArray(W * H)
        val got = IntArray(W * H)
        // Spans from the smallest to the whole raw range (wider than the picture has pixels: the direct way), ranges
        // that change every frame and ones that stay, raw values below, inside and above, high bit included.
        val spans = intArrayOf(1, 2, 3, 255, 256, 300, 5_000, W * H - 1, W * H, 65_535)
        repeat(60) { round ->
            val span = spans[round % spans.size]
            val lo = if (span == 65_535) 0 else rnd.nextInt(65_536 - span)
            val hi = lo + span
            val lut = lut(PaletteId.values()[round % PaletteId.values().size])
            repeat(2) { again ->
                val raw = ShortArray(W * H) {
                    when (rnd.nextInt(4)) {
                        0 -> rnd.nextInt(65_536)
                        1 -> lo
                        2 -> hi
                        else -> lo - 3 + rnd.nextInt(span + 7)
                    }.coerceIn(0, 65_535).toShort()
                }
                colorize(raw, lo, hi, lut, want)
                table.colorize(raw, lo, hi, lut, got)
                assertTrue("span $span lo $lo round $round/$again", want.contentEquals(got))
            }
        }
        // hi <= lo (a span of at least 1 is used), as colorize does.
        val raw = ShortArray(W * H) { (1000 + it % 5).toShort() }
        colorize(raw, 1002, 1002, Palettes.IRON, want)
        table.colorize(raw, 1002, 1002, Palettes.IRON, got)
        assertTrue(want.contentEquals(got))
    }

    @Test fun colorizeUsesUnsignedRaw() {
        val raw = shortArrayOf(0x8001.toShort())
        val out = IntArray(1)
        colorize(raw, 0x8000, 0x80FF, Palettes.IRON, out)
        assertEquals(Palettes.IRON[1], out[0])
        colorize(raw, 0x7000, 0x7100, Palettes.IRON, out)
        assertEquals(Palettes.IRON[255], out[0])
    }

    @Test fun everyPaletteHas256OpaqueEntries() {
        for (id in PaletteId.values()) {
            val l = lut(id)
            assertEquals(id.name, 256, l.size)
            for (c in l) assertEquals(0xFF, c ushr 24)
        }
    }

    @Test fun whiteHotAndBlackHotAreMirrors() {
        val w = lut(PaletteId.WHITE_HOT)
        val b = lut(PaletteId.BLACK_HOT)
        assertEquals(0xFF000000.toInt(), w[0])
        assertEquals(0xFFFFFFFF.toInt(), w[255])
        for (i in 0..255) assertEquals(w[255 - i], b[i])
    }

    @Test fun ironUnchanged() {
        assertTrue(Palettes.IRON.contentEquals(lut(PaletteId.IRON)))
    }

    @Test fun isothermPaintsAboveAndBelow() {
        val raw = shortArrayOf(100, 200, 300, 400)
        val out = intArrayOf(1, 2, 3, 4)
        applyIsotherm(raw, 400, 100, out)
        assertEquals(ISO_LOW, out[0])
        assertEquals(2, out[1])
        assertEquals(3, out[2])
        assertEquals(ISO_HIGH, out[3])
    }

    @Test fun isothermPaintsSaturatedPixelsAsHigh() {
        val raw = shortArrayOf(29400.toShort(), 0x8001.toShort())
        val out = intArrayOf(1, 2)
        applyIsotherm(raw, 25000, null, out)
        assertEquals(ISO_HIGH, out[0])
        assertEquals(ISO_HIGH, out[1])
    }

    @Test fun isothermOffLeavesPixels() {
        val raw = shortArrayOf(0, 30000)
        val out = intArrayOf(7, 8)
        applyIsotherm(raw, null, null, out)
        assertEquals(7, out[0]); assertEquals(8, out[1])
    }

    @Test fun isothermCrossedThresholdsTakeHigh() {
        val out = intArrayOf(1)
        applyIsotherm(shortArrayOf(500), 400, 600, out)
        assertEquals(ISO_HIGH, out[0])
    }
}
