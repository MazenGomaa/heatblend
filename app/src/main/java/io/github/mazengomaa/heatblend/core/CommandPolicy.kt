package io.github.mazengomaa.heatblend.core

enum class StreamState { Stopped, Starting, Streaming, Disconnected }

/** Returns null when [cmd] may be sent now, otherwise the reason it must not be. */
fun refusal(cmd: VendorCommand, state: StreamState, probeOk: Boolean?): String? {
    if (state == StreamState.Starting) return "stream is starting (blank phase): wait for the first picture"
    if (state == StreamState.Disconnected) return "camera is disconnected"
    if (!cmd.isProbe && probeOk != true) {
        return if (probeOk == false) "wIndex probe failed: commands are blocked" else "wIndex probe has not run yet"
    }
    if (cmd.isGainWrite && state != StreamState.Streaming) return "gain can only be switched while streaming"
    return null
}
