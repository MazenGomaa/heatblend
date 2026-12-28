package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.Smoother
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.core.W
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothingTest {
    private val tools = listOf(
        MeasureTool(1, "S1", Shape.Spot(104, 84)), MeasureTool(2, "B1", Shape.Box(20, 20, 80, 70)), MeasureTool(3, "L1", Shape.Line(20, 30, 120, 60)),
    )

    private fun render(k: Int, alarm: Int? = null): Pair<LiveRenderer, Readings> {
        val cfg = RenderConfig(scale = TempScale(Gain.HIGH, TempUnit.C), tools = tools, smoothing = k, alarmHighRaw = alarm)
        val r = LiveRenderer(TestFrames.raw("iron_01.bin"), { false }, { true }, config = { cfg })
        r.renderFrame()
        return r to buildReadings(r, cfg, null, null, 1 to 2, withProfile = true)
    }

    @Test fun readingsIdenticalForEverySmoothing() {
        val (r1, one) = render(1)
        for (k in listOf(2, 4)) {
            val (rk, rd) = render(k)
            assertEquals(one.copy(profile = null), rd.copy(profile = null))
            assertTrue(one.profile!!.contentEquals(rd.profile!!))
            assertTrue(r1.pixels.contentEquals(rk.pixels)) // the sensor-size picture (video, blend) is unchanged
            assertEquals(W * k, rk.outWidth)
            assertEquals(H * k, rk.outHeight)
            assertEquals(W * k * H * k, rk.outPixels.size)
        }
        assertSame(r1.pixels, r1.outPixels)
    }

    @Test fun upscaledValuesStayWithinTheirNeighbours() {
        val src = TestFrames.raw("iron_01.bin")
        for (k in listOf(2, 4)) {
            val s = Smoother(k)
            s.run(src)
            val wk = W * k
            for (oy in 0 until H * k) for (ox in 0 until wk) {
                // The source cell around this output pixel's centre.
                val sx = (ox + 0.5) / k - 0.5
                val sy = (oy + 0.5) / k - 0.5
                val x0 = Math.floor(sx).toInt().coerceIn(0, W - 1)
                val y0 = Math.floor(sy).toInt().coerceIn(0, H - 1)
                val x1 = (x0 + 1).coerceAtMost(W - 1)
                val y1 = (y0 + 1).coerceAtMost(H - 1)
                val n = intArrayOf(src[y0 * W + x0].toInt() and 0xFFFF, src[y0 * W + x1].toInt() and 0xFFFF, src[y1 * W + x0].toInt() and 0xFFFF, src[y1 * W + x1].toInt() and 0xFFFF)
                val v = s.out[oy * wk + ox].toInt() and 0xFFFF
                assertTrue("($ox,$oy) $v not in ${n.min()}..${n.max()}", v in n.min()..n.max())
            }
        }
    }

    /** The upscale as it was before the per-cell min / max: four source reads and a clamp per output pixel. */
    private fun referenceUpscale(src: ShortArray, k: Int): ShortArray {
        val outW = W * k
        val outH = H * k
        fun taps(n: Int, idx: IntArray, w: FloatArray, c0: IntArray, c1: IntArray) {
            for (o in 0 until n * k) {
                val s = (o + 0.5) / k - 0.5
                val f = Math.floor(s).toInt()
                val t = (s - f).toFloat()
                val t2 = t * t
                val t3 = t2 * t
                val b = o * 4
                w[b] = (-t3 + 2 * t2 - t) / 2
                w[b + 1] = (3 * t3 - 5 * t2 + 2) / 2
                w[b + 2] = (-3 * t3 + 4 * t2 + t) / 2
                w[b + 3] = (t3 - t2) / 2
                for (j in 0 until 4) idx[b + j] = (f - 1 + j).coerceIn(0, n - 1)
                c0[o] = f.coerceIn(0, n - 1)
                c1[o] = (c0[o] + 1).coerceAtMost(n - 1)
            }
        }
        val xi = IntArray(outW * 4); val xw = FloatArray(outW * 4); val x0 = IntArray(outW); val x1 = IntArray(outW)
        val yi = IntArray(outH * 4); val yw = FloatArray(outH * 4); val y0 = IntArray(outH); val y1 = IntArray(outH)
        taps(W, xi, xw, x0, x1)
        taps(H, yi, yw, y0, y1)
        val tmp = FloatArray(outW * H)
        val out = ShortArray(outW * outH)
        for (y in 0 until H) for (ox in 0 until outW) {
            val b = ox * 4
            val row = y * W
            tmp[y * outW + ox] = xw[b] * (src[row + xi[b]].toInt() and 0xFFFF) +
                xw[b + 1] * (src[row + xi[b + 1]].toInt() and 0xFFFF) +
                xw[b + 2] * (src[row + xi[b + 2]].toInt() and 0xFFFF) +
                xw[b + 3] * (src[row + xi[b + 3]].toInt() and 0xFFFF)
        }
        for (oy in 0 until outH) for (ox in 0 until outW) {
            val b = oy * 4
            val v = yw[b] * tmp[yi[b] * outW + ox] + yw[b + 1] * tmp[yi[b + 1] * outW + ox] +
                yw[b + 2] * tmp[yi[b + 2] * outW + ox] + yw[b + 3] * tmp[yi[b + 3] * outW + ox]
            val a = src[y0[oy] * W + x0[ox]].toInt() and 0xFFFF
            val bb = src[y0[oy] * W + x1[ox]].toInt() and 0xFFFF
            val c = src[y1[oy] * W + x0[ox]].toInt() and 0xFFFF
            val d = src[y1[oy] * W + x1[ox]].toInt() and 0xFFFF
            out[oy * outW + ox] = Math.round(v).coerceIn(minOf(minOf(a, bb), minOf(c, d)), maxOf(maxOf(a, bb), maxOf(c, d))).toShort()
        }
        return out
    }

    @Test fun upscaleIsIdenticalToTheReference() {
        val rnd = java.util.Random(11)
        val frames = listOf(
            TestFrames.raw("iron_01.bin"), TestFrames.raw("wall_01.bin"),
            ShortArray(W * H) { rnd.nextInt(65_536).toShort() }, // the whole raw range, high bit included
            ShortArray(W * H) { (20_000 + rnd.nextInt(40)).toShort() }, // sensor noise on a flat scene
        )
        for (k in listOf(2, 4)) {
            val s = Smoother(k)
            for (f in frames) { // one Smoother over several frames, as the renderer uses it
                s.run(f)
                assertTrue("k $k", referenceUpscale(f, k).contentEquals(s.out))
            }
        }
    }

    @Test fun aFlatFrameStaysFlatAndAStepIsSmooth() {
        val flat = ShortArray(W * H) { 20000 }
        val s = Smoother(2)
        s.run(flat)
        assertTrue(s.out.all { it.toInt() == 20000 })
        val step = ShortArray(W * H) { i -> if (i % W < W / 2) 20000 else 21000.toShort() }
        s.run(step)
        val row = IntArray(W * 2) { s.out[10 * W * 2 + it].toInt() }
        // Monotonic across the step, with values in between (not a hard edge).
        for (x in 1 until row.size) assertTrue(row[x] >= row[x - 1])
        assertTrue(row.any { it in 20001..20999 })
    }
}
