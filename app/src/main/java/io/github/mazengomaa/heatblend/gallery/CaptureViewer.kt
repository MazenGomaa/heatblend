package io.github.mazengomaa.heatblend.gallery

import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.CaptureStore
import io.github.mazengomaa.heatblend.capture.SeekableHandle
import io.github.mazengomaa.heatblend.core.CHANGED_DETAIL
import io.github.mazengomaa.heatblend.core.CHANGED_NOISE
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.RawVideoReader
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.flatOffsets
import io.github.mazengomaa.heatblend.core.frameCsv
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.core.readRawPhoto
import io.github.mazengomaa.heatblend.live.LiveRenderer
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.live.RenderConfig
import io.github.mazengomaa.heatblend.live.RenderResult
import io.github.mazengomaa.heatblend.live.ToolList
import io.github.mazengomaa.heatblend.live.buildReadings
import io.github.mazengomaa.heatblend.live.gainNoteText
import io.github.mazengomaa.heatblend.live.logMetaLine
import java.io.Closeable
import java.io.IOException
import java.util.Locale

/** Which user calibration the viewer applies: the one saved with the capture, the one the app has now, or none. */
enum class CalChoice(val label: String) {
    AS_SAVED("As saved"), CURRENT("Current"), NONE("None"),
}

/**
 * The viewer's display choices. Palette, range and unit only change the picture and the text's unit; [cal] and
 * [flatten] (the saved flatten on or off) are the two choices that change a reading, as they do in the live view.
 */
data class ViewerOptions(
    val palette: PaletteId,
    val rangeMode: RangeMode,
    val unit: TempUnit,
    val cal: CalChoice = CalChoice.AS_SAVED,
    val flatten: Boolean = true,
    val noiseFilter: Boolean = false,
    val detailBoost: Boolean = false,
) {
    /** With the app's Noise filter and Detail boost switches: the picture only, as in the live view. */
    fun filteredAs(s: LiveSettings) = copy(noiseFilter = s.noiseFilter, detailBoost = s.detailBoost)

    companion object {
        /** As the capture was saved: its palette, range, unit, calibration and flatten. */
        fun of(meta: CaptureMeta) = ViewerOptions(meta.palette, meta.rangeMode, meta.unit, CalChoice.AS_SAVED, meta.hasFlatten)
    }
}

/** The tools saved with a capture (and their Δ pair), as the viewer's starting [ToolList]. */
fun savedTools(meta: CaptureMeta): ToolList = ToolList(meta.tools).withDelta(meta.deltaPair)

/**
 * Re-measures a saved capture: its raw frames (a `.tir` photo or a `.trv` video) through its own [LiveRenderer], with
 * the sidecar's settings or the user's [ViewerOptions]. Readings come from the raw values exactly as at capture
 * (`raw/64 - 273.15`, then the saved flatten and calibration), so a photo re-rendered with its saved settings reads
 * the same as on screen when it was taken; palette, range and unit never change a reading.
 *
 * Every frame's gain comes from its own flags, and each gain has its own saved calibration and flatten
 * ([CaptureMeta.calibrationFor], [CaptureMeta.flattenFor]: a recording can switch range); "current" uses the app's calibration for the frame's gain.
 *
 * Not thread-safe (the renderer's buffers): one viewer is confined to one coroutine, off the main thread. No allocation
 * per frame besides the readings ([buildReadings]).
 */
/** A frame exported as CSV: the file [name], the [text] and its [unit]. */
class CsvFrame(val name: String, val text: String, val unit: TempUnit)

class CaptureViewer internal constructor(
    val meta: CaptureMeta,
    private val photo: ShortArray?,
    private val photoHighGain: Boolean,
    private val reader: RawVideoReader?,
    private val handle: Closeable?,
    private val currentCalibration: (Gain) -> SavedCalibration?,
) : Closeable {
    val isVideo: Boolean get() = reader != null

    /** 1 for a photo; the whole frames of a raw video (a cut-short recording opens up to its last whole frame). */
    val frameCount: Int = reader?.frameCount ?: 1

    /** The frame shown (or about to be, after [seek] / [step]). */
    var index = 0
        private set

    private val frame = ShortArray(W * H)
    private var frameHigh = photoHighGain
    private var loaded = -1
    private var fresh = true // the frame changed since the last render: snapshot it
    private var cfg = RenderConfig(scale = TempScale(Gain.HIGH, TempUnit.C))
    private val renderer = LiveRenderer({ dest, _ -> frame.copyInto(dest); false }, { frameHigh }, { true }, { cfg })
    private val savedOffsets = arrayOfNulls<IntArray>(Gain.entries.size) // flatOffsets of each gain's saved flatten, made once

    // The config is rebuilt only when one of these changes (so playback makes no garbage here).
    private var cfgOptions: ViewerOptions? = null
    private var cfgTools: ToolList? = null
    private var cfgHigh = false
    private var cfgCurrent: SavedCalibration? = null

    /** The last render's picture (ARGB, sensor order, W x H). */
    val pixels: IntArray get() = renderer.pixels

    /** A frame's time in ns since the first frame (0 for a photo). */
    fun timeNs(i: Int): Long = reader?.timeNs(i) ?: 0L

    /** The last frame's time: the video's length (0 for a photo or a one-frame video). */
    val durationNs: Long get() = if (frameCount > 0) timeNs(frameCount - 1) else 0L

    /**
     * Shows frame [i] next (clamped to the video). A jump starts the auto range afresh from that frame, so the picture
     * of a frame never depends on what was played before it.
     */
    fun seek(i: Int) {
        index = i.coerceIn(0, maxOf(0, frameCount - 1))
        renderer.range.reset()
        fresh = true
    }

    /** Playback's next frame [i]: the auto range carries on smoothing as in the live view. */
    fun advanceTo(i: Int) {
        val n = i.coerceIn(0, maxOf(0, frameCount - 1))
        if (n != index) fresh = true
        index = n
    }

    private fun load() {
        if (loaded == index) return
        if (reader != null) {
            frameHigh = (reader.read(index, frame) and 1) != 0
        } else {
            photo!!.copyInto(frame)
        }
        loaded = index
    }

    /**
     * Renders the current frame with [options] and [tools]; null when the frame is blank (nothing to show; the last
     * picture stays). Throws [IOException] for a corrupt video frame.
     */
    fun render(options: ViewerOptions, tools: ToolList, withProfile: Boolean = true): Readings? {
        if (frameCount == 0) return null
        load()
        updateConfig(options, tools)
        val result = renderer.renderFrame(fresh)
        fresh = false
        if (result != RenderResult.Rendered) {
            fresh = true // nothing was taken: the next render tries the frame again
            return null
        }
        return buildReadings(renderer, cfg, null, null, tools.deltaPair, withProfile)
    }

    private fun updateConfig(o: ViewerOptions, tools: ToolList) {
        val gain = if (frameHigh) Gain.HIGH else Gain.LOW
        val current = if (o.cal == CalChoice.CURRENT) currentCalibration(gain) else null
        if (o == cfgOptions && tools === cfgTools && frameHigh == cfgHigh && current === cfgCurrent) return
        cfgOptions = o; cfgTools = tools; cfgHigh = frameHigh; cfgCurrent = current
        val correction = when (o.cal) {
            CalChoice.AS_SAVED -> meta.calibrationFor(gain)?.correction
            CalChoice.CURRENT -> current?.correction
            CalChoice.NONE -> null
        } ?: Correction()
        val b = meta.flattenFor(gain)?.takeIf { o.flatten }
        val offsets = b?.let { savedOffsets[gain.ordinal] ?: flatOffsets(it).also { o2 -> savedOffsets[gain.ordinal] = o2 } }
        // Flatten on / off changes the values the auto range is taken from: take it afresh (a photo has no next frame).
        if (offsets !== cfg.flatOffsets) renderer.range.reset()
        cfg = RenderConfig(
            palette = o.palette, rangeMode = o.rangeMode, scale = TempScale(gain, o.unit, correction),
            flatOffsets = offsets, flattenB = b, tools = tools.tools,
            noiseFilter = o.noiseFilter, detailBoost = o.detailBoost,
        )
    }

    /**
     * The frame shown as CSV ([frameCsv]: 192 rows x 256 columns of shown temperatures in sensor order) with [options]'
     * calibration, flatten and unit; [stem] names the file: `<stem>.csv`, a video's frame `<stem>_frame<N>.csv`.
     */
    fun csv(stem: String, options: ViewerOptions, tools: ToolList): CsvFrame {
        load()
        updateConfig(options, tools)
        val gain = if (frameHigh) Gain.HIGH else Gain.LOW
        val s = cfg.scale
        val head = if (isVideo) {
            String.format(Locale.US, "HeatBlend %s frame %d of %d, %.3f s", stem, index + 1, frameCount, timeNs(index) / 1e9)
        } else {
            "HeatBlend $stem"
        }
        val changed = meta.changedDuring - setOf(CHANGED_NOISE, CHANGED_DETAIL) // they touch no reading
        val meta = listOfNotNull(
            head,
            if (meta.settingsUnknown) {
                "settings unknown (none were saved with it: emissivity, calibration, flatten, orientation), ${gainNoteText(gain)}, " +
                    (if (s.correction != Correction()) "the app's current calibration applied" else "no calibration applied")
            } else {
                logMetaLine(meta.emissivity, s.correction.takeIf { it != Correction() }, gain) +
                    ", calibration ${options.cal.label.lowercase()}, flatten " + (if (cfg.flatOffsets != null) "on" else "off")
            },
            "unit ${s.unit.name}, $H rows x $W columns, sensor order (row 0 = the sensor's top row" + if (meta.settingsUnknown) ")" else {
                "; shown turned ${meta.orientation.quarterTurnsCw} quarter turns clockwise" + (if (meta.orientation.flipX) ", mirrored)" else ")")
            },
            if (changed.isEmpty()) null else changed.joinToString(", ") + " changed during the recording: the values here are those at its start",
        )
        val name = if (isVideo) "${stem}_frame${index + 1}.csv" else "$stem.csv"
        return CsvFrame(name, frameCsv(frame, cfg.flatOffsets, s, meta), s.unit)
    }

    /** Releases the video file (a photo holds nothing open). */
    override fun close() {
        reader?.close()
        handle?.close()
    }

    companion object {
        /**
         * Opens [item]'s raw part (`.trv` for a video, else `.tir`) and its sidecar. A sidecar that cannot be read gives
         * the defaults ([CaptureMeta] with the item's kind and stem) and [metaError] says so. Throws when the raw part
         * is missing or unreadable. Blocking file work: call it off the main thread.
         */
        fun open(
            store: CaptureStore, item: CaptureItem, maxFrames: Int = Int.MAX_VALUE, currentCalibration: (Gain) -> SavedCalibration?,
        ): CaptureViewer {
            val meta = readMeta(store, item)
            if (CapturePart.RAW_VIDEO in item.parts) {
                val h: SeekableHandle = store.openSeekable(item, CapturePart.RAW_VIDEO)
                val reader = try { RawVideoReader(h, maxFrames) } catch (e: Exception) { h.close(); throw e }
                return CaptureViewer(meta, null, false, reader, h, currentCalibration)
            }
            if (CapturePart.RAW !in item.parts) throw IOException("no raw data")
            val p = store.open(item, CapturePart.RAW).use { readRawPhoto(it) }
            return CaptureViewer(meta, p.raw, p.highGain, null, null, currentCalibration)
        }

        /** The sidecar, or the defaults when it cannot be read ([CaptureMeta.error] = "unreadable sidecar"). */
        fun readMeta(store: CaptureStore, item: CaptureItem): CaptureMeta = try {
            store.open(item, CapturePart.META).use { parseCaptureMeta(it.readBytes().toString(Charsets.UTF_8)) }
        } catch (e: Exception) {
            CaptureMeta(kind = item.kind, stem = item.stem, ok = false, error = UNREADABLE_SIDECAR)
        }

        const val UNREADABLE_SIDECAR = "unreadable sidecar"
    }
}

/**
 * Playback paced by the saved frame times: [start] anchors frame [index]'s time to the clock; [frameAt] is then the
 * last frame due (frames the renderer could not keep up with are skipped, never shown late), and [waitNs] how long until
 * the next one is due. Pure (the clock is passed in), so a test drives it.
 */
class PlaybackClock(private val timeNs: (Int) -> Long, private val count: Int) {
    private var anchorWallNs = 0L
    private var anchorFrameNs = 0L

    fun start(index: Int, nowNs: Long) {
        anchorWallNs = nowNs
        anchorFrameNs = timeNs(index)
    }

    /** The last frame at or after [from] whose time has come at [nowNs]. */
    fun frameAt(from: Int, nowNs: Long): Int {
        val t = anchorFrameNs + (nowNs - anchorWallNs)
        var i = from
        while (i + 1 < count && timeNs(i + 1) <= t) i++
        return i
    }

    /** Ns until the frame after [index] is due (0 if it is already), or -1 when [index] is the last frame. */
    fun waitNs(index: Int, nowNs: Long): Long {
        if (index + 1 >= count) return -1
        val t = anchorFrameNs + (nowNs - anchorWallNs)
        return maxOf(0L, timeNs(index + 1) - t)
    }
}
