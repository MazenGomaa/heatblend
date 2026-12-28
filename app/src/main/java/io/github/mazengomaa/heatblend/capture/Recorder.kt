package io.github.mazengomaa.heatblend.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.RawVideoReader
import io.github.mazengomaa.heatblend.core.RawVideoWriter
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.ambientToTu
import io.github.mazengomaa.heatblend.core.calBadgeText
import io.github.mazengomaa.heatblend.core.emissivityToEms
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.core.rangeLabelOf
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.log.AppLog
import io.github.mazengomaa.heatblend.render.BlendView
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Copies the raw thermal frame of the picture being handed over into [dest] (W x H); false when there is none. */
fun interface RawSource {
    fun copyRaw(dest: ShortArray): Boolean
}

/** What the recorder shows: idle, or recording (counts and [elapsedMs] refreshed once a second). */
sealed interface RecState {
    object Idle : RecState { override fun toString() = "Idle" }
    data class Recording(
        val stem: String, val startMs: Long, val frames: Int, val dropped: Int, val rawOn: Boolean, val audioOn: Boolean,
        val elapsedMs: Long = 0,
    ) : RecState
}

/**
 * A recording to start. [timeMs]: wall clock (names the files and the footer's time); [orientation]: the picture's
 * orientation on screen, fixed for the whole recording (it sets the video size); [raw]: also write every raw frame to
 * the `.trv`; [audio]: microphone (the caller checked the permission); [highGain], [calibration] and [rangeLabel] go into
 * the raw records and the footer (a frame [Recorder.offer]ed with another gain gets that gain's flag and range name); [meta]: the sidecar with everything known at the start (the recorder fills stem,
 * frames, duration and file names).
 */
class RecordRequest(
    val timeMs: Long,
    val orientation: Orientation,
    val raw: Boolean,
    val audio: Boolean,
    val highGain: Boolean,
    val calibration: SavedCalibration?,
    val rangeLabel: String,
    val meta: CaptureMeta,
    /** The saved calibration per gain, for frames taken after a camera range switch (the footer's Cal badge). */
    val calibrations: Map<Gain, SavedCalibration> = emptyMap(),
    /**
     * SystemClock.elapsedRealtimeNanos at the tap (0 = unknown: the clock then starts at [timeMs]). With it the footer
     * clock and the sidecar time follow the first recorded frame, not the tap. The file name keeps the tap time.
     */
    val tapElapsedNs: Long = 0,
) {
    /** The calibration of a frame taken in [highGain]: [calibration] for the request's gain, else from [calibrations]. */
    fun calibrationFor(highGain: Boolean): SavedCalibration? =
        if (highGain == this.highGain) calibration else calibrations[if (highGain) Gain.HIGH else Gain.LOW]
}

/**
 * How a recording ended: [reason] is one of the Recorder's reason constants; [ok] = everything asked for was kept with
 * no error. [videoKept] / [rawKept]: which files were kept (an error keeps the whole parts: a good `.trv` survives a
 * failed MP4, and the reverse). [sidecarKept] false: the files are there but their settings could not be written.
 * [rawAsked]: raw frames were wanted, so a missing `.trv` is a loss.
 */
data class RecordResult(
    val stem: String, val reason: String, val frames: Int, val dropped: Int, val durationMs: Long, val ok: Boolean,
    val videoKept: Boolean = ok, val rawKept: Boolean = false, val sidecarKept: Boolean = true, val rawAsked: Boolean = true,
)

/** A leftover settled by [Recorder.recoverLeftovers]: [frames] whole raw frames published (0: nothing kept). */
data class RecoveredCapture(val stem: String, val frames: Int, val mp4Deleted: Boolean)

/** Thrown by [Recorder.start] when the store has less than [Recorder.MIN_FREE_BYTES] free. */
class NotEnoughSpaceException : IOException("less than 300 MB free")

/**
 * Records the picture as it is on screen into an MP4 (through a [FrameSink]) and, when asked, every raw thermal frame
 * into a `.trv` ([RawVideoWriter]), both opened with [CaptureStore.openVideo].
 *
 * Hand-off: the render loop calls [offer] after each fresh picture. It copies the pixels and the raw frame into one of
 * three slots allocated at the start and returns at once; when no slot is free (the writer is behind) the frame is
 * dropped and counted, so the render loop never waits. A writer thread takes the slots in order, appends the raw frame
 * (time since the recording's first frame) and composes the frame onto the encoder's canvas with
 * [CaptureComposer.composeInto] (the overlays and footer, as photos have). Nothing is allocated per frame except the
 * footer's texts when they change.
 *
 * While the picture is frozen the caller hands the frozen picture again with each camera frame, with its raw frame, so
 * the video goes on showing it and the `.trv` keeps one record per video frame.
 *
 * Stops: [stop] (user, unplug, link lost, app closed), free space under [MIN_FREE_BYTES] (checked once a second, and
 * before the start), an MP4 of [MAX_VIDEO_BYTES], an encoder / write error, or anything else thrown in the writer ([INTERNAL]). The writer finishes the queued frames, ends the sink, closes the raw
 * file and finishes the target, keeping what is whole: the MP4 when the sink ended cleanly (its muxer started and
 * stopped) with at least one frame, the `.trv` when it closed with at least one raw frame. The sidecar then says
 * `ok` false and the `error` when there was one. A failed microphone does not stop the recording: it goes on without
 * sound (`record_audio_failed`, sidecar `audio` false). Logs `record_start`, `record_stats` (once a second) and
 * `record_stop` (with sound: `audioMs` written and `audioLostMs` left as gaps for samples the microphone dropped).
 *
 * Crash recovery: [recoverLeftovers] (once at app start, before the gallery lists anything) publishes the whole raw
 * frames of a recording that never finished and deletes its MP4, which has no index and does not play. While recording,
 * [startDir] (app storage; null: none) holds `<stem>.json`, the sidecar as known so far, for that recovery.
 */
class Recorder(
    private val store: CaptureStore,
    private val log: AppLog,
    private val newSink: () -> FrameSink,
    private val freeBytes: () -> Long = store::freeBytes,
    private val nowNs: () -> Long = System::nanoTime,
    private val startDir: File? = null,
) {
    private val _state = MutableStateFlow<RecState>(RecState.Idle)

    /** Idle or Recording; the counts refresh once a second. */
    val state: StateFlow<RecState> = _state

    private val _stopped = MutableSharedFlow<RecordResult>(extraBufferCapacity = 4)

    /** Each finished recording, once (no replay). */
    val stopped: SharedFlow<RecordResult> = _stopped

    /** The last finished recording (tests). */
    @Volatile var lastResult: RecordResult? = null
        private set

    /** Called on the writer thread after each recording has ended and [state] is Idle again. */
    @Volatile var onStopped: ((RecordResult) -> Unit)? = null

    @Volatile private var active: Session? = null

    /** True from [start] until the recording has ended (set Idle). Cheap: checked by the render loop every frame. */
    val isRecording: Boolean get() = active != null

    /**
     * Starts a recording; returns its stem. Throws [NotEnoughSpaceException] below [MIN_FREE_BYTES], or what the store
     * or the sink threw (nothing is left behind then). Not while recording.
     */
    @Synchronized
    fun start(req: RecordRequest): String {
        check(active == null) { "already recording" }
        if (freeBytes() < MIN_FREE_BYTES) throw NotEnoughSpaceException()
        val stem = store.newStem(req.timeMs)
        val target = store.openVideo(stem, req.raw)
        saveStart(stem, req, emptyList())
        val composer = CaptureComposer()
        val (w, h) = composer.videoSize(req.orientation)
        var sink: FrameSink? = null
        var raw: RawVideoWriter? = null
        var counted: CountingStream? = null
        try {
            sink = newSink()
            counted = target.rawOut?.let { CountingStream(it) }
            raw = counted?.let { RawVideoWriter(it) }
            sink.begin(w, h, FPS, req.audio, target)
        } catch (e: Exception) {
            // A begin that failed part-way: the sink releases what it made; nothing is left in the store.
            runCatching { sink?.end() }
            runCatching { raw?.close() }
            runCatching { target.finish("", keepVideo = false, keepRaw = false) }
            startFile(stem)?.delete()
            throw e
        }
        val s = Session(stem, req, target, sink, raw, counted, composer, w, h)
        active = s
        _state.value = RecState.Recording(stem, req.timeMs, 0, 0, req.raw, req.audio)
        log.event("record_start", mapOf("stem" to stem, "w" to w, "h" to h, "raw" to req.raw, "audio" to req.audio))
        s.thread.start()
        return stem
    }

    /**
     * Render thread: hands over one picture ([pixels]: ARGB, sensor order, W x H; [timeNs]: SystemClock
     * elapsedRealtimeNanos when it was rendered) with what its overlays show. [raw] copies the frame's raw values; null
     * = no raw frame to write. [highGain]: the gain the frame was taken in (null = the request's; the camera
     * range can switch during a recording). Never waits: false when the frame was dropped (writer behind) or nothing
     * records.
     */
    fun offer(
        timeNs: Long, pixels: IntArray, readings: Readings, settings: LiveSettings, tools: List<MeasureTool>, raw: RawSource?,
        highGain: Boolean? = null, blend: BlendView? = null, photo: Bitmap? = null,
    ): Boolean {
        val s = active ?: return false
        if (s.stopReason.get() != null) return false
        val slot = s.free.poll()
        if (slot == null) {
            s.dropped.incrementAndGet()
            return false
        }
        pixels.copyInto(slot.pixels)
        slot.hasRaw = s.req.raw && raw != null && raw.copyRaw(slot.raw)
        slot.highGain = highGain ?: s.req.highGain
        slot.timeNs = timeNs
        slot.readings = readings
        slot.settings = settings
        slot.tools = tools
        slot.blend = null
        if (blend != null && photo != null) {
            val n = photo.width * photo.height
            val px = slot.photo?.takeIf { it.size >= n } ?: IntArray(n).also { slot.photo = it } // once per slot
            photo.getPixels(px, 0, photo.width, 0, 0, photo.width, photo.height)
            slot.photoW = photo.width; slot.photoH = photo.height
            slot.blend = blend
        }
        s.full.offer(slot) // never full: there are only as many slots as places
        return true
    }

    /** Ends the recording (any thread; the writer finishes it). The first reason wins. Does nothing when idle. */
    fun stop(reason: String) {
        active?.stopReason?.compareAndSet(null, reason)
    }

    /** The user changed [what] ("calibration", "emissivity"...) now: the recording in progress says so in its sidecar. */
    fun noteChange(what: String) {
        active?.changes?.add(what)
    }

    private fun startFile(stem: String): File? = startDir?.let { File(it, "$stem.json") }

    /**
     * Keeps the settings of a recording for the crash recovery; a failure only costs that recovery its settings. The old file is
     * replaced in one step by a finished new one, so a crash while saving leaves one of the two whole.
     */
    private fun saveStart(stem: String, req: RecordRequest, changed: List<String>) {
        val f = startFile(stem) ?: return
        try {
            f.parentFile?.mkdirs()
            val new = File(f.path + ".tmp")
            new.writeText(req.meta.copy(kind = "video", stem = stem, changedDuring = changed).toJson())
            Files.move(new.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            log.event("record_error", mapOf("stem" to stem, "reason" to "start_file", "error" to e.toString()))
        }
    }

    /**
     * Crash recovery, once at app start (IO thread) before the gallery lists anything: every [Leftover] of a recording
     * that never finished gets its whole raw frames published with a sidecar (the settings kept at its start, if any;
     * kind video, `recovered`, the frame count from [RawVideoReader]); its MP4 is deleted (no index: it does not play). A `.trv` with no whole frame
     * is deleted too. A photo cut short is removed first. Never touches the recording in progress. Logs `capture_recovered` per leftover.
     */
    @Synchronized
    fun recoverLeftovers(): List<RecoveredCapture> {
        try {
            val n = store.removeStrayPhotos()
            if (n > 0) log.event("photo_leftovers_removed", mapOf("photos" to n))
        } catch (e: Exception) {
            log.event("capture_recover_failed", mapOf("error" to e.toString()))
        }
        val list = try { store.leftovers() } catch (e: Exception) {
            log.event("capture_recover_failed", mapOf("error" to e.toString()))
            return emptyList()
        }
        val busy = active?.stem
        // Start files of recordings that left nothing to recover, and new ones a crash left unfinished (.tmp).
        val stems = list.map { it.stem } + listOfNotNull(busy)
        startDir?.listFiles()?.filter { it.name.removeSuffix(".json") !in stems && it.name != "$busy.json.tmp" }?.forEach { it.delete() }
        return list.filter { it.stem != busy }.mapNotNull { l ->
            try {
                var frames = 0
                var durationMs = 0L
                if (l.raw) {
                    runCatching {
                        store.openLeftoverRaw(l.stem).use { h ->
                            val r = RawVideoReader(h)
                            frames = r.frameCount
                            if (frames > 0) durationMs = r.timeNs(frames - 1) / 1_000_000
                            r.close()
                        }
                    }
                }
                val start = runCatching { startFile(l.stem)?.takeIf { it.exists() }?.let { parseCaptureMeta(it.readText()) } }.getOrNull()
                    ?: CaptureMeta(timeIso = CaptureNames.timeOf(l.stem)?.let { isoTime(it) } ?: "")
                val meta = if (frames > 0) start.copy(
                    kind = "video", stem = l.stem, audio = false,
                    rawFile = l.stem + CapturePart.RAW_VIDEO.suffix, frames = frames, durationMs = durationMs,
                    ok = false, error = "cut_short", recovered = true,
                ).toJson() else null
                store.settleLeftover(l.stem, meta)
                startFile(l.stem)?.delete()
                log.event("capture_recovered", mapOf("stem" to l.stem, "frames" to frames, "mp4Deleted" to l.video))
                RecoveredCapture(l.stem, frames, l.video)
            } catch (e: Exception) {
                log.event("capture_recover_failed", mapOf("stem" to l.stem, "error" to e.toString()))
                null
            }
        }
    }

    /** One frame in the hand-off: its own copies of the pixels and raw values, references to the immutable rest. */
    private class Slot {
        val pixels = IntArray(W * H)
        val raw = ShortArray(W * H)
        var hasRaw = false
        var highGain = true
        var timeNs = 0L
        var readings: Readings? = null
        var settings: LiveSettings? = null
        var tools: List<MeasureTool> = emptyList()
        // Blend: the paired phone picture (made on the first blend frame), how it is laid.
        var photo: IntArray? = null
        var photoW = 0
        var photoH = 0
        var blend: BlendView? = null
    }

    /** Counts the bytes written to the `.trv` (for `record_stats`). */
    private class CountingStream(out: OutputStream) : FilterOutputStream(out) {
        @Volatile var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
    }

    private inner class Session(
        val stem: String,
        val req: RecordRequest,
        val target: VideoTarget,
        val sink: FrameSink,
        val raw: RawVideoWriter?,
        val counted: CountingStream?,
        val composer: CaptureComposer,
        val w: Int,
        val h: Int,
    ) {
        val free = ArrayBlockingQueue<Slot>(SLOTS).also { q -> repeat(SLOTS) { q.add(Slot()) } }
        val full = ArrayBlockingQueue<Slot>(SLOTS)
        val dropped = AtomicInteger()
        val stopReason = AtomicReference<String?>(null)
        val changes: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
        val thread = Thread(::run, "rec-writer")
        private val startNs = nowNs()
        private var frames = 0
        private var rawFrames = 0
        private var audioLogged = false
        private var changesSaved = 0
        private var firstNs = Long.MIN_VALUE
        private var lastNs = 0L
        private var picture: Bitmap? = null // made on the first frame, on this thread
        private var photoPic: Bitmap? = null // Blend: made on the first blend frame (and on a size change), on this thread
        private var current: Slot? = null
        private val drawCurrent: (Canvas) -> Unit = { c -> drawSlot(c) } // one lambda for the whole recording

        // The footer, rebuilt only when what it shows changes (range ends, settings, the second).
        private var footer: FooterInfo? = null
        private var footerSettings: LiveSettings? = null
        private var footerSecond = Long.MIN_VALUE
        private val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

        private fun run() {
            var error: String? = null
            var nextTickNs = startNs + TICK_NS
            try {
                while (true) {
                    val slot = full.poll(POLL_MS, TimeUnit.MILLISECONDS)
                    if (slot != null) {
                        try {
                            write(slot)
                        } finally {
                            free.offer(slot)
                        }
                    }
                    val now = nowNs()
                    if (now >= nextTickNs) {
                        nextTickNs = now + TICK_NS
                        tick(now)
                    }
                    if (stopReason.get() != null && full.isEmpty()) break
                }
            } catch (e: WriteError) {
                error = e.reason
                stopReason.compareAndSet(null, e.reason)
                log.event("record_error", mapOf("stem" to stem, "reason" to e.reason, "error" to e.cause.toString()))
            } catch (e: Throwable) {
                // Anything else (a bug, out of memory): end as for a write error, so the parts that are whole are kept and the state goes Idle.
                error = INTERNAL
                stopReason.compareAndSet(null, INTERNAL)
                log.event("record_error", mapOf("stem" to stem, "reason" to INTERNAL, "error" to e.toString()))
            }
            finish(error)
        }

        private fun write(slot: Slot) {
            if (firstNs == Long.MIN_VALUE) firstNs = slot.timeNs
            if (slot.hasRaw && raw != null) {
                try {
                    raw.write(slot.timeNs - firstNs, slot.raw, slot.highGain, ffc = false)
                    rawFrames++
                } catch (e: Exception) {
                    throw WriteError(WRITE_ERROR, e)
                }
            }
            current = slot
            try {
                sink.frame(slot.timeNs, drawCurrent)
            } catch (e: Exception) {
                throw WriteError(ENCODER_ERROR, e)
            } finally {
                current = null
            }
            frames++
            lastNs = slot.timeNs
        }

        private fun drawSlot(c: Canvas) {
            val slot = current ?: return
            val pic = picture ?: Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { picture = it }
            pic.setPixels(slot.pixels, 0, W, 0, 0, W, H)
            val st = slot.settings ?: return
            val r = slot.readings ?: return
            val bv = slot.blend
            val px = slot.photo
            var ph: Bitmap? = null
            if (bv != null && px != null) {
                ph = photoPic?.takeIf { it.width == slot.photoW && it.height == slot.photoH }
                    ?: Bitmap.createBitmap(slot.photoW, slot.photoH, Bitmap.Config.ARGB_8888).also { photoPic = it } // on a size change only
                ph.setPixels(px, 0, slot.photoW, 0, 0, slot.photoW, slot.photoH)
            }
            composer.composeInto(c, pic, req.orientation, r, st, slot.tools, footerFor(slot, st, r), bv, ph)
        }

        private fun footerFor(slot: Slot, st: LiveSettings, r: Readings): FooterInfo {
            val wallMs = footerWallMs(req, firstNs, slot.timeNs)
            val second = wallMs / 1000
            val f = footer
            val label = if (slot.highGain == req.highGain) req.rangeLabel else rangeLabelOf(if (slot.highGain) Gain.HIGH else Gain.LOW)
            if (f != null && st === footerSettings && second == footerSecond && f.loText == r.loText && f.hiText == r.hiText &&
                f.rangeLabel == label && f.difference == (r.diff != null)
            ) return f
            val ems = if (st.emissivity.isFinite()) st.emissivity else 0.0
            val amb = if (st.ambientC.isFinite()) st.ambientC else 0.0
            val time = if (f != null && second == footerSecond) f.timeText else timeFmt.format(Date(second * 1000))
            return FooterInfo(
                palette = st.palette, loText = r.loText, hiText = r.hiText, timeText = time,
                emissivityText = String.format(Locale.US, "ε %.2f", st.emissivity),
                calText = calBadgeText(req.calibrationFor(slot.highGain), emissivityToEms(ems), ambientToTu(amb)),
                rangeLabel = label, difference = r.diff != null,
            ).also { footer = it; footerSettings = st; footerSecond = second }
        }

        /** Once a second: the stats line, the state's counts and the free-space check. */
        private fun tick(now: Long) {
            val d = dropped.get()
            val rawBytes = counted?.count ?: 0L
            log.event("record_stats", mapOf("frames" to frames, "dropped" to d, "rawBytes" to rawBytes))
            _state.value = RecState.Recording(stem, req.timeMs, frames, d, req.raw, req.audio, (now - startNs) / 1_000_000)
            val free = try { freeBytes() } catch (_: Exception) { Long.MAX_VALUE }
            if (free < MIN_FREE_BYTES) stopReason.compareAndSet(null, LOW_SPACE)
            if (sink.bytes >= MAX_VIDEO_BYTES) stopReason.compareAndSet(null, SIZE_LIMIT)
            checkAudio()
            val changed = synchronized(changes) { changes.toList() }
            if (changed.size != changesSaved) {
                changesSaved = changed.size
                saveStart(stem, req, changed)
            }
        }

        /** Logs a failed microphone once (the recording goes on without sound). */
        private fun checkAudio() {
            if (audioLogged || !req.audio) return
            val e = sink.audioError ?: return
            audioLogged = true
            log.event("record_audio_failed", mapOf("stem" to stem, "error" to e))
        }

        /** Ends the files, then always goes Idle: a recorder that stayed busy would refuse every later recording. */
        private fun finish(error: String?) {
            val result = try {
                finishFiles(error)
            } catch (e: Throwable) {
                // Files not finished stay pending: the next start recovers the raw frames.
                runCatching { log.event("record_error", mapOf("stem" to stem, "reason" to "finish", "error" to e.toString())) }
                RecordResult(stem, INTERNAL, frames, dropped.get(), 0, ok = false, rawAsked = req.raw)
            }
            lastResult = result
            synchronized(this@Recorder) {
                active = null
                _state.value = RecState.Idle
            }
            _stopped.tryEmit(result)
            onStopped?.invoke(result)
        }

        private fun finishFiles(error: String?): RecordResult {
            val sinkOk = try { sink.end() } catch (_: Throwable) { false }
            val rawOk = try { raw?.close(); true } catch (_: Throwable) { false }
            checkAudio()
            val durationMs = if (frames > 0) (lastNs - firstNs) / 1_000_000 else 0
            // Keep what is whole: the MP4 when the muxer started and stopped cleanly, the .trv when it holds a frame.
            var videoKept = sinkOk && frames > 0
            var rawKept = raw != null && rawOk && rawFrames > 0
            val meta = req.meta.copy(
                kind = "video", stem = stem,
                timeIso = if (req.tapElapsedNs != 0L && frames > 0) isoTime(firstWallMs(req, firstNs)) else req.meta.timeIso, frames = if (videoKept) frames else rawFrames, durationMs = durationMs,
                audio = req.audio && sink.audioError == null,
                videoFile = if (videoKept) stem + CapturePart.VIDEO.suffix else null,
                rawFile = if (rawKept) stem + CapturePart.RAW_VIDEO.suffix else null,
                ok = error == null && videoKept && (raw == null || rawKept),
                error = error ?: if (!sinkOk) ENCODER_ERROR else if (raw != null && !rawOk) WRITE_ERROR else null,
                changedDuring = synchronized(changes) { changes.toList() },
            )
            var sidecarKept = true
            try {
                target.finish(if (videoKept || rawKept) meta.toJson() else "", videoKept, rawKept)
                startFile(stem)?.delete()
            } catch (e: SidecarException) {
                sidecarKept = false // the files are kept, and the start file for the recovery of the raw frames
                log.event("record_error", mapOf("stem" to stem, "reason" to "sidecar", "error" to e.toString()))
            } catch (e: Exception) {
                videoKept = false
                rawKept = false
                log.event("record_error", mapOf("stem" to stem, "reason" to "finish", "error" to e.toString()))
                runCatching { target.finish("", keepVideo = false, keepRaw = false) }
            }
            val ok = meta.ok && videoKept && sidecarKept
            picture?.recycle()
            val reason = stopReason.get() ?: USER
            val d = dropped.get()
            val sound = if (req.audio) sink.audioStats else null
            log.event("record_stop", mapOf(
                "reason" to reason, "frames" to frames, "dropped" to d, "durationMs" to durationMs, "ok" to ok,
                "video" to videoKept, "raw" to rawKept,
            ) + (if (sound != null) mapOf("audioMs" to sound.writtenMs, "audioLostMs" to sound.lostMs) else emptyMap()))
            return RecordResult(stem, reason, frames, d, durationMs, ok, videoKept, rawKept, sidecarKept, rawAsked = req.raw)
        }
    }

    private fun isoTime(ms: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(ms))

    private class WriteError(val reason: String, cause: Throwable) : Exception(cause)

    companion object {
        const val USER = "user"
        const val UNPLUGGED = "unplugged"

        /** The stream stopped without an unplug (USB link lost, stream stopped). */
        const val LINK_LOST = "link_lost"

        /** The camera connection failed. */
        const val FAILED = "failed"
        const val LOW_SPACE = "low_space"

        /** The MP4 reached [MAX_VIDEO_BYTES]. */
        const val SIZE_LIMIT = "size_limit"
        const val ENCODER_ERROR = "encoder_error"
        const val WRITE_ERROR = "write_error"

        /** The writer thread hit an exception it does not expect (a bug); it ends the recording as for an error. */
        const val INTERNAL = "internal"

        /** The app was closed (its view model cleared) while recording. */
        const val CLOSED = "closed"

        /** Recording stops below this much free space (Builder's call: 300 MB). */
        const val MIN_FREE_BYTES = 300L * 1024 * 1024

        /** Recording stops at this MP4 size: Android 10's muxer cannot go past 4 GB (4,294,967,296). */
        const val MAX_VIDEO_BYTES = 3_900_000_000L

        /** The video's nominal frame rate; the real one follows the camera (each frame keeps its own time). */
        const val FPS = 25

        /** Wall clock of the first recorded frame: the tap's wall time plus the wait for the frame (the tap time if unknown). */
        internal fun firstWallMs(req: RecordRequest, firstNs: Long): Long =
            if (req.tapElapsedNs == 0L) req.timeMs else req.timeMs + (firstNs - req.tapElapsedNs) / 1_000_000

        /** Wall clock of a frame taken at [slotNs], for the footer. */
        internal fun footerWallMs(req: RecordRequest, firstNs: Long, slotNs: Long): Long =
            firstWallMs(req, firstNs) + (slotNs - firstNs) / 1_000_000

        private const val SLOTS = 3
        private const val POLL_MS = 100L
        private const val TICK_NS = 1_000_000_000L
    }
}
