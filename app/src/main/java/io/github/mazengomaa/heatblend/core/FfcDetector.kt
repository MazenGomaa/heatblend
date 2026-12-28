package io.github.mazengomaa.heatblend.core

/**
 * During an FFC the camera keeps sending frames on time but identical to the previous one
 * (thermal half only). Sensor noise makes identical frames impossible otherwise.
 */
class FfcDetector {
    private val prev = ShortArray(W * H)
    private var hasPrev = false
    private var run = 0

    var events = 0
        private set

    /** [thermal]: the frame's thermal half (W * H raw values). Returns true while calibrating. */
    fun update(thermal: ShortArray): Boolean {
        val same = hasPrev && java.util.Arrays.equals(thermal, prev)
        if (!same) System.arraycopy(thermal, 0, prev, 0, W * H)
        hasPrev = true
        if (same) {
            if (run == 0) events++
            run++
        } else {
            run = 0
        }
        return same
    }
}
