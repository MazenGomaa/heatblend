package io.github.mazengomaa.heatblend.sim

import io.github.mazengomaa.heatblend.core.BREQ_IN
import io.github.mazengomaa.heatblend.core.BREQ_OUT
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.HIGH_GAIN_RAW_MAX
import io.github.mazengomaa.heatblend.core.PropKind
import io.github.mazengomaa.heatblend.core.RADIUS_SQ
import io.github.mazengomaa.heatblend.core.REQ_IN
import io.github.mazengomaa.heatblend.core.REQ_OUT
import io.github.mazengomaa.heatblend.core.TPD_DISTANCE
import io.github.mazengomaa.heatblend.core.TPD_GAIN
import io.github.mazengomaa.heatblend.core.TPD_EMS
import io.github.mazengomaa.heatblend.core.TPD_TU
import io.github.mazengomaa.heatblend.core.THERMAL_OFFSET
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.WIN_DATA
import io.github.mazengomaa.heatblend.core.WIN_HDR
import io.github.mazengomaa.heatblend.core.WIN_HDR_PAYLOAD
import io.github.mazengomaa.heatblend.core.WIN_LONG
import io.github.mazengomaa.heatblend.core.WIN_STATUS
import io.github.mazengomaa.heatblend.usb.NativeUsb
import io.github.mazengomaa.heatblend.usb.OpenResult
import io.github.mazengomaa.heatblend.usb.StartResult
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.random.Random

/**
 * A simulated thermal camera for whole-app tests on the JVM: frames come from a [Scene] of true temperatures and object
 * emissivities, seen the way the app assumes the camera works (docs: the radiometric model in core/Emissivity.kt):
 *
 *   measured T_m^4 = e_obj * T^4 + (1 - e_obj) * T_room^4
 *   shown S^4      = (T_m^4 - (1 - ems/128) * TU^4) / (ems/128)
 *
 * then a built-in camera error (`shown = slope * S + offset`), an edge ring (`vignetteC * r^2`, brighter corners) and
 * a little noise, clipped at the HIGH-gain ceiling. ε (ems), ambient (TU) and distance follow the app's set_tpd writes,
 * starting at the power-on values. Frames are sent only when the test calls [emit] (so the test sets the pace and the
 * clock); [unplug] makes the stream report the device gone.
 *
 * It also behaves like the camera for the vendor commands: gain (TPD id5, power-on HIGH; a
 * switch while streaming repeats the last frame [GAIN_FREEZE_FRAMES] times, then gives LOW-gain frames without the
 * 29,328 ceiling, quantised to [LOW_STEP_RAW]), the shutter register (SHUTTER id0) with an optional auto FFC every
 * [autoFfcFrames] frames, a manual shutter refused with status 0x0E for the first [shutterRefusedFrames] frames of a
 * stream, device info 0..7, property reads (status 0x0A for unsupported ids) and `cur_vtemp`.
 *
 * What this cannot tell: how the real camera applies ε, TU and distance (the model above is the app's assumption), its
 * real error, vignette and noise, its FFC timing, the LOW-gain accuracy at high temperatures and the real wedge when a
 * gain switch is sent without a stream (here such a write is only refused). Only a real camera shows those.
 */
class SimCamera(
    /** Frames of a stream during which manual_shutter answers 0x0E (750 = 30 s at 25 fps). */
    val shutterRefusedFrames: Int = 750,
    /** With auto shutter on, an FFC every this many frames; 0 = never (tests that do not look at FFCs). */
    val autoFfcFrames: Int = 0,
) : NativeUsb {
    /** True C and object emissivity of each pixel (x 0..255, y 0..191, sensor order). */
    fun interface Scene { fun at(x: Int, y: Int): Pair<Double, Double> }

    @Volatile var scene: Scene = Scene { _, _ -> 22.0 to 0.95 }
    @Volatile var roomC = 22.0
    @Volatile var errorSlope = 1.0
    @Volatile var errorOffsetC = 0.0
    @Volatile var vignetteC = 0.0
    @Volatile var noiseC = 0.05

    // Camera registers, written by set_tpd (power-on values).
    @Volatile var ems = 128
        private set
    @Volatile var tu = 298
        private set
    @Volatile var distanceRaw = 32
        private set

    /** Gain register (TPD id5): 1 = HIGH (power-on), 0 = LOW. */
    @Volatile var gain = 1
        private set

    /** Shutter registers (SHUTTER ids 0..12) and image registers (IMAGE ids 0..9), at the power-on values. */
    private val shutterRegs = IntArray(13)
    private val imageRegs = IntArray(10)

    /** SHUTTER id0: 1 = the camera's auto shutter is on, 0 = held off. */
    val autoShutter: Int get() = shutterRegs[0]

    /** Every set_tpd the camera received, as "id=value". */
    val tpdWrites = ConcurrentLinkedQueue<String>()

    private val queue = LinkedBlockingQueue<Long>()
    @Volatile private var gone = false
    private var pts = 0L
    private val last = ShortArray(W * H)
    private var repeatNext = 0
    @Volatile private var streaming = false
    private var framesServed = 0L
    @Volatile private var status = 0
    private var readResult = ByteArray(0)
    private val rnd = Random(7)

    init { powerOnRegisters() }

    private fun powerOnRegisters() {
        ems = 128; tu = 298; distanceRaw = 32; gain = 1
        intArrayOf(1, 5, 90, 360, 5, 0, 4, 100, 50, 4, 4, 3, 4).copyInto(shutterRegs)
        intArrayOf(2, 2, 2, 128, 128, 2, 12, 96, 1, 0).copyInto(imageRegs)
        status = 0
    }

    /** Queues [n] frames (computed when the app reads them, from the scene and registers at that moment). */
    fun emit(n: Int = 1) = repeat(n) { queue.put(0L) }

    /** The shutter: the next [n] frames repeat the previous one byte for byte (the app's FFC detector sees an FFC). */
    fun shutter(n: Int = 3) {
        repeatNext += n
        emit(n)
    }

    fun pending() = queue.size

    fun unplug() {
        gone = true
        queue.put(0L)
    }

    /** Test setup: the camera kept LOW gain from an earlier stream (no replug since). */
    fun keptLowGain() { gain = 0 }

    /** Plugged back in: a new session starts from the power-on registers (nothing persists in the camera). */
    fun replug() {
        gone = false
        queue.clear()
        powerOnRegisters()
        repeatNext = 0
        framesServed = 0
        streaming = false
    }

    /** The C value the camera would report for a pixel (no noise), for checks. */
    fun shownC(x: Int, y: Int): Double {
        val (t, e) = scene.at(x, y)
        val tm4 = e * k4(t) + (1 - e) * k4(roomC)
        val ec = ems / 128.0
        val s4 = (tm4 - (1 - ec) * (tu.toDouble()).pow(4)) / ec
        val s = if (s4 > 0) s4.pow(0.25) - 273.15 else -273.15
        return errorSlope * s + errorOffsetC + vignetteC * RADIUS_SQ[y * W + x]
    }

    private fun k4(c: Double) = (c + 273.15).pow(4)

    override fun open(fd: Int) = OpenResult(true, null, listOf(0, 0), listOf(true, true))
    override fun descriptors() = "{}"
    override fun startStream(transfers: Int, packetsPerTransfer: Int): StartResult {
        streaming = true
        framesServed = 0
        return StartResult(true, null, 4, 1536)
    }
    override fun stats(out: LongArray) = Unit
    override fun stopStream() { streaming = false }
    override fun close() = Unit

    override fun controlTransfer(
        requestType: Int, request: Int, value: Int, index: Int, data: ByteArray, length: Int, timeoutMs: Int,
    ): Int {
        if (gone) return -4 // LIBUSB_ERROR_NO_DEVICE
        if (requestType == REQ_OUT && request == BREQ_OUT) {
            val d = data.copyOf(length)
            if (index == WIN_HDR_PAYLOAD && !streaming && d.size == 8 && d[0].toInt() == 0x14 &&
                (d[1].toInt() and 0xFF) == 0xC5 && d[3].toInt() == TPD_GAIN
            ) return -7 // LIBUSB_ERROR_TIMEOUT; the real camera wedges until a replug
            if (d.size == 8 && (index == WIN_HDR || index == WIN_HDR_PAYLOAD)) onHeader(index, d)
            return length
        }
        if (requestType == REQ_IN && request == BREQ_IN) {
            if (index == WIN_STATUS) { data[0] = status.toByte(); return 1 }
            if ((index == WIN_DATA || index == WIN_LONG) && readResult.isNotEmpty()) {
                for (i in 0 until length) data[i] = readResult.getOrElse(i) { 0 }
                return length
            }
            for (i in 0 until length) data[i] = (0x40 + i).toByte() // never an echo of the header: the wIndex probe passes
            return length
        }
        return length
    }

    /** One command header: [cmd LE16][arg][id][0][0][valH][valL]; SET = cmd | 0x4000. Each command clears the last status. */
    private fun onHeader(index: Int, d: ByteArray) {
        status = 0
        readResult = ByteArray(0)
        val cmd = (d[0].toInt() and 0xFF) or ((d[1].toInt() and 0xFF) shl 8)
        val arg = d[2].toInt() and 0xFF
        val id = d[3].toInt() and 0xFF
        val v = ((d[6].toInt() and 0xFF) shl 8) or (d[7].toInt() and 0xFF)
        when {
            index == WIN_HDR && cmd == CMD_DEVICE_INFO -> readResult = deviceInfo(arg)
            index == WIN_HDR && cmd == CMD_CUR_VTEMP ->
                readResult = be16(if (streaming) VTEMP_STREAMING - (framesServed / 100).toInt() else VTEMP_IDLE)
            index == WIN_HDR && cmd == CMD_MANUAL_SHUTTER ->
                if (!streaming || framesServed < shutterRefusedFrames) status = STATUS_NOT_NOW else shutter()
            index == WIN_HDR_PAYLOAD -> {
                val kind = PropKind.values().first { it.get == (cmd and 0xBFFF) }
                if ((cmd and 0x4000) != 0) {
                    writeProp(kind, id, v)
                } else {
                    val value = readProp(kind, id)
                    if (value == null) status = STATUS_BAD_ID else readResult = be16(value)
                }
            }
        }
    }

    private fun writeProp(kind: PropKind, id: Int, v: Int) {
        when (kind) {
            PropKind.TPD -> {
                when (id) {
                    TPD_EMS -> ems = v
                    TPD_TU -> tu = v
                    TPD_DISTANCE -> distanceRaw = v
                    TPD_GAIN -> setGain(v)
                }
                tpdWrites += "$id=$v"
            }
            PropKind.SHUTTER -> if (id in shutterRegs.indices) shutterRegs[id] = v else status = STATUS_BAD_ID
            PropKind.IMAGE -> if (id in imageRegs.indices) imageRegs[id] = v else status = STATUS_BAD_ID
        }
    }

    /** A gain switch while streaming: the picture freezes (the gain-change FFC), then the new gain's frames come. */
    private fun setGain(v: Int) {
        if (v == gain) return
        gain = v
        repeatNext += GAIN_FREEZE_FRAMES
    }

    private fun readProp(kind: PropKind, id: Int): Int? = when (kind) {
        PropKind.TPD -> when (id) {
            TPD_DISTANCE -> distanceRaw
            TPD_TU -> tu
            2 -> 300 // TA, never written by the app
            TPD_EMS -> ems
            4 -> 128 // TAU
            TPD_GAIN -> gain
            else -> null
        }
        PropKind.SHUTTER -> shutterRegs.getOrNull(id)
        PropKind.IMAGE -> imageRegs.getOrNull(id) // ids 10 (FLYER) and 11 (ROI) are errors on this firmware
    }

    private fun be16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    private fun deviceInfo(t: Int): ByteArray {
        fun text(s: String, n: Int) = ByteArray(n).also { s.toByteArray().copyInto(it) }
        return when (t) {
            0 -> byteArrayOf(0x01, 0x00, 0x21, 0x00, 0x03, 0x02, 0x02, 0x00)
            1 -> text("01/02/23", 8)
            2 -> text("EXAMPLE", 8)
            // Sim assumption: "SENSOR1" and the tail bytes are known, the gap is not; the gap is zeros.
            3 -> text("SENSOR1", 26).also {
                byteArrayOf(0xCB.toByte(), 0x00, 0x04, 0x01, 0xC0.toByte(), 0x00, 0x00, 0x01).copyInto(it, 18)
            }
            4 -> byteArrayOf(0x03, 0x02, 0x00, 0x00)
            5 -> text("Example_V1.00", 50)
            6 -> text("ExampleProject_000000001", 48)
            else -> text("123456789012", 16)
        }
    }

    override fun awaitFrame(dst: ByteBuffer, timeoutMs: Int): Long {
        queue.poll(20, TimeUnit.MILLISECONDS) ?: return -1
        if (gone) return -2
        framesServed++
        if (autoFfcFrames > 0 && shutterRegs[0] == 1 && framesServed % autoFfcFrames == 0L) repeatNext += 3
        if (repeatNext > 0) {
            repeatNext--
        } else {
            for (y in 0 until H) for (x in 0 until W) {
                val c = shownC(x, y) + noiseC * (rnd.nextDouble() * 2 - 1)
                val raw = (c + 273.15) * 64
                last[y * W + x] = if (gain == 1) {
                    Math.round(raw).coerceIn(0, HIGH_GAIN_RAW_MAX.toLong()).toInt().toShort()
                } else {
                    // LOW gain: no ceiling, coarse levels (~32 raw).
                    (Math.round(raw / LOW_STEP_RAW) * LOW_STEP_RAW).coerceIn(0, 65_535).toInt().toShort()
                }
            }
        }
        for (i in 0 until W * H) {
            val v = last[i].toInt()
            dst.put(THERMAL_OFFSET + 2 * i, (v and 0xFF).toByte())
            dst.put(THERMAL_OFFSET + 2 * i + 1, (v shr 8).toByte())
        }
        pts += 600_000
        return pts
    }

    private companion object {
        const val CMD_DEVICE_INFO = 0x8405
        const val CMD_CUR_VTEMP = 0x8B0D
        const val CMD_MANUAL_SHUTTER = 0xC10D
        const val STATUS_BAD_ID = 0x0A
        const val STATUS_NOT_NOW = 0x0E
        const val GAIN_FREEZE_FRAMES = 100
        const val LOW_STEP_RAW = 32
        const val VTEMP_IDLE = 9184 // without a stream
        const val VTEMP_STREAMING = 9278 // at stream start, then falls 1 per 100 frames
    }
}
