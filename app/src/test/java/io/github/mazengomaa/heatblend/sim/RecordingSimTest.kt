package io.github.mazengomaa.heatblend.sim

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.CaptureStore
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.capture.FrameSink
import io.github.mazengomaa.heatblend.capture.Recorder
import io.github.mazengomaa.heatblend.capture.VideoTarget
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowPowerManager

/**
 * LiveViewModel.toggleRecording on the real app with a [SimCamera], a [FileCaptureStore] and a fake encoder: frames
 * reach the recorder, Freeze keeps the video going without raw duplicates, the background keeps the camera while
 * recording and releases it when the recording ends, and an unplug ends the recording with its message.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class RecordingSimTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val dir: File = Files.createTempDirectory("captures").toFile()
    private val times: MutableList<Long> = Collections.synchronizedList(ArrayList())
    private val phone = FakePhoneFrames(scale = 0.75, dx = 0.05, dy = -0.03)
    @Volatile private var drawFrames = false
    private val pictures: MutableList<IntArray> = Collections.synchronizedList(ArrayList()) // each video frame as drawn
    private val sink = object : FrameSink {
        private var bitmap: Bitmap? = null
        private var canvas: Canvas? = null
        override fun begin(w: Int, h: Int, fps: Int, audio: Boolean, target: VideoTarget) {
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { canvas = Canvas(it) }
        }
        override fun frame(timeNs: Long, draw: (Canvas) -> Unit) {
            if (drawFrames) { // slow on the JVM: only the test that looks at the pictures
                draw(canvas!!)
                val b = bitmap!!
                pictures += IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            }
            times += timeNs
        }
        override fun end() = true
    }
    /** While set, opening a recording's files waits for it: the start is then "on its way". */
    @Volatile private var openGate: CountDownLatch? = null
    @Volatile private var opening = false
    private val files = FileCaptureStore(dir)
    private val store = object : CaptureStore by files {
        override fun openVideo(stem: String, raw: Boolean): VideoTarget {
            opening = true
            openGate?.await(20, TimeUnit.SECONDS)
            return files.openVideo(stem, raw)
        }
    }
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(sim, host, store, phone = phone) { sink },
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    private fun toggle() {
        compose.runOnUiThread { app.vm.toggleRecording(Orientation.DEFAULT) }
    }

    private fun startRecording(raw: Boolean) {
        app.startStreaming()
        compose.runOnUiThread { app.vm.setRecordRaw(raw) }
        toggle()
        app.waitUntil("recording") { app.rt.recording }
    }

    @Test
    fun noStreamNoRecording() {
        toggle()
        assertEquals("Connect the camera to record", app.vm.captureMessage)
        assertEquals(false, app.rt.recording)
    }

    /** I9: with the screen off the phone may sleep and stall the recording. */
    @Test
    fun theProcessorStaysOnOnlyWhileRecording() {
        fun held() = ShadowPowerManager.getLatestWakeLock()?.isHeld == true
        assertEquals(false, held())
        startRecording(raw = false)
        assertTrue(held())
        app.frames(5)
        toggle()
        app.waitUntil("released") { !app.rt.recording && !held() }
    }

    @Test
    fun switchingAFilterWhileRecordingIsNoted() {
        startRecording(raw = true)
        app.frames(5)
        compose.runOnUiThread { app.rt.updateSettings { it.copy(noiseFilter = false) } }
        app.frames(5)
        toggle()
        app.waitUntil("saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val stem = app.vm.captureMessage!!.removePrefix("Saved ")
        val meta = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertEquals(true, meta.noiseFilter)
        assertEquals(listOf("noise filter"), meta.changedDuring)
    }

    @Test
    fun framesAreRecordedAndFreezeAddsNoRawFrames() {
        startRecording(raw = true)
        app.frames(10)
        app.waitUntil("10 frames") { times.size >= 10 }
        compose.runOnUiThread { app.vm.frozen = true }
        app.idle()
        val before = times.size
        app.frames(5)
        app.waitUntil("frozen frames recorded") { times.size >= before + 5 }
        toggle()
        app.waitUntil("saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val stem = app.vm.captureMessage!!.removePrefix("Saved ")
        val meta = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertEquals("video", meta.kind)
        assertEquals(times.size, meta.frames)
        assertTrue(times.zipWithNext().all { (a, b) -> b > a }) // frame times only go up
        val trv = File(dir, "$stem.trv")
        assertTrue(trv.exists())
        val reader = java.io.RandomAccessFile(trv, "r").use { f ->
            io.github.mazengomaa.heatblend.core.RawVideoReader(io.github.mazengomaa.heatblend.core.RandomAccessSeekable(f)).let { r -> r.frameCount.also { r.close() } }
        }
        assertEquals(times.size, reader) // the frozen frames are written as raw too
    }

    @Test
    fun aRecordingMadeWhollyFrozenWithRawIsWholeAndOk() {
        app.startStreaming()
        app.frames(5)
        compose.runOnUiThread { app.vm.frozen = true; app.vm.setRecordRaw(true) }
        app.idle()
        toggle()
        app.waitUntil("recording") { app.rt.recording }
        app.frames(5)
        app.waitUntil("frozen frames recorded") { times.size >= 5 }
        toggle()
        app.waitUntil("saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val stem = app.vm.captureMessage!!.removePrefix("Saved ")
        val meta = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertEquals(null, meta.error)
        assertTrue("sidecar ok", meta.ok)
        assertTrue("raw file kept", meta.rawFile != null)
    }

    @Test
    fun freezeInABlendRecordingKeepsTheBlendInTheVideo() {
        drawFrames = true
        app.startStreaming()
        compose.runOnUiThread { app.vm.setBlend { it.copy(mode = BlendMode.Mix) } }
        app.idle()
        fun framesWithPhone(n: Int) = repeat(n) {
            if (phone.running) phone.shoot(sim.scene, android.os.SystemClock.elapsedRealtimeNanos() + 40_000_000L)
            app.frames(1)
        }
        framesWithPhone(5)
        compose.runOnUiThread { app.vm.setRecordRaw(false) }
        toggle()
        app.waitUntil("recording") { app.rt.recording }
        framesWithPhone(5)
        app.waitUntil("live frames recorded", 30_000) { pictures.size >= 2 }
        val live = pictures.last()
        compose.runOnUiThread { app.vm.frozen = true }
        app.idle()
        val before = pictures.size
        app.frames(5)
        app.waitUntil("frozen frames recorded", 30_000) { pictures.size >= before + 2 }
        toggle()
        app.waitUntil("saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val frozen = pictures[before + 1]
        val meanDiff = live.indices.sumOf { i ->
            val a = live[i]; val b = frozen[i]
            (Math.abs((a shr 16 and 255) - (b shr 16 and 255)) + Math.abs((a shr 8 and 255) - (b shr 8 and 255)) +
                Math.abs((a and 255) - (b and 255))) / 3L
        }.toDouble() / live.size
        assertTrue("a frozen frame of the video still shows the blend (mean grey difference $meanDiff)", meanDiff < 4.0)
    }

    @Test
    fun backgroundKeepsTheCameraWhileRecordingAndReleasesItAtTheEnd() {
        startRecording(raw = false)
        compose.runOnUiThread { app.vm.onBackground() }
        app.idle()
        assertEquals(ConnState.Streaming, app.rt.connection.connState.value)
        val before = times.size
        app.frames(5)
        app.waitUntil("frames recorded in the background") { times.size >= before + 5 }
        toggle()
        app.waitUntil("released after the recording") { app.rt.connection.connState.value == ConnState.Disconnected("in background") }
    }

    @Test
    fun backgroundWhileRecordingEndsTheShutterHold() {
        startRecording(raw = false)
        app.rt.connection.holdAutoShutter(true)
        app.waitUntil("auto shutter held") { sim.autoShutter == 0 }
        compose.runOnUiThread { app.vm.onBackground() }
        app.waitUntil("auto shutter on again") { sim.autoShutter == 1 }
        assertEquals(null, app.rt.connection.holdLeftMs())
        assertEquals(ConnState.Streaming, app.rt.connection.connState.value) // the recording keeps the camera
        toggle()
    }

    @Test
    fun unplugEndsTheRecordingWithItsMessage() {
        startRecording(raw = false)
        app.frames(3)
        sim.unplug()
        app.rt.connection.onDetached()
        app.waitUntil("stopped") { app.vm.captureMessage == "Recording stopped: camera unplugged" }
        assertEquals(false, app.rt.recording)
        assertEquals(1, dir.listFiles()!!.count { it.name.endsWith(".json") })
    }

    /** Taps Video and stops half-way: the files are being opened. Release with [openGate]. */
    private fun startHalfWay() {
        app.startStreaming()
        openGate = CountDownLatch(1)
        toggle()
        app.waitUntil("files being opened") { opening }
    }

    /** Unplugged while the recording starts: it must end by itself, not wait for frames for ever. */
    @Test
    fun unplugWhileStartingEndsTheRecording() {
        startHalfWay()
        sim.unplug()
        app.rt.connection.onDetached()
        app.waitUntil("disconnected") { app.rt.connection.connState.value != ConnState.Streaming }
        app.idle()
        Thread.sleep(200) // the runtime has seen the disconnect
        openGate!!.countDown()
        app.waitUntil("message") { app.vm.captureMessage == "Video not saved: no picture recorded" }
        assertEquals(false, app.rt.recording)
        assertEquals(0, dir.listFiles()!!.size)
    }

    /** Home while the recording starts is Home while recording: the camera stays until it ends. */
    @Test
    fun homeWhileStartingKeepsTheCameraForTheRecording() {
        startHalfWay()
        compose.runOnUiThread { app.vm.onBackground() }
        openGate!!.countDown()
        app.waitUntil("recording") { app.rt.recording }
        app.frames(5)
        app.waitUntil("frames recorded in the background") { times.size >= 5 }
        assertEquals(ConnState.Streaming, app.rt.connection.connState.value)
        toggle()
        app.waitUntil("released after the recording") { app.rt.connection.connState.value == ConnState.Disconnected("in background") }
    }

    /** The app is closed while the recording starts: nothing would feed or stop it any more. */
    @Test
    fun closingWhileStartingEndsTheRecording() {
        startHalfWay()
        compose.runOnUiThread { compose.activity.viewModelStore.clear() }
        openGate!!.countDown()
        app.waitUntil("closed") { app.rt.recorder.lastResult?.reason == Recorder.CLOSED }
        assertEquals(false, app.rt.recording)
    }

    /** Back on Live while recording leaves the app like Home does; it never closes it. */
    @Test
    fun backWhileRecordingDoesNotCloseTheApp() {
        startRecording(raw = false)
        app.waitUntil("shown") { app.vm.recording != null }
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        app.idle()
        assertEquals(false, compose.activity.isFinishing)
        assertEquals(true, app.rt.recording)
        toggle()
    }
}
