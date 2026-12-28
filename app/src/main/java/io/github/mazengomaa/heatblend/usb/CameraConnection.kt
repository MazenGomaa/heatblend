package io.github.mazengomaa.heatblend.usb

import io.github.mazengomaa.heatblend.core.Commands
import io.github.mazengomaa.heatblend.core.DeviceInfo
import io.github.mazengomaa.heatblend.core.INFO_SHUTTER_IDS
import io.github.mazengomaa.heatblend.core.INFO_TPD_IDS
import io.github.mazengomaa.heatblend.core.VendorCommand
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.PropKind
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.StreamState
import io.github.mazengomaa.heatblend.core.TPD_DISTANCE
import io.github.mazengomaa.heatblend.core.TPD_EMS
import io.github.mazengomaa.heatblend.core.TPD_GAIN
import io.github.mazengomaa.heatblend.core.TPD_TU
import io.github.mazengomaa.heatblend.core.ambientToTu
import io.github.mazengomaa.heatblend.core.decodeProp
import io.github.mazengomaa.heatblend.core.distanceToRaw
import io.github.mazengomaa.heatblend.core.emissivityToEms
import io.github.mazengomaa.heatblend.core.logFields
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.log.AppLog
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** [ConnState.Disconnected] reason after the USB detach broadcast. */
const val REASON_UNPLUGGED = "camera unplugged"

/** [ConnState.Disconnected] reason when the stream ended because the device is gone (libusb: no device). */
const val REASON_DEVICE_GONE = "camera disconnected"

/** [ConnState.Disconnected] reason when the frames stopped without an unplug (Connect opens the camera again). */
const val REASON_STALLED = "the camera stopped sending pictures"

/** `gain_switch` reasons: the Auto range policy, the lock applied after a connect's init, the user changed the lock. */
const val GAIN_AUTO = "auto"
const val GAIN_LOCK = "lock"
const val GAIN_USER = "user"

/** `shutter_hold` reasons: the user turned it on or off, the hold time ran out, the camera link ended. */
const val HOLD_USER = "user"
const val HOLD_TIMEOUT = "timeout"
const val HOLD_DISCONNECT = "disconnect"
const val HOLD_BACKGROUND = "background"
const val HOLD_REFUSED = "refused"
const val HOLD_INIT = "init"

/** The newest "Shutter now" request. */
sealed interface ShutterState {
    object Idle : ShutterState { override fun toString() = "Idle" }

    /** The camera said "not now" (status 0x0E, its startup FFC schedule); retrying, asked at [sinceMs] (monotonic). */
    data class Waiting(val sinceMs: Long) : ShutterState
    object Done : ShutterState { override fun toString() = "Done" }
    data class Failed(val error: String?) : ShutterState
}

/** What the live screen shows about the camera link. */
sealed interface ConnState {
    object NoCamera : ConnState { override fun toString() = "NoCamera" }
    object NeedPermission : ConnState { override fun toString() = "NeedPermission" }
    /** No CAMERA permission: Android then refuses USB access to a video-class device without showing a dialog. */
    object NeedCameraPermission : ConnState { override fun toString() = "NeedCameraPermission" }
    object Connecting : ConnState { override fun toString() = "Connecting" }
    object Streaming : ConnState { override fun toString() = "Streaming" }
    data class Disconnected(val reason: String) : ConnState
    data class Failed(val message: String) : ConnState
}

/**
 * Owns the camera link: permission, open, start (with retries), the init commands after every connect, detach and
 * background/foreground. Every public call returns at once; USB work runs on [scope] (an IO dispatcher in the app),
 * never on the caller's thread. Open, start, stop and close run one at a time under [lifecycle].
 *
 * Init commands (auto shutter ON, then mirror per [LiveSettings.mirrorCamera]) go out only after the session reports
 * [StreamState.Streaming] (first non-blank frame) and the wIndex probe passed, on every connect: nothing persists in
 * the camera.
 *
 * Each detach/background starts a new generation; work from an older generation is cancelled and can no longer change
 * [connState], so a late step of an abandoned connect never overwrites "camera unplugged".
 *
 * Camera range (gain, TPD id5): [gain] is HIGH at every connect (the power-on gain), then
 * what the camera reports after init (it keeps a gain across a stream stop without a replug), then what was written
 * and acknowledged. After init, a fixed [LiveSettings.rangeLock] is applied ([GAIN_LOCK]); [switchGain] serves the Auto
 * policy and the user. A gain write goes out only while streaming, after init, one switch at a time. [switching] is
 * true from the write until the first changed frame after the camera's gain-change FFC (about 100 identical frames),
 * at most [switchMaxMs]: the picture is not the scene meanwhile.
 *
 * Shutter: [manualShutter] sends `manual_shutter`; the camera refuses it with status 0x0E
 * during its startup FFC schedule (about 30 s), so it is retried every [shutterRetryMs] for up to [shutterGiveUpMs].
 * [holdAutoShutter] turns the camera's auto shutter off (SHUTTER id0 = 0) for [holdMs], then on again; the hold also
 * ends when the user turns it off, and on a detach, background or stream end (the next init sends auto shutter ON). An
 * auto shutter ON the camera did not take is retried, then reported ([autoShutterStuckOff]).
 */
class CameraConnection(
    private val host: UsbHost,
    private val session: UvcSession,
    private val log: AppLog,
    private val scope: CoroutineScope,
    private val settings: () -> LiveSettings,
    private val retryDelayMs: Long = 500,
    private val switchMaxMs: Long = SWITCH_MAX_MS,
    private val shutterRetryMs: Long = SHUTTER_RETRY_MS,
    private val shutterGiveUpMs: Long = SHUTTER_GIVE_UP_MS,
    private val holdMs: Long = HOLD_MS,
    private val cameraAllowed: () -> Boolean = { true },
) {
    private val _connState = MutableStateFlow<ConnState>(ConnState.NoCamera)
    val connState: StateFlow<ConnState> = _connState

    private val _gain = MutableStateFlow(Gain.HIGH)

    /** The gain the camera runs in (see the class doc). Frames during [switching] may still be of the old gain. */
    val gain: StateFlow<Gain> = _gain

    private val _switching = MutableStateFlow(false)

    /** A gain switch is under way: from the write until the picture is back (or [switchMaxMs]). */
    val switching: StateFlow<Boolean> = _switching

    private val _shutterState = MutableStateFlow<ShutterState>(ShutterState.Idle)

    /** The newest [manualShutter] request; back to Idle at every connect. */
    val shutterState: StateFlow<ShutterState> = _shutterState

    private val _holdFailed = MutableStateFlow(false)

    /** The camera refused the newest auto-shutter hold (after one retry), so no hold is on; cleared by the next hold and at every connect. */
    val holdFailed: StateFlow<Boolean> = _holdFailed

    private val _autoShutterStuckOff = MutableStateFlow(false)

    /** The camera did not take "auto shutter on" in any of [AUTO_SHUTTER_TRIES] tries: without its shutter the readings drift. False again once it takes one, and at every connect. */
    val autoShutterStuckOff: StateFlow<Boolean> = _autoShutterStuckOff

    private val shutterBusy = AtomicBoolean(false) // a request is on its way (until its job completes, also cancelled)

    private val holdLock = Any()
    private var holdEndsAt: Long? = null // guarded by holdLock; monotonic ms
    private var holdJob: Job? = null // guarded by holdLock; re-enables the auto shutter at holdEndsAt

    /** One gain switch at a time, including its wait for the picture; a queued switch re-checks the gain. */
    private val gainLock = Mutex()

    private val _settingsBlocked = MutableStateFlow(false)

    /** The wIndex probe failed on this stream: no setting (emissivity, range, shutter) reaches the camera until a replug. */
    val settingsBlocked: StateFlow<Boolean> = _settingsBlocked

    /** Result of the newest native open, for the debug console. */
    @Volatile var lastOpen: OpenResult? = null
        private set

    private val lifecycle = Mutex()
    private var connection: HostConnection? = null // guarded by lifecycle

    private val genLock = Any()
    private var generation = 0 // guarded by genLock
    private var work: CompletableJob = newWork() // guarded by genLock; parent of connect and watch jobs

    /** Serialises every TPD send (read settings, then write) so the last write on the wire carries the newest settings. */
    private val paramsLock = Mutex()

    /** Generation whose init commands have run (probe passed); -1 = none. Camera-parameter changes go out only then. */
    @Volatile private var initGen = -1

    @Volatile private var permissionPending = false
    @Volatile private var inBackground = false
    @Volatile private var permissionGen = -1 // generation that asked for permission

    private fun newWork() = SupervisorJob(scope.coroutineContext[Job])

    /** Starts a connect. [source] is "attach", "button", "foreground" or "permission" (logged). */
    fun connect(source: String) {
        val (gen, parent) = synchronized(genLock) { generation to work }
        connectIn(source, gen, parent)
    }

    /** A connect bound to generation [gen]: a detach/background after it cancels [parent] and makes it a no-op. */
    private fun connectIn(source: String, gen: Int, parent: Job) {
        log.event("connect_requested", mapOf("source" to source))
        scope.launch(parent) { lifecycle.withLock { connectLocked(gen, parent) } }
    }

    fun onPermissionResult(granted: Boolean) {
        permissionPending = false
        log.event("usb_permission", mapOf("granted" to granted))
        if (granted) {
            if (inBackground) log.event("connect_skipped", mapOf("reason" to "permission granted in background"))
            else connect("permission") // in background, onForeground connects
        } else {
            setState(permissionGen, ConnState.Failed("USB permission denied")) // not after an unplug or background
        }
    }

    /** Android reported the camera unplugged. Native handle first, Java connection second. */
    fun onDetached() {
        log.event("usb_detached")
        permissionPending = false
        endHold(HOLD_DISCONNECT)
        newGeneration(ConnState.Disconnected(REASON_UNPLUGGED))
        session.markDisconnected("USB detach broadcast")
        scope.launch { lifecycle.withLock { closeLocked() } }
    }

    /** The app left the screen: stop the stream and release the camera. */
    fun onBackground() {
        log.event("background")
        inBackground = true
        permissionPending = false
        endHold(HOLD_BACKGROUND)
        newGeneration(ConnState.Disconnected("in background"))
        scope.launch { lifecycle.withLock { closeLocked() } }
    }

    /** The app is visible again: reconnect, but only to a camera that is present and already permitted. */
    fun onForeground() {
        log.event("foreground")
        inBackground = false
        val (gen, parent) = synchronized(genLock) { generation to work }
        scope.launch(parent) { // a background right after this cancels it
            val d = host.findCamera()
            when {
                d == null -> setState(gen, ConnState.NoCamera)
                !cameraAllowed() -> setState(gen, ConnState.NeedCameraPermission)
                !host.hasPermission(d) -> setState(gen, ConnState.NeedPermission)
                isCurrent(gen) -> connectIn("foreground", gen, parent)
            }
        }
    }

    /** Final shutdown for the owner's onCleared. Blocks; call off the main thread. */
    fun release() {
        endHold(HOLD_DISCONNECT)
        newGeneration(ConnState.Disconnected("closed"))
        runBlocking { lifecycle.withLock { closeLocked() } }
    }

    private fun newGeneration(state: ConnState) = synchronized(genLock) {
        generation++
        work.cancel()
        work = newWork()
        _connState.value = state
        _switching.value = false
    }

    private fun isCurrent(gen: Int) = synchronized(genLock) { gen == generation }

    internal fun generationForTest(): Int = synchronized(genLock) { generation }

    /** Sets [switching] only if no detach/background began a new generation since [gen] (which would clear it, never to be set again). */
    internal fun markSwitching(gen: Int): Boolean = synchronized(genLock) {
        if (gen != generation) return false
        _switching.value = true
        true
    }

    /** Sets the state only if no detach/background happened since [gen] began. */
    private fun setState(gen: Int, state: ConnState): Boolean = synchronized(genLock) {
        if (gen != generation) return false
        _connState.value = state
        true
    }

    private suspend fun connectLocked(gen: Int, parent: Job) {
        if (!isCurrent(gen)) return // a detach/background came first
        val d = host.findCamera()
        if (d == null) {
            closeLocked()
            log.event("no_camera")
            setState(gen, ConnState.NoCamera)
            return
        }
        if (!cameraAllowed()) {
            log.event("camera_permission_missing")
            setState(gen, ConnState.NeedCameraPermission)
            return
        }
        if (!host.hasPermission(d)) {
            setState(gen, ConnState.NeedPermission)
            if (!permissionPending) {
                permissionPending = true
                permissionGen = gen
                log.event("usb_permission_requested")
                host.requestPermission(d)
            }
            return
        }
        val s = session.state.value
        if (connection != null && (s == StreamState.Starting || s == StreamState.Streaming)) {
            log.event("connect_skipped", mapOf("reason" to "already streaming"))
            return
        }
        closeLocked()
        initGen = -1
        if (!isCurrent(gen)) return
        _gain.value = Gain.HIGH // the power-on gain until the camera says otherwise after init
        _switching.value = false
        _shutterState.value = ShutterState.Idle
        _holdFailed.value = false
        _autoShutterStuckOff.value = false
        _settingsBlocked.value = false
        if (!setState(gen, ConnState.Connecting)) return
        val c = host.openConnection(d)
        if (c == null) {
            log.event("open_failed", mapOf("error" to "UsbManager.openDevice returned null"))
            setState(gen, ConnState.Failed("could not open the USB device"))
            return
        }
        connection = c
        val r = session.open(c.fd)
        lastOpen = r
        if (!r.ok) {
            closeLocked()
            setState(gen, ConnState.Failed("open failed: ${r.error}"))
            return
        }
        currentCoroutineContext().ensureActive()
        var res = session.start()
        var attempt = 1
        while (!res.ok && attempt < START_ATTEMPTS) {
            log.event("start_retry_wait", mapOf("attempt" to attempt, "error" to res.error, "delayMs" to retryDelayMs))
            delay(retryDelayMs)
            currentCoroutineContext().ensureActive()
            res = session.start()
            attempt++
        }
        if (!res.ok) {
            closeLocked()
            log.event("connect_failed", mapOf("attempts" to attempt, "error" to res.error))
            setState(gen, ConnState.Failed("start failed: ${res.error}"))
            return
        }
        scope.launch(parent) { watch(gen, parent) }
    }

    /** Follows one stream: Connecting -> Streaming, init commands once the probe passed, then the end of the stream. */
    private suspend fun watch(gen: Int, parent: Job) {
        val first = session.state.first { it != StreamState.Starting }
        if (first != StreamState.Streaming) {
            setState(gen, ended(first))
            return
        }
        setState(gen, ConnState.Streaming)
        val (s, probe) = combine(session.state, session.probeOk) { s, p -> s to p }
            .first { (s, p) -> s != StreamState.Streaming || p != null }
        if (s == StreamState.Streaming) {
            if (probe == true) {
                val shutterOn = paramsLock.withLock { initGen = gen; sendInitCommands() }
                if (!shutterOn) scope.launch(parent) { enableAutoShutter(gen, HOLD_INIT) }
                // Its own job: a switch waiting for the picture must not hold up noticing the end of the stream.
                scope.launch(parent) { gainLock.withLock { gainAfterInit(gen) } }
            } else {
                synchronized(genLock) { if (gen == generation) _settingsBlocked.value = true }
                log.event("init_skipped", mapOf("reason" to "wIndex probe failed"))
            }
        }
        val end = session.state.first { it != StreamState.Streaming }
        if (isCurrent(gen)) endHold(HOLD_DISCONNECT)
        setState(gen, ended(end))
    }

    private fun ended(s: StreamState): ConnState =
        if (s == StreamState.Disconnected) ConnState.Disconnected(session.endReason ?: REASON_DEVICE_GONE) else ConnState.Disconnected("stream stopped")

    /**
     * Queues the three camera-parameter writes (emissivity, distance, ambient) on the IO scope when streaming; otherwise
     * nothing (they go out with the next connect's init commands). Only after the probe passed and init ran; called when the user changes one of them.
     */
    fun sendCameraParams() {
        val (gen, parent) = synchronized(genLock) { generation to work }
        if (_connState.value != ConnState.Streaming || initGen != gen) return // init (after the probe) sends the latest values
        scope.launch(parent) {
            paramsLock.withLock {
                if (!isCurrent(gen) || initGen != gen) return@withLock
                log.event("camera_params", sendTpd())
            }
        }
    }

    /**
     * Queues a switch to [g] ([reason]: [GAIN_AUTO] or [GAIN_USER]) on the IO scope. Only while streaming after init;
     * otherwise nothing (the next connect applies the lock). When its turn comes it is dropped if the camera is in [g]
     * already, or (for Auto) if the lock is no longer Auto.
     */
    fun switchGain(g: Gain, reason: String) {
        val (gen, parent) = synchronized(genLock) { generation to work }
        if (_connState.value != ConnState.Streaming || initGen != gen) return
        scope.launch(parent) { gainLock.withLock { switchLocked(gen, g, reason) } }
    }

    /** The user changed [LiveSettings.rangeLock]: a fixed range is applied now (if streaming); Auto leaves it to the policy. */
    fun onRangeLockChanged() {
        settings().rangeLock.fixedGain?.let { switchGain(it, GAIN_USER) }
    }

    /**
     * "Shutter now": queues `manual_shutter` on the IO scope when streaming after init, else nothing. Status 0x0E ("not
     * now") is retried every [shutterRetryMs] while [shutterGiveUpMs] has not passed; any other error fails at once. A
     * request while one is on its way is ignored. Logs `shutter` once per request.
     */
    fun manualShutter() {
        val (gen, parent) = synchronized(genLock) { generation to work }
        if (_connState.value != ConnState.Streaming || initGen != gen) return
        if (!shutterBusy.compareAndSet(false, true)) return
        val start = nowMs()
        scope.launch(parent) {
            var attempts = 0
            var out: CommandOutcome
            while (true) {
                // Never inside a gain switch: the switch knows the picture is back by the camera's own FFC.
                out = gainLock.withLock { paramsLock.withLock { session.run(Commands.manualFfc()) } }
                attempts++
                if (out.ok || out.status != STATUS_NOT_NOW || nowMs() - start + shutterRetryMs > shutterGiveUpMs) break
                if (attempts == 1) setShutter(gen, ShutterState.Waiting(start))
                delay(shutterRetryMs)
            }
            if (setShutter(gen, if (out.ok) ShutterState.Done else ShutterState.Failed(out.error))) {
                log.event("shutter", mapOf("ok" to out.ok, "attempts" to attempts, "waitedMs" to nowMs() - start, "error" to out.error))
            }
        }.invokeOnCompletion { shutterBusy.set(false) }
    }

    /** Sets [shutterState] only if no detach/background happened since [gen] began (the next connect starts from Idle). */
    private fun setShutter(gen: Int, st: ShutterState): Boolean = synchronized(genLock) {
        if (gen != generation) return false
        _shutterState.value = st
        true
    }

    /**
     * The Device info screen (on open and on Refresh): device_info 0..7, the TPD values the camera applies (gain, ε,
     * distance, ambient), the shutter settings ([INFO_SHUTTER_IDS]) and `cur_vtemp`, read on the command thread. Reads
     * only: nothing is written. Only while streaming after init and never inside a gain switch (waits for it under
     * [gainLock]); null otherwise, or when a detach/background came first. Logs `device_info` when [logIt] (on open).
     */
    suspend fun readDeviceInfo(logIt: Boolean): DeviceInfo? {
        val gen = synchronized(genLock) { generation }
        if (_connState.value != ConnState.Streaming || initGen != gen) return null
        val d = gainLock.withLock {
            paramsLock.withLock {
                if (!isCurrent(gen) || session.state.value != StreamState.Streaming) null
                else DeviceInfo(
                    info = (0..7).map { t -> readBytes(Commands.deviceInfo(t)) },
                    tpd = INFO_TPD_IDS.associateWith { readProp(Commands.getProp(PropKind.TPD, it)) },
                    shutter = INFO_SHUTTER_IDS.associateWith { readProp(Commands.getProp(PropKind.SHUTTER, it)) },
                    vtemp = readProp(Commands.curVtemp()),
                )
            }
        } ?: return null
        if (logIt && isCurrent(gen)) log.event("device_info", d.logFields())
        return d
    }

    private suspend fun readBytes(cmd: VendorCommand): ByteArray? = session.run(cmd).let { r -> r.data?.takeIf { r.ok } }

    /** A 2-byte big-endian answer, or null. */
    private suspend fun readProp(cmd: VendorCommand): Int? = readBytes(cmd)?.takeIf { it.size >= 2 }?.let(::decodeProp)

    /** Milliseconds until the auto-shutter hold ends, or null when the auto shutter is not held. */
    fun holdLeftMs(): Long? = synchronized(holdLock) { holdEndsAt?.let { (it - nowMs()).coerceAtLeast(0) } }

    /**
     * Turns the auto-shutter hold on (auto shutter OFF for [holdMs]; on again restarts the time) or off (auto shutter ON
     * at once; [reason] for the log: [HOLD_USER], or [HOLD_BACKGROUND] when the camera stays on for a recording). Only
     * while streaming after init; otherwise nothing (every init turns the auto shutter on).
     */
    fun holdAutoShutter(on: Boolean, reason: String = HOLD_USER) {
        val (gen, parent) = synchronized(genLock) { generation to work }
        if (_connState.value != ConnState.Streaming || initGen != gen) return
        if (!on) {
            if (clearHold() != null) scope.launch(parent) { enableAutoShutter(gen, reason) }
            return
        }
        synchronized(holdLock) {
            holdJob?.cancel()
            holdEndsAt = nowMs() + holdMs
            _holdFailed.value = false
            lateinit var job: Job
            job = scope.launch(parent, start = CoroutineStart.LAZY) {
                // The camera may refuse for a moment (busy in an FFC, a short link drop): one retry, then the hold is off.
                var ok = sendAutoShutter(gen, auto = false, HOLD_USER) ?: return@launch
                if (!ok) {
                    delay(shutterRetryMs)
                    ok = sendAutoShutter(gen, auto = false, HOLD_USER) ?: return@launch
                }
                if (!ok) {
                    synchronized(holdLock) {
                        if (holdJob != job) return@launch
                        holdEndsAt = null
                        holdJob = null
                        _holdFailed.value = true
                    }
                    log.event("shutter_hold", mapOf("on" to false, "reason" to HOLD_REFUSED))
                    return@launch
                }
                delay(holdMs)
                synchronized(holdLock) {
                    if (holdJob != job) return@launch // turned off or restarted meanwhile
                    holdEndsAt = null
                    holdJob = null
                }
                enableAutoShutter(gen, HOLD_TIMEOUT)
            }
            holdJob = job
            job.start()
        }
    }

    /** Clears the hold and cancels its timer; returns the old end time (null when there was no hold). */
    private fun clearHold(): Long? = synchronized(holdLock) {
        val was = holdEndsAt
        holdJob?.cancel()
        holdJob = null
        holdEndsAt = null
        was
    }

    /** The camera link ended ([reason]): nothing to send (the next init turns the auto shutter on), only the state. */
    private fun endHold(reason: String) {
        if (clearHold() != null) log.event("shutter_hold", mapOf("on" to false, "reason" to reason))
    }

    /** Auto shutter ON, up to [AUTO_SHUTTER_TRIES] tries [shutterRetryMs] apart; a detach, background or new hold ends them. */
    private suspend fun enableAutoShutter(gen: Int, reason: String) {
        repeat(AUTO_SHUTTER_TRIES) { n ->
            if (n > 0) delay(shutterRetryMs)
            if (sendAutoShutter(gen, auto = true, reason) ?: return) return
        }
        setStuckOff(gen, true)
    }

    /** Sets [autoShutterStuckOff] only if no detach/background happened since [gen] began. */
    private fun setStuckOff(gen: Int, stuck: Boolean) = synchronized(genLock) { if (gen == generation) _autoShutterStuckOff.value = stuck }

    /**
     * Writes SHUTTER id0 ([auto] = auto shutter on) unless a detach/background, or for ON a new hold, came first (null);
     * logs `shutter_hold`; true when the camera took it.
     */
    private suspend fun sendAutoShutter(gen: Int, auto: Boolean, reason: String): Boolean? {
        val out = paramsLock.withLock {
            if (isCurrent(gen) && !(auto && holdLeftMs() != null)) session.run(Commands.setProp(PropKind.SHUTTER, SH_SWITCH, if (auto) 1 else 0)) else null
        } ?: return null
        log.event("shutter_hold", mapOf("on" to !auto, "reason" to reason, "ok" to out.ok, "error" to out.error))
        if (auto && out.ok) setStuckOff(gen, false)
        return out.ok
    }

    /** After init (under [gainLock]): reads the camera's gain, then applies a fixed lock if it differs. */
    private suspend fun gainAfterInit(gen: Int) {
        if (!isCurrent(gen) || initGen != gen) return
        val (r, v) = readGain(gen, nowMs()) // no answer, or not a gain: keep the power-on assumption
        log.event("gain_read", mapOf("ok" to r.ok, "value" to v, "gain" to _gain.value.name, "error" to r.error))
        val want = settings().rangeLock.fixedGain ?: return
        switchLocked(gen, want, GAIN_LOCK)
    }

    /**
     * Under [gainLock]: asks the camera which gain it is in and sets [gain] from the answer. A failed read is tried again,
     * [GAIN_READS] times in all while [switchMaxMs] since [startMs] has not passed. Returns the last outcome and value
     * (null = no answer).
     */
    private suspend fun readGain(gen: Int, startMs: Long): Pair<CommandOutcome, Int?> {
        var r = session.run(Commands.getProp(PropKind.TPD, TPD_GAIN))
        var n = 1
        while (!r.ok && !r.refused && n < GAIN_READS && nowMs() - startMs < switchMaxMs) {
            delay(retryDelayMs)
            r = session.run(Commands.getProp(PropKind.TPD, TPD_GAIN))
            n++
        }
        val v = r.data?.takeIf { r.ok && it.size >= 2 }?.let(::decodeProp)
        when (v) {
            GAIN_ID_HIGH -> setGain(gen, Gain.HIGH)
            GAIN_ID_LOW -> setGain(gen, Gain.LOW)
        }
        return r to v
    }

    /** Sets [gain] only if no detach/background happened since [gen] began (the next connect starts from HIGH). */
    private fun setGain(gen: Int, g: Gain) = synchronized(genLock) { if (gen == generation) _gain.value = g }

    /**
     * Under [gainLock]: writes the gain, then holds [switching] until the picture is back. Logs `gain_switch` once the
     * write was sent, also when a detach/background cancels the wait (`cancelled`). A write that failed is followed by a
     * read, and [gain] is what the camera answers (`readBack`).
     */
    private suspend fun switchLocked(gen: Int, g: Gain, reason: String) {
        if (!isCurrent(gen) || initGen != gen || _gain.value == g) return
        if (reason == GAIN_AUTO && settings().rangeLock != RangeLock.Auto) return // the user locked meanwhile
        if (session.state.value != StreamState.Streaming) return // never without a stream (it wedges the camera)
        val start = nowMs()
        val ffcBefore = session.stats.ffcEventCount()
        if (!markSwitching(gen)) return
        var out: CommandOutcome? = null
        var timedOut = false
        var readBack: Int? = null
        try {
            out = paramsLock.withLock {
                if (isCurrent(gen)) session.run(Commands.setProp(PropKind.TPD, TPD_GAIN, if (g == Gain.HIGH) GAIN_ID_HIGH else GAIN_ID_LOW))
                else null
            } ?: return
            if (out.ok) {
                setGain(gen, g)
                timedOut = !awaitPicture(ffcBefore, start)
            } else if (!out.refused) { // sent, but the outcome is unknown: the camera may have switched all the same
                readBack = readGain(gen, start).second
                if (_gain.value == g) timedOut = !awaitPicture(ffcBefore, start)
            }
        } finally {
            if (isCurrent(gen)) _switching.value = false
            val o = out
            if (o != null) {
                log.event("gain_switch", mapOf(
                    "to" to g.name, "ok" to o.ok, "busyMs" to nowMs() - start, "cmdBusyMs" to o.busyMs, "timedOut" to timedOut,
                    "cancelled" to !isCurrent(gen), "reason" to reason, "error" to o.error,
                ) + (if (o.ok) emptyMap() else mapOf("readBack" to readBack)))
            }
        }
    }

    /**
     * Waits for the first frame that is not frozen after an FFC onset newer than [ffcBefore] (the gain-change FFC), or
     * for the stream to end. False when [switchMaxMs] since [startMs] passed first.
     */
    private suspend fun awaitPicture(ffcBefore: Int, startMs: Long): Boolean {
        val left = switchMaxMs - (nowMs() - startMs)
        if (left <= 0) return false
        val stats = session.stats
        return withTimeoutOrNull(left) {
            combine(session.frameSeq, session.state) { _, s -> s }.first { s ->
                s != StreamState.Streaming || (stats.ffcEventCount() > ffcBefore && !session.ffcActive.value)
            }
        } != null
    }

    private fun nowMs() = System.nanoTime() / 1_000_000

    /** Emissivity, distance, ambient, in that order; returns the log fields. */
    private suspend fun sendTpd(): Map<String, Any?> {
        val s = settings()
        val ems = emissivityToEms(s.emissivity)
        val dist = distanceToRaw(s.distanceM)
        val tu = ambientToTu(s.ambientC)
        val e = session.run(Commands.setProp(PropKind.TPD, TPD_EMS, ems))
        val d = session.run(Commands.setProp(PropKind.TPD, TPD_DISTANCE, dist))
        val t = session.run(Commands.setProp(PropKind.TPD, TPD_TU, tu))
        return mapOf(
            "ems" to ems, "emsOk" to e.ok, "distanceRaw" to dist, "distanceOk" to d.ok, "tu" to tu, "tuOk" to t.ok,
            "error" to (e.error ?: d.error ?: t.error),
        )
    }

    /**
     * Nothing persists in the camera: these go out after every connect. Order: auto shutter ON, mirror, ε, distance,
     * ambient. Returns whether the camera took auto shutter ON.
     */
    private suspend fun sendInitCommands(): Boolean {
        val mirror = if (settings().mirrorCamera) MIRROR_ON else MIRROR_OFF
        val shutter = session.run(Commands.setProp(PropKind.SHUTTER, SH_SWITCH, 1))
        val mir = session.run(Commands.setProp(PropKind.IMAGE, IMG_MIRROR, mirror))
        val tpd = sendTpd()
        log.event(
            "init_commands",
            mapOf("autoShutter" to shutter.ok, "mirror" to mirror, "mirrorOk" to mir.ok, "error" to (shutter.error ?: mir.error ?: tpd["error"])) +
                tpd.filterKeys { it != "error" },
        )
        return shutter.ok
    }

    /** Stops and closes the native session, then the platform connection (native code never holds a closed fd). */
    private fun closeLocked() {
        val c = connection ?: return
        session.stop()
        session.close()
        c.close()
        connection = null
        log.event("connection_closed")
    }

    companion object {
        private const val START_ATTEMPTS = 3
        private const val SH_SWITCH = 0
        private const val IMG_MIRROR = 9
        private const val MIRROR_ON = 3
        private const val MIRROR_OFF = 0
        private const val GAIN_ID_HIGH = 1
        private const val GAIN_ID_LOW = 0
        private const val GAIN_READS = 3
        private const val AUTO_SHUTTER_TRIES = 4
        private const val STATUS_NOT_NOW = 0x0E
        internal const val SHUTTER_RETRY_MS = 3_000L
        internal const val SHUTTER_GIVE_UP_MS = 60_000L
        internal const val HOLD_MS = 120_000L

        /** The longest a gain switch holds the picture (the camera's: about 2.6 s busy, then about 4 s frozen). */
        private const val SWITCH_MAX_MS = 8_000L
    }
}
