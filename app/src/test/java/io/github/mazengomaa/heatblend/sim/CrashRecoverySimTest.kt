package io.github.mazengomaa.heatblend.sim

import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.RawVideoWriter
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The runtime's start sweep settles a recording a crash cut short, before anything lists the captures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashRecoverySimTest {
    private val dir: File = Files.createTempDirectory("captures").toFile()

    @After fun cleanUp() {
        CameraRuntime.uninstallForTest()
        dir.deleteRecursively()
    }

    @Test fun startPublishesTheRawFramesOfACutShortRecording() {
        val stem = "HeatBlend_20261109_101500"
        File(dir, "$stem.mp4").writeBytes(ByteArray(64)) // the muxer never wrote its index
        File(dir, "$stem.trv").outputStream().use { out ->
            val w = RawVideoWriter(out)
            repeat(3) { i -> w.write(i * 40_000_000L, ShortArray(W * H) { (i + it).toShort() }, highGain = true, ffc = false) }
            out.write(ByteArray(7)) // half a record: where the kill cut it
        }
        val store = FileCaptureStore(dir)
        val rt = CameraRuntime.installForTest(ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(SimCamera(), FakeUsbHost(), store))
        runBlocking { rt.recoverySweep.join() }
        assertFalse(File(dir, "$stem.mp4").exists())
        val item = store.list().single()
        assertEquals(stem, item.stem)
        assertTrue(item.hasRaw)
        val meta = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertTrue(meta.recovered)
        assertEquals(3, meta.frames)
    }
}
