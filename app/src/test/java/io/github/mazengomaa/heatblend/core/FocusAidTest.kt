package io.github.mazengomaa.heatblend.core

import java.util.Random
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusAidTest {
    /** Synthetic sensor noise (C, sigma) for the flat-frame and scene helpers. */
    private val noiseC = 0.05

    /** Scene in C: 25 C background with warm blocks, edges in both directions, inside and outside the focus area. */
    private fun scene(shiftX: Int = 0): FloatArray {
        val v = FloatArray(W * H) { 25f }
        fun rect(x0: Int, y0: Int, x1: Int, y1: Int, c: Float) {
            for (y in y0 until y1) for (x in x0 until x1) {
                val xs = x + shiftX
                if (xs in 0 until W) v[y * W + xs] = c
            }
        }
        rect(100, 76, 125, 100, 35f)
        rect(135, 90, 160, 115, 31f)
        rect(110, 105, 118, 122, 29f)
        rect(20, 20, 60, 60, 40f)
        rect(200, 140, 240, 180, 15f)
        return v
    }

    private fun blur(v: FloatArray, sigma: Double, outsideOnly: Boolean = false): FloatArray {
        if (sigma <= 0.0) return v.copyOf()
        val r = (sigma * 3).toInt().coerceAtLeast(1)
        val k = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        val s = k.sum(); for (i in k.indices) k[i] /= s
        val tmp = FloatArray(W * H); val out = FloatArray(W * H)
        for (y in 0 until H) for (x in 0 until W) {
            var a = 0.0
            for (i in -r..r) a += k[i + r] * v[y * W + (x + i).coerceIn(0, W - 1)]
            tmp[y * W + x] = a.toFloat()
        }
        for (y in 0 until H) for (x in 0 until W) {
            var a = 0.0
            for (i in -r..r) a += k[i + r] * tmp[(y + i).coerceIn(0, H - 1) * W + x]
            out[y * W + x] = a.toFloat()
        }
        if (outsideOnly) {
            for (y in 0 until H) for (x in 0 until W) {
                val inArea = x in FocusScore.AREA_X0 until FocusScore.AREA_X0 + FocusScore.AREA_W &&
                    y in FocusScore.AREA_Y0 until FocusScore.AREA_Y0 + FocusScore.AREA_H
                if (inArea) out[y * W + x] = v[y * W + x]
            }
        }
        return out
    }

    private fun toRaw(c: FloatArray, rnd: Random, noise: Double = noiseC): ShortArray =
        ShortArray(W * H) { ((c[it] + 273.15 + rnd.nextGaussian() * noise) * 64).roundToInt().toShort() }

    private fun flat(rnd: Random) = toRaw(FloatArray(W * H) { 25f }, rnd)

    @Test fun scoreFallsAsBlurGrows() {
        val base = scene()
        val scores = listOf(0.0, 0.5, 1.0, 2.0, 3.0).map { FocusScore.score(toRaw(blur(base, it), Random(1))) }
        println("blur scores: $scores")
        for (i in 1 until scores.size) assertTrue("$scores", scores[i] < scores[i - 1])
    }

    @Test fun scoreIgnoresOutsideArea() {
        val base = scene()
        val sharp = FocusScore.score(toRaw(base, Random(1)))
        val out = FocusScore.score(toRaw(blur(base, 3.0, outsideOnly = true), Random(1)))
        assertEquals(sharp, out, sharp * 0.01)
    }

    @Test fun flatNoiseScoreMeasured() {
        val rnd = Random(7)
        val s = (0 until 20).map { FocusScore.score(flat(rnd)) }
        println("flat score mean=${s.average()} max=${s.max()} min=${s.min()}")
        assertTrue(s.max() * 3 <= FocusTracker.NOISE_FLOOR_HIGH * 1.2)
        assertTrue(FocusTracker.NOISE_FLOOR_HIGH >= s.average() * 3 * 0.95)
    }

    @Test fun flatFrameIsFlat() {
        val t = FocusTracker()
        val rnd = Random(2)
        var st: FocusState? = null
        repeat(30) { st = t.update(flat(rnd), false, Gain.HIGH) }
        assertTrue(st!!.flat)
        val sharp = FocusTracker()
        repeat(30) { st = sharp.update(toRaw(scene(), rnd), false, Gain.HIGH) }
        assertFalse(st!!.flat)
    }

    private fun feed(t: FocusTracker, c: FloatArray, n: Int, seed: Long, gain: Gain = Gain.HIGH): FocusState {
        val rnd = Random(seed)
        var st: FocusState? = null
        repeat(n) { st = t.update(toRaw(c, rnd), false, gain) }
        return st!!
    }

    @Test fun blurDoesNotResetBest() {
        val t = FocusTracker()
        val a = feed(t, scene(), 10, 3)
        assertFalse("not passed yet", a.sharpest || a.passed)
        val b = feed(t, blur(scene(), 3.0), 10, 4)
        println("blur sceneDiff=${t.lastSceneDiff}")
        assertEquals(a.resets, b.resets)
        val share = b.score / b.best
        println("blur share=$share")
        assertTrue(share < 0.97)
        assertFalse(b.sharpest)
    }

    /** Turning the ring moves the phone a little: the part is followed and scores the same where it is now. */
    @Test fun aSmallMoveIsFollowed() {
        for (dx in listOf(-24, -12, 12, 24)) {
            val t = FocusTracker()
            val a = feed(t, scene(), 10, 3)
            val b = feed(t, scene(dx), 10, 4)
            println("move $dx sceneDiff=${t.lastSceneDiff}")
            assertEquals("$dx px", a.resets, b.resets)
            assertEquals("$dx px", a.score, b.score, a.score * 0.03)
        }
    }

    @Test fun panToAnotherSceneResetsBest() {
        val t = FocusTracker()
        val a = feed(t, scene(), 10, 3)
        val b = feed(t, scene(70), 10, 4)
        assertEquals(a.resets + 1, b.resets)
    }

    /** The ring from one end to the other and back to the peak, the picture moving along (as on the real recording). */
    @Test fun sharpestOnlyAfterThePeakWasPassed() {
        val t = FocusTracker()
        val turn = listOf(3.0 to 0, 2.0 to 4, 1.0 to 8, 0.0 to 12, 1.0 to 16, 2.0 to 12)
        turn.forEachIndexed { i, (sigma, dx) ->
            val s = feed(t, blur(scene(dx), sigma), 10, i.toLong())
            assertFalse("blur $sigma on the way", s.sharpest)
        }
        assertTrue(t.state!!.passed)
        val back = feed(t, scene(20), 10, 20)
        assertTrue("back at the peak: ${back.share}", back.sharpest)
        assertEquals(0, back.resets)
    }

    /** Starting blurred and turning the wrong way first: the start is no peak. */
    @Test fun aStartOnTheSlopeIsNoPeak() {
        val t = FocusTracker()
        for ((i, sigma) in listOf(2.0, 3.0, 2.0, 1.0).withIndex()) {
            val s = feed(t, blur(scene(), sigma), 10, i.toLong())
            assertFalse("step $i", s.passed || s.sharpest)
        }
    }

    /** [c] with its contrast around 25 C multiplied by [k]. */
    private fun contrast(c: FloatArray, k: Float) = FloatArray(c.size) { 25f + (c[it] - 25f) * k }

    private fun celsius(name: String) = TestFrames.raw(name).let { r -> FloatArray(r.size) { rawToCelsius(r[it].toInt() and 0xFFFF).toFloat() } }

    @Test fun blurKeepsBestAtAnyContrast() {
        for (k in listOf(1f, 3f, 5f)) {
            val t = FocusTracker()
            val a = feed(t, contrast(scene(), k), 10, 3)
            val b = feed(t, blur(contrast(scene(), k), 3.0), 10, 4)
            assertEquals("contrast x$k", a.resets, b.resets)
            assertFalse("contrast x$k", b.sharpest)
        }
    }

    @Test fun blurOfARealHotIronKeepsBest() {
        for (name in listOf("iron_01.bin", "iron_02.bin")) {
            val t = FocusTracker()
            val a = feed(t, celsius(name), 10, 3)
            val b = feed(t, blur(celsius(name), 3.0), 10, 4)
            assertEquals(name, a.resets, b.resets)
            assertFalse(name, b.sharpest)
        }
    }

    @Test fun panResetsBestAtAnyContrast() {
        for (k in listOf(0.1f, 1f, 5f)) {
            val t = FocusTracker()
            val a = feed(t, contrast(scene(), k), 10, 3)
            val b = feed(t, contrast(scene(70), k), 10, 4)
            assertEquals("contrast x$k", a.resets + 1, b.resets)
        }
    }

    /** The shutter can move every pixel by about 1 C: not another scene. */
    @Test fun aUniformStepKeepsBest() {
        val t = FocusTracker()
        val a = feed(t, scene(), 10, 3)
        val b = feed(t, FloatArray(W * H).also { o -> scene().forEachIndexed { i, v -> o[i] = v + 1.5f } }, 10, 4)
        assertEquals(a.resets, b.resets)
    }

    /** The flattest part of a real LOW gain frame (0.5 C steps), moved into the focus area. */
    @Test fun aFlatWallInLowGainIsFlat() {
        val src = TestFrames.raw("iron_low_02.bin")
        val dx = 96 - FocusScore.AREA_X0
        val dy = 112 - FocusScore.AREA_Y0
        val wall = ShortArray(W * H) { src[(it / W + dy).coerceIn(0, H - 1) * W + (it % W + dx).coerceIn(0, W - 1)] }
        val t = FocusTracker()
        assertTrue(t.update(wall, false, Gain.LOW)!!.flat)
        assertFalse("the iron itself has detail", FocusTracker().update(src, false, Gain.LOW)!!.flat)
        assertFalse("a limit under the wall's score", FocusTracker().update(wall, false, Gain.LOW, lowFloor = 0.1)!!.flat)
        assertFalse("the strictest choice keeps real detail", FocusTracker().update(src, false, Gain.LOW, lowFloor = 1.0)!!.flat)
    }

    @Test fun sharpEdgesLightUpAndBlurredOnesDoNot() {
        for (k in listOf(0.5f, 1f, 5f)) {
            val lit = listOf(0.0, 1.0, 3.0).map { FocusEdges().find(toRaw(blur(contrast(scene(), k), it), Random(1)), Gain.HIGH) }
            println("contrast x$k lit: ${lit.map { it.size }}")
            assertTrue("sharp x$k", lit[0].size > 100)
            assertTrue("blurred x$k", lit[2].size < lit[0].size / 10)
            assertTrue("inside the area", lit[0].all {
                it % W in FocusScore.AREA_X0 until FocusScore.AREA_X0 + FocusScore.AREA_W &&
                    it / W in FocusScore.AREA_Y0 until FocusScore.AREA_Y0 + FocusScore.AREA_H
            })
        }
    }

    @Test fun theStrictLimitDropsSlightlyBlurredEdges() {
        val f = toRaw(blur(scene(), 1.5), Random(1))
        val normal = FocusEdges().find(f, Gain.HIGH).size
        val lit = listOf(50, 80, 100).map { FocusEdges().find(f, Gain.HIGH, FocusEdges.shareFrom(it)).size }
        println("blur 1.5 px lit: $normal, from 50 / 80 / 100 %: $lit")
        assertTrue(lit[1] < normal / 2)
        assertTrue("higher is stricter", lit[0] > lit[1] && lit[1] >= lit[2])
        for (from in listOf(50, 80, 100)) assertTrue(FocusEdges().find(toRaw(scene(), Random(1)), Gain.HIGH, FocusEdges.shareFrom(from)).size > 100)
    }

    @Test fun greenEdgesStartAtTheirShareOnceTheBestIsKnown() {
        fun at(share: Double, passed: Boolean) = FocusState(share, 1.0, flat = false, sharpest = false, resets = 0, passed = passed)
        assertTrue("best not known: not held back", at(0.5, false).edgesFrom(80))
        assertFalse(at(0.79, true).edgesFrom(80))
        assertTrue(at(0.80, true).edgesFrom(80))
        assertFalse(at(0.96, true).edgesFrom(100))
        assertTrue("100 % is \"Sharpest\"", at(0.97, true).edgesFrom(100))
    }

    @Test fun aFlatSceneHasNoSharpEdges() = assertEquals(0, FocusEdges().find(flat(Random(2)), Gain.HIGH).size)

    @Test fun aRealIronInLowGainLosesItsEdgesWithBlur() {
        val sharp = FocusEdges().find(TestFrames.raw("iron_low_02.bin"), Gain.LOW).size
        val soft = FocusEdges().find(toRaw(blur(celsius("iron_low_02.bin"), 3.0), Random(3), 0.3), Gain.LOW).size
        println("low gain lit: $sharp, blurred $soft")
        assertTrue(sharp >= 10 && soft <= 2)
    }

    @Test fun gainChangeResetsBest() {
        val t = FocusTracker()
        val a = feed(t, scene(), 10, 3, Gain.HIGH)
        val b = feed(t, scene(), 10, 4, Gain.LOW)
        assertEquals(a.resets + 1, b.resets)
    }

    @Test fun resetClearsBest() {
        val t = FocusTracker()
        val a = feed(t, scene(), 10, 3)
        t.reset()
        assertNull(t.state)
        val b = feed(t, blur(scene(), 3.0), 1, 4)
        assertEquals(a.resets + 1, b.resets)
        assertEquals(b.score, b.best, 1e-9)
    }

    @Test fun calibratingFramesSkipped() {
        val t = FocusTracker()
        val before = feed(t, scene(), 10, 3)
        val oneValue = ShortArray(W * H) { 20000 }
        assertEquals(before, t.update(oneValue, true, Gain.HIGH))
        repeat(FocusTracker.SKIP_AFTER_CALIBRATING) { assertEquals(before, t.update(oneValue, false, Gain.HIGH)) }
        val after = t.update(toRaw(scene(), Random(9)), false, Gain.HIGH)
        assertNotNull(after)
        assertEquals(before.resets, after!!.resets)
    }

    @Test fun overRangeAreaIsFinite() {
        val raw = ShortArray(W * H) { 29328.toShort() }
        for (x in 90 until 160) raw[100 * W + x] = 29000
        val s = FocusScore.score(raw)
        assertTrue(s.isFinite())
        val st = FocusTracker().update(raw, false, Gain.HIGH)!!
        assertTrue(st.score.isFinite() && st.best.isFinite())
    }

    @Test fun sameRawSameScore() {
        val raw = toRaw(scene(), Random(5))
        assertEquals(FocusScore.score(raw), FocusScore.score(raw), 0.0)
        val t1 = FocusTracker(); val t2 = FocusTracker()
        assertEquals(t1.update(raw, false, Gain.HIGH), t2.update(raw, false, Gain.HIGH))
    }
}
