package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class TempLogTest {
    private val hot = LogSource("hot", "Hottest")
    private val s1 = LogSource("tool:1", "S1")
    private val delta = LogSource("delta", "S1-S2", difference = true)
    private val utc = TimeZone.getTimeZone("UTC")

    // 2026-11-10T12:00:00Z
    private val wall = 1_794_312_000_000L

    private fun log(vararg src: LogSource, intervalMs: Long = 1000, capacityMs: Long = TempLog.MAX_SPAN_MS) =
        TempLog(src.toList(), intervalMs, startWallMs = wall, startMs = 10_000, capacityMs = capacityMs)

    /** Frames every 40 ms (25 fps) from [fromMs] to [toMs] inclusive, all reading [v]. */
    private fun TempLog.frames(fromMs: Long, toMs: Long, v: Double) {
        var t = fromMs
        while (t <= toMs) { offer(t, doubleArrayOf(v)); t += 40 }
    }

    private fun times(l: TempLog) = LongArray(l.size) { l.elapsedMs(it) }

    @Test fun samplesAtTheIntervalFromTheFirstFrame() {
        val l = log(hot)
        l.frames(10_000, 15_000, 20.0)
        assertArrayEquals(longArrayOf(0, 1000, 2000, 3000, 4000, 5000), times(l))
    }

    @Test fun halfSecondIntervalAndNoBurstAfterAStall() {
        val l = log(hot, intervalMs = 500)
        l.frames(10_000, 11_000, 20.0) // 0, 520 (first frame after 500), 1000: the due times stay on the 500 ms grid
        l.frames(13_020, 13_600, 20.0) // a 2 s stall: one sample at 3020, then the first frame at or after 3520 (no catch-up burst)
        assertArrayEquals(longArrayOf(0, 520, 1000, 3020, 3540), times(l))
    }

    @Test fun aDisconnectInsertsAGap() {
        val l = log(hot)
        l.frames(10_000, 12_000, 20.0) // 0, 1000, 2000
        l.gap(12_500, "camera disconnected")
        l.frames(16_040, 17_100, 21.0) // first frame after the reconnect is taken at once
        assertArrayEquals(longArrayOf(0, 1000, 2000, 6040, 7040), times(l))
        assertFalse(l.gapBefore(2))
        assertTrue(l.gapBefore(3))
        val csv = l.csv(TempUnit.C, listOf("ε 0.95, Cal off, gain HIGH"), utc).lines()
        val gapAt = csv.indexOfFirst { it.startsWith("# gap") }
        assertTrue(csv[gapAt - 1].startsWith("2026-11-10T12:00:02.000Z,2.0,"))
        assertEquals("# gap: camera disconnected at 2026-11-10T12:00:02.500Z", csv[gapAt])
        assertTrue(csv[gapAt + 1].startsWith("2026-11-10T12:00:06.040Z,6.0,"))
    }

    @Test fun csvInFahrenheitWithMetadata() {
        val l = log(hot, s1, delta)
        l.offer(10_000, doubleArrayOf(20.0, 37.0, 2.0))
        l.offer(11_000, doubleArrayOf(21.5, Double.POSITIVE_INFINITY, Double.NaN))
        val csv = l.csv(TempUnit.F, listOf("ε 0.95, Cal +1.8 C, gain HIGH"), utc).trimEnd().lines()
        assertEquals("# HeatBlend temperature log", csv[0])
        assertEquals("# ε 0.95, Cal +1.8 C, gain HIGH", csv[1])
        assertEquals("# interval 1 s, unit F, started 2026-11-10T12:00:00.000Z", csv[2])
        assertEquals("time_iso,elapsed_s,Hottest,S1,S1-S2", csv[3])
        // A difference in F is d * 9/5 (no +32); over-range shows as the saturation text; no value is an empty cell.
        assertEquals("2026-11-10T12:00:00.000Z,0.0,68.00,98.60,3.60", csv[4])
        assertEquals("2026-11-10T12:00:01.000Z,1.0,70.70,>365,", csv[5])
        assertEquals(6, csv.size)
    }

    @Test fun overRangeTextInCelsius() {
        val l = log(hot)
        l.offer(10_000, doubleArrayOf(Double.POSITIVE_INFINITY))
        assertTrue(l.csv(TempUnit.C, emptyList(), utc).trimEnd().endsWith(",0.0,>185"))
        assertEquals(">185", TempLog.text(Double.POSITIVE_INFINITY, TempUnit.C, false))
        assertEquals("--", TempLog.text(Double.NaN, TempUnit.C, false))
        assertEquals("68.0", TempLog.text(20.0, TempUnit.F, false))
        assertEquals("+3.6", TempLog.text(2.0, TempUnit.F, true))
    }

    @Test fun ringKeepsTheLastSpan() {
        val l = log(hot, capacityMs = 5_000) // 5 samples at 1 s
        for (k in 0..7) l.offer(10_000L + k * 1000, doubleArrayOf(k.toDouble()))
        assertEquals(5, l.size)
        assertArrayEquals(longArrayOf(3000, 4000, 5000, 6000, 7000), times(l))
        assertEquals(3.0, l.value(0, 0), 1e-6)
        assertEquals(8, l.taken)
    }

    @Test fun viewHasMinMaxLastAndBreaksAtGaps() {
        val l = log(hot, s1)
        l.offer(10_000, doubleArrayOf(20.0, 30.0))
        l.offer(11_000, doubleArrayOf(25.0, Double.POSITIVE_INFINITY))
        l.gap(11_500, "camera disconnected")
        l.offer(15_000, doubleArrayOf(22.0, 31.0))
        val v = l.view(maxPoints = 100)
        assertEquals(20.0, v.stats[0].min, 1e-6)
        assertEquals(25.0, v.stats[0].max, 1e-6)
        assertEquals(22.0, v.stats[0].last, 1e-6)
        assertEquals(30.0, v.stats[1].min, 1e-6)
        assertEquals(Double.POSITIVE_INFINITY, v.stats[1].max, 0.0) // over range is the highest
        // Points: 0 s, 1 s, a NaN break, 5 s.
        assertArrayEquals(floatArrayOf(0f, 1f, Float.NaN, 5f), v.xs, 0f)
        assertEquals(25f, v.ys[0][1], 1e-6f)
        assertTrue(v.ys[0][2].isNaN())
        assertEquals(3, v.samples)
    }

    @Test fun viewDownsamplesToMaxPoints() {
        val l = log(hot, intervalMs = 500)
        for (k in 0 until 1000) l.offer(10_000L + k * 500, doubleArrayOf(k.toDouble()))
        val v = l.view(maxPoints = 100)
        assertTrue(v.xs.size <= 100)
        assertEquals(0.0, v.stats[0].min, 1e-6)
        assertEquals(999.0, v.stats[0].max, 1e-6)
    }

    @Test fun dueAndNotes() {
        val l = log(hot)
        assertTrue(l.due(10_000))
        l.offer(10_000, doubleArrayOf(20.0))
        assertFalse(l.due(10_960))
        assertTrue(l.due(11_000))
        l.note(10_500, "gain LOW")
        l.offer(11_000, doubleArrayOf(20.0))
        val csv = l.csv(TempUnit.C, emptyList(), utc).trimEnd().lines()
        assertEquals(
            listOf("2026-11-10T12:00:00.000Z,0.0,20.00", "# gain LOW at 2026-11-10T12:00:00.500Z", "2026-11-10T12:00:01.000Z,1.0,20.00"),
            csv.takeLast(3),
        )
    }

    /** Writing a long log's CSV must not hold up the render thread's sampling. */
    @Test fun csvDoesNotBlockSampling() {
        val l = TempLog(listOf(hot, s1, delta), 500, startWallMs = wall, startMs = 0)
        for (k in 0 until 3) l.offer(k * 500L, doubleArrayOf(20.0, 30.0, 1.0))
        var stamps = 0
        var waited = false
        // The time zone is asked for every time stamp of the text: each time, another thread must get into the log.
        val zone = object : java.util.SimpleTimeZone(0, "UTC") {
            override fun getOffset(date: Long): Int {
                stamps++
                if (!waited) {
                    val t = Thread { l.due(100_000_000) }.also { it.start() }
                    t.join(10_000)
                    waited = t.isAlive
                }
                return super.getOffset(date)
            }
        }
        l.csv(TempUnit.C, emptyList(), zone)
        assertTrue("only $stamps time stamps seen", stamps >= 3)
        assertFalse("due() waited for the CSV", waited)
    }

    /** The view as it was built before the direct array reads: through the public getters, min / max in a second pass. */
    private fun referenceView(l: TempLog, maxPoints: Int): TempLogView {
        val size = l.size
        var gapCount = 0
        for (i in 1 until size) if (l.gapBefore(i)) gapCount++
        val bucket = Math.ceil(size.toDouble() / (maxPoints - 2 * gapCount).coerceAtLeast(1)).toInt().coerceAtLeast(1)
        val xs = FloatArray(size / bucket + 2 * gapCount + 2)
        val ys = Array(l.sources.size) { FloatArray(xs.size) }
        var n = 0
        var i = 0
        while (i < size) {
            if (i > 0 && l.gapBefore(i)) {
                xs[n] = Float.NaN
                for (s in l.sources.indices) ys[s][n] = Float.NaN
                n++
            }
            var end = i + 1
            while (end < size && end - i < bucket && !l.gapBefore(end)) end++
            xs[n] = l.elapsedMs(i) / 1000f
            for (s in l.sources.indices) {
                var sum = 0.0
                var c = 0
                var over = false
                for (k in i until end) {
                    val v = l.value(s, k)
                    if (v.isInfinite()) over = true
                    if (!v.isNaN() && !v.isInfinite()) { sum += v; c++ }
                }
                ys[s][n] = if (c > 0 && !over) (sum / c).toFloat() else Float.NaN
            }
            n++
            i = end
        }
        val stats = l.sources.indices.map { s ->
            var lo = Double.NaN
            var hi = Double.NaN
            var loB = false
            var hiB = false
            for (k in 0 until size) {
                val v = l.value(s, k)
                if (v.isNaN()) continue
                if (lo.isNaN() || v < lo) { lo = v; loB = l.lowerBound(s, k) }
                if (l.lowerBound(s, k)) hiB = true
                if (hi.isNaN() || v > hi) hi = v
            }
            LogStats(lo, hi, if (size > 0) l.value(s, size - 1) else Double.NaN, loB, hiB, size > 0 && l.lowerBound(s, size - 1))
        }
        return TempLogView(l.sources, xs.copyOf(n), Array(l.sources.size) { ys[it].copyOf(n) }, stats, size, if (size > 0) l.elapsedMs(size - 1) else 0L)
    }

    /** The view reads the ring directly; it must stay the view the getters give. */
    @Test fun viewIsIdenticalToTheReference() {
        val rnd = java.util.Random(12)
        // An empty log, a short one, a ring that has grown, and one that has wrapped (capacity 50 samples).
        for ((samples, capacityMs) in listOf(0 to TempLog.MAX_SPAN_MS, 1 to TempLog.MAX_SPAN_MS, 7 to TempLog.MAX_SPAN_MS, 700 to TempLog.MAX_SPAN_MS, 137 to 50_000L)) {
            val l = TempLog(listOf(hot, s1, delta), 1000, startWallMs = wall, startMs = 10_000, capacityMs = capacityMs)
            var t = 10_000L
            repeat(samples) { k ->
                if (k > 0 && rnd.nextInt(40) == 0) { l.gap(t, "test"); t += 5_000 }
                fun v(): Double = when (rnd.nextInt(12)) {
                    0 -> Double.NaN
                    1 -> Double.POSITIVE_INFINITY
                    else -> -20 + rnd.nextDouble() * 200
                }
                l.offer(t, doubleArrayOf(v(), v(), v()), BooleanArray(3) { rnd.nextInt(8) == 0 })
                t += 1000
            }
            for (maxPoints in listOf(1, 5, 60, 300, 10_000)) {
                val want = referenceView(l, maxPoints)
                val got = l.view(maxPoints)
                val at = "samples $samples points $maxPoints"
                assertArrayEquals(at, want.xs, got.xs, 0f)
                for (s in want.ys.indices) assertArrayEquals(at, want.ys[s], got.ys[s], 0f)
                assertEquals(at, want.stats, got.stats)
                assertEquals(at, want.samples, got.samples)
                assertEquals(at, want.elapsedMs, got.elapsedMs)
            }
        }
    }

    /** A mean that includes saturated pixels is a lower bound: ">60.20", not ">185". */
    @Test fun lowerBoundValues() {
        val l = log(hot, s1)
        l.offer(10_000, doubleArrayOf(Double.POSITIVE_INFINITY, 60.2), booleanArrayOf(false, true))
        l.offer(11_000, doubleArrayOf(40.0, 41.0))
        val rows = l.csv(TempUnit.C, emptyList(), utc).trimEnd().lines().takeLast(2)
        assertEquals("2026-11-10T12:00:00.000Z,0.0,>185,>60.20", rows[0])
        assertEquals("2026-11-10T12:00:01.000Z,1.0,40.00,41.00", rows[1])
        assertTrue(l.lowerBound(1, 0))
        assertFalse(l.lowerBound(1, 1))
        // C5: the panel says ">" too, also for the highest: the bound sample may have been the hotter one.
        val st = l.view(100).stats[1]
        assertEquals(LogStats(41.0, st.max, 41.0, minBound = false, maxBound = true, lastBound = false), st)
        assertEquals(">60.2", TempLog.text(60.2, TempUnit.C, false, bound = true))
        assertEquals(">185", TempLog.text(Double.POSITIVE_INFINITY, TempUnit.C, false, bound = true))
    }

    /** C5: a graph point that averages an over-range sample is a break, not the mean of the others. */
    @Test fun anOverRangeSampleBreaksItsBucket() {
        val l = log(hot)
        for ((k, v) in listOf(20.0, 22.0, 180.0, Double.POSITIVE_INFINITY).withIndex()) l.offer(10_000L + k * 1000, doubleArrayOf(v))
        val y = l.view(maxPoints = 2).ys[0]
        assertEquals(21f, y[0], 1e-6f)
        assertTrue(y[1].isNaN())
    }

    /** C6: a frame read before Freeze but offered after it is not a sample behind the gap. */
    @Test fun aFrameFromBeforeTheGapIsRejected() {
        val l = log(hot)
        l.offer(10_000, doubleArrayOf(20.0))
        l.gap(11_050, "Freeze")
        assertFalse(l.due(11_040))
        assertFalse(l.offer(11_040, doubleArrayOf(21.0)))
        assertFalse(l.offer(11_050, doubleArrayOf(21.0)))
        assertTrue(l.offer(14_000, doubleArrayOf(22.0)))
        assertTrue(l.gapBefore(1))
        assertEquals(2, l.size)
    }

    /** C4: the settings line is written again when it changes, also at the first sample. */
    @Test fun aChangeOfSettingsIsNoted() {
        val l = TempLog(listOf(hot), 1000, startWallMs = wall, startMs = 10_000, meta = "A")
        l.offer(10_000, doubleArrayOf(20.0), meta = "B") // e.g. started during a range switch
        l.offer(11_000, doubleArrayOf(20.0), meta = "B")
        l.offer(12_000, doubleArrayOf(20.0), meta = "A")
        val csv = l.csv(TempUnit.C, listOf(l.meta), utc).trimEnd().lines()
        assertEquals("# A", csv[1])
        assertEquals(
            listOf("# B at 2026-11-10T12:00:00.000Z", "2026-11-10T12:00:00.000Z,0.0,20.00", "2026-11-10T12:00:01.000Z,1.0,20.00",
                "# A at 2026-11-10T12:00:02.000Z", "2026-11-10T12:00:02.000Z,2.0,20.00"),
            csv.drop(4),
        )
    }

    /** C10. */
    @Test fun noMinusZero() {
        assertEquals("0.0", TempLog.text(-0.04, TempUnit.C, false))
        assertEquals("0.0", TempLog.text(-17.79, TempUnit.F, false))
        assertEquals("+0.0", TempLog.text(-0.04, TempUnit.C, true))
        val l = log(hot)
        l.offer(10_000, doubleArrayOf(-0.004))
        assertTrue(l.csv(TempUnit.C, emptyList(), utc).trimEnd().endsWith(",0.0,0.00"))
    }
}
