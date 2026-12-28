package io.github.mazengomaa.heatblend.blend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneFrameRingTest {
    private fun push(ring: PhoneFrameRing, timeNs: Long, fill: Int = timeNs.toInt()): Int {
        val s = ring.beginWrite()
        if (s >= 0) { ring.pixels(s)[0] = fill; ring.endWrite(s, 4, 3, timeNs) }
        return s
    }

    // B-M10: without Blend the ring takes no memory.
    @Test fun aSlotGetsItsMemoryAtItsFirstPicture() {
        val ring = PhoneFrameRing(slots = 3, maxWidth = 4, maxHeight = 3)
        assertEquals(0, ring.allocatedForTest())
        val s = ring.beginWrite()
        assertEquals(12, ring.pixels(s).size)
        assertEquals(1, ring.allocatedForTest())
    }

    @Test fun emptyRingHasNothingToRead() {
        assertEquals(-1, PhoneFrameRing(slots = 3, maxWidth = 4, maxHeight = 3).acquireNearest(0))
    }

    @Test fun picksTheSlotNearestInTime() {
        val ring = PhoneFrameRing(slots = 12, maxWidth = 4, maxHeight = 3)
        for (i in 0 until 10) push(ring, i * 40_000_000L) // 25 fps
        val s = ring.acquireNearest(131_000_000L)
        assertEquals(120_000_000L, ring.timeNs(s))
        assertEquals(120_000_000, ring.pixels(s)[0])
        assertEquals(4, ring.width(s)); assertEquals(3, ring.height(s))
        ring.release(s)
        val late = ring.acquireNearest(Long.MAX_VALUE, maxAgeNs = Long.MAX_VALUE)
        assertEquals(360_000_000L, ring.timeNs(late)); ring.release(late)
    }

    @Test fun oldFramesAreOverwrittenOnceTheRingIsFull() {
        val ring = PhoneFrameRing(slots = 3, maxWidth = 4, maxHeight = 3)
        for (i in 0 until 5) push(ring, i * 10L)
        val s = ring.acquireNearest(0)
        assertEquals(20L, ring.timeNs(s)) // 0 and 10 are gone
    }

    @Test fun aSlotBeingReadIsNeverOverwritten() {
        val ring = PhoneFrameRing(slots = 3, maxWidth = 4, maxHeight = 3)
        push(ring, 100, fill = 7)
        val held = ring.acquireNearest(100)
        for (i in 1..20) assertNotEquals(held, push(ring, 100L + i))
        assertEquals(100L, ring.timeNs(held)); assertEquals(7, ring.pixels(held)[0])
        ring.release(held)
        var reused = false
        for (i in 21..23) if (push(ring, 100L + i) == held) reused = true
        assertTrue("released slot is reused", reused)
    }

    @Test fun allSlotsHeldMeansNoFreeSlotAndNoOverwrite() {
        val ring = PhoneFrameRing(slots = 2, maxWidth = 4, maxHeight = 3)
        push(ring, 1); push(ring, 2)
        val a = ring.acquireNearest(1); val b = ring.acquireNearest(2)
        assertEquals(-1, ring.beginWrite())
        ring.release(a); ring.release(b)
        assertTrue(ring.beginWrite() >= 0)
    }

    @Test fun aSlotBeingWrittenIsNotReadable() {
        val ring = PhoneFrameRing(slots = 2, maxWidth = 4, maxHeight = 3)
        push(ring, 50)
        val w = ring.beginWrite()
        val s = ring.acquireNearest(Long.MAX_VALUE, maxAgeNs = Long.MAX_VALUE)
        assertNotEquals(w, s); assertEquals(50L, ring.timeNs(s))
    }

    @Test fun clearForgetsAllFrames() {
        val ring = PhoneFrameRing(slots = 3, maxWidth = 4, maxHeight = 3)
        push(ring, 1); ring.clear()
        assertEquals(-1, ring.acquireNearest(1))
    }

    @Test fun pushAndReadDoNotAllocate() {
        val ring = PhoneFrameRing(slots = 12, maxWidth = 64, maxHeight = 48)
        // java.lang.management is not in android.jar (compile classpath) but is in the test JVM: reach it by reflection.
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        val allocated = Class.forName("com.sun.management.ThreadMXBean")
            .getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
        @Suppress("DEPRECATION") val tid = Thread.currentThread().id
        fun bytes() = allocated.invoke(bean, tid) as Long
        fun cycle(n: Int, base: Long) {
            for (i in 0 until n) {
                val t = base + i * 40_000_000L
                push(ring, t)
                val s = ring.acquireNearest(t - 90_000_000L)
                if (s >= 0) ring.release(s)
            }
        }
        cycle(20_000, 0) // warm up (JIT)
        val before = bytes()
        cycle(10_000, 1_000_000_000_000L)
        val used = bytes() - before
        assertTrue("allocated $used bytes", used < 1024)
    }

    @Test fun acquireAfterGivesTheOldestNewerFrame() {
        val ring = PhoneFrameRing(slots = 4, maxWidth = 4, maxHeight = 3)
        for (t in longArrayOf(10, 20, 30)) push(ring, t)
        val a = ring.acquireAfter(10); assertEquals(20L, ring.timeNs(a)); ring.release(a)
        val b = ring.acquireAfter(25); assertEquals(30L, ring.timeNs(b)); ring.release(b)
        assertEquals(-1, ring.acquireAfter(30))
    }

    @Test fun nearestOlderThanMaxAgeIsNotTaken() {
        val ring = PhoneFrameRing(slots = 1, maxWidth = 4, maxHeight = 3)
        push(ring, 1_000_000_000L)
        assertEquals(-1, ring.acquireNearest(1_600_000_000L)) // 600 ms away: stale
        val s = ring.acquireNearest(1_400_000_000L) // 400 ms away: taken
        assertEquals(1_000_000_000L, ring.timeNs(s)); ring.release(s)
        assertEquals(0, ring.beginWrite()) // the refused acquire held nothing: one release frees the only slot
    }
}
