package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CsvExportTest {
    private fun raw(c: Double) = Math.round(64 * (c + 273.15)).toInt()

    /** A frame at 20 C with three known pixels. */
    private fun frame(): ShortArray = ShortArray(W * H) { raw(20.0).toShort() }.also {
        it[0] = raw(25.0).toShort() // row 0, col 0
        it[W + 2] = raw(-5.5).toShort() // row 1, col 2
        it[(H - 1) * W + (W - 1)] = HIGH_GAIN_RAW_MAX.toShort() // last pixel: saturated
    }

    private fun lines(csv: String) = csv.trimEnd().lines()

    @Test fun exactValuesWithACorrection() {
        val csv = lines(frameCsv(frame(), null, TempScale(Gain.HIGH, TempUnit.C, Correction(1.5, 1.02)), listOf("HeatBlend frame X", "ε 0.95")))
        assertEquals("# HeatBlend frame X", csv[0])
        assertEquals("# ε 0.95", csv[1])
        val data = csv.filterNot { it.startsWith("#") }
        assertEquals(H, data.size)
        val r0 = data[0].split(',')
        assertEquals(W, r0.size)
        // shown = 1.5 + 1.02 * camera; camera from raw/64 - 273.15 (raw rounded to whole units)
        assertEquals(String.format(java.util.Locale.US, "%.2f", 1.5 + 1.02 * (raw(25.0) / 64.0 - 273.15)), r0[0])
        assertEquals(String.format(java.util.Locale.US, "%.2f", 1.5 + 1.02 * (raw(20.0) / 64.0 - 273.15)), r0[1])
        assertEquals(String.format(java.util.Locale.US, "%.2f", 1.5 + 1.02 * (raw(-5.5) / 64.0 - 273.15)), data[1].split(',')[2])
        assertEquals(">185", data[H - 1].split(',')[W - 1])
    }

    @Test fun fahrenheitAndFlatten() {
        val offsets = IntArray(W * H).also { it[0] = 64 } // flatten pulls pixel 0 down by 1 C
        val data = lines(frameCsv(frame(), offsets, TempScale(Gain.HIGH, TempUnit.F), emptyList())).filterNot { it.startsWith("#") }
        assertEquals(String.format(java.util.Locale.US, "%.2f", ((raw(25.0) - 64) / 64.0 - 273.15) * 9 / 5 + 32), data[0].split(',')[0])
        assertEquals(String.format(java.util.Locale.US, "%.2f", (raw(20.0) / 64.0 - 273.15) * 9 / 5 + 32), data[0].split(',')[1])
        assertEquals(">365", data[H - 1].split(',')[W - 1])
    }

    @Test fun lowGainIsNeverOverRange() {
        val data = lines(frameCsv(frame(), null, TempScale(Gain.LOW, TempUnit.C), emptyList()))
        assertEquals("185.10", data.last().split(',')[W - 1])
    }
}
