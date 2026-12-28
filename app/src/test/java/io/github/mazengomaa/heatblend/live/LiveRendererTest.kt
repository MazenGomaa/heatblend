package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.HIGH_GAIN_RAW_MAX
import io.github.mazengomaa.heatblend.core.ISO_HIGH
import io.github.mazengomaa.heatblend.core.ISO_LOW
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.core.ToolStats
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.lut
import io.github.mazengomaa.heatblend.core.measure
import org.junit.Assert.*
import org.junit.Test

class LiveRendererTest {
    private fun real() = TestFrames.raw("iron_01.bin")
    private fun blank() = ShortArray(W * H) { 0x8000.toShort() }

    @Test fun renderFillsPixelsAndRange() {
        val t = real()
        val r = LiveRenderer(t, { false }, { false })
        assertTrue(r.renderFrame() === RenderResult.Rendered)
        assertTrue(r.pixels.distinct().size > 1)
        assertTrue(r.range.lo < r.range.hi)
    }

    @Test fun blankFrameKeepsPreviousBitmap() {
        val t = real()
        val r = LiveRenderer(t, { false }, { false })
        r.renderFrame()
        val before = r.pixels.copyOf()
        blank().copyInto(t)
        assertTrue(r.renderFrame() === RenderResult.HeldBlank)
        assertArrayEquals(before, r.pixels)
    }

    @Test fun calibratingFrameHolds() {
        val t = real()
        var ffc = false
        val r = LiveRenderer(t, { ffc }, { false })
        r.renderFrame()
        val before = r.pixels.copyOf()
        val lo = r.range.lo; val hi = r.range.hi
        for (i in t.indices) t[i] = (t[i] + 500).toShort()
        ffc = true
        assertTrue(r.renderFrame() === RenderResult.HeldCalibrating)
        assertArrayEquals(before, r.pixels)
        assertEquals(lo, r.range.lo); assertEquals(hi, r.range.hi)
    }

    @Test fun heldTimeIsTheAcceptedFramesArrivalTime() {
        val t = real()
        var ffc = false
        var time = 0L
        val r = LiveRenderer({ dest, out -> t.copyInto(dest); out[0] = time; ffc }, { false })
        assertEquals(0L, r.heldTimeNs)
        time = 1_000L; r.renderFrame()
        assertEquals(1_000L, r.heldTimeNs)
        time = 2_000L; ffc = true; r.renderFrame() // dropped: the held frame (and its time) stay
        assertEquals(1_000L, r.heldTimeNs)
        time = 3_000L; ffc = false; r.renderFrame(fresh = false) // re-process: no new snapshot
        assertEquals(1_000L, r.heldTimeNs)
        r.renderFrame()
        assertEquals(3_000L, r.heldTimeNs)
    }

    @Test fun copyHeldIsTheLastAcceptedFrameNeverACalibratingOne() {
        val t = real()
        var ffc = false
        val r = LiveRenderer(t, { ffc }, { false })
        val dest = ShortArray(W * H)
        assertFalse(r.copyHeld(dest)) // nothing accepted yet
        r.renderFrame()
        val good = t.copyOf()
        assertTrue(r.copyHeld(dest))
        assertArrayEquals(good, dest)
        for (i in t.indices) t[i] = (t[i] + 500).toShort()
        ffc = true
        r.renderFrame() // held: the shutter frame never becomes the held one
        blank().copyInto(t)
        ffc = false
        r.renderFrame()
        assertTrue(r.copyHeld(dest))
        assertArrayEquals(good, dest)
    }

    @Test fun extremesUpdatedOnlyOnRender() {
        val t = real()
        var ffc = false
        val r = LiveRenderer(t, { ffc }, { false })
        r.renderFrame()
        val hot = r.extremes.hotRaw
        for (i in t.indices) t[i] = (t[i] + 500).toShort()
        ffc = true
        r.renderFrame()
        assertEquals(hot, r.extremes.hotRaw)
        ffc = false
        r.renderFrame()
        assertEquals(hot + 500, r.extremes.hotRaw)
    }

    @Test fun highGainFeedsExtremes() {
        val t = real()
        t[0] = 30000.toShort()
        val r = LiveRenderer(t, { false }, { true })
        r.renderFrame()
        assertTrue(r.extremes.hotOverRange)
    }

    /** Bytes allocated by this thread, via reflection (java.management is not on the Android compile classpath). */
    private fun allocated(): Long {
        val mx = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        val m = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
        m.isAccessible = true
        return m.invoke(mx, Thread.currentThread().id) as Long
    }

    @Test fun blankWinsOverCalibrating() {
        val r = LiveRenderer(blank(), { true }, { false })
        assertTrue(r.renderFrame() === RenderResult.HeldBlank)
    }

    @Test fun renderDoesNotAllocate() {
        val t = real()
        val r = LiveRenderer(t, { false }, { false })
        assertTrue(r.pixels.all { it == 0 })
        assertTrue(r.renderFrame() === RenderResult.Rendered)
        assertTrue(r.pixels.any { it != 0 })
        repeat(50) { r.renderFrame() } // warm up
        val before = allocated()
        repeat(200) { assertTrue(r.renderFrame() === RenderResult.Rendered) }
        val delta = allocated() - before
        assertTrue("allocated $delta bytes", delta < 4096)
    }

    @Test fun statsCountWithinLastSecond() {
        var now = 0L
        val s = RenderStats { now }
        s.onRender(); s.onRender(); s.onSkipped()
        assertEquals(Pair(2, 1), s.snapshot())
        now = 1500
        s.onRender()
        assertEquals(Pair(1, 0), s.snapshot())
    }

    @Test fun notReadyHoldsAsCalibratingAndLeavesRangeAlone() {
        val t = real()
        var ready = false
        val r = LiveRenderer(t, { false }, { false }, { ready })
        assertTrue(r.renderFrame() === RenderResult.HeldCalibrating)
        assertTrue(r.pixels.all { it == 0 })
        ready = true
        assertTrue(r.renderFrame() === RenderResult.Rendered)
    }

    @Test fun blankWinsOverNotReady() {
        val t = blank()
        val r = LiveRenderer(t, { false }, { false }, { false })
        assertTrue(r.renderFrame() === RenderResult.HeldBlank)
    }

    // ---- A2a: render config, tools, isotherm, freeze, flatten ----

    private val scale = TempScale(Gain.HIGH, TempUnit.C)
    private fun rawOf(c: Double) = Math.round((c + 273.15) * 64).toInt()

    /** 20 C at the left edge rising to 40 C at the right edge. */
    private fun ramp() = ShortArray(W * H) { i -> (rawOf(20.0) + (i % W) * (rawOf(40.0) - rawOf(20.0)) / (W - 1)).toShort() }

    private class Holder(var cfg: RenderConfig) { val get: () -> RenderConfig = { cfg } }

    private fun renderer(t: ShortArray, cfg: Holder, highGain: Boolean = true) =
        LiveRenderer(t, { false }, { highGain }, { true }, cfg.get)

    private val tools = listOf(
        MeasureTool(1, "S1", Shape.Spot(40, 50)),
        MeasureTool(2, "B1", Shape.Box(100, 20, 140, 60)),
        MeasureTool(3, "L1", Shape.Line(0, 96, 255, 96)),
    )

    private fun readingsOf(r: LiveRenderer): List<Any> {
        val e = r.extremes
        val l = mutableListOf<Any>(e.hotRaw, e.hotX, e.hotY, e.coldRaw, e.coldX, e.coldY, e.centreRaw, e.hotOverRange)
        for (k in 0 until r.toolCount) r.toolStats[k].let { l.addAll(listOf(it.minRaw, it.maxRaw, it.avgRaw, it.count, it.overRange)) }
        l.add(r.profileCount)
        for (k in 0 until r.profileCount) l.add(r.profile[k])
        return l
    }

    @Test fun manualRangeIsUsedVerbatim() {
        val t = ramp()
        val r = renderer(t, Holder(RenderConfig(rangeMode = RangeMode.Manual(25.0, 35.0), scale = scale)))
        assertTrue(r.renderFrame() === RenderResult.Rendered)
        assertEquals(rawOf(25.0), r.rangeLo)
        assertEquals(rawOf(35.0), r.rangeHi)
        val iron = lut(PaletteId.IRON)
        assertEquals(iron[0], r.pixels[0]) // 20 C is below the manual low
        assertEquals(iron[255], r.pixels[W - 1]) // 40 C is above the manual high
    }

    @Test fun manualRangeUsesCalibratedCelsius() {
        val t = ramp()
        val cal = TempScale(Gain.HIGH, TempUnit.F, Correction(2.0, 1.0))
        val r = renderer(t, Holder(RenderConfig(rangeMode = RangeMode.Manual(25.0, 35.0), scale = cal)))
        r.renderFrame()
        assertEquals(rawOf(23.0), r.rangeLo) // shown 25 C = camera 23 C; Manual is degrees C even in F
        assertEquals(rawOf(33.0), r.rangeHi)
    }

    @Test fun autoRangeReportedAsRangeUsed() {
        val r = renderer(ramp(), Holder(RenderConfig(scale = scale)))
        r.renderFrame()
        assertEquals(r.range.lo, r.rangeLo); assertEquals(r.range.hi, r.rangeHi)
    }

    @Test fun paletteChangesPixelsNotReadings() {
        val t = real()
        val a = renderer(t, Holder(RenderConfig(palette = PaletteId.IRON, scale = scale, tools = tools)))
        val b = renderer(t, Holder(RenderConfig(palette = PaletteId.RAINBOW, scale = scale, tools = tools)))
        a.renderFrame(); b.renderFrame()
        assertFalse(a.pixels.contentEquals(b.pixels))
        assertEquals(readingsOf(a), readingsOf(b))
        assertEquals(a.rangeLo, b.rangeLo); assertEquals(a.rangeHi, b.rangeHi)
    }

    @Test fun isothermAppliedAfterPalette() {
        val t = ramp()
        val r = renderer(t, Holder(RenderConfig(scale = scale, alarmHighRaw = rawOf(35.0), alarmLowRaw = rawOf(22.0))))
        r.renderFrame()
        assertEquals(ISO_HIGH, r.pixels[W - 1])
        assertEquals(ISO_LOW, r.pixels[0])
        val mid = r.pixels[W / 2]
        assertTrue(mid != ISO_HIGH && mid != ISO_LOW)
        assertTrue(lut(PaletteId.IRON).contains(mid))
        assertTrue(r.alarmHigh); assertTrue(r.alarmLow)
    }

    @Test fun alarmsOffWhenUnsetOrNotReached() {
        val h = Holder(RenderConfig(scale = scale))
        val r = renderer(ramp(), h)
        r.renderFrame()
        assertFalse(r.alarmHigh); assertFalse(r.alarmLow)
        h.cfg = RenderConfig(scale = scale, alarmHighRaw = rawOf(45.0), alarmLowRaw = rawOf(15.0))
        r.renderFrame()
        assertFalse(r.alarmHigh); assertFalse(r.alarmLow)
    }

    @Test fun toolsMeasuredEachFrame() {
        val t = ramp()
        val r = renderer(t, Holder(RenderConfig(scale = scale, tools = tools)))
        r.renderFrame()
        assertEquals(3, r.toolCount)
        val want = ToolStats()
        for (k in tools.indices) {
            measure(tools[k].shape, t, true, want)
            assertEquals(want.avgRaw, r.toolStats[k].avgRaw, 1e-9)
            assertEquals(want.maxRaw, r.toolStats[k].maxRaw)
        }
        assertEquals(W, r.profileCount)
        assertEquals(t[96 * W + 10].toInt(), r.profile[10])
        for (i in t.indices) t[i] = (t[i] + 100).toShort()
        r.renderFrame()
        measure(tools[1].shape, t, true, want)
        assertEquals(want.avgRaw, r.toolStats[1].avgRaw, 1e-9)
        assertEquals(t[96 * W + 10].toInt(), r.profile[10])
    }

    @Test fun noLineNoProfile() {
        val r = renderer(ramp(), Holder(RenderConfig(scale = scale, tools = tools.take(2))))
        r.renderFrame()
        assertEquals(0, r.profileCount)
    }

    @Test fun moreThanMaxToolsMeasuresOnlySix() {
        val many = (1..8).map { MeasureTool(it, "S$it", Shape.Spot(it * 10, 10)) }
        val r = renderer(ramp(), Holder(RenderConfig(scale = scale, tools = many)))
        r.renderFrame()
        assertEquals(6, r.toolCount)
        assertEquals(6, r.toolStats.size)
    }

    @Test fun frozenRenderReusesHeldFrame() {
        val t = ramp()
        var calls = 0
        var readyCalls = 0
        val h = Holder(RenderConfig(scale = scale, tools = tools))
        val r = LiveRenderer({ dest, _ -> calls++; t.copyInto(dest); false }, { true }, { readyCalls++; true }, h.get)
        assertTrue(r.renderFrame() === RenderResult.Rendered)
        assertEquals(1, calls); assertEquals(1, readyCalls)
        val before = readingsOf(r)
        val pixels = r.pixels.copyOf()
        for (i in t.indices) t[i] = (t[i] + 700).toShort()
        assertTrue(r.renderFrame(fresh = false) === RenderResult.Rendered)
        assertEquals(1, calls); assertEquals(1, readyCalls) // a frozen render consults neither source nor ready
        assertEquals(before, readingsOf(r))
        assertArrayEquals(pixels, r.pixels)
        r.renderFrame()
        assertEquals(2, calls)
        assertFalse(before == readingsOf(r))
    }

    @Test fun frozenRenderIgnoresLaterBlankAndCalibratingFrames() {
        val t = ramp()
        var ffc = false
        val r = LiveRenderer(t, { ffc }, { true }, { true }, Holder(RenderConfig(scale = scale)).get)
        r.renderFrame()
        val hot = r.extremes.hotRaw
        for (i in t.indices) t[i] = (t[i] + 700).toShort()
        ffc = true
        assertTrue(r.renderFrame() === RenderResult.HeldCalibrating)
        blank().copyInto(t)
        assertTrue(r.renderFrame() === RenderResult.HeldBlank)
        assertTrue(r.renderFrame(fresh = false) === RenderResult.Rendered) // the last good frame, not the blank one
        assertEquals(hot, r.extremes.hotRaw)
    }

    @Test fun settingsChangeWhileFrozenRerenders() {
        val t = ramp()
        val h = Holder(RenderConfig(scale = scale, tools = tools))
        val r = renderer(t, h)
        r.renderFrame()
        val before = readingsOf(r)
        val pixels = r.pixels.copyOf()
        val lo = r.rangeLo; val hi = r.rangeHi
        for (i in t.indices) t[i] = (t[i] + 700).toShort()
        h.cfg = h.cfg.copy(palette = PaletteId.WHITE_HOT)
        assertTrue(r.renderFrame(fresh = false) === RenderResult.Rendered)
        assertFalse(pixels.contentEquals(r.pixels))
        assertEquals(before, readingsOf(r))
        assertEquals(lo, r.rangeLo); assertEquals(hi, r.rangeHi) // a frozen Auto range does not drift
        h.cfg = h.cfg.copy(rangeMode = RangeMode.Manual(30.0, 31.0))
        r.renderFrame(fresh = false)
        assertEquals(rawOf(30.0), r.rangeLo)
        assertEquals(before, readingsOf(r))
    }

    @Test fun noFrameYetFrozenIsBlank() {
        var calls = 0
        var readyCalls = 0
        val r = LiveRenderer({ _, _ -> calls++; false }, { true }, { readyCalls++; true }, { RenderConfig(scale = scale) })
        assertTrue(r.renderFrame(fresh = false) === RenderResult.HeldBlank)
        assertEquals(0, calls); assertEquals(0, readyCalls)
        assertTrue(r.pixels.all { it == 0 })
    }

    @Test fun flatOffsetsChangeReadingsButOverRangeUsesOriginal() {
        val t = ShortArray(W * H) { 20000 }
        val p = 50 * W + 60
        val q = 120 * W + 200
        t[p] = 29_400.toShort()
        t[q] = 29_000.toShort()
        val offsets = IntArray(W * H)
        offsets[p] = 400
        offsets[q] = -400
        offsets[0] = 25000 // clamps at 0, never wraps
        val h = Holder(
            RenderConfig(
                scale = scale, flatOffsets = offsets,
                tools = listOf(MeasureTool(1, "S1", Shape.Spot(60, 50)), MeasureTool(2, "S2", Shape.Spot(200, 120))),
            ),
        )
        val r = renderer(t, h)
        r.renderFrame()
        assertTrue(r.extremes.hotOverRange)
        assertEquals(60, r.extremes.hotX); assertEquals(50, r.extremes.hotY)
        assertEquals(29_000, r.extremes.hotRaw) // the reading is flattened
        assertEquals(0, r.extremes.coldRaw)
        assertTrue(r.toolStats[0].overRange)
        assertEquals(29_000, r.toolStats[0].maxRaw)
        assertFalse(r.toolStats[1].overRange) // 29,400 after flatten, but not saturated
        assertEquals(29_400, r.toolStats[1].maxRaw)
        h.cfg = h.cfg.copy(flatOffsets = null)
        r.renderFrame(fresh = false)
        assertEquals(29_400, r.extremes.hotRaw)
    }

    @Test fun alarmHighTriggersOnOverRange() {
        val t = ShortArray(W * H) { 20000 }
        val p = 10 * W + 10
        t[p] = HIGH_GAIN_RAW_MAX.toShort()
        val offsets = IntArray(W * H).also { it[p] = 2000 }
        val r = renderer(t, Holder(RenderConfig(scale = scale, alarmHighRaw = 40_000, flatOffsets = offsets)))
        r.renderFrame()
        assertTrue(r.alarmHigh)
        assertEquals(ISO_HIGH, r.pixels[p]) // saturated pixels are always above a high threshold
        assertFalse(r.pixels[p + 1] == ISO_HIGH)
        t[p] = 20000
        r.renderFrame()
        assertFalse(r.alarmHigh)
    }

    @Test fun lowGainHasNoOverRangeAlarm() {
        val t = ShortArray(W * H) { 20000 }
        t[5] = HIGH_GAIN_RAW_MAX.toShort()
        val r = renderer(t, Holder(RenderConfig(scale = scale, alarmHighRaw = 40_000)), highGain = false)
        r.renderFrame()
        assertFalse(r.alarmHigh)
        assertFalse(r.pixels[5] == ISO_HIGH)
    }

    @Test fun lowGainShowsNoOverRangeTextAt29328() {
        val t = ShortArray(W * H) { 20000 }
        // 185.1 C (the HIGH-gain ceiling, an ordinary value in LOW gain) around the spot, one pixel at 351.9 C
        for (y in 0 until 16) for (x in 0 until 16) t[y * W + x] = HIGH_GAIN_RAW_MAX.toShort()
        t[100 * W + 200] = 40_000.toShort()
        val tools = listOf(MeasureTool(1, "S1", Shape.Spot(5, 5)))
        val low = RenderConfig(scale = TempScale(Gain.LOW, TempUnit.C), tools = tools)
        val r = renderer(t, Holder(low), highGain = false)
        r.renderFrame()
        assertFalse(r.extremes.hotOverRange)
        val rd = buildReadings(r, low, null, null, null, withProfile = false)
        assertEquals("351.9 C", rd.hotText)
        assertEquals("S1 185.1 C", rd.toolRows.single().text)
        // the same frame in HIGH gain is over range
        val high = RenderConfig(scale = TempScale(Gain.HIGH, TempUnit.C), tools = tools)
        val rh = renderer(t, Holder(high), highGain = true)
        rh.renderFrame()
        assertTrue(buildReadings(rh, high, null, null, null, withProfile = false).hotText.startsWith(">185"))
    }

    @Test fun fullConfigRenderDoesNotAllocate() {
        val t = real()
        val cfg = RenderConfig(
            palette = PaletteId.RAINBOW, rangeMode = RangeMode.Manual(10.0, 40.0), scale = scale,
            alarmHighRaw = 40_000, alarmLowRaw = rawOf(15.0), flatOffsets = IntArray(W * H) { it % 7 - 3 }, tools = tools,
        )
        val r = renderer(t, Holder(cfg))
        repeat(50) { r.renderFrame(); r.renderFrame(fresh = false) }
        val before = allocated()
        repeat(100) { r.renderFrame(); r.renderFrame(fresh = false) }
        val delta = allocated() - before
        assertTrue("allocated $delta bytes", delta < 4096)
    }

    @Test fun autoAfterManualWhileFrozenPrimesFromHeldFrame() {
        val t = real()
        val h = Holder(RenderConfig(scale = scale))
        val r = renderer(t, h)
        r.renderFrame() // Auto primes on the first frame
        h.cfg = h.cfg.copy(rangeMode = RangeMode.Manual(10.0, 40.0))
        for (i in t.indices) t[i] = (t[i] + 1500).toShort()
        r.renderFrame() // Manual on a different frame
        h.cfg = h.cfg.copy(rangeMode = RangeMode.Auto)
        assertTrue(r.renderFrame(fresh = false) === RenderResult.Rendered) // frozen, back to Auto
        val want = io.github.mazengomaa.heatblend.core.AutoRange().also { it.update(t) }
        assertEquals(want.lo, r.rangeLo)
        assertEquals(want.hi, r.rangeHi)
    }
}
