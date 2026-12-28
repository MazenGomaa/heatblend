package io.github.mazengomaa.heatblend.sim

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.statusText
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import io.github.mazengomaa.heatblend.usb.ShutterState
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
 * The live screen's shutter controls on the real app with a [SimCamera] that takes a manual shutter at once: "Shutter
 * now" reaches the camera, and the auto-shutter hold turns the camera's auto shutter off, shows "Shutter held m:ss" on
 * the status line, and turns it back on when switched off. (Refusals and the 2 min end: CameraConnectionTest, A4SimTest.)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class ShutterSimTest {
    private val sim = SimCamera(shutterRefusedFrames = 0)
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(),
                CameraRuntime.TestLink(sim, host, FileCaptureStore(Files.createTempDirectory("captures").toFile())),
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    @Test
    fun shutterNowReachesTheCamera() {
        app.startStreaming()
        compose.runOnUiThread { app.vm.shutterNow() }
        app.waitUntil("shutter done") { app.vm.shutterState.value == ShutterState.Done }
    }

    @Test
    fun holdShowsOnTheStatusLineAndEndsWhenTurnedOff() {
        app.startStreaming()
        compose.runOnUiThread { app.vm.setShutterHold(true) }
        app.waitUntil("auto shutter held") { sim.autoShutter == 0 }
        app.frames(2)
        app.waitUntil("status shows the hold") { app.vm.status.shutterHeldS != null }
        assertTrue(app.vm.status.shutterHeldS!! in 115..120)
        assertTrue(statusText(app.vm.status).contains(" - Shutter held 1:5") || statusText(app.vm.status).contains(" - Shutter held 2:00"))
        compose.runOnUiThread { app.vm.setShutterHold(false) }
        app.waitUntil("auto shutter on again") { sim.autoShutter == 1 }
        app.frames(2)
        app.waitUntil("status without the hold") { app.vm.status.shutterHeldS == null }
        assertFalse(statusText(app.vm.status).contains("Shutter held"))
        assertEquals(null, app.rt.connection.holdLeftMs())
    }
}
