package io.github.mazengomaa.heatblend.live

import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.TempLog
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The temperature log lives in memory only: no stray tap or Back may drop one that is not saved. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class LogKeepTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val files = FileCaptureStore(Files.createTempDirectory("captures").toFile())
            CameraRuntime.installForTest(ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(sim, host, files))
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    private fun logged(): TempLog {
        app.startStreaming()
        ui { app.vm.panel = Panel.Extras; app.vm.extrasTab = ExtrasTab.Log; app.vm.logPicks = setOf(LOG_HOT) }
        app.tap("Start")
        app.seconds(2.0)
        val lg = app.vm.tempLog!!
        assertTrue(lg.taken > 0)
        return lg
    }

    @Test
    fun aSecondTapOnStopKeepsTheLog() {
        val lg = logged()
        val at = app.button("Stop").fetchSemanticsNode().boundsInRoot.center
        repeat(2) {
            compose.onRoot().performTouchInput { click(at) }
            compose.waitForIdle()
        }
        assertFalse(app.vm.logRunning)
        assertSame(lg, app.vm.tempLog)
        app.tap("Keep") // the second tap asked
        assertSame(lg, app.vm.tempLog)
    }

    @Test
    fun newAndClearAskBeforeDroppingAnUnsavedLog() {
        val lg = logged()
        app.tap("Stop")
        assertTrue(compose.onAllNodesWithText("Start").fetchSemanticsNodes().isEmpty())
        app.tap("New")
        assertSame(lg, app.vm.tempLog)
        app.tap("Keep")
        app.tap("Clear")
        assertSame(lg, app.vm.tempLog)
        app.tap("Drop")
        assertNull(app.vm.tempLog)
    }

    @Test
    fun aSavedLogIsDroppedWithoutAsking() {
        logged()
        app.tap("Stop")
        app.tap("Save CSV")
        app.waitUntil("csv") { app.vm.logCsvMessage?.startsWith("Saved ") == true }
        app.tap("Clear")
        assertNull(app.vm.tempLog)
    }

    @Test
    fun backWithAnUnsavedLogDoesNotCloseTheApp() {
        val lg = logged()
        app.tap("Stop")
        ui { app.vm.panel = Panel.None }
        ui { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertFalse(compose.activity.isFinishing)
        assertSame(lg, app.vm.tempLog)
    }
}
