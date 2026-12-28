package io.github.mazengomaa.heatblend.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.RandomAccessSeekable
import io.github.mazengomaa.heatblend.core.RawVideoReader
import io.github.mazengomaa.heatblend.core.RawVideoWriter
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.log.AppLog
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Recorder's hand-off, writer thread and stops, with a fake encoder and a plain-file store. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class RecorderTest {
    private val dir: File = Files.createTempDirectory("rec").toFile()
    private val store = FileCaptureStore(dir)
    private val events: MutableList<Pair<String, Map<String, Any?>>> = Collections.synchronizedList(ArrayList())
    private val log = object : AppLog {
        override fun event(name: String, fields: Map<String, Any?>) { events += name to fields }
    }
    private val readings = Readings(0, 0, "h", 0, 0, "c", "m", "20.1 C", "35.7 C")
    private val settings = LiveSettings()
    private val pixels = IntArray(W * H) { 0xFF336699.toInt() }

    @After fun cleanUp() { dir.deleteRecursively(); startDir.deleteRecursively() }

    /**
     * Records the frame times it gets; [drawEvery] > 0 draws every n-th frame for
     * real; [failAt]: frame() throws at that frame and the file does not finish (end false); [endOk] false: the muxer
     * never stops cleanly; [failBegin]: begin throws after it "made" its encoder; [audioErr]: the microphone failed.
     */
    private class FakeSink(
        val drawEvery: Int = 0, val failAt: Int = -1, val endOk: Boolean = true,
        val failBegin: Boolean = false,
    ) : FrameSink {
        val times: MutableList<Long> = Collections.synchronizedList(ArrayList())
        @Volatile var began: IntArray? = null
        @Volatile var ended = false
        @Volatile var drawn: Bitmap? = null
        @Volatile var failed = false
        @Volatile var audioErr: String? = null
        @Volatile var onFrame: (() -> Unit)? = null
        @Volatile var stats: AudioStats? = null
        @Volatile var endThrows: Throwable? = null
        @Volatile override var bytes = 0L
        override val audioError: String? get() = audioErr
        override val audioStats: AudioStats? get() = stats

        override fun begin(w: Int, h: Int, fps: Int, audio: Boolean, target: VideoTarget) {
            began = intArrayOf(w, h, fps, if (audio) 1 else 0)
            if (failBegin) throw IllegalStateException("muxer refused the fd")
        }

        override fun frame(timeNs: Long, draw: (Canvas) -> Unit) {
            if (times.size == failAt) { failed = true; throw IllegalStateException("codec died") }
            times += timeNs
            if (drawEvery > 0 && times.size % drawEvery == 0) {
                val b = drawn ?: Bitmap.createBitmap(began!![0], began!![1], Bitmap.Config.ARGB_8888).also { drawn = it }
                draw(Canvas(b))
            }
            onFrame?.invoke()
        }

        override fun end(): Boolean { ended = true; endThrows?.let { throw it }; return endOk && !failed }
    }

    private val startDir: File = Files.createTempDirectory("starts").toFile()

    private fun recorder(sink: FakeSink, free: () -> Long = { 10L shl 30 }, nowNs: () -> Long = System::nanoTime) =
        Recorder(store, log, { sink }, freeBytes = free, nowNs = nowNs, startDir = startDir)

    private fun request(raw: Boolean = true, audio: Boolean = false, meta: CaptureMeta = CaptureMeta(kind = "video")) = RecordRequest(
        timeMs = 1_762_680_900_000L, orientation = Orientation(0, false), raw = raw, audio = audio, highGain = true,
        calibration = null, rangeLabel = "Normal", meta = meta,
    )

    private fun rawFrame(n: Int) = ShortArray(W * H) { ((n * 31 + it) and 0x7FFF).toShort() }

    /** Offers until the hand-off takes the frame (these tests want every frame, not drops). */
    private fun put(r: Recorder, timeNs: Long, raw: RawSource?) {
        while (!r.offer(timeNs, pixels, readings, settings, emptyList(), raw)) Thread.sleep(1)
    }

    private fun awaitStop(r: Recorder): RecordResult {
        val deadline = System.currentTimeMillis() + 10_000
        while (r.state.value != RecState.Idle) {
            assertTrue("recording did not stop", System.currentTimeMillis() < deadline)
            Thread.sleep(5)
        }
        return r.lastResult!!
    }

    @Test fun recordStopLogsHowMuchSoundWasWrittenAndLost() {
        val sink = FakeSink().apply { stats = AudioStats(writtenMs = 3_960, lostMs = 40) }
        val r = recorder(sink)
        r.start(request(raw = false, audio = true))
        for (i in 0 until 10) put(r, 1_000_000_000L + i * 40_000_000L, null)
        r.stop(Recorder.USER)
        awaitStop(r)
        val stop = events.last { it.first == "record_stop" }.second
        assertEquals(3_960L, stop["audioMs"])
        assertEquals(40L, stop["audioLostMs"])
    }

    /** 12:00:00.000 on 2026-11-09 in the default zone (the code formats in the default zone too). */
    private fun noonMs() = java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.NOVEMBER, 9, 12, 0, 0) }.timeInMillis

    private fun clock(ms: Long) = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(ms))

    private fun clockRequest(tapElapsedNs: Long) = RecordRequest(
        timeMs = noonMs(), orientation = Orientation(0, false), raw = false, audio = false, highGain = true,
        calibration = null, rangeLabel = "Normal", meta = CaptureMeta(kind = "video"), tapElapsedNs = tapElapsedNs,
    )

    @Test fun footerAndSidecarUseFirstFrameTime() {
        val tap = 1_000_000_000L // elapsedRealtime at the tap (0 means unknown)
        val first = tap + 800_000_000L // the first frame arrives 800 ms after the tap
        val req = clockRequest(tap)
        assertEquals("12:00:00", clock(Recorder.footerWallMs(req, first, first)))
        assertEquals("12:00:02", clock(Recorder.footerWallMs(req, first, first + 1_300_000_000L)))
        val r = recorder(FakeSink())
        val stem = r.start(req)
        put(r, first, null)
        r.stop(Recorder.USER)
        awaitStop(r)
        val iso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", java.util.Locale.US)
        assertEquals(iso.format(java.util.Date(noonMs() + 800)), parseCaptureMeta(File(dir, "$stem.json").readText()).timeIso)
    }

    @Test fun zeroTapElapsedKeepsTapTime() {
        val req = clockRequest(0)
        assertEquals("12:00:00", clock(Recorder.footerWallMs(req, 5_000_000_000L, 5_000_000_000L)))
        assertEquals("12:00:01", clock(Recorder.footerWallMs(req, 5_000_000_000L, 6_300_000_000L)))
        val r = recorder(FakeSink())
        val stem = r.start(req)
        put(r, 5_000_000_000L, null)
        r.stop(Recorder.USER)
        awaitStop(r)
        // The sidecar keeps what the caller put in the meta (here nothing).
        assertEquals("", parseCaptureMeta(File(dir, "$stem.json").readText()).timeIso)
    }

    @Test fun recordStopWithoutMicHasNoSoundFields() {
        val sink = FakeSink()
        val r = recorder(sink)
        r.start(request(raw = false, audio = false))
        put(r, 1_000_000_000L, null)
        r.stop(Recorder.USER)
        awaitStop(r)
        val stop = events.last { it.first == "record_stop" }.second
        assertFalse(stop.containsKey("audioMs"))
    }

    @Test fun hundredFramesInComeOutInOrderWithIncreasingTimes() {
        val sink = FakeSink(drawEvery = 25)
        val r = recorder(sink)
        val stem = r.start(request(raw = false))
        for (i in 0 until 100) put(r, 1_000_000_000L + i * 40_000_000L, null)
        r.stop(Recorder.USER)
        val res = awaitStop(r)
        assertEquals((0 until 100).map { 1_000_000_000L + it * 40_000_000L }, sink.times.toList())
        assertEquals(Recorder.USER, res.reason)
        assertTrue(res.ok)
        assertEquals(100, res.frames) // (put retries a frame the hand-off had no slot for: those count as dropped)
        assertEquals(99 * 40L, res.durationMs)
        assertTrue(sink.ended)
        val composer = CaptureComposer()
        val (w, h) = composer.videoSize(Orientation(0, false))
        assertArrayEquals(intArrayOf(w, h, 25, 0), sink.began)
        val meta = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertEquals("video", meta.kind)
        assertEquals(stem, meta.stem)
        assertEquals(100, meta.frames)
        assertEquals(99 * 40L, meta.durationMs)
        assertEquals("$stem.mp4", meta.videoFile)
        assertEquals(null, meta.rawFile)
        assertFalse(File(dir, "$stem.trv").exists())
        assertTrue(events.any { it.first == "record_start" && it.second["stem"] == stem && it.second["raw"] == false && it.second["w"] == w })
        assertTrue(events.any { it.first == "record_stop" && it.second["reason"] == "user" && it.second["frames"] == 100 && it.second["ok"] == true })
        // composeInto drew the picture on the writer thread (a picture pixel, not the footer or black).
        val drawn = sink.drawn!!
        assertNotEquals(0, drawn.getPixel(w / 2, 10))
    }

    @Test fun aSlowSinkDropsAndCountsButNeverBlocksTheCaller() {
        val sinkGoesOn = CountDownLatch(1)
        val sink = FakeSink().apply { onFrame = { sinkGoesOn.await() } } // stuck in its first frame
        val r = recorder(sink)
        r.start(request(raw = false))
        val accepted = AtomicInteger()
        val caller = Thread {
            for (i in 0 until 100) {
                if (r.offer(i * 1_000_000L, pixels, readings, settings, emptyList(), null)) accepted.incrementAndGet()
            }
        }.also { it.start() }
        caller.join(30_000)
        val blocked = caller.isAlive
        sinkGoesOn.countDown()
        assertFalse("an offer waited for the sink", blocked)
        r.stop(Recorder.USER)
        val res = awaitStop(r)
        assertTrue("nothing dropped", res.dropped > 0)
        assertEquals(100, res.frames + res.dropped)
        assertEquals(accepted.get(), res.frames)
        assertEquals(res.frames, sink.times.size)
    }

    @Test fun rawFileReadsBackTheExactFrames() {
        val r = recorder(FakeSink())
        val stem = r.start(request(raw = true))
        val frames = (0 until 10).map { rawFrame(it) }
        for (i in frames.indices) put(r, 5_000_000_000L + i * 40_000_000L, RawSource { dest -> frames[i].copyInto(dest); true })
        // A frozen picture: handed again for the video, never written as raw.
        put(r, 5_000_000_000L + 10 * 40_000_000L, null)
        r.stop(Recorder.USER)
        val res = awaitStop(r)
        assertTrue(res.ok)
        assertEquals(11, res.frames)
        RandomAccessFile(File(dir, "$stem.trv"), "r").use { f ->
            val reader = RawVideoReader(RandomAccessSeekable(f))
            assertEquals(10, reader.frameCount)
            val out = ShortArray(W * H)
            for (i in frames.indices) {
                reader.read(i, out)
                assertArrayEquals("frame $i", frames[i], out)
                assertEquals(i * 40_000_000L, reader.timeNs(i)) // since the recording's first frame
            }
            reader.close()
        }
        assertEquals("$stem.trv", parseCaptureMeta(File(dir, "$stem.json").readText()).rawFile)
    }

    @Test fun rawFlagsFollowTheGainOfEachFrame() {
        val r = recorder(FakeSink())
        val stem = r.start(request(raw = true)) // starts in HIGH gain
        put(r, 0, RawSource { rawFrame(0).copyInto(it); true }) // the request's gain
        while (!r.offer(40_000_000L, pixels, readings, settings, emptyList(), RawSource { rawFrame(1).copyInto(it); true }, highGain = false)) Thread.sleep(1)
        while (!r.offer(80_000_000L, pixels, readings, settings, emptyList(), RawSource { rawFrame(2).copyInto(it); true }, highGain = true)) Thread.sleep(1)
        r.stop(Recorder.USER)
        assertTrue(awaitStop(r).ok)
        RandomAccessFile(File(dir, "$stem.trv"), "r").use { f ->
            val reader = RawVideoReader(RandomAccessSeekable(f))
            val out = ShortArray(W * H)
            assertEquals(listOf(1, 0, 1), (0 until 3).map { reader.read(it, out) and 1 })
            reader.close()
        }
    }

    @Test fun footerCalibrationFollowsTheGainOfEachFrame() {
        val high = io.github.mazengomaa.heatblend.core.SavedCalibration(io.github.mazengomaa.heatblend.core.Correction(1.0, 1.0), 122, 298, emptyList(), 0)
        val low = io.github.mazengomaa.heatblend.core.SavedCalibration(io.github.mazengomaa.heatblend.core.Correction(-2.0, 1.0), 122, 298, emptyList(), 0)
        val req = RecordRequest(
            timeMs = 0, orientation = Orientation(0, false), raw = false, audio = false, highGain = true, calibration = high,
            rangeLabel = "Normal", meta = CaptureMeta(kind = "video"),
            calibrations = mapOf(io.github.mazengomaa.heatblend.core.Gain.HIGH to high, io.github.mazengomaa.heatblend.core.Gain.LOW to low),
        )
        assertEquals(high, req.calibrationFor(highGain = true))
        assertEquals(low, req.calibrationFor(highGain = false))
        val noLow = RecordRequest(
            timeMs = 0, orientation = Orientation(0, false), raw = false, audio = false, highGain = true, calibration = high,
            rangeLabel = "Normal", meta = CaptureMeta(kind = "video"),
        )
        assertEquals(null, noLow.calibrationFor(highGain = false)) // no LOW calibration saved: no badge after a switch
    }

    @Test fun changesDuringTheRecordingAreNamedOnceInTheSidecar() {
        val r = recorder(FakeSink())
        r.noteChange("calibration") // nothing records: nothing to note
        val stem = r.start(request(raw = true))
        put(r, 0, RawSource { rawFrame(0).copyInto(it); true })
        r.noteChange("emissivity"); r.noteChange("calibration"); r.noteChange("emissivity")
        r.stop(Recorder.USER)
        awaitStop(r)
        assertEquals(listOf("emissivity", "calibration"), parseCaptureMeta(File(dir, "$stem.json").readText()).changedDuring)
        val second = r.start(request(raw = true))
        put(r, 0, RawSource { rawFrame(0).copyInto(it); true })
        r.stop(Recorder.USER)
        awaitStop(r)
        assertEquals(emptyList<String>(), parseCaptureMeta(File(dir, "$second.json").readText()).changedDuring)
    }

    @Test fun unplugEndsWithReasonUnplugged() {
        val r = recorder(FakeSink())
        val stem = r.start(request(raw = true))
        for (i in 0 until 5) put(r, i * 40_000_000L, RawSource { rawFrame(i).copyInto(it); true })
        r.stop(Recorder.UNPLUGGED)
        val res = awaitStop(r)
        assertEquals("unplugged", res.reason)
        assertTrue(res.ok) // the file is finished cleanly
        assertEquals(5, res.frames)
        assertTrue(File(dir, "$stem.json").exists())
        assertFalse(r.offer(0, pixels, readings, settings, emptyList(), null)) // nothing is taken after the stop
    }

    @Test fun lowSpaceEndsWithLowSpace() {
        val free = AtomicLong(1L shl 33)
        val r = recorder(FakeSink(), free = { free.get() })
        r.start(request(raw = false))
        put(r, 0, null)
        free.set(299L * 1024 * 1024)
        val res = awaitStop(r)
        assertEquals("low_space", res.reason)
        assertTrue(res.ok)
        assertTrue(events.any { it.first == "record_stop" && it.second["reason"] == "low_space" })
    }

    /** M7: Android 10's muxer breaks at 4 GB, so the recording ends whole before it. */
    @Test fun theRecordingEndsBeforeTheMp4Reaches4Gb() {
        val sink = FakeSink()
        val r = recorder(sink)
        r.start(request(raw = false))
        put(r, 0, null)
        sink.bytes = 3_899_999_999L
        Thread.sleep(1_200) // a turn of the second passes
        assertTrue(r.isRecording)
        sink.bytes = 3_900_000_000L
        val res = awaitStop(r)
        assertEquals("size_limit", res.reason)
        assertTrue(res.ok)
    }

    /** An Error (out of memory) in the writer ends the recording like any other failure; the recorder is free again. */
    @Test fun anErrorInTheWriterKeepsTheFilesAndGoesIdle() {
        val sink = FakeSink()
        val r = recorder(sink)
        r.start(request(raw = true))
        put(r, 0, RawSource { rawFrame(0).copyInto(it); true })
        while (sink.times.isEmpty()) Thread.sleep(1) // the first frame is whole
        Thread.sleep(50)
        sink.onFrame = { throw OutOfMemoryError("test") }
        put(r, 40_000_000L, RawSource { rawFrame(1).copyInto(it); true })
        val res = awaitStop(r)
        assertEquals("internal", res.reason)
        assertTrue(res.videoKept); assertTrue(res.rawKept); assertFalse(res.ok)
        sink.onFrame = null
        r.start(request(raw = false))
        put(r, 0, null)
        r.stop(Recorder.USER)
        assertTrue(awaitStop(r).ok)
    }

    @Test fun anErrorWhileFinishingStillGoesIdle() {
        val sink = FakeSink().apply { endThrows = OutOfMemoryError("test") }
        val r = recorder(sink)
        r.start(request(raw = true))
        put(r, 0, RawSource { rawFrame(0).copyInto(it); true })
        r.stop(Recorder.USER)
        val res = awaitStop(r)
        assertFalse(res.videoKept); assertTrue("the raw frames are whole", res.rawKept)
        assertFalse(r.isRecording)
    }

    @Test fun startIsRefusedBelowTheFreeSpaceLimit() {
        val r = recorder(FakeSink(), free = { 100L * 1024 * 1024 })
        val e = runCatching { r.start(request()) }.exceptionOrNull()
        assertTrue(e.toString(), e is NotEnoughSpaceException)
        assertEquals(RecState.Idle, r.state.value)
        assertEquals(0, dir.listFiles()!!.size)
    }

    /** Offers frames 0 until [n] with raw, each until taken or the recorder stopped taking frames (after an error). */
    private fun putUntilStopped(r: Recorder, n: Int) {
        for (i in 0 until n) {
            while (!r.offer(i * 40_000_000L, pixels, readings, settings, emptyList(), RawSource { rawFrame(i).copyInto(it); true }) && r.isRecording) {
                Thread.sleep(1)
            }
        }
    }

    @Test fun anEncoderErrorKeepsTheWholeRawFrames() {
        val r = recorder(FakeSink(failAt = 3))
        val stem = r.start(request(raw = true))
        putUntilStopped(r, 10)
        val res = awaitStop(r)
        assertEquals("encoder_error", res.reason)
        assertFalse(res.ok)
        assertFalse(res.videoKept)
        assertTrue(res.rawKept)
        assertFalse(File(dir, "$stem.mp4").exists()) // the MP4 did not finish: deleted
        // The raw frame of the failing frame was written before the encoder threw: 4 whole frames.
        val n = RandomAccessFile(File(dir, "$stem.trv"), "r").use { f -> RawVideoReader(RandomAccessSeekable(f)).frameCount }
        assertEquals(4, n)
        val meta = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertFalse(meta.ok)
        assertEquals("encoder_error", meta.error)
        assertEquals(null, meta.videoFile)
        assertEquals("$stem.trv", meta.rawFile)
        assertEquals(4, meta.frames)
        assertEquals("video", store.list().single().kind)
        assertTrue(events.any { it.first == "record_stop" && it.second["video"] == false && it.second["raw"] == true })
    }

    /** The encoder died, but the MP4 up to there is whole. */
    @Test fun aPlayableMp4SurvivesAnEncoderError() {
        assertTrue("muxer stopped, samples in it", mp4Playable(muxerStarted = true, muxerStopOk = true, videoSamples = 1))
        assertFalse(mp4Playable(muxerStarted = true, muxerStopOk = true, videoSamples = 0))
        assertFalse(mp4Playable(muxerStarted = true, muxerStopOk = false, videoSamples = 9))
        assertFalse(mp4Playable(muxerStarted = false, muxerStopOk = false, videoSamples = 0))
    }

    @Test fun aMuxerThatNeverStopsCleanlyKeepsTheRawFile() {
        val r = recorder(FakeSink(endOk = false))
        val stem = r.start(request(raw = true))
        putUntilStopped(r, 3)
        r.stop(Recorder.USER)
        val res = awaitStop(r)
        assertFalse(res.ok); assertFalse(res.videoKept); assertTrue(res.rawKept)
        assertFalse(File(dir, "$stem.mp4").exists())
        assertTrue(File(dir, "$stem.trv").exists())
        assertEquals("encoder_error", parseCaptureMeta(File(dir, "$stem.json").readText()).error)
    }

    /**
     * L1: an exception the writer does not expect (here its clock throws on its 3rd call, counted from the first frame
     * written, so the frame is in) still ends the recording: `record_error` internal, the whole parts and sidecar kept.
     */
    @Test fun writerSurvivesUnexpectedException() {
        val sink = FakeSink()
        val calls = java.util.concurrent.atomic.AtomicInteger(-1) // -1: not armed until a frame is written
        sink.onFrame = { calls.compareAndSet(-1, 0) }
        val r = recorder(sink, nowNs = {
            if (calls.get() >= 0 && calls.incrementAndGet() == 3) throw IllegalStateException("clock broke")
            System.nanoTime()
        })
        val stem = r.start(request(raw = true))
        put(r, 0, RawSource { rawFrame(0).copyInto(it); true })
        val res = awaitStop(r)
        assertEquals("internal", res.reason)
        assertFalse(res.ok)
        assertTrue(sink.ended)
        assertTrue(res.videoKept)
        assertTrue(res.rawKept)
        val meta = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertEquals("internal", meta.error)
        assertFalse(meta.ok)
        assertEquals(1, meta.frames)
        val err = events.single { it.first == "record_error" }.second
        assertEquals("internal", err["reason"])
        assertTrue(err["error"].toString(), err["error"].toString().contains("clock broke"))
    }

    @Test fun anErrorWithNothingWholeLeavesNothing() {
        val r = recorder(FakeSink(failAt = 0))
        val stem = r.start(request(raw = false))
        putUntilStopped(r, 3)
        val res = awaitStop(r)
        assertEquals("encoder_error", res.reason)
        assertFalse(res.ok); assertFalse(res.videoKept); assertFalse(res.rawKept)
        assertFalse(File(dir, "$stem.mp4").exists())
        assertFalse(File(dir, "$stem.json").exists())
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun aBeginThatFailsPartWayIsEndedAndLeavesNothing() {
        val sink = FakeSink(failBegin = true)
        val r = recorder(sink)
        val e = runCatching { r.start(request(raw = true)) }.exceptionOrNull()
        assertTrue(e.toString(), e is IllegalStateException)
        assertTrue("the sink was told to release what it made", sink.ended)
        assertEquals(RecState.Idle, r.state.value)
        assertFalse(r.isRecording)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun aFailedMicrophoneRecordsOnWithoutSound() {
        val clock = AtomicLong(0)
        val sink = FakeSink()
        val r = recorder(sink, nowNs = clock::get)
        val stem = r.start(request(raw = false, audio = true))
        put(r, 0, null)
        sink.audioErr = "java.lang.IllegalStateException: microphone not available"
        put(r, 40_000_000L, null)
        r.stop(Recorder.USER)
        val res = awaitStop(r)
        assertTrue(res.ok) // the video is fine
        assertEquals(2, res.frames)
        assertFalse(parseCaptureMeta(File(dir, "$stem.json").readText()).audio)
        assertEquals(1, events.count { it.first == "record_audio_failed" && it.second["stem"] == stem })
    }

    @Test fun statsAreLoggedOnceASecondWhileRecording() {
        val clock = AtomicLong(0)
        val sink = FakeSink()
        val r = recorder(sink, nowNs = clock::get)
        r.start(request(raw = true))
        // The writer's clock passes 1.5 s right after it has written the first frame: one tick, with that frame counted.
        sink.onFrame = { clock.set(1_500_000_000L) }
        put(r, 0, RawSource { rawFrame(0).copyInto(it); true })
        val deadline = System.currentTimeMillis() + 10_000
        while (events.none { it.first == "record_stats" }) {
            assertTrue("no stats", System.currentTimeMillis() < deadline)
            Thread.sleep(5)
        }
        r.stop(Recorder.USER)
        awaitStop(r)
        val stats = events.filter { it.first == "record_stats" }
        assertEquals(1, stats.size) // the clock stood still after: no second one
        assertEquals(1, stats[0].second["frames"])
        assertEquals(0, stats[0].second["dropped"])
        assertTrue((stats[0].second["rawBytes"] as Long) > 16)
        val s = r.lastResult!!
        assertTrue(s.ok)
    }

    /** Writes a `.trv` as a recording killed mid-way leaves it: [n] whole frames, then half a record. */
    private fun cutShortRaw(stem: String, n: Int) {
        val f = File(dir, "$stem.trv")
        f.outputStream().use { out ->
            val w = RawVideoWriter(out)
            for (i in 0 until n) w.write(i * 40_000_000L, rawFrame(i), highGain = true, ffc = false)
            out.write(byteArrayOf('F'.code.toByte(), 'R'.code.toByte(), 'M'.code.toByte())) // the record the kill cut
        }
    }

    @Test fun recoveryPublishesTheWholeRawFramesAndDeletesTheMp4() {
        val cut = "HeatBlend_20261109_101500"
        File(dir, "$cut.mp4").writeBytes(ByteArray(100)) // no moov: never plays
        cutShortRaw(cut, 5)
        val empty = "HeatBlend_20261109_101600"
        File(dir, "$empty.mp4").writeBytes(ByteArray(10))
        cutShortRaw(empty, 0)
        val r = recorder(FakeSink())
        val out = r.recoverLeftovers()
        assertEquals(setOf(RecoveredCapture(cut, 5, true), RecoveredCapture(empty, 0, true)), out.toSet())
        assertEquals(listOf("$cut.json", "$cut.trv"), dir.list()!!.sorted())
        val meta = parseCaptureMeta(File(dir, "$cut.json").readText())
        assertEquals("video", meta.kind)
        assertTrue(meta.recovered)
        assertFalse(meta.ok)
        assertEquals(5, meta.frames)
        assertEquals(4 * 40L, meta.durationMs)
        assertEquals("$cut.trv", meta.rawFile)
        assertEquals(null, meta.videoFile)
        val item = store.list().single()
        assertEquals("video", item.kind); assertTrue(item.hasRaw)
        assertTrue(events.any { it.first == "capture_recovered" && it.second["stem"] == cut && it.second["frames"] == 5 && it.second["mp4Deleted"] == true })
        assertTrue(r.recoverLeftovers().isEmpty()) // settled once
    }

    /** The settings file cannot be written: the files stay and the result says what is missing. */
    @Test fun aFailedSidecarKeepsTheFilesAndIsReported() {
        val r = recorder(FakeSink())
        val stem = r.start(request(raw = true))
        File(dir, "$stem.json").mkdir() // the sidecar write fails
        put(r, 0, RawSource { rawFrame(0).copyInto(it); true })
        r.stop(Recorder.USER)
        val res = awaitStop(r)
        assertTrue(File(dir, "$stem.mp4").exists())
        assertTrue(File(dir, "$stem.trv").exists())
        assertTrue(res.videoKept); assertTrue(res.rawKept)
        assertFalse(res.ok); assertFalse(res.sidecarKept)
        assertTrue(events.any { it.first == "record_error" && it.second["reason"] == "sidecar" })
        assertTrue("the settings wait for the recovery", File(startDir, "$stem.json").exists())
    }

    private val startMeta = CaptureMeta(
        kind = "video", app = "0.9", emissivity = 0.65, timeIso = "2026-11-09T10:15:00.000+01:00", audio = true,
        gain = io.github.mazengomaa.heatblend.core.Gain.LOW,
    )

    /** Changes the emissivity during [r]'s recording and waits until its start file says so (by its size: it is not opened). */
    private fun saveChange(r: Recorder, stem: String, clock: AtomicLong) {
        val f = File(startDir, "$stem.json")
        val before = f.length()
        r.noteChange("emissivity")
        clock.set(1_500_000_000L) // the writer's next turn of the second saves the change
        val deadline = System.currentTimeMillis() + 10_000
        while (f.length() <= before) {
            assertTrue("change not saved", System.currentTimeMillis() < deadline)
            Thread.sleep(5)
        }
    }

    /** A crash while the change is saved must find the old file whole: it is replaced, never rewritten (a link to it keeps its text). */
    @Test fun savingAChangeNeverTouchesTheOldStartFile() {
        val clock = AtomicLong(0)
        val r = recorder(FakeSink(), nowNs = clock::get)
        val stem = r.start(request(raw = true, meta = startMeta))
        val f = File(startDir, "$stem.json")
        val old = f.readText()
        val link = Files.createLink(File(dir, "old.json").toPath(), f.toPath()).toFile()
        saveChange(r, stem, clock)
        assertEquals(old, link.readText())
        assertEquals(listOf("emissivity"), parseCaptureMeta(f.readText()).changedDuring)
        assertEquals("nothing else left there", listOf(f.name), startDir.list()!!.toList())
        r.stop(Recorder.USER)
        awaitStop(r)
    }

    /** The app is killed while recording: the recovered capture has the settings of its start and what changed since. */
    @Test fun aRecoveredRecordingHasItsStartSettings() {
        val clock = AtomicLong(0)
        val killed = recorder(FakeSink(), nowNs = clock::get)
        val stem = killed.start(request(raw = true, meta = startMeta))
        saveChange(killed, stem, clock)
        // The kill: the next process finds these files and no recording in progress.
        val copy = Files.createTempDirectory("rec2").toFile()
        val starts = Files.createTempDirectory("starts2").toFile()
        startDir.copyRecursively(starts, overwrite = true)
        File(copy, "$stem.mp4").writeBytes(ByteArray(10))
        cutShortRaw(stem, 3)
        File(dir, "$stem.trv").copyTo(File(copy, "$stem.trv"))
        val next = Recorder(FileCaptureStore(copy), log, { FakeSink() }, startDir = starts)
        assertEquals(1, next.recoverLeftovers().size)
        val meta = parseCaptureMeta(File(copy, "$stem.json").readText())
        assertEquals(0.65, meta.emissivity, 0.0)
        assertEquals(io.github.mazengomaa.heatblend.core.Gain.LOW, meta.gain)
        assertEquals(startMeta.timeIso, meta.timeIso)
        assertEquals(listOf("emissivity"), meta.changedDuring)
        assertTrue(meta.recovered); assertFalse(meta.ok); assertFalse(meta.settingsUnknown)
        assertEquals(3, meta.frames); assertFalse(meta.audio)
        assertEquals("$stem.trv", meta.rawFile); assertEquals(null, meta.videoFile)
        assertEquals("settled: nothing left to keep", 0, starts.list()!!.size)
        killed.stop(Recorder.USER)
        awaitStop(killed)
        copy.deleteRecursively(); starts.deleteRecursively()
    }

    @Test fun aFinishedRecordingLeavesNoStartFile() {
        val r = recorder(FakeSink())
        val stem = r.start(request(raw = false, meta = startMeta))
        assertTrue(File(startDir, "$stem.json").exists())
        put(r, 0, null)
        r.stop(Recorder.USER)
        awaitStop(r)
        assertEquals(0, startDir.list()!!.size)
    }

    @Test fun aRecoveredRecordingWithoutAStartFileSaysItsSettingsAreUnknown() {
        cutShortRaw("HeatBlend_20261109_101500", 2)
        recorder(FakeSink()).recoverLeftovers()
        assertTrue(parseCaptureMeta(File(dir, "HeatBlend_20261109_101500.json").readText()).settingsUnknown)
        assertFalse(CaptureMeta(kind = "video", app = "0.9").settingsUnknown)
    }

    /** The new start file on its way to replace the old one: kept for the recording in progress, removed when a crash left it. */
    @Test fun recoveryKeepsOnlyTheUnfinishedStartFileOfTheRecordingInProgress() {
        val r = recorder(FakeSink())
        val stem = r.start(request(raw = true, meta = startMeta))
        val busy = File(startDir, "$stem.json.tmp").apply { writeText("{") }
        val dead = File(startDir, "HeatBlend_20261109_101500.json.tmp").apply { writeText("{") }
        r.recoverLeftovers()
        assertTrue(busy.exists()); assertFalse(dead.exists())
        r.stop(Recorder.USER)
        awaitStop(r)
    }

    @Test fun recoveryNeverTouchesTheRecordingInProgress() {
        val r = recorder(FakeSink())
        val stem = r.start(request(raw = true))
        put(r, 0, RawSource { rawFrame(0).copyInto(it); true })
        assertTrue(r.recoverLeftovers().isEmpty())
        r.stop(Recorder.USER)
        assertTrue(awaitStop(r).ok)
        assertTrue(File(dir, "$stem.mp4").exists())
    }
}
