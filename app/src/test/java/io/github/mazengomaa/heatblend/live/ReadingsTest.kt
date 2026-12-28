package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.RangeMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingsTest {
    private val base = 19_402 // 30.00625 C
    private fun rawOf(c: Double) = Math.round((c + 273.15) * 64).toInt()
    private fun frame() = ShortArray(W * H) { base.toShort() }
    private fun ShortArray.set(x: Int, y: Int, raw: Int) { this[y * W + x] = raw.toShort() }

    private fun render(t: ShortArray, cfg: RenderConfig): LiveRenderer =
        LiveRenderer(t, { false }, { true }, config = { cfg }).also { it.renderFrame() }

    private fun cfg(unit: TempUnit = TempUnit.C, tools: List<MeasureTool> = emptyList(), hi: Double? = null, lo: Double? = null): RenderConfig {
        val s = TempScale(Gain.HIGH, unit)
        return RenderConfig(
            scale = s, tools = tools,
            alarmHighRaw = hi?.let { Math.round(s.celsiusToRaw(it)).toInt() },
            alarmLowRaw = lo?.let { Math.round(s.celsiusToRaw(it)).toInt() },
        )
    }

    private val spot = MeasureTool(1, "S1", Shape.Spot(40, 50))
    private val box = MeasureTool(2, "B1", Shape.Box(140, 60, 100, 20)) // dragged up and left

    @Test fun toolRowsFormat() {
        val t = frame(); t.set(110, 30, rawOf(45.0)); t.set(120, 40, rawOf(21.0))
        val c = cfg(tools = listOf(spot, box))
        val rd = buildReadings(render(t, c), c, null, null, null, withProfile = false)
        assertEquals(listOf(1 to "S1", 2 to "B1"), rd.toolRows.map { it.id to it.label })
        assertEquals(listOf("S1 30.0 C", "B1 max 45.0 / min 21.0 / avg 30.0 C"), rd.toolRows.map { it.text })
        assertNull(rd.deltaText); assertNull(rd.alarm); assertNull(rd.profile)
    }

    @Test fun gridCellsMatchTheRowText() {
        val t = frame(); t.set(110, 30, rawOf(45.0)); t.set(120, 40, rawOf(21.0))
        val c = cfg(tools = listOf(spot, box))
        val rd = buildReadings(render(t, c), c, null, null, null, withProfile = false)
        assertEquals(listOf("", "", "30.0"), rd.toolRows[0].let { listOf(it.maxText, it.minText, it.avgText) })
        assertEquals(listOf("45.0", "21.0", "30.0"), rd.toolRows[1].let { listOf(it.maxText, it.minText, it.avgText) })
    }

    @Test fun gridCellsShowOverRange() {
        val t = frame(); t.set(110, 30, 29_400)
        val c = cfg(tools = listOf(box))
        val row = buildReadings(render(t, c), c, null, null, null, withProfile = false).toolRows[0]
        assertEquals(listOf(">185", "30.0", ">30.1"), listOf(row.maxText, row.minText, row.avgText))
    }

    @Test fun overRangeInsideToolShowsMaxAndPrefixesAvg() {
        val t = frame(); t.set(110, 30, 29_400)
        val c = cfg(tools = listOf(box))
        val rd = buildReadings(render(t, c), c, null, null, null, withProfile = false)
        assertEquals("B1 max >185 / min 30.0 / avg >30.1 C", rd.toolRows[0].text)
        assertEquals(">185 C", rd.hotText)
    }

    @Test fun saturatedSpotIsOverRangeText() {
        val t = frame(); for (y in 49..51) for (x in 39..41) t.set(x, y, 30_000)
        val c = cfg(tools = listOf(spot))
        assertEquals("S1 >185 C", buildReadings(render(t, c), c, null, null, null, false).toolRows[0].text)
        t.set(40, 50, 30_000); for (y in 49..51) for (x in 39..41) if (x != 40 || y != 50) t.set(x, y, base)
        t.set(39, 49, 30_000); t.set(41, 51, 30_000) // 3 of 9 saturated: the trimmed mean is a lower bound
        val r2 = render(t, c)
        assertTrue(buildReadings(r2, c, null, null, null, false).toolRows[0].text.startsWith("S1 >"))
    }

    @Test fun fahrenheitEverywhere() {
        val t = frame(); t.set(110, 30, 29_400)
        val c = cfg(unit = TempUnit.F, tools = listOf(spot, box), hi = 40.0)
        val rd = buildReadings(render(t, c), c, 40.0, null, null, false)
        assertEquals("S1 86.0 F", rd.toolRows[0].text)
        assertEquals("B1 max >365 / min 86.0 / avg >86.2 F", rd.toolRows[1].text)
        assertEquals(">365 F", rd.hotText)
        assertTrue(rd.coldText.endsWith(" F")); assertTrue(rd.centreText.endsWith(" F"))
        assertTrue(rd.loText.endsWith(" F")); assertTrue(rd.hiText.endsWith(" F"))
        assertEquals("Above 104.0 F", rd.alarm)
    }

    @Test fun deltaRowUsesPrimaryValues() {
        val t = frame(); for (y in 49..51) for (x in 199..201) t.set(x, y, 19_606) // 33.19375 C
        val s2 = MeasureTool(3, "S2", Shape.Spot(200, 50))
        val c = cfg(tools = listOf(spot, s2))
        val r = render(t, c)
        assertEquals("S2 \u2212 S1 = +3.2 C", buildReadings(r, c, null, null, 3 to 1, false).deltaText)
        assertEquals("S1 \u2212 S2 = -3.2 C", buildReadings(r, c, null, null, 1 to 3, false).deltaText)
        assertNull(buildReadings(r, c, null, null, 1 to 9, false).deltaText) // a removed tool: no row
        val cf = cfg(unit = TempUnit.F, tools = listOf(spot, s2))
        assertEquals("S2 \u2212 S1 = +5.7 F", buildReadings(render(t, cf), cf, null, null, 3 to 1, false).deltaText)
    }

    @Test fun deltaWithOverRangeToolSaysSo() {
        val t = frame(); t.set(110, 30, 29_400)
        val c = cfg(tools = listOf(spot, box))
        assertEquals("B1 \u2212 S1 = over range", buildReadings(render(t, c), c, null, null, 2 to 1, false).deltaText)
    }

    @Test fun alarmTexts() {
        val t = frame(); t.set(5, 5, rawOf(21.0))
        val c = cfg(hi = 60.0, lo = 25.0)
        assertEquals("Below 25.0 C", buildReadings(render(t, c), c, 60.0, 25.0, null, false).alarm)
        t.set(6, 6, rawOf(70.0))
        assertEquals("Above 60.0 C", buildReadings(render(t, c), c, 60.0, 25.0, null, false).alarm)
        val off = cfg()
        assertNull(buildReadings(render(t, off), off, null, null, null, false).alarm)
    }

    /** L-M13: a threshold above what the range reads trips on a saturated picture, and says why. */
    @Test fun aHighAlarmAboveTheRangeSaysOverRange() {
        val t = frame(); t.set(6, 6, 29_400)
        val far = cfg(hi = 300.0)
        assertEquals("Over range", buildReadings(render(t, far), far, 300.0, null, null, false).alarm)
        val near = cfg(hi = 60.0)
        assertEquals("Above 60.0 C", buildReadings(render(t, near), near, 60.0, null, null, false).alarm)
    }

    @Test fun alarmClearanceIsTheNearestThreshold() {
        val t = frame(); t.set(5, 5, rawOf(28.0)); t.set(6, 6, rawOf(55.0))
        fun clear(hi: Double?, lo: Double?) = cfg(hi = hi, lo = lo).let { buildReadings(render(t, it), it, hi, lo, null, false).alarmClearC }
        assertEquals(5.0, clear(60.0, 20.0), 0.05)
        assertEquals(3.0, clear(60.0, 25.0), 0.05)
        assertEquals(130.1, clear(300.0, null), 0.05) // from the saturation level, where it trips
        assertEquals(Double.POSITIVE_INFINITY, clear(null, null), 0.0)
    }

    @Test fun profileCopiedOnlyWhenAsked() {
        val t = frame(); t.set(10, 96, rawOf(50.0))
        val c = cfg(tools = listOf(MeasureTool(1, "L1", Shape.Line(0, 96, 20, 96))))
        val r = render(t, c)
        assertNull(buildReadings(r, c, null, null, null, withProfile = false).profile)
        val p = buildReadings(r, c, null, null, null, withProfile = true).profile!!
        assertEquals(21, p.size)
        assertEquals(rawOf(50.0), p[10]); assertEquals(base, p[0])
        assertArrayEquals(r.profile.copyOf(r.profileCount), p)
        val noLine = cfg(tools = listOf(spot))
        assertNull(buildReadings(render(t, noLine), noLine, null, null, null, withProfile = true).profile)
    }

    @Test fun smallTargetFlag() {
        val t = frame()
        val c = cfg()
        assertFalse(buildReadings(render(t, c), c, null, null, null, false).smallTarget)
        t.set(128, 96, rawOf(80.0))
        assertTrue(buildReadings(render(t, c), c, null, null, null, false).smallTarget)
    }

    @Test fun compactLabelsAndAreaMinMax() {
        val t = frame(); t.set(110, 30, rawOf(45.0)); t.set(120, 40, rawOf(21.0))
        val c = cfg(tools = listOf(spot, box))
        val rows = buildReadings(render(t, c), c, null, null, null, withProfile = false).toolRows
        assertEquals("S1 30.0", rows[0].short)
        assertFalse(rows[0].area)
        assertEquals("B1 max 45.0", rows[1].short)
        assertTrue(rows[1].area)
        assertEquals(110 to 30, rows[1].maxX to rows[1].maxY)
        assertEquals(120 to 40, rows[1].minX to rows[1].minY)
        val tf = frame(); tf.set(110, 30, 29_400)
        val cf = cfg(unit = TempUnit.F, tools = listOf(spot, box))
        assertEquals("B1 max >365", buildReadings(render(tf, cf), cf, null, null, null, false).toolRows[1].short)
        assertEquals("S1 86.0", buildReadings(render(tf, cf), cf, null, null, null, false).toolRows[0].short)
    }

    @Test fun profileEndTexts() {
        val t = frame(); t.set(10, 96, rawOf(50.0)); t.set(12, 96, rawOf(20.0))
        val c = cfg(tools = listOf(MeasureTool(1, "L1", Shape.Line(0, 96, 20, 96))))
        val rd = buildReadings(render(t, c), c, null, null, null, withProfile = true)
        assertEquals("50.0 C", rd.profileMaxText); assertEquals("20.0 C", rd.profileMinText)
        assertNull(buildReadings(render(t, c), c, null, null, null, withProfile = false).profileMaxText)
        t.set(5, 96, 29_400)
        assertEquals(">185 C", buildReadings(render(t, c), c, null, null, null, withProfile = true).profileMaxText)
    }

    @Test fun lockRangeIsTheRenderedRange() {
        val t = frame(); t.set(5, 5, rawOf(20.0)); t.set(6, 6, rawOf(40.0))
        val c = cfg(unit = TempUnit.F)
        val r = render(t, c)
        val lock = buildReadings(r, c, null, null, null, false).lockRange!!
        assertEquals(c.scale.celsius(r.rangeLo.toDouble()), lock.loC, 1e-9) // stored in C whatever the unit
        assertEquals(c.scale.celsius(r.rangeHi.toDouble()), lock.hiC, 1e-9)
        val m = cfg().copy(rangeMode = RangeMode.Manual(20.0, 40.0))
        val lm = buildReadings(render(t, m), m, null, null, null, false).lockRange!!
        assertEquals(20.0, lm.loC, 0.02); assertEquals(40.0, lm.hiC, 0.02)
    }

    @Test fun partlySaturatedCentreIsALowerBound() {
        val t = frame(); t.set(W / 2, H / 2, 30_000) // 1 of 25: mean 19,825.92 = 36.63 C
        val c = cfg()
        assertEquals(">36.6 C", buildReadings(render(t, c), c, null, null, null, false).centreText)
        for (y in H / 2 - 2..H / 2 + 2) for (x in W / 2 - 2..W / 2 + 2) t.set(x, y, 30_000)
        assertEquals(">185 C", buildReadings(render(t, c), c, null, null, null, false).centreText)
        assertEquals("30.0 C", buildReadings(render(frame(), c), c, null, null, null, false).centreText)
    }

    @Test fun manualRangeAbove185LabelsTheManualValues() {
        val t = frame()
        val m = cfg().copy(rangeMode = RangeMode.Manual(20.0, 200.0))
        val rd = buildReadings(render(t, m), m, null, null, null, false)
        assertEquals("20.0 C", rd.loText); assertEquals("200.0 C", rd.hiText)
        val mf = cfg(unit = TempUnit.F).copy(rangeMode = RangeMode.Manual(20.0, 200.0))
        assertEquals("392.0 F", buildReadings(render(t, mf), mf, null, null, null, false).hiText)
    }
}
