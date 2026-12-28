package io.github.mazengomaa.heatblend.live

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.blend.AlignInputs
import io.github.mazengomaa.heatblend.blend.BlendGeometry
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.BlendSettings
import io.github.mazengomaa.heatblend.blend.EdgeAlign
import io.github.mazengomaa.heatblend.blend.FramePairing
import io.github.mazengomaa.heatblend.blend.LatencyEstimator
import io.github.mazengomaa.heatblend.blend.PhoneCamInfo
import io.github.mazengomaa.heatblend.capture.NotEnoughSpaceException
import io.github.mazengomaa.heatblend.capture.PhotoJob
import io.github.mazengomaa.heatblend.capture.PhotoTaker
import io.github.mazengomaa.heatblend.capture.RawSource
import io.github.mazengomaa.heatblend.capture.RecState
import io.github.mazengomaa.heatblend.capture.RecordRequest
import io.github.mazengomaa.heatblend.capture.RecordResult
import io.github.mazengomaa.heatblend.capture.Recorder
import io.github.mazengomaa.heatblend.capture.captureMeta
import io.github.mazengomaa.heatblend.core.AlarmOnset
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.core.BlendMeta
import io.github.mazengomaa.heatblend.core.CalBadge
import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.DeviceInfo
import io.github.mazengomaa.heatblend.core.FirstFfcGate
import io.github.mazengomaa.heatblend.core.FlattenResult
import io.github.mazengomaa.heatblend.core.FocusEdges
import io.github.mazengomaa.heatblend.core.FocusState
import io.github.mazengomaa.heatblend.core.FocusTracker
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.GainPolicy
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.LiveStatus
import io.github.mazengomaa.heatblend.core.Material
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.SettleClock
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.SteadyMeter
import io.github.mazengomaa.heatblend.core.StreamStats
import io.github.mazengomaa.heatblend.core.TempLog
import io.github.mazengomaa.heatblend.core.TempLogView
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.ambientToTu
import io.github.mazengomaa.heatblend.core.calBadge
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.emissivityToEms
import io.github.mazengomaa.heatblend.core.frozenTick
import io.github.mazengomaa.heatblend.core.rangeLabelOf
import io.github.mazengomaa.heatblend.log.LogExporter
import io.github.mazengomaa.heatblend.render.BlendView
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.GAIN_AUTO
import io.github.mazengomaa.heatblend.usb.ShutterState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class Screen { Live, Settings, Console, Gallery, Viewer, DeviceInfo, Align }

/** The Align screen's switch: which picture shows. */
enum class AlignView { Thermal, Both, Photo }

/** The tool panel open on the live view (it replaces the readings panel); None shows the readings. */
enum class Panel { None, Palette, Measure, Range, Calibrate, Emissivity, Blend, Extras }

/** The Extras panel's tabs. */
enum class ExtrasTab(val label: String) { Log("Log"), Difference("Difference"), Focus("Focus") }

/** What asked to drop a temperature log that is not saved. */
enum class LogDrop { Start, Clear }

/** The Measure panel's sub-tabs (the panel never scrolls; each tab fits on its own). */
enum class MeasureTab(val label: String) {
    Tools("Tools"), Delta("Δ, line"), Markers("Markers"), Alarms("Alarms"), Flatten("Flatten"),
}

/**
 * The centre spot for the Calibrate and Emissivity panels, published at panel rate: [cameraC] is the camera's reading
 * in C before any user calibration (the mean of the steady window while [steady], else the latest frame); [steady]:
 * spread under 0.3 C over 2 s ([io.github.mazengomaa.heatblend.core.SteadyMeter]); [smallTarget]: the hottest spot is smaller
 * than the spot tool; [overRange]: the centre includes saturated pixels (never steady, no number); [gain]: the gain of
 * the frame it was read from.
 */
data class CalSample(
    val cameraC: Double, val steady: Boolean, val smallTarget: Boolean, val overRange: Boolean = false, val gain: Gain = Gain.HIGH,
)

/** What a drag from an empty part of the picture draws (a tap always adds a Spot). */
enum class DrawKind { Spot, Line, Box, Circle }

/** Measure sync (Blend): idle, recording motion until [untilMs] (elapsedRealtime), a measured lag to apply, or why not. */
sealed class SyncMeasure {
    object Idle : SyncMeasure()
    data class Recording(val untilMs: Long) : SyncMeasure()
    data class Measured(val lagMs: Int, val quality: Double) : SyncMeasure()
    data class Failed(val reason: String) : SyncMeasure()

    /** [Failed] reasons besides the estimator's own ([LatencyEstimator]). */
    companion object {
        const val FROZEN = "Frozen"
        const val NO_CAMERA = "NoCamera"
        const val TIMEOUT = "Timeout"
    }
}

/**
 * The live view's state. The camera link itself belongs to [CameraRuntime] (one per process); this model renders
 * frames off the main thread and publishes a bitmap, readings and status.
 *
 * Drawing: each new `frameSeq` runs [LiveRenderer.renderFrame] on Dispatchers.Default and copies the pixels into the
 * back one of two reused bitmaps (the one not on screen); then, on the main thread, that bitmap becomes the front one
 * and [frameTick] is bumped. Nothing is allocated per frame on the main thread, and the bitmap being drawn is never
 * written.
 *
 * Every render runs in the one render-loop coroutine (LiveRenderer's buffers are not thread-safe): new frames and
 * rerender signals (settings, tools, Δ pair, Freeze) are merged into a single flow. A rerender re-processes the held
 * frame while [frozen] (fresh = false) and takes a fresh snapshot otherwise. While frozen, new frames are ignored, and
 * a disconnect keeps the frozen picture and readings.
 *
 * Photo ([takePhoto]): the request rides the same loop. The first render after it that shows a picture (the next frame,
 * or at once for a frozen or held picture) copies the held raw frame, the pixels, readings, config and status into a
 * [PhotoJob] on the render thread; the JPEG, `.tir` and `.json` are made and saved on Dispatchers.IO.
 *
 * Video ([toggleRecording]): while the runtime's [Recorder] records, the loop renders every frame even when the Live
 * screen is not shown (Settings, background), and hands each fresh rendered picture (pixels, readings, the held raw
 * frame, SystemClock.elapsedRealtimeNanos at render) to the recorder, which never makes it wait. While frozen, each new
 * camera frame hands the frozen picture again with its raw frame (the video keeps the stream's rate, and the `.trv`
 * holds one record per video frame, the frozen one repeated: R5). Blank and shutter-calibration frames hand nothing: the video holds the last picture over the gap.
 *
 * Camera range: the gain comes from [CameraRuntime.connection] (its `gain` flow). Each fresh render reads the gain
 * first, then the `switching` flag; frames while switching are held like shutter frames (status "Switching range…").
 * The held frame keeps the gain it was taken in ([heldGain]): scale, calibration, flatten, over-range, photos and raw
 * frames all follow it, so a frozen picture stays right across a switch. In Auto, every fresh picture feeds
 * [GainPolicy] with the held raw frame on the render thread; a decision goes to the connection as a switch.
 *
 * Focus aid: while the Extras Focus tab is open, every frame-driven render feeds the held raw frame (never the shown
 * picture) to a [FocusTracker] on the render thread and publishes [focus]. Freeze, re-renders, Blend, Difference and
 * Smooth never feed it; Reset and a reconnect restart its best.
 */
class LiveViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext
    private val rt = CameraRuntime.get(app)
    private val log = rt.log

    val connState: StateFlow<ConnState> = rt.connection.connState
    val settings: StateFlow<LiveSettings> = rt.settings
    val tools: StateFlow<List<MeasureTool>> = rt.tools

    private val firstFfc = FirstFfcGate()
    @Volatile private var firstNonBlankMs = -1L // written by the render thread; -1 until the stream's first non-blank frame
    private var pictureLogged = false // render thread only: "picture_shown" logged for this stream

    // Render thread only: the config of the current render, rebuilt only when the settings or tools change.
    private var cfgSettings: LiveSettings? = null
    private var cfgTools: List<MeasureTool>? = null
    private var cfgPreview: RangeMode.Manual? = null
    private var cfgFlat: IntArray? = null
    private var cfgCal: SavedCalibration? = null
    private var cfgFlatEntry: FlattenState.Entry? = null
    private var cfgFlatClears = 0
    private val steadyMeter = SteadyMeter() // render thread only (not thread-safe): fed with the centre's camera C
    private var cfgGain: Gain? = null
    private var cfgDiff: DiffRef? = null
    private var cfgDiffLock: Double? = null
    private var renderConfig = RenderConfig(scale = TempScale(Gain.HIGH, settings.value.unit))
    private var renderGain = Gain.HIGH // render thread only: the gain of the render in progress
    private var switchingNow = false // render thread only: a gain switch was under way when this render began
    private val gainPolicy = GainPolicy() // render thread only

    /** The gain the held frame was taken in (written by the render thread when a fresh frame is accepted). */
    @Volatile private var heldGain = Gain.HIGH
    private var heldFlat: FlattenState.Entry? = null // render thread only: the held frame's flatten; a reconnect does not take it away
    private var heldFlatClears = 0 // render thread only: [FlattenState.userClears] then: the user's Clear does
    private var heldParams: CameraParams? = null // render thread only: what the held frame was measured with

    /** The camera parameters of the picture on screen; null before the first. Main thread. */
    private var shownParams by mutableStateOf<CameraParams?>(null)

    /** [s] with the emissivity, distance and ambient the picture on screen was measured with (a held one keeps its own). */
    fun measuredWith(s: LiveSettings): LiveSettings = shownParams?.on(s) ?: s

    private val renderer = LiveRenderer(
        rt.session::snapshotThermalTimed,
        { renderGain == Gain.HIGH },
        { !switchingNow && firstFfc.isOpen(rt.session.stats.calibrationFfcEventCount() > 0, SystemClock.elapsedRealtime()) },
        { renderConfig },
    )
    private val renderStats = RenderStats()
    private val settle = SettleClock()
    @Volatile private var resetPending = false
    private val rerender = Channel<Long>(Channel.CONFLATED)
    private var lastPanelRenderMs = Long.MIN_VALUE / 2 // render thread only
    private var rangeResetPending = false // render thread only: a new stream began while frozen; reset on its first fresh render
    private var lastAlarm: String? = null // render thread only: the last rendered alarm, carried through held frames
    // The last fps / settling a frozen frame tick published: written by the render thread, reset (-1) by onConnState
    // so a reconnect while frozen always publishes again.
    @Volatile private var tickFps = -1.0
    @Volatile private var tickSettling = false
    @Volatile private var tickHeldS: Int? = null
    private var frameShown = false // render thread only: the stream's last frame-driven render showed a picture
    private val alarmOnset = AlarmOnset() // main thread only

    // Render thread only: the last picture's readings, settings and tools, handed to the recorder again while frozen.
    private var heldReadings: Readings? = null
    private var heldSettings: LiveSettings? = null
    private var heldTools: List<MeasureTool> = emptyList()
    private var heldBlend: BlendView? = null // the Blend view and phone picture of the held frame (render thread)
    private var heldPhoto: Bitmap? = null
    private val heldRaw = RawSource { renderer.copyHeld(it) }

    // One double-buffered pair per picture size (sensor size, and 2x / 4x with Smooth picture), made on first use.
    private val bufferSets = java.util.concurrent.ConcurrentHashMap<Int, Array<Bitmap>>()
    @Volatile private var frontSet: Array<Bitmap> = bufferSet(W, H)
    @Volatile private var front = 0 // written only on the main thread, by renderOnce

    /** The pair of bitmaps for a picture of [w] x [h] (render thread, or the main thread in tests). */
    private fun bufferSet(w: Int, h: Int): Array<Bitmap> = bufferSets.getOrPut(w) {
        Array(2) { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }
    }

    /** The picture to draw (sensor orientation; 256 x 192, or 2x / 4x that with Smooth picture). Read it with [frameTick]. */
    val bitmap: Bitmap get() = frontSet[front]

    private val renderTimes = RenderTimes() // ms per render, for the "ui" log's renderMs
    private val loopTimes = RenderTimes() // the whole renderOnce up to the hand-off to the main thread (loopMs)
    private val blitTimes = RenderTimes() // of that: the picture and the phone picture into their bitmaps (blitMs)
    private val handoffTimes = RenderTimes() // the wait for the main thread's hand-off (handoffMs)
    private val pairErrors = RenderTimes() // how far the paired phone picture is from the time asked for (pairMs)

    // Blend: the phone picture paired with the thermal one, double-buffered like [bitmap]. The render thread fills
    // photos[1 - photoFront]; the main thread swaps photoFront in the same hand-off that swaps [front], so the two
    // pictures always change together. A re-render of the held frame keeps its photo.
    private val photos = arrayOfNulls<Bitmap>(2)
    private val photoOk = BooleanArray(2)
    private val photoTimeNs = LongArray(2)
    @Volatile private var photoFront = 0

    /** Tests: the time of the phone frame paired with the picture on screen, or null. */
    internal fun photoTimeForTest(): Long? = photoFront.let { if (photoOk[it]) photoTimeNs[it] else null }

    /** The phone picture paired with [bitmap] (sensor orientation of the phone camera), or null. Read with [frameTick]. */
    val photo: Bitmap? get() = photoFront.let { if (photoOk[it]) photos[it] else null }

    @Volatile private var rotationNow = 0 // the render thread copy of [displayRotation]

    /** The screen rotation (Display.getRotation quarter turns); set by the Live and Align screens. Main thread. */
    var displayRotation: Int = 0
        set(v) { field = v; rotationNow = v }

    // Render thread only: the blend view for captures, made again only when the settings, rotation or camera change.
    private var bvSettings: BlendSettings? = null
    private var bvRotation = -1
    private var bvFlip = false
    private var bvInfo: PhoneCamInfo? = null
    private var bvView: BlendView? = null

    private fun renderBlendView(st: LiveSettings): BlendView? {
        val b = st.blend
        val flip = st.orientation.flipX
        val info = rt.phoneFrames.info.value
        val r = rotationNow
        if (b !== bvSettings || r != bvRotation || flip != bvFlip || info !== bvInfo) {
            bvSettings = b; bvRotation = r; bvFlip = flip; bvInfo = info
            bvView = blendView(b, r, flip, info)
        }
        return bvView
    }

    /** Blend drawing state for the settings ([flipX]: "Flip left-right"), rotation and phone camera; null in Thermal mode. Not per frame. */
    fun blendView(b: BlendSettings, rotation: Int, flipX: Boolean, info: PhoneCamInfo?): BlendView? {
        if (b.mode == BlendMode.Thermal) return null
        return BlendView(b.mode, b.opacity, BlendGeometry.forDisplay(alignmentOf(b, info), rotation), photoRotationDeg(rotation, info), b.pipCorner, flipX)
    }

    /** The saved alignment, or the default from the phone camera optics (portrait frame). */
    fun alignmentOf(b: BlendSettings, info: PhoneCamInfo?): BlendAlignment = b.alignment
        ?: BlendGeometry.defaultAlignment(info?.hfovDeg ?: 0.0, info?.focalMm ?: 0.0, info?.sensorWidthMm ?: 0.0, b.thermalBelow)

    /** Turns the phone picture upright on a screen at [rotation] quarter turns (back camera). */
    fun photoRotationDeg(rotation: Int, info: PhoneCamInfo?): Int = Math.floorMod((info?.sensorOrientation ?: 90) - rotation * 90, 360)

    /** The phone camera stopped on an error and is being tried again: Blend shows the thermal picture alone. */
    val phoneCamFailed: StateFlow<Boolean> get() = rt.phoneCamFailed

    /** The CAMERA permission was answered: Blend can use the phone camera now. */
    fun onCameraPermission() = rt.updatePhoneCam()

    /**
     * The live screen's camera request was answered ([blocked]: denied for good): connects the USB camera, which needs
     * it too, and turns on the blend mode that asked for it, if one did.
     */
    fun onCameraAnswer(granted: Boolean, blocked: Boolean) {
        log.event("camera_permission", mapOf("granted" to granted, "blocked" to blocked))
        setBlocked(Manifest.permission.CAMERA, blocked)
        work.blendAsked?.let { m ->
            work.blendAsked = null
            work.blendDenied = !granted
            if (granted) setBlend { it.copy(mode = m) }
        }
        if (connState.value != ConnState.Streaming) connect("camera_permission")
        onCameraPermission()
    }

    val phoneInfo: StateFlow<PhoneCamInfo?> get() = rt.phoneFrames.info

    /** Whether the app may use the phone camera (Blend). */
    val cameraAllowed: Boolean
        get() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun setBlend(f: (BlendSettings) -> BlendSettings) = updateSettings { it.copy(blend = f(it.blend)) }

    /**
     * [setBlend] for one step of a slider drag: shown at once, saved and logged by [commitSettings] when the drag ends
     * (a save and two log lines per step made the drag stutter and filled the log).
     */
    fun previewBlend(f: (BlendSettings) -> BlendSettings) = rt.updateSettings(false) { it.copy(blend = f(it.blend)) }

    fun commitSettings() = rt.commitSettings()

    /** Next corner for the PiP inset (a tap on it). */
    fun nextPipCorner() = setBlend { it.copy(pipCorner = (it.pipCorner + 1) % 4) }

    /**
     * Align screen Auto-align: [EdgeAlign] on the newest thermal frame, or the frozen one (display orientation [o]), and
     * the phone picture on screen, starting from [start] (screen frame). Null when there is no phone picture yet.
     * Main thread; the search runs on Dispatchers.Default. Logs `auto_align`.
     */
    suspend fun autoAlign(o: Orientation, rotation: Int, start: BlendAlignment): EdgeAlign.Result? {
        val ph = photo ?: return null
        val w = ph.width
        val h = ph.height
        val argb = IntArray(w * h).also { ph.getPixels(it, 0, w, 0, 0, w, h) } // now: the render thread reuses this bitmap
        val rotDeg = photoRotationDeg(rotation, phoneInfo.value)
        val t0 = SystemClock.elapsedRealtime()
        val r = withContext(Dispatchers.Default) {
            val raw = if (frozenFlag) heldFrameCopy() ?: return@withContext null
                else ShortArray(W * H).also { rt.session.snapshotThermal(it) }
            val lum = AlignInputs.photoLum(argb, w, h, rotDeg)
            // Without the flip: the saved alignment is the unmirrored one, as the phone camera sees the scene.
            EdgeAlign.align(AlignInputs.thermalC(raw, o.copy(flipX = false)), o.displayWidth(), o.displayHeight(), lum.values, lum.width, lum.height, start)
        } ?: return null
        val ok = r as? EdgeAlign.Result.Ok
        val refused = r as? EdgeAlign.Result.Refused
        log.event("auto_align", mapOf(
            "ok" to (ok != null), "reason" to refused?.reason, "score" to (ok?.score ?: refused?.score),
            "ratio" to (ok?.ratio ?: refused?.ratio), "confidence" to ok?.confidence,
            "startScale" to start.scale, "startDx" to start.dx, "startDy" to start.dy, "ms" to SystemClock.elapsedRealtime() - t0,
        ))
        return r
    }

    private val heldRequest = AtomicReference<CompletableDeferred<ShortArray>?>(null)

    /** A copy of the frame on screen (raw), made by the render loop; null when no render came. */
    private suspend fun heldFrameCopy(): ShortArray? {
        val d = CompletableDeferred<ShortArray>()
        heldRequest.set(d)
        requestRerender()
        return withTimeoutOrNull(PHOTO_WAIT_MS) { d.await() }
    }

    /** Measure sync state; Main thread. */
    var syncMeasure by mutableStateOf<SyncMeasure>(SyncMeasure.Idle)
        internal set // tests put the Align screen in a state

    @Volatile private var syncRecording = false
    @Volatile private var syncResetPending = false
    @Volatile private var syncGen = 0 // bumped on the main thread at every start and end: a late result of an older run is dropped
    private var syncTimeout: Job? = null // main thread only
    // Render thread only: the motion signals being recorded (made at each start: one measurement per tap).
    private var syncTT = LongArray(0); private var syncTM = DoubleArray(0); private var syncTN = 0
    private var syncPT = LongArray(0); private var syncPM = DoubleArray(0); private var syncPN = 0
    private var syncPrevRaw: ShortArray? = null
    private var syncPrevLum: FloatArray? = null
    private var syncLum = FloatArray(0)
    private var syncLastPhoneNs = 0L
    private var syncStartNs = 0L

    /**
     * "Measure sync": records [SYNC_MEASURE_MS] of motion in both pictures, then offers the measured offset. It ends with a
     * message when no pictures can come (frozen, unplugged) or none came in time. Main thread.
     */
    fun measureSync() {
        if (syncRecording) return
        val why = if (frozenFlag) SyncMeasure.FROZEN else if (connState.value != ConnState.Streaming) SyncMeasure.NO_CAMERA else null
        if (why != null) {
            syncMeasure = SyncMeasure.Failed(why)
            return
        }
        syncGen++
        syncMeasure = SyncMeasure.Recording(SystemClock.elapsedRealtime() + SYNC_MEASURE_MS)
        syncResetPending = true
        syncRecording = true
        syncTimeout = viewModelScope.launch {
            delay(SYNC_MEASURE_MS + SYNC_GRACE_MS)
            abortSync(SyncMeasure.TIMEOUT)
        }
    }

    /** Main thread: no measurement runs any more. */
    private fun endSync() {
        syncGen++
        syncRecording = false
        syncTimeout?.cancel()
    }

    /** Main thread: ends a running measurement with [reason]. */
    private fun abortSync(reason: String) {
        if (!syncRecording) return
        endSync()
        syncMeasure = SyncMeasure.Failed(reason)
        log.event("sync_measured", mapOf("ok" to false, "reason" to reason))
    }

    /** Apply ([apply]) or drop the measured offset, or cancel a running measurement. Logs `sync_measured` for a result. Main thread. */
    fun finishSync(apply: Boolean) {
        val m = syncMeasure as? SyncMeasure.Measured
        endSync()
        syncMeasure = SyncMeasure.Idle
        if (m == null) return
        if (apply) setBlend { it.copy(syncMs = m.lagMs.coerceIn(BlendSettings.MIN_SYNC_MS, BlendSettings.MAX_SYNC_MS)) }
        log.event("sync_measured", mapOf("lagMs" to m.lagMs, "quality" to m.quality, "applied" to apply))
    }

    /** Render thread, after a fresh rendered frame while measuring: one thermal motion value, and one per new phone frame. */
    private suspend fun syncSample() {
        val gen = syncGen
        val n = SYNC_MEASURE_MS.toInt() / 20 // room for 50 fps
        if (syncResetPending) {
            syncResetPending = false
            syncTT = LongArray(n); syncTM = DoubleArray(n); syncTN = 0
            syncPT = LongArray(n); syncPM = DoubleArray(n); syncPN = 0
            syncPrevRaw = null; syncPrevLum = null
            syncLum = FloatArray(SYNC_LUM_W * SYNC_LUM_H)
            syncStartNs = renderer.heldTimeNs
            syncLastPhoneNs = syncStartNs
        }
        val raw = renderer.heldFrame
        val prev = syncPrevRaw
        if (prev != null && syncTN < n) {
            var s = 0L
            for (i in raw.indices) s += abs((raw[i].toInt() and 0xFFFF) - (prev[i].toInt() and 0xFFFF))
            syncTT[syncTN] = renderer.heldTimeNs; syncTM[syncTN] = s / 64.0 / raw.size; syncTN++
        }
        syncPrevRaw = (prev ?: ShortArray(W * H)).also { raw.copyInto(it) }
        val ring = rt.phoneFrames.frames
        while (true) {
            val slot = ring.acquireAfter(syncLastPhoneNs)
            if (slot < 0) break
            try {
                val w = ring.width(slot); val h = ring.height(slot); val px = ring.pixels(slot)
                for (gy in 0 until SYNC_LUM_H) for (gx in 0 until SYNC_LUM_W) {
                    val c = px[(gy * h / SYNC_LUM_H) * w + gx * w / SYNC_LUM_W]
                    syncLum[gy * SYNC_LUM_W + gx] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) / 256f
                }
                syncLastPhoneNs = ring.timeNs(slot)
            } finally {
                ring.release(slot)
            }
            val pl = syncPrevLum
            if (pl != null && syncPN < n) {
                syncPT[syncPN] = syncLastPhoneNs; syncPM[syncPN] = LatencyEstimator.meanAbsDiff(syncLum, pl, syncLum.size); syncPN++
            }
            syncPrevLum = (pl ?: FloatArray(syncLum.size)).also { syncLum.copyInto(it) }
        }
        if (renderer.heldTimeNs - syncStartNs < SYNC_MEASURE_MS * 1_000_000L) return
        val r = LatencyEstimator.estimate(syncTT, syncTM, syncTN, syncPT, syncPM, syncPN)
        val ended = withContext(Dispatchers.Main) {
            if (gen != syncGen) return@withContext true // cancelled or ended meanwhile
            endSync()
            syncMeasure = when (r) {
                is LatencyEstimator.Result.Ok -> SyncMeasure.Measured(r.lagMs, r.quality)
                is LatencyEstimator.Result.Refused -> SyncMeasure.Failed(r.reason)
            }
            false
        }
        if (!ended && r is LatencyEstimator.Result.Refused) {
            log.event("sync_measured", mapOf("ok" to false, "reason" to r.reason, "thermalFrames" to syncTN, "phoneFrames" to syncPN))
        }
    }

    /**
     * Render thread: pairs the phone frame nearest the held frame time minus syncMs into photos[1 - photoFront].
     * [timeNs] overrides the held frame time (screenshots). True when a photo was paired.
     */
    private fun pairPhoto(st: LiveSettings, timeNs: Long = renderer.heldTimeNs): Boolean {
        if (st.blend.mode == BlendMode.Thermal) return false
        val ring = rt.phoneFrames.frames
        val slot = FramePairing.acquire(ring, timeNs, st.blend.syncMs)
        if (slot < 0) return false
        val back = 1 - photoFront
        try {
            val w = ring.width(slot)
            val h = ring.height(slot)
            var b = photos[back]
            if (b == null || b.width != w || b.height != h) { // only when the camera picture size changes
                b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                photos[back] = b
            }
            b.setPixels(ring.pixels(slot), 0, w, 0, 0, w, h)
            photoTimeNs[back] = ring.timeNs(slot)
            photoOk[back] = true
        } finally {
            ring.release(slot)
        }
        rt.onPhonePicture()
        return true
    }
    private val _frameTick = mutableIntStateOf(0)

    /** Bumped after each new picture; reading it inside a draw block redraws on every frame. */
    val frameTick: State<Int> = _frameTick

    /** False until the first picture since the app started: the screen shows "Waiting for picture..." instead. */
    var hasPicture by mutableStateOf(false)
        private set
    var status by mutableStateOf(LiveStatus(0.0, rangeLabelOf(Gain.HIGH), calibrating = false, settling = false, blank = true))
        private set
    private val _extremes = mutableStateOf<Readings?>(null)

    /** Every frame's readings, for the markers. Read it only inside a draw block (it changes at frame rate). */
    val extremes: State<Readings?> = _extremes

    /**
     * The same readings at most [PANEL_INTERVAL_MS] apart (and after every settings or tools change), for the text
     * panels, tool rows and the profile graph (readable, and cheap to recompose).
     */
    var panelReadings by mutableStateOf<Readings?>(null)
        private set

    /** The centre spot for Calibrate / Emissivity, at panel rate; null while there is no live picture. Main thread. */
    var calSample by mutableStateOf<CalSample?>(null)
        internal set // screenshot tests set it

    private val _alarmOnsets = mutableIntStateOf(0)

    /** Incremented once each time the alarm turns on (not per frame); the UI performs the haptic tick on a change. */
    val alarmOnsets: State<Int> = _alarmOnsets

    private val _frozen = mutableStateOf(false)
    @Volatile private var frozenFlag = false // the render thread's copy of [frozen]

    /** Freeze: picture and readings hold the current frame; settings and tool edits still re-render it. Main thread. */
    var frozen: Boolean
        get() = _frozen.value
        set(v) {
            if (v == frozenFlag) return
            frozenFlag = v
            _frozen.value = v
            log.event("freeze", mapOf("on" to v))
            if (v) {
                logActive?.gap(SystemClock.elapsedRealtime(), "Freeze")
                abortSync(SyncMeasure.FROZEN)
            }
            if (!v) { // the reference stayed with the frozen frame; the camera may have reconnected or changed its gain since
                val lost = (if (connectedWhileFrozen) diffRefs.onConnect() else null) ?: diffRefs.onGain(rt.connection.gain.value)
                connectedWhileFrozen = false
                if (lost != null) { showCaptureMessage(lost); syncDiff() }
                calSample = null // from before the freeze, maybe of another gain
            }
            if (!v && connState.value != ConnState.Streaming) { // unfrozen while unplugged: back to the waiting status
                status = status.copy(frozen = false, alarm = null, blank = true)
                alarmOnset.reset()
            }
            requestRerender()
        }

    fun toggleFreeze() { frozen = !frozen }

    var fullScreen by mutableStateOf(false)

    private val _panel = mutableStateOf(Panel.None)

    /** Calibrate / Find emissivity work in progress: survives rotation, cleared when its panel closes. */
    val work = PanelWork()

    /** The open tool panel (rail buttons toggle it). Logged on change. Main thread. */
    var panel: Panel
        get() = _panel.value
        set(v) {
            if (v == _panel.value) return
            _panel.value = v
            work.onPanel(v)
            log.event("panel", mapOf("panel" to v.name))
            updateFocusOpen()
        }

    /** Close or Back in the open panel. Calibrate and Find emissivity are opened from Settings > Measuring only, so they go back there. */
    fun closePanel() {
        val was = panel
        panel = Panel.None
        if (was == Panel.Calibrate || was == Panel.Emissivity) {
            screen = Screen.Settings
            settingsPage = SettingsPage.Measuring
        }
    }

    /** Opens [p], or closes it if it is already open. */
    fun togglePanel(p: Panel) { panel = if (panel == p) Panel.None else p }

    /**
     * Measure > Tools > Draw: touches on the live picture add, move and remove tools. Off at every start, so touching the
     * picture by accident does nothing.
     */
    var drawTools by mutableStateOf(false)

    /** Touches on the picture edit the tools now: Draw is on, or Find emissivity > Tape asks for two spots. */
    val touchEdits: Boolean get() = drawTools || panel == Panel.Emissivity && work.emissivity.method == EmsMethod.Tape

    /** The shape a drag from empty draws. */
    var drawKind by mutableStateOf(DrawKind.Spot)

    /** The Measure panel's open sub-tab (kept while the panel is closed). */
    var measureTab by mutableStateOf(MeasureTab.Tools)
    private val _screen = mutableStateOf(Screen.Live)

    /** The screen in front. The phone camera (Blend) runs only behind Live and Align (see [CameraRuntime.updatePhoneCam]). */
    var screen: Screen
        get() = _screen.value
        set(v) {
            if (v == Screen.Align && screen != Screen.Align) openAlignEdit()
            if (v != Screen.Align) dropAlignEdit()
            if (v == Screen.Live) settingsPage = null
            _screen.value = v
            updatePhoneVisible()
        }

    /** The open Settings page; null = the menu. Kept behind Device info and the console, cleared on the live picture. */
    var settingsPage by mutableStateOf<SettingsPage?>(null)
    private var foreground = false // main thread only

    /** The live view is in front of the user (messages count down only then). */
    private val liveVisible = MutableStateFlow(false)

    private fun updatePhoneVisible() {
        liveVisible.value = foreground && screen == Screen.Live
        rt.setPhoneVisible(foreground && (screen == Screen.Live || screen == Screen.Align))
    }

    // The Align screen's edit, in the portrait frame so a rotation keeps it; dropped when the screen is left. Main thread.
    private var alignMoved by mutableStateOf<BlendAlignment?>(null)
    private var alignWasReset by mutableStateOf(false)
    private var alignOpenSyncMs = 0 // what Cancel goes back to

    /** The picture(s) the Align screen shows. */
    var alignView by mutableStateOf(AlignView.Both)

    /** A phone picture has shown since the Align screen opened, and the phone camera has not failed since. */
    var alignReady by mutableStateOf(false)
        internal set // tests put the Align screen in a state

    /** The alignment the Align screen shows: as moved, else the default after a Reset, else the one in use (portrait frame). */
    val alignNow: BlendAlignment
        get() = alignMoved ?: settings.value.blend.let { alignmentOf(if (alignWasReset) it.copy(alignment = null) else it, phoneInfo.value) }

    private fun openAlignEdit() {
        alignOpenSyncMs = settings.value.blend.syncMs
        alignView = AlignView.Both
        alignReady = photo != null && !phoneCamFailed.value
    }

    private fun dropAlignEdit() {
        alignMoved = null
        alignWasReset = false
    }

    /** The photo was moved or sized to [a] (portrait frame); nothing is stored until [saveAlign]. */
    fun moveAlign(a: BlendAlignment) {
        alignMoved = a
    }

    /** Previews the default alignment; nothing is deleted until [saveAlign]. */
    fun resetAlign() {
        alignMoved = null
        alignWasReset = true
    }

    /** Keeps the alignment as shown, and the sync, and goes back to Live. Unchanged, the alignment stays as it was. Logs `align_saved`. */
    fun saveAlign() {
        val a = alignMoved
        if (a != null) {
            setBlend { it.copy(alignment = a) }
            log.event("align_saved", mapOf("scale" to a.scale, "dx" to a.dx, "dy" to a.dy, "source" to "manual"))
        } else if (alignWasReset) {
            setBlend { it.copy(alignment = null) }
            log.event("align_saved", mapOf("source" to "reset"))
        }
        commitSettings()
        screen = Screen.Live
    }

    /** Alignment and sync as they were when the screen opened, no sync measurement any more, and back to Live. The opacity stays. */
    fun cancelAlign() {
        finishSync(false)
        if (settings.value.blend.syncMs != alignOpenSyncMs) setBlend { it.copy(syncMs = alignOpenSyncMs) } else commitSettings()
        screen = Screen.Live
    }

    var logMessage by mutableStateOf("")
        private set

    private val _extrasTab = mutableStateOf(ExtrasTab.Log)

    /** The Extras panel's open tab (kept while the panel is closed). */
    var extrasTab: ExtrasTab
        get() = _extrasTab.value
        set(v) {
            _extrasTab.value = v
            updateFocusOpen()
        }

    // Focus aid: the tracker is the render thread's (not thread-safe); the main thread only sets these flags.
    private var focusTracker = FocusTracker() // render thread only
    private val focusEdgeFinder = FocusEdges() // render thread only
    @Volatile private var focusOpenFlag = false
    private val focusFresh = java.util.concurrent.atomic.AtomicBoolean(false) // a new tracker at the next scored render
    private val focusResetRequest = java.util.concurrent.atomic.AtomicBoolean(false)
    // The render thread's copies, for the `focus` log on close; written with [_focus] under [focusLock].
    private var focusBest: Double? = null
    private var focusResets = 0
    private var focusWhy: Map<String, Any?> = emptyMap() // the close line's other fields, see [focusSample]
    // Bumped (under [focusLock]) on every clear: a render that began before it drops its result instead of publishing
    // a stale score after an unplug, close or Reset.
    private var focusGen = 0
    private val focusLock = Any()

    /** Tests: tracker updates so far (render thread), and a hook run between scoring and publishing. */
    @Volatile internal var focusUpdatesForTest = 0
    @Volatile internal var focusBeforePublishForTest: (() -> Unit)? = null
    private val _focus = MutableStateFlow<FocusState?>(null)
    private val _focusOpen = mutableStateOf(false)

    /** The focus aid's state while the Focus tab is open and the camera streams; null otherwise or until a frame is scored. */
    val focus: StateFlow<FocusState?> = _focus

    /**
     * The sharp edges of the last scored frame (sensor indices, see [FocusEdges]); null when [focus] is, and while the
     * focus is under [LiveSettings.focusEdgesFrom] % of a known best. Any thread.
     */
    @Volatile var focusEdges: IntArray? = null
        private set

    /** The Extras Focus tab is open: the live picture shows the scored area. Main thread. */
    val focusOpen: Boolean get() = _focusOpen.value

    private fun updateFocusOpen() = setFocusOpen(panel == Panel.Extras && extrasTab == ExtrasTab.Focus)

    /**
     * Starts (a new tracker) or stops the focus aid. Logs `focus` on a change: `{"open":true}`, then
     * `{"open":false,"best":<score>,"resets":<n>,...}` (fields: README). Main thread.
     */
    fun setFocusOpen(open: Boolean) {
        if (open == focusOpenFlag) return
        focusOpenFlag = open
        _focusOpen.value = open
        val best: Double?
        val resets: Int
        val why: Map<String, Any?>
        synchronized(focusLock) {
            best = focusBest
            resets = focusResets
            why = focusWhy
            // Before the bump: a render that sees the new generation also sees the request for a fresh tracker.
            if (open) focusFresh.set(true)
            clearFocusLocked()
            focusBest = null
            focusResets = 0
            focusWhy = emptyMap()
        }
        if (open) {
            log.event("focus", mapOf("open" to true))
        } else {
            log.event("focus", mapOf("open" to false, "best" to best, "resets" to resets) + why)
        }
    }

    /** Hold [focusLock]: no score shown, and a render in progress publishes nothing. */
    private fun clearFocusLocked() {
        focusGen++
        _focus.value = null
        focusEdges = null
    }

    private fun clearFocus() = synchronized(focusLock) { clearFocusLocked() }

    /** Reset (and a reconnect): the best starts again at the next scored frame (handed to the render thread). */
    fun resetFocus() {
        focusResetRequest.set(true)
        clearFocus()
    }

    /** Render thread, after a frame-driven render while the Focus tab is open: scores the held raw frame. */
    private fun focusSample(result: RenderResult, g: Gain) {
        val gen = synchronized(focusLock) { focusGen }
        if (focusFresh.getAndSet(false)) {
            focusTracker = FocusTracker()
            focusResetRequest.set(false)
        }
        val t = focusTracker
        if (focusResetRequest.getAndSet(false)) t.reset()
        val st = when (result) {
            RenderResult.Rendered -> t.update(renderer.heldFrame, false, g, settings.value.focusLimitHigh)
            RenderResult.HeldCalibrating -> t.update(renderer.heldFrame, true, g, settings.value.focusLimitHigh) // shutter: skipped, and ~1 s after it
            else -> t.state
        }
        val edges = when {
            result != RenderResult.Rendered -> focusEdges
            st?.edgesFrom(settings.value.focusEdgesFrom) == true ->
                focusEdgeFinder.find(renderer.heldFrame, g, FocusEdges.shareFrom(settings.value.focusEdgesFrom))
            else -> null
        }
        focusUpdatesForTest++
        focusBeforePublishForTest?.invoke()
        synchronized(focusLock) {
            if (gen != focusGen || !focusOpenFlag || connState.value != ConnState.Streaming) return
            focusBest = st?.best
            focusResets = t.resets
            focusWhy = mapOf(
                "score" to st?.score, "noiseFloor" to FocusTracker.noiseFloor(g, settings.value.focusLimitHigh), "sceneDiff" to t.lastSceneDiff,
                "resetsScene" to t.sceneResets, "resetsGain" to t.gainResets,
            )
            _focus.value = st
            focusEdges = edges
        }
    }

    /**
     * Screenshot tests only (the JVM has no camera): shows [s] in the Focus tab as if the camera streamed, with [edges]. Main thread.
     */
    internal fun showFocusForTest(s: FocusState?, edges: IntArray? = null) {
        focusEdges = edges
        focusStreamingForTest = true
        _focus.value = s
    }

    /** Screenshot tests only: the Focus tab shows [focus] although no camera streams. */
    internal var focusStreamingForTest by mutableStateOf(false)
        private set

    /** Temperature log: the source keys ticked (LOG_HOT...) and the interval, for the next Start. Main thread. */
    var logPicks by mutableStateOf(setOf(LOG_HOT, LOG_COLD, LOG_CENTRE))
    var logIntervalMs by mutableStateOf(TempLog.DEFAULT_INTERVAL_MS)

    /** The running or the last temperature log (null before the first Start), and whether it runs. Main thread. */
    var tempLog by mutableStateOf<TempLog?>(null)
        private set
    var logRunning by mutableStateOf(false)
        private set

    /** The log's graph and min / max / last, refreshed at each sample (made on the render thread). */
    var logView by mutableStateOf<TempLogView?>(null)
        private set

    /** The Log tab's last outcome ("Saved Documents/HeatBlend/HeatBlend_log_....csv"); null = none. Main thread. */
    var logCsvMessage by mutableStateOf<String?>(null)
        private set
    private var logSavedTaken by mutableStateOf(0) // the samples of [tempLog] that are in a saved CSV

    /** The log has samples that no saved CSV holds. Main thread. */
    val logUnsaved: Boolean
        get() {
            logView // its refresh at each sample tells the UI to look again
            return (tempLog?.taken ?: 0) > logSavedTaken
        }

    /** Start or Clear was tapped with an unsaved log: the Log tab asks before it is dropped; null = nothing to ask. */
    var logDropAsk by mutableStateOf<LogDrop?>(null)
    @Volatile private var logActive: TempLog? = null // the render thread's copy while running
    private var logValuesBuf = DoubleArray(0) // render thread only
    private var logBoundsBuf = BooleanArray(0) // render thread only

    private val diffRefs = DiffReference() // main thread
    private var connectedWhileFrozen = false // main thread: the reference goes when the picture is unfrozen

    /** Difference mode's reference (null = off) and its locked range (±shown C; null = auto). Main thread. */
    var diffRef by mutableStateOf<DiffRef?>(null)
        private set
    var diffLockC by mutableStateOf<Double?>(null)
        private set
    @Volatile private var diffActive: DiffRef? = null // the render thread's copies
    @Volatile private var diffLockActive: Double? = null
    private val refRequest = java.util.concurrent.atomic.AtomicBoolean(false)

    /** "Saved HeatBlend_..." or why a photo failed, shown over the picture until it was visible for [CAPTURE_MESSAGE_MS]; null = none. Main thread. */
    var captureMessage by mutableStateOf<String?>(null)
        internal set // screenshot tests set it

    private var captureMessageJob: Job? = null // main thread only
    private val photoTaker by lazy { PhotoTaker(rt.captureStore) }
    private val photoRequest = AtomicReference<PhotoRequest?>(null)

    /** The recording in progress (stem, counts, elapsed time; refreshed once a second), null when none. Main thread. */
    var recording by mutableStateOf<RecState.Recording?>(null)
        internal set // screenshot tests set it

    private var recordStarting = false // main thread only: a start is on its way (a second tap waits for it)

    /**
     * Whether raw frames may be recorded: false in the Mix and Photo blend modes, which hides the "Raw data" switch and
     * records the MP4 only.
     */
    var rawAllowed by mutableStateOf(true)
        private set
    private val appVersion: String by lazy {
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" } catch (_: Exception) { "?" }
    }

    init {
        restoreLog()
        viewModelScope.launch(Dispatchers.Default) { renderLoop() }
        viewModelScope.launch(Dispatchers.Default) { uiStatsLoop() }
        viewModelScope.launch { connState.collect(::onConnState) }
        viewModelScope.launch {
            settings.collect {
                rawAllowed = it.blend.mode != BlendMode.Mix && it.blend.mode != BlendMode.Photo
                requestRerender()
            }
        }
        viewModelScope.launch { rt.tools.collect { requestRerender() } }
        viewModelScope.launch { rt.flatten.bByGain.collect { requestRerender() } }
        viewModelScope.launch { rt.deltaPairFlow.collect { requestRerender() } }
        viewModelScope.launch { rt.calibrations.collect { requestRerender() } }
        viewModelScope.launch {
            rt.connection.gain.collect { g ->
                if (!frozenFlag) { // a frozen picture keeps its reference
                    diffRefs.onGain(g)?.let(::showCaptureMessage)
                    syncDiff()
                }
                work.calibrate.onGain(g)
                requestRerender()
            }
        }
        // The centre is not the scene during a switch: nothing "Steady" to take (a frozen picture keeps its own).
        viewModelScope.launch { rt.connection.switching.collect { if (it && !frozenFlag) calSample = null } }
        viewModelScope.launch { rt.recorder.state.collect { recording = it as? RecState.Recording } }
        viewModelScope.launch { rt.recorder.stopped.collect(::recordingDone) }
        viewModelScope.launch { phoneCamFailed.collect { if (it) alignReady = false } }
    }

    /** The saved calibration per gain; collect it in the UI. */
    val calibrations: StateFlow<Map<Gain, SavedCalibration>> = rt.calibrations

    /** The gain the camera runs in now (Calibrate and Flatten work on it). */
    val currentGain: Gain get() = gain

    /** The range label of [currentGain]: "Normal" (HIGH gain) or "High" (LOW gain). */
    val rangeLabel: String get() = rangeLabelOf(gain)

    /** Camera range: Auto, or a fixed Normal / High (persisted; applied at once while streaming, else after the next connect). */
    fun setRangeLock(l: RangeLock) = updateSettings { it.copy(rangeLock = l) }

    /** The camera's gain as a flow (collect it in the UI). */
    val gainFlow: StateFlow<Gain> = rt.connection.gain

    /** A camera range switch is under way (collect it in the UI). */
    val gainSwitching: StateFlow<Boolean> = rt.connection.switching

    /** "Shutter now": the camera's manual shutter (FFC), retried while the camera says "not now" (up to 60 s). */
    fun shutterNow() = rt.connection.manualShutter()

    /** The newest "Shutter now" request (collect it in the UI). */
    val shutterState: StateFlow<ShutterState> = rt.connection.shutterState
    val holdFailed: StateFlow<Boolean> = rt.connection.holdFailed

    /** Holds the camera's auto shutter off for 2 min ([on]), or ends the hold; the status line shows the time left. */
    fun setShutterHold(on: Boolean) = rt.connection.holdAutoShutter(on)

    /** The Device info screen's newest camera read (null until one succeeded) and the stream stats taken with it. Main thread. */
    var deviceInfo by mutableStateOf<DeviceInfo?>(null)
        internal set // screenshot tests set it
    var deviceStats by mutableStateOf<StreamStats.Snapshot?>(null)
        internal set // screenshot tests set it

    /** A Device info read is on its way (Refresh waits). Main thread. */
    var deviceInfoReading by mutableStateOf(false)
        private set

    /** The app's version name, for the Device info screen. */
    val versionName: String get() = appVersion

    /**
     * Reads the device info on the command thread ([opened]: the screen just opened, logged as `device_info`; else
     * Refresh, not logged). Without a streaming camera nothing changes: the last read stays.
     */
    fun readDeviceInfo(opened: Boolean) {
        if (deviceInfoReading) return
        deviceInfoReading = true
        viewModelScope.launch {
            try {
                rt.connection.readDeviceInfo(logIt = opened)?.let {
                    deviceInfo = it
                    deviceStats = rt.session.stats.snapshot()
                }
            } finally {
                deviceInfoReading = false
            }
        }
    }

    /**
     * Saves a calibration for [gain], the gain its [points] (camera C, true C) were taken in, with the ε and ambient the camera has
     * now (camera units), so a later change shows "Cal ⚠".
     */
    fun saveCalibration(correction: Correction, points: List<Pair<Double, Double>>, gain: Gain) {
        val st = settings.value
        rt.saveCalibration(gain, SavedCalibration(
            correction, emissivityToEms(st.emissivity), ambientToTu(st.ambientC), points, System.currentTimeMillis(),
        ))
    }

    fun resetCalibration() = rt.resetCalibration(gain)

    val userMaterials: StateFlow<List<Material>> = rt.userMaterials

    fun saveMaterial(m: Material) = rt.saveMaterial(m)

    fun deleteMaterial(name: String) = rt.deleteMaterial(name)

    /** True while a flatten correction is active for the camera's gain (cleared on every connect). */
    val flat: Boolean get() = rt.flatten.isFlat(gain)

    /** The active flatten b (deg C at the corners), or null. Changes re-render; collect [rt]'s flow via [flatFlow] in UI. */
    val flatB: Double? get() = rt.flatten.b(gain)

    /** Flatten b per gain as a flow, for the status label. */
    val flatFlow: StateFlow<Map<Gain, Double>> = rt.flatten.bByGain

    /**
     * Flatten: fits the edge ring on the current frame. Ok = applied; NotUniform = refused ("Point at a uniform
     * surface (wall, sky, lens cap) and try again"); null = no usable frame. Runs on Dispatchers.Default.
     */
    suspend fun flatten(): FlattenResult? = withContext(Dispatchers.Default) { rt.flattenNow(gain) }

    fun clearFlatten() = rt.flatten.clear()

    private val gain: Gain get() = rt.connection.gain.value

    fun updateSettings(f: (LiveSettings) -> LiveSettings) = rt.updateSettings(f)

    /** Adds a tool; false at MAX_TOOLS. */
    fun addTool(shape: Shape): Boolean = rt.addTool(shape)

    fun moveTool(id: Int, dx: Int, dy: Int) = rt.moveTool(id, dx, dy)

    fun removeTool(id: Int) = rt.removeTool(id)

    fun clearTools() = rt.clearTools()

    /** Ids of the two tools of the Δ row (first − second); null = no Δ row. */
    var deltaPair: Pair<Int, Int>?
        get() = rt.deltaPair
        set(v) { rt.deltaPair = v }

    /** The Δ pair as a flow, for the Measure panel's picker. */
    val deltaPairFlow: StateFlow<Pair<Int, Int>?> = rt.deltaPairFlow

    /**
     * The Range slider while a handle is dragged: drawn at once, but not saved or logged (the panel saves it with
     * [updateSettings] when the drag ends, then clears this). Null = the settings' range.
     */
    @Volatile var rangePreview: RangeMode.Manual? = null
        set(v) { field = v; requestRerender() }

    /**
     * "Manual": keeps a Manual range, or starts one from the range on screen now (from the last published readings, so
     * nothing on the render path is touched). False before the first picture (from Auto).
     */
    fun chooseManualRange(): Boolean {
        val start = settings.value.rangeMode as? RangeMode.Manual ?: _extremes.value?.lockRange ?: return false
        updateSettings { it.copy(rangeMode = start) }
        return true
    }

    /** The live screen asked for CAMERA by itself once (later asks come from the banner's Connect). */
    var cameraPermissionAsked = false

    /** [source] is logged: "button" (banner), "launch" (app opened from the launcher), "camera_permission". */
    fun connect(source: String = "button") = rt.connection.connect(source)

    /** MainActivity: the USB attach intent (plug-in launch, or a replug while the app is open). */
    fun onAttachIntent() {
        log.event("usb_attached")
        rt.connection.connect("attach")
    }

    fun onForeground() {
        rt.onForeground()
        foreground = true
        updatePhoneVisible()
    }

    /** Releases the camera, except while a video records (see [CameraRuntime.onBackground]); the phone camera too. */
    fun onBackground() {
        foreground = false
        liveVisible.value = false
        rt.onBackground()
    }

    /** The app is closing (activity finished): a recording ends here, as nothing would feed it any more. */
    override fun onCleared() {
        rt.closeRecording()
        super.onCleared()
    }

    /** Whether the app may record the microphone now. */
    val micAllowed: Boolean
        get() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** "Raw data" switch (persisted). */
    fun setRecordRaw(on: Boolean) = updateSettings { it.copy(recordRaw = on) }

    /** "Mic" switch (persisted). The screen asks for the microphone permission before turning it on. */
    fun setRecordAudio(on: Boolean) = updateSettings { it.copy(recordAudio = on) }

    /**
     * The answer to the microphone permission the Mic switch asked for: denied turns the switch back off. [blocked]:
     * denied for good. [message]: say so over the picture (not when the screen says it itself).
     */
    fun onMicPermission(granted: Boolean, blocked: Boolean, message: Boolean) {
        log.event("mic_permission", mapOf("granted" to granted, "blocked" to blocked))
        setBlocked(Manifest.permission.RECORD_AUDIO, blocked)
        setRecordAudio(granted)
        if (!granted && message) showCaptureMessage("Microphone not allowed: videos record without sound")
    }

    /** Permissions denied for good: Android shows no dialog any more, the screens offer the phone's settings. Main thread. */
    var blockedPermissions by mutableStateOf<Set<String>>(emptySet())
        private set

    private fun setBlocked(permission: String, blocked: Boolean) {
        blockedPermissions = if (blocked) blockedPermissions + permission else blockedPermissions - permission
    }

    /** Back from the phone's settings, perhaps: what is allowed now is no longer blocked, and the camera connects. */
    fun recheckPermissions() {
        val allowed = blockedPermissions.filter { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
        if (allowed.isEmpty()) return
        blockedPermissions = blockedPermissions - allowed.toSet()
        if (Manifest.permission.CAMERA in allowed) {
            work.blendDenied = false
            onCameraPermission()
            if (connState.value == ConnState.NeedCameraPermission) connect("camera_permission")
        }
    }

    /** Android 13+: true once, before the first recording, while notifications are not allowed (the screen then asks). */
    fun shouldAskNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < 33 || rt.notificationsAsked) return false
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false
        rt.notificationsAsked = true
        return true
    }

    /**
     * Video button: starts a recording of the picture as it is on screen ([orientation], fixed for the whole recording),
     * or stops the one in progress. Main thread. Starting needs a live stream; the files open on Dispatchers.IO, the
     * foreground service starts with it. Raw follows the "Raw data" switch (when [rawAllowed]), sound the Mic switch
     * (when the permission is granted). The outcome shows as [captureMessage].
     */
    fun toggleRecording(orientation: Orientation) {
        if (rt.recording) {
            log.event("record_stop_requested", mapOf("source" to "button"))
            rt.recorder.stop(Recorder.USER)
            return
        }
        if (recordStarting) return
        if (connState.value != ConnState.Streaming || !hasPicture) {
            showCaptureMessage("Connect the camera to record")
            return
        }
        val st = measuredWith(settings.value)
        val now = System.currentTimeMillis()
        val audio = st.recordAudio && micAllowed
        val g = heldGain // the gain of the picture on screen
        val cal = rt.calibrations.value[g]
        val other = if (g == Gain.HIGH) Gain.LOW else Gain.HIGH
        val first = firstNonBlankMs
        val req = RecordRequest(
            timeMs = now, orientation = orientation, raw = st.recordRaw && rawAllowed, audio = audio, highGain = g == Gain.HIGH,
            calibration = cal, rangeLabel = rangeLabelOf(g), calibrations = rt.calibrations.value,
            tapElapsedNs = SystemClock.elapsedRealtimeNanos(),
            meta = captureMeta(
                kind = "video", stem = "", timeMs = now, app = appVersion, gain = g, settings = st, calibration = cal,
                flattenB = rt.flatten.b(g), orientation = orientation, tools = rt.tools.value, deltaPair = rt.deltaPair,
                msSinceStreamStart = if (first >= 0) SystemClock.elapsedRealtime() - first else 0, settling = status.settling,
            ).copy(otherCalibration = rt.calibrations.value[other], otherFlattenB = rt.flatten.b(other)),
        )
        recordStarting = true
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    rt.startRecording(req)
                    null
                } catch (e: NotEnoughSpaceException) {
                    log.event("record_start_failed", mapOf("error" to "low_space"))
                    "Not enough free space to record (under 300 MB)"
                } catch (e: Exception) {
                    log.event("record_start_failed", mapOf("error" to e.toString()))
                    "Video not started: " + (e.message ?: e.javaClass.simpleName)
                }
            }
            recordStarting = false
            if (error != null) showCaptureMessage(error)
        }
    }

    /** Main thread: what the screen says when a recording has ended. */
    private fun recordingDone(r: RecordResult) {
        recording = null
        showCaptureMessage(recordingMessage(r))
    }

    /**
     * Takes a photo of the picture as it is on screen ([orientation]: the picture's orientation there, incl. the display
     * rotation). Main thread. The render loop picks it up (see the class doc); the result shows as [captureMessage] and
     * is logged as `capture`.
     */
    fun takePhoto(orientation: Orientation) {
        val startMs = SystemClock.elapsedRealtime()
        if (!hasPicture) {
            photoDone(null, NO_PICTURE, NO_PICTURE, startMs)
            return
        }
        val req = PhotoRequest(orientation, startMs)
        if (!photoRequest.compareAndSet(null, req)) return // one photo at a time: a second tap while pending is ignored
        requestRerender()
        // No picture within PHOTO_WAIT_MS (shutter, then the link dropped): drop the request rather than save an old
        // picture much later, out of the blue.
        viewModelScope.launch {
            delay(PHOTO_WAIT_MS)
            if (photoRequest.compareAndSet(req, null)) photoDone(null, "expired", NOT_SAVED + "no picture", startMs)
        }
    }

    /**
     * Render thread, right after a render that shows a picture: if a photo is asked for, copies everything it needs
     * (one allocation per photo, never per frame) and saves it on Dispatchers.IO.
     */
    private fun photoIfRequested(
        cfg: RenderConfig, st: LiveSettings, readings: Readings, delta: Pair<Int, Int>?, settling: Boolean, now: Long,
        frozen: Boolean, blend: BlendView?, photo: Bitmap?,
    ) {
        val req = photoRequest.get() ?: return
        if (!photoRequest.compareAndSet(req, null)) return // expired meanwhile
        val raw = ShortArray(W * H)
        if (!renderer.copyHeld(raw)) {
            viewModelScope.launch { photoDone(null, NO_PICTURE, NO_PICTURE, req.startMs) }
            return
        }
        // The time of the frame, not of the tap: a frozen picture can be minutes old.
        val ageMs = renderer.heldTimeNs.let { if (it > 0) (SystemClock.elapsedRealtimeNanos() - it).coerceAtLeast(0) / 1_000_000 else 0 }
        val drawn = blend?.takeIf { photo != null } // no phone picture: the photo shows the thermal picture alone
        val job = PhotoJob(
            timeMs = System.currentTimeMillis() - ageMs, frozen = frozen, raw = raw, pixels = renderer.outPixels.copyOf(), pixelsW = renderer.outWidth,
            pixelsH = renderer.outHeight, readings = readings,
            settings = st, tools = cfg.tools, orientation = req.orientation, gain = heldGain, calibration = cfgCal,
            flattenB = cfg.flattenB, deltaPair = delta,
            msSinceStreamStart = if (firstNonBlankMs >= 0) now - firstNonBlankMs else 0, settling = settling,
            rangeLabel = rangeLabelOf(heldGain), app = appVersion,
            blend = drawn,
            photo = photo?.let { p -> IntArray(p.width * p.height).also { p.getPixels(it, 0, p.width, 0, 0, p.width, p.height) } },
            photoW = photo?.width ?: 0, photoH = photo?.height ?: 0,
            blendMeta = drawn?.let {
                BlendMeta(
                    mode = st.blend.mode.name, opacity = st.blend.opacity, alignment = alignmentOf(st.blend, rt.phoneFrames.info.value),
                    syncMs = st.blend.syncMs.toLong(),
                )
            },
            diffRef = cfg.diff?.ref,
        )
        viewModelScope.launch(Dispatchers.IO) {
            var stem: String? = null
            var error: Exception? = null
            try {
                stem = photoTaker.save(job)
            } catch (e: Exception) {
                error = e
            }
            withContext(Dispatchers.Main) {
                photoDone(stem, error?.toString(), error?.let { NOT_SAVED + (it.message ?: it.javaClass.simpleName) }, req.startMs)
            }
        }
    }

    /** Main thread: logs a photo's outcome ([stem] when saved, else [error]) and shows "Saved <stem>" or [shown]. */
    private fun photoDone(stem: String?, error: String?, shown: String?, startMs: Long) {
        log.event("capture", mapOf(
            "kind" to "photo", "stem" to stem, "ms" to SystemClock.elapsedRealtime() - startMs, "ok" to (stem != null), "error" to error,
        ))
        showCaptureMessage(if (stem != null) "Saved $stem" else shown ?: NOT_SAVED.trimEnd(' ', ':'))
    }

    private fun showCaptureMessage(text: String) {
        captureMessage = text
        captureMessageJob?.cancel()
        captureMessageJob = viewModelScope.launch {
            liveVisible.first { visible -> // behind another screen or with the app closed it waits, and then gets its full time
                visible && withTimeoutOrNull(CAPTURE_MESSAGE_MS) { liveVisible.first { !it } } == null
            }
            captureMessage = null
        }
    }

    /** Re-renders on the render loop (conflated: many requests between two renders make one render). */
    private fun requestRerender() { rerender.trySend(RERENDER) }

    private fun onConnState(s: ConnState) {
        if (photoRequest.get() != null) requestRerender() // a pending photo takes the held picture now, not after the next change
        if (s == ConnState.Connecting) {
            resetPending = true // new stream: fresh range, settle clock and first-FFC gate
            if (frozenFlag) {
                connectedWhileFrozen = true
            } else {
                diffRefs.onConnect()?.let(::showCaptureMessage)
                syncDiff()
            }
            resetFocus()
        }
        tickFps = -1.0 // the status changes here: the next frozen tick publishes whatever it finds
        if (s == ConnState.Streaming) return
        clearFocus()
        abortSync(SyncMeasure.NO_CAMERA)
        logActive?.gap(SystemClock.elapsedRealtime(), "camera disconnected")
        if (frozenFlag) { // the frozen picture and its readings stay; only the live parts of the status go
            status = status.copy(fps = 0.0, calibrating = false, settling = false, shutterHeldS = null)
        } else {
            status = status.copy(fps = 0.0, calibrating = false, settling = false, blank = true, alarm = null)
            alarmOnset.reset()
            calSample = null
        }
    }

    private suspend fun renderLoop() {
        var last = 0L // frameSeq 0 means no frame yet: never render before the first frame
        merge(rt.session.frameSeq, rerender.receiveAsFlow()).collect { seq ->
            if (seq == RERENDER) { // settings, tools or Freeze changed; also while Settings covers the picture
                // Live only on a running stream whose first frame has been taken: before that, session.thermal may
                // still hold the previous stream's frame. A live rerender re-processes the frame on screen.
                val live = !frozenFlag && !resetPending && last != 0L && connState.value == ConnState.Streaming
                renderOnce(fresh = rerenderFresh(live, frameShown), forced = true, live = live)
                return@collect
            }
            if (seq == 0L || seq == last) return@collect
            if (last != 0L && !frozenFlag) repeat(minOf(seq - last - 1, MAX_SKIPS_COUNTED).toInt()) { renderStats.onSkipped() }
            last = seq
            if (frozenFlag) { // the held frame stays on screen; the stream's clocks and fps keep going
                frozenTick()
                if (rt.recording) recordHeld()
                return@collect
            }
            // None under Settings, unless a video records (it shows what the live view would).
            // A running temperature log or a set alarm keeps the frames coming under Settings and the gallery too.
            if (screen == Screen.Live || screen == Screen.Align || rt.recording || logActive != null || settings.value.alarmSet) {
                renderOnce(fresh = true, forced = false, live = true)
            } else {
                clockTick(SystemClock.elapsedRealtime())
            }
        }
    }

    /** Render thread, a camera frame while frozen and recording: the frozen picture again, with its raw frame and blend. */
    private fun recordHeld() {
        val r = heldReadings ?: return
        val st = heldSettings ?: return
        rt.recorder.offer(
            SystemClock.elapsedRealtimeNanos(), renderer.pixels, r, st, heldTools, heldRaw, heldGain == Gain.HIGH,
            heldBlend, heldPhoto,
        )
    }

    /** Render thread: a new stream's clocks restart here (frame-driven only, never on a rerender). */
    private fun consumeReset() {
        if (!resetPending) return
        resetPending = false
        rangeResetPending = true
        settle.reset()
        firstFfc.reset()
        firstNonBlankMs = -1L
        pictureLogged = false
        lastAlarm = null
        frameShown = false
        steadyMeter.reset()
        gainPolicy.reset()
    }

    private fun onNonBlank(now: Long) {
        settle.onNonBlankFrame(now)
        firstFfc.onNonBlankFrame(now)
        if (firstNonBlankMs < 0) firstNonBlankMs = now
    }

    /**
     * Render thread: a frame that is not rendered (frozen, or another screen in front). The settle and first-FFC clocks
     * start from the stream's first non-blank frame all the same (seen through the session's stats, so no snapshot is
     * taken). Returns those stats.
     */
    private fun clockTick(now: Long): StreamStats.Snapshot {
        consumeReset()
        frameShown = false // the held frame is no longer the stream's latest: the next live render snapshots afresh
        val stats = rt.session.stats.snapshot()
        if (stats.framesTotal > stats.blankFrames) onNonBlank(now)
        return stats
    }

    /**
     * Render thread: a frame arrived while frozen. Nothing is rendered; the stream's clocks run ([clockTick]), and the
     * status's fps, settling and shutter hold follow the camera (main thread only when they changed).
     */
    private suspend fun frozenTick() {
        val now = SystemClock.elapsedRealtime()
        val stats = clockTick(now)
        val streaming = connState.value == ConnState.Streaming
        val fps = if (streaming) Math.round(stats.fps).toDouble() else 0.0
        val settling = streaming && settle.isSettling(now)
        val heldS = shutterHeldS()
        if (fps == tickFps && settling == tickSettling && heldS == tickHeldS) return
        tickFps = fps
        tickSettling = settling
        tickHeldS = heldS
        withContext(Dispatchers.Main) {
            if (frozenFlag && connState.value == ConnState.Streaming) {
                val n = status.frozenTick(fps, settling, heldS)
                if (n !== status) status = n
            }
        }
    }

    /** Seconds left of the auto-shutter hold, null when there is none. */
    private fun shutterHeldS(): Int? = rt.connection.holdLeftMs()?.let { ((it + 999) / 1000).toInt() }

    /**
     * Render thread: the config for the current settings, tools and gain [g] (rebuilt only when one of them changed). A
     * held frame (not [fresh]) keeps the flatten it was drawn with when a reconnect cleared it, but not when the user did.
     */
    private fun updateConfig(st: LiveSettings, tools: List<MeasureTool>, g: Gain, fresh: Boolean) {
        val preview = rangePreview
        cfgFlatClears = rt.flatten.userClears // before the entry: a Clear in between then drops it
        val flat = rt.flatten.entry(g) ?: heldFlat.takeIf { !fresh && cfgFlatClears == heldFlatClears }
        cfgFlatEntry = flat
        val flatOffsets = flat?.offsets
        val cal = rt.calibrations.value[g]
        if (st === cfgSettings && tools === cfgTools && preview === cfgPreview && flatOffsets === cfgFlat && cal === cfgCal &&
            g == cfgGain && diffActive === cfgDiff && diffLockActive == cfgDiffLock
        ) return
        cfgGain = g
        val dr = diffActive
        val lock = diffLockActive
        cfgDiff = dr
        cfgDiffLock = lock
        cfgFlat = flatOffsets
        cfgCal = cal
        cfgSettings = st
        cfgTools = tools
        cfgPreview = preview
        val scale = TempScale(g, st.unit, cal?.correction ?: Correction())
        renderConfig = RenderConfig(
            palette = st.palette,
            rangeMode = preview ?: st.rangeMode,
            scale = scale,
            alarmHighRaw = st.alarmHighC?.let { highAlarmRaw(scale, it) },
            alarmLowRaw = st.alarmLowC?.let { lowAlarmRaw(scale, it) },
            flatOffsets = flatOffsets,
            flattenB = flat?.b,
            tools = tools,
            smoothing = st.smoothing,
            noiseFilter = st.noiseFilter,
            detailBoost = st.detailBoost,
            // A reference of the other gain means nothing here (it is cleared on the main thread right after a switch).
            diff = if (dr != null && dr.gain == g) DiffConfig(dr.raw, lock) else null,
        )
    }

    /**
     * [fresh]: take a new snapshot (else re-process the held frame). [forced]: a rerender (settings, tools, Freeze),
     * not a new frame; only frame-driven fresh renders restart or feed the stream's clocks and log picture_shown, and
     * only frame renders count in the "ui" log's renders. [live]: frames keep coming (the panel throttle holds).
     */
    private suspend fun renderOnce(fresh: Boolean, forced: Boolean, live: Boolean) {
        val frameDriven = fresh && !forced
        val tLoop = System.nanoTime()
        if (frameDriven) consumeReset()
        if (fresh && rangeResetPending) {
            rangeResetPending = false
            renderer.range.reset()
        }
        tickFps = -1.0 // a later frozen tick publishes again
        val now = SystemClock.elapsedRealtime()
        // A held frame keeps the camera parameters it was measured with, as it keeps its gain.
        val asked = settings.value
        val st = if (fresh) asked else heldParams?.on(asked) ?: asked
        // The gain before the switching flag: a switch sets switching before the write and the gain only after it, so a
        // frame read with switching false is of the gain read here. A held frame keeps its own gain.
        val g = if (fresh) rt.connection.gain.value else heldGain
        val switching = fresh && rt.connection.switching.value
        renderGain = g
        switchingNow = switching
        updateConfig(st, rt.tools.value, g, fresh)
        val cfg = renderConfig // the config this render uses; the readings must match its tool order
        val delta = rt.deltaPair
        val t0 = System.nanoTime()
        val result = renderer.renderFrame(fresh)
        if (result == RenderResult.Rendered) renderTimes.add((System.nanoTime() - t0) / 1e6f)
        if (fresh && result == RenderResult.Rendered) {
            heldGain = g
            heldParams = CameraParams(st)
        }
        if (result == RenderResult.Rendered) {
            heldFlat = cfgFlatEntry
            heldFlatClears = cfgFlatClears
        }
        val params = heldParams
        if (switching) steadyMeter.reset()
        if (!forced) renderStats.onRender()
        if (frameDriven) frameShown = result == RenderResult.Rendered
        if (frameDriven && result != RenderResult.HeldBlank) onNonBlank(now)
        if (frameDriven && result == RenderResult.Rendered && !pictureLogged) {
            pictureLogged = true
            val snap = rt.session.stats.snapshot()
            log.event(
                "picture_shown",
                mapOf(
                    "afterMs" to now - firstNonBlankMs, "ffcEvents" to snap.ffcEvents,
                    "calibrationFfcEvents" to snap.calibrationFfcEvents,
                ),
            )
        }
        val panelDue = panelDue(forced, live, now - lastPanelRenderMs)
        val readings = if (result == RenderResult.Rendered) {
            if (panelDue) lastPanelRenderMs = now
            buildReadings(renderer, cfg, st.alarmHighC, st.alarmLowC, delta, withProfile = panelDue)
        } else {
            null
        }
        if (readings != null) lastAlarm = readings.alarm
        // Calibrate / Emissivity: the centre's camera C (before the user calibration), every frame on this thread.
        var sample: CalSample? = null
        if (frameDriven && result == RenderResult.Rendered) {
            val e = renderer.extremes
            val c = e.centreRaw / 64.0 - 273.15
            if (e.centreOverRange) steadyMeter.reset() else steadyMeter.add(now, c)
            if (panelDue) {
                val steady = !e.centreOverRange && steadyMeter.steady
                sample = CalSample(if (steady) steadyMeter.mean else c, steady, e.smallHotTarget(), e.centreOverRange, g)
            }
        }
        val cal = cfgCal
        val ems = emissivityToEms(st.emissivity)
        val badge = calBadge(cal, ems, ambientToTu(st.ambientC))
        val streaming = connState.value == ConnState.Streaming
        val settling = streaming && settle.isSettling(now)
        // Auto range: every fresh picture of the stream (never a held, frozen or switching one), camera values.
        if (frameDriven && result == RenderResult.Rendered && streaming && st.rangeLock == RangeLock.Auto) {
            gainPolicy.onFrame(renderer.heldFrame, g, now)?.let { rt.connection.switchGain(it, GAIN_AUTO) }
        }
        // Blend: a fresh frame gets its own phone picture (into the back photo buffer); a re-render of the held frame
        // keeps the one it had (if any). The swap happens in the main-thread hand-off below, with the picture.
        val tPhoto = System.nanoTime()
        val newPhoto = readings != null && (fresh || !photoOk[photoFront]) && pairPhoto(st)
        var blitNs = System.nanoTime() - tPhoto
        if (newPhoto && fresh) {
            pairErrors.add(abs(photoTimeNs[1 - photoFront] - renderer.heldTimeNs + st.blend.syncMs * 1_000_000L) / 1e6f)
        }
        val dropPhoto = readings != null && fresh && !newPhoto // no phone frame for this picture
        val bv = if (readings != null) renderBlendView(st) else null
        val shownPhoto: Bitmap? = when {
            bv == null -> null
            newPhoto -> photos[1 - photoFront]
            dropPhoto || !photoOk[photoFront] -> null
            else -> photos[photoFront]
        }
        if (frameDriven && result == RenderResult.Rendered && syncRecording) syncSample()
        if (frameDriven && result != RenderResult.HeldBlank && focusOpenFlag) focusSample(result, g)
        val newRef = if (readings != null && refRequest.getAndSet(false)) ShortArray(W * H).also { renderer.copyHeld(it) } else null
        if (readings != null) heldRequest.getAndSet(null)?.complete(ShortArray(W * H).also { renderer.copyHeld(it) })
        val newLogView = if (readings != null && frameDriven && streaming && !switching) logSample(readings, st, g, now) else null
        if (readings != null) {
            photoIfRequested(cfg, st, readings, delta, settling, now, frozenFlag && !fresh, bv, shownPhoto)
            heldReadings = readings
            heldSettings = st
            heldTools = cfg.tools
            heldBlend = bv
            heldPhoto = shownPhoto
            if (frameDriven && rt.recording) {
                rt.recorder.offer(
                    SystemClock.elapsedRealtimeNanos(), renderer.pixels, readings, st, cfg.tools, heldRaw, g == Gain.HIGH,
                    bv, shownPhoto,
                )
            }
        }
        val next = LiveStatus(
            fps = if (streaming) Math.round(rt.session.stats.fps()).toDouble() else 0.0,
            rangeLabel = rangeLabelOf(g),
            calibrating = result == RenderResult.HeldCalibrating && !switching,
            settling = settling,
            blank = result == RenderResult.HeldBlank,
            frozen = frozenFlag && !fresh, // also before a picture exists ("Waiting for picture... - Frozen")
            alarm = if (readings != null) readings.alarm else lastAlarm, // blank / calibrating frames keep the alarm
            cal = badge,
            calAmbientOnly = badge == CalBadge.PARAMS_CHANGED && cal?.emsAt == ems,
            flat = cfg.flatOffsets != null,
            switching = switching && result == RenderResult.HeldCalibrating,
            shutterHeldS = shutterHeldS(),
            diff = cfg.diff != null,
            settingsBlocked = rt.connection.settingsBlocked.value,
            shutterStuckOff = rt.connection.autoShutterStuckOff.value,
        )
        if (readings == null) { // blank or calibrating: the last picture stays
            withContext(Dispatchers.Main) { publishStatus(next, now, 0.0) }
            return
        }
        // Only renderOnce changes front, so this stays off screen: the other one of the pair shown, or any of a new pair.
        val set = bufferSet(renderer.outWidth, renderer.outHeight)
        val back = if (set === frontSet) 1 - front else 0
        val tBlit = System.nanoTime()
        set[back].setPixels(renderer.outPixels, 0, renderer.outWidth, 0, 0, renderer.outWidth, renderer.outHeight)
        val tHand = System.nanoTime()
        blitNs += tHand - tBlit
        if (frameDriven) {
            blitTimes.add(blitNs / 1e6f)
            loopTimes.add((tHand - tLoop) / 1e6f)
        }
        withContext(Dispatchers.Main) {
            frontSet = set
            front = back
            if (newPhoto) photoFront = 1 - photoFront else if (dropPhoto) photoOk[photoFront] = false
            if (newPhoto && !phoneCamFailed.value) alignReady = true
            _extremes.value = readings
            if (panelDue || panelReadings == null) panelReadings = readings
            if (newLogView != null && logRunning) logView = newLogView
            if (newRef != null) {
                diffRefs.set(newRef, g, System.currentTimeMillis())
                syncDiff()
                log.event("difference", mapOf("on" to true, "gain" to g.name))
                requestRerender()
            }
            if (sample != null && connState.value == ConnState.Streaming && !rt.connection.switching.value) calSample = sample
            shownParams = params
            hasPicture = true
            publishStatus(next, now, readings.alarmClearC)
            _frameTick.intValue++
        }
        if (frameDriven) handoffTimes.add((System.nanoTime() - tHand) / 1e6f)
    }

    /**
     * Screenshot tests only (no camera on the JVM): shows [pixels] (sensor order, [w] x [h]) with [readings] as if a frame
     * had been rendered, with a fixed status line. Main thread.
     */
    internal fun showStill(pixels: IntArray, readings: Readings, w: Int = W, h: Int = H) {
        val set = bufferSet(w, h)
        val back = if (set === frontSet) 1 - front else 0
        set[back].setPixels(pixels, 0, w, 0, 0, w, h)
        frontSet = set
        front = back
        if (pairPhoto(settings.value, Long.MAX_VALUE / 2)) { // the newest phone frame
            photoFront = 1 - photoFront
            alignReady = true
        }
        _extremes.value = readings
        panelReadings = readings
        hasPicture = true
        status = LiveStatus(25.0, rangeLabelOf(gain), calibrating = false, settling = false, blank = false)
        _frameTick.intValue++
    }

    /**
     * Main thread. A live render that finishes after the link dropped must not undo onConnState's blank status; a
     * frozen picture keeps its status (and alarm) while unplugged. Counts alarm onsets for the haptic tick; [clearC] as
     * [Readings.alarmClearC], [now] the render's time.
     */
    private fun publishStatus(next: LiveStatus, now: Long, clearC: Double) {
        if (connState.value != ConnState.Streaming && !(frozenFlag && next.frozen)) return
        if (next.frozen != frozenFlag) return // finished just after Freeze toggled; the queued rerender follows
        // Blank, calibrating and range-switch results are held: they never end the alarm, so an FFC does not re-trigger the tick.
        if (alarmOnset.update(next.alarm, held = next.blank || next.calibrating || next.switching, now, clearC)) {
            _alarmOnsets.intValue++
            log.event("alarm_on", mapOf("alarm" to next.alarm))
        }
        if (status != next) status = next
    }

    /** One log line per second while streaming: renders and skipped frames over the last second. */
    private suspend fun uiStatsLoop() {
        while (true) {
            delay(1000)
            if (connState.value != ConnState.Streaming) continue
            val (renders, skipped) = renderStats.snapshot()
            val ms = renderTimes.takePercentiles()
            val loop = loopTimes.takePercentiles()
            val blit = blitTimes.takePercentiles()
            val hand = handoffTimes.takePercentiles()
            val pair = pairErrors.takePercentiles()
            log.event(
                "ui",
                mapOf(
                    "renders" to renders, "skipped" to skipped, "screen" to screen.name, "fullScreen" to fullScreen,
                    "frozen" to frozenFlag, "smoothing" to settings.value.smoothing,
                    "noiseFilter" to settings.value.noiseFilter, "detailBoost" to settings.value.detailBoost,
                    "smoothCode" to renderer.smoothCode?.takeIf { settings.value.smoothing > 1 },
                    "renderMs" to ms?.let { listOf(it.first, it.second) },
                    "loopMs" to loop?.let { listOf(it.first, it.second) },
                    "blitMs" to blit?.let { listOf(it.first, it.second) },
                    "handoffMs" to hand?.let { listOf(it.first, it.second) },
                    "pairMs" to pair?.let { listOf(it.first, it.second) },
                ),
            )
        }
    }

    /**
     * Difference mode: takes the picture on screen (the held frame; also while frozen) as the reference at the next
     * render. Main thread.
     */
    fun setReference() {
        if (!hasPicture) {
            showCaptureMessage("No picture to take as the reference")
            return
        }
        refRequest.set(true)
        requestRerender()
    }

    /** Difference mode off. Main thread. */
    fun clearReference() {
        if (diffRefs.current == null) return
        diffRefs.clear()
        syncDiff()
        log.event("difference", mapOf("on" to false))
        requestRerender()
    }

    /** Locks the colour range at the one shown now (true) or back to auto (false). Main thread. */
    fun lockDiffRange(lock: Boolean) {
        diffLockC = if (lock) panelReadings?.diff?.rangeC ?: diffLockC else null
        syncDiff()
        requestRerender()
    }

    /** Main thread: publishes the reference state to the UI and the render thread (a cleared reference unlocks). */
    private fun syncDiff() {
        val r = diffRefs.current
        if (r == null) diffLockC = null
        diffRef = r
        diffActive = r
        diffLockActive = diffLockC
    }

    /** Screenshot tests only: [raw] becomes the difference reference at once (the test renders the picture itself). */
    internal fun setReferenceForTest(raw: ShortArray, gain: Gain, timeMs: Long) {
        diffRefs.set(raw, gain, timeMs)
        syncDiff()
    }

    /** Screenshot tests only: shows [lg] in the Log tab as the running ([running]) or the last log. Main thread. */
    internal fun showLogForTest(lg: TempLog, running: Boolean, message: String? = null) {
        logCsvMessage = message
        tempLog = lg
        logView = lg.view(LOG_GRAPH_POINTS)
        logRunning = running
    }

    /** Render thread: a log sample from [r] if one is due at [now]; the new view to show, or null. */
    private fun logSample(r: Readings, st: LiveSettings, g: Gain, now: Long): TempLogView? {
        val lg = logActive ?: return null
        if (!lg.due(now)) return null
        if (logValuesBuf.size != lg.sources.size) {
            logValuesBuf = DoubleArray(lg.sources.size)
            logBoundsBuf = BooleanArray(lg.sources.size)
        }
        logValues(r, lg.sources, logValuesBuf, logBoundsBuf)
        val meta = logMetaLine(st.emissivity, cfgCal?.correction, g)
        return if (lg.offer(now, logValuesBuf, logBoundsBuf, meta)) lg.view(LOG_GRAPH_POINTS) else null
    }

    /** Starts a new temperature log of the ticked sources; the last log is dropped, after asking when it is not saved ([drop]: asked). Main thread. */
    fun startLog(drop: Boolean = false) {
        val sources = logSourceChoices(rt.tools.value, rt.deltaPair).filter { it.key in logPicks }
        if (sources.isEmpty()) {
            logCsvMessage = "Tick at least one thing to log"
            return
        }
        if (logUnsaved && !drop) {
            logDropAsk = LogDrop.Start
            return
        }
        stopLog()
        val g = rt.connection.gain.value
        val lg = TempLog(
            sources, logIntervalMs, System.currentTimeMillis(), SystemClock.elapsedRealtime(),
            meta = logMetaLine(settings.value.emissivity, rt.calibrations.value[g]?.correction, g),
        )
        rt.tempLogFile.start(lg)
        tempLog = lg
        logSavedTaken = 0
        logView = lg.view(LOG_GRAPH_POINTS)
        logCsvMessage = null
        logRunning = true
        logActive = lg
        log.event("templog", mapOf("on" to true, "sources" to sources.map { it.label }, "intervalMs" to logIntervalMs))
    }

    /** Stops the running log (it stays for the graph, Save CSV and Share). Main thread. */
    fun stopLog() {
        val lg = logActive ?: return
        logActive = null
        logRunning = false
        logView = lg.view(LOG_GRAPH_POINTS)
        log.event(
            "templog",
            mapOf("on" to false, "sources" to lg.sources.map { it.label }, "intervalMs" to lg.intervalMs, "samples" to lg.taken),
        )
    }

    /** Drops the stopped log, after asking when it is not saved ([drop]: asked): the Log tab shows the sources and interval again. Main thread. */
    fun clearLog(drop: Boolean = false) {
        if (logRunning) return
        if (logUnsaved && !drop) {
            logDropAsk = LogDrop.Clear
            return
        }
        rt.tempLogFile.clear()
        tempLog = null
        logSavedTaken = 0
        logView = null
        logCsvMessage = null
    }

    /** An unsaved log that a crash or a killed app left comes back, stopped: Save CSV, Share or Clear it. Main thread. */
    private fun restoreLog() {
        val left = rt.tempLogFile.load() // queued here, before any Start can replace the file
        viewModelScope.launch {
            val (lg, view) = withContext(Dispatchers.IO) { left.get()?.let { it to it.view(LOG_GRAPH_POINTS) } } ?: return@launch
            if (tempLog != null) return@launch
            tempLog = lg
            logView = view
            logSavedTaken = 0
            logCsvMessage = LOG_RESTORED
            log.event("templog_restored", mapOf("samples" to lg.taken, "sources" to lg.sources.map { it.label }))
        }
    }

    private fun logCsvName(lg: TempLog) =
        "HeatBlend_log_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(lg.startWallMs)) + ".csv"

    /** Saves the log (so far) as CSV in Documents/HeatBlend, in the current unit. */
    fun saveLogCsv() {
        val lg = tempLog ?: return
        val unit = settings.value.unit
        val meta = listOf(lg.meta)
        viewModelScope.launch(Dispatchers.IO) {
            val name = logCsvName(lg)
            val taken = lg.taken
            var ok = false
            val msg = try {
                val saved = rt.captureStore.saveText(name, "text/csv", lg.csv(unit, meta)).name
                log.event("templog_csv", mapOf("action" to "save", "name" to saved, "samples" to lg.size, "ok" to true))
                ok = true
                "Saved Documents/HeatBlend/$saved"
            } catch (e: Exception) {
                log.event("templog_csv", mapOf("action" to "save", "ok" to false, "error" to e.toString()))
                "Could not save the CSV: ${e.message}"
            }
            withContext(Dispatchers.Main) {
                logCsvMessage = msg
                if (ok && tempLog === lg) {
                    logSavedTaken = taken
                    rt.tempLogFile.saved(lg, taken)
                }
            }
        }
    }

    /** Builds a share sheet with the log as CSV off the main thread, then hands it to [launch] on the main thread. */
    fun shareLogCsv(launch: (Intent) -> Unit) {
        val lg = tempLog ?: return
        val unit = settings.value.unit
        val meta = listOf(lg.meta)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val intent = LogExporter.shareTextIntent(ctx, logCsvName(lg), "text/csv", lg.csv(unit, meta), "Send temperature log")
                log.event("templog_csv", mapOf("action" to "share", "samples" to lg.size, "ok" to true))
                withContext(Dispatchers.Main) { launch(intent) }
            } catch (e: Exception) {
                log.event("templog_csv", mapOf("action" to "share", "ok" to false, "error" to e.toString()))
                withContext(Dispatchers.Main) { logCsvMessage = "Could not share the CSV: ${e.message}" }
            }
        }
    }

    fun saveLog() {
        viewModelScope.launch(Dispatchers.IO) {
            val msg = try {
                if (LogExporter.saveToDownloads(ctx, log) != null) {
                    "Saved in Download/HeatBlend (the newest heatblend-*.log)"
                } else {
                    "Could not save the log"
                }
            } catch (e: Exception) {
                log.event("log_save_failed", mapOf("error" to e.toString()))
                "Could not save the log: ${e.message}"
            }
            withContext(Dispatchers.Main) { logMessage = msg }
        }
    }

    /** Builds the share sheet off the main thread, then hands it to [launch] on the main thread. */
    fun shareLog(launch: (Intent) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val intent = LogExporter.shareIntent(ctx, log)
                withContext(Dispatchers.Main) { launch(intent) }
            } catch (e: Exception) {
                log.event("log_share_failed", mapOf("error" to e.toString()))
                withContext(Dispatchers.Main) { logMessage = "Could not share the log: ${e.message}" }
            }
        }
    }

    /** A photo asked for at [startMs] (elapsedRealtime), of the picture in [orientation]. */
    private class PhotoRequest(val orientation: Orientation, val startMs: Long)

    private companion object {
        const val MAX_SKIPS_COUNTED = 100L
        const val CAPTURE_MESSAGE_MS = 3000L
        const val SYNC_MEASURE_MS = 5000L
        const val SYNC_GRACE_MS = 2000L // Measure sync gives up this long after its time
        const val LOG_GRAPH_POINTS = 240 // the Log graph averages the samples into at most this many points
        const val SYNC_LUM_W = 80 // the phone picture's motion is measured on an 80 x 60 grid
        const val SYNC_LUM_H = 60
        const val NO_PICTURE = "No picture to save"
        const val NOT_SAVED = "Photo not saved: "

        /** How long a photo request waits for a picture (a shutter takes about 1 s) before it is dropped. */
        const val PHOTO_WAIT_MS = 2000L

        /** The render loop's rerender signal (frameSeq values are never negative). */
        const val RERENDER = -1L

        fun newBitmap(): Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    }
}

/** The Log tab under a log that a crash or a killed app left. */
internal const val LOG_RESTORED = "Not saved when the app closed"

/**
 * What the screen says when a recording has ended: why it stopped (when not by the user) or what went wrong, and,
 * after an error, which part was kept (an error keeps the whole parts).
 */
internal fun recordingMessage(r: RecordResult): String {
    val error = when (r.reason) {
        Recorder.ENCODER_ERROR -> "encoder error"
        Recorder.WRITE_ERROR -> "could not write the raw file"
        Recorder.INTERNAL -> "internal error"
        else -> null
    }
    return when {
        !r.videoKept && !r.rawKept -> when {
            error != null -> "Video not saved: $error"
            r.frames == 0 -> "Video not saved: no picture recorded"
            else -> "Video not saved"
        }
        !r.sidecarKept && r.rawKept -> "Saved ${r.stem}, but its settings failed: in the gallery after the app restarts"
        !r.sidecarKept -> "Saved ${r.stem}.mp4 in Movies/HeatBlend, but its settings failed: not in the gallery here"
        !r.videoKept -> "Video not saved" + (error?.let { ": $it" } ?: "") + "; raw frames kept as ${r.stem}"
        // An error that kept both parts (internal, or a raw write that failed after some frames; also after a user stop).
        !r.ok && r.rawKept -> "Recording stopped" + (error?.let { ": $it" } ?: "") + "; saved ${r.stem}"
        !r.ok -> "Recording stopped" + (error?.let { ": $it" } ?: "") + "; " +
            if (r.rawAsked) "raw frames lost, video kept as ${r.stem}" else "video kept as ${r.stem}"
        r.reason == Recorder.UNPLUGGED -> "Recording stopped: camera unplugged"
        r.reason == Recorder.LINK_LOST -> "Recording stopped: camera link lost"
        r.reason == Recorder.FAILED -> "Recording stopped: camera failed"
        r.reason == Recorder.SIZE_LIMIT -> "Recording stopped: 3.9 GB, the largest video. Saved ${r.stem}"
        r.reason == Recorder.LOW_SPACE -> "Recording stopped: less than 300 MB free"
        else -> "Saved ${r.stem}"
    }
}
