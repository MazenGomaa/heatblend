package io.github.mazengomaa.heatblend.gallery

import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.CHANGED_DETAIL
import io.github.mazengomaa.heatblend.core.CHANGED_NOISE
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.RawVideoWriter
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.core.writeRawPhoto
import io.github.mazengomaa.heatblend.live.ToolList
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The info card's text. Robolectric only for the file store's Uris. */
@RunWith(RobolectricTestRunner::class)
class CaptureInfoTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { FileCaptureStore(tmp.root) }
    private fun ms(s: String) = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(s)!!.time
    private val t0 = ms("20261228_143208")
    private val cal = SavedCalibration(Correction(1.5, 1.02), 122, 9500, listOf(30.0 to 31.5, 60.0 to 62.7), ms("20261212_120000"))
    private val meta = CaptureMeta(
        app = "test", emissivity = 0.95, material = "Skin", calibration = cal, noiseFilter = true, detailBoost = false,
    )

    private fun photo(m: CaptureMeta = meta, raw: Boolean = true, phone: Boolean = false): CaptureItem {
        val stem = store.newStem(t0)
        val tir = ByteArrayOutputStream().also { writeRawPhoto(it, TestFrames.raw("wall_01.bin"), highGain = true, ffc = false) }.toByteArray()
        store.savePhoto(stem, ByteArray(1000), if (raw) tir else null, m.copy(stem = stem).toJson(), if (phone) ByteArray(1_300_000) else null)
        return store.list().single { it.stem == stem }
    }

    private fun video(m: CaptureMeta): CaptureItem {
        val stem = store.newStem(t0)
        val target = store.openVideo(stem, raw = true)
        RawVideoWriter(target.rawOut!!).also { it.write(0L, TestFrames.raw("wall_01.bin"), highGain = true, ffc = false) }.close()
        target.finish(m.copy(kind = "video", stem = stem).toJson(), keepVideo = true, keepRaw = true)
        return store.list().single { it.stem == stem }
    }

    private fun CaptureInfo.line(label: String) = lines.toMap()[label]

    @Test fun aPhotoSaysEverything() {
        val item = photo(phone = true)
        val info = readCaptureInfo(store, item)
        assertEquals("Photo, 28 Dec 2026, 14:32:08", info.title)
        assertEquals(
            listOf(
                "Raw data" to "Saved: can be measured again",
                "Picture" to "Noise filter on, Detail boost off",
                "Camera range" to "Normal",
                "Emissivity" to "0.95 (Skin)",
                "Calibration" to "Yours, 12 Dec 2026",
                "Files" to "Picture, raw data, phone photo (1.4 MB)",
                "Name" to item.stem,
            ),
            info.lines,
        )
    }

    @Test fun smallFilesAreInWholeKb() {
        val item = photo()
        fun files(bytes: Long?) = captureInfo(item, meta, emptyList(), bytes).line("Files")
        assertEquals("Picture, raw data (99 kB)", files(99_300))
        assertEquals("Picture, raw data (1 kB)", files(200))
        assertEquals("Picture, raw data (1.0 MB)", files(999_900))
        assertEquals("Picture, raw data", files(null))
    }

    @Test fun anOldCaptureSaysFiltersNotRecorded() {
        val info = readCaptureInfo(store, photo(meta.copy(noiseFilter = null, detailBoost = null, material = null, calibration = null)))
        assertEquals("Filters not recorded", info.line("Picture"))
        assertEquals("0.95", info.line("Emissivity"))
        assertEquals("None", info.line("Calibration"))
    }

    @Test fun aFilterChangedWhileRecording() {
        for (c in listOf(CHANGED_NOISE, CHANGED_DETAIL)) {
            val info = readCaptureInfo(store, video(meta.copy(changedDuring = listOf(c))))
            assertEquals("Noise filter on, Detail boost off, changed during the recording", info.line("Picture"))
            assertEquals("0.95 (Skin)", info.line("Emissivity"))
        }
        val other = readCaptureInfo(store, video(meta.copy(changedDuring = listOf("emissivity", "calibration"))))
        assertEquals("Noise filter on, Detail boost off", other.line("Picture"))
        assertEquals("0.95 (Skin), changed during the recording", other.line("Emissivity"))
        assertEquals("Yours, 12 Dec 2026, changed during the recording", other.line("Calibration"))
    }

    @Test fun aDifferencePhotoWasNotFiltered() {
        assertEquals("Not filtered (Difference mode)", readCaptureInfo(store, photo(meta.copy(difference = true))).line("Picture"))
    }

    @Test fun aVideoHasLengthAndNoTemperatures() {
        val info = readCaptureInfo(store, video(meta.copy(durationMs = 12_300)))
        assertEquals("Video, 28 Dec 2026, 14:32:08", info.title)
        assertTrue(info.temps.isEmpty())
        assertEquals("0:12", info.line("Length"))
        assertEquals("Normal at the start", info.line("Camera range"))
        assertTrue(info.line("Files")!!.startsWith("Video, raw data"))
        assertEquals("High at the start", readCaptureInfo(store, video(meta.copy(gain = Gain.LOW))).line("Camera range"))
    }

    @Test fun aPhotoWithoutRawHasNoTemperatures() {
        val info = readCaptureInfo(store, photo(raw = false))
        assertTrue(info.temps.isEmpty())
        assertEquals("Not saved", info.line("Raw data"))
    }

    @Test fun temperaturesMatchTheViewer() {
        val item = photo()
        val r = CaptureViewer.open(store, item) { null }.use { it.render(ViewerOptions.of(it.meta), ToolList())!! }
        assertEquals(listOf("Hottest" to r.hotText, "Coldest" to r.coldText, "Centre" to r.centreText), readCaptureInfo(store, item).temps)
        assertFalse("the calibration counts", r.hotText == readCaptureInfo(store, photo(meta.copy(calibration = null))).temps[0].second)
    }

    @Test fun anUnreadableSidecarInventsNothing() {
        val item = photo()
        tmp.root.resolve(item.stem + CapturePart.META.suffix).writeText("{ not json")
        val info = readCaptureInfo(store, item)
        assertEquals("Not saved", info.line("Settings"))
        assertEquals("Filters not recorded", info.line("Picture"))
        for (l in listOf("Emissivity", "Camera range", "Calibration")) assertEquals(l, null, info.line(l))
    }

    @Test fun aDamagedCaptureStillOpens() {
        val stem = store.newStem(t0)
        store.saveText(stem + CapturePart.META.suffix, CapturePart.META.mime, "{\"kind\":\"photo\"}")
        val info = readCaptureInfo(store, store.list().single())
        assertEquals("Damaged capture, 28 Dec 2026, 14:32:08", info.title)
        // The settings file names nothing: no defaults shown as if they had been set, no picture, no files.
        assertEquals(listOf("Raw data" to "Not saved", "Settings" to "Not saved", "Name" to stem), info.lines)
    }

    @Test fun filesGoneSinceTheListDoNotCrash() {
        val item = photo()
        store.delete(item)
        val info = readCaptureInfo(store, item)
        assertEquals(item.stem, info.line("Name"))
        assertTrue(info.temps.isEmpty())
        assertFalse(info.line("Files")!!.contains("("))
    }

    @Test fun lengths() {
        assertEquals(listOf("0:12", "1:05", "1:02:05"), listOf(12_300L, 65_000L, 3_725_000L).map(::lengthText))
    }
}
