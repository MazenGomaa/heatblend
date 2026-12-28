package io.github.mazengomaa.heatblend.sim

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A frozen picture was measured with the emissivity and ambient of its own time, whatever the settings say now. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class FrozenParamsTest {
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

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    @Test
    fun aPhotoOfAFrozenPictureNamesTheParametersItWasMeasuredWith() {
        app.startStreaming()
        ui { app.vm.updateSettings { it.copy(emissivity = 0.95, ambientC = 25.0, materialName = "Tape") } }
        app.frames(5)
        ui { app.vm.frozen = true }
        ui { app.vm.updateSettings { it.copy(emissivity = 0.50, ambientC = 35.0, materialName = "Steel") } }
        app.frames(3)
        ui { app.vm.takePhoto(Orientation.DEFAULT) }
        app.waitUntil("photo saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val meta = parseCaptureMeta(File(dir, app.vm.captureMessage!!.removePrefix("Saved ") + ".json").readText())
        assertEquals(0.95, meta.emissivity, 0.0)
        assertEquals(25.0, meta.ambientC, 0.0)
        assertEquals("Tape", meta.material)
    }

    /** Find emissivity + Apply on a frozen picture must not compound (0.95 -> 0.65 -> 0.44). */
    @Test
    fun theEmissivityPanelSolvesAFrozenPictureWithItsOwnParameters() {
        app.startStreaming()
        app.frames(5)
        val then = app.vm.settings.value
        ui { app.vm.frozen = true }
        ui { app.vm.updateSettings { it.copy(emissivity = 0.65) } }
        app.frames(3)
        assertEquals(then.emissivity, app.vm.measuredWith(app.vm.settings.value).emissivity, 0.0)
        ui { app.vm.frozen = false }
        app.frames(3)
        assertEquals(0.65, app.vm.measuredWith(app.vm.settings.value).emissivity, 0.0)
    }

    /** C1: the "Steady" reading of the old range is gone as soon as a switch starts, and taken points with it. */
    @Test
    fun aRangeSwitchDropsTheSampleAndTheTakenPoints() {
        app.startStreaming()
        ui { app.vm.panel = Panel.Calibrate }
        app.seconds(3.0)
        assertEquals(true, app.vm.calSample?.steady)
        ui { app.vm.work.calibrate.trueC = 22.0; app.vm.work.calibrate.take(app.vm.calSample, false) }
        assertEquals(1, app.vm.work.calibrate.points.size)
        ui { app.vm.setRangeLock(RangeLock.High) }
        app.waitUntil("switched") { app.rt.connection.gain.value == Gain.LOW }
        app.idle()
        assertEquals(null, app.vm.calSample)
        assertEquals(0, app.vm.work.calibrate.points.size)
        app.frames(110) // the gain-change freeze, then LOW-gain pictures
        app.waitUntil("a new sample") { app.frames(1); app.vm.calSample != null }
        assertEquals(Gain.LOW, app.vm.calSample!!.gain)
    }
}
