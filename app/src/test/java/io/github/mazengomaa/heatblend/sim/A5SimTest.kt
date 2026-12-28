package io.github.mazengomaa.heatblend.sim

import android.content.Context
import android.os.SystemClock
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendGeometry
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.EdgeAlign
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.live.LiveSettingsStore
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.PrefsStore
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.live.SyncMeasure
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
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
 * The A5 Blend steps on the JVM: the real app (MainActivity, view model, render loop, capture) on a [SimCamera] and a
 * [FakePhoneFrames] phone camera that sees the same scene through a known alignment (scale 0.75, offset (0.05, −0.03))
 * and [FakePhoneFrames.latencyNs] earlier than the thermal camera. Android 17 phone portrait window, font 1.2. Each step writes
 * build/a5-sim/<step>.md with screenshots beside it.
 * Run: ./gradlew.bat testDebugUnitTest --tests "*A5SimTest" -Psim
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class A5SimTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val phone = FakePhoneFrames(scale = 0.75, dx = 0.05, dy = -0.03, noise = 3.0)
    private val dir: File = Files.createTempDirectory("captures").toFile()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            assumeTrue("the simulated phone test runs only with -Psim", System.getProperty("sim") == "true")
            RuntimeEnvironment.setFontScale(1.2f)
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(sim, host, FileCaptureStore(dir), phone = phone),
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    private fun report(step: String, title: String) = StepReport(step, title, ROOT)

    private fun shot(name: String) = app.shot(name, ROOT.path)

    private fun shown(part: String) = compose.onAllNodes(hasText(part, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun events(ev: String): List<String> {
        app.rt.log.flush()
        val text = ByteArrayOutputStream().also { app.rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        return text.lines().filter { it.contains("\"ev\":\"$ev\"") }
    }

    /** A room with outlines to align on: a warm mug, a radiator, a cold window and a lamp. */
    private val room = SimCamera.Scene { x, y ->
        val dx = x - 150; val dy = y - 90
        when {
            dx * dx + dy * dy <= 28 * 28 -> 48.0 to 0.95
            x in 20..90 && y in 120..175 -> 36.0 to 0.95
            x in 180..240 && y in 15..60 -> 12.0 to 0.95
            x in 40..70 && y in 20..50 -> 41.0 to 0.95
            else -> 21.0 to 0.95
        }
    }

    /** [n] frames; each thermal frame comes with the phone picture of the same scene, taken the latency earlier. */
    private fun framesWithPhone(n: Int, scene: (Int) -> SimCamera.Scene = { room }) = repeat(n) { i ->
        sim.scene = scene(i)
        if (phone.running) phone.shoot(sim.scene, SystemClock.elapsedRealtimeNanos() + 40_000_000L) // arrives after SimApp's 40 ms
        app.frames(1)
    }

    private fun setBlend(f: (io.github.mazengomaa.heatblend.blend.BlendSettings) -> io.github.mazengomaa.heatblend.blend.BlendSettings) {
        compose.runOnUiThread { app.vm.setBlend(f) }
        app.idle()
        compose.waitForIdle()
    }

    private fun start() {
        sim.scene = room
        app.startStreaming()
        setBlend { it.copy(mode = BlendMode.Mix) }
        framesWithPhone(5)
    }

    @Test
    fun step01_modesRender() {
        val r = report("step01", "Blend modes: Mix, Photo and PiP draw the phone picture; readings stay the thermal ones")
        start()
        r.check("the phone camera runs in Mix", phone.running)
        compose.runOnUiThread { app.vm.panel = Panel.Blend }
        framesWithPhone(2)
        val readings = app.vm.panelReadings
        r.check("a phone picture is paired with the thermal one", app.vm.photo != null)
        shot("step01_mix")
        for (m in listOf(BlendMode.Photo, BlendMode.PiP)) {
            setBlend { it.copy(mode = m) }
            framesWithPhone(2)
            r.check("$m: phone picture on screen", app.vm.photo != null)
            shot("step01_${m.name.lowercase()}")
        }
        r.check("readings come from the thermal frame in every mode", app.vm.panelReadings?.hotText == readings?.hotText, "${readings?.hotText} / ${app.vm.panelReadings?.hotText}")
        setBlend { it.copy(mode = BlendMode.Thermal) }
        r.check("Thermal: the phone camera stops", !phone.running)
        r.finish()
    }

    @Test
    fun step02_manualAlignSavesAndReloads() {
        val r = report("step02", "Align by hand (what the drag does), Save, reload")
        start()
        val shownA = BlendAlignment(scale = 0.74, dx = 0.04, dy = -0.02)
        compose.runOnUiThread { app.vm.screen = Screen.Align; app.vm.moveAlign(shownA); app.vm.saveAlign() }
        app.idle()
        val stored = app.vm.settings.value.blend.alignment
        r.check("saved as shown", stored == shownA, stored.toString())
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences(CameraRuntime.PREFS, Context.MODE_PRIVATE)
        val reloaded = LiveSettingsStore(PrefsStore(prefs)).load().blend.alignment
        r.check("the saved alignment reloads from storage", reloaded == stored, reloaded.toString())
        r.check("align_saved logged", events("align_saved").singleOrNull()?.contains("\"source\":\"manual\"") == true, events("align_saved").toString())
        r.finish()
    }

    @Test
    fun step03_autoAlignFindsTheFakesShift() {
        val r = report("step03", "Auto-align finds the phone camera's offset (fake: scale 0.75, offset 0.05, −0.03)")
        start()
        compose.runOnUiThread { app.vm.screen = Screen.Align }
        framesWithPhone(3)
        shot("step03_align_before")
        val b = app.vm.settings.value.blend
        val startA = BlendGeometry.forDisplay(app.vm.alignmentOf(b, app.vm.phoneInfo.value), 0)
        val res = runBlocking { app.vm.autoAlign(Orientation.DEFAULT, 0, startA) }
        val a = (res as? EdgeAlign.Result.Ok)?.alignment
        r.check("auto-align answers", a != null, res.toString())
        if (a != null) {
            val pxX = abs(a.dx - phone.dx) * 192 / phone.scale; val pxY = abs(a.dy - phone.dy) * 256 / phone.scale
            r.check("scale within 2 %", abs(a.scale / phone.scale - 1) <= 0.02, "found ${a.scale}")
            r.check("offset within 2 thermal px", pxX <= 2 && pxY <= 2, "off by ${"%.1f".format(pxX)}, ${"%.1f".format(pxY)} px")
            compose.runOnUiThread { app.vm.moveAlign(a); app.vm.saveAlign() }
            framesWithPhone(2)
            shot("step03_align_after")
        }
        r.check("auto_align logged ok", events("auto_align").lastOrNull()?.contains("\"ok\":true") == true, events("auto_align").toString())
        r.finish()
    }

    @Test
    fun step04_measureSyncFindsTheLatency() {
        val r = report("step04", "Measure sync: a hand waved in front of both cameras; the fake phone is 120 ms ahead")
        phone.latencyNs = 120_000_000L
        start()
        // A warm hand that comes and goes at irregular moments: every arrival and departure is motion in both pictures.
        val rnd = Random(3)
        val on = BooleanArray(160)
        var i = 0
        while (i < on.size) { val len = 3 + rnd.nextInt(6); val gap = 4 + rnd.nextInt(8); for (k in i until minOf(on.size, i + len)) on[k] = true; i += len + gap }
        val hand = SimCamera.Scene { x, y -> if (x in 90..170 && y in 60..140) 34.0 to 0.98 else room.at(x, y) }
        compose.runOnUiThread { app.vm.measureSync() }
        framesWithPhone(140) { k -> if (on[k]) hand else room }
        app.waitUntil("measured") { app.vm.syncMeasure !is SyncMeasure.Recording }
        val m = app.vm.syncMeasure
        r.check("measured about 120 ms", m is SyncMeasure.Measured && abs(m.lagMs - 120) <= 10, m.toString())
        compose.runOnUiThread { app.vm.finishSync(apply = true) }
        app.idle()
        r.check("Apply sets the sync offset", abs(app.vm.settings.value.blend.syncMs - 120) <= 10, "${app.vm.settings.value.blend.syncMs} ms")
        r.check("sync_measured logged with applied", events("sync_measured").lastOrNull()?.contains("\"applied\":true") == true)
        r.finish()
    }

    @Test
    fun step05_rawSwitchHiddenInMixAndPhoto() {
        val r = report("step05", "The Raw switch is hidden in Mix and Photo (their videos have no raw frames)")
        start()
        for ((m, raw) in listOf(BlendMode.Mix to false, BlendMode.Photo to false, BlendMode.PiP to true, BlendMode.Thermal to true)) {
            setBlend { it.copy(mode = m) }
            framesWithPhone(1)
            r.check("$m: Raw switch ${if (raw) "shown" else "hidden"}", compose.onAllNodes(hasContentDescription("Raw data")).fetchSemanticsNodes().isNotEmpty() == raw)
        }
        r.finish()
    }

    @Test
    fun step06_photoInMixSavesThePhonePicture() {
        val r = report("step06", "Photo in Mix: the blend as on screen, the phone picture beside it, blend in the sidecar")
        start()
        compose.runOnUiThread { app.vm.takePhoto(Orientation.DEFAULT) }
        framesWithPhone(2)
        app.waitUntil("photo saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val stem = app.vm.captureMessage!!.removePrefix("Saved ")
        val phoneJpg = File(dir, "${stem}_phone.jpg")
        r.check("${stem}_phone.jpg saved", phoneJpg.length() > 0, "${phoneJpg.length()} bytes")
        val meta = parseCaptureMeta(File(dir, "$stem.json").readText())
        val blend = meta.blend
        r.check("sidecar blend: mode Mix, phone photo named, alignment and sync",
            blend != null && blend.mode == "Mix" && blend.phonePhoto == "${stem}_phone.jpg" && blend.alignment != null && blend.syncMs == 90L,
            blend.toString())
        r.check("rendered JPEG saved", File(dir, "$stem.jpg").length() > 0)
        r.note("raw .tir kept as in Thermal: ${File(dir, "$stem.tir").length() == (16 + W * H * 2).toLong()}")
        r.finish()
    }

    companion object {
        val ROOT = File("build/a5-sim")
    }
}
