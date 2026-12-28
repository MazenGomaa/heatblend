package io.github.mazengomaa.heatblend.blend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random

class LatencyEstimatorTest {
    private val ms = 1_000_000L

    /** Motion of a hand waved in front of both cameras: a few bumps at random times over 5 s. */
    private val bumps = Random(4).let { r -> List(9) { 300.0 + it * 520.0 + r.nextDouble(-120.0, 120.0) } }
    private fun motion(tMs: Double): Double = bumps.sumOf { b -> exp(-((tMs - b) / 60.0).let { it * it }) }

    /** [n] frames at 25 fps from [startMs] with ±[jitterMs] jitter; the signal is what the camera saw [delayMs] earlier. */
    private fun stream(startMs: Double, delayMs: Double, jitterMs: Double, noise: Double, seed: Int, still: Boolean = false): Pair<LongArray, DoubleArray> {
        val r = Random(seed)
        val n = 125
        val t = LongArray(n) { ((startMs + it * 40.0 + r.nextDouble(-jitterMs, jitterMs)) * ms).toLong() }
        val m = DoubleArray(n) { (if (still) 0.0 else motion(t[it] / 1e6 - delayMs)) + 0.05 + r.nextDouble(0.0, noise) }
        return t to m
    }

    @Test fun findsAKnown120msLag() {
        val (pt, pm) = stream(0.0, 0.0, 4.0, 0.03, 1)
        val (tt, tm) = stream(13.0, 120.0, 4.0, 0.03, 2) // thermal shows the scene 120 ms late
        val r = LatencyEstimator.estimate(tt, tm, tt.size, pt, pm, pt.size)
        assertTrue("got $r", r is LatencyEstimator.Result.Ok)
        r as LatencyEstimator.Result.Ok
        assertTrue("lag ${r.lagMs}", abs(r.lagMs - 120) <= 10)
        assertTrue(r.quality > 0.5)
    }

    @Test fun findsANegativeLag() {
        val (pt, pm) = stream(0.0, 60.0, 4.0, 0.03, 1)
        val (tt, tm) = stream(7.0, 0.0, 4.0, 0.03, 2) // the phone is the late one
        val r = LatencyEstimator.estimate(tt, tm, tt.size, pt, pm, pt.size) as LatencyEstimator.Result.Ok
        assertTrue("lag ${r.lagMs}", abs(r.lagMs + 60) <= 10)
    }

    @Test fun aStillSceneRefuses() {
        val (pt, pm) = stream(0.0, 0.0, 4.0, 0.03, 1, still = true)
        val (tt, tm) = stream(13.0, 120.0, 4.0, 0.03, 2, still = true)
        assertEquals(
            LatencyEstimator.Result.Refused(LatencyEstimator.TOO_LITTLE_MOTION),
            LatencyEstimator.estimate(tt, tm, tt.size, pt, pm, pt.size),
        )
    }

    /** Two streams of [signal] (time in ms): the phone's, and the thermal one [lagMs] later. */
    private fun measure(lagMs: Double, signal: (Double) -> Double): LatencyEstimator.Result {
        val t = LongArray(125) { it * 40 * ms }
        val pm = DoubleArray(125) { signal(t[it] / 1e6) + 0.02 }
        val tm = DoubleArray(125) { signal(t[it] / 1e6 - lagMs) + 0.02 }
        return LatencyEstimator.estimate(t, tm, 125, t, pm, 125)
    }

    // B-M1: steady waving matches itself one wave later, so the best peak is a guess.
    @Test fun steadyWavingRefuses() {
        val r = measure(90.0) { 1 + kotlin.math.sin(it / 250.0 * 2 * Math.PI) }
        assertEquals(LatencyEstimator.Result.Refused(LatencyEstimator.NO_CLEAR_PEAK), r)
    }

    @Test fun oneWaveIsAccepted() {
        val r = measure(90.0) { exp(-((it - 2000) / 80.0).let { x -> x * x }) }
        assertTrue("got $r", r is LatencyEstimator.Result.Ok && abs(r.lagMs - 90) <= 5)
    }

    @Test fun aPeakAtTheEdgeRefuses() {
        val r = measure(380.0) { exp(-((it - 2000) / 150.0).let { x -> x * x }) } // later than the 300 ms searched
        assertEquals(LatencyEstimator.Result.Refused(LatencyEstimator.NO_CLEAR_PEAK), r)
    }

    @Test fun meanAbsDiff() {
        assertEquals(1.5, LatencyEstimator.meanAbsDiff(floatArrayOf(1f, 2f, 3f, 4f), floatArrayOf(2f, 4f, 3f, 1f), 4), 1e-9)
    }
}
