package io.github.mazengomaa.heatblend.usb

import io.github.mazengomaa.heatblend.core.BREQ_IN
import io.github.mazengomaa.heatblend.core.BREQ_OUT
import io.github.mazengomaa.heatblend.core.ControlTransport
import io.github.mazengomaa.heatblend.core.REQ_IN
import io.github.mazengomaa.heatblend.core.REQ_OUT
import io.github.mazengomaa.heatblend.core.WVALUE

/** [code]: the libusb error, or for a short reply the number of bytes that came. */
class UsbIoException(val code: Int, what: String, why: String = "libusb error $code") : Exception("$what failed with $why")

const val LIBUSB_ERROR_NO_DEVICE = -4

/** Vendor control requests on the camera's interface, over the native session. */
class UsbTransport(private val native: NativeUsb, private val timeoutMs: Int = 1000) : ControlTransport {
    override fun controlOut(wIndex: Int, data: ByteArray) {
        val r = native.controlTransfer(REQ_OUT, BREQ_OUT, WVALUE, wIndex, data, data.size, timeoutMs)
        if (r < 0) throw UsbIoException(r, "control OUT wIndex=0x%04X".format(wIndex))
    }

    override fun controlIn(wIndex: Int, n: Int): ByteArray {
        val buf = ByteArray(n)
        val r = native.controlTransfer(REQ_IN, BREQ_IN, WVALUE, wIndex, buf, n, timeoutMs)
        if (r < 0) throw UsbIoException(r, "control IN wIndex=0x%04X".format(wIndex))
        return buf.copyOf(r)
    }
}
