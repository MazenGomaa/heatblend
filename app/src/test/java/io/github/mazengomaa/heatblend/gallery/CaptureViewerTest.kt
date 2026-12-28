package io.github.mazengomaa.heatblend.gallery

import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.captureMeta
import io.github.mazengomaa.heatblend.capture.isDamaged
import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.RawVideoWriter
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.core.flatOffsets
import io.github.mazengomaa.heatblend.core.writeRawPhoto
import io.github.mazengomaa.heatblend.live.LiveRenderer
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.live.RenderConfig
import io.github.mazengomaa.heatblend.live.ToolList
import io.github.mazengomaa.heatblend.live.buildReadings
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Re-measuring saved captures: a photo re-rendered with its saved settings reads exactly as at capture;
 * display options never change a reading; calibration "none" and flatten off remove the saved corrections; a raw video
 * plays its frames in order and seeks exactly. Robolectric only for the file store's Uris.
 */
@RunWith(RobolectricTestRunner::class)
class CaptureViewerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val t0 = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse("20261109_101500")!!.time
    private val frame = TestFrames.raw("wall_01.bin")
    private val cal = SavedCalibration(Correction(1.5, 1.02), 122, 9500, listOf(30.0 to 31.5, 60.0 to 62.7), 1L)
    private val flattenB = 0.8
    private val tools: ToolList = listOf(Shape.Spot(128, 96), Shape.Box(170, 110, 230, 160), Shape.Line(20, 30, 120, 60))
        .fold(ToolList()) { l, s -> l.add(s)!! }.withDelta(1 to 2)
    private val settings = LiveSettings(palette = PaletteId.RAINBOW, unit = TempUnit.C, rangeMode = RangeMode.Auto)

    /** What the live view showed: the frame through a fresh renderer with the calibration, flatten and tools. */
    private fun liveReadings(raw: ShortArray, correction: Correction?, flatB: Double?, palette: PaletteId = settings.palette): Pair<Readings, IntArray> {
        val cfg = RenderConfig(
            palette = palette, rangeMode = RangeMode.Auto, scale = TempScale(Gain.HIGH, TempUnit.C, correction ?: Correction()),
            flatOffsets = flatB?.let { flatOffsets(it) }, flattenB = flatB, tools = tools.tools,
        )
        val r = LiveRenderer(raw, { false }, { true }, config = { cfg })
        r.renderFrame()
        return buildReadings(r, cfg, null, null, tools.deltaPair, withProfile = true) to r.pixels.copyOf()
    }

    private fun savePhoto(store: FileCaptureStore): CaptureItem {
        val stem = store.newStem(t0)
        val raw = ByteArrayOutputStream().also { writeRawPhoto(it, frame, highGain = true, ffc = false) }.toByteArray()
        val meta = captureMeta(
            kind = "photo", stem = stem, timeMs = t0, app = "test", gain = Gain.HIGH, settings = settings, calibration = cal,
            flattenB = flattenB, orientation = Orientation.DEFAULT, tools = tools.tools, deltaPair = tools.deltaPair,
            msSinceStreamStart = 1000, settling = false,
        ).copy(rawFile = stem + CapturePart.RAW.suffix, renderedFile = stem + CapturePart.RENDERED.suffix)
        store.savePhoto(stem, byteArrayOf(0), raw, meta.toJson(), null)
        return store.list().single { it.stem == stem }
    }

    private fun assertSameReadings(expected: Readings, actual: Readings?) {
        assertNotNull(actual)
        assertEquals(expected.copy(profile = null), actual!!.copy(profile = null))
        assertArrayEquals(expected.profile, actual.profile)
    }

    /** Everything a reading is: markers, tool rows, Δ; not the colour range (a display choice). */
    private fun readingsOnly(r: Readings) = r.copy(loText = "", hiText = "", lockRange = null, profile = null)

    /** Recovered with no settings: the CSV must not state the defaults as what was set. */
    @Test fun csvOfACaptureWithUnknownSettingsSaysSo() {
        val store = FileCaptureStore(tmp.root)
        val stem = store.newStem(t0)
        val target = store.openVideo(stem, raw = true)
        RawVideoWriter(target.rawOut!!).also { it.write(0L, frame, highGain = true, ffc = false) }.close()
        val meta = io.github.mazengomaa.heatblend.core.CaptureMeta(kind = "video", stem = stem, ok = false, error = "cut_short", recovered = true)
        target.finish(meta.toJson(), keepVideo = false, keepRaw = true)
        val v = CaptureViewer.open(store, store.list().single()) { null }
        val text = v.csv(stem, ViewerOptions.of(v.meta), savedTools(v.meta)).text
        assertTrue(text, text.contains("settings unknown"))
        assertFalse(text, text.contains("0.95"))
        assertTrue("the range is in the frame itself", text.contains("gain HIGH"))
        v.close()
    }

    /** The picture filters never touch a reading, so a CSV of readings has nothing to say about them. */
    @Test fun csvDoesNotMentionPictureFilters() {
        val store = FileCaptureStore(tmp.root)
        fun csv(changed: List<String>): String {
            val stem = store.newStem(t0)
            val target = store.openVideo(stem, raw = true)
            RawVideoWriter(target.rawOut!!).also { it.write(0L, frame, highGain = true, ffc = false) }.close()
            val meta = io.github.mazengomaa.heatblend.core.CaptureMeta(kind = "video", stem = stem, app = "test", changedDuring = changed)
            target.finish(meta.toJson(), keepVideo = false, keepRaw = true)
            val v = CaptureViewer.open(store, store.list().single { it.stem == stem }) { null }
            return v.use { it.csv(stem, ViewerOptions.of(it.meta), savedTools(it.meta)).text }
        }
        val both = csv(listOf("noise filter", "emissivity"))
        assertTrue(both, both.contains(" emissivity changed during the recording"))
        assertFalse(both, both.contains("noise filter"))
        assertFalse(csv(listOf("noise filter", "detail boost")).contains("changed during"))
    }

    @Test fun csvOfAPhotoUsesTheChipsChoices() {
        val store = FileCaptureStore(tmp.root)
        val item = savePhoto(store)
        val v = CaptureViewer.open(store, item) { null }
        val o = ViewerOptions.of(v.meta)
        val f = v.csv(item.stem, o, savedTools(v.meta))
        assertEquals(item.stem + ".csv", f.name)
        val lines = f.text.trimEnd().lines()
        val data = lines.filterNot { it.startsWith("#") }
        assertEquals(io.github.mazengomaa.heatblend.core.H, data.size)
        assertTrue(lines[1].contains("calibration as saved, flatten on"))
        assertFalse(f.text.contains("changed during"))
        // As saved: the same numbers frameCsv gives with the saved calibration and flatten.
        val expected = io.github.mazengomaa.heatblend.core.frameCsv(
            frame, flatOffsets(flattenB), TempScale(Gain.HIGH, TempUnit.C, cal.correction), emptyList(),
        ).trimEnd().lines()
        assertEquals(expected, data)
        // °F and no calibration: the chips' choices.
        val noCal = v.csv(item.stem, o.copy(unit = TempUnit.F, cal = CalChoice.NONE, flatten = false), savedTools(v.meta))
        assertEquals(
            io.github.mazengomaa.heatblend.core.frameCsv(frame, null, TempScale(Gain.HIGH, TempUnit.F), emptyList()).trimEnd().lines(),
            noCal.text.trimEnd().lines().filterNot { it.startsWith("#") },
        )
        v.close()
    }

    @Test fun savedPhotoReadsAsAtCapture() {
        val store = FileCaptureStore(tmp.root)
        val v = CaptureViewer.open(store, savePhoto(store)) { null }
        val o = ViewerOptions.of(v.meta)
        assertEquals(PaletteId.RAINBOW, o.palette)
        assertEquals(CalChoice.AS_SAVED, o.cal)
        assertTrue(o.flatten)
        val (expected, pixels) = liveReadings(frame, cal.correction, flattenB)
        assertSameReadings(expected, v.render(o, savedTools(v.meta)))
        assertArrayEquals(pixels, v.pixels) // the same picture too
        assertEquals(3, expected.toolRows.size)
        assertNotNull(expected.deltaText)
    }

    @Test fun displayOptionsNeverChangeAReading() {
        val store = FileCaptureStore(tmp.root)
        val v = CaptureViewer.open(store, savePhoto(store)) { null }
        val o = ViewerOptions.of(v.meta)
        val t = savedTools(v.meta)
        val base = v.render(o, t)!!
        val basePixels = v.pixels.copyOf()
        for (p in PaletteId.entries) assertSameReadings(base, v.render(o.copy(palette = p), t))
        assertFalse(basePixels.contentEquals(v.render(o.copy(palette = PaletteId.ARCTIC), t).let { v.pixels }))
        val locked = v.render(o.copy(rangeMode = RangeMode.Manual(20.0, 40.0)), t)!!
        assertEquals(readingsOnly(base), readingsOnly(locked))
        val f = v.render(o.copy(unit = TempUnit.F), t)!!
        assertEquals(base.toolRows.map { it.valueC }, f.toolRows.map { it.valueC }) // same value, other unit
        assertTrue(f.hotText.endsWith(" F"))
    }

    /** Noise filter and Detail boost: the picture as the live view shows it, with every reading and the CSV unfiltered. */
    @Test fun theFiltersChangeThePictureButNoReadingAndNoCsv() {
        val store = FileCaptureStore(tmp.root)
        val item = savePhoto(store)
        val v = CaptureViewer.open(store, item) { null }
        val o = ViewerOptions.of(v.meta)
        val t = savedTools(v.meta)
        val base = v.render(o, t)!!
        val unfiltered = v.pixels.copyOf()
        val csv = v.csv(item.stem, o, t).text
        val seen = mutableListOf(unfiltered)
        for ((n, d) in listOf(true to false, false to true, true to true)) {
            val f = o.filteredAs(LiveSettings(noiseFilter = n, detailBoost = d))
            assertSameReadings(base, v.render(f, t))
            assertTrue("noise $n detail $d: a picture of its own", seen.none { it.contentEquals(v.pixels) })
            seen += v.pixels.copyOf()
            assertEquals(csv, v.csv(item.stem, f, t).text)
        }
        v.close()
    }

    /** The app's two switches reach the gallery's thumbnails (made from raw) and the opened viewer. */
    @Test fun thumbnailsAndViewerFollowTheAppsFilterSwitches() {
        val store = FileCaptureStore(tmp.root)
        val item = saveVideo(store, 1)
        val v = CaptureViewer.open(store, item) { null }
        fun wanted(s: LiveSettings): IntArray {
            v.seek(0)
            v.render(ViewerOptions.of(v.meta).filteredAs(s), savedTools(v.meta))
            return v.pixels.copyOf()
        }
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        for (s in listOf(LiveSettings(noiseFilter = false, detailBoost = false), LiveSettings())) {
            val g = GalleryViewModel(app, store, io.github.mazengomaa.heatblend.usb.RecordingLog(), null, { emptyMap() }, { s })
            g.loadNow()
            val b = g.thumbs.getValue(item.stem)
            val got = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            assertArrayEquals(wanted(s).sortedArray(), got.sortedArray()) // the thumbnail is turned: same pixels, other order
            g.open(item)
            val end = System.currentTimeMillis() + 5_000
            while (g.viewer!!.options == null && System.currentTimeMillis() < end) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(2)
            }
            assertEquals(s.noiseFilter to s.detailBoost, g.viewer!!.options!!.let { it.noiseFilter to it.detailBoost })
            g.closeViewer()
        }
        v.close()
    }

    /** A switch flipped after the gallery was open: a raw video's kept thumbnail is made again when its cell next shows. */
    @Test fun aKeptThumbnailIsMadeAgainAfterAFilterSwitch() {
        val store = FileCaptureStore(tmp.root)
        val item = saveVideo(store, 1)
        var s = LiveSettings(noiseFilter = false, detailBoost = false)
        val g = GalleryViewModel(
            org.robolectric.RuntimeEnvironment.getApplication(), store, io.github.mazengomaa.heatblend.usb.RecordingLog(), null, { emptyMap() }, { s },
        )
        fun shown() = g.thumbs.getValue(item.stem)
        fun pixels() = shown().let { b -> IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) } }
        g.loadNow()
        val old = shown()
        val oldPixels = pixels()
        s = LiveSettings()
        g.requestThumb(item)
        val end = System.currentTimeMillis() + 5_000
        while (shown() === old && System.currentTimeMillis() < end) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
        assertFalse("the thumbnail follows the switch", oldPixels.contentEquals(pixels()))
        val made = shown()
        g.requestThumb(item)
        Thread.sleep(200)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("same switches: kept", made === shown())
    }

    @Test fun calibrationNoneAndFlattenOffRemoveTheSavedCorrections() {
        val store = FileCaptureStore(tmp.root)
        val current = SavedCalibration(Correction(-2.0, 1.0), 122, 9500, listOf(30.0 to 28.0), 2L)
        val v = CaptureViewer.open(store, savePhoto(store)) { g -> if (g == Gain.HIGH) current else null }
        val o = ViewerOptions.of(v.meta)
        val t = savedTools(v.meta)
        val saved = v.render(o, t)!!
        val none = v.render(o.copy(cal = CalChoice.NONE), t)
        assertSameReadings(liveReadings(frame, null, flattenB).first, none)
        assertNotEquals(saved.hotText, none!!.hotText)
        assertSameReadings(liveReadings(frame, current.correction, flattenB).first, v.render(o.copy(cal = CalChoice.CURRENT), t))
        assertSameReadings(liveReadings(frame, cal.correction, null).first, v.render(o.copy(flatten = false), t))
        assertSameReadings(liveReadings(frame, null, null).first, v.render(o.copy(cal = CalChoice.NONE, flatten = false), t))
    }

    /** Frame i of the test video: the recorded frame warmed by i * 0.5 C (32 raw). */
    private fun videoFrame(i: Int) = ShortArray(frame.size) { ((frame[it].toInt() and 0xFFFF) + i * 32).toShort() }

    private fun saveVideo(store: FileCaptureStore, n: Int): CaptureItem {
        val stem = store.newStem(t0)
        val target = store.openVideo(stem, raw = true)
        val w = RawVideoWriter(target.rawOut!!)
        for (i in 0 until n) w.write(i * 40_000_000L, videoFrame(i), highGain = true, ffc = false)
        w.close()
        val meta = captureMeta(
            kind = "video", stem = stem, timeMs = t0, app = "test", gain = Gain.HIGH, settings = settings, calibration = null,
            flattenB = null, orientation = Orientation.DEFAULT, tools = tools.tools, deltaPair = tools.deltaPair,
            msSinceStreamStart = 1000, settling = false,
        ).copy(rawFile = stem + CapturePart.RAW_VIDEO.suffix, frames = n, durationMs = (n - 1) * 40L, ok = false, error = "encoder_error")
        target.finish(meta.toJson(), keepVideo = false, keepRaw = true) // the MP4 lost: a raw-only video
        return store.list().single { it.stem == stem }
    }

    /** I6: a recording across a range switch: each frame reads with its own range's calibration and flatten, as it did live. */
    @Test fun framesOfTheOtherRangeUseThatRangesCorrections() {
        val store = FileCaptureStore(tmp.root)
        val stem = store.newStem(t0)
        val target = store.openVideo(stem, raw = true)
        val w = RawVideoWriter(target.rawOut!!)
        w.write(0L, frame, highGain = true, ffc = false)
        w.write(40_000_000L, frame, highGain = false, ffc = false)
        w.close()
        val low = SavedCalibration(Correction(-3.0, 1.0), 122, 9500, listOf(30.0 to 27.0), 2L)
        val meta = captureMeta(
            kind = "video", stem = stem, timeMs = t0, app = "test", gain = Gain.HIGH, settings = settings, calibration = cal,
            flattenB = null, orientation = Orientation.DEFAULT, tools = tools.tools, deltaPair = tools.deltaPair,
            msSinceStreamStart = 1000, settling = false,
        ).copy(rawFile = stem + CapturePart.RAW_VIDEO.suffix, frames = 2, otherCalibration = low, otherFlattenB = flattenB)
        target.finish(meta.toJson(), keepVideo = false, keepRaw = true)
        val v = CaptureViewer.open(store, store.list().single { it.stem == stem }) { null }
        val o = ViewerOptions.of(v.meta)
        assertTrue("the other range's flatten counts", o.flatten)
        assertEquals(liveReadings(frame, cal.correction, null).first.centreText, v.render(o, savedTools(v.meta))!!.centreText)
        v.seek(1)
        assertEquals(liveReadings(frame, low.correction, flattenB).first.centreText, v.render(o, savedTools(v.meta))!!.centreText)
        v.close()
    }

    @Test fun rawVideoPlaysFramesInOrderAndSeeksExactly() {
        val store = FileCaptureStore(tmp.root)
        val item = saveVideo(store, 30)
        assertTrue(item.kind == "video" && item.hasRaw)
        val v = CaptureViewer.open(store, item) { null }
        assertTrue(v.isVideo)
        assertEquals(30, v.frameCount)
        assertEquals(29 * 40_000_000L, v.durationNs)
        val o = ViewerOptions.of(v.meta)
        val t = savedTools(v.meta)
        val centres = ArrayList<String>()
        for (i in 0 until 30) {
            v.advanceTo(i)
            centres += v.render(o, t)!!.centreText
        }
        assertEquals((0 until 30).map { liveReadings(videoFrame(it), null, null).first.centreText }, centres)
        // A seek shows exactly that frame, as if it had been the only one (the auto range starts afresh).
        v.seek(17)
        assertEquals(17, v.index)
        assertSameReadings(liveReadings(videoFrame(17), null, null).first, v.render(o, t))
        v.seek(3)
        assertSameReadings(liveReadings(videoFrame(3), null, null).first, v.render(o, t))
        assertEquals(3 * 40_000_000L, v.timeNs(3))
        v.seek(99) // clamped to the last frame
        assertEquals(29, v.index)
        v.close()
    }

    @Test fun playbackFollowsTheSavedFrameTimes() {
        val times = LongArray(30) { it * 40_000_000L }
        val clock = PlaybackClock({ times[it] }, 30)
        clock.start(0, 1_000_000_000L)
        // A clock ticking at the frame rate shows every frame in order.
        var i = 0
        val shown = ArrayList<Int>()
        for (k in 0 until 30) {
            i = clock.frameAt(i, 1_000_000_000L + k * 40_000_000L)
            shown += i
        }
        assertEquals((0 until 30).toList(), shown)
        // Late by 100 ms: the frames that are already past are skipped, never shown late.
        clock.start(5, 0L)
        assertEquals(7, clock.frameAt(5, 100_000_000L))
        assertEquals(20_000_000L, clock.waitNs(7, 100_000_000L)) // frame 8 is due at 120 ms
        assertEquals(-1L, clock.waitNs(29, 0L))
    }

    @Test fun aCaptureWithOnlyItsSidecarIsDamaged() {
        val store = FileCaptureStore(tmp.root)
        val whole = savePhoto(store)
        assertTrue(whole.kind == "photo" && whole.hasRaw && !isDamaged(whole))
        val stem = store.newStem(t0 + 60_000)
        store.saveText(stem + CapturePart.META.suffix, CapturePart.META.mime, "{\"kind\":\"photo\"}")
        val damaged = store.list().single { it.stem == stem }
        assertTrue(isDamaged(damaged) && !damaged.hasRaw)
    }

    @Test fun anUnreadableSidecarOpensWithDefaults() {
        val store = FileCaptureStore(tmp.root)
        val item = savePhoto(store)
        tmp.root.resolve(item.stem + CapturePart.META.suffix).writeText("{ not json")
        val v = CaptureViewer.open(store, store.list().single()) { null }
        assertEquals(CaptureViewer.UNREADABLE_SIDECAR, v.meta.error)
        val r = v.render(ViewerOptions.of(v.meta), savedTools(v.meta))!! // no calibration, flatten or tools
        val e = liveReadings(frame, null, null).first
        assertEquals(listOf(e.hotText, e.coldText, e.centreText), listOf(r.hotText, r.coldText, r.centreText))
        assertTrue(r.toolRows.isEmpty())
    }
}
