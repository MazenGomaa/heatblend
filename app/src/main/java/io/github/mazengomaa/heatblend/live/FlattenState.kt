package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.FlattenResult
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.flatOffsets
import io.github.mazengomaa.heatblend.core.flattenFrom
import io.github.mazengomaa.heatblend.log.AppLog
import io.github.mazengomaa.heatblend.usb.ConnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The flatten (edge-ring) correction, per gain, in memory only: it is cleared on every connect
 * ([ConnState.Connecting]) because the ring depends on the housing temperature. The offsets array is built once per
 * flatten; the render thread reads [offsets] (a reference, no allocation).
 */
class FlattenState(private val log: AppLog, connState: Flow<ConnState>, scope: CoroutineScope) {
    /** One gain's flatten: [b] (deg C at the corners) and the per-pixel raw [offsets] made from it. */
    class Entry(val b: Double, val offsets: IntArray)

    private val entries = HashMap<Gain, Entry>() // guarded by this
    private val _bByGain = MutableStateFlow<Map<Gain, Double>>(emptyMap())

    /** Flatten b (deg C at the corners) per gain; empty = no flatten. Changes re-render. */
    val bByGain: StateFlow<Map<Gain, Double>> = _bByGain

    /** How often the user cleared it: a frozen picture keeps its flatten through a reconnect, not through this. */
    @Volatile var userClears = 0
        private set

    init {
        scope.launch { connState.collect { if (it == ConnState.Connecting) clear("connect") } }
    }

    fun isFlat(g: Gain): Boolean = _bByGain.value.containsKey(g)

    fun b(g: Gain): Double? = _bByGain.value[g]

    /** The per-pixel raw offsets for [g], or null when not flattened. */
    fun offsets(g: Gain): IntArray? = synchronized(this) { entries[g]?.offsets }

    /** [g]'s flatten, b and offsets read together (they always belong to the same fit), or null when not flattened. */
    fun entry(g: Gain): Entry? = synchronized(this) { entries[g] }

    /** Fits on [raw] (an uncorrected frame) and stores the result for [g] unless the scene is not uniform. */
    fun flatten(g: Gain, raw: ShortArray): FlattenResult {
        val r = flattenFrom(raw)
        when (r) {
            is FlattenResult.Ok -> {
                val e = Entry(r.b, flatOffsets(r.b))
                synchronized(this) { entries[g] = e; _bByGain.value = entries.mapValues { it.value.b } }
                log.event("flatten", mapOf("gain" to g.name, "b" to r.b, "residualSd" to r.residualSd))
            }
            is FlattenResult.NotUniform ->
                log.event("flatten", mapOf("gain" to g.name, "refused" to "not_uniform", "residualSd" to r.residualSd))
        }
        return r
    }

    fun clear(reason: String = "user") {
        val had = synchronized(this) {
            if (reason == "user") userClears++
            val h = entries.isNotEmpty()
            entries.clear()
            _bByGain.value = emptyMap()
            h
        }
        if (had) log.event("flatten", mapOf("cleared" to reason))
    }
}
