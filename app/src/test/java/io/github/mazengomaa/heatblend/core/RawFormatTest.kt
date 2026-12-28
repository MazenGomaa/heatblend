package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random

class RawFormatTest {
    private fun randomFrame(rnd: Random): ShortArray = ShortArray(W * H) { rnd.nextInt(65536).toShort() }

    /** A smooth warm scene with a hot blob, like a real frame (neighbouring pixels differ by a few counts). */
    private fun smoothFrame(t: Int): ShortArray = ShortArray(W * H) { i ->
        val x = i % W
        val y = i / W
        val blob = 400.0 / (1.0 + ((x - 100 - t) * (x - 100 - t) + (y - 90) * (y - 90)) / 300.0)
        (20_000 + x / 4 + y / 3 + blob.toInt()).toShort()
    }

    private fun video(frames: List<ShortArray>, flags: (Int) -> Pair<Boolean, Boolean> = { false to false }): ByteArray {
        val bos = ByteArrayOutputStream()
        val w = RawVideoWriter(bos)
        frames.forEachIndexed { i, f -> val (h, c) = flags(i); w.write(i * 40_000_000L, f, h, c) }
        w.close()
        return bos.toByteArray()
    }

    @Test
    fun photoRoundTripsExactly() {
        val rnd = Random(1)
        val raw = randomFrame(rnd)
        raw[0] = 0; raw[1] = 65535.toShort(); raw[2] = 29_328.toShort()
        val bos = ByteArrayOutputStream()
        writeRawPhoto(bos, raw, highGain = true, ffc = false)
        assertEquals(98_320, bos.size())
        val back = readRawPhoto(ByteArrayInputStream(bos.toByteArray()))
        assertArrayEquals(raw, back.raw)
        assertTrue(back.highGain)
        assertFalse(back.ffc)
        val bos2 = ByteArrayOutputStream()
        writeRawPhoto(bos2, raw, highGain = false, ffc = true)
        val b2 = readRawPhoto(ByteArrayInputStream(bos2.toByteArray()))
        assertFalse(b2.highGain)
        assertTrue(b2.ffc)
    }

    @Test
    fun photoRejectsBadMagic() {
        val bos = ByteArrayOutputStream()
        writeRawPhoto(bos, ShortArray(W * H), false, false)
        val bytes = bos.toByteArray()
        bytes[0] = 'X'.code.toByte()
        try {
            readRawPhoto(ByteArrayInputStream(bytes))
            fail("bad magic must be rejected")
        } catch (e: java.io.IOException) {
            // expected
        }
    }

    @Test
    fun videoRoundTripsExactly() {
        val rnd = Random(2)
        val frames = List(50) { if (it % 2 == 0) randomFrame(rnd) else smoothFrame(it) }
        val bytes = video(frames) { (it % 3 == 0) to (it % 7 == 0) }
        val r = RawVideoReader(ByteArraySeekable(bytes))
        assertEquals(50, r.frameCount)
        val dest = ShortArray(W * H)
        for (i in frames.indices) {
            assertEquals(i * 40_000_000L, r.timeNs(i))
            val flags = r.read(i, dest)
            assertArrayEquals("frame $i", frames[i], dest)
            assertEquals(i % 3 == 0, flags and 1 != 0)
            assertEquals(i % 7 == 0, flags and 2 != 0)
        }
        // random access, out of order
        r.read(30, dest); assertArrayEquals(frames[30], dest)
        r.read(3, dest); assertArrayEquals(frames[3], dest)
    }

    // A thumbnail indexes only the first records, and they read as in the full reader.
    @Test
    fun aLimitedReaderIndexesOnlyTheFirstRecordsAndReadsThemTheSame() {
        val rnd = Random(3)
        val frames = List(12) { if (it % 2 == 0) randomFrame(rnd) else smoothFrame(it) }
        val bytes = video(frames) { (it % 2 == 0) to (it % 3 == 0) }
        val whole = RawVideoReader(ByteArraySeekable(bytes))
        val a = ShortArray(W * H)
        val b = ShortArray(W * H)
        for (limit in listOf(1, 3, 12, 100)) {
            val r = RawVideoReader(ByteArraySeekable(bytes), limit)
            assertEquals(minOf(limit, 12), r.frameCount)
            for (i in 0 until r.frameCount) {
                assertEquals(whole.read(i, a), r.read(i, b))
                assertArrayEquals("limit $limit frame $i", a, b)
                assertEquals(whole.timeNs(i), r.timeNs(i))
            }
        }
        assertEquals(0, RawVideoReader(ByteArraySeekable(bytes), 0).frameCount)
    }

    @Test
    fun videoSkipsTruncatedTail() {
        val frames = List(5) { smoothFrame(it) }
        val bytes = video(frames)
        val whole = RawVideoReader(ByteArraySeekable(bytes))
        assertEquals(5, whole.frameCount)
        for (cut in listOf(bytes.size - 1, bytes.size - 50)) {
            val r = RawVideoReader(ByteArraySeekable(bytes.copyOf(cut)))
            assertEquals(4, r.frameCount)
            val dest = ShortArray(W * H)
            r.read(3, dest)
            assertArrayEquals(frames[3], dest)
        }
    }

    @Test
    fun videoCompressesSmoothFrames() {
        val frames = List(20) { smoothFrame(it) }
        val bytes = video(frames)
        val rawSize = 20 * W * H * 2
        assertTrue("size ${bytes.size} of $rawSize", bytes.size < rawSize * 0.6)
    }

    @Test
    fun writerAllocatesNoBuffersPerFrame() {
        val w = RawVideoWriter(ByteArrayOutputStream())
        val f = smoothFrame(0)
        w.write(0, f, false, false)
        val first = w.scratchBuffers()
        w.write(40_000_000, smoothFrame(1), true, false)
        val second = w.scratchBuffers()
        assertEquals(first.size, second.size)
        first.indices.forEach { assertSame(first[it], second[it]) }
        w.close()
    }
}
