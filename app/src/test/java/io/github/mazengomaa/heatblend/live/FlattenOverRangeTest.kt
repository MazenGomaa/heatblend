package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.W
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** C3: Flatten lowers a saturated pixel under the saturation level in the corrected frame; it must still read ">185". */
class FlattenOverRangeTest {
    private val offsets = IntArray(W * H) { 45 } // 0.7 C: 29,328 becomes 29,283 = 184.4 C
    private val scale = TempScale(Gain.HIGH, TempUnit.C)
    private val tools = listOf(
        MeasureTool(1, "S1", Shape.Spot(40, 50)),
        MeasureTool(2, "B1", Shape.Box(100, 20, 140, 60)),
        MeasureTool(3, "L1", Shape.Line(10, 96, 60, 96)),
    )

    private fun readings(t: ShortArray, cfg: RenderConfig = RenderConfig(scale = scale, tools = tools, flatOffsets = offsets, flattenB = 0.7)): Readings {
        val r = LiveRenderer(t, { false }, { true }, config = { cfg })
        r.renderFrame()
        return buildReadings(r, cfg, null, null, null, withProfile = true)
    }

    @Test fun aWhollySaturatedFrameNeverShowsANumber() {
        val rd = readings(ShortArray(W * H) { 29_328 })
        assertEquals(">185 C", rd.hotText)
        assertEquals(">185 C", rd.coldText)
        assertEquals(">185 C", rd.centreText)
        assertEquals(">185 C", rd.profileMaxText)
        assertEquals(">185 C", rd.profileMinText)
        assertEquals("S1 >185 C", rd.toolRows[0].text)
        assertEquals("B1 max >185 / min >185 / avg >185 C", rd.toolRows[1].text)
        assertEquals(">185", rd.toolRows[1].minText)
        assertTrue(rd.centreC.isNaN())
        assertTrue(rd.toolRows.all { it.meanC.isNaN() })
        val src = logSourceChoices(tools, null)
        val out = DoubleArray(src.size)
        logValues(rd, src, out, BooleanArray(src.size))
        assertTrue("the log says over range everywhere: ${out.toList()}", out.all { it == Double.POSITIVE_INFINITY })
    }

    @Test fun aSaturatedPixelOnTheProfileShowsOverRangeAndTheRestKeepsItsValue() {
        val t = ShortArray(W * H) { 19_402 } // 30.0 C, 29.3 C flattened
        t[96 * W + 20] = 29_328
        val rd = readings(t)
        assertEquals(">185 C", rd.profileMaxText)
        assertEquals("29.3 C", rd.profileMinText)
        assertEquals("29.3 C", rd.coldText)
        assertEquals("29.3", rd.toolRows[2].minText)
    }
}
