package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Shape
import org.junit.Assert.assertEquals
import org.junit.Test

class TempLogFeedTest {
    private val s1 = MeasureTool(1, "S1", Shape.Spot(10, 10))
    private val b1 = MeasureTool(2, "B1", Shape.Box(0, 0, 20, 20))

    @Test fun choicesFollowToolsAndDelta() {
        assertEquals(listOf("Hottest", "Coldest", "Centre"), logSourceChoices(emptyList(), null).map { it.label })
        val c = logSourceChoices(listOf(s1, b1), 1 to 2)
        assertEquals(listOf("hot", "cold", "centre", "tool:1", "tool:2", "delta"), c.map { it.key })
        assertEquals("S1-B1", c.last().label)
        assertEquals(true, c.last().difference)
        assertEquals(5, logSourceChoices(listOf(s1, b1), 1 to 9).size) // a Δ to a gone tool is not offered
    }

    @Test fun valuesWithOverRangeAndMissing() {
        val r = Readings(
            0, 0, ">185 C", 0, 0, "20.0 C", "30.0 C", "", "",
            toolRows = listOf(
                ToolRow(1, "S1", "", valueC = 37.5, meanC = 37.5),
                ToolRow(2, "B1", "", valueC = Double.NaN, meanC = 60.2), // includes a saturated pixel: a lower bound
                ToolRow(4, "C1", "", valueC = Double.NaN, meanC = Double.NaN), // the mean itself saturated
            ),
            coldC = 20.0, hotC = 185.1, hotOver = true, centreC = 30.0, centreLowerBound = true, deltaC = Double.NaN,
        )
        val src = logSourceChoices(listOf(s1, b1, MeasureTool(3, "S2", Shape.Spot(1, 1)), MeasureTool(4, "C1", Shape.Spot(2, 2))), 1 to 2)
        val out = DoubleArray(src.size)
        val lb = BooleanArray(src.size)
        logValues(r, src, out, lb)
        // Hottest over range, Coldest, Centre (a lower bound), S1, B1 (a lower bound), S2 has no row, C1 over range, Δ none.
        assertEquals(
            listOf(Double.POSITIVE_INFINITY, 20.0, 30.0, 37.5, 60.2, Double.NaN, Double.POSITIVE_INFINITY, Double.NaN),
            out.toList(),
        )
        assertEquals(listOf(false, false, true, false, true, false, false, false), lb.toList())
    }

    /** C2: the Δ column belongs to the pair it was started with. */
    @Test fun aDeltaOfAnotherPairIsNoValue() {
        val src = logSourceChoices(listOf(s1, b1), 1 to 2).filter { it.key == LOG_DELTA }
        val r = Readings(0, 0, "", 0, 0, "", "", "", "", deltaC = 4.0, deltaPair = 1 to 2)
        val out = DoubleArray(1)
        logValues(r, src, out, BooleanArray(1))
        assertEquals(4.0, out[0], 0.0)
        logValues(r.copy(deltaPair = 1 to 3), src, out, BooleanArray(1))
        assertEquals(Double.NaN, out[0], 0.0)
        logValues(r.copy(deltaPair = 2 to 1), src, out, BooleanArray(1)) // the other way round: the sign differs
        assertEquals(Double.NaN, out[0], 0.0)
    }

    @Test fun metaLine() {
        assertEquals("ε 0.95, Cal off, Normal range (gain HIGH)", logMetaLine(0.95, null, Gain.HIGH))
        assertEquals("ε 0.95, Cal +1.8 C, High range (gain LOW)", logMetaLine(0.95, Correction(1.8, 1.0), Gain.LOW))
        assertEquals("ε 0.90, Cal 1.020x -0.5 C, Normal range (gain HIGH)", logMetaLine(0.9, Correction(-0.5, 1.02), Gain.HIGH))
        assertEquals("ε 0.95, Cal +0.0 C, Normal range (gain HIGH)", logMetaLine(0.95, Correction(-0.04, 1.0), Gain.HIGH))
    }
}
