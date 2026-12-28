package io.github.mazengomaa.heatblend.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gallery's thumbnails have a limit. */
class ThumbCacheTest {
    private fun cache(max: Long) = ThumbCache<ByteArray>(max) { it.size }

    @Test fun theLeastRecentlyUsedLeavesFirst() {
        val c = cache(300)
        assertEquals(emptyList<String>(), c.put("a", ByteArray(100)))
        assertEquals(emptyList<String>(), c.put("b", ByteArray(100)))
        assertEquals(emptyList<String>(), c.put("c", ByteArray(100)))
        c.touch("a") // shown again: b is now the oldest
        assertEquals(listOf("b"), c.put("d", ByteArray(100)))
        assertTrue("a" in c); assertFalse("b" in c); assertTrue("c" in c); assertTrue("d" in c)
        assertEquals(300, c.bytes)
        // A large one pushes out as many as it needs, oldest first.
        assertEquals(listOf("c", "a"), c.put("e", ByteArray(150)))
        assertEquals(250, c.bytes)
        assertEquals(2, c.size)
    }

    @Test fun anEvictedKeyCanComeBack() {
        val c = cache(200)
        c.put("a", ByteArray(100)); c.put("b", ByteArray(100))
        assertEquals(listOf("a"), c.put("c", ByteArray(100)))
        assertFalse("a" in c)
        assertEquals(listOf("b"), c.put("a", ByteArray(100)))
        assertTrue("a" in c)
        assertEquals(200, c.bytes)
    }

    @Test fun replacingAndRemovingKeepTheByteCountRight() {
        val c = cache(300)
        c.put("a", ByteArray(100))
        assertEquals(emptyList<String>(), c.put("a", ByteArray(250))) // the old "a" is not counted against the new one
        assertEquals(250, c.bytes)
        c.remove("a")
        c.remove("a")
        c.touch("nothing")
        assertEquals(0, c.bytes)
        assertEquals(0, c.size)
    }

    @Test fun oneTooLargeToKeepIsNotKept() {
        val c = cache(100)
        c.put("a", ByteArray(60))
        assertEquals(listOf("big"), c.put("big", ByteArray(101)))
        assertFalse("big" in c)
        assertTrue("a" in c) // nothing was thrown out for it
        assertEquals(60, c.bytes)
    }
}
