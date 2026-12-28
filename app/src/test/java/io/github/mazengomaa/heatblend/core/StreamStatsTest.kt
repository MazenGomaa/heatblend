package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class StreamStatsTest {
    private val ms = 1_000_000L

    @Test
    fun fpsAndPtsStep() {
        val s = StreamStats()
        for (i in 0 until 50) s.onFrame(ptsTicks = 600_000L * i, arrivalNanos = 40 * ms * i, blank = false, ffc = false)
        val snap = s.snapshot()
        assertEquals(25.0, snap.fps, 0.1)
        assertEquals(50L, snap.framesTotal)
        assertEquals(600_000L, snap.ptsStepMinTicks)
        assertEquals(600_000L, snap.ptsStepMaxTicks)
        assertEquals(600_000.0, snap.ptsStepMeanTicks!!, 0.5)
    }

    @Test
    fun ptsWraparound() {
        val s = StreamStats()
        s.onFrame(0xFFFF_FF00L, 0, blank = false, ffc = false)
        s.onFrame(0x0009_26C0L, 40 * ms, blank = false, ffc = false)
        val snap = s.snapshot()
        assertEquals(600_000L, snap.ptsStepMinTicks)
        assertEquals(600_000L, snap.ptsStepMaxTicks)
    }

    @Test
    fun blankPhaseMeasured() {
        val s = StreamStats()
        for (i in 0 until 100) s.onFrame(600_000L * i, 40 * ms * i, blank = true, ffc = false)
        assertNull(s.snapshot().blankPhaseMs)
        s.onFrame(600_000L * 100, 40 * ms * 100, blank = false, ffc = false)
        val snap = s.snapshot()
        assertEquals(100L, snap.blankFrames)
        assertEquals(4000L, snap.blankPhaseMs)
    }

    @Test
    fun ffcEventsCountRisingEdges() {
        val s = StreamStats()
        val flags = listOf(false, true, true, false, true, false)
        flags.forEachIndexed { i, f -> s.onFrame(600_000L * i, 40 * ms * i, blank = false, ffc = f) }
        assertEquals(2, s.snapshot().ffcEvents)
    }

    @Test
    fun ffcRightAfterBlankPhaseDoesNotCountAsCalibration() {
        // Seen on a phone: identical frames right after the blank start were taken for the first FFC.
        val s = StreamStats()
        var i = 0
        fun frame(blank: Boolean, ffc: Boolean) { s.onFrame(600_000L * i, 40 * ms * i, blank, ffc); i++ }
        repeat(88) { frame(blank = true, ffc = false) }
        frame(blank = false, ffc = false)
        repeat(2) { frame(blank = false, ffc = true) }
        repeat(STARTUP_FFC_FRAMES) { frame(blank = false, ffc = false) }
        assertEquals(1, s.snapshot().ffcEvents)
        assertEquals(0, s.snapshot().calibrationFfcEvents)
        repeat(14) { frame(blank = false, ffc = true) }
        assertEquals(2, s.snapshot().ffcEvents)
        assertEquals(1, s.snapshot().calibrationFfcEvents)
    }

    @Test
    fun ffcRunStartingEarlyNeverCountsLater() {
        val s = StreamStats()
        var i = 0
        fun frame(ffc: Boolean) { s.onFrame(600_000L * i, 40 * ms * i, blank = false, ffc = ffc); i++ }
        repeat(STARTUP_FFC_FRAMES - 1) { frame(false) }
        repeat(5) { frame(true) } // starts inside the window, runs past it
        assertEquals(0, s.snapshot().calibrationFfcEvents)
        frame(false)
        frame(true)
        assertEquals(1, s.snapshot().calibrationFfcEvents)
    }

    /** The per-frame getters give the snapshot's numbers. */
    @Test
    fun gettersMatchTheSnapshot() {
        val s = StreamStats()
        assertEquals(0.0, s.fps(), 0.0)
        assertEquals(0, s.calibrationFfcEventCount())
        for (i in 0 until 80) {
            s.onFrame(600_000L * i, 41 * ms * i, blank = i < 3, ffc = i in 40..44 || i == 70)
            assertEquals(s.snapshot().fps, s.fps(), 0.0)
            assertEquals(s.snapshot().calibrationFfcEvents, s.calibrationFfcEventCount())
        }
        assertEquals(2, s.calibrationFfcEventCount())
    }

    @Test
    fun emptySnapshotHasNoSteps() {
        val snap = StreamStats().snapshot()
        assertEquals(0.0, snap.fps, 0.0)
        assertNull(snap.ptsStepMinTicks)
        assertNotNull(snap)
    }
}
