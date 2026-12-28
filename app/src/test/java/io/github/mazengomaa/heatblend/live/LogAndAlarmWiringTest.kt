package io.github.mazengomaa.heatblend.live

import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.LogSource
import io.github.mazengomaa.heatblend.core.TempLog
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.log.AppLog
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app around the log and the alarm: a lost log is offered again, alarms on every screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class LogAndAlarmWiringTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val folder get() = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "templog")
    private val noLog = object : AppLog { override fun event(name: String, fields: Map<String, Any?>) = Unit }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            // What a killed run left: three samples.
            val lg = TempLog(listOf(LogSource(LOG_HOT, "Hottest")), 1000, startWallMs = 1_794_312_000_000L, startMs = 0)
            TempLogFile(folder, noLog).also { f ->
                f.start(lg)
                for (k in 0..2) lg.offer(k * 1000L, doubleArrayOf(30.0 + k))
                f.dieForTest()
            }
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

    private fun openLog() = ui { app.vm.panel = Panel.Extras; app.vm.extrasTab = ExtrasTab.Log; app.vm.logPicks = setOf(LOG_HOT) }

    @Test
    fun aLostLogIsOfferedAsUnsaved() {
        app.waitUntil("restored") { app.vm.tempLog != null }
        openLog()
        assertEquals(3, app.vm.tempLog!!.taken)
        assertTrue(app.vm.logUnsaved)
        assertFalse(app.vm.logRunning)
        app.tap("Clear")
        app.tap("Drop")
        assertNull(app.vm.tempLog)
        assertNull(app.rt.tempLogFile.load().get())
        assertEquals(emptyList<String>(), folder.list()!!.toList())
    }

    @Test
    fun aRunningLogIsOnDiskAndNotesAnEmissivityChange() {
        app.startStreaming()
        app.waitUntil("restored") { app.vm.tempLog != null }
        openLog()
        app.tap("New")
        app.tap("Drop")
        app.seconds(2.0)
        ui { app.vm.updateSettings { it.copy(emissivity = 0.5) } }
        app.seconds(2.0)
        app.tap("Stop")
        val lg = app.vm.tempLog!!
        val csv = lg.csv(TempUnit.C, listOf(lg.meta))
        assertTrue(csv, csv.lines().any { it.startsWith("# ε 0.50, Cal off, Normal range (gain HIGH) at ") })
        val back = app.rt.tempLogFile.load().get()!!
        assertEquals(csv, back.csv(TempUnit.C, listOf(back.meta)))
    }

    @Test
    fun anAlarmBuzzesUnderSettings() {
        app.startStreaming()
        ui { app.vm.updateSettings { it.copy(alarmHighC = 60.0) } }
        ui { app.vm.screen = Screen.Settings }
        app.frames(5)
        val before = app.vm.alarmOnsets.value
        val vibrator: Vibrator = compose.activity.getSystemService(VibratorManager::class.java).defaultVibrator
        assertFalse(shadowOf(vibrator).isVibrating)
        sim.scene = SimCamera.Scene { x, y -> (if (x in 100..120 && y in 80..100) 80.0 else 22.0) to 0.95 }
        app.frames(5)
        assertEquals(before + 1, app.vm.alarmOnsets.value)
        assertTrue(shadowOf(vibrator).isVibrating)
    }
}
