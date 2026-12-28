package io.github.mazengomaa.heatblend.ui

import io.github.mazengomaa.heatblend.core.TempUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class KeypadTest {
    private fun KeypadText.keys(vararg k: Key): KeypadText = k.fold(this) { t, key -> t.press(key) }
    private fun d(n: Int) = Key.Digit(n)

    @Test
    fun firstDigitReplacesTheStartValue() {
        val t = KeypadText.start("60.0").keys(d(4), d(5))
        assertEquals("45", t.text)
        assertEquals(45.0, t.valueC(TempUnit.C)!!, 1e-9)
    }

    @Test
    fun plusMinusTogglesTheSignWithoutReplacing() {
        val t = KeypadText.start("5.0").keys(Key.Sign)
        assertEquals("-5.0", t.text)
        assertEquals(-5.0, t.valueC(TempUnit.C)!!, 1e-9)
        assertEquals("5.0", t.press(Key.Sign).text)
    }

    @Test
    fun signBeforeDigitsGivesANegativeNumber() {
        val t = KeypadText.start("5.0").keys(Key.Sign, Key.Delete, Key.Delete, Key.Delete, d(1), d(2))
        assertEquals("-12", t.text)
    }

    @Test
    fun oneDotAndOneDecimalOnly() {
        val t = KeypadText.start("").keys(Key.Dot, d(5), Key.Dot, d(7))
        assertEquals("0.5", t.text)
        assertEquals(0.5, t.valueC(TempUnit.C)!!, 1e-9)
    }

    @Test
    fun twoDecimalsForMetres() {
        val keys = arrayOf(d(0), Key.Dot, d(2), d(5), d(7))
        assertEquals("0.25", KeypadText.start("1.00", decimals = 2).keys(*keys).text)
        assertEquals("0.2", KeypadText.start("1.0").keys(*keys).text)
    }

    @Test
    fun distanceLimits() {
        val r = distanceRequest(1.0) {}
        assertEquals("1.00", r.start)
        assertEquals("m", r.suffix)
        assertEquals("0 to 200 m", r.limitsText)
        assertFalse(r.signed)
        fun accepted(text: String) = r.parse(text)?.let { withinLimits(it, r.limits) }
        assertEquals(0.0, accepted("0")!!, 0.0)
        assertEquals(200.0, accepted("200")!!, 0.0)
        assertNull(accepted("201"))
        assertNull(accepted(""))
    }

    @Test
    fun deleteEditsTheStartValue() {
        assertEquals("60.", KeypadText.start("60.0").press(Key.Delete).text)
        assertEquals(60.0, KeypadText.start("60.0").press(Key.Delete).valueC(TempUnit.C)!!, 1e-9) // trailing dot ok
    }

    @Test
    fun emptyOrSignOnlyHasNoValue() {
        assertNull(KeypadText.start("").valueC(TempUnit.C))
        assertNull(KeypadText.start("").press(Key.Sign).valueC(TempUnit.C))
    }

    @Test
    fun lengthIsCapped() {
        val t = KeypadText.start("").keys(d(1), d(2), d(3), d(4), d(5), d(6))
        assertEquals("1234", t.text)
    }

    @Test
    fun fahrenheitIsConverted() {
        assertEquals(20.0, KeypadText.start("68").valueC(TempUnit.F)!!, 1e-9)
        assertEquals(-20.0, KeypadText.start("-4").valueC(TempUnit.F)!!, 1e-9)
    }

    // A limit counts as inside when typed as it is shown (one decimal, also in F).
    @Test
    fun limitsAreInclusiveInBothUnits() {
        val ambient = -43.0..226.0
        assertEquals("−40 to 600 C", limitsText(TYPED_LIMITS_C, TempUnit.C))
        assertEquals("−45.4 to 438.8 F", limitsText(ambient, TempUnit.F))
        assertEquals(226.0, withinLimits(KeypadText.start("438.8").valueC(TempUnit.F)!!, ambient)!!, 0.0)
        assertEquals(-43.0, withinLimits(KeypadText.start("-45.4").valueC(TempUnit.F)!!, ambient)!!, 0.0)
        assertNull(withinLimits(227.0, ambient))
        assertNull(withinLimits(-9999.0, TYPED_LIMITS_C))
    }
}
