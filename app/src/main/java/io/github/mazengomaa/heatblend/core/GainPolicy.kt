package io.github.mazengomaa.heatblend.core

/** Raw value of 135.0 C, the HIGH -> LOW threshold (pixels >= 26121). */
const val GAIN_HOT_RAW = 26_121

/** Raw value of 125.0 C, the LOW -> HIGH threshold (pixels <= 25481 count as cool). */
const val GAIN_COOL_RAW = 25_481

/** Raw value of 175.0 C: with a pixel this hot the camera stays in LOW, 10 C clear of where HIGH saturates. */
const val GAIN_RETURN_MAX_RAW = 28_682

/** A longer pause between two frames (Freeze, a covered picture, the shutter) restarts the hold times. */
private const val MAX_FRAME_GAP_MS = 200L

/**
 * The Auto camera range: which gain the camera should run in, decided from the raw frames (camera C, before any user
 * calibration or flatten). Two thresholds, plus hysteresis in time:
 *
 * - HIGH -> LOW when more than 0.07 % of the pixels (35 or more) read >= 135 C, or any pixel is saturated (raw >=
 *   [HIGH_GAIN_RAW_MAX]), on every frame for [HOT_HOLD_MS];
 * - LOW -> HIGH when at least 99.93 % of the pixels read <= 125 C on every frame for [COOL_HOLD_MS], and none reads
 *   175 C or more (raw >= [GAIN_RETURN_MAX_RAW]): a small target near or above 185 C (a soldering tip, 1-3 px) would
 *   otherwise send the camera back to HIGH, saturate and switch down again, freezing the picture every 10-15 s;
 * - "on every frame" means frames in a row: a pause of over 200 ms starts the hold time again;
 * - never two switches less than [MIN_SPACING_MS] apart. A gain change the policy did not ask for (the user's lock)
 *   counts as a switch too, seen through the `gain` of the next frame.
 *
 * Feed it only frames that show the scene (not blank, not the shutter's or the gain switch's frozen frames). Not
 * thread-safe and allocation-free: one render thread calls [onFrame] for every frame.
 */
class GainPolicy(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var hotSinceMs = NONE
    private var coolSinceMs = NONE
    private var lastSwitchMs = NONE
    private var lastFrameMs = NONE
    private var lastGain: Gain? = null
    private var asked: Gain? = null // the gain this policy last asked for, until a frame of it arrives

    /** Returns the gain to switch to now, or null to stay. [gain] is the gain [raw] was taken in. */
    fun onFrame(raw: ShortArray, gain: Gain, nowMs: Long = clock()): Gain? {
        if (lastFrameMs != NONE && nowMs - lastFrameMs > MAX_FRAME_GAP_MS) {
            hotSinceMs = NONE
            coolSinceMs = NONE
        }
        lastFrameMs = nowMs
        val prev = lastGain
        if (prev != null && gain != prev) { // the camera's gain changed
            if (gain != asked) lastSwitchMs = nowMs // someone else switched: the spacing starts now
            hotSinceMs = NONE
            coolSinceMs = NONE
        }
        if (gain == asked) asked = null
        lastGain = gain
        var hot = 0
        var cool = 0
        var saturated = false
        var tooHotForHigh = false
        for (v in raw) {
            val r = v.toInt() and 0xFFFF
            if (r >= GAIN_HOT_RAW) {
                hot++
                if (r >= GAIN_RETURN_MAX_RAW) tooHotForHigh = true
                if (r >= HIGH_GAIN_RAW_MAX) saturated = true
            }
            if (r <= GAIN_COOL_RAW) cool++
        }
        val target: Gain
        val since: Long
        if (gain == Gain.HIGH) {
            coolSinceMs = NONE
            if (hot < HOT_PIXELS && !saturated) { hotSinceMs = NONE; return null }
            if (hotSinceMs == NONE) hotSinceMs = nowMs
            if (nowMs - hotSinceMs < HOT_HOLD_MS) return null
            target = Gain.LOW
            since = hotSinceMs
        } else {
            hotSinceMs = NONE
            if (cool < COOL_PIXELS || tooHotForHigh) { coolSinceMs = NONE; return null }
            if (coolSinceMs == NONE) coolSinceMs = nowMs
            if (nowMs - coolSinceMs < COOL_HOLD_MS) return null
            target = Gain.HIGH
            since = coolSinceMs
        }
        if (lastSwitchMs != NONE && nowMs - lastSwitchMs < MIN_SPACING_MS) return null // held; asks once allowed
        check(since != NONE)
        lastSwitchMs = nowMs
        asked = target
        hotSinceMs = NONE
        coolSinceMs = NONE
        return target
    }

    /** A new stream: forget the timers and the last switch. */
    fun reset() {
        hotSinceMs = NONE
        coolSinceMs = NONE
        lastSwitchMs = NONE
        lastFrameMs = NONE
        lastGain = null
        asked = null
    }

    companion object {
        /** More than 0.07 % of 256 x 192 pixels. */
        const val HOT_PIXELS = 35

        /** At least 99.93 % of 256 x 192 pixels (49,117.6 rounded up). */
        const val COOL_PIXELS = 49_118
        const val HOT_HOLD_MS = 500L
        const val COOL_HOLD_MS = 5_000L
        const val MIN_SPACING_MS = 10_000L
        private const val NONE = Long.MIN_VALUE
    }
}
