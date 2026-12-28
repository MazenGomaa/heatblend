package io.github.mazengomaa.heatblend.blend

import org.junit.Assert.assertEquals
import org.junit.Test

/** B-M7: the first image's extra delay must not stay in the offset of a camera with an unknown clock. */
class UnknownClockTest {
    private val ms = 1_000_000L

    @Test fun theOffsetIsTheSmallestOfTheFirstSecond() {
        val c = UnknownClock()
        val base = 500_000 * ms // the two clocks are this far apart
        assertEquals(base + 200 * ms, c.toElapsed(0, base + 200 * ms)) // the first image: 200 ms late
        assertEquals(base + 40 * ms + 30 * ms, c.toElapsed(40 * ms, base + 40 * ms + 30 * ms)) // the next: 30 ms
        assertEquals(base + 80 * ms + 30 * ms, c.toElapsed(80 * ms, base + 80 * ms + 60 * ms))
        // After the first second it stays, so the times never jump.
        assertEquals(base + 2_000 * ms + 30 * ms, c.toElapsed(2_000 * ms, base + 2_000 * ms + 5 * ms))
    }
}
