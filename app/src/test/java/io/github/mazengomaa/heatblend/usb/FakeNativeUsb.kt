package io.github.mazengomaa.heatblend.usb

import io.github.mazengomaa.heatblend.core.BREQ_IN
import io.github.mazengomaa.heatblend.core.BREQ_OUT
import io.github.mazengomaa.heatblend.core.REQ_IN
import io.github.mazengomaa.heatblend.core.REQ_OUT
import io.github.mazengomaa.heatblend.core.THERMAL_OFFSET
import io.github.mazengomaa.heatblend.core.TPD_GAIN
import io.github.mazengomaa.heatblend.core.WIN_HDR
import io.github.mazengomaa.heatblend.core.WIN_STATUS
import io.github.mazengomaa.heatblend.log.AppLog
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** Scripted stand-in for the native layer. Also records re-entrancy so tests can prove calls are serialised. */
class FakeNativeUsb : NativeUsb {
    sealed interface Item {
        data class Frame(val blank: Boolean, val pts: Long) : Item
        data class Code(val code: Long) : Item
    }

    val script = ConcurrentLinkedQueue<Item>()
    @Volatile var openResult = OpenResult(true, null, listOf(0, 0), listOf(true, true))
    @Volatile var startResult = StartResult(true, null, 4, 1536)
    /** Results handed out first, one per start call, before falling back to [startResult]. */
    val startResults = ConcurrentLinkedQueue<StartResult>()
    @Volatile var echoHeader = false
    @Volatile var status = 0
    @Volatile var failControlWith: Int? = null
    @Volatile var shortInReads = false
    @Volatile var stopDelayMs = 0L
    /** Runs at the start of every native stop. */
    @Volatile var onStop: () -> Unit = {}
    /** This many auto-shutter writes (set SHUTTER id0) fail. */
    val failShutterWrites = AtomicInteger()
    @Volatile var controlDelayMs = 0L
    /** Gain writes that came while no stream ran: refused, as they wedge the real camera. */
    val gainWritesWithoutStream = AtomicInteger()
    @Volatile private var streaming = false
    val controlOuts = ConcurrentLinkedQueue<Pair<Int, ByteArray>>()
    val stopCalls = AtomicInteger()
    val closeCalls = AtomicInteger()
    val startCalls = AtomicInteger()
    val openCalls = AtomicInteger()
    val overlapViolations = AtomicInteger()
    val closedDuringControl = AtomicInteger()
    val inControl = AtomicInteger()
    @Volatile var lastTransfers = 0
    @Volatile var lastPackets = 0
    private val inLifecycle = AtomicInteger()
    private var lastHeader = ByteArray(8)
    private var frameNo = 0

    private inline fun <T> lifecycle(body: () -> T): T {
        if (inLifecycle.incrementAndGet() > 1) overlapViolations.incrementAndGet()
        try {
            return body()
        } finally {
            inLifecycle.decrementAndGet()
        }
    }

    override fun open(fd: Int): OpenResult = lifecycle {
        openCalls.incrementAndGet()
        openResult
    }

    override fun descriptors() = "{}"

    override fun startStream(transfers: Int, packetsPerTransfer: Int): StartResult = lifecycle {
        startCalls.incrementAndGet()
        lastTransfers = transfers
        lastPackets = packetsPerTransfer
        Thread.sleep(20) // a real start takes a while; makes double-start races visible
        (startResults.poll() ?: startResult).also { streaming = it.ok }
    }

    override fun stats(out: LongArray) = Unit

    override fun stopStream() = lifecycle {
        onStop()
        if (stopDelayMs > 0) Thread.sleep(stopDelayMs)
        streaming = false
        stopCalls.incrementAndGet()
        Unit
    }

    override fun close() = lifecycle {
        if (inControl.get() > 0) closedDuringControl.incrementAndGet()
        closeCalls.incrementAndGet()
        Unit
    }

    override fun controlTransfer(
        requestType: Int, request: Int, value: Int, index: Int, data: ByteArray, length: Int, timeoutMs: Int,
    ): Int {
        inControl.incrementAndGet()
        try {
            if (controlDelayMs > 0) Thread.sleep(controlDelayMs)
            failControlWith?.let { return it }
            if (requestType == REQ_OUT && request == BREQ_OUT) {
                val d = data.copyOf(length)
                val shutterWrite = length == 8 && d[0].toInt() == 0x14 && (d[1].toInt() and 0xFF) == 0xC2 && d[3].toInt() == 0
                if (shutterWrite && failShutterWrites.getAndUpdate { maxOf(0, it - 1) } > 0) return -7
                val gainWrite = length == 8 && d[0].toInt() == 0x14 && (d[1].toInt() and 0xFF) == 0xC5 && d[3].toInt() == TPD_GAIN
                if (gainWrite && !streaming) {
                    gainWritesWithoutStream.incrementAndGet()
                    return -7
                }
                controlOuts += index to d
                if (index == WIN_HDR) lastHeader = d
                return length
            }
            if (requestType == REQ_IN && request == BREQ_IN) {
                if (index == WIN_STATUS) {
                    data[0] = status.toByte()
                    return 1
                }
                val n = if (shortInReads) minOf(length, 4) else length
                for (i in 0 until n) data[i] = if (echoHeader) lastHeader.getOrElse(i) { 0 } else (0x40 + i).toByte()
                return n
            }
            return length
        } finally {
            inControl.decrementAndGet()
        }
    }

    override fun awaitFrame(dst: ByteBuffer, timeoutMs: Int): Long {
        val item = script.poll()
        if (item == null) {
            Thread.sleep(2)
            return -1
        }
        return when (item) {
            is Item.Code -> item.code
            is Item.Frame -> {
                frameNo++
                for (i in 0 until 98_304 / 2) {
                    val v = if (item.blank) 0x8000 else 0x4000 + (i + frameNo) % 200
                    dst.put(THERMAL_OFFSET + 2 * i, (v and 0xFF).toByte())
                    dst.put(THERMAL_OFFSET + 2 * i + 1, (v shr 8).toByte())
                }
                item.pts
            }
        }
    }
}

class RecordingLog : AppLog {
    val events = ConcurrentLinkedQueue<Pair<String, Map<String, Any?>>>()
    override fun event(name: String, fields: Map<String, Any?>) {
        events += name to fields
    }
    fun names() = events.map { it.first }
}

fun waitFor(timeoutMs: Long = 3_000, cond: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (!cond()) {
        if (System.currentTimeMillis() > end) throw AssertionError("condition not met within $timeoutMs ms")
        Thread.sleep(5)
    }
}
