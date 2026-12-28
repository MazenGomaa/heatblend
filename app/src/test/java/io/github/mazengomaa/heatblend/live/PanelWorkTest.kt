package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Gain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelWorkTest {
    private val steady = CalSample(30.0, steady = true, smallTarget = false)

    @Test fun workSurvivesWhileItsPanelStaysOpenAndClearsOnClose() {
        val w = PanelWork()
        w.onPanel(Panel.Calibrate)
        w.calibrate.trueC = 31.0
        assertTrue(w.calibrate.take(steady, frozen = false))
        w.emissivity.method = EmsMethod.Tape; w.emissivity.tapeId = 1
        // A rotation recomposes another layout but does not change the panel: nothing is cleared.
        w.onPanel(Panel.Calibrate)
        assertEquals(listOf(30.0 to 31.0), w.calibrate.points)
        w.onPanel(Panel.None) // Close or Back
        assertEquals(emptyList<Pair<Double, Double>>(), w.calibrate.points)
        assertEquals(EmsMethod.Thermocouple, w.emissivity.method)
        assertNull(w.emissivity.tapeId)
    }

    @Test fun eachTakeNeedsItsOwnTrueValue() {
        val c = CalibrateWork()
        c.trueC = 31.0
        assertTrue(c.take(steady, frozen = false))
        assertNull(c.trueC)
        assertFalse(c.take(steady.copy(cameraC = 50.0), frozen = false)) // point 2 without a new value
        c.trueC = 52.0
        assertTrue(c.take(steady.copy(cameraC = 50.0), frozen = false))
        assertEquals(listOf(30.0 to 31.0, 50.0 to 52.0), c.points)
        c.trueC = 60.0
        assertTrue(c.take(steady.copy(cameraC = 58.0), frozen = false)) // a third take replaces point 2
        assertEquals(listOf(30.0 to 31.0, 58.0 to 60.0), c.points)
    }

    @Test fun takeRefusedWhenNotSteadyFrozenOrOverRange() {
        val c = CalibrateWork()
        c.trueC = 31.0
        assertFalse(c.take(steady.copy(steady = false), frozen = false))
        assertFalse(c.take(steady, frozen = true))
        assertFalse(c.take(steady.copy(overRange = true), frozen = false))
        assertFalse(c.take(null, frozen = false))
        assertEquals(31.0, c.trueC!!, 0.0)
    }

    /** C1: a point belongs to the camera range it was taken in; the two ranges have their own errors. */
    @Test fun aPointOfAnotherGainStartsOver() {
        val c = CalibrateWork()
        c.trueC = 31.0
        assertTrue(c.take(steady, frozen = false))
        assertEquals(Gain.HIGH, c.gain)
        c.trueC = 52.0
        assertTrue(c.take(steady.copy(cameraC = 50.0, gain = Gain.LOW), frozen = false))
        assertEquals("only the new range's point", listOf(50.0 to 52.0), c.points)
        assertEquals(Gain.LOW, c.gain)
    }

    @Test fun aRangeChangeClearsThePointsWithAMessage() {
        val c = CalibrateWork()
        c.onGain(Gain.LOW)
        assertNull("nothing taken, nothing to say", c.message)
        c.trueC = 31.0
        c.take(steady, frozen = false)
        c.trueC = 60.0
        c.onGain(Gain.HIGH)
        assertEquals(1, c.points.size) // the same range
        c.onGain(Gain.LOW)
        assertEquals(emptyList<Pair<Double, Double>>(), c.points)
        assertEquals("Range changed to High: points cleared", c.message)
        assertEquals(60.0, c.trueC!!, 0.0) // the typed value is the thermocouple's: it stays
    }

    @Test fun spotPicksDropWhenTheirSpotLeaves() {
        val e = EmissivityWork()
        e.tapeId = 1; e.surfaceId = 2
        e.syncSpots(setOf(2, 3)) // id 1 is gone (or now a Box): not a Spot any more
        assertNull(e.tapeId)
        assertEquals(2, e.surfaceId)
    }
}
