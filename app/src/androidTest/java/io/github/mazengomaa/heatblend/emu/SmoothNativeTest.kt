package io.github.mazengomaa.heatblend.emu

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.PictureFilter
import io.github.mazengomaa.heatblend.core.Smoother
import io.github.mazengomaa.heatblend.core.W
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** On a real device (ARM64 or the emulator): the C++ upscale and picture filter load, run and equal the Kotlin ones bit for bit. */
@RunWith(AndroidJUnit4::class)
class SmoothNativeTest {
    @Test
    fun nativeEqualsKotlin() {
        val rnd = Random(1)
        // Random over the whole 16-bit range: every rounding and clamp case, including the largest values.
        val src = ShortArray(W * H) { rnd.nextInt(65536).toShort() }
        for (k in listOf(2, 4)) {
            val s = Smoother(k)
            s.run(src)
            assertTrue("${k}x ran native", s.ranNative)
            val native = s.out.copyOf()
            s.runKotlin(src)
            assertArrayEquals("${k}x", s.out, native)
        }
    }

    @Test
    fun nativePictureFilterEqualsKotlin() {
        val rnd = Random(2)
        val frames = listOf(
            ShortArray(W * H) { rnd.nextInt(65536).toShort() },
            ShortArray(W * H) { (20_000 + it % W * 3 + rnd.nextInt(40)).toShort() }, // a sloped scene with noise
        )
        val f = PictureFilter()
        for (src in frames) for (normal in listOf(true, false)) for ((noise, detail) in listOf(true to false, false to true, true to true)) {
            f.run(src, normal, noise, detail)
            assertTrue("ran native", f.ranNative)
            val native = f.out.copyOf()
            f.runKotlin(src, if (normal) 1f else PictureFilter.HIGH_RANGE_FACTOR, noise, detail)
            assertArrayEquals("normal $normal noise $noise detail $detail", f.out, native)
        }
    }
}
