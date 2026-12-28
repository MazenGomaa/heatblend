package io.github.mazengomaa.heatblend.capture

import android.graphics.BitmapFactory
import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.core.readRawPhoto
import io.github.mazengomaa.heatblend.live.LiveRenderer
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.RenderConfig
import io.github.mazengomaa.heatblend.live.buildReadings
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PhotoTakerTest {
    private val dir: File = Files.createTempDirectory("photos").toFile()
    private val store = FileCaptureStore(dir)
    private val portrait = Orientation(1, false)
    private val tools = listOf(
        MeasureTool(1, "S1", Shape.Spot(128, 96)),
        MeasureTool(2, "B1", Shape.Box(20, 30, 80, 90)),
        MeasureTool(3, "L1", Shape.Line(10, 10, 200, 150)),
    )
    private val cal = SavedCalibration(Correction(1.5, 1.0), 122, 298, listOf(30.0 to 31.5), 1_700_000_000_000)
    private val settings = LiveSettings(emissivity = 0.9, distanceM = 0.5, ambientC = 22.0, materialName = "Skin")

    /** The recorded frame through the real renderer, then copied the way the view model copies it for a photo. */
    private fun job(
        settings: LiveSettings = this.settings, flattenB: Double? = 0.4, timeMs: Long = 1_762_683_300_000,
    ): PhotoJob {
        val cfg = RenderConfig(palette = settings.palette, scale = TempScale(Gain.HIGH, settings.unit, cal.correction), tools = tools)
        val r = LiveRenderer(TestFrames.raw("wall_01.bin"), { false }, { true }, config = { cfg })
        r.renderFrame()
        val raw = ShortArray(TestFrames.raw("wall_01.bin").size)
        assertTrue(r.copyHeld(raw))
        val readings = buildReadings(r, cfg, null, null, 1 to 2, withProfile = true)
        return PhotoJob(
            timeMs = timeMs, raw = raw, pixels = r.pixels.copyOf(), readings = readings, settings = settings, tools = tools,
            orientation = portrait, gain = Gain.HIGH, calibration = cal, flattenB = flattenB, deltaPair = 1 to 2,
            msSinceStreamStart = 61_234, settling = false, rangeLabel = "Normal", app = "0.5.0-test",
        )
    }

    @Test
    fun savedRawEqualsTheHeldFrameExactly() {
        val j = job()
        val stem = PhotoTaker(store).save(j)
        val photo = File(dir, "$stem.tir").inputStream().use { readRawPhoto(it) }
        assertArrayEquals(TestFrames.raw("wall_01.bin"), photo.raw)
        assertArrayEquals(j.raw, photo.raw)
        assertTrue(photo.highGain)
        assertFalse(photo.ffc)
    }

    @Test
    fun metadataHasGainEmissivityCalibrationAndTools() {
        val stem = PhotoTaker(store).save(job())
        val m = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertEquals("photo", m.kind)
        assertEquals(stem, m.stem)
        assertEquals(Gain.HIGH, m.gain)
        assertEquals(0.9, m.emissivity, 0.0)
        assertEquals(115, m.emsSent) // 0.9 x 128, rounded
        assertEquals(0.5, m.distanceM, 0.0)
        assertEquals(22.0, m.ambientC, 0.0)
        assertEquals("Skin", m.material)
        assertEquals(cal, m.calibration)
        assertEquals(0.4, m.flattenB!!, 0.0)
        assertEquals(tools, m.tools)
        assertEquals(1 to 2, m.deltaPair)
        assertEquals(portrait, m.orientation)
        assertEquals(61_234L, m.msSinceStreamStart)
        assertFalse(m.ffc)
        assertEquals("$stem.tir", m.rawFile)
        assertEquals("$stem.jpg", m.renderedFile)
        assertEquals("0.5.0-test", m.app)
        assertTrue(m.timeIso.startsWith("20"))
    }

    @Test
    fun photoKeepsTheFilterSwitches() {
        val stem = PhotoTaker(store).save(job(settings.copy(noiseFilter = true, detailBoost = false)))
        val m = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertEquals(true, m.noiseFilter)
        assertEquals(false, m.detailBoost)
    }

    @Test
    fun differenceModeSavesTheReference() {
        val ref = TestFrames.raw("wall_01.bin").copyOf().also { it[0] = 12345 }
        val stem = PhotoTaker(store).save(job().let { j ->
            PhotoJob(
                j.timeMs, j.raw, j.pixels, j.readings, j.settings, j.tools, j.orientation, j.gain, j.calibration, j.flattenB,
                j.deltaPair, j.msSinceStreamStart, j.settling, j.rangeLabel, j.app, diffRef = ref,
            )
        })
        assertArrayEquals(ref, File(dir, "${stem}_ref.tir").inputStream().use { readRawPhoto(it) }.raw)
        assertTrue(parseCaptureMeta(File(dir, "$stem.json").readText()).difference)
        val plain = PhotoTaker(store).save(job(timeMs = 1_762_683_400_000))
        assertFalse(File(dir, "${plain}_ref.tir").exists())
        assertFalse(parseCaptureMeta(File(dir, "$plain.json").readText()).difference)
    }

    @Test
    fun jpegDecodesToTheComposerSize() {
        val stem = PhotoTaker(store).save(job())
        val bmp = BitmapFactory.decodeFile(File(dir, "$stem.jpg").path)
        val (w, h) = CaptureComposer().videoSize(portrait)
        assertEquals(w, bmp.width)
        assertEquals(h, bmp.height)
    }

    @Test
    fun stemFollowsTheCaptureTimeAndNeverOverwrites() {
        val t = PhotoTaker(store)
        val a = t.save(job())
        val b = t.save(job())
        assertTrue(a, a.startsWith("HeatBlend_"))
        assertEquals("${a}_2", b)
    }

    @Test
    fun nonFiniteNumbersDoNotBreakTheSidecar() {
        val stem = PhotoTaker(store).save(job(settings.copy(ambientC = Double.NaN), flattenB = Double.POSITIVE_INFINITY))
        val m = parseCaptureMeta(File(dir, "$stem.json").readText())
        assertNull(m.flattenB)
        assertEquals(0.0, m.ambientC, 0.0)
    }

    @Test
    fun failedSaveLeavesNothingBehind() {
        val bad = object : CaptureStore by store {
            override fun savePhoto(stem: String, jpeg: ByteArray, raw: ByteArray?, meta: String, phoneJpeg: ByteArray?, refRaw: ByteArray?) =
                throw java.io.IOException("disk full")
        }
        val e = runCatching { PhotoTaker(bad).save(job()) }.exceptionOrNull()
        assertEquals("disk full", e?.message)
        assertEquals(0, dir.listFiles()!!.size)
    }
}
