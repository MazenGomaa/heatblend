package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.FlattenResult
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.RADIUS_SQ
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.RecordingLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlattenStateTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val conn = MutableStateFlow<ConnState>(ConnState.NoCamera)
    private val log = RecordingLog()
    private val flat = FlattenState(log, conn, scope)

    @After fun tearDown() = scope.cancel()

    private fun ring(b: Double) = ShortArray(W * H) { Math.round((20.0 + b * RADIUS_SQ[it] + 273.15) * 64).toInt().toShort() }

    @Test
    fun flattenStoresPerGainAndLogs() {
        assertTrue(flat.flatten(Gain.HIGH, ring(1.0)) is FlattenResult.Ok)
        assertEquals(1.0, flat.b(Gain.HIGH)!!, 0.01)
        assertNotNull(flat.offsets(Gain.HIGH))
        assertFalse(flat.isFlat(Gain.LOW))
        assertNull(flat.offsets(Gain.LOW))
        val ev = log.events.single { it.first == "flatten" }.second
        assertEquals("HIGH", ev["gain"]); assertTrue(ev.containsKey("b")); assertTrue(ev.containsKey("residualSd"))
    }

    @Test
    fun refusalKeepsPreviousAndLogs() {
        flat.flatten(Gain.HIGH, ring(1.0))
        val bad = ring(1.0).also { for (i in 0 until W * H / 2) it[i] = (it[i] + 2000).toShort() } // half the frame much hotter
        assertTrue(flat.flatten(Gain.HIGH, bad) is FlattenResult.NotUniform)
        assertEquals(1.0, flat.b(Gain.HIGH)!!, 0.01)
        assertEquals("not_uniform", log.events.last { it.first == "flatten" }.second["refused"])
    }

    @Test
    fun flattenClearedOnConnect() {
        conn.value = ConnState.Streaming
        flat.flatten(Gain.HIGH, ring(1.0))
        assertTrue(flat.isFlat(Gain.HIGH))
        conn.value = ConnState.Disconnected("unplugged")
        assertTrue(flat.isFlat(Gain.HIGH)) // only a new connect clears it
        conn.value = ConnState.Connecting
        assertFalse(flat.isFlat(Gain.HIGH))
        assertNull(flat.offsets(Gain.HIGH))
        assertTrue(flat.bByGain.value.isEmpty())
    }

    @Test
    fun clearRemovesIt() {
        flat.flatten(Gain.HIGH, ring(1.0))
        flat.clear()
        assertFalse(flat.isFlat(Gain.HIGH))
    }
}
