package io.github.mazengomaa.heatblend.core

/**
 * Hottest, coldest and centre readings of one frame, plus the small-hot-target check. Reused across frames;
 * [compute] does not allocate.
 *
 * Readings come from `work` (the raw half after any flatten); over-range is decided on `original` (the uncorrected
 * snapshot). In HIGH gain, a saturated original pixel always carries the hot marker (its true value is unknown and
 * above every reading), choosing the saturated pixel with the highest work value.
 */
class Extremes {
    var hotX = 0; var hotY = 0; var hotRaw = 0
    var coldX = 0; var coldY = 0; var coldRaw = 0
    var centreRaw = 0.0
    var hotOverRange = false

    /** HIGH gain: the coldest pixel is itself saturated in the original. */
    var coldOverRange = false

    /** HIGH gain: an original pixel of the centre's 5x5 box is saturated (the centre mean is then a lower bound). */
    var centreOverRange = false

    /** HIGH gain: the centre's mean is at the saturation level in the original (over range, not just a lower bound). */
    var centreMeanOver = false

    /** Median work value of the frame (lower median). */
    var medianRaw = 0
        private set

    /** Pixels in the 21x21 box around the hot marker at or above hot - (hot - median) / 2. */
    var hotRegionPixels = 0
        private set

    private val hist = IntArray(65536)

    /** A hot spot too small to fill the 3x3 spot honestly: under 100 pixels and at least 5 C above the median. */
    fun smallHotTarget(): Boolean = hotRegionPixels < SMALL_PIXELS && hotRaw - medianRaw >= SMALL_DELTA_RAW

    fun compute(work: ShortArray, original: ShortArray, highGain: Boolean) {
        var hot = -1; var cold = 0x10000
        var hi = 0; var ci = 0
        var satHot = -1; var si = -1
        var mn = 65535; var mx = 0
        for (i in 0 until W * H) {
            val v = work[i].toInt() and 0xFFFF
            if (v > hot) { hot = v; hi = i }
            if (v < cold) { cold = v; ci = i }
            if (v < mn) mn = v
            if (v > mx) mx = v
            hist[v]++
            if (highGain && (original[i].toInt() and 0xFFFF) >= HIGH_GAIN_RAW_MAX && v > satHot) { satHot = v; si = i }
        }
        hotOverRange = si >= 0
        if (hotOverRange) { hot = satHot; hi = si }
        hotRaw = hot; hotX = hi % W; hotY = hi / W
        coldRaw = cold; coldX = ci % W; coldY = ci / W
        coldOverRange = highGain && (original[ci].toInt() and 0xFFFF) >= HIGH_GAIN_RAW_MAX
        centreRaw = spotMean(work, W / 2, H / 2)
        centreOverRange = highGain && boxSaturated(original, W / 2, H / 2)
        centreMeanOver = centreOverRange && Math.ceil(spotMean(original, W / 2, H / 2)) >= HIGH_GAIN_RAW_MAX

        val rank = (W * H - 1) / 2
        var cum = 0
        var v = mn
        while (v <= mx) { cum += hist[v]; if (cum > rank) break; v++ }
        medianRaw = v
        java.util.Arrays.fill(hist, mn, mx + 1, 0)

        val threshold = hot - (hot - medianRaw) / 2
        var n = 0
        for (y in maxOf(hotY - HALF_BOX, 0)..minOf(hotY + HALF_BOX, H - 1)) {
            for (x in maxOf(hotX - HALF_BOX, 0)..minOf(hotX + HALF_BOX, W - 1)) {
                if ((work[y * W + x].toInt() and 0xFFFF) >= threshold) n++
            }
        }
        hotRegionPixels = n
    }

    private fun boxSaturated(original: ShortArray, cx: Int, cy: Int): Boolean {
        for (y in maxOf(cy - CENTRE_HALF, 0)..minOf(cy + CENTRE_HALF, H - 1)) {
            for (x in maxOf(cx - CENTRE_HALF, 0)..minOf(cx + CENTRE_HALF, W - 1)) {
                if ((original[y * W + x].toInt() and 0xFFFF) >= HIGH_GAIN_RAW_MAX) return true
            }
        }
        return false
    }

    private companion object {
        const val CENTRE_HALF = 2 // 5 x 5, as spotMean's default
        const val HALF_BOX = 10 // 21 x 21
        const val SMALL_PIXELS = 100
        const val SMALL_DELTA_RAW = 320 // 5 C
    }
}
