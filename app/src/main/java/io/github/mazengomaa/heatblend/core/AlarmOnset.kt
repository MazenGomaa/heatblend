package io.github.mazengomaa.heatblend.core

/**
 * Decides when the alarm turns on (for one haptic tick), not per frame. After an alarm it re-arms only once the scene is
 * [CLEAR_C] past the threshold, or without the alarm for [CLEAR_MS] of frames in a row: noise at the threshold is one
 * alarm, not one per frame. Held results (blank, calibrating or range-switch frames) carry no readings: they neither end
 * an alarm nor count as time without one, so an alarm that lasts across an FFC counts once.
 * Not thread-safe; use it from one thread.
 */
class AlarmOnset {
    private var active = false
    private var clearSinceMs = NONE

    /**
     * True when [alarm] is on now and the last one is over. [clearC]: without an alarm, how far (shown C) the scene is
     * from the nearest threshold.
     */
    fun update(alarm: String?, held: Boolean, nowMs: Long, clearC: Double = 0.0): Boolean {
        if (held) {
            clearSinceMs = NONE
            return false
        }
        if (alarm != null) {
            val onset = !active
            active = true
            clearSinceMs = NONE
            return onset
        }
        if (!active) return false
        if (clearSinceMs == NONE) clearSinceMs = nowMs
        if (clearC >= CLEAR_C || nowMs - clearSinceMs >= CLEAR_MS) reset()
        return false
    }

    fun reset() {
        active = false
        clearSinceMs = NONE
    }

    companion object {
        const val CLEAR_MS = 1_500L
        const val CLEAR_C = 0.5
        private const val NONE = Long.MIN_VALUE
    }
}
