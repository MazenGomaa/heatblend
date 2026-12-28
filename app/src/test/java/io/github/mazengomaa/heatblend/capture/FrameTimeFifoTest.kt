package io.github.mazengomaa.heatblend.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/** The encoder's output-to-input time mapping: in order, never backwards, growing past its first size. */
class FrameTimeFifoTest {
    @Test fun outputsTakeTheInputTimesInOrder() {
        val f = FrameTimeFifo(4)
        f.push(1_000); f.push(41_000)
        assertEquals(1_000, f.next())
        f.push(81_000)
        assertEquals(41_000, f.next())
        assertEquals(81_000, f.next())
        assertEquals(0, f.count)
    }

    @Test fun growsWhenTheEncoderHoldsMoreFramesThanItsSize() {
        val f = FrameTimeFifo(2)
        f.push(5) // wraps the ring before it grows
        assertEquals(5, f.next())
        for (t in 10L..19L) f.push(t)
        assertEquals(10, f.count)
        assertEquals((10L..19L).toList(), List(10) { f.next() })
    }

    @Test fun anOutputWithNoInputNeverGoesBackInTime() {
        val f = FrameTimeFifo()
        assertEquals(0, f.next())
        f.push(500)
        assertEquals(500, f.next())
        assertEquals(501, f.next())
        assertEquals(502, f.next())
    }
}
