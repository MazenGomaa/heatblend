package io.github.mazengomaa.heatblend.sim

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.core.readRawPhoto
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * LiveViewModel.takePhoto on the real app with a [SimCamera] and a [FileCaptureStore]: what the message says, that a
 * frozen picture is saved at once, and that a request with no picture to take expires instead of firing later.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class PhotoCaptureTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val dir: File = Files.createTempDirectory("captures").toFile()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(sim, host, FileCaptureStore(dir)),
            )
        }

        // The runtime is one per process: later test classes (screenshots) must not inherit this simulated camera.
        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    private fun takePhoto() = compose.runOnUiThread { app.vm.takePhoto(Orientation.DEFAULT) }

    @Test
    fun noPictureYetSaysSo() {
        takePhoto()
        assertEquals("No picture to save", app.vm.captureMessage)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test
    fun frozenPictureIsSavedAtOnce() {
        app.startStreaming()
        compose.runOnUiThread { app.vm.frozen = true }
        app.idle()
        takePhoto()
        app.waitUntil("photo saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val stem = app.vm.captureMessage!!.removePrefix("Saved ")
        val raw = File(dir, "$stem.tir").inputStream().use { readRawPhoto(it) }
        assertEquals(W * H, raw.raw.size)
        assertTrue(raw.highGain)
        assertFalse(raw.ffc)
        val meta = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertEquals(Gain.HIGH, meta.gain)
        assertTrue(File(dir, "$stem.jpg").length() > 0)
        assertTrue(meta.frozen)
    }

    /** L-M14: the photo's time is when its frame came, not when the button was tapped. */
    @Test
    fun aPhotoOfAFrozenPictureHasTheTimeOfItsFrame() {
        app.startStreaming()
        compose.runOnUiThread { app.vm.frozen = true }
        app.idle()
        val frozenAt = System.currentTimeMillis()
        val clock0 = android.os.SystemClock.elapsedRealtime()
        app.idle(5_000)
        val waited = android.os.SystemClock.elapsedRealtime() - clock0
        val tappedAt = System.currentTimeMillis()
        takePhoto()
        app.waitUntil("photo saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val stem = app.vm.captureMessage!!.removePrefix("Saved ")
        val iso = parseCaptureMeta(File(dir, "$stem.json").readText()).timeIso
        val time = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        // The wall clock does not follow the test's own clock, so the age is measured on the latter.
        assertTrue("frozen $frozenAt, tapped $tappedAt, waited $waited ms, saved $time", tappedAt - time >= waited - 100)
    }

    @Test
    fun aLivePhotoIsNotMarkedFrozen() {
        app.startStreaming()
        takePhoto()
        app.waitUntil("photo saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val stem = app.vm.captureMessage!!.removePrefix("Saved ")
        assertFalse(parseCaptureMeta(File(dir, "$stem.json").readText()).frozen)
    }

    @Test
    fun aSecondTapWhilePendingIsIgnoredAndAStaleRequestExpires() {
        // A picture on screen but none held by the renderer (no frame ever arrived): the request cannot be served.
        compose.runOnUiThread { app.vm.showStill(IntArray(W * H), Readings(0, 0, "", 0, 0, "", "", "", "")) }
        takePhoto()
        app.idle(1000)
        assertEquals(null, app.vm.captureMessage) // still waiting
        takePhoto() // ignored: had it replaced the first, nothing would show until 3 s after this tap
        app.idle(1100)
        assertEquals("Photo not saved: no picture", app.vm.captureMessage)
        assertEquals(0, dir.listFiles()!!.size)
    }
}
