package io.github.mazengomaa.heatblend.emu

import android.app.ActivityManager
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.CaptureComposer
import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.MediaCodecSink
import io.github.mazengomaa.heatblend.capture.MediaStoreCaptureStore
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.RawVideoReader
import io.github.mazengomaa.heatblend.core.RawVideoWriter
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.sim.StepReport
import io.github.mazengomaa.heatblend.sim.f1
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * What the JVM run of A3 (A3SimTest) cannot check, on a real Android (x86_64 emulator, API 36): the real MediaStore
 * store and the real MediaCodec encoder and muxer. A photo is visible through MediaStore; a recorded MP4 plays
 * (MediaExtractor finds its video track, one sample per frame fed, times from 0 in input order and equal to the `.trv`
 * times); the app's two video sizes (neither a multiple of 16) and 768 x 892 encode; the Mic adds an audio track; the
 * crash-recovery sweep settles a pending `.trv` / `.mp4` left behind. The `connectedDevice` foreground service start is
 * recorded as it happens (no USB device on the emulator). The camera is a [SimCamera] fed at 25 fps in real time.
 * Reports go to the app's external files dir (emu/), pulled with adb. Run: see README "Emulator".
 */
@RunWith(AndroidJUnit4::class)
class A3EmuTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val outDir = File(ctx.getExternalFilesDir(null), "emu")
    private val made = ArrayList<String>() // stems this test made: deleted at the end

    @Volatile private var pumping = false
    private var pump: Thread? = null

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            ctx.getSharedPreferences(CameraRuntime.PREFS, 0).edit().clear().commit()
            CameraRuntime.installForTest(ctx, CameraRuntime.TestLink(sim, host)) // real MediaStore store and MediaCodec sink
            pumping = true
            pump = Thread {
                var n = 0
                while (pumping) {
                    if (sim.pending() < 2) {
                        if (n == 30) sim.shutter(3) else sim.emit()
                        n++
                    }
                    Thread.sleep(40)
                }
            }.apply { isDaemon = true; start() }
        }

        override fun after() {
            pumping = false
            pump?.join(500)
            val store = MediaStoreCaptureStore(ctx)
            runCatching { store.list().filter { it.stem in made }.forEach { store.delete(it) } }
        }
    }).around(compose)

    private val vm: LiveViewModel by lazy {
        var v: LiveViewModel? = null
        compose.runOnUiThread { v = ViewModelProvider(compose.activity)[LiveViewModel::class.java] }
        v!!
    }
    private val rt: CameraRuntime get() = CameraRuntime.get(ctx)

    // ---- helpers ----

    private fun waitFor(what: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        try {
            compose.waitUntil(timeoutMs) { cond() }
        } catch (e: Throwable) {
            shot("timeout")
            throw AssertionError("timed out waiting for: $what", e)
        }
    }

    private fun waitPicture() = waitFor("picture", 20_000) { vm.hasPicture }

    private fun tapDesc(description: String) {
        compose.onNode(hasContentDescription(description)).performClick()
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        outDir.mkdirs()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun report(step: String, title: String) = StepReport(step, title, outDir)

    private fun logLines(ev: String): List<String> {
        rt.log.flush()
        val text = ByteArrayOutputStream().also { rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        return text.lines().filter { it.contains("\"ev\":\"$ev\"") }
    }

    private fun clearMessage() = compose.runOnUiThread { vm.captureMessage = null }

    private fun savedStem(): String {
        waitFor("saved", 30_000) { vm.captureMessage?.startsWith("Saved ") == true }
        return vm.captureMessage!!.removePrefix("Saved ").also { made += it }
    }

    private fun item(stem: String): CaptureItem = rt.captureStore.list().single { it.stem == stem }

    private fun meta(item: CaptureItem): CaptureMeta =
        rt.captureStore.open(item, CapturePart.META).use { parseCaptureMeta(it.readBytes().toString(Charsets.UTF_8)) }

    /** Records [ms] of video from the live view ([orientation] null: the Video button, the screen's orientation). */
    private fun record(ms: Long, orientation: Orientation? = null): String {
        clearMessage()
        if (orientation == null) tapDesc("Video") else compose.runOnUiThread { vm.toggleRecording(orientation) }
        waitFor("recording") { rt.recording }
        Thread.sleep(ms)
        shot("recording")
        if (orientation == null) tapDesc("Stop recording") else compose.runOnUiThread { vm.toggleRecording(orientation) }
        return savedStem()
    }

    /** One track of an MP4: its format and every sample's time (µs). */
    private class Track(val format: MediaFormat, val times: List<Long>)

    private fun tracks(uri: android.net.Uri): Map<String, Track> {
        val count = MediaExtractor().run { setDataSource(ctx, uri, null); trackCount.also { release() } }
        return (0 until count).associate { i ->
            val ex = MediaExtractor()
            try {
                ex.setDataSource(ctx, uri, null)
                val f = ex.getTrackFormat(i)
                ex.selectTrack(i)
                val times = ArrayList<Long>()
                while (ex.sampleTrackIndex >= 0) { times += ex.sampleTime; ex.advance() }
                f.getString(MediaFormat.KEY_MIME)!! to Track(f, times)
            } finally {
                ex.release()
            }
        }
    }

    private fun rawTimes(item: CaptureItem): LongArray = rt.captureStore.openSeekable(item, CapturePart.RAW_VIDEO).use { h ->
        val r = RawVideoReader(h)
        LongArray(r.frameCount) { r.timeNs(it) }.also { r.close() }
    }

    /** Our MediaStore rows called [name], pending ones included. */
    private fun rows(name: String): Int {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME}=?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(name))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        return ctx.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns._ID), args, null)
            ?.use { it.count } ?: 0
    }

    // ---- steps ----

    @Test fun emu5_photoInMediaStore() {
        val r = report("emu5", "Photo: saved through MediaStore and visible there (Pictures/ and Documents/HeatBlend)")
        waitPicture()
        clearMessage()
        tapDesc("Photo")
        val stem = savedStem()
        val it = item(stem)
        r.check("listed with JPEG, raw and sidecar", it.parts.keys == setOf(CapturePart.RENDERED, CapturePart.RAW, CapturePart.META), "${it.parts.keys}")
        val q = ctx.contentResolver.query(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT),
            "${MediaStore.MediaColumns.DISPLAY_NAME}=?", arrayOf("$stem.jpg"), null,
        )?.use { c -> if (c.moveToFirst()) "${c.getString(1)} ${c.getInt(2)}x${c.getInt(3)}" else null }
        r.check("JPEG visible to other apps (Images, not pending)", q != null && q.startsWith("Pictures/HeatBlend"), "$q")
        val m = meta(it)
        val want = CaptureComposer().videoSize(m.orientation)
        r.check("JPEG size = picture + footer", q?.endsWith("${want.first}x${want.second}") == true, "expected ${want.first}x${want.second}")
        r.check("sidecar reads back", m.kind == "photo" && m.rawFile == "$stem.tir")
        shot("emu5_photo")
        r.finish()
    }

    @Test fun emu6_videoWithRaw() {
        val r = report("emu6", "3 s video with raw: the MP4 plays, one sample per frame, times from 0 in input order = .trv times")
        waitPicture()
        compose.runOnUiThread { vm.setRecordRaw(true) }
        val stem = record(3_000)
        val it = item(stem)
        val m = meta(it)
        r.check("parts: MP4, .trv, sidecar", it.parts.keys == setOf(CapturePart.VIDEO, CapturePart.RAW_VIDEO, CapturePart.META), "${it.parts.keys}")
        val t = tracks(it.videoUri!!)
        val v = t[MediaFormat.MIMETYPE_VIDEO_AVC]
        r.check("MediaExtractor finds an AVC track", v != null, "tracks ${t.keys}")
        val want = CaptureComposer().videoSize(m.orientation)
        val size = v?.let { it.format.getInteger(MediaFormat.KEY_WIDTH) to it.format.getInteger(MediaFormat.KEY_HEIGHT) }
        r.check("size = the app's (not a multiple of 16)", size == want, "$size, orientation ${m.orientation}")
        val pts = v?.times.orEmpty()
        val fps = if (pts.size > 1) (pts.size - 1) * 1e6 / (pts.last() - pts.first()) else 0.0
        r.note("frames: ${pts.size} samples in ${f1((pts.lastOrNull() ?: 0) / 1e6)} s = ${f1(fps)} fps (emulator, software rendering; ~75 at 25 fps)")
        r.check("one sample per frame fed (FrameTimeFifo count)", pts.size == m.frames && m.frames > 0, "${pts.size} samples, sidecar ${m.frames} frames")
        r.check("first presentation time 0", pts.firstOrNull() == 0L, "${pts.firstOrNull()} µs")
        r.check("times only rise", pts.zipWithNext().all { (a, b) -> b > a })
        val raw = rawTimes(it)
        r.check(".trv reads back with every frame", raw.size == m.frames, "${raw.size} raw frames")
        // The MP4 keeps times in its track's timescale, so a time may move by a few µs (one tick); a frame mapped to its
        // neighbour's time would be off by a whole frame (40 ms at 25 fps).
        val maxDiff = if (raw.size == pts.size) raw.indices.maxOfOrNull { abs(raw[it] / 1000 - pts[it]) } ?: 0L else Long.MAX_VALUE
        r.check("MP4 times = .trv times (frames mapped in input order)", maxDiff <= 100,
            "largest difference $maxDiff µs; mp4 ${pts.take(4)}… µs, trv ${raw.take(4).map { it / 1000 }}… µs")
        val stop = logLines("record_stop").lastOrNull().orEmpty()
        r.check("record_stop ok, video and raw kept", stop.contains("\"ok\":true") && stop.contains("\"video\":true") && stop.contains("\"raw\":true"), stop)
        r.note("record_stats: ${logLines("record_stats").lastOrNull()}")
        // The foreground service: no USB device is attached on the emulator.
        r.note("API ${Build.VERSION.SDK_INT}, record_service lines: ${logLines("record_service")}")
        r.finish()
    }

    @Test fun emu7_videoSizes() {
        val r = report("emu7", "AVC encoder takes the app's sizes 1024x892 (landscape picture) and 768x1116 (portrait), and 768x892")
        waitPicture()
        val stem = record(1_500, Orientation(0, false))
        val v = tracks(item(stem).videoUri!!)[MediaFormat.MIMETYPE_VIDEO_AVC]
        val size = v?.let { it.format.getInteger(MediaFormat.KEY_WIDTH) to it.format.getInteger(MediaFormat.KEY_HEIGHT) }
        r.check("landscape recording 1024x892 plays", size == (1024 to 892) && v.times.isNotEmpty(), "$size, ${v?.times?.size} samples")
        val stem2 = record(1_500, Orientation(1, false))
        val v2 = tracks(item(stem2).videoUri!!)[MediaFormat.MIMETYPE_VIDEO_AVC]
        val size2 = v2?.let { it.format.getInteger(MediaFormat.KEY_WIDTH) to it.format.getInteger(MediaFormat.KEY_HEIGHT) }
        r.check("portrait recording 768x1116 plays", size2 == (768 to 1116) && v2.times.isNotEmpty(), "$size2, ${v2?.times?.size} samples")
        // The encoder alone at 768 x 892, into a plain file.
        val store = FileCaptureStore(File(ctx.cacheDir, "enc").apply { deleteRecursively() })
        val target = store.openVideo("HeatBlend_20261109_120000", raw = false)
        val sink = MediaCodecSink()
        sink.begin(768, 892, 25, false, target)
        val t0 = SystemClock.elapsedRealtimeNanos()
        // At the recording's pace (25 fps): a burst would let the input surface replace frames the encoder has not taken yet.
        for (i in 0 until 25) {
            sink.frame(t0 + i * 40_000_000L) { c -> c.drawColor(Color.rgb(i * 10, 0, 0)) }
            Thread.sleep(40)
        }
        val ok = sink.end()
        target.finish("{}", keepVideo = ok, keepRaw = false)
        val f = File(ctx.cacheDir, "enc/HeatBlend_20261109_120000.mp4")
        val ex = MediaExtractor().apply { setDataSource(f.path) }
        val fmt = (0 until ex.trackCount).map { ex.getTrackFormat(it) }.firstOrNull { it.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC }
        ex.selectTrack(0)
        var n = 0
        while (ex.sampleTrackIndex >= 0) { n++; ex.advance() }
        ex.release()
        r.check("768x892: end() ok, 25 samples", ok && fmt?.getInteger(MediaFormat.KEY_WIDTH) == 768 && fmt.getInteger(MediaFormat.KEY_HEIGHT) == 892 && n == 25,
            "ok $ok, ${fmt?.getInteger(MediaFormat.KEY_WIDTH)}x${fmt?.getInteger(MediaFormat.KEY_HEIGHT)}, $n samples")
        r.finish()
    }

    @Test fun emu8_micAudioTrack() {
        val r = report("emu8", "Mic on (the emulator's virtual microphone): the MP4 gets an AAC track")
        waitPicture()
        compose.runOnUiThread { vm.setRecordAudio(true) }
        r.check("microphone permission granted (install -g)", vm.micAllowed)
        val stem = record(3_000)
        val it = item(stem)
        val t = tracks(it.videoUri!!)
        val a = t[MediaFormat.MIMETYPE_AUDIO_AAC]
        r.check("audio track present with samples", a != null && a.times.isNotEmpty(), "tracks ${t.keys}, ${a?.times?.size} audio samples")
        r.check("sidecar audio true", meta(it).audio)
        r.note("record_audio_failed: ${logLines("record_audio_failed")}")
        r.note("record_service: ${logLines("record_service").lastOrNull()}")
        r.finish()
    }

    @Test fun emu9_crashRecoverySweep() {
        val r = report("emu9", "Crash recovery on MediaStore: a pending .trv is published with a sidecar, the pending .mp4 deleted")
        waitPicture()
        val store = MediaStoreCaptureStore(ctx)
        val stem = store.newStem(System.currentTimeMillis() - 3_600_000).also { made += it }
        val target = store.openVideo(stem, raw = true)
        FileOutputStream(target.fd).write(ByteArray(64)) // a muxer that never wrote its index
        val w = RawVideoWriter(target.rawOut!!)
        repeat(3) { i -> w.write(i * 40_000_000L, ShortArray(W * H) { (18000 + i).toShort() }, highGain = true, ffc = false) }
        target.rawOut!!.write(ByteArray(7)) // half a record: where the kill cut it
        target.rawOut!!.close() // never finished: both rows stay pending
        r.check("left behind: pending .mp4 and .trv", store.leftovers().any { it.stem == stem && it.video && it.raw }, "${store.leftovers()}")
        // A new runtime, as at the next app start: its sweep runs on the real MediaStore.
        val fresh = CameraRuntime.installForTest(ctx, CameraRuntime.TestLink(sim, host))
        runBlocking { fresh.recoverySweep.join() }
        val it = fresh.captureStore.list().singleOrNull { it.stem == stem }
        r.check("listed with .trv and sidecar, no MP4", it?.parts?.keys == setOf(CapturePart.RAW_VIDEO, CapturePart.META), "${it?.parts?.keys}")
        val m = it?.let { i -> fresh.captureStore.open(i, CapturePart.META).use { s -> parseCaptureMeta(s.readBytes().toString(Charsets.UTF_8)) } }
        r.check("sidecar: recovered, 3 frames", m?.recovered == true && m.frames == 3, "recovered ${m?.recovered}, frames ${m?.frames}")
        r.check("pending MP4 row deleted", rows("$stem.mp4") == 0)
        r.check("nothing pending left", store.leftovers().none { l -> l.stem == stem })
        fresh.log.flush()
        val log = ByteArrayOutputStream().also { fresh.log.copyTo(it) }.toString(Charsets.UTF_8).lines().filter { l -> l.contains("capture_recover") }
        r.check("log: capture_recovered", log.any { l -> l.contains("\"capture_recovered\"") && l.contains(stem) }, "$log")
        r.finish()
    }

    @Test fun emu10_foregroundService() {
        val r = report("emu10", "The connectedDevice foreground service while recording, with no USB device attached")
        waitPicture()
        clearMessage()
        tapDesc("Video")
        waitFor("recording") { rt.recording }
        Thread.sleep(1_500)
        @Suppress("DEPRECATION")
        val running = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getRunningServices(50)
            .filter { it.service.packageName == ctx.packageName }.map { "${it.service.shortClassName} foreground=${it.foreground}" }
        r.note("API ${Build.VERSION.SDK_INT}; services while recording: $running")
        r.note("record_service: ${logLines("record_service")}")
        tapDesc("Stop recording")
        savedStem()
        r.check("the recording still saves", true)
        r.finish()
    }
}
