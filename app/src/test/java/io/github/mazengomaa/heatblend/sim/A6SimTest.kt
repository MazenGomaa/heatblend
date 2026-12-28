package io.github.mazengomaa.heatblend.sim

import android.Manifest
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.FrameSink
import io.github.mazengomaa.heatblend.capture.ShareSet
import io.github.mazengomaa.heatblend.capture.VideoTarget
import io.github.mazengomaa.heatblend.capture.shareFiles
import io.github.mazengomaa.heatblend.capture.shareOptions
import io.github.mazengomaa.heatblend.capture.shareSheet
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.gallery.CaptureViewer
import io.github.mazengomaa.heatblend.gallery.ViewerOptions
import io.github.mazengomaa.heatblend.gallery.savedTools
import io.github.mazengomaa.heatblend.live.ExtrasTab
import io.github.mazengomaa.heatblend.live.LOG_HOT
import io.github.mazengomaa.heatblend.live.LOG_TOOL
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The A6 steps on the JVM: the real app on a [SimCamera] with a [FileCaptureStore] and a fake video encoder. Android 17 phone
 * portrait window, font 1.2. Each step writes build/a6-sim/<step>.md with screenshots beside it.
 * Run: ./gradlew.bat testDebugUnitTest --tests "*A6SimTest" -Psim
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class A6SimTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val name = TestName()
    private lateinit var dir: File

    /** A video encoder that only counts frames (the MP4 is checked on the emulator in A3). */
    private class Sink : FrameSink {
        private var canvas: Canvas? = null
        @Volatile var frames = 0
        override fun begin(w: Int, h: Int, fps: Int, audio: Boolean, target: VideoTarget) {
            canvas = Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        }
        override fun frame(timeNs: Long, draw: (Canvas) -> Unit) { draw(canvas!!); frames++ }
        override fun end() = true
    }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(name).around(object : ExternalResource() {
        override fun before() {
            assumeTrue("the simulated phone test runs only with -Psim", System.getProperty("sim") == "true")
            RuntimeEnvironment.setFontScale(1.2f)
            dir = File(ROOT, "files/${name.methodName}").apply { deleteRecursively(); mkdirs() }
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            CameraRuntime.installForTest(app, CameraRuntime.TestLink(sim, host, FileCaptureStore(dir)) { Sink() })
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    private fun report(step: String, title: String) = StepReport(step, title, ROOT)

    private fun shot(name: String) = app.shot(name, ROOT.path)

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    private fun tapDesc(description: String) {
        val n = compose.onNode(hasContentDescription(description))
        runCatching { n.performScrollTo() }
        n.performClick()
        compose.waitForIdle()
    }

    private fun shown(part: String) = compose.onAllNodes(hasText(part, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun events(ev: String): List<String> {
        app.rt.log.flush()
        val text = ByteArrayOutputStream().also { app.rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        return text.lines().filter { it.contains("\"ev\":\"$ev\"") }
    }

    /** A warm mug at [mugC] in the middle and a [patchC] patch at the top left, on a 22 C wall. */
    private fun scene(mugC: Double = 45.0, patchC: Double = 22.0) = SimCamera.Scene { x, y ->
        val dx = x - 128
        val dy = y - 96
        when {
            dx * dx + dy * dy <= 30 * 30 -> mugC to 0.95
            x in 30..70 && y in 20..60 -> patchC to 0.95
            else -> 22.0 to 0.95
        }
    }

    private fun start() {
        sim.scene = scene()
        app.startStreaming()
    }

    private fun photo(): String {
        ui { app.vm.captureMessage = null }
        tapDesc("Photo")
        app.frames(1)
        app.waitUntil("photo saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        return app.vm.captureMessage!!.removePrefix("Saved ")
    }

    @Test
    fun step01_logThirtySecondsAndSaveCsv() {
        val r = report("step01", "Temperature log: Hottest and S1 every 1 s for 30 s, a Freeze gap, Save CSV")
        start()
        ui { app.vm.addTool(Shape.Spot(128, 96)) }
        ui { app.vm.panel = Panel.Extras; app.vm.extrasTab = ExtrasTab.Log; app.vm.logPicks = setOf(LOG_HOT, LOG_TOOL + "1") }
        app.tap("Start")
        r.check("log running", app.vm.logRunning)
        app.seconds(20.0)
        ui { app.vm.frozen = true }
        app.seconds(3.0)
        ui { app.vm.frozen = false }
        app.seconds(10.0)
        shot("step01_running")
        app.tap("Stop")
        val lg = app.vm.tempLog!!
        r.check("about 30 samples (1 s, 3 s frozen)", lg.size in 28..32, "${lg.size} samples")
        app.tap("Save CSV")
        app.waitUntil("csv saved") { app.vm.logCsvMessage?.startsWith("Saved ") == true }
        val csv = dir.listFiles()!!.single { it.name.startsWith("HeatBlend_log_") && it.name.endsWith(".csv") }
        val lines = csv.readLines()
        r.check("header", lines.contains("time_iso,elapsed_s,Hottest,S1"), lines.take(5).joinToString(" | "))
        r.check("settings line", lines.any { it.startsWith("# ε 0.95, ") && it.contains("gain HIGH") })
        r.check("a gap line at the Freeze", lines.any { it.startsWith("# gap: Freeze at ") })
        val rows = lines.filterNot { it.startsWith("#") || it.startsWith("time_iso") }
        val s1 = rows.map { it.split(',')[3].toDouble() }
        r.check("S1 reads the mug (45 C ±1)", s1.all { abs(it - 45.0) < 1.0 }, "S1 ${s1.minOrNull()}…${s1.maxOrNull()}")
        r.check("templog events on / off", events("templog").size == 2, events("templog").joinToString(" | "))
        r.note("rows ${rows.size}; file ${csv.name}")
        shot("step01_stopped")
        r.finish()
    }

    @Test
    fun step02_differenceOnAWarmingPatch() {
        val r = report("step02", "Difference: reference, the patch warms by 2 C, the rise marker sits on it; a photo keeps the reference")
        start()
        ui { app.vm.addTool(Shape.Spot(50, 40)) }
        ui { app.vm.panel = Panel.Extras; app.vm.extrasTab = ExtrasTab.Difference }
        app.tap("Set reference")
        app.frames(2)
        r.check("reference set", app.vm.diffRef != null)
        val before = app.vm.panelReadings!!
        sim.scene = scene(patchC = 24.0)
        app.seconds(1.0)
        val rd = app.vm.panelReadings!!
        val d = rd.diff
        r.check("difference readings", d != null)
        val rise = num(d?.riseText?.removePrefix("▲"))
        r.check("rise ≈ +2.0 C", abs(rise - 2.0) < 0.3, d?.riseText ?: "none")
        r.check("rise marker on the patch", d != null && d.riseX in 30..70 && d.riseY in 20..60, "at ${d?.riseX},${d?.riseY}")
        r.check("S1 shows its change", rd.toolRows[0].refDelta?.let { abs(num(it) - 2.0) < 0.3 } == true, rd.toolRows[0].text)
        r.check("hottest still absolute (the mug)", abs(num(rd.hotText) - num(before.hotText)) < 0.5, "${before.hotText} / ${rd.hotText}")
        r.check("status says Diff", app.status().contains("Diff"), app.status())
        r.check("colour bar ±range", rd.loText.startsWith("−") && rd.hiText.startsWith("+"), "${rd.loText} … ${rd.hiText}")
        shot("step02_difference")
        ui { app.vm.panel = Panel.None } // the capture buttons sit under the readings
        val stem = photo()
        r.check("photo saves ${stem}_ref.tir", File(dir, "${stem}_ref.tir").length() == (16 + W * H * 2).toLong())
        r.check("sidecar difference: true", parseCaptureMeta(File(dir, "$stem.json").readText()).difference)
        ui { app.vm.panel = Panel.Extras }
        app.tap("Clear")
        app.frames(2)
        r.check("Clear ends difference mode", app.vm.diffRef == null && app.vm.panelReadings?.diff == null)
        r.finish()
    }

    @Test
    fun step03_shareIntents() {
        val r = report("step03", "Share: intents of both choices for a photo and a raw video")
        start()
        ui { app.vm.setRecordRaw(true) }
        val photoStem = photo()
        ui { app.vm.captureMessage = null }
        tapDesc("Video")
        app.waitUntil("recording") { app.rt.recording }
        repeat(25) { val t0 = System.nanoTime(); app.frames(1); val left = 40 - (System.nanoTime() - t0) / 1_000_000; if (left > 0) Thread.sleep(left) }
        tapDesc("Stop recording")
        app.waitUntil("video saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val videoStem = app.vm.captureMessage!!.removePrefix("Saved ")
        val store = app.rt.captureStore
        val items = store.list()
        val p = items.single { it.stem == photoStem }
        val v = items.single { it.stem == videoStem }
        for ((what, i) in listOf("photo" to p, "video" to v)) {
            val sets = shareOptions(listOf(i)).map { it.set }
            r.check("$what choices: pictures and videos, everything", sets == listOf(ShareSet.Pictures, ShareSet.Everything), "$sets")
        }
        fun send(i: io.github.mazengomaa.heatblend.capture.CaptureItem, s: ShareSet): Intent =
            shareSheet(store, shareFiles(listOf(i), s), "Send")!!.getParcelableExtra(Intent.EXTRA_INTENT)!!
        val pic = send(p, ShareSet.Pictures)
        r.check("picture: ACTION_SEND image/jpeg with a read grant", pic.action == Intent.ACTION_SEND && pic.type == "image/jpeg" &&
            pic.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val vid = send(v, ShareSet.Pictures)
        r.check("video: ACTION_SEND video/mp4", vid.action == Intent.ACTION_SEND && vid.type == "video/mp4")
        @Suppress("DEPRECATION")
        fun streams(i: Intent): List<Uri> = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM) ?: emptyList()
        val rawP = send(p, ShareSet.Everything)
        val namesP = streams(rawP).map { File(it.path!!).name }
        r.check("everything of the photo: jpg + tir + json", rawP.action == Intent.ACTION_SEND_MULTIPLE &&
            namesP.toSet() == setOf("$photoStem.jpg", "$photoStem.tir", "$photoStem.json"), namesP.toString())
        val namesV = streams(send(v, ShareSet.Everything)).map { File(it.path!!).name }
        r.check("everything of the video: mp4 + trv + json", namesV.toSet() == setOf("$videoStem.mp4", "$videoStem.trv", "$videoStem.json"), namesV.toString())
        r.finish()
    }

    @Test
    fun step04_csvExportOfAPhoto() {
        val r = report("step04", "CSV export of a photo: 192 x 256 shown temperatures, the mug's centre as on screen")
        start()
        ui { app.vm.setRecordRaw(true) }
        val stem = photo()
        val live = num(app.vm.panelReadings!!.centreText)
        val item = app.rt.captureStore.list().single { it.stem == stem }
        val v = CaptureViewer.open(app.rt.captureStore, item) { null }
        val f = v.csv(stem, ViewerOptions.of(v.meta), savedTools(v.meta))
        v.close()
        val rows = f.text.lines().filter { it.isNotEmpty() && !it.startsWith("#") }
        r.check("192 rows of 256", rows.size == H && rows.all { it.split(',').size == W }, "${rows.size} rows")
        val centre = rows[96].split(',')[128].toDouble()
        r.check("centre pixel ≈ the centre reading (±0.3)", abs(centre - live) < 0.3, "csv $centre, live $live")
        r.check("named $stem.csv", f.name == "$stem.csv")
        r.finish()
    }

    @Test
    fun step05_smoothingKeepsReadings() {
        val r = report("step05", "Smooth picture 4x: a 1024 x 768 picture, the same readings")
        start()
        ui { app.vm.addTool(Shape.Spot(128, 96)); app.vm.addTool(Shape.Box(30, 20, 70, 60)) }
        // Each change re-renders the held frame: wait until no render is pending, so both readings are of one frame.
        ui { app.vm.frozen = true }
        settle()
        val one = app.vm.panelReadings!!
        ui { app.vm.updateSettings { it.copy(smoothing = 4) } }
        app.waitUntil("4x picture") { app.vm.bitmap.width == W * 4 }
        settle()
        val four = app.vm.panelReadings!!
        r.check("both with the two tools", one.toolRows.size == 2 && four.toolRows.size == 2)
        r.check("picture is 1024 x 768", app.vm.bitmap.width == W * 4 && app.vm.bitmap.height == H * 4)
        val diff = one.copy(profile = null).toString().split(", ").zip(four.copy(profile = null).toString().split(", "))
            .filter { (a, b) -> a != b }
        r.check("readings identical", diff.isEmpty(), diff.take(6).joinToString("; ") { (a, b) -> "$a → $b" })
        shot("step05_smooth4x")
        ui { app.vm.frozen = false }
        app.seconds(2.0)
        val ui = events("ui").lastOrNull() ?: ""
        r.check("ui log has smoothing 4 and renderMs", ui.contains("\"smoothing\":4") && ui.contains("renderMs"), ui)
        r.check("ui log names the smooth code", ui.contains("\"smoothCode\":\"kotlin\""), ui) // no native library on the JVM
        r.finish()
    }

    /** Until the picture has not changed for 300 ms (real time): every pending re-render has landed. */
    private fun settle() {
        var still = 0
        var tick = app.vm.frameTick.value
        while (still < 6) {
            app.idle(10)
            Thread.sleep(50)
            val t = app.vm.frameTick.value
            if (t == tick) still++ else { still = 0; tick = t }
        }
    }

    companion object {
        val ROOT = File("build/a6-sim")
    }
}
