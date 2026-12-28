package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.DIFF_NONE
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.HIGH_GAIN_RAW_MAX
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.core.W
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DifferenceTest {
    private val tools = listOf(
        MeasureTool(1, "S1", Shape.Spot(104, 84)),
        MeasureTool(2, "B1", Shape.Box(20, 20, 80, 70)),
    )

    private fun render(frame: ShortArray, diff: DiffConfig?, unit: TempUnit = TempUnit.C, gain: Boolean = false): Pair<LiveRenderer, Readings> {
        val cfg = RenderConfig(scale = TempScale(if (gain) Gain.HIGH else Gain.LOW, unit), tools = tools, diff = diff)
        val r = LiveRenderer(frame, { false }, { gain }, config = { cfg })
        r.renderFrame()
        return r to buildReadings(r, cfg, null, null, 1 to 2, withProfile = false)
    }

    /** The wall frame warmed by 2 C (128 raw) in the 10 x 10 patch at (100..109, 80..89). */
    private fun warmed(base: ShortArray) = base.copyOf().also { f ->
        for (y in 80 until 90) for (x in 100 until 110) f[y * W + x] = ((f[y * W + x].toInt() and 0xFFFF) + 128).toShort()
    }

    @Test fun readingsIdenticalWithDifferenceOnOrOff() {
        val ref = TestFrames.raw("wall_01.bin")
        val frame = warmed(ref)
        val (_, off) = render(frame, null)
        val (_, on) = render(frame, DiffConfig(ref))
        assertNull(off.diff)
        assertNotNull(on.diff)
        assertEquals(off.hotText, on.hotText)
        assertEquals(off.coldText, on.coldText)
        assertEquals(off.centreText, on.centreText)
        assertEquals(off.deltaText, on.deltaText)
        for (k in off.toolRows.indices) {
            val a = off.toolRows[k]
            val b = on.toolRows[k]
            assertEquals(a.valueC, b.valueC, 0.0)
            assertEquals(a.maxText, b.maxText)
            assertEquals(a.minText, b.minText)
            assertEquals(a.avgText, b.avgText)
            assertEquals(a.text, b.text.substringBefore(" (Δ"))
        }
    }

    @Test fun aWarmPatchGivesTheRiseMarkerOnIt() {
        val ref = TestFrames.raw("wall_01.bin")
        val (r, rd) = render(warmed(ref), DiffConfig(ref))
        val d = rd.diff!!
        assertEquals("▲+2.0", d.riseText)
        assertTrue(d.riseX in 100 until 110 && d.riseY in 80 until 90)
        assertEquals(null, d.fallText) // nothing fell
        assertEquals("+2.0", rd.toolRows[0].refDelta)
        assertEquals("S1 " + rd.toolRows[0].avgText + " C (Δ +2.0)", rd.toolRows[0].text)
        assertEquals("+0.0", rd.toolRows[1].refDelta) // the box is away from the patch
        // Under 1 % of pixels changed: the auto range is the 0.5 C minimum, the patch at the red end.
        assertEquals(0.5, d.rangeC, 1e-9)
        assertEquals("−0.5 C", rd.loText)
        assertEquals("+0.5 C", rd.hiText)
        assertEquals(io.github.mazengomaa.heatblend.core.DIFF_LUT[255], r.pixels[85 * W + 105])
    }

    @Test fun fahrenheitAndAFall() {
        val ref = TestFrames.raw("wall_01.bin")
        val frame = ref.copyOf()
        for (y in 10 until 20) for (x in 200 until 210) frame[y * W + x] = ((frame[y * W + x].toInt() and 0xFFFF) - 70).toShort()
        val d = render(frame, DiffConfig(ref), TempUnit.F).second.diff!!
        assertEquals("▼−2.0", d.fallText) // -70 raw = -1.09 C = -1.97 F
        assertTrue(d.fallX in 200 until 210 && d.fallY in 10 until 20)
        assertEquals(null, d.riseText)
    }

    @Test fun lockedRange() {
        val ref = TestFrames.raw("wall_01.bin")
        val (_, rd) = render(warmed(ref), DiffConfig(ref, lockC = 3.0))
        assertEquals(3.0, rd.diff!!.rangeC, 1e-9)
        assertTrue(rd.diff!!.locked)
        assertEquals("+3.0 C", rd.hiText)
    }

    @Test fun saturatedPixelsHaveNoDifference() {
        val ref = TestFrames.raw("wall_01.bin")
        val frame = warmed(ref)
        frame[85 * W + 105] = HIGH_GAIN_RAW_MAX.toShort()
        val (r, rd) = render(frame, DiffConfig(ref), gain = true)
        assertEquals(DIFF_NONE, r.pixels[85 * W + 105])
        assertEquals("▲+2.0", rd.diff!!.riseText)
    }

    @Test fun diffWithFlattenFlagsSaturatedReference() {
        val ref = TestFrames.raw("wall_01.bin")
        val p = 84 * W + 104 // S1
        ref[p] = HIGH_GAIN_RAW_MAX.toShort()
        val offsets = IntArray(ref.size).also { it[p] = 400 } // flatten pulls the saturated reference below the limit
        val cfg = RenderConfig(scale = TempScale(Gain.HIGH, TempUnit.C), tools = tools, diff = DiffConfig(ref), flatOffsets = offsets)
        val r = LiveRenderer(warmed(ref), { false }, { true }, config = { cfg })
        r.renderFrame()
        assertTrue(r.toolRefStats[0].overRange)
        assertEquals(false, r.toolRefStats[1].overRange)
    }

    @Test fun referenceClearedOnGainChangeAndConnect() {
        val ref = DiffReference()
        ref.set(ShortArray(W), Gain.HIGH, 1000L)
        assertNull(ref.onGain(Gain.HIGH))
        assertNotNull(ref.current)
        assertEquals(DIFF_CLEARED_GAIN, ref.onGain(Gain.LOW))
        assertNull(ref.current)
        assertNull(ref.onGain(Gain.HIGH)) // nothing to clear: no message
        ref.set(ShortArray(W), Gain.LOW, 2000L)
        assertEquals(DIFF_CLEARED_CONNECT, ref.onConnect())
        assertNull(ref.current)
        assertNull(ref.onConnect())
    }
}
