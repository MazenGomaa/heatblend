package io.github.mazengomaa.heatblend.usb

import java.nio.ByteBuffer

/** JNI surface of the native libusb session. One device at a time; calls are serialised by the caller. */
object NativeUsbJni {
    init {
        System.loadLibrary("heatblend")
    }

    /** JSON: {"ok","error"?,"kernelDriverWasActive":[a,b],"claimed":[bool,bool]}. */
    external fun open(fd: Int): String

    /** JSON: {"ok","error"?,"device":hex,"config":hex}. */
    external fun descriptors(): String

    /** Blocking. Returns the byte count or a negative libusb error. IN data is copied back into [data]. */
    external fun controlTransfer(
        requestType: Int, request: Int, value: Int, index: Int, data: ByteArray, length: Int, timeoutMs: Int,
    ): Int

    /** JSON: {"ok","error"?,"alt","packetBytes","maxFrame","maxPayload","transfers","packets",...}. */
    external fun startStream(transfers: Int, packetsPerTransfer: Int): String

    /** >= 0 PTS of the frame copied into [dst] (direct, 196,608 B); -1 timeout; -2 device gone; -3 stopped. */
    external fun awaitFrame(dst: ByteBuffer, timeoutMs: Int): Long

    external fun stats(out: LongArray)
    external fun stopStream()
    external fun close()
}

/** Indices of the array filled by [NativeUsbJni.stats]; keep in step with usb_session.h. */
object NativeStats {
    const val PACKETS = 0
    const val BYTES = 1
    const val GOOD = 2
    const val BAD = 3
    const val ISO_COMPLETED = 4
    const val ISO_ERROR = 5
    const val ISO_STALL = 6
    const val ISO_OVERFLOW = 7
    const val ISO_NO_DEVICE = 8
    const val RESUBMIT_FAILED = 9
    const val FRAMES_DROPPED_RING = 10
    const val COUNT = 11
}
