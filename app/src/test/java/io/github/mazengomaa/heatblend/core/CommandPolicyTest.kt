package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CommandPolicyTest {
    private val gain = Commands.setProp(PropKind.TPD, 5, 0)
    private val read = Commands.getProp(PropKind.TPD, 5)
    private val probe = Commands.deviceInfo(0)

    @Test
    fun gainRefusedUnlessStreaming() {
        for (s in listOf(StreamState.Stopped, StreamState.Starting, StreamState.Disconnected)) {
            assertNotNull("gain in $s", refusal(gain, s, probeOk = true))
        }
        assertNull(refusal(gain, StreamState.Streaming, probeOk = true))
    }

    @Test
    fun nothingBeforeProbe() {
        assertNotNull(refusal(read, StreamState.Streaming, probeOk = null))
        assertNotNull(refusal(read, StreamState.Streaming, probeOk = false))
        assertNull(refusal(read, StreamState.Streaming, probeOk = true))
        assertNull(refusal(probe, StreamState.Streaming, probeOk = null))
        assertNull(refusal(probe, StreamState.Stopped, probeOk = null))
    }

    @Test
    fun nothingDuringBlankPhase() {
        for (c in listOf(gain, read, probe)) assertNotNull(refusal(c, StreamState.Starting, probeOk = true))
    }

    @Test
    fun nothingWhileDisconnected() {
        for (c in listOf(gain, read, probe)) assertNotNull(refusal(c, StreamState.Disconnected, probeOk = true))
    }
}
