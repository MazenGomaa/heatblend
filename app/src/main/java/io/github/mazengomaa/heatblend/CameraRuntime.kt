package io.github.mazengomaa.heatblend

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.Camera2FrameSource
import io.github.mazengomaa.heatblend.blend.PhoneCamRule
import io.github.mazengomaa.heatblend.blend.PhoneFrameSource
import io.github.mazengomaa.heatblend.capture.CaptureStore
import io.github.mazengomaa.heatblend.capture.FrameSink
import io.github.mazengomaa.heatblend.capture.MediaCodecSink
import io.github.mazengomaa.heatblend.capture.MediaStoreCaptureStore
import io.github.mazengomaa.heatblend.capture.RecordRequest
import io.github.mazengomaa.heatblend.capture.RecordResult
import io.github.mazengomaa.heatblend.capture.Recorder
import io.github.mazengomaa.heatblend.capture.RecordingService
import io.github.mazengomaa.heatblend.core.CHANGED_DETAIL
import io.github.mazengomaa.heatblend.core.CHANGED_NOISE
import io.github.mazengomaa.heatblend.core.FlattenResult
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Material
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.decodeUserMaterials
import io.github.mazengomaa.heatblend.core.describe
import io.github.mazengomaa.heatblend.core.encodeUserMaterials
import io.github.mazengomaa.heatblend.core.isBlank
import io.github.mazengomaa.heatblend.live.CorrectionStore
import io.github.mazengomaa.heatblend.live.FlattenState
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveSettingsStore
import io.github.mazengomaa.heatblend.live.PrefsStore
import io.github.mazengomaa.heatblend.live.TempLogFile
import io.github.mazengomaa.heatblend.live.ToolList
import io.github.mazengomaa.heatblend.log.FileAppLog
import io.github.mazengomaa.heatblend.usb.AndroidUsbHost
import io.github.mazengomaa.heatblend.usb.CameraConnection
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.HOLD_BACKGROUND
import io.github.mazengomaa.heatblend.usb.JniNativeUsb
import io.github.mazengomaa.heatblend.usb.NativeUsb
import io.github.mazengomaa.heatblend.usb.REASON_DEVICE_GONE
import io.github.mazengomaa.heatblend.usb.REASON_UNPLUGGED
import io.github.mazengomaa.heatblend.usb.UsbHost
import io.github.mazengomaa.heatblend.usb.UvcSession
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * One camera link per process, shared by the live view and the USB console (debug), so the two screens never open the
 * camera twice. Lives as long as the process: MainActivity's onStop (background) closes the camera, onStart reopens it.
 *
 * Video recording also lives here, so it outlives the activity's view model: the [recorder], the foreground
 * [RecordingService] while it records, and the background rule: going to the background while recording keeps the
 * camera; the camera is released when that recording ends (if the app is still in the background then). At start, the
 * crash-recovery sweep ([recoverySweep]) settles the files of a recording that never finished.
 */
class CameraRuntime private constructor(private val ctx: Context, private val link: TestLink? = null) {
    val log = FileAppLog(File(ctx.filesDir, "logs"), header = sessionHeader(ctx)).also { it.installCrashHandler() }
    /** The temperature log on disk, so a crash does not lose an unsaved one. */
    val tempLogFile = TempLogFile(File(ctx.filesDir, "templog"), log)
    private var launches = 0 // main thread only
    val session = link?.let { UvcSession(it.native, log, stallMs = it.stallMs, startStallMs = it.stallMs) } ?: UvcSession(JniNativeUsb(), log)
    private val onTestLink = link != null
    val usbHost = AndroidUsbHost(ctx)
    private val kv = PrefsStore(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    private val store = LiveSettingsStore(kv)
    private val corrections = CorrectionStore(kv)
    private val _settings = MutableStateFlow(store.load())
    val settings: StateFlow<LiveSettings> = _settings

    /** Where photos and videos are saved (MediaStore on the phone; a file store in tests). Made on first use. */
    val captureStore: CaptureStore by lazy { link?.store ?: MediaStoreCaptureStore(ctx) }

    @Volatile private var recorderMade: Recorder? = null
    private val newSink: () -> FrameSink = link?.sink ?: { MediaCodecSink(log) }

    /** Video recording (MediaCodec on the phone; a test sink when the [TestLink] has one). Made on first use. */
    val recorder: Recorder
        get() = recorderMade ?: synchronized(this) {
            recorderMade ?: Recorder(captureStore, log, newSink, startDir = File(ctx.filesDir, "recordings"))
                .also { it.onStopped = ::onRecordingStopped; recorderMade = it }
        }

    /** The phone camera for Blend (Camera2 on the phone; a fake in tests). Runs only as [PhoneCamRule] says. */
    val phoneFrames: PhoneFrameSource by lazy {
        (link?.phone ?: Camera2FrameSource(ctx, log)).also { src ->
            // A camera error stops the source by itself: forget it ran, so the next update (screen, mode) or the retry
            // starts it again. Unless it was started again meanwhile (B-M5: that camera would never be stopped).
            src.onFailed = {
                val failed = synchronized(phoneLock) { if (!src.running) phoneRunning = false; !phoneRunning }
                if (failed) retryPhoneCam()
            }
        }
    }
    private val phoneCamGranted: () -> Boolean = link?.let { { true } }
        ?: { ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED }
    private val phoneLock = Any()
    private var phoneVisible = false // guarded by phoneLock: the Live or Align screen is in front
    private var phoneRunning = false // guarded by phoneLock
    private var phoneFailures = 0 // guarded by phoneLock: errors since the last phone picture
    private var phoneRetry: Job? = null // guarded by phoneLock
    private val phoneRetryMs = link?.phoneRetryMs ?: PHONE_RETRY_MS
    private val phoneScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _phoneCamFailed = MutableStateFlow(false)

    /** The phone camera stopped on an error while Blend wants it; false again with its next picture, or when Blend no longer does. */
    val phoneCamFailed: StateFlow<Boolean> = _phoneCamFailed

    /** Tries again after 1, 2, 4, 8, then every 15 s, for as long as Blend wants the phone camera. */
    private fun retryPhoneCam() = synchronized(phoneLock) {
        if (!phoneWanted()) return
        _phoneCamFailed.value = true
        val wait = minOf(phoneRetryMs shl minOf(phoneFailures, 10), PHONE_RETRY_MAX_MS)
        phoneFailures++
        phoneRetry?.cancel()
        phoneRetry = phoneScope.launch {
            delay(wait)
            log.event("phonecam_retry", mapOf("afterMs" to wait))
            updatePhoneCam()
        }
    }

    /** A phone picture arrived (render thread, every fresh one: cheap when nothing had failed). */
    fun onPhonePicture() {
        if (!_phoneCamFailed.value) return
        synchronized(phoneLock) { phoneFailures = 0; _phoneCamFailed.value = false }
    }

    private fun phoneWanted() = PhoneCamRule.shouldRun(_settings.value.blend.mode, phoneVisible, recording, phoneCamGranted())

    /** The Live or Align screen came to the front ([visible]) or left it (another screen, or the background). */
    fun setPhoneVisible(visible: Boolean) {
        synchronized(phoneLock) { phoneVisible = visible }
        updatePhoneCam()
    }

    /** Starts or stops the phone camera as [PhoneCamRule] says for the current settings, screen and recording. */
    fun updatePhoneCam() {
        // Decision and call in one step, so two threads cannot run start/stop in the opposite order to their decisions.
        // The sources never take phoneLock while holding their own lock (a failure reports after releasing it).
        synchronized(phoneLock) {
            val run = phoneWanted()
            if (!run) {
                phoneRetry?.cancel()
                phoneFailures = 0
                _phoneCamFailed.value = false
            }
            if (run == phoneRunning) return
            phoneRunning = run
            if (run) phoneFrames.start() else phoneFrames.stop()
        }
    }

    /** True while a video records (never makes the recorder). Checked by the render loop on every frame. */
    val recording: Boolean get() = recorderMade?.isRecording == true

    private val bgLock = Any()
    private var recordStarting = false // guarded by bgLock: a recording is opening its files: as good as recording
    private var closedWhileStarting = false // guarded by bgLock
    private val wakeLock = ctx.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "heatblend:recording").apply { setReferenceCounted(false) } // guarded by bgLock
    private var keptForRecording = false // guarded by bgLock: went to the background while recording; release at its end

    private val _calibrations = MutableStateFlow(Gain.entries.mapNotNull { g -> corrections.load(g)?.let { g to it } }.toMap())

    /** The saved user calibration per gain, from app storage; feeds every reading's [io.github.mazengomaa.heatblend.core.TempScale]. */
    val calibrations: StateFlow<Map<Gain, SavedCalibration>> = _calibrations

    private val _userMaterials = MutableStateFlow(decodeUserMaterials(kv.getString(K_USER_MATERIALS, "")))

    /** The user's own materials (Settings, "Save as material"), after the standard table in the picker. */
    val userMaterials: StateFlow<List<Material>> = _userMaterials

    private var toolList = ToolList() // guarded by this
    private val _tools = MutableStateFlow<List<MeasureTool>>(emptyList())
    private val _deltaPair = MutableStateFlow<Pair<Int, Int>?>(null)

    /** The user's measurement tools (not persisted), in draw and measure order. */
    val tools: StateFlow<List<MeasureTool>> = _tools

    /** The Δ pair as a flow, so a change re-renders a frozen picture. */
    val deltaPairFlow: StateFlow<Pair<Int, Int>?> = _deltaPair

    /** Ids of the two tools the Δ row compares (first − second); null unless both exist. Cleared when either is removed. */
    var deltaPair: Pair<Int, Int>?
        get() = _deltaPair.value
        set(v) { editTools("delta") { it.withDelta(v) } }

    /** Owns permission, open, start, init commands and detach; all USB work runs on the IO dispatcher. */
    val connection = CameraConnection(
        link?.host ?: usbHost, session, log, CoroutineScope(SupervisorJob() + Dispatchers.IO), { _settings.value },
        shutterRetryMs = link?.shutterRetryMs ?: CameraConnection.SHUTTER_RETRY_MS,
        shutterGiveUpMs = link?.shutterGiveUpMs ?: CameraConnection.SHUTTER_GIVE_UP_MS,
        holdMs = link?.holdMs ?: CameraConnection.HOLD_MS,
        cameraAllowed = phoneCamGranted,
    )

    /** Flatten (edge-ring) correction per gain, in memory, cleared on every connect. */
    val flatten = FlattenState(log, connection.connState, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

    /**
     * Fits the flatten on the camera's current frame (read through [UvcSession.snapshotThermal]) for [gain]. Null when
     * there is no usable frame (not streaming, blank, or a shutter-cal frame). Allocates one frame copy: call off the main thread.
     */
    fun flattenNow(gain: Gain): FlattenResult? {
        if (connection.connState.value != ConnState.Streaming) return null
        if (connection.switching.value || connection.gain.value != gain) return null // the frame may be of another gain
        val raw = ShortArray(W * H)
        val ffc = session.snapshotThermal(raw)
        if (ffc || isBlank(raw)) return null
        return flatten.flatten(gain, raw)
    }

    init {
        if (link == null) usbHost.register(connection) // permission answer and detach broadcast, for the life of the process
        // The stream ended (unplugged, link lost, failed): a recording finishes its file. Recordings start only while streaming.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            connection.connState.collect { s -> recordStopReason(s)?.let { recorderMade?.stop(it) } }
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).launch {
            flatten.bByGain.drop(1).collect { recorderMade?.noteChange("flatten") }
        }
    }

    /**
     * The crash-recovery sweep (IO thread, once per process): a recording cut short by a crash or kill gets its raw frames
     * published and its unplayable MP4 deleted ([Recorder.recoverLeftovers]). The gallery joins this job before it lists.
     */
    val recoverySweep: Job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        try { recorder.recoverLeftovers() } catch (e: Exception) { log.event("capture_recover_failed", mapOf("error" to e.toString())) }
    }

    /**
     * The app left the screen (MainActivity.onStop): release the camera, except while a video records (the foreground
     * service keeps the stream; the release follows when the recording ends, see [onRecordingStopped]). Either way an
     * auto-shutter hold ends.
     */
    fun onBackground() {
        // Under the lock (the connection calls return at once): a recording's end or a return to the foreground cannot
        // slip in between the check and the release.
        synchronized(bgLock) {
            if (recording || recordStarting) {
                keptForRecording = true
                log.event("background_recording")
                connection.holdAutoShutter(false, HOLD_BACKGROUND) // the hold never outlasts the screen
            } else {
                connection.onBackground()
            }
        }
        setPhoneVisible(false) // a recording in a blend mode keeps the phone camera (PhoneCamRule)
    }

    /** The app is visible again; a camera kept for a recording is simply still streaming (the connect is skipped). */
    fun onForeground() {
        synchronized(bgLock) {
            keptForRecording = false
            connection.onForeground()
        }
    }

    /**
     * Starts [req] and its foreground service (blocking: IO thread). Throws what [Recorder.start] throws. What happened
     * while the files opened is caught up with: Home keeps the camera as during a recording, and a lost link or a closed
     * app ends the recording, as nothing else would.
     */
    fun startRecording(req: RecordRequest) {
        synchronized(bgLock) { recordStarting = true; closedWhileStarting = false; updateWakeLock() }
        try {
            recorder.start(req)
        } catch (e: Exception) {
            synchronized(bgLock) { recordStarting = false; updateWakeLock(); releaseKept() }
            throw e
        }
        onRecordingStarted(req.audio)
        val closed = synchronized(bgLock) { recordStarting = false; updateWakeLock(); closedWhileStarting }
        if (closed) recorder.stop(Recorder.CLOSED)
        recordStopReason(connection.connState.value)?.let { recorder.stop(it) }
        // It may have ended meanwhile, before the service started or the background was noted.
        if (!recording) {
            stopService()
            synchronized(bgLock) { releaseKept() }
        }
    }

    /** The app is closing: a recording, also one just starting, ends here, as nothing would feed it any more. */
    fun closeRecording() {
        synchronized(bgLock) { if (recordStarting) closedWhileStarting = true }
        recorderMade?.stop(Recorder.CLOSED)
    }

    /** Under bgLock: the processor stays on while a video starts or records, also with the screen off (no time limit: a video has none). */
    @SuppressLint("WakelockTimeout")
    private fun updateWakeLock() {
        if (recording || recordStarting) wakeLock.acquire() else wakeLock.release()
    }

    /** Under bgLock: releases a camera kept in the background for a recording that is over (or never started). */
    private fun releaseKept() {
        if (keptForRecording) { // still in the background (onForeground clears it)
            keptForRecording = false
            connection.onBackground()
        }
    }

    /** A recording just started: the foreground service keeps it going in the background. */
    private fun onRecordingStarted(audio: Boolean) {
        updatePhoneCam()
        synchronized(serviceLock) {
            serviceAudio = audio
            serviceCamera = blendWantsCamera()
            startService(audio, serviceCamera)
        }
    }

    private val serviceLock = Any()
    private var serviceAudio: Boolean? = null // guarded by serviceLock: the running recording's sound; null = no service
    private var serviceCamera = false // guarded by serviceLock: the service was started with the camera type

    private fun blendWantsCamera() = _settings.value.blend.mode != BlendMode.Thermal && phoneCamGranted()

    private fun startService(audio: Boolean, camera: Boolean) {
        try {
            link?.startService?.invoke(audio, camera) ?: RecordingService.start(ctx, audio, camera)
        } catch (e: Exception) {
            log.event("record_service", mapOf("ok" to false, "audio" to audio, "camera" to camera, "error" to e.toString()))
        }
    }

    /**
     * Blend came on during a recording started without it: the service is started again with the camera type, or the
     * phone camera would stop as the app leaves the screen. Never the other way: an unused type does no harm.
     */
    private fun growService() = synchronized(serviceLock) {
        val audio = serviceAudio ?: return
        if (serviceCamera || !blendWantsCamera()) return
        serviceCamera = true
        startService(audio, true)
    }

    private fun stopService() = synchronized(serviceLock) {
        serviceAudio = null
        runCatching { RecordingService.stop(ctx) }
    }

    /** Writer thread, the recording has ended (the recorder is idle already): stop the service; release a kept camera. */
    private fun onRecordingStopped(@Suppress("UNUSED_PARAMETER") r: RecordResult) {
        stopService()
        updatePhoneCam()
        synchronized(bgLock) { updateWakeLock(); releaseKept() }
    }

    /** Android 13+: whether the notification permission was asked for already (asked once, at the first recording). */
    var notificationsAsked: Boolean
        get() = kv.getBoolean(K_NOTIFICATIONS_ASKED, false)
        set(v) = kv.putBoolean(K_NOTIFICATIONS_ASKED, v)

    /**
     * A fresh activity start (MainActivity.onCreate without saved state). A reader wants the log's latest "session"
     * block, so each launch after the first in this process writes a new "session" line (same header fields plus
     * `relaunch`). The first launch is already covered by the header FileAppLog wrote when the process started.
     */
    fun onActivityLaunch() {
        if (launches++ > 0) log.event("session", sessionHeader(ctx) + ("relaunch" to launches))
    }

    /**
     * Applies and persists a settings change. Mirror reaches the camera with the next connect's init commands; a changed
     * ε, distance or ambient is sent now (if streaming); a changed camera range is applied now (if streaming) or after
     * the next connect's init.
     */
    fun updateSettings(f: (LiveSettings) -> LiveSettings) = updateSettings(true, f)

    /**
     * [updateSettings]; with [persist] false the change applies at once but is neither saved nor logged until
     * [commitSettings] (or the next saved change): for a slider that calls this on every step of a drag.
     */
    fun updateSettings(persist: Boolean, f: (LiveSettings) -> LiveSettings) {
        val params = ArrayList<String>(3)
        val filters = ArrayList<String>(2) // display only: noted in a recording, nothing for the camera
        var lockChanged = false
        var blendChanged = false
        val next = synchronized(this) {
            val old = _settings.value
            val n = f(old)
            _settings.value = n
            if (n.emissivity != old.emissivity) params += "emissivity"
            if (n.distanceM != old.distanceM) params += "distance"
            if (n.ambientC != old.ambientC) params += "ambient"
            if (n.noiseFilter != old.noiseFilter) filters += CHANGED_NOISE
            if (n.detailBoost != old.detailBoost) filters += CHANGED_DETAIL
            lockChanged = n.rangeLock != old.rangeLock
            blendChanged = n.blend != old.blend
            n
        }
        if (params.isNotEmpty()) connection.sendCameraParams()
        (params + filters).forEach { recorderMade?.noteChange(it) }
        if (lockChanged) connection.onRangeLockChanged()
        if (blendChanged) {
            updatePhoneCam()
            growService()
        }
        if (!persist) {
            if (blendChanged) blendUnsaved = true
            unsaved = true
            return
        }
        saveAndLog(next, blendChanged)
    }

    @Volatile private var unsaved = false
    @Volatile private var blendUnsaved = false

    /** Saves and logs what [updateSettings] with persist false left unsaved (the end of a slider drag). */
    fun commitSettings() {
        if (unsaved) saveAndLog(_settings.value, false)
    }

    private fun saveAndLog(next: LiveSettings, blendChanged: Boolean) {
        val blendLog = blendChanged || blendUnsaved
        unsaved = false
        blendUnsaved = false
        store.save(next)
        if (blendLog) {
            val b = next.blend
            log.event("blend", mapOf(
                "mode" to b.mode.name, "opacity" to b.opacity,
                "syncMs" to b.syncMs, "thermalBelow" to b.thermalBelow, "pipCorner" to b.pipCorner, "aligned" to (b.alignment != null),
            ))
        }
        log.event("settings", mapOf(
            "quarterTurnsCw" to next.orientation.quarterTurnsCw, "flipX" to next.orientation.flipX,
            "mirrorCamera" to next.mirrorCamera, "hot" to next.showHot, "cold" to next.showCold, "centre" to next.showCentre,
            "palette" to next.palette.name, "unit" to next.unit.name,
            "range" to when (val r = next.rangeMode) {
                RangeMode.Auto -> "auto"
                is RangeMode.Manual -> "manual ${r.loC}..${r.hiC}"
            },
            "rangeLock" to next.rangeLock.name, "alarmHighC" to next.alarmHighC, "alarmLowC" to next.alarmLowC,
            "emissivity" to next.emissivity, "distanceM" to next.distanceM, "ambientC" to next.ambientC,
            "material" to next.materialName, "recordRaw" to next.recordRaw, "recordAudio" to next.recordAudio,
            "focusEdgesFrom" to next.focusEdgesFrom, "focusLimitHigh" to next.focusLimitHigh,
        ))
    }

    /** Saves [c] as the calibration of [gain] (replacing any) and logs it. */
    fun saveCalibration(gain: Gain, c: SavedCalibration) {
        synchronized(this) {
            corrections.save(gain, c)
            _calibrations.value = _calibrations.value + (gain to c)
        }
        recorderMade?.noteChange("calibration")
        log.event("calibration_saved", mapOf(
            "gain" to gain.name, "a" to c.correction.a, "b" to c.correction.b, "correction" to c.correction.describe(),
            "points" to c.points.joinToString("|") { "${it.first},${it.second}" }, "ems" to c.emsAt, "tu" to c.tuAt,
        ))
    }

    /** "Reset to camera values": drops the calibration of [gain]. */
    fun resetCalibration(gain: Gain) {
        val had = synchronized(this) {
            corrections.reset(gain)
            val h = _calibrations.value.containsKey(gain)
            _calibrations.value = _calibrations.value - gain
            h
        }
        if (had) recorderMade?.noteChange("calibration")
        log.event("calibration_reset", mapOf("gain" to gain.name, "had" to had))
    }

    /** Adds [m] to the user's materials; an entry with the same name is replaced. */
    fun saveMaterial(m: Material) = editMaterials { l -> l.filter { it.name != m.name } + m.copy(user = true) }

    fun deleteMaterial(name: String) = editMaterials { l -> l.filter { it.name != name } }

    private fun editMaterials(f: (List<Material>) -> List<Material>) {
        val next = synchronized(this) {
            val n = f(_userMaterials.value)
            _userMaterials.value = n
            kv.putString(K_USER_MATERIALS, encodeUserMaterials(n))
            n
        }
        log.event("materials", mapOf("count" to next.size))
    }

    /** Adds a tool for [shape]; false (nothing changes) at [io.github.mazengomaa.heatblend.core.MAX_TOOLS]. */
    fun addTool(shape: Shape): Boolean {
        var added = false
        editTools("add") { l -> l.add(shape)?.also { added = true } ?: l }
        return added
    }

    fun moveTool(id: Int, dx: Int, dy: Int) = editTools("move") { it.move(id, dx, dy) }

    fun removeTool(id: Int) = editTools("remove") { it.remove(id) }

    fun clearTools() = editTools("clear") { it.clear() }

    /** Applies [f]; publishes only if the list changed. Logs every change except moves (a drag sends many of them). */
    private fun editTools(op: String, f: (ToolList) -> ToolList) {
        val next = synchronized(this) {
            val n = f(toolList)
            if (n == toolList) return
            toolList = n
            _tools.value = n.tools
            _deltaPair.value = n.deltaPair
            n
        }
        if (op != "move") {
            log.event("tools", mapOf(
                "op" to op, "count" to next.tools.size, "kinds" to next.kinds(),
                "delta" to next.deltaPair?.let { "${it.first}-${it.second}" },
            ))
        }
    }

    /**
     * JVM tests only: a simulated camera link in place of libusb and UsbManager; [store] (if set) takes the captures,
     * [sink] (if set) makes the video encoders (last, so tests can pass it as a trailing lambda).
     */
    internal class TestLink(
        val native: NativeUsb, val host: UsbHost, val store: CaptureStore? = null,
        /** The connection's shutter retry / give-up and hold times (real time); the app's by default. */
        val shutterRetryMs: Long = CameraConnection.SHUTTER_RETRY_MS,
        val shutterGiveUpMs: Long = CameraConnection.SHUTTER_GIVE_UP_MS,
        val holdMs: Long = CameraConnection.HOLD_MS,
        /** The phone camera (FakePhoneFrames); the CAMERA permission counts as granted. */
        val phone: PhoneFrameSource? = null,
        /** The time of the stall watchdog; off by default, as a test sends its frames when it likes. */
        val stallMs: Long = Long.MAX_VALUE,
        /** The first wait before the phone camera is tried again after an error (real time). */
        val phoneRetryMs: Long = PHONE_RETRY_MS,
        /** Stands in for the recording service's start (audio, camera). */
        val startService: ((Boolean, Boolean) -> Unit)? = null,
        val sink: (() -> FrameSink)? = null,
    )

    companion object {
        /** SharedPreferences file of the live settings. */
        const val PREFS = "live"
        private const val K_USER_MATERIALS = "userMaterials"
        private const val K_NOTIFICATIONS_ASKED = "notificationsAsked"
        private const val PHONE_RETRY_MS = 1_000L
        private const val PHONE_RETRY_MAX_MS = 15_000L

        @Volatile private var instance: CameraRuntime? = null

        /**
         * Why a recording stops when the link leaves Streaming: [Recorder.UNPLUGGED] for an unplug (the detach broadcast,
         * or the device gone from under the stream, or no camera), [Recorder.FAILED] for a failed connection, else
         * [Recorder.LINK_LOST]. Null while streaming.
         */
        internal fun recordStopReason(s: ConnState): String? = when (s) {
            ConnState.Streaming -> null
            ConnState.NoCamera -> Recorder.UNPLUGGED
            is ConnState.Disconnected -> if (s.reason == REASON_UNPLUGGED || s.reason == REASON_DEVICE_GONE) Recorder.UNPLUGGED else Recorder.LINK_LOST
            is ConnState.Failed -> Recorder.FAILED
            else -> Recorder.LINK_LOST
        }

        fun get(ctx: Context): CameraRuntime =
            instance ?: synchronized(this) { instance ?: CameraRuntime(ctx.applicationContext).also { instance = it } }

        /**
         * JVM tests only: replaces the runtime with one on [link]. Only a test-installed runtime's session is closed: a plain
         * one (from [get], e.g. in the screenshot tests sharing this JVM) never opened the camera, and closing it would load
         * the real JNI library, which the JVM does not have.
         */
        internal fun installForTest(ctx: Context, link: TestLink): CameraRuntime = synchronized(this) {
            instance?.takeIf { it.onTestLink }?.session?.release()
            CameraRuntime(ctx.applicationContext, link).also { instance = it }
        }

        /** JVM tests only: drops the runtime (closing a test-installed one's session), so later tests in the process get a plain one. */
        internal fun uninstallForTest(): Unit = synchronized(this) {
            instance?.takeIf { it.onTestLink }?.session?.release()
            instance = null
        }

        private fun sessionHeader(ctx: Context): Map<String, Any?> {
            val v = try {
                ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
            } catch (_: Exception) {
                "?"
            }
            // The screen the layout gets (dp, without the system bars), the display density and the user's font size,
            // so a layout report can be checked against the real numbers.
            val cfg = ctx.resources.configuration
            return mapOf(
                "app" to v, "device" to Build.MODEL, "android" to Build.VERSION.RELEASE, "sdk" to Build.VERSION.SDK_INT,
                "abi" to Build.SUPPORTED_ABIS.joinToString(","),
                "screenDp" to "${cfg.screenWidthDp}x${cfg.screenHeightDp}", "density" to cfg.densityDpi, "fontScale" to cfg.fontScale,
            )
        }
    }
}
