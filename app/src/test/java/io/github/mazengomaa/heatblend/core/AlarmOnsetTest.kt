package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmOnsetTest {
    private val hot = "Above 60.0 C"

    @Test fun onsetCountsOnce() {
        val a = AlarmOnset()
        assertFalse(a.update(null, held = false, nowMs = 0))
        assertTrue(a.update(hot, held = false, nowMs = 40))
        assertFalse(a.update(hot, held = false, nowMs = 80))
    }

    /** A target at the threshold with 0.2 C of noise buzzes once, not at every crossing. */
    @Test fun noiseAtTheThresholdIsOneAlarm() {
        val a = AlarmOnset()
        val rnd = java.util.Random(3)
        var onsets = 0
        for (i in 0 until 25 * 60) {
            val c = 60.0 + rnd.nextGaussian() * 0.1 // about 0.2 C either way
            if (a.update(if (c >= 60.0) hot else null, false, i * 40L, clearC = 60.0 - c)) onsets++
        }
        assertEquals(1, onsets)
    }

    @Test fun halfADegreeClearReArmsAtOnce() {
        val a = AlarmOnset()
        assertTrue(a.update(hot, false, 0))
        assertFalse(a.update(null, false, 40, clearC = 0.4))
        assertFalse(a.update(hot, false, 80))
        assertFalse(a.update(null, false, 120, clearC = 0.5))
        assertTrue(a.update("Below 5.0 C", false, 160))
    }

    @Test fun oneAndAHalfSecondsClearReArm() {
        val a = AlarmOnset()
        assertTrue(a.update(hot, false, 0))
        for (t in 40L..1_500L step 40) assertFalse(a.update(null, false, t, clearC = 0.1)) // 1.44 s
        assertFalse(a.update(hot, false, 1_520))
        for (t in 1_560L..3_080L step 40) assertFalse(a.update(null, false, t, clearC = 0.1))
        assertTrue(a.update(hot, false, 3_120))
    }

    @Test fun heldFramesNeitherEndNorTimeAnAlarm() {
        val a = AlarmOnset()
        assertTrue(a.update(hot, false, 0))
        assertFalse(a.update(null, false, 40, clearC = 0.1))
        for (t in 80L..4_000L step 40) assertFalse(a.update(null, held = true, nowMs = t)) // an FFC or a range switch
        assertFalse(a.update(null, false, 4_040, clearC = 0.1))
        assertFalse(a.update(hot, false, 4_080))
    }

    @Test fun resetForgetsTheAlarm() {
        val a = AlarmOnset()
        assertTrue(a.update(hot, false, 0))
        a.reset()
        assertTrue(a.update(hot, false, 40))
    }
}
