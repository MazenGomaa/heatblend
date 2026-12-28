package io.github.mazengomaa.heatblend.blend

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class FramePairingTest {
    private val ms = 1_000_000L

    /** Phone frames every 40 ms with ±8 ms jitter; the thermal frame at t shows what the phone saw at t − 90 ms. */
    private fun ring(): Pair<PhoneFrameRing, LongArray> {
        val r = PhoneFrameRing(slots = 12, maxWidth = 2, maxHeight = 2)
        val rnd = Random(3)
        val times = LongArray(12) { 1_000 * ms + it * 40 * ms + rnd.nextLong(-8 * ms, 8 * ms) }
        for (t in times) { val s = r.beginWrite(); r.endWrite(s, 2, 2, t) }
        return r to times
    }

    @Test fun picksThePhoneFrameNearestThermalTimeMinusSync() {
        val (r, times) = ring()
        for (k in 0 until 40) {
            val thermalT = 1_150 * ms + k * 7 * ms
            val want = times.minByOrNull { kotlin.math.abs(it - (thermalT - 90 * ms)) }!!
            val slot = FramePairing.acquire(r, thermalT, syncMs = 90)
            assertEquals(want, r.timeNs(slot))
            r.release(slot)
        }
    }

    @Test fun changingSyncMovesTheChoice() {
        val (r, times) = ring()
        val thermalT = 1_300 * ms
        val a = FramePairing.acquire(r, thermalT, syncMs = 0); val ta = r.timeNs(a); r.release(a)
        val b = FramePairing.acquire(r, thermalT, syncMs = 200); val tb = r.timeNs(b); r.release(b)
        assertEquals(times.minByOrNull { kotlin.math.abs(it - thermalT) }, ta)
        assertEquals(times.minByOrNull { kotlin.math.abs(it - (thermalT - 200 * ms)) }, tb)
        assert(ta - tb in 160 * ms..240 * ms)
    }

    @Test fun negativeSyncLooksLater() {
        val (r, times) = ring()
        val s = FramePairing.acquire(r, 1_100 * ms, syncMs = -100)
        assertEquals(times.minByOrNull { kotlin.math.abs(it - 1_200 * ms) }, r.timeNs(s))
    }

    @Test fun emptyRingGivesNothing() = assertEquals(-1, FramePairing.acquire(PhoneFrameRing(2, 2, 2), 0, 90))
}
