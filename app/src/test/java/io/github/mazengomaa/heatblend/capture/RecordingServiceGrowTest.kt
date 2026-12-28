package io.github.mazengomaa.heatblend.capture

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.sim.FakePhoneFrames
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import android.graphics.Bitmap
import android.graphics.Canvas
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Blend switched on during a recording gives the service the camera type, once. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class RecordingServiceGrowTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val starts = CopyOnWriteArrayList<Pair<Boolean, Boolean>>()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(),
                CameraRuntime.TestLink(
                    sim, host, FileCaptureStore(Files.createTempDirectory("captures").toFile()), phone = FakePhoneFrames(),
                    startService = { a, c -> starts += a to c },
                ) { Sink() },
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private class Sink : FrameSink {
        private var canvas: Canvas? = null
        @Volatile var frames = 0
        override fun begin(w: Int, h: Int, fps: Int, audio: Boolean, target: VideoTarget) {
            canvas = Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        }
        override fun frame(timeNs: Long, draw: (Canvas) -> Unit) { draw(canvas!!); frames++ }
        override fun end() = true
    }

    private val app by lazy { SimApp(compose, sim, host) }

    private fun mode(m: BlendMode) {
        compose.runOnUiThread { app.vm.setBlend { it.copy(mode = m) } }
        app.idle()
    }

    @Test fun blendOnWhileRecordingAddsTheCameraType() {
        app.startStreaming()
        mode(BlendMode.Mix)
        mode(BlendMode.Thermal)
        assertEquals("no recording, no service", emptyList<Pair<Boolean, Boolean>>(), starts.toList())
        compose.runOnUiThread { app.vm.toggleRecording(Orientation.DEFAULT) }
        app.waitUntil("service started") { app.rt.recording && starts.size == 1 }
        assertEquals(false to false, starts[0])
        mode(BlendMode.Mix)
        mode(BlendMode.PiP)
        mode(BlendMode.Thermal)
        mode(BlendMode.Mix)
        assertEquals(listOf(false to false, false to true), starts.toList())
        compose.runOnUiThread { app.vm.toggleRecording(Orientation.DEFAULT) }
        app.waitUntil("stopped") { !app.rt.recording }
        mode(BlendMode.Thermal)
        mode(BlendMode.Mix)
        assertEquals("none after the end", 2, starts.size)
    }
}
