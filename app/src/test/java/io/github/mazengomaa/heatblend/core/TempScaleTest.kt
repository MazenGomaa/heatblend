package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TempScaleTest {
    private fun raw(c: Double) = 64 * (c + 273.15)
    private fun rawInt(c: Double) = Math.round(raw(c)).toInt()

    @Test fun celsiusMatchesRawFormula() {
        assertEquals(23.4, TempScale(Gain.HIGH, TempUnit.C).celsius(raw(23.4)), 1e-9)
    }

    @Test fun textOneDecimal() {
        assertEquals("23.4 C", TempScale(Gain.HIGH, TempUnit.C).text(raw(23.4), false))
    }

    @Test fun fahrenheitFormatsAndOverRange() {
        val f = TempScale(Gain.HIGH, TempUnit.F)
        assertEquals("74.1 F", f.text(raw(23.4), false))
        assertEquals(">365 F", f.text(HIGH_GAIN_RAW_MAX.toDouble(), true))
        assertTrue(f.isOverRange(HIGH_GAIN_RAW_MAX))
        assertFalse(f.isOverRange(HIGH_GAIN_RAW_MAX - 1))
        val low = TempScale(Gain.LOW, TempUnit.C)
        assertFalse(low.isOverRange(HIGH_GAIN_RAW_MAX))
        assertEquals("185.1 C", low.text(HIGH_GAIN_RAW_MAX.toDouble(), low.isOverRange(HIGH_GAIN_RAW_MAX)))
    }

    @Test fun correctionAppliedButNotToOverRange() {
        val s = TempScale(Gain.HIGH, TempUnit.C, Correction(a = 1.8))
        assertEquals("25.2 C", s.text(raw(23.4), false))
        assertEquals(">185 C", s.text(HIGH_GAIN_RAW_MAX.toDouble(), true))
    }

    @Test fun shownToRawRoundTrips() {
        val c = Correction(0.6, 1.02)
        for (unit in TempUnit.values()) {
            val s = TempScale(Gain.HIGH, unit, c)
            val r = raw(57.3)
            assertEquals(r, s.shownToRaw(shownOf(s, r)), 1e-6)
        }
        assertEquals(10.0, c.inverse(c.apply(10.0)), 1e-12)
    }

    private fun shownOf(s: TempScale, r: Double): Double {
        val c = s.celsius(r)
        return if (s.unit == TempUnit.F) c * 9 / 5 + 32 else c
    }

    @Test fun deltaTextInFahrenheitHasNoOffset() {
        assertEquals("+18.0 F", TempScale(Gain.HIGH, TempUnit.F).deltaText(10.0))
        assertEquals("+3.2 C", TempScale(Gain.HIGH, TempUnit.C).deltaText(3.2))
        assertEquals("-5.8 C", TempScale(Gain.HIGH, TempUnit.C).deltaText(-5.8))
    }

    @Test fun celsiusToRawInvertsCorrectionInCelsius() {
        val c = Correction(0.6, 1.02)
        for (unit in TempUnit.values()) {
            val s = TempScale(Gain.HIGH, unit, c)
            val r = raw(57.3)
            assertEquals(r, s.celsiusToRaw(s.celsius(r)), 1e-6) // degrees C even when the unit is F
        }
        assertEquals(raw(20.0), TempScale(Gain.HIGH, TempUnit.F).celsiusToRaw(20.0), 1e-9)
    }

    /** A scale remembers the texts it made; a remembered text is the text a fresh scale makes. */
    @Test fun rememberedTextsAreTheFormattedTexts() {
        val rnd = java.util.Random(77)
        for (unit in TempUnit.values()) for (gain in Gain.values()) {
            val c = Correction(0.6, 1.02)
            val used = TempScale(gain, unit, c)
            // Few distinct values asked many times (hits), many distinct ones (slots reused), means with fractions.
            val values = DoubleArray(40) { (18_000 + rnd.nextInt(12_000)).toDouble() } + DoubleArray(40) { 18_000 + rnd.nextDouble() * 12_000 }
            repeat(10_000) {
                val raw = if (rnd.nextInt(4) == 0) rnd.nextInt(65_536).toDouble() else values[rnd.nextInt(values.size)]
                val over = rnd.nextInt(50) == 0
                assertEquals(TempScale(gain, unit, c).text(raw, over), used.text(raw, over))
            }
        }
        // Over range never comes from a remembered value, and a remembered value never answers for over range.
        val s = TempScale(Gain.HIGH, TempUnit.C)
        val raw = HIGH_GAIN_RAW_MAX.toDouble()
        assertEquals("185.1 C", s.text(raw, false))
        assertEquals(">185 C", s.text(raw, true))
        assertEquals("185.1 C", s.text(raw, false))
        assertEquals(">365 F", TempScale(Gain.HIGH, TempUnit.F).text(raw, true))
        // -0.0 and 0.0 are different raw bits and the same text.
        assertEquals(s.text(0.0, false), s.text(-0.0, false))
    }

    @Test fun deltaTextNeverShowsMinusZero() {
        val c = TempScale(Gain.HIGH, TempUnit.C)
        assertEquals("+0.0 C", c.deltaText(-0.01))
        assertEquals("+0.0 C", c.deltaText(-0.0))
        assertEquals("+0.0 C", c.deltaText(0.04))
        assertEquals("-0.1 C", c.deltaText(-0.06))
        assertEquals("+0.0 F", TempScale(Gain.HIGH, TempUnit.F).deltaText(-0.02))
    }
}
