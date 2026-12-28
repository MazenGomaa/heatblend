package io.github.mazengomaa.heatblend.core

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTest {
    private val entries: JSONArray = JSONArray(
        String(TestFrames::class.java.getResourceAsStream("/frames/frames.json")!!.readBytes())
    )
    private val copied = setOf("wall_01.bin", "iron_01.bin", "iron_02.bin", "iron_low_02.bin")

    @Test
    fun fixturesReproduceRecordedStats() {
        var checked = 0
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            val file = e.getString("file")
            if (file !in copied) continue
            val frame = TestFrames.buffer(file)
            assertEquals(FRAME_BYTES, frame.capacity())
            val raw = TestFrames.raw(file)
            assertFalse(file, isBlank(raw))
            assertEquals(file, e.getInt("max_raw"), raw.maxOf { it.toInt() and 0xFFFF })
            assertEquals(file, e.getInt("min_raw"), raw.minOf { it.toInt() and 0xFFFF })
            val xy = e.getJSONArray("spot_xy")
            assertEquals(file, e.getDouble("spot_raw"), spotMean(raw, xy.getInt(0), xy.getInt(1)), 0.1)
            assertEquals(file, e.getDouble("max_c_formula"), rawToCelsius(e.getInt("max_raw")), 0.01)
            checked++
        }
        assertEquals(copied.size, checked)
    }

    /** The read as it was before the bulk read: two single-byte reads per value. */
    private fun readThermalByteWise(frame: java.nio.ByteBuffer, out: ShortArray) {
        for (i in 0 until W * H) {
            val p = THERMAL_OFFSET + 2 * i
            out[i] = ((frame.get(p).toInt() and 0xFF) or (frame.get(p + 1).toInt() shl 8)).toShort()
        }
    }

    @Test
    fun bulkReadIsBitIdenticalToTheByteWiseRead() {
        val rnd = java.util.Random(260)
        for (direct in listOf(true, false)) for (order in listOf(java.nio.ByteOrder.BIG_ENDIAN, java.nio.ByteOrder.LITTLE_ENDIAN)) repeat(5) { round ->
            val frame = if (direct) java.nio.ByteBuffer.allocateDirect(FRAME_BYTES) else java.nio.ByteBuffer.allocate(FRAME_BYTES)
            frame.put(ByteArray(FRAME_BYTES).also(rnd::nextBytes))
            frame.order(order)
            frame.position(round * 1000) // the read does not depend on the buffer's position or byte order
            val view = thermalShorts(frame)
            val want = ShortArray(W * H).also { readThermalByteWise(frame, it) }
            val got = ShortArray(W * H)
            repeat(2) { // the view is kept and read again every frame
                got.fill(0)
                readThermal(view, got)
                assertTrue(want.contentEquals(got))
            }
            assertTrue(want.contentEquals(ShortArray(W * H).also { readThermal(frame, it) }))
            assertEquals(round * 1000, frame.position())
            // The view follows the buffer's memory: a new frame in the same buffer reads through the same view.
            frame.put(THERMAL_OFFSET + 5, 0x7F)
            frame.put(THERMAL_OFFSET + 4, 0x01)
            readThermal(view, got)
            assertEquals(0x7F01, got[2].toInt() and 0xFFFF)
        }
        // The whole 16-bit range, high bit included.
        val f = java.nio.ByteBuffer.allocateDirect(FRAME_BYTES)
        for (i in 0 until W * H) {
            val v = i * 4 / 3
            f.put(THERMAL_OFFSET + 2 * i, v.toByte())
            f.put(THERMAL_OFFSET + 2 * i + 1, (v shr 8).toByte())
        }
        val got = ShortArray(W * H).also { readThermal(f, it) }
        for (i in 0 until W * H) assertEquals((i * 4 / 3) and 0xFFFF, got[i].toInt() and 0xFFFF)
    }

    @Test
    fun overRange() {
        val iron = TestFrames.raw("iron_02.bin")
        assertTrue(overRangeCount(iron, highGain = true) > 0)
        assertEquals(HIGH_GAIN_RAW_MAX, iron.maxOf { it.toInt() and 0xFFFF })
        assertEquals(0, overRangeCount(TestFrames.raw("wall_01.bin"), highGain = true))
        val low = TestFrames.raw("iron_low_02.bin")
        assertEquals(0, overRangeCount(low, highGain = false))
        assertTrue(low.maxOf { it.toInt() and 0xFFFF } > HIGH_GAIN_RAW_MAX)
    }

    @Test
    fun blank() {
        assertTrue(isBlank(ShortArray(W * H) { 0x8000.toShort() }))
        assertFalse(isBlank(ShortArray(W * H) { 0x8001.toShort() }))
    }

    @Test
    fun formula() {
        assertEquals(185.1, rawToCelsius(29_328), 0.01)
    }
}
