package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.ISO_HIGH
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.core.W
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Noise filter and Detail boost in the renderer: they change the picture and nothing else. */
class PictureFilterRenderTest {
    private val frame = TestFrames.raw("wall_01.bin")
    private val tools = listOf(MeasureTool(1, "S1", Shape.Spot(104, 84)), MeasureTool(2, "B1", Shape.Box(20, 20, 80, 70)), MeasureTool(3, "L1", Shape.Line(20, 30, 120, 60)))
    private val base = RenderConfig(scale = TempScale(Gain.HIGH, TempUnit.C), tools = tools)

    private fun render(cfg: RenderConfig) = LiveRenderer(frame, { false }, { true }, config = { cfg }).also { it.renderFrame() }
    private fun isoHigh(px: IntArray) = BooleanArray(px.size) { px[it] == ISO_HIGH }

    @Test fun eachSwitchChangesThePictureButNoReading() {
        val offsets = IntArray(W * H) { it % 7 }
        for (b in listOf(base, base.copy(flatOffsets = offsets, flattenB = 1.0), base.copy(alarmHighRaw = 18750))) {
            val off = render(b)
            val want = buildReadings(off, b, 19.8, null, 1 to 2, withProfile = true)
            for ((n, d) in listOf(true to false, false to true, true to true)) for (k in listOf(1, 4)) {
                val cfg = b.copy(noiseFilter = n, detailBoost = d, smoothing = k)
                val on = render(cfg)
                val got = buildReadings(on, cfg, 19.8, null, 1 to 2, withProfile = true)
                assertFalse("noise $n detail $d: sensor-size picture", off.pixels.contentEquals(on.pixels))
                assertEquals(want.copy(profile = null), got.copy(profile = null))
                assertTrue(want.profile!!.contentEquals(got.profile!!))
                assertEquals(off.rangeLo, on.rangeLo)
                assertEquals(off.rangeHi, on.rangeHi)
                assertArrayEquals(frame, on.heldFrame)
            }
        }
    }

    @Test fun theIsothermStaysOnTheUnfilteredValues() {
        for (k in listOf(1, 2, 4)) {
            val cfg = base.copy(alarmHighRaw = 18750, smoothing = k)
            val off = isoHigh(render(cfg).outPixels)
            assertTrue(off.any { it } && off.any { !it })
            assertArrayEquals("${k}x", off, isoHigh(render(cfg.copy(noiseFilter = true, detailBoost = true)).outPixels))
        }
    }

    @Test fun differenceModeIsNotFiltered() {
        val cfg = base.copy(diff = DiffConfig(ShortArray(W * H) { (frame[it] - it % 5).toShort() }, null))
        assertArrayEquals(render(cfg).pixels, render(cfg.copy(noiseFilter = true, detailBoost = true)).pixels)
    }
}
