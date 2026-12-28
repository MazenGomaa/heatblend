package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pins the Kotlin [PictureFilter] as the reference for render/picture_filter.cpp (checked by native-tests), the way
 * [SmoothFixtureTest] does for the upscale: after a change on purpose, delete the filter_*.bin fixtures and run this
 * test, which writes missing files and fails once.
 */
class PictureFilterFixtureTest {
    private val dir = File("../native-tests/fixtures")
    private val missing = ArrayList<String>()

    private fun pinned(name: String, a: ShortArray) {
        val bytes = ByteBuffer.allocate(a.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> a.forEach { b.putShort(it) } }.array()
        val f = File(dir, name)
        if (!f.exists()) {
            f.writeBytes(bytes)
            missing += name
        } else assertArrayEquals("$name differs from PictureFilter", f.readBytes(), bytes)
    }

    @Test fun kotlinOutputMatchesFixtures() {
        val f = PictureFilter()
        val normal = TestFrames.raw("iron_01.bin") // = smooth_input.bin
        for ((name, noise, detail) in listOf(Triple("noise", true, false), Triple("detail", false, true), Triple("both", true, true))) {
            f.runKotlin(normal, 1f, noise, detail)
            pinned("filter_$name.bin", f.out)
        }
        val high = TestFrames.raw("iron_low_02.bin")
        pinned("filter_input_high.bin", high)
        f.runKotlin(high, PictureFilter.HIGH_RANGE_FACTOR, true, true)
        pinned("filter_both_high.bin", f.out)
        assertTrue("fixtures were missing, written now from PictureFilter (check them, then commit): $missing", missing.isEmpty())
    }
}
