package io.github.mazengomaa.heatblend.gallery

import android.os.Looper
import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.RenamingCaptureStore
import io.github.mazengomaa.heatblend.capture.captureMeta
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.RawVideoWriter
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.usb.RecordingLog
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The viewer's own coroutine: a Back while the capture is still opening closes what was
 * opened and logs no failure; a one-frame video's Play never sticks on Pause; a run of damaged frames is logged once
 * and its message clears on the next good frame. The test thread is the main thread: [waitUntil] runs its hand-offs.
 */
@RunWith(RobolectricTestRunner::class)
class ViewerModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val frame = TestFrames.raw("wall_01.bin")
    private val log = RecordingLog()
    private val scope = CoroutineScope(SupervisorJob())

    @After fun tearDown() = scope.cancel()

    private fun waitUntil(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for: $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    /** A raw-only video of [n] frames, 40 ms apart; the frames in [damaged] get a payload no inflater accepts. */
    private fun saveVideo(store: FileCaptureStore, n: Int, damaged: Set<Int> = emptySet()): CaptureItem {
        val stem = store.newStem(1_762_680_900_000L)
        val bytes = ByteArrayOutputStream()
        val w = RawVideoWriter(bytes)
        val starts = IntArray(n)
        for (i in 0 until n) {
            starts[i] = bytes.size()
            w.write(i * 40_000_000L, frame, highGain = true, ffc = false)
        }
        w.close()
        val data = bytes.toByteArray()
        for (i in damaged) data[starts[i] + 17] = 0xFF.toByte() // block type 3 (reserved): DataFormatException
        val target = store.openVideo(stem, raw = true)
        target.rawOut!!.write(data)
        val meta = captureMeta(
            kind = "video", stem = stem, timeMs = 1_762_680_900_000L, app = "test", gain = Gain.HIGH, settings = LiveSettings(),
            calibration = null, flattenB = null, orientation = Orientation.DEFAULT, tools = emptyList(), deltaPair = null,
            msSinceStreamStart = 1000, settling = false,
        ).copy(rawFile = stem + CapturePart.RAW_VIDEO.suffix, frames = n, durationMs = (n - 1) * 40L)
        target.finish(meta.toJson(), keepVideo = false, keepRaw = true)
        return store.list().single { it.stem == stem }
    }

    @Test fun backWhileOpeningClosesTheSourceAndLogsNoFailure() {
        val store = FileCaptureStore(tmp.root)
        val item = saveVideo(store, 3)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val m = ViewerModel(item, store, log, { emptyMap() }, { LiveSettings() }, scope) { s, i, c ->
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            val v = CaptureViewer.open(s, i, currentCalibration = c)
            // The viewer's file plus a marker, to see that the opened viewer is closed.
            CaptureViewer(v.meta, ShortArray(frame.size), true, null, Closeable { v.close(); closed.countDown() }, c)
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        m.close() // Back while the file is still opening
        release.countDown()
        assertTrue("the opened viewer was closed", closed.await(5, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(log.names().contains("viewer_open"))
        assertNull(m.error)
    }

    @Test fun aOneFrameVideoNeverSticksOnPause() {
        val store = FileCaptureStore(tmp.root)
        val m = ViewerModel(saveVideo(store, 1), store, log, { emptyMap() }, { LiveSettings() }, scope)
        waitUntil("picture") { m.hasPicture }
        m.togglePlay()
        waitUntil("settled") { log.names().contains("viewer_open") }
        Thread.sleep(50)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(m.playing)
        // A longer video still plays (the guard is only for one frame).
        val m2 = ViewerModel(saveVideo(store, 5), store, log, { emptyMap() }, { LiveSettings() }, scope)
        waitUntil("frames") { m2.frameCount == 5 && m2.hasPicture }
        m2.togglePlay()
        assertTrue(m2.playing)
        m.close(); m2.close()
    }

    /** M4: a raw video cut before its first whole frame says so; it has nothing to play. */
    @Test fun aVideoWithoutFramesShowsItsMessage() {
        val store = FileCaptureStore(tmp.root)
        val died = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val s = CoroutineScope(SupervisorJob() + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> died.set(e) })
        val m = ViewerModel(saveVideo(store, 0), store, log, { emptyMap() }, { LiveSettings() }, s)
        waitUntil("message") { m.error != null }
        m.togglePlay(); m.step(1); m.seek(3)
        Thread.sleep(100)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("the viewer's coroutine died: ${died.get()}", died.get())
        assertEquals("This video has no whole frame", m.error)
        assertFalse(m.playing)
        assertFalse(m.hasPicture)
        m.close()
        s.cancel()
    }

    @Test fun aRunOfDamagedFramesLogsOnceAndTheMessageClears() {
        val store = FileCaptureStore(tmp.root)
        val m = ViewerModel(saveVideo(store, 10, damaged = setOf(3, 4, 5, 8)), store, log, { emptyMap() }, { LiveSettings() }, scope)
        waitUntil("picture") { m.hasPicture && m.frameCount == 10 }
        fun errors() = log.events.count { it.first == "viewer_error" }
        m.seek(3)
        waitUntil("frame 4 damaged") { m.error == "Frame 4 is damaged" }
        m.step(1)
        waitUntil("frame 5 damaged") { m.error == "Frame 5 is damaged" }
        m.step(1)
        waitUntil("frame 6 damaged") { m.error == "Frame 6 is damaged" }
        assertEquals(1, errors()) // one run, one event
        assertEquals(3, log.events.first { it.first == "viewer_error" }.second["frame"])
        m.step(1) // frame 7 is whole: the message clears
        waitUntil("message cleared") { m.error == null && m.position == 6 }
        m.seek(8) // a new run is a new event
        waitUntil("frame 9 damaged") { m.error == "Frame 9 is damaged" }
        assertEquals(2, errors())
        m.close()
    }

    /** M5: the store renames a CSV whose name is taken; the message names the file as saved. */
    @Test fun csvMessageNamesRenamedFile() {
        val files = FileCaptureStore(tmp.root)
        val m = ViewerModel(saveVideo(files, 1), RenamingCaptureStore(files), log, { emptyMap() }, { LiveSettings() }, scope)
        waitUntil("picture") { m.hasPicture }
        fun exports() = log.events.filter { it.first == "csv_export" }
        m.exportCsv()
        waitUntil("first csv") { exports().size == 1 && m.csvMessage != null }
        val name = exports().single().second["name"] as String // a video frame: <stem>_frame1.csv
        assertTrue(name, name.startsWith(m.item.stem) && name.endsWith(".csv"))
        assertEquals("Saved Documents/HeatBlend/$name", m.csvMessage)
        m.exportCsv()
        val renamed = name.removeSuffix(".csv") + " (1).csv"
        waitUntil("second csv") { exports().size == 2 && m.csvMessage != "Saved Documents/HeatBlend/$name" }
        assertEquals("Saved Documents/HeatBlend/$renamed", m.csvMessage)
        assertEquals(renamed, exports().last().second["name"])
        m.close()
    }
}
