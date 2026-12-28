package io.github.mazengomaa.heatblend.capture

import android.graphics.Bitmap
import android.graphics.Matrix
import io.github.mazengomaa.heatblend.core.BlendMeta
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.MarkerFlags
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.ambientToTu
import io.github.mazengomaa.heatblend.core.calBadgeText
import io.github.mazengomaa.heatblend.core.emissivityToEms
import io.github.mazengomaa.heatblend.core.writeRawPhoto
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.render.BlendView
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One photo as it was on screen ([timeMs]: when its frame came, not the tap), copied on the render thread in one go so every part belongs to the same frame: [raw] is
 * the held frame exactly as the camera sent it (never a blank or shutter-calibration frame, so the `.tir`'s FFC flag is
 * always off), [pixels] the rendered picture (ARGB, sensor order, W x H), [readings] / [settings] / [tools] what the
 * overlays and the footer show, [orientation] the picture's orientation on screen. The rest is metadata: [calibration]
 * and [flattenB] as applied to the readings (null when none), [msSinceStreamStart] from the stream's first picture,
 * [settling] the status's settling hint, [rangeLabel] the gain range's name, [app] the version name.
 * Blend: [blend] as drawn, [photo] the phone picture paired with the frame (ARGB, [photoW] x [photoH], the phone
 * camera's sensor orientation; saved upright as `<stem>_phone.jpg`),
 * [blendMeta] what the sidecar records (alignment in the portrait frame, sync).
 */
class PhotoJob(
    val timeMs: Long,
    val raw: ShortArray,
    /** The picture as shown: [pixelsW] x [pixelsH] (sensor size, or 2x / 4x with Smooth picture). */
    val pixels: IntArray,
    val readings: Readings,
    val settings: LiveSettings,
    val tools: List<MeasureTool>,
    val orientation: Orientation,
    val gain: Gain,
    val calibration: SavedCalibration?,
    val flattenB: Double?,
    val deltaPair: Pair<Int, Int>?,
    val msSinceStreamStart: Long,
    val settling: Boolean,
    val rangeLabel: String,
    val app: String,
    val blend: BlendView? = null,
    val photo: IntArray? = null,
    val photoW: Int = 0,
    val photoH: Int = 0,
    val blendMeta: BlendMeta? = null,
    /** Difference mode's reference (raw, same gain as [raw]); null when difference mode is off. */
    val diffRef: ShortArray? = null,
    val pixelsW: Int = W,
    val pixelsH: Int = H,
    /** Taken of a frozen picture. */
    val frozen: Boolean = false,
)

/**
 * Turns a [PhotoJob] into the saved files: the rendered JPEG (q95, [CaptureComposer] at 4 px per sensor pixel with the
 * footer), the raw `.tir` and the sidecar `.json`, all through [CaptureStore.savePhoto] (all or nothing). Slow (JPEG
 * encoding): call it on Dispatchers.IO. Thread safe (one photo at a time; the composer is not thread safe).
 */
class PhotoTaker(private val store: CaptureStore, private val composer: CaptureComposer = CaptureComposer()) {
    /** Saves [job]; returns the stem ("HeatBlend_20261109_101500"). Throws when the store fails (nothing is left behind). */
    @Synchronized
    fun save(job: PhotoJob): String {
        val stem = store.newStem(job.timeMs)
        val photo = job.photo?.let { px ->
            Bitmap.createBitmap(job.photoW, job.photoH, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, job.photoW, 0, 0, job.photoW, job.photoH) }
        }
        try {
            val jpeg = renderJpeg(job, photo)
            val raw = ByteArrayOutputStream(RAW_BYTES).also { writeRawPhoto(it, job.raw, job.gain == Gain.HIGH, ffc = false) }.toByteArray()
            val phoneJpeg = if (photo != null && job.blend != null) phoneJpeg(photo, job.blend.rotationDeg) else null
            val ref = job.diffRef?.let { r -> ByteArrayOutputStream(RAW_BYTES).also { writeRawPhoto(it, r, job.gain == Gain.HIGH, ffc = false) }.toByteArray() }
            val meta = meta(job, stem, phoneJpeg != null).toJson()
            store.savePhoto(stem, jpeg, raw, meta, phoneJpeg, ref)
        } finally {
            photo?.recycle()
        }
        return stem
    }

    /** The phone picture turned upright, JPEG q90. */
    private fun phoneJpeg(photo: Bitmap, rotationDeg: Int): ByteArray {
        val m = Matrix().apply { setRotate(rotationDeg.toFloat()) }
        val up = Bitmap.createBitmap(photo, 0, 0, photo.width, photo.height, m, true)
        val bytes = ByteArrayOutputStream(PHONE_BYTES_GUESS)
        try {
            check(up.compress(Bitmap.CompressFormat.JPEG, PHONE_QUALITY, bytes)) { "JPEG encoding failed" }
        } finally {
            if (up !== photo) up.recycle()
        }
        return bytes.toByteArray()
    }

    private fun renderJpeg(job: PhotoJob, photo: Bitmap?): ByteArray {
        val s = job.settings
        val picture = Bitmap.createBitmap(job.pixelsW, job.pixelsH, Bitmap.Config.ARGB_8888)
        picture.setPixels(job.pixels, 0, job.pixelsW, 0, 0, job.pixelsW, job.pixelsH)
        val footer = FooterInfo(
            palette = s.palette,
            loText = job.readings.loText,
            hiText = job.readings.hiText,
            timeText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(job.timeMs)),
            emissivityText = String.format(Locale.US, "ε %.2f", s.emissivity),
            calText = calBadgeText(job.calibration, emissivityToEms(finite(s.emissivity)), ambientToTu(finite(s.ambientC))),
            rangeLabel = job.rangeLabel,
            difference = job.readings.diff != null,
        )
        val out = composer.compose(picture, job.orientation, job.readings, s, job.tools, footer, job.blend, photo)
        picture.recycle()
        val bytes = ByteArrayOutputStream(JPEG_BYTES_GUESS)
        check(out.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bytes)) { "JPEG encoding failed" }
        out.recycle()
        return bytes.toByteArray()
    }

    private fun meta(job: PhotoJob, stem: String, phoneSaved: Boolean): CaptureMeta = captureMeta(
        kind = "photo", stem = stem, timeMs = job.timeMs, app = job.app, gain = job.gain, settings = job.settings,
        calibration = job.calibration, flattenB = job.flattenB, orientation = job.orientation, tools = job.tools,
        deltaPair = job.deltaPair, msSinceStreamStart = job.msSinceStreamStart, settling = job.settling,
    ).copy(
        rawFile = stem + CapturePart.RAW.suffix, renderedFile = stem + CapturePart.RENDERED.suffix,
        blend = job.blendMeta?.copy(phonePhoto = if (phoneSaved) stem + CapturePart.PHONE.suffix else null),
        difference = job.diffRef != null, frozen = job.frozen,
    )

    private companion object {
        const val JPEG_QUALITY = 95
        const val RAW_BYTES = 16 + W * H * 2
        const val JPEG_BYTES_GUESS = 512 * 1024
        const val PHONE_QUALITY = 90
        const val PHONE_BYTES_GUESS = 128 * 1024
    }
}

private fun finite(d: Double): Double = if (d.isFinite()) d else 0.0

/**
 * The sidecar fields every capture shares (photo and video): camera parameters, calibration and flatten as applied,
 * display choices and tools. JSON has no NaN or infinity ([CaptureMeta.toJson] throws on them): such a value is stored
 * as 0 / left out. The caller adds the file names (and, for a video, the recorder adds frames and duration).
 */
internal fun captureMeta(
    kind: String, stem: String, timeMs: Long, app: String, gain: Gain, settings: LiveSettings, calibration: SavedCalibration?,
    flattenB: Double?, orientation: Orientation, tools: List<MeasureTool>, deltaPair: Pair<Int, Int>?, msSinceStreamStart: Long,
    settling: Boolean,
): CaptureMeta {
    val s = settings
    return CaptureMeta(
        kind = kind,
        stem = stem,
        timeIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(timeMs)),
        app = app,
        gain = gain,
        emissivity = finite(s.emissivity),
        emsSent = emissivityToEms(finite(s.emissivity)),
        distanceM = finite(s.distanceM),
        ambientC = finite(s.ambientC),
        material = s.materialName,
        calibration = calibration,
        flattenB = flattenB?.takeIf { it.isFinite() },
        orientation = orientation,
        palette = s.palette,
        rangeMode = s.rangeMode,
        unit = s.unit,
        tools = tools,
        markers = MarkerFlags(s.showHot, s.showCold, s.showCentre),
        deltaPair = deltaPair,
        msSinceStreamStart = msSinceStreamStart,
        ffc = false,
        settling = settling,
        noiseFilter = s.noiseFilter,
        detailBoost = s.detailBoost,
    )
}
