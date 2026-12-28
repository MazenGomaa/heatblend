package io.github.mazengomaa.heatblend.core

import io.github.mazengomaa.heatblend.usb.UsbIoException

interface ControlTransport {
    fun controlOut(wIndex: Int, data: ByteArray)
    fun controlIn(wIndex: Int, n: Int): ByteArray
}

class CommandError(val status: Int) : Exception("device status 0x%02X".format(status))

class CommandTimeout(message: String) : Exception(message)

class CommandResult(val data: ByteArray?, val busyMillis: Long)

private fun isReady(s: Int) = (s and 0x03) == 0
private fun isError(s: Int) = s > 3

/**
 * Runs one command. Pre-command: wait only for bit0 (an error latched by the previous command is cleared by
 * this one). Post-command: busy-poll to ready or error. Call from the USB command thread only.
 */
fun execute(t: ControlTransport, cmd: VendorCommand, nowMillis: () -> Long, busyTimeoutMs: Long = 5_000): CommandResult {
    /** A control reply may be shorter than asked, even empty: that is a failed transfer, not data. */
    fun read(wIndex: Int, n: Int): ByteArray = t.controlIn(wIndex, n).also {
        if (it.size < n) throw UsbIoException(it.size, "control IN wIndex=0x%04X".format(wIndex), "short reply, ${it.size} of $n bytes")
    }

    fun poll(beforeCmd: Boolean) {
        val end = nowMillis() + busyTimeoutMs
        while (true) {
            val s = read(WIN_STATUS, 1)[0].toInt() and 0xFF
            if (beforeCmd && (s and 0x01) == 0) return
            if (isReady(s)) return
            if (isError(s)) throw CommandError(s)
            if (nowMillis() > end) throw CommandTimeout("busy 0x%02X for %d ms".format(s, busyTimeoutMs))
        }
    }

    poll(beforeCmd = true)
    var data: ByteArray? = null
    var busy = 0L
    for (step in cmd.steps) {
        when (step) {
            is Step.Out -> t.controlOut(step.wIndex, step.data)
            is Step.Poll -> {
                val start = nowMillis()
                poll(beforeCmd = false)
                busy += nowMillis() - start
            }
            is Step.In -> data = read(step.wIndex, step.n)
        }
    }
    return CommandResult(data, busy)
}
