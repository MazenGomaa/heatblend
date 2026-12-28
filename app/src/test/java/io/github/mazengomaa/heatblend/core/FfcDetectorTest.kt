package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

class FfcDetectorTest {
    private fun shorts(b: ByteBuffer) = ShortArray(W * H).also { b.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }

    @Test
    fun ffcSequence() {
        val a = shorts(TestFrames.thermalHalf(0))
        val b = shorts(TestFrames.thermalHalf(1))
        val d = FfcDetector()
        val states = listOf(a, b, b, b, a, a, b).map { d.update(it) }
        assertEquals(listOf(false, false, true, true, false, true, false), states)
        assertEquals(2, d.events)
    }

    /** The detector as it was before the bulk compare: byte by byte over the thermal half. */
    private class ByteWise {
        private val prev = ByteArray(THERMAL_BYTES)
        private var hasPrev = false
        private var run = 0
        var events = 0

        fun update(thermalHalf: ByteBuffer): Boolean {
            val start = thermalHalf.position()
            var same = hasPrev
            for (i in 0 until THERMAL_BYTES) {
                val b = thermalHalf.get(start + i)
                if (same && b != prev[i]) same = false
                prev[i] = b
            }
            hasPrev = true
            if (same) {
                if (run == 0) events++
                run++
            } else {
                run = 0
            }
            return same
        }
    }

    @Test
    fun sameAnswersAsTheByteWiseDetector() {
        val rnd = Random(7)
        fun frame(): ByteBuffer {
            val b = ByteBuffer.allocateDirect(THERMAL_BYTES)
            b.put(ByteArray(THERMAL_BYTES).also(rnd::nextBytes))
            b.flip()
            return b
        }
        val frames = List(4) { frame() }
        // One frame that differs from frame 0 in a single byte (the last one).
        val near = ByteBuffer.allocateDirect(THERMAL_BYTES)
        near.put(frames[0].duplicate())
        near.put(THERMAL_BYTES - 1, (near.get(THERMAL_BYTES - 1) + 1).toByte())
        near.flip()
        val all = frames + near
        val old = ByteWise()
        val new = FfcDetector()
        var k = 0
        repeat(200) {
            if (rnd.nextInt(3) != 0) k = rnd.nextInt(all.size) // one time in three the same frame again
            assertEquals(old.update(all[k].duplicate()), new.update(shorts(all[k])))
        }
        assertEquals(old.events, new.events)
    }
}
