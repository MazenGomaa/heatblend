package io.github.mazengomaa.heatblend.live

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** M3: a reference taken from a frozen frame of the old gain (the camera switched while frozen) clears on unfreeze. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class DiffUnfreezeTest {
    private val sim = SimCamera()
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

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    @Test
    fun unfreezeClearsReferenceOfOldGain() {
        app.startStreaming()
        app.frames(6)
        assertEquals(Gain.HIGH, app.rt.connection.gain.value)
        ui { app.vm.frozen = true }
        ui { app.vm.setRangeLock(RangeLock.High) } // LOW gain, while the frozen picture stays HIGH
        app.waitUntil("switched to LOW") { app.rt.connection.gain.value == Gain.LOW }
        app.frames(4)
        ui { app.vm.setReference() }
        app.waitUntil("reference set") { app.vm.diffRef != null }
        assertEquals("taken from the frozen frame", Gain.HIGH, app.vm.diffRef!!.gain)
        ui { app.vm.frozen = false }
        assertNull("old-gain reference cleared", app.vm.diffRef)
        assertEquals(DIFF_CLEARED_GAIN, app.vm.captureMessage)
    }
}
