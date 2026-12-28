package io.github.mazengomaa.heatblend.usb

import java.nio.ByteBuffer
import org.json.JSONObject

data class OpenResult(
    val ok: Boolean,
    val error: String?,
    val kernelDriverWasActive: List<Int>,
    val claimed: List<Boolean>,
)

data class StartResult(val ok: Boolean, val error: String?, val alt: Int, val packetBytes: Int, val raw: String = "")

/** Typed view of [NativeUsbJni]; the seam that lets everything above it run against a fake. */
interface NativeUsb {
    fun open(fd: Int): OpenResult
    fun descriptors(): String
    fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray, length: Int, timeoutMs: Int): Int
    fun startStream(transfers: Int, packetsPerTransfer: Int): StartResult
    fun awaitFrame(dst: ByteBuffer, timeoutMs: Int): Long
    fun stats(out: LongArray)
    fun stopStream()
    fun close()
}

class JniNativeUsb : NativeUsb {
    override fun open(fd: Int) = parseOpenResult(NativeUsbJni.open(fd))
    override fun descriptors() = NativeUsbJni.descriptors()
    override fun controlTransfer(
        requestType: Int, request: Int, value: Int, index: Int, data: ByteArray, length: Int, timeoutMs: Int,
    ) = NativeUsbJni.controlTransfer(requestType, request, value, index, data, length, timeoutMs)

    override fun startStream(transfers: Int, packetsPerTransfer: Int) =
        parseStartResult(NativeUsbJni.startStream(transfers, packetsPerTransfer))

    override fun awaitFrame(dst: ByteBuffer, timeoutMs: Int) = NativeUsbJni.awaitFrame(dst, timeoutMs)
    override fun stats(out: LongArray) = NativeUsbJni.stats(out)
    override fun stopStream() = NativeUsbJni.stopStream()
    override fun close() = NativeUsbJni.close()
}

fun parseOpenResult(json: String): OpenResult = try {
    val o = JSONObject(json)
    val kd = o.optJSONArray("kernelDriverWasActive")
    val cl = o.optJSONArray("claimed")
    OpenResult(
        ok = o.getBoolean("ok"),
        error = if (o.has("error")) o.getString("error") else null,
        kernelDriverWasActive = List(kd?.length() ?: 0) { kd!!.getInt(it) },
        claimed = List(cl?.length() ?: 0) { cl!!.getBoolean(it) },
    )
} catch (e: Exception) {
    OpenResult(false, "unreadable native reply: $json", emptyList(), emptyList())
}

fun parseStartResult(json: String): StartResult = try {
    val o = JSONObject(json)
    StartResult(
        ok = o.getBoolean("ok"),
        error = if (o.has("error")) o.getString("error") else null,
        alt = o.optInt("alt", 0),
        packetBytes = o.optInt("packetBytes", 0),
        raw = json,
    )
} catch (e: Exception) {
    StartResult(false, "unreadable native reply: $json", 0, 0, json)
}
