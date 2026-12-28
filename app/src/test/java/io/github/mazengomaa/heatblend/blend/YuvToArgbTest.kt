package io.github.mazengomaa.heatblend.blend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

class YuvToArgbTest {
    // (Y, U, V) → expected ARGB (full-range BT.601, as JPEG / camera YUV_420_888)
    private val white = Triple(255, 128, 128) to 0xFFFFFFFF.toInt()
    private val black = Triple(0, 128, 128) to 0xFF000000.toInt()
    private val red = Triple(76, 85, 255) to 0xFFFE0000.toInt()
    private val grey = Triple(128, 128, 128) to 0xFF808080.toInt()

    private fun close(expected: Int, actual: Int) {
        assertEquals("alpha", 0xFF, actual ushr 24)
        for (sh in intArrayOf(16, 8, 0)) {
            val e = (expected shr sh) and 0xFF; val a = (actual shr sh) and 0xFF
            assertTrue("expected %08x got %08x".format(expected, actual), abs(e - a) <= 2)
        }
    }

    /** A 4×4 picture whose 2×2 blocks are white, black, red, grey; [uvPixel] 1 = planar, 2 = interleaved. */
    private fun run(yRow: Int, uvRow: Int, uvPixel: Int) {
        val blocks = arrayOf(white, black, red, grey)
        val y = ByteArray(yRow * 4)
        val uv = ByteArray(uvRow * 2 + 2)
        val uArr = if (uvPixel == 1) ByteArray(uvRow * 2) else uv
        val vArr = if (uvPixel == 1) ByteArray(uvRow * 2) else uv
        val vOff = if (uvPixel == 1) 0 else 1
        for (by in 0..1) for (bx in 0..1) {
            val (yuv, _) = blocks[by * 2 + bx]
            for (dy in 0..1) for (dx in 0..1) y[(by * 2 + dy) * yRow + bx * 2 + dx] = yuv.first.toByte()
            uArr[by * uvRow + bx * uvPixel] = yuv.second.toByte()
            vArr[by * uvRow + bx * uvPixel + vOff] = yuv.third.toByte()
        }
        val uBuf = ByteBuffer.wrap(uArr)
        val vBuf = if (uvPixel == 1) ByteBuffer.wrap(vArr) else ByteBuffer.wrap(uv, 1, uv.size - 1).slice()
        val out = IntArray(16)
        YuvToArgb.convert(ByteBuffer.wrap(y), yRow, uBuf, vBuf, uvRow, uvPixel, 4, 4, out)
        for (py in 0..3) for (px in 0..3) close(blocks[(py / 2) * 2 + px / 2].second, out[py * 4 + px])
    }

    @Test fun planarTightRows() = run(yRow = 4, uvRow = 2, uvPixel = 1)
    @Test fun planarPaddedRows() = run(yRow = 8, uvRow = 6, uvPixel = 1)
    @Test fun interleavedPaddedRows() = run(yRow = 8, uvRow = 8, uvPixel = 2)

    @Test fun arrayVersionMatchesTheReferenceOnARandomPicture() {
        val rnd = kotlin.random.Random(2)
        for ((w, h, uvPixel) in listOf(Triple(64, 48, 2), Triple(30, 22, 1), Triple(7, 5, 2))) {
            val yRow = w + 3; val uvRow = (w + 1) / 2 * uvPixel + 5
            val y = ByteArray(yRow * h).also { rnd.nextBytes(it) }
            val uv = ByteArray(uvRow * ((h + 1) / 2) + 2).also { rnd.nextBytes(it) }
            val u = if (uvPixel == 1) uv else uv
            val v = if (uvPixel == 1) ByteArray(uv.size).also { rnd.nextBytes(it) } else uv.copyOfRange(1, uv.size)
            val ref = IntArray(w * h); val fast = IntArray(w * h)
            YuvToArgb.convert(ByteBuffer.wrap(y), yRow, ByteBuffer.wrap(u), ByteBuffer.wrap(v), uvRow, uvPixel, w, h, ref)
            YuvToArgb.convert(y, yRow, u, v, uvRow, uvPixel, w, h, fast)
            org.junit.Assert.assertArrayEquals("$w x $h, pixel stride $uvPixel", ref, fast)
        }
    }

    // The native conversion must give these pixels too. Three pictures from a fixed generator; the hash
    // of the converted pixels is pinned here and, with the same generator, in native-tests/test_main.cpp.
    private class Lcg(private var x: Int) {
        fun fill(a: ByteArray) { for (i in a.indices) { x = x * 1103515245 + 12345; a[i] = (x ushr 16).toByte() } }
    }

    private fun fnv(px: IntArray): Long {
        var h = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
        for (p in px) for (sh in intArrayOf(0, 8, 16, 24)) { h = h xor ((p ushr sh) and 0xFF).toLong(); h *= 0x100000001b3L }
        return h
    }

    /** y: yRow x h bytes; planar: u then v, uvRow x ch each; interleaved: one buffer of uvRow x ch + 1, v one byte in. */
    private fun vectorHash(seed: Int, w: Int, h: Int, yRow: Int, uvRow: Int, uvPixel: Int, arrays: Boolean): Long {
        val g = Lcg(seed)
        val ch = (h + 1) / 2
        val y = ByteArray(yRow * h).also(g::fill)
        val u: ByteArray; val v: ByteArray
        if (uvPixel == 1) { u = ByteArray(uvRow * ch).also(g::fill); v = ByteArray(uvRow * ch).also(g::fill) }
        else { u = ByteArray(uvRow * ch + 1).also(g::fill); v = u.copyOfRange(1, u.size) }
        val out = IntArray(w * h)
        if (arrays) YuvToArgb.convert(y, yRow, u, v, uvRow, uvPixel, w, h, out)
        else YuvToArgb.convert(ByteBuffer.wrap(y), yRow, ByteBuffer.wrap(u), ByteBuffer.wrap(v), uvRow, uvPixel, w, h, out)
        return fnv(out)
    }

    @Test fun thePixelsOfThreeFixedPicturesArePinned() {
        for (arrays in listOf(false, true)) {
            assertEquals(HASH_640x480_PLANAR, vectorHash(1, 640, 480, 640, 320, 1, arrays))
            assertEquals(HASH_6x4_INTERLEAVED, vectorHash(2, 6, 4, 8, 8, 2, arrays))
            assertEquals(HASH_5x3_ODD_PLANAR, vectorHash(3, 5, 3, 7, 5, 1, arrays))
        }
    }

    private companion object {
        const val HASH_640x480_PLANAR = 4142267196471353725L
        const val HASH_6x4_INTERLEAVED = 6006104197194182203L
        const val HASH_5x3_ODD_PLANAR = -6238471935243190821L
    }
}
