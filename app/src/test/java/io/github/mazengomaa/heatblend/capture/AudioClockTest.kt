package io.github.mazengomaa.heatblend.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/** Audio sample times follow the sample count, and jump ahead (leaving a gap) when the microphone lost samples. */
class AudioClockTest {
    private val rate = 44_100

    private fun us(samples: Long) = samples * 1_000_000L / rate

    @Test fun firstReadIsAnchoredAtItsStartOnTheWallClock() {
        val c = AudioClock(rate)
        // 2048 samples (46.4 ms) arrive at 10 s: they started 46.4 ms before.
        assertEquals(10_000_000L - us(2048), c.onRead(2048, 10_000_000L))
    }

    @Test fun contiguousReadsFollowTheSampleCount() {
        val c = AudioClock(rate)
        val start = c.onRead(2048, 10_000_000L)
        var now = 10_000_000L
        for (i in 1..100) {
            now += us(2048) + (if (i % 2 == 0) 15_000L else -15_000L) // scheduling jitter, no loss
            assertEquals(start + us(2048L * i), c.onRead(2048, now))
        }
        assertEquals(0L, c.lostUs)
        assertEquals(us(2048L * 101), c.writtenUs)
    }

    @Test fun lostSamplesLeaveAGapInsteadOfPullingLaterAudioEarlier() {
        val c = AudioClock(rate)
        val start = c.onRead(2048, 10_000_000L)
        // The microphone dropped 500 ms: the next chunk arrives 500 ms later than its sample count says.
        val now = 10_000_000L + us(2048) + 500_000L
        val t = c.onRead(2048, now)
        assertEquals(now - us(2048), t)
        assertEquals(500_000.0, c.lostUs.toDouble(), 100.0)
        // After the jump, contiguous again.
        assertEquals((t + us(2048)).toDouble(), c.onRead(2048, now + us(2048)).toDouble(), 1.0) // µs rounding
        assertEquals(start, 10_000_000L - us(2048))
    }

    @Test fun anEmptyReadKeepsTheTime() {
        val c = AudioClock(rate)
        val start = c.onRead(1000, 1_000_000L)
        assertEquals(start + us(1000), c.onRead(0, 9_000_000L))
        assertEquals(start + us(1000), c.nextUs)
    }
}
