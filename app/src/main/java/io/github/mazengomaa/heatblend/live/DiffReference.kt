package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Gain

/**
 * Difference mode's input to a render: the reference frame [ref] (raw, as the camera gave it, before flatten) and the
 * colour range locked at ±[lockC] shown C (null: auto, the 99th percentile of |Δ|, at least 0.5 C).
 */
class DiffConfig(val ref: ShortArray, val lockC: Double? = null)

/** A reference frame: raw (before flatten), the gain it was taken in, when (wall clock ms). */
class DiffRef(val raw: ShortArray, val gain: Gain, val timeMs: Long)

const val DIFF_CLEARED_GAIN = "Difference reference cleared: the camera range changed"
const val DIFF_CLEARED_CONNECT = "Difference reference cleared: the camera reconnected"

/**
 * The difference reference and when it goes: a reference of one gain means nothing in the other, and after a reconnect
 * the camera has re-calibrated. While the picture is frozen the caller waits with both until it is unfrozen. Each clearing returns the message to show; null when nothing was cleared.
 * Main thread.
 */
class DiffReference {
    var current: DiffRef? = null
        private set

    fun set(raw: ShortArray, gain: Gain, timeMs: Long) { current = DiffRef(raw, gain, timeMs) }

    fun clear() { current = null }

    fun onGain(g: Gain): String? {
        val c = current ?: return null
        if (c.gain == g) return null
        current = null
        return DIFF_CLEARED_GAIN
    }

    fun onConnect(): String? {
        if (current == null) return null
        current = null
        return DIFF_CLEARED_CONNECT
    }
}
