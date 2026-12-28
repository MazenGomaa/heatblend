package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pins the Kotlin upscale as the reference for the native one (render/smooth.cpp, checked by native-tests/smooth test):
 * the input frame and the k = 2 / 4 outputs live in native-tests/fixtures. They must exist and match, so a change to
 * [Smoother] fails here until the fixtures (and the native port) are updated on purpose: delete them and run this test,
 * which writes a missing file and fails once.
 */
class SmoothFixtureTest {
    private val dir = File("../native-tests/fixtures")
    private val missing = ArrayList<String>()

    private fun le(a: ShortArray): ByteArray =
        ByteBuffer.allocate(a.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> a.forEach { b.putShort(it) } }.array()

    private fun pinned(name: String, bytes: ByteArray) {
        val f = File(dir, name)
        if (!f.exists()) {
            f.writeBytes(bytes)
            missing += name
        } else assertArrayEquals("$name differs from Smoother", f.readBytes(), bytes)
    }

    @Test fun kotlinOutputMatchesFixtures() {
        val src = TestFrames.raw("iron_01.bin")
        pinned("smooth_input.bin", le(src))
        for (k in listOf(2, 4)) {
            val s = Smoother(k)
            s.run(src)
            pinned("smooth_k$k.bin", le(s.out))
        }
        assertTrue("fixtures were missing, written now from Smoother (check them, then commit): $missing", missing.isEmpty())
    }
}
