package io.github.mazengomaa.heatblend.usb

import android.os.SystemClock
import io.github.mazengomaa.heatblend.core.CommandError
import io.github.mazengomaa.heatblend.core.CommandTimeout
import io.github.mazengomaa.heatblend.core.Commands
import io.github.mazengomaa.heatblend.core.FRAME_BYTES
import io.github.mazengomaa.heatblend.core.FfcDetector
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.StreamState
import io.github.mazengomaa.heatblend.core.StreamStats
import io.github.mazengomaa.heatblend.core.Step
import io.github.mazengomaa.heatblend.core.THERMAL_OFFSET
import io.github.mazengomaa.heatblend.core.VendorCommand
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.execute
import io.github.mazengomaa.heatblend.core.isBlank
import io.github.mazengomaa.heatblend.core.readThermal
import io.github.mazengomaa.heatblend.core.thermalShorts
import io.github.mazengomaa.heatblend.core.refusal
import io.github.mazengomaa.heatblend.core.toFields
import io.github.mazengomaa.heatblend.core.wIndexProbeOk
import io.github.mazengomaa.heatblend.log.AppLog
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

class CommandOutcome(
    val ok: Boolean,
    val data: ByteArray?,
    val busyMs: Long,
    val error: String?,
    val refused: Boolean = false,
    /** The camera's error status when it answered one (for example 0x0E: "not now" to a manual shutter), else null. */
    val status: Int? = null,
) {
    val dataHex: String? get() = data?.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
}

/**
 * One camera on one native USB session. Lifecycle calls (open, start, stop, close) are serialised by one lock, so
 * overlapping taps or broadcasts can never run two native lifecycle calls at once. Vendor commands run one at a time
 * on a single command thread and are checked against [refusal] before anything is sent. The frame thread never takes
 * the lifecycle lock; it only reports "device gone" through [markDisconnected].
 */
class UvcSession(
    private val native: NativeUsb,
    private val log: AppLog,
    private val clock: () -> Long = System::currentTimeMillis,
    private val nanoClock: () -> Long = System::nanoTime,
    /** The clock of frame arrival times (SystemClock.elapsedRealtimeNanos, the phone camera's clock); read once per frame. */
    private val realtimeNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    /** No frame for this long while streaming ends the stream ([markStalled]). */
    private val stallMs: Long = STALL_MS,
    /** No picture (blank frames or none) for this long after the start ends the stream too. */
    private val startStallMs: Long = START_STALL_MS,
    /** The longest a stop waits for a running gain write. */
    private val gainWaitMs: Long = GAIN_WAIT_MS,
) {
    private val _state = MutableStateFlow(StreamState.Stopped)
    val state: StateFlow<StreamState> = _state

    private val _probeOk = MutableStateFlow<Boolean?>(null)
    val probeOk: StateFlow<Boolean?> = _probeOk

    private val _frameSeq = MutableStateFlow(0L)
    val frameSeq: StateFlow<Long> = _frameSeq

    private val _ffcActive = MutableStateFlow(false)
    val ffcActive: StateFlow<Boolean> = _ffcActive

    /** The newest complete frame (196,608 B, direct). Overwritten in place by the frame thread. */
    val latestFrame: ByteBuffer = ByteBuffer.allocateDirect(FRAME_BYTES)

    /** Thermal half of [latestFrame] as uint16 values, rewritten in place by the frame thread. Other threads must not read it directly (it can be mid-write); use [snapshotThermal]. */
    val thermal = ShortArray(W * H)
    private val thermalLock = Any()
    private var thermalFfc = false
    private var thermalTimeNs = 0L // arrival of the frame in [thermal]; 0 before the first frame

    /** Copies the current thermal frame into [dest] (size W*H) and returns whether that same frame is an FFC (calibrating) frame. Atomic with respect to frame updates, so [dest] is never torn. */
    fun snapshotThermal(dest: ShortArray): Boolean = synchronized(thermalLock) {
        thermal.copyInto(dest)
        thermalFfc
    }

    /** [snapshotThermal], and the frame's arrival time (elapsedRealtimeNanos; 0 before any frame) into [timeOut][0]. */
    fun snapshotThermalTimed(dest: ShortArray, timeOut: LongArray): Boolean = synchronized(thermalLock) {
        thermal.copyInto(dest)
        timeOut[0] = thermalTimeNs
        thermalFfc
    }

    @Volatile var stats = StreamStats()
        private set

    private val thermalView = thermalShorts(latestFrame) // frame thread only
    private var ffc = FfcDetector()
    private val transport = UsbTransport(native)
    private val cmdExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "uvc-commands").apply { isDaemon = true } }
    private val cmdDispatcher = cmdExecutor.asCoroutineDispatcher()

    private val life = ReentrantLock()
    @Volatile private var running = false
    @Volatile private var closing = false
    @Volatile private var frameThread: Thread? = null
    private var nativeStreaming = false // guarded by life

    /** Guards the two flags: a gain write without a stream wedges the camera, so a stop and a gain write exclude each other. */
    private val gainGate = ReentrantLock()
    private val gainWriteDone = gainGate.newCondition()
    private var stopping = false
    private var gainWriting = false

    fun open(fd: Int): OpenResult = life.withLock {
        stopLocked()
        val r = native.open(fd)
        val fields = mapOf(
            "ok" to r.ok, "error" to r.error,
            "kernelDriverWasActive" to r.kernelDriverWasActive.toString(), "claimed" to r.claimed.toString(),
        )
        _state.value = StreamState.Stopped
        _probeOk.value = null
        log.event(if (r.ok) "open" else "open_failed", fields)
        r
    }

    fun start(): StartResult = life.withLock {
        if (running) return@withLock StartResult(false, "already running", 0, 0)
        if (nativeStreaming) stopLocked() // left over from a device that vanished
        stats = StreamStats()
        synchronized(thermalLock) {
            ffc = FfcDetector()
            thermalFfc = false // a new stream never starts "calibrating" from the last one's flag
        }
        _probeOk.value = null
        endReason = null
        var r = native.startStream(ISO_TRANSFERS, ISO_PACKETS)
        // The Android 17 phone kernel refused even one 32-packet transfer (errno 12). Try smaller ones and log which size works.
        for (packets in FALLBACK_PACKETS) {
            if (r.ok || r.error?.contains("submit iso transfer") != true) break
            log.event("start_retry", mapOf("error" to r.error, "nextPackets" to packets))
            r = native.startStream(minOf(MAX_TRANSFERS, ISO_TRANSFERS * ISO_PACKETS / packets), packets)
        }
        if (!r.ok) {
            _state.value = StreamState.Stopped
            log.event("start_failed", mapOf("error" to r.error))
            return@withLock r
        }
        nativeStreaming = true
        _state.value = StreamState.Starting
        log.event("stream_started", mapOf("alt" to r.alt, "packetBytes" to r.packetBytes, "raw" to r.raw))
        running = true
        frameThread = Thread(::frameLoop, "uvc-frames").also { it.start() }
        r
    }

    fun stop() = life.withLock { stopLocked() }

    private fun stopLocked() {
        val wasActive = running || nativeStreaming
        holdOffGainWrites()
        running = false
        if (nativeStreaming) {
            native.stopStream()
            nativeStreaming = false
        }
        val t = frameThread
        if (t != null && t !== Thread.currentThread()) t.join(1500)
        frameThread = null
        while (true) { // a concurrent markDisconnected wins
            val cur = _state.value
            if (cur == StreamState.Disconnected || _state.compareAndSet(cur, StreamState.Stopped)) break
        }
        gainGate.withLock { stopping = false }
        if (wasActive) log.event("stream_stopped")
    }

    /** Lets no new gain write start until the stop is over, and waits for a running one (at most [gainWaitMs]). */
    private fun holdOffGainWrites() {
        val t0 = System.nanoTime()
        val finished = gainGate.withLock {
            stopping = true
            if (!gainWriting) return
            var left = TimeUnit.MILLISECONDS.toNanos(gainWaitMs)
            while (gainWriting && left > 0) left = gainWriteDone.awaitNanos(left)
            !gainWriting
        }
        log.event("stop_waited", mapOf("ms" to (System.nanoTime() - t0) / 1_000_000, "gainWriteFinished" to finished))
    }

    /** Releases the native device. Waits for a running command first. The session can be opened again afterwards. */
    fun close() = life.withLock {
        stopLocked()
        closing = true
        try {
            cmdExecutor.submit {}.get(5, TimeUnit.SECONDS) // lets an in-flight command finish before the handle goes
        } catch (_: Exception) {
        }
        native.close()
        closing = false
        _probeOk.value = null
    }

    /** Final shutdown: close and stop the command thread. The session cannot be used afterwards. */
    fun release() {
        close()
        cmdExecutor.shutdown()
        cmdExecutor.awaitTermination(3, TimeUnit.SECONDS)
    }

    /** The camera is gone (stream said so, a command saw no device, or Android reported the detach). Lock-free. */
    fun markDisconnected(reason: String) {
        running = false
        val previous = _state.value
        _state.value = StreamState.Disconnected
        _probeOk.value = null
        _ffcActive.value = false
        if (previous != StreamState.Disconnected) {
            log.event("device_gone", stats.snapshot().toFields() + mapOf("reason" to reason))
        }
    }

    /** Why the state is Disconnected when it was not an unplug ([REASON_STALLED]); null otherwise. */
    @Volatile var endReason: String? = null
        private set

    /** Frame thread: the frames stopped although Android reported no unplug. The last picture must not look live. */
    private fun markStalled(quietMs: Long) {
        log.event("stream_stalled", mapOf("quietMs" to quietMs, "state" to _state.value.name))
        endReason = REASON_STALLED
        markDisconnected(REASON_STALLED)
    }

    fun descriptors(): String = native.descriptors()

    fun nativeStats(): LongArray = LongArray(NativeStats.COUNT).also { native.stats(it) }

    suspend fun run(cmd: VendorCommand): CommandOutcome = withContext(cmdDispatcher) { runNow(cmd) }

    private fun runNow(cmd: VendorCommand): CommandOutcome {
        if (closing) {
            log.event("cmd_refused", mapOf("name" to cmd.name, "reason" to "session is closing"))
            return CommandOutcome(false, null, 0, "session is closing", refused = true)
        }
        val why = refusal(cmd, _state.value, _probeOk.value)
        if (why != null) {
            log.event("cmd_refused", mapOf("name" to cmd.name, "reason" to why))
            return CommandOutcome(false, null, 0, why, refused = true)
        }
        if (!cmd.isGainWrite) return send(cmd)
        val go = gainGate.withLock { (running && !stopping).also { gainWriting = it } }
        if (!go) {
            log.event("cmd_refused", mapOf("name" to cmd.name, "reason" to "stream is stopping"))
            return CommandOutcome(false, null, 0, "stream is stopping", refused = true)
        }
        try {
            return send(cmd)
        } finally {
            gainGate.withLock { gainWriting = false; gainWriteDone.signalAll() }
        }
    }

    private fun send(cmd: VendorCommand): CommandOutcome {
        val outcome = try {
            val res = execute(transport, cmd, clock)
            CommandOutcome(true, res.data, res.busyMillis, null)
        } catch (e: CommandError) {
            CommandOutcome(false, null, 0, "device status 0x%02X".format(e.status), status = e.status)
        } catch (e: CommandTimeout) {
            CommandOutcome(false, null, 0, e.message)
        } catch (e: UsbIoException) {
            if (e.code == LIBUSB_ERROR_NO_DEVICE) markDisconnected("command saw no device")
            CommandOutcome(false, null, 0, e.message)
        }
        log.event(
            "cmd",
            mapOf("name" to cmd.name, "ok" to outcome.ok, "busyMs" to outcome.busyMs, "data" to outcome.dataHex, "error" to outcome.error),
        )
        return outcome
    }

    /**
     * The wIndex probe (command thread) for the stream whose stats are [forStream]. Only an answer decides: an echo of the
     * header blocks the commands. A try that got no answer is repeated, up to [PROBE_TRIES], each as its own command so a
     * close can come between; when none got one, the commands stay blocked as well.
     */
    private fun probeWIndex(forStream: StreamStats, attempt: Int) {
        if (stats !== forStream || !running) return // that stream ended
        val cmd = Commands.deviceInfo(0)
        val header = (cmd.steps.first { it is Step.Out } as Step.Out).data
        val outcome = runNow(cmd)
        val answered = outcome.ok && outcome.data != null
        val ok = answered && wIndexProbeOk(header, outcome.data!!)
        log.event("probe", mapOf("ok" to ok, "result" to outcome.dataHex, "error" to outcome.error, "attempt" to attempt))
        if (stats !== forStream || !running) return
        if (!answered && attempt < PROBE_TRIES) {
            try {
                Thread.sleep(PROBE_RETRY_MS)
                cmdExecutor.execute { probeWIndex(forStream, attempt + 1) }
            } catch (_: RejectedExecutionException) {
            }
            return
        }
        _probeOk.value = ok
    }

    private var onFrameNs = 0L // frame thread only: time spent in onFrame since the last "stream" line
    private var onFrameCount = 0

    private fun frameLoop() {
        var lastStatsLog = clock()
        val startNs = nanoClock()
        var lastFrameNs = startNs
        while (running) {
            val pts = native.awaitFrame(latestFrame, 500)
            if (pts >= 0) lastFrameNs = nanoClock()
            val starting = _state.value == StreamState.Starting
            val quietMs = (nanoClock() - if (starting) startNs else lastFrameNs) / 1_000_000
            when {
                running && (if (starting) quietMs >= startStallMs else pts == -1L && quietMs >= stallMs) -> {
                    markStalled(quietMs)
                    return
                }
                pts == -1L -> Unit
                pts == -2L -> {
                    markDisconnected("stream reported the device gone")
                    return
                }
                pts < 0 -> return
                else -> {
                    val t0 = System.nanoTime()
                    onFrame(pts)
                    onFrameNs += System.nanoTime() - t0
                    onFrameCount++
                }
            }
            val now = clock()
            if (now - lastStatsLog >= 1000) {
                lastStatsLog = now
                val ns = nativeStats()
                val onFrameMs = if (onFrameCount > 0) Math.round(onFrameNs / 1e4 / onFrameCount) / 100.0 else null
                onFrameNs = 0L; onFrameCount = 0
                log.event("stream", stats.snapshot().toFields() + mapOf("native" to ns.joinToString(","), "onFrameMs" to onFrameMs))
            }
        }
    }

    private fun onFrame(pts: Long) {
        val blank: Boolean
        val calibrating: Boolean
        val arrived = realtimeNanos()
        synchronized(thermalLock) {
            readThermal(thermalView, thermal)
            thermalTimeNs = arrived
            blank = isBlank(thermal)
            calibrating = !blank && ffc.update(thermal)
            thermalFfc = calibrating
        }
        _ffcActive.value = calibrating
        stats.onFrame(pts, nanoClock(), blank, calibrating)
        _frameSeq.value = _frameSeq.value + 1
        if (!blank && _state.value == StreamState.Starting) {
            _state.value = StreamState.Streaming
            log.event("streaming", stats.snapshot().toFields())
            try {
                val streamStats = stats
                cmdExecutor.execute { probeWIndex(streamStats, 1) }
            } catch (_: RejectedExecutionException) {
            }
        }
    }

    companion object {
        /** 12 x 16 packets = 192 packets (24 ms) queued. One MediaTek host tears every frame once 256 or more
         *  packets are in flight (240 works, 256 fails), so the total stays well below 256.
         *  The Android 17 phone kernel refuses 32-packet iso transfers with ENOMEM (errno 12) and accepts 16. */
        const val ISO_TRANSFERS = 12
        const val ISO_PACKETS = 16
        val FALLBACK_PACKETS = intArrayOf(8, 4, 2, 1)
        const val MAX_TRANSFERS = 128

        /** The camera sends 25 frames a second, also during a shutter or a gain switch (the same frame again). */
        const val STALL_MS = 3_000L

        /** The camera sends about 4 s of blank frames before its first picture. */
        const val START_STALL_MS = 15_000L

        /** A gain write keeps the camera busy for about 2.6 s. */
        const val GAIN_WAIT_MS = 6_000L
        private const val PROBE_TRIES = 4
        private const val PROBE_RETRY_MS = 300L
    }
}
