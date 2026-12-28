package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Auto range thresholds with the hysteresis in time. */
class GainPolicyTest {
    private fun rawOf(c: Double) = Math.round((c + 273.15) * 64).toInt()

    /** A 30 C scene with [hot] pixels at [hotC]. */
    private fun frame(hot: Int, hotC: Double = 140.0): ShortArray {
        val f = ShortArray(W * H) { rawOf(30.0).toShort() }
        for (i in 0 until hot) f[i * 7] = rawOf(hotC).toShort()
        return f
    }

    /** Feeds [f] every 40 ms from [fromMs] up to and including [toMs]; returns the first decision and its time. */
    private fun GainPolicy.feed(f: ShortArray, gain: Gain, fromMs: Long, toMs: Long): Pair<Gain, Long>? {
        var t = fromMs
        while (t <= toMs) {
            onFrame(f, gain, t)?.let { return it to t }
            t += 40
        }
        return null
    }

    @Test fun thirtyFourHotPixelsDoNotSwitch() {
        val p = GainPolicy { 0 }
        assertNull(p.feed(frame(34), Gain.HIGH, 0, 3_000))
    }

    @Test fun thirtyFiveHotPixelsForHalfASecondSwitchToLow() {
        val p = GainPolicy { 0 }
        assertNull(p.feed(frame(35), Gain.HIGH, 0, 480)) // not yet 0.5 s
        assertEquals(Gain.LOW, p.onFrame(frame(35), Gain.HIGH, 500))
    }

    @Test fun hotPixelsMustStayForHalfASecond() {
        val p = GainPolicy { 0 }
        assertNull(p.feed(frame(35), Gain.HIGH, 0, 400))
        assertNull(p.onFrame(frame(0), Gain.HIGH, 440)) // gone: the half second starts again
        assertNull(p.feed(frame(35), Gain.HIGH, 480, 960))
        assertEquals(Gain.LOW, p.onFrame(frame(35), Gain.HIGH, 980))
    }

    @Test fun thresholdIs135CameraC() {
        val p = GainPolicy { 0 }
        assertNull(p.feed(frame(500, hotC = 134.9), Gain.HIGH, 0, 2_000))
        assertEquals(Gain.LOW, p.feed(frame(35, hotC = 135.0), Gain.HIGH, 3_000, 4_000)?.first)
    }

    @Test fun oneSaturatedPixelSwitches() {
        val p = GainPolicy { 0 }
        val f = frame(0)
        f[1234] = HIGH_GAIN_RAW_MAX.toShort()
        assertEquals(Gain.LOW to 520L, p.feed(f, Gain.HIGH, 0, 2_000)) // the first frame 0.5 s on
    }

    @Test fun backToHighOnlyAfterFiveSecondsCool() {
        val p = GainPolicy { 0 }
        // 34 px at or above 125 C: 99.93 % are below, so this counts as cool
        val cool = frame(34, hotC = 126.0)
        assertNull(p.feed(cool, Gain.LOW, 0, 4_960))
        assertEquals(Gain.HIGH, p.onFrame(cool, Gain.LOW, 5_000))
    }

    @Test fun thirtyFivePixelsAbove125KeepLow() {
        val p = GainPolicy { 0 }
        assertNull(p.feed(frame(35, hotC = 126.0), Gain.LOW, 0, 20_000))
    }

    @Test fun aWarmFrameRestartsTheFiveSeconds() {
        val p = GainPolicy { 0 }
        assertNull(p.feed(frame(0), Gain.LOW, 0, 4_000))
        assertNull(p.onFrame(frame(100, hotC = 300.0), Gain.LOW, 4_040))
        assertNull(p.feed(frame(0), Gain.LOW, 4_080, 9_040))
        assertEquals(Gain.HIGH, p.onFrame(frame(0), Gain.LOW, 9_080))
    }

    @Test fun aPixelThatWouldSaturateHighKeepsLow() {
        val p = GainPolicy { 0 }
        val f = frame(0)
        f[0] = (GAIN_RETURN_MAX_RAW - 1).toShort() // just under 175 C: well inside HIGH, so the rest decides
        assertEquals(Gain.HIGH, p.feed(f, Gain.LOW, 0, 6_000)?.first)
        val q = GainPolicy { 0 }
        f[0] = GAIN_RETURN_MAX_RAW.toShort() // 175 C: too near where HIGH saturates (it would switch down again soon)
        assertNull(q.feed(f, Gain.LOW, 0, 60_000))
    }

    @Test fun oneSmallTargetAt250NeverPingPongs() {
        val p = GainPolicy { 0 }
        val f = frame(1, hotC = 250.0) // a soldering tip, one pixel, the rest of the scene at 30 C
        assertEquals(Gain.LOW, p.feed(f, Gain.HIGH, 0, 2_000)?.first) // saturates HIGH: down to LOW
        assertNull(p.feed(f, Gain.LOW, 4_000, 120_000)) // stays LOW while the tip is in view
        assertEquals(Gain.HIGH, p.feed(frame(0), Gain.LOW, 120_040, 130_000)?.first) // tip gone: back after 5 s cool
    }

    @Test fun tenSecondsBetweenSwitches() {
        val p = GainPolicy { 0 }
        assertEquals(Gain.LOW to 520L, p.feed(frame(35), Gain.HIGH, 0, 1_000))
        // The camera is in LOW from 4 s on (after the freeze); the scene cools at once (5 s cool at 9 s).
        assertNull(p.feed(frame(0), Gain.LOW, 4_000, 10_480)) // 10 s after the switch is 10.52 s
        assertEquals(Gain.HIGH to 10_520L, p.feed(frame(0), Gain.LOW, 10_520, 20_000))
    }

    @Test fun aSwitchMadeElsewhereAlsoStartsTheTenSeconds() {
        val p = GainPolicy { 0 }
        p.onFrame(frame(0), Gain.LOW, 0) // a user / lock switch to LOW
        assertNull(p.onFrame(frame(0), Gain.HIGH, 1_000)) // ... and back to HIGH at 1 s
        assertNull(p.feed(frame(35), Gain.HIGH, 1_040, 10_960))
        assertEquals(Gain.LOW, p.onFrame(frame(35), Gain.HIGH, 11_000))
    }

    @Test fun resetForgetsTimers() {
        val p = GainPolicy { 0 }
        assertNull(p.feed(frame(35), Gain.HIGH, 0, 400))
        p.reset()
        assertEquals(Gain.LOW to 960L, p.feed(frame(35), Gain.HIGH, 440, 2_000)) // the half second starts again
    }

    @Test fun clockIsTheDefaultTime() {
        var now = 0L
        val p = GainPolicy { now }
        assertNull(p.onFrame(frame(35), Gain.HIGH))
        for (t in 100L..400L step 100) { now = t; assertNull(p.onFrame(frame(35), Gain.HIGH)) }
        now = 500
        assertEquals(Gain.LOW, p.onFrame(frame(35), Gain.HIGH))
    }

    /** L-M15: frames before and after a pause (Freeze, Settings) are not one unbroken hold. */
    @Test fun aPauseRestartsTheHoldTimes() {
        val p = GainPolicy { 0 }
        assertNull(p.feed(frame(35), Gain.HIGH, 0, 400))
        assertEquals(Gain.LOW to 5_520L, p.feed(frame(35), Gain.HIGH, 5_000, 6_000))
        val q = GainPolicy { 0 }
        assertNull(q.feed(frame(0), Gain.LOW, 0, 4_000))
        assertEquals(Gain.HIGH to 65_000L, q.feed(frame(0), Gain.LOW, 60_000, 70_000))
    }

    /** C8: a target around 185 C seen in LOW stays there. */
    @Test fun aSmallTargetNearSaturationDoesNotFlip() {
        val p = GainPolicy { 0 }
        assertNull(p.feed(frame(1, hotC = 184.0), Gain.LOW, 0, 60_000))
    }
}
