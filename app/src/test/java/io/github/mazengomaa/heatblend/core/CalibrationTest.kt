package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationTest {
    private fun ok(r: FitResult) = (r as FitResult.Ok).correction

    @Test fun onePointIsOffset() {
        val c = ok(fitOnePoint(30.0, 31.8))
        assertEquals(1.8, c.a, 1e-9)
        assertEquals(1.0, c.b, 0.0)
    }

    @Test fun onePointRejectsHugeOffset() {
        val r = fitOnePoint(30.0, 51.0)
        assertEquals("Offset over 20 C: check the thermocouple", (r as FitResult.Rejected).reason)
        assertTrue(fitOnePoint(30.0, 50.0) is FitResult.Ok)
    }

    @Test fun twoPointsGiveSlopeAndOffset() {
        val c = ok(fitTwoPoints(20.0, 21.0, 100.0, 103.0))
        assertEquals(1.025, c.b, 1e-9)
        assertEquals(0.5, c.a, 1e-9)
    }

    @Test fun twoPointsTooCloseRejected() {
        assertTrue(fitTwoPoints(20.0, 21.0, 29.9, 31.0) is FitResult.Rejected)
        assertTrue(fitTwoPoints(20.0, 21.0, 30.0, 31.0) is FitResult.Ok)
        assertTrue(fitTwoPoints(30.0, 31.0, 20.0, 21.0) is FitResult.Ok)
    }

    @Test fun slopeOutOfRangeRejected() {
        assertTrue(fitTwoPoints(20.0, 20.0, 100.0, 180.0) is FitResult.Rejected) // b = 2
        assertTrue(fitTwoPoints(20.0, 20.0, 100.0, 80.0) is FitResult.Rejected) // b = 0.75
    }

    @Test fun describeFormats() {
        assertEquals("+1.8 C", Correction(1.8, 1.0).describe())
        assertEquals("-0.4 C", Correction(-0.4, 1.0).describe())
        assertEquals("x1.02 + 0.6 C", Correction(0.6, 1.02).describe())
        assertEquals("x0.98 - 0.6 C", Correction(-0.6, 0.98).describe())
        assertEquals("none", Correction(0.0, 1.0).describe())
    }

    @Test fun steadyNeedsFullWindow() {
        val m = SteadyMeter()
        var t = 0L
        while (t < 1_800) { m.add(t, 25.0); assertFalse(m.steady); t += 40 }
        while (t <= 2_000) { m.add(t, 25.0); t += 40 }
        assertTrue(m.steady)
        m.reset()
        assertFalse(m.steady)
    }

    @Test fun steadyFalseWhenSpreadAtLimit() {
        val at = SteadyMeter(maxSpreadC = 0.25) // 25.25 - 25.0 is exact in binary
        for (i in 0..50) at.add(i * 40L, if (i == 10) 25.25 else 25.0)
        assertFalse(at.steady)
        val under = SteadyMeter(maxSpreadC = 0.25)
        for (i in 0..50) under.add(i * 40L, if (i == 10) 25.125 else 25.0)
        assertTrue(under.steady)
    }

    @Test fun gapIsNeverSteady() {
        val m = SteadyMeter()
        m.add(0, 25.0)
        m.add(5_000, 25.0)
        assertFalse(m.steady)
        // sparse samples spanning the window are not enough either
        val s = SteadyMeter()
        for (i in 0..4) s.add(i * 500L, 25.0)
        assertFalse(s.steady)
        // after a gap the meter needs a fresh window
        val g = SteadyMeter()
        for (i in 0..50) g.add(i * 40L, 25.0)
        assertTrue(g.steady)
        g.add(7_000, 25.0)
        assertFalse(g.steady)
        for (i in 1..50) g.add(7_000 + i * 40L, 25.0)
        assertTrue(g.steady)
    }

    @Test fun meanOverWindow() {
        val m = SteadyMeter()
        // 0..4000 ms at 40 ms; value 10 for the first 2 s, 20 afterwards; window is the last 2 s.
        for (i in 0..100) m.add(i * 40L, if (i * 40L < 2_000) 10.0 else 20.0)
        assertEquals(20.0, m.mean, 1e-9)
        assertTrue(m.steady)
    }

    @Test fun oldSamplesDroppedFromSpread() {
        val m = SteadyMeter()
        m.add(0, 50.0) // outlier 3 s before the end, still retained in the ring (only 80 samples)
        for (i in 0..78) m.add(1_000 + i * 25L, 25.0) // 1000..2950 ms
        m.add(3_000, 25.0)
        assertTrue(m.steady)
        assertEquals(25.0, m.mean, 1e-9)
    }

    private val saved = SavedCalibration(Correction(1.0, 1.0), emsAt = 122, tuAt = 298, points = emptyList(), savedAtMs = 0)

    /** C7: each point within 20 C, or 10 % of its temperature where that is more. */
    @Test fun eachPointOfTwoIsChecked() {
        assertEquals(RejectKind.POINT, (fitTwoPoints(20.0, 45.0, 100.0, 125.0) as FitResult.Rejected).kind) // slope 1, 25 C off
        assertEquals(RejectKind.POINT, (fitTwoPoints(20.0, 20.0, 150.0, 175.0) as FitResult.Rejected).kind) // the hot one is off
        assertTrue(fitTwoPoints(20.0, 40.0, 100.0, 120.0) is FitResult.Ok)
        assertTrue(fitTwoPoints(20.0, 20.0, 271.0, 300.0) is FitResult.Ok) // 29 C of 300 C
        assertTrue(fitTwoPoints(20.0, 20.0, 269.0, 300.0) is FitResult.Rejected)
    }

    /** C10: an offset that rounds to zero has no minus sign. */
    @Test fun noMinusZeroInTheDescription() {
        assertEquals("+0.0 C", Correction(-0.04, 1.0).describe())
        assertEquals("+0.0 F", Correction(-0.02, 1.0).describe(TempUnit.F))
        assertEquals("x1.02 + 0.0 C", Correction(-0.04, 1.02).describe())
    }

    @Test fun badgeWarnsWhenEmissivityChanged() {
        assertEquals(CalBadge.PARAMS_CHANGED, calBadge(saved, 100, 298))
        assertEquals("Cal ⚠ ε changed", calBadgeText(saved, 100, 298))
        assertEquals("Cal ⚠ ambient changed", calBadgeText(saved, 122, 300))
        assertEquals("Cal ⚠ ε changed", calBadgeText(saved, 100, 300))
    }

    @Test fun badgeActiveWhenParamsMatch() {
        assertEquals(CalBadge.ACTIVE, calBadge(saved, 122, 298))
        assertEquals("Cal ✓", calBadgeText(saved, 122, 298))
        assertEquals(CalBadge.NONE, calBadge(null, 122, 298))
        assertNull(calBadgeText(null, 122, 298))
    }
}
