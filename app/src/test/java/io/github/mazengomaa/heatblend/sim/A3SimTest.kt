package io.github.mazengomaa.heatblend.sim

import android.Manifest
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.CaptureComposer
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.FrameSink
import io.github.mazengomaa.heatblend.capture.VideoTarget
import io.github.mazengomaa.heatblend.core.CAL_OK_TEXT
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.RandomAccessSeekable
import io.github.mazengomaa.heatblend.core.RawVideoReader
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.core.readRawPhoto
import io.github.mazengomaa.heatblend.gallery.CalChoice
import io.github.mazengomaa.heatblend.gallery.GalleryViewModel
import io.github.mazengomaa.heatblend.gallery.ViewerModel
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Collections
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
 * The A3 capture steps on the JVM: the real app (MainActivity, its screens and view models, the USB session, the
 * photo taker, the recorder and the gallery) on a [SimCamera], a [FileCaptureStore] and a fake video encoder (it draws
 * every frame the way the encoder would and keeps the frame times; the MP4 itself is checked on the emulator,
 * A3EmuTest). Tapped through the UI on the Android 17 phone window at font 1.2. Each step writes what it saw to
 * build/a3-sim/<step>.md, with screenshots beside it and its files under build/a3-sim/files/<test>/.
 * Run: ./gradlew.bat testDebugUnitTest --tests "*A3SimTest" -Psim
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class A3SimTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val name = TestName()
    private lateinit var dir: File

    /** What the fake encoder got: its size, every frame time, and the first frame as drawn. */
    private class Sink : FrameSink {
        @Volatile var size: Pair<Int, Int>? = null
        @Volatile var audio = false
        val times: MutableList<Long> = Collections.synchronizedList(ArrayList())
        private var canvas: Canvas? = null
        private var picture: Bitmap? = null
        @Volatile var firstFrame: Bitmap? = null

        override fun begin(w: Int, h: Int, fps: Int, audio: Boolean, target: VideoTarget) {
            size = w to h
            this.audio = audio
            picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { canvas = Canvas(it) }
        }

        override fun frame(timeNs: Long, draw: (Canvas) -> Unit) {
            draw(canvas!!)
            if (times.isEmpty()) firstFrame = picture!!.copy(Bitmap.Config.ARGB_8888, false)
            times += timeNs
        }

        override fun end() = true
    }

    private val sinks: MutableList<Sink> = Collections.synchronizedList(ArrayList())

    @get:Rule val rules: RuleChain = RuleChain.outerRule(name).around(object : ExternalResource() {
        override fun before() {
            assumeTrue("the simulated phone test runs only with -Psim", System.getProperty("sim") == "true")
            RuntimeEnvironment.setFontScale(1.2f) // a larger font
            dir = File(ROOT, "files/${name.methodName}").apply { deleteRecursively(); mkdirs() }
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS) // no system dialog on the JVM
            CameraRuntime.installForTest(app, CameraRuntime.TestLink(sim, host, FileCaptureStore(dir)) { Sink().also { sinks += it } })
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }
    private val gallery: GalleryViewModel get() = ViewModelProvider(compose.activity)[GalleryViewModel::class.java]
    private val viewer: ViewerModel get() = gallery.viewer!!

    private fun report(step: String, title: String) = StepReport(step, title, ROOT)

    private fun shot(name: String) = app.shot(name, ROOT.path)

    /** A round object of [tC] in the middle, on a wall at the room temperature. */
    private fun mug(tC: Double, r: Int = 55) = SimCamera.Scene { x, y ->
        val dx = x - 128
        val dy = y - 96
        if (dx * dx + dy * dy <= r * r) tC to 0.95 else sim.roomC to 0.95
    }

    /** Taps the control described as [description] (the round buttons, switches and chips have no text). */
    private fun tapDesc(description: String) {
        val n = compose.onNode(hasContentDescription(description))
        runCatching { n.performScrollTo() }
        n.performClick()
        compose.waitForIdle()
    }

    private fun present(description: String) = compose.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty()

    private fun shown(part: String) = compose.onAllNodes(hasText(part, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun files(): List<String> = dir.list()!!.sorted()

    private fun meta(stem: String): CaptureMeta = parseCaptureMeta(File(dir, "$stem.json").readText())

    /** Temperature of the sensor pixel ([x], [y]) in a raw frame: raw/64 - 273.15, as the app reads it. */
    private fun rawC(raw: ShortArray, x: Int = 128, y: Int = 96) = (raw[y * W + x].toInt() and 0xFFFF) / 64.0 - 273.15

    /** The log lines of event [ev]. */
    private fun events(ev: String): List<String> {
        app.rt.log.flush()
        val text = ByteArrayOutputStream().also { app.rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        return text.lines().filter { it.contains("\"ev\":\"$ev\"") }
    }

    /** Photo button; waits for "Saved <stem>" (a live photo is taken at the next frame) and returns the stem. */
    private fun photo(live: Boolean): String {
        compose.runOnUiThread { app.vm.captureMessage = null }
        tapDesc("Photo")
        if (live) app.frames(1)
        app.waitUntil("photo saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        return app.vm.captureMessage!!.removePrefix("Saved ")
    }

    /** The "Raw data" switch to [on]: tapped when the live view shows it, else what Settings > Video does. */
    private fun rawSwitch(on: Boolean, r: StepReport) {
        if (app.vm.settings.value.recordRaw == on) return
        if (present("Raw data")) {
            tapDesc("Raw data")
        } else {
            r.note("Raw switch not on the live view at this size: set as Settings > Video does")
            compose.runOnUiThread { app.vm.setRecordRaw(on) }
        }
        compose.waitForIdle()
    }

    /**
     * [s] seconds of frames at the camera's real pace (25 fps): the recorder's writer draws every frame in real time,
     * and Robolectric's software canvas is slow, so frames fed faster than that would be dropped as on a slow phone.
     */
    private fun recordFrames(s: Double) {
        repeat((s * 25).toInt()) {
            val t0 = System.nanoTime()
            app.frames(1)
            val left = 40 - (System.nanoTime() - t0) / 1_000_000
            if (left > 0) Thread.sleep(left)
        }
    }

    /** Video, [s] seconds of frames, Stop; returns the stem and the fake encoder that recorded it. */
    private fun record(s: Double): Pair<String, Sink> {
        val before = sinks.size
        compose.runOnUiThread { app.vm.captureMessage = null }
        tapDesc("Video")
        app.waitUntil("recording") { app.rt.recording }
        recordFrames(s)
        shot("${name.methodName}_recording")
        tapDesc("Stop recording")
        app.waitUntil("video saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        return app.vm.captureMessage!!.removePrefix("Saved ") to sinks[before]
    }

    /** The `.trv`'s frame count and frame times. */
    private fun rawVideo(stem: String): Pair<Int, LongArray> = RandomAccessFile(File(dir, "$stem.trv"), "r").use { f ->
        val r = RawVideoReader(RandomAccessSeekable(f))
        val times = LongArray(r.frameCount) { r.timeNs(it) }
        r.close()
        r.frameCount to times
    }

    private fun openGallery() {
        app.tap("Gallery")
        app.waitUntil("gallery listed") { app.vm.screen == Screen.Gallery && gallery.items != null }
    }

    private fun openItem(stem: String) {
        tapDesc("Open $stem")
        app.waitUntil("viewer shows the capture") { app.vm.screen == Screen.Viewer && gallery.viewer?.panelReadings != null }
    }

    private fun texts(r: Readings?) = r?.let { listOf(it.hotText, it.coldText, it.centreText) + it.toolRows.map { t -> "${t.label} ${t.text}" } }

    // ---- the steps ----

    @Test fun step01_photoInLive() {
        val r = report("step01", "Photo in live view (mug 40 C): .jpg + .tir + .json saved, the raw reads as the camera")
        sim.scene = mug(40.0)
        app.startStreaming()
        app.seconds(0.4)
        shot("step01_live")
        val stem = photo(live = true)
        // A long last word (the stem) goes on its own line, fitted to the width.
        r.check("message \"Saved <stem>\"", shown("Saved") && shown(stem), stem)
        r.check("three files", files() == listOf("$stem.jpg", "$stem.json", "$stem.tir"), "${files()}")
        val raw = File(dir, "$stem.tir").inputStream().use { readRawPhoto(it) }
        r.check("raw is 256 x 192 HIGH gain, not an FFC frame", raw.raw.size == W * 192 && raw.highGain && !raw.ffc)
        val c = rawC(raw.raw)
        r.check("raw centre reads the camera's value", abs(c - sim.shownC(128, 96)) < 0.2,
            "raw ${f2(c)} C, sim ${f2(sim.shownC(128, 96))} C (noise ±0.05)")
        val m = meta(stem)
        r.check("sidecar: photo, HIGH, ε 0.95, parts named", m.kind == "photo" && m.gain == Gain.HIGH && m.emissivity == 0.95 &&
            m.rawFile == "$stem.tir" && m.renderedFile == "$stem.jpg",
            "kind ${m.kind}, gain ${m.gain}, ε ${m.emissivity}, palette ${m.palette}, orientation ${m.orientation}")
        val jpg = BitmapFactory.decodeFile(File(dir, "$stem.jpg").path)
        val want = CaptureComposer().videoSize(m.orientation)
        r.check("JPEG is the whole picture plus footer", jpg != null && jpg.width to jpg.height == want,
            "${jpg?.width}x${jpg?.height}, expected ${want.first}x${want.second}")
        val ev = events("capture").lastOrNull().orEmpty()
        r.check("log: capture ok", ev.contains("\"ok\":true") && ev.contains(stem), ev)
        shot("step01_saved")
        r.finish()
    }

    @Test fun step02_photoWhileFrozen() {
        val r = report("step02", "Photo while frozen: saved at once, of the frozen picture (the scene changed meanwhile)")
        sim.scene = mug(40.0)
        app.startStreaming()
        tapDesc("Freeze")
        app.seconds(0.2)
        val frozenCentre = num(app.vm.panelReadings?.centreText)
        sim.scene = mug(70.0) // the camera now sees 70 C; the frozen picture must not change
        app.seconds(0.4)
        r.check("still frozen at the old reading", app.vm.frozen && abs(num(app.vm.panelReadings?.centreText) - frozenCentre) < 0.05,
            "centre ${app.vm.panelReadings?.centreText}")
        val stem = photo(live = false) // no frame needed
        val raw = File(dir, "$stem.tir").inputStream().use { readRawPhoto(it) }
        val c = rawC(raw.raw)
        r.check("raw is the frozen frame (40 C, not 70 C)", abs(c - 40.0) < 0.6, "raw centre ${f2(c)} C, shown ${f1(frozenCentre)} C")
        r.check("still frozen after the photo", app.vm.frozen)
        shot("step02_frozen_saved")
        r.finish()
    }

    /** Calibration +2.0 C on HIGH, a spot and a box, Freeze, Photo; returns the frozen live readings and the photo's stem. */
    private fun photoWithToolsAndCalibration(r: StepReport): Pair<List<String>?, String> {
        compose.runOnUiThread {
            app.rt.saveCalibration(Gain.HIGH, SavedCalibration(Correction(2.0, 1.0), 122, 298, listOf(40.0 to 42.0), System.currentTimeMillis()))
            app.vm.addTool(Shape.Spot(128, 96))
            app.vm.addTool(Shape.Box(150, 60, 220, 130))
        }
        app.seconds(0.6)
        r.check("Cal ✓ in the status", app.status().contains(CAL_OK_TEXT), "\"${app.status()}\"")
        val centre = num(app.vm.panelReadings?.centreText)
        r.check("centre reads camera + 2.0 C", abs(centre - (sim.shownC(128, 96) + 2.0)) < 0.2,
            "${f1(centre)} C, sim ${f2(sim.shownC(128, 96))} C")
        tapDesc("Freeze")
        app.seconds(0.2)
        val live = texts(app.vm.panelReadings)
        val stem = photo(live = false)
        return live to stem
    }

    @Test fun step03_photoWithToolsAndCalibration() {
        val r = report("step03", "Photo with 2 tools and a calibration: the sidecar carries them")
        sim.scene = mug(40.0)
        app.startStreaming()
        val (live, stem) = photoWithToolsAndCalibration(r)
        val m = meta(stem)
        r.check("sidecar has the calibration", m.calibration?.correction == Correction(2.0, 1.0), "${m.calibration?.correction}")
        r.check("sidecar has both tools", m.tools.size == 2, "${m.tools}")
        r.note("live readings when taken: $live")
        shot("step03_saved")
        r.finish()
    }

    @Test fun step04_galleryListsThemAndViewerReMeasures() {
        val r = report("step04", "Gallery lists the three photos, newest first, with thumbnails")
        sim.scene = mug(40.0)
        app.startStreaming()
        val s1 = photo(live = true)
        tapDesc("Freeze")
        app.seconds(0.1)
        val s2 = photo(live = false)
        tapDesc("Live")
        app.seconds(0.4)
        val r5 = report("step05", "Viewer re-measures the tools + calibration photo exactly as live; Cal none removes it; palette changes no reading")
        val (live, s3) = photoWithToolsAndCalibration(r5)
        openGallery()
        val items = gallery.items!!
        r.check("three captures listed", items.map { it.stem }.toSet() == setOf(s1, s2, s3), "${items.map { it.stem }}")
        r.check("newest first", items.zipWithNext().all { (a, b) -> a.time >= b.time }, "${items.map { it.time }}")
        r.check("title \"Gallery (3)\"", shown("Gallery (3)"))
        r.check("photos with raw data", items.all { it.kind == "photo" && it.hasRaw })
        app.waitUntil("thumbnails") { gallery.thumbs.size == 3 }
        r.check("thumbnails made", gallery.thumbs.size == 3, "${gallery.thumbs.values.map { "${it.width}x${it.height}" }}")
        shot("step04_gallery")
        r.finish()

        openItem(s3)
        val v = viewer
        r5.check("readings as live when taken (hot, cold, centre, spot, box)", texts(v.panelReadings) == live,
            "viewer ${texts(v.panelReadings)}; live $live")
        shot("step05_viewer")
        app.tap("Readings")
        r5.check("calibration as saved at first", v.options?.cal == CalChoice.AS_SAVED && shown("As saved"))
        val saved = num(v.panelReadings?.centreText)
        app.tap("None")
        app.waitUntil("cal none") { v.options?.cal == CalChoice.NONE && abs(num(v.panelReadings?.centreText) - (saved - 2.0)) < 0.05 }
        r5.check("Cal none: centre 2.0 C lower", abs(num(v.panelReadings?.centreText) - (saved - 2.0)) < 0.05,
            "${f1(saved)} -> ${v.panelReadings?.centreText}")
        shot("step05_viewer_cal_none")
        app.tap("As saved")
        app.waitUntil("as saved") { v.options?.cal == CalChoice.AS_SAVED && texts(v.panelReadings) == live }
        app.tap("Colours")
        app.tap("Arctic")
        app.waitUntil("palette changed") { v.options?.palette == PaletteId.ARCTIC }
        app.idle(); Thread.sleep(50); app.idle()
        r5.check("another palette: readings unchanged", texts(v.panelReadings) == live, "palette ${v.options?.palette}")
        shot("step05_viewer_palette")
        tapDesc("Back")
        r5.check("Back: gallery again, viewer closed", app.vm.screen == Screen.Gallery && gallery.viewer == null)
        app.tap("Select")
        tapDesc("Select $s1")
        tapDesc("Select $s2")
        app.tap("Delete")
        app.tap("Delete 2")
        app.waitUntil("two deleted") { !gallery.busy && gallery.items?.size == 1 }
        r5.check("select two, delete: their files are gone, the third stays", files().isNotEmpty() && files().all { it.startsWith(s3) }, "${files()}")
        tapDesc("Back")
        r5.check("Back: live view", app.vm.screen == Screen.Live)
        r5.finish()
    }

    @Test fun step06_record5sWithRaw() {
        val r = report("step06", "Record 5 s with Raw on: encoder frames, .trv frames and the sidecar agree; the viewer plays it")
        sim.scene = mug(40.0)
        app.startStreaming()
        rawSwitch(true, r)
        r.check("Raw switch on", app.vm.settings.value.recordRaw)
        val (stem, sink) = record(5.0)
        r.check("files .json .mp4 .trv", files() == listOf("$stem.json", "$stem.mp4", "$stem.trv"), "${files()}")
        val m = meta(stem)
        val want = CaptureComposer().videoSize(m.orientation)
        r.check("encoder size = picture + footer, both even", sink.size == want && want.first % 2 == 0 && want.second % 2 == 0,
            "${sink.size}, orientation ${m.orientation}")
        r.check("no sound (Mic off)", !sink.audio && !m.audio)
        val n = sink.times.size
        r.check("about 5 s of frames at 25 fps", n in 115..130, "$n frames")
        r.check("frame times only go up", sink.times.zipWithNext().all { (a, b) -> b > a })
        r.check("sidecar: video, frames = encoder frames, ok",
            m.kind == "video" && m.frames == n && m.ok && m.videoFile == "$stem.mp4" && m.rawFile == "$stem.trv",
            "frames ${m.frames}, durationMs ${m.durationMs}, ok ${m.ok}")
        val (rawN, times) = rawVideo(stem)
        r.check(".trv has every frame", rawN == n, "$rawN raw frames")
        r.check(".trv times start at 0 and match the encoder's", times.firstOrNull() == 0L &&
            times.indices.all { times[it] == sink.times[it] - sink.times[0] }, "first ${times.firstOrNull()}, last ${times.lastOrNull()}")
        val stepMs = if (times.size > 1) (times.last() - times.first()) / 1e6 / (times.size - 1) else 0.0
        r.check("frames 40 ms apart (sim clock)", abs(stepMs - 40.0) < 2.0, "${f1(stepMs)} ms")
        r.check("durationMs = last frame time", abs(m.durationMs - times.last() / 1_000_000) <= 1, "${m.durationMs} ms")
        sink.firstFrame?.let { b -> File(ROOT, "step06_first_video_frame.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        r.note("first frame as the encoder drew it: step06_first_video_frame.png")
        val start = events("record_start").lastOrNull().orEmpty()
        val stop = events("record_stop").lastOrNull().orEmpty()
        r.check("log: record_start raw true", start.contains("\"raw\":true") && start.contains(stem), start)
        r.note("frames dropped (writer behind): ${Regex("\"dropped\":(\\d+)").find(stop)?.groupValues?.get(1)}")
        r.check("log: record_stop user, ok, video and raw kept", stop.contains("\"reason\":\"user\"") && stop.contains("\"ok\":true") &&
            stop.contains("\"video\":true") && stop.contains("\"raw\":true"), stop)

        openGallery()
        val item = gallery.items!!.single()
        r.check("gallery: Video + Raw", item.kind == "video" && item.hasRaw)
        openItem(stem)
        val v = viewer
        r.check("viewer: every frame, its length", v.frameCount == n && v.durationNs == times.last(),
            "${v.frameCount} frames, ${v.durationNs / 1_000_000} ms")
        shot("step06_viewer")
        tapDesc("Play")
        val end = System.currentTimeMillis() + 60_000
        while (v.playing && System.currentTimeMillis() < end) { app.idle(40); Thread.sleep(3) }
        app.waitUntil("last frame shown") { v.position == n - 1 }
        r.check("plays to the end and stops", !v.playing && v.position == n - 1, "position ${v.position + 1} of ${v.frameCount}")
        tapDesc("Previous frame")
        app.waitUntil("stepped back") { v.position == n - 2 }
        r.check("frame step back", v.position == n - 2)
        shot("step06_viewer_end")
        r.finish()
    }

    @Test fun step07_unplugDuringRecording() {
        val r = report("step07", "Unplug during a recording: it stops with a message and keeps what was recorded")
        sim.scene = mug(40.0)
        app.startStreaming()
        rawSwitch(true, r)
        compose.runOnUiThread { app.vm.captureMessage = null }
        tapDesc("Video")
        app.waitUntil("recording") { app.rt.recording }
        recordFrames(2.0)
        sim.unplug()
        app.rt.connection.onDetached()
        app.waitUntil("stopped") { app.vm.captureMessage == "Recording stopped: camera unplugged" }
        r.check("message", shown("Recording stopped: camera unplugged"))
        r.check("not recording", !app.rt.recording && app.vm.recording == null)
        shot("step07_unplugged")
        val stem = files().single { it.endsWith(".json") }.removeSuffix(".json")
        val m = meta(stem)
        val (rawN, _) = rawVideo(stem)
        r.check("files .json .mp4 .trv", files() == listOf("$stem.json", "$stem.mp4", "$stem.trv"), "${files()}")
        r.check("about 2 s kept, raw = video frames", m.frames in 40..60 && rawN == m.frames, "${m.frames} frames, $rawN raw")
        val stop = events("record_stop").lastOrNull().orEmpty()
        r.check("log: record_stop unplugged", stop.contains("\"reason\":\"unplugged\""), stop)
        openGallery()
        r.check("gallery lists it (Video + Raw)", gallery.items!!.singleOrNull()?.let { it.kind == "video" && it.hasRaw } == true)
        r.finish()
    }

    @Test fun step08_recordWithRawOff() {
        val r = report("step08", "Record with Raw off: MP4 + sidecar only; the gallery hands it to the phone's player")
        sim.scene = mug(40.0)
        app.startStreaming()
        rawSwitch(false, r)
        r.check("Raw switch off (the default)", !app.vm.settings.value.recordRaw)
        val (stem, sink) = record(2.0)
        r.check("files .json .mp4 only", files() == listOf("$stem.json", "$stem.mp4"), "${files()}")
        val m = meta(stem)
        r.check("sidecar: no raw file, frames = encoder frames", m.rawFile == null && m.frames == sink.times.size, "frames ${m.frames}")
        val start = events("record_start").lastOrNull().orEmpty()
        r.check("log: record_start raw false", start.contains("\"raw\":false"), start)
        openGallery()
        val item = gallery.items!!.single()
        r.check("gallery: Video only", item.kind == "video" && !item.hasRaw)
        shot("step08_gallery")
        tapDesc("Open $stem")
        val started = shadowOf(compose.activity).nextStartedActivity
        r.check("opens in another app (ACTION_VIEW video/mp4)", started?.action == Intent.ACTION_VIEW && started.type == "video/mp4",
            "${started?.action} ${started?.type} ${started?.data}")
        r.check("stays in the gallery", app.vm.screen == Screen.Gallery)
        r.finish()
    }

    private companion object {
        val ROOT = File("build/a3-sim")
    }
}
