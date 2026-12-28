package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeModeTest {
    @Test fun parseAcceptsCommaAndMinus() {
        assertEquals(23.5, parseTemperature("23.5", TempUnit.C)!!, 1e-9)
        assertEquals(23.5, parseTemperature(" 23,5 ", TempUnit.C)!!, 1e-9)
        assertEquals(-4.0, parseTemperature("-4", TempUnit.C)!!, 1e-9)
        assertEquals(-4.5, parseTemperature("\u22124,5", TempUnit.C)!!, 1e-9)
        assertEquals(7.0, parseTemperature("+7", TempUnit.C)!!, 1e-9)
        assertEquals(-40.0, parseTemperature("-40", TempUnit.F)!!, 1e-9)
        assertEquals(-20.0, parseTemperature("\u22124", TempUnit.F)!!, 1e-9)
    }

    @Test fun parseRejectsJunk() {
        for (s in listOf("", " ", "abc", "1.2.3", "12 C", "NaN", "Infinity", "--4")) assertNull(s, parseTemperature(s, TempUnit.C))
    }

    @Test fun manualRangeSwapsAndWidens() {
        val swapped = manualRange("50", "10", TempUnit.C)!!
        assertEquals(10.0, swapped.loC, 1e-9); assertEquals(50.0, swapped.hiC, 1e-9)
        val wide = manualRange("20", "20.1", TempUnit.C)!!
        assertEquals(0.5, wide.hiC - wide.loC, 1e-9)
        assertEquals(20.05, (wide.loC + wide.hiC) / 2, 1e-9)
        assertNull(manualRange("20", "20", TempUnit.C))
        assertNull(manualRange("x", "20", TempUnit.C))
        assertNull(manualRange("20", "", TempUnit.C))
    }

    @Test fun manualRangeTypedInFahrenheit() {
        val r = manualRange("32", "212", TempUnit.F)!!
        assertEquals(0.0, r.loC, 1e-9); assertEquals(100.0, r.hiC, 1e-9)
    }

    @Test fun lockCurrentUsesShownCelsius() {
        val lo = 64 * (273.15 + 20.0); val hi = 64 * (273.15 + 40.0)
        val plain = lockCurrent(lo.toInt(), hi.toInt(), TempScale(Gain.HIGH, TempUnit.F))
        val cal = lockCurrent(lo.toInt(), hi.toInt(), TempScale(Gain.HIGH, TempUnit.F, Correction(1.0, 1.0)))
        assertNotNull(plain)
        assertEquals(plain.loC + 1.0, cal.loC, 1e-9)
        assertEquals(plain.hiC + 1.0, cal.hiC, 1e-9)
        assertEquals(20.0, plain.loC, 0.02)
    }

    @Test fun lockCurrentDegenerateRangeIsWidened() {
        val sc = TempScale(Gain.HIGH, TempUnit.C)
        val raw = (64 * (273.15 + 30.0)).toInt()
        val same = lockCurrent(raw, raw, sc)
        assertEquals(0.5, same.hiC - same.loC, 1e-9)
        val inv = lockCurrent(raw + 640, raw, sc)
        assertEquals(true, inv.loC < inv.hiC)
    }
}

class RangeSliderTest {
    @Test
    fun spanCoversSceneAndRangeWithMargin() {
        val s = rangeSliderSpan(sceneLo = 24.1, sceneHi = 62.4, lo = 26.0, hi = 49.6)
        assertTrue(s.start <= 24.1 - 2.0 && s.endInclusive >= 62.4 + 2.0)
        assertEquals(Math.floor(s.start), s.start, 0.0) // whole degrees
        assertEquals(Math.ceil(s.endInclusive), s.endInclusive, 0.0)
    }

    @Test
    fun spanIncludesARangeOutsideTheScene() {
        val s = rangeSliderSpan(sceneLo = 24.0, sceneHi = 30.0, lo = -10.0, hi = 100.0)
        assertTrue(s.start <= -10.0 && s.endInclusive >= 100.0)
    }

    @Test
    fun spanWithoutSceneUsesTheRange() {
        val s = rangeSliderSpan(sceneLo = null, sceneHi = null, lo = 20.0, hi = 40.0)
        assertTrue(s.start <= 18.0 && s.endInclusive >= 42.0)
    }

    @Test
    fun shownValuesBecomeCelsiusAndKeepMinSpan() {
        val r = manualRangeShown(68.0, 104.0, TempUnit.F)
        assertEquals(20.0, r.loC, 1e-9)
        assertEquals(40.0, r.hiC, 1e-9)
        val tight = manualRangeShown(30.0, 30.1, TempUnit.C)
        assertTrue(tight.hiC - tight.loC >= 0.5 - 1e-9)
        val swapped = manualRangeShown(40.0, 20.0, TempUnit.C)
        assertEquals(20.0, swapped.loC, 1e-9)
    }
}
