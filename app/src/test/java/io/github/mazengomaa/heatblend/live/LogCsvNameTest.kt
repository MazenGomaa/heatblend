package io.github.mazengomaa.heatblend.live

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.RenamingCaptureStore
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.ByteArrayOutputStream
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

/** M5 on the Log tab: when the store renames the CSV (name taken), the "Saved" message names the file as saved. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class LogCsvNameTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val files = FileCaptureStore(Files.createTempDirectory("captures").toFile())
            CameraRuntime.installForTest(ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(sim, host, RenamingCaptureStore(files)))
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    private fun events(ev: String): List<String> {
        app.rt.log.flush()
        val text = ByteArrayOutputStream().also { app.rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        return text.lines().filter { it.contains("\"ev\":\"$ev\"") }
    }

    @Test
    fun csvMessageNamesRenamedFile() {
        app.startStreaming()
        ui { app.vm.panel = Panel.Extras; app.vm.extrasTab = ExtrasTab.Log; app.vm.logPicks = setOf(LOG_HOT) }
        app.tap("Start")
        app.seconds(2.0)
        app.tap("Stop")
        app.tap("Save CSV")
        app.waitUntil("first csv") { app.vm.logCsvMessage?.startsWith("Saved ") == true }
        val first = app.vm.logCsvMessage!!
        app.tap("Save CSV") // same log, same name: the store renames it
        app.waitUntil("second csv") { events("templog_csv").size == 2 && app.vm.logCsvMessage != first }
        assertEquals(first.removeSuffix(".csv") + " (1).csv", app.vm.logCsvMessage)
    }
}
