package io.github.mazengomaa.heatblend.sim

import android.os.SystemClock
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.GainPolicy
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.SWITCHING_STATUS
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.usb.CameraConnection
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import io.github.mazengomaa.heatblend.usb.ShutterState
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The A4 camera-control steps on the JVM: the real app (MainActivity, view models, USB session, connection, Auto range
 * policy) on a [SimCamera] that switches gain (100 frozen frames, then LOW-gain frames without the 185 C ceiling),
 * refuses a manual shutter for its first 750 frames (30 s) and answers device info. Android 17 phone portrait window, font
 * 1.2. Frames carry the simulated clock (40 ms each), which the range policy runs on; the connection's shutter retry and
 * hold run on real time, so this test gives it a 100 ms retry and a 3 s hold (the app's: 3 s and 2 min, checked below).
 * Each step writes build/a4-sim/<step>.md with screenshots beside it.
 * Run: ./gradlew.bat testDebugUnitTest --tests "*A4SimTest" -Psim
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class A4SimTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            assumeTrue("the simulated phone test runs only with -Psim", System.getProperty("sim") == "true")
            RuntimeEnvironment.setFontScale(1.2f) // a larger font
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(),
                CameraRuntime.TestLink(
                    sim, host, FileCaptureStore(Files.createTempDirectory("captures").toFile()),
                    shutterRetryMs = 100, shutterGiveUpMs = 600_000, holdMs = HOLD_TEST_MS,
                ),
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    private fun report(step: String, title: String) = StepReport(step, title, ROOT)

    private fun shot(name: String) = app.shot(name, ROOT.path)

    /** A round object of [tC] in the middle (radius [r] px, far more than the policy's 35 hot pixels), on a room wall. */
    private fun mug(tC: Double, r: Int = 40) = SimCamera.Scene { x, y ->
        val dx = x - 128
        val dy = y - 96
        if (dx * dx + dy * dy <= r * r) tC to 0.95 else sim.roomC to 0.95
    }

    /**
     * The room: a wall from 21 to 23 C left to right. Not one flat temperature: the sim's LOW-gain frames are rounded
     * to 32 raw (0.5 C) and its noise (0.05 C) never crosses a step on a flat wall, so every frame would be identical
     * and read as the camera's shutter (FFC) forever. A real wall has gradients; a flat one is a phone question.
     */
    private val room = SimCamera.Scene { x, _ -> (21.0 + 2.0 * x / 255) to 0.95 }

    private fun hot(): String = app.vm.panelReadings?.hotText ?: "?"

    private fun shown(part: String) = compose.onAllNodes(hasText(part, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun framesTotal() = app.rt.session.stats.snapshot().framesTotal

    /** The log lines of event [ev]. */
    private fun events(ev: String): List<String> {
        app.rt.log.flush()
        val text = ByteArrayOutputStream().also { app.rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        return text.lines().filter { it.contains("\"ev\":\"$ev\"") }
    }

    private fun setLock(l: RangeLock) {
        compose.runOnUiThread { app.vm.setRangeLock(l) }
        compose.waitForIdle()
    }

    /**
     * Frames during a gain switch's freeze: 40 ms of simulated time apart, each waiting only until the session took it.
     * [SimApp.frames] also waits up to 150 ms (real) for a redraw, which a frozen picture never makes: 100 frozen frames
     * would take about 17 s and run into the switch's 8 s limit (real time), where the phone takes 4 s.
     */
    private fun freezeFrames(max: Int = 200): Int {
        var n = 0
        while (n < max && app.rt.connection.switching.value) {
            app.idle(40)
            val seq = app.rt.session.frameSeq.value
            sim.emit()
            app.waitUntil("frame taken") { app.rt.session.frameSeq.value > seq }
            n++
        }
        compose.waitForIdle()
        return n
    }

    /** Frames one at a time until [cond] or [max] frames; returns how many were fed. */
    private fun framesUntil(max: Int, cond: () -> Boolean): Int {
        var n = 0
        while (n < max && !cond()) { app.frames(1); n++ }
        return n
    }

    @Test
    fun step01_lockHighShowsTheHotObject() {
        val r = report("step01", "Lock High on a 250 C object: LOW gain sent, \"Switching range…\" while frozen, \">185\" gone")
        setLock(RangeLock.Normal)
        app.startStreaming()
        sim.scene = mug(250.0)
        app.frames(30)
        r.check("Normal range: the 250 C object reads over range", hot().startsWith(">185"), hot())
        compose.runOnUiThread { app.vm.panel = Panel.Range }
        app.frames(2)
        shot("step01_normal_over_range")
        val before = sim.tpdWrites.count { it == "5=0" }
        setLock(RangeLock.High)
        app.waitUntil("gain write") { sim.gain == 0 }
        r.check("LOW gain (TPD id5 = 0) sent once", sim.tpdWrites.count { it == "5=0" } == before + 1, sim.tpdWrites.toList().toString())
        app.frames(5) // inside the camera's 100 frozen frames
        val during = app.status()
        r.check("status line says \"$SWITCHING_STATUS\" during the freeze", during.contains(SWITCHING_STATUS), during)
        shot("step01_switching")
        val n = freezeFrames()
        r.check("the switch ends once the picture is back (not by the 8 s limit)", !app.rt.connection.switching.value, "after ${5 + n} frames")
        app.frames(30)
        val h = hot()
        r.check("High range: the object reads about 250 C, no \">185\"", !h.startsWith(">") && abs(num(h) - 250.0) <= 3.0, h)
        r.check("status shows the High range", app.status().contains("High"), app.status())
        shot("step01_high_250")
        val sw = events("gain_switch")
        r.check(
            "one gain_switch logged, reason user, not timed out",
            sw.size == 1 && sw[0].contains("\"reason\":\"user\"") && sw[0].contains("\"timedOut\":false"), sw.toString(),
        )
        r.finish()
    }

    @Test
    fun step02_autoSwitchesUpAndBack() {
        val r = report("step02", "Auto: a hot object switches to High, 5 s of cool scene switches back")
        app.startStreaming()
        r.check("Auto at start, Normal range (HIGH gain)", app.vm.settings.value.rangeLock == RangeLock.Auto && sim.gain == 1)
        sim.scene = mug(250.0)
        val hotAt = SystemClock.elapsedRealtime() // the app's clock (simulated)
        framesUntil(100) { sim.gain == 0 }
        val downAt = SystemClock.elapsedRealtime()
        r.check(
            "a hot object switches to High after about ${GainPolicy.HOT_HOLD_MS} ms", sim.gain == 0 && downAt - hotAt in 400..1200,
            "after ${downAt - hotAt} ms",
        )
        app.frames(5)
        r.check("\"$SWITCHING_STATUS\" during the freeze", app.status().contains(SWITCHING_STATUS), app.status())
        freezeFrames()
        app.frames(10)
        r.check("High range: the object reads about 250 C", abs(num(hot()) - 250.0) <= 3.0, hot())
        shot("step02_auto_high")
        sim.scene = room
        val coolAt = SystemClock.elapsedRealtime()
        framesUntil(600) { sim.gain == 1 }
        val upAt = SystemClock.elapsedRealtime()
        r.check(
            "back to Normal after ${GainPolicy.COOL_HOLD_MS / 1000} s of cool scene, not sooner than ${GainPolicy.MIN_SPACING_MS / 1000} s after the down switch",
            sim.gain == 1 && upAt - coolAt in GainPolicy.COOL_HOLD_MS..GainPolicy.COOL_HOLD_MS + 1_000 && upAt - downAt >= GainPolicy.MIN_SPACING_MS - 100,
            "cool for ${upAt - coolAt} ms, ${upAt - downAt} ms after the down switch (both seen at the camera, one frame after the app asked)",
        )
        freezeFrames()
        app.frames(10)
        r.check("Normal range again", app.status().contains("Normal"), app.status())
        shot("step02_auto_back_normal")
        val sw = events("gain_switch")
        r.check(
            "two gain_switch lines, reason auto, none timed out",
            sw.size == 2 && sw.all { it.contains("\"reason\":\"auto\"") && it.contains("\"timedOut\":false") }, sw.toString(),
        )
        r.finish()
    }

    @Test
    fun step03_shutterNowWaitsOutTheStartupSchedule() {
        val r = report("step03", "Shutter now: refused (0x0E) during the first 30 s, retried, accepted at 30 s")
        r.check("the app retries every 3 s for up to 60 s", CameraConnection.SHUTTER_RETRY_MS == 3_000L && CameraConnection.SHUTTER_GIVE_UP_MS == 60_000L)
        app.startStreaming()
        val asked = framesTotal()
        compose.runOnUiThread { app.vm.shutterNow() }
        app.waitUntil("refused once") { app.vm.shutterState.value is ShutterState.Waiting }
        r.check("the camera says \"not now\": Waiting", true, "asked at frame $asked (${asked * 40 / 1000.0} s)")
        compose.runOnUiThread { app.vm.panel = Panel.Range }
        app.frames(2)
        shot("step03_waiting")
        framesUntil(sim.shutterRefusedFrames + 100) { app.vm.shutterState.value == ShutterState.Done }
        val at = framesTotal()
        r.check(
            "accepted once the camera's 30 s schedule is over", app.vm.shutterState.value == ShutterState.Done && at >= 750,
            "done at frame $at (${at * 40 / 1000.0} s)",
        )
        val ev = events("shutter")
        r.check("one shutter line, ok, several attempts", ev.size == 1 && ev[0].contains("\"ok\":true") && !ev[0].contains("\"attempts\":1,"), ev.toString())
        app.frames(5)
        shot("step03_done")
        r.finish()
    }

    @Test
    fun step04_holdThenAutoReEnable() {
        val r = report("step04", "Hold auto shutter: off for the hold time, status countdown, then on again")
        r.check("the app's hold is 2 min", CameraConnection.HOLD_MS == 120_000L, "this test: ${HOLD_TEST_MS} ms")
        app.startStreaming()
        compose.runOnUiThread { app.vm.setShutterHold(true) }
        app.waitUntil("auto shutter off") { sim.autoShutter == 0 }
        app.frames(2)
        r.check("status line shows the hold", app.status().contains("Shutter held 0:0"), app.status())
        shot("step04_held")
        val start = System.currentTimeMillis()
        while (sim.autoShutter == 0 && System.currentTimeMillis() - start < HOLD_TEST_MS + 5_000) app.frames(1)
        val tookMs = System.currentTimeMillis() - start
        r.check("auto shutter on again when the hold ends", sim.autoShutter == 1, "after about $tookMs ms (hold $HOLD_TEST_MS ms)")
        app.frames(2)
        r.check("hold gone from the status line", !app.status().contains("Shutter held"), app.status())
        val ev = events("shutter_hold")
        r.check(
            "shutter_hold on (user), then off (timeout)",
            ev.size == 2 && ev[0].contains("\"on\":true") && ev[1].contains("\"on\":false") && ev[1].contains("\"reason\":\"timeout\""),
            ev.toString(),
        )
        r.finish()
    }

    @Test
    fun step05_deviceInfoShowsTheCamerasValues() {
        val r = report("step05", "Settings > App and camera > Device info shows the camera's values (row 0 reads)")
        app.startStreaming()
        compose.runOnUiThread { app.vm.screen = Screen.Settings }
        compose.waitForIdle()
        app.tap("App and camera")
        app.tap("Device info")
        app.waitUntil("device info read") { app.vm.deviceInfo != null }
        compose.waitForIdle()
        for (v in listOf("EXAMPLE", "Example_V1.00", "01/02/23", "123456789012", "SENSOR1 + cb 00 04 01 c0 00 00 01",
            "ExampleProject_000000001", "01 00 21 00 03 02 02 00", "1 = HIGH gain", "On (1)", "90 s")) {
            r.check("shows $v", shown(v))
        }
        r.check("cur_vtemp read", app.vm.deviceInfo?.vtemp != null, "${app.vm.deviceInfo?.vtemp}")
        shot("step05_device_info")
        r.check("device_info logged once", events("device_info").size == 1)
        app.tap("Refresh")
        app.waitUntil("refresh done") { !app.vm.deviceInfoReading }
        r.check("Refresh does not log again", events("device_info").size == 1)
        r.finish()
    }

    companion object {
        val ROOT = File("build/a4-sim")
        const val HOLD_TEST_MS = 3_000L
    }
}
