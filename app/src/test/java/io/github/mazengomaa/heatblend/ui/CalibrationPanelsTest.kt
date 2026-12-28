package io.github.mazengomaa.heatblend.ui

import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.FitResult
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.describe
import io.github.mazengomaa.heatblend.core.fitOnePoint
import io.github.mazengomaa.heatblend.core.fitTwoPoints
import io.github.mazengomaa.heatblend.core.reasonText
import io.github.mazengomaa.heatblend.live.LiveSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationPanelsTest {
    private val s = LiveSettings(emissivity = 0.95, ambientC = 25.0)

    @Test fun previewFitUsesOneOrTwoPoints() {
        assertNull(previewFit(emptyList()))
        assertEquals(FitResult.Ok(Correction(0.8, 1.0)), previewFit(listOf(36.2 to 37.0)).let {
            FitResult.Ok(Correction(Math.round((it as FitResult.Ok).correction.a * 10) / 10.0, it.correction.b))
        })
        assertTrue(previewFit(listOf(36.0 to 37.0, 40.0 to 41.0)) is FitResult.Rejected) // under 10 C apart
    }

    @Test fun tapeOverRangeGivesAReasonNotNaN() {
        val r = tapeResult(Double.NaN, 60.0, s)!!
        assertNull(r.emissivity)
        assertNotNull(r.warning)
        assertNull(tapeResult(null, 60.0, s))
    }

    @Test fun tapeOnTheSameMaterialGivesTheTapeEmissivity() {
        // Both spots read the same at ε 0.95: the surface is as emissive as the tape.
        val r = tapeResult(80.0, 80.0, s)!!
        assertEquals(0.95, r.emissivity!!, 0.01)
    }

    @Test fun thermocoupleNeedsAReadingAndATypedValue() {
        assertNull(thermocoupleResult(null, 80.0, s))
        assertNull(thermocoupleResult(70.0, null, s))
        assertNull(thermocoupleResult(Double.NaN, 80.0, s))
        assertNotNull(thermocoupleResult(70.0, 80.0, s)!!.emissivity)
    }

    @Test fun emissivityTextShowsTheSentValue() {
        assertEquals("0.95 (sent 0.953)", emsWithSent(0.95))
        assertEquals(0.87, roundEmissivity(0.8712), 1e-9)
        assertEquals(0.01, roundEmissivity(0.001), 1e-9)
    }

    @Test fun ringInFahrenheitIsADifference() {
        assertEquals("+1.2 C", ringText(1.2, TempUnit.C))
        assertEquals("−1.8 F", ringText(-1.0, TempUnit.F))
    }

    @Test fun correctionAndReasonsInFahrenheit() {
        assertEquals("+1.8 C", Correction(1.8, 1.0).describe(TempUnit.C))
        assertEquals("+3.2 F", Correction(1.8, 1.0).describe(TempUnit.F)) // an offset is a difference: x 9/5, no +32
        // shown_F = b * cam_F + 9/5 a + 32 (1 - b): a = 0.6, b = 1.02 -> 1.08 - 0.64 = +0.4 F
        assertEquals("x1.02 + 0.4 F", Correction(0.6, 1.02).describe(TempUnit.F))
        val off = fitOnePoint(20.0, 45.0) as FitResult.Rejected
        assertEquals("Offset over 36 F: check the thermocouple", off.reasonText(TempUnit.F))
        assertEquals(off.reason, off.reasonText(TempUnit.C))
        val gap = fitTwoPoints(20.0, 21.0, 25.0, 26.0) as FitResult.Rejected
        assertEquals("Points under 18 F apart: use a hotter or colder second point", gap.reasonText(TempUnit.F))
    }
}
