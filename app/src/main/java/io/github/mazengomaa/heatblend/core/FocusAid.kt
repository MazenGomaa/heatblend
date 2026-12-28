package io.github.mazengomaa.heatblend.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Sharpness score of the centre of a thermal frame, for the focus aid.
 * Reads only the raw frame; it never feeds a temperature reading.
 */
object FocusScore {
    const val AREA_X0 = 85
    const val AREA_Y0 = 64
    const val AREA_W = 86
    const val AREA_H = 64

    /** Share of the area's Sobel magnitudes (the strongest) that form the score. */
    const val TOP_SHARE = 0.10

    /** C per pixel: mean of the strongest 10 % of Sobel magnitudes in the area (raw/64 units). */
    fun score(raw: ShortArray, w: Int = 256, h: Int = 192): Double = Scorer().score(raw, w, h)

    /** Holds the work buffers so repeated scoring allocates nothing. */
    internal class Scorer {
        private val v = FloatArray(AREA_W * AREA_H)
        private val mag = FloatArray((AREA_W - 2) * (AREA_H - 2))
        private val sel = FloatArray(mag.size)

        fun score(raw: ShortArray, w: Int, h: Int, x0: Int = AREA_X0, y0: Int = AREA_Y0): Double {
            for (y in 0 until AREA_H) for (x in 0 until AREA_W) {
                v[y * AREA_W + x] = (raw[(y0 + y) * w + x0 + x].toInt() and 0xFFFF) / 64f
            }
            var n = 0
            for (y in 1 until AREA_H - 1) for (x in 1 until AREA_W - 1) {
                val i = y * AREA_W + x
                val a = AREA_W
                val gx = (v[i - a + 1] + 2 * v[i + 1] + v[i + a + 1]) - (v[i - a - 1] + 2 * v[i - 1] + v[i + a - 1])
                val gy = (v[i + a - 1] + 2 * v[i + a] + v[i + a + 1]) - (v[i - a - 1] + 2 * v[i - a] + v[i - a + 1])
                // Sobel weights sum to 8 per unit slope: divide to get C per pixel.
                mag[n++] = sqrt(gx * gx + gy * gy) / 8f
            }
            val k = (n * TOP_SHARE).toInt().coerceAtLeast(1)
            System.arraycopy(mag, 0, sel, 0, n)
            // Partial sort: put the k largest in sel[n-k until n].
            select(sel, n, n - k)
            var sum = 0.0
            for (i in n - k until n) sum += sel[i]
            return sum / k
        }

        /** Quickselect: afterwards a[idx] is in its sorted place, smaller before, larger after. */
        private fun select(a: FloatArray, n: Int, idx: Int) {
            var lo = 0; var hi = n - 1
            while (lo < hi) {
                val p = a[(lo + hi) ushr 1]
                var i = lo; var j = hi
                while (i <= j) {
                    while (a[i] < p) i++
                    while (a[j] > p) j--
                    if (i <= j) { val t = a[i]; a[i] = a[j]; a[j] = t; i++; j-- }
                }
                if (idx <= j) hi = j else if (idx >= i) lo = i else return
            }
        }
    }
}

/**
 * The sharp edges in the focus area, for the green outline on the live picture. An edge is sharp when it is narrow: its
 * slope is a large share of the temperature step around it. So a hot target does not light up while blurred, and a
 * weak one does when sharp. Render thread only (it keeps a work buffer).
 */
class FocusEdges {
    companion object {
        /** On a real ring turn: 9 pixels lit at the blurred start, about 400 at the sharpest, 1 to 3 % flicker at rest. */
        const val SHARP_SHARE = 0.22f

        /**
         * The least slope share for edges shown from [from] % of the best score on. While the best is not known yet, only this
         * holds them back. On a real ring turn it leaves about 30 pixels lit 10 % under [from]: 0.26 for 60, 0.30 for 80
         * (about 155 at the best).
         */
        fun shareFrom(from: Int): Float = 0.30f + (from - 80) * 0.002f

        /** Smallest step (C) around a pixel that counts as an edge, above the noise and the 0.5 C steps of LOW. */
        const val MIN_STEP_HIGH = 1f
        const val MIN_STEP_LOW = 4f
        private const val R = 3 // the step is looked for in 7 x 7 px
        private const val AW = FocusScore.AREA_W
        private const val AH = FocusScore.AREA_H
    }

    private val v = FloatArray(AW * AH)
    private val gx = FloatArray(AW * AH)
    private val gy = FloatArray(AW * AH)
    private val mag = FloatArray(AW * AH) // 0 on the area's rim
    private val found = IntArray(AW * AH)

    /** Sensor indices (y * W + x) of the sharp edges' crests in [raw]; [share]: the least slope, as a share of the step. */
    fun find(raw: ShortArray, gain: Gain, share: Float = SHARP_SHARE): IntArray {
        for (y in 0 until AH) for (x in 0 until AW) {
            v[y * AW + x] = (raw[(FocusScore.AREA_Y0 + y) * W + FocusScore.AREA_X0 + x].toInt() and 0xFFFF) / 64f
        }
        for (y in 1 until AH - 1) for (x in 1 until AW - 1) {
            val i = y * AW + x
            gx[i] = (v[i - AW + 1] + 2 * v[i + 1] + v[i + AW + 1]) - (v[i - AW - 1] + 2 * v[i - 1] + v[i + AW - 1])
            gy[i] = (v[i + AW - 1] + 2 * v[i + AW] + v[i + AW + 1]) - (v[i - AW - 1] + 2 * v[i - AW] + v[i - AW + 1])
            mag[i] = sqrt(gx[i] * gx[i] + gy[i] * gy[i]) / 8f
        }
        val minStep = if (gain == Gain.LOW) MIN_STEP_LOW else MIN_STEP_HIGH
        var n = 0
        for (y in 1 until AH - 1) for (x in 1 until AW - 1) {
            val i = y * AW + x
            val m = mag[i]
            if (m < share * minStep) continue
            val across = if (abs(gx[i]) >= abs(gy[i])) 1 else AW // only the crest: one pixel wide across the edge
            if (m < mag[i - across] || m <= mag[i + across]) continue
            val step = stepAround(x, y)
            if (step >= minStep && m >= share * step) found[n++] = (FocusScore.AREA_Y0 + y) * W + FocusScore.AREA_X0 + x
        }
        return found.copyOf(n)
    }

    private fun stepAround(x: Int, y: Int): Float {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (j in maxOf(0, y - R)..minOf(AH - 1, y + R)) for (i in maxOf(0, x - R)..minOf(AW - 1, x + R)) {
            val c = v[j * AW + i]
            if (c < lo) lo = c
            if (c > hi) hi = c
        }
        return hi - lo
    }
}

/**
 * [passed]: the score was clearly lower before the best and again after it, so the best is a real peak of the focus
 * ring. Until then the [share] says nothing (it is 1 at every new best) and nothing is called [sharpest].
 */
data class FocusState(
    val score: Double, val best: Double, val flat: Boolean, val sharpest: Boolean, val resets: Int, val passed: Boolean = true,
) {
    val share: Double get() = if (best > 0.0) score / best else 0.0

    /** Whether the green edges show, set to start at [from] % of the best: always until the best is known ("Sharpest" counts as 100 %). */
    fun edgesFrom(from: Int): Boolean = !passed || share >= minOf(from / 100.0, FocusTracker.SHARPEST_SHARE)
}

/**
 * Keeps the best (averaged) score since the last reset, another scene, or a gain change, and says how close the
 * current frame is to it. Turning the ring also moves the phone a little (27 px on a real recording), so the part that
 * was in the focus area at the best is followed as it moves and scored where it is now.
 */
class FocusTracker {
    companion object {
        /**
         * 3 x the score of a flat 25 C frame with 0.05 C sensor noise (measured in FocusAidTest, mean of
         * 20 frames, 0.0556 C per pixel, max 0.0571).
         */
        const val NOISE_FLOOR_HIGH = 0.167

        /**
         * LOW gain moves in 0.5 C steps and is noisy: the flattest parts of real LOW frames score 0.27 to 0.40, real detail
         * 2.7 and up. The default of the user's setting (Settings > Picture).
         */
        const val NOISE_FLOOR_LOW = 0.6

        fun noiseFloor(gain: Gain, low: Double = NOISE_FLOOR_LOW): Double = if (gain == Gain.LOW) low else NOISE_FLOOR_HIGH

        const val AVG_FRAMES = 4

        /** On a real recording the first frame after a shutter click scored within 0.5 % of the last one before it. */
        const val SKIP_AFTER_CALIBRATING = 5
        const val SHARPEST_SHARE = 0.97

        /** Below this share of the best, on both sides of it, the best counts as a peak that was passed. */
        const val PASSED_SHARE = 0.85

        /** A passed peak beaten by more than this was only a small one: the ring has to pass the new best too. */
        private const val NEW_PEAK = 1.05

        /**
         * Difference of the followed part from the best frame (4 px block means, their own mean removed) that counts as a
         * different scene, as a share of the scene's contrast. On a real ring turn, end to end: 0.30 at most; the same
         * scene mirrored, turned or moved out of reach: 0.53 and up.
         */
        const val SCENE_CHANGE_SHARE = 0.5

        /** Least contrast (C) the difference is divided by, so noise on a flat scene is no scene change (LOW is noisier). */
        private const val MIN_CONTRAST_HIGH = 0.3
        private const val MIN_CONTRAST_LOW = 1.0

        /** The part is followed in blocks of BLOCK px, up to REACH blocks (36 px) each way from the focus area. */
        private const val BLOCK = 4
        private const val REACH = 9
        private const val GW = W / BLOCK
        private const val GH = H / BLOCK
        private const val BX = FocusScore.AREA_W / BLOCK
        private const val BY = FocusScore.AREA_H / BLOCK
        private const val BX0 = FocusScore.AREA_X0 / BLOCK
        private const val BY0 = FocusScore.AREA_Y0 / BLOCK
    }

    private val scorer = FocusScore.Scorer()
    private val window = DoubleArray(AVG_FRAMES)
    private var count = 0
    private var next = 0
    private var best = 0.0
    private var skip = 0
    /** Resets since this tracker was made (Reset, another scene, gain change); the `focus` log's `resets`. */
    var resets = 0
        private set

    /** The part of [resets] made by a scene change and by a gain change. */
    var sceneResets = 0
        private set
    var gainResets = 0
        private set
    private var lastGain: Gain? = null
    private val bestBlocks = FloatArray(BX * BY) // the part at the best, its mean removed
    private var bestContrast = 0.0
    private val grid = FloatArray(GW * GH)
    private var hasBest = false
    private var lowest = 0.0 // since the last reset
    private var before = 0.0 // the lowest score before the best, and since it
    private var after = 0.0
    private var passedBest = 0.0 // the best when it was passed; 0 = not passed

    /** Where the part is now, in blocks from the focus area. */
    private var shiftX = 0
    private var shiftY = 0

    /** Last scene difference (share of the contrast, see [SCENE_CHANGE_SHARE]). */
    internal var lastSceneDiff = 0.0
        private set

    var state: FocusState? = null
        private set

    fun reset() {
        clearBest()
        resets++
        state = null
    }

    private fun clearBest() {
        count = 0; next = 0; best = 0.0; hasBest = false
        shiftX = 0; shiftY = 0; lowest = Double.MAX_VALUE; passedBest = 0.0
    }

    init { clearBest() }

    /** [lowFloor]: the least score that counts as detail in LOW gain. */
    fun update(raw: ShortArray, calibrating: Boolean, gain: Gain, lowFloor: Double = NOISE_FLOOR_LOW): FocusState? {
        if (lastGain != null && lastGain != gain) {
            clearBest()
            resets++
            gainResets++
            state = null
        }
        lastGain = gain
        if (calibrating) { skip = SKIP_AFTER_CALIBRATING; return state }
        if (skip > 0) { skip--; return state }

        blockMeans(raw)
        if (hasBest) {
            lastSceneDiff = follow(gain)
            if (lastSceneDiff > SCENE_CHANGE_SHARE) {
                clearBest()
                resets++
                sceneResets++
            }
        }
        window[next] = scorer.score(raw, W, H, FocusScore.AREA_X0 + shiftX * BLOCK, FocusScore.AREA_Y0 + shiftY * BLOCK)
        next = (next + 1) % AVG_FRAMES
        if (count < AVG_FRAMES) count++
        var sum = 0.0
        for (i in 0 until count) sum += window[i]
        val avg = sum / count
        lowest = minOf(lowest, avg)
        if (!hasBest || avg > best) {
            best = avg
            before = lowest
            after = avg
            if (best > passedBest * NEW_PEAK) passedBest = 0.0
            keepPart()
            hasBest = true
        }
        after = minOf(after, avg)
        if (passedBest == 0.0 && before < PASSED_SHARE * best && after < PASSED_SHARE * best) passedBest = best
        val passed = passedBest > 0.0
        val st = FocusState(avg, best, best < noiseFloor(gain, lowFloor), passed && avg >= SHARPEST_SHARE * best, resets, passed)
        state = st
        return st
    }

    /** Moves the shift to where the part at the best fits this frame best; returns the difference left there. */
    private fun follow(gain: Gain): Double {
        val least = if (gain == Gain.LOW) MIN_CONTRAST_LOW else MIN_CONTRAST_HIGH
        var d = difference(shiftX, shiftY, least) // the last place wins a tie
        var bestX = shiftX; var bestY = shiftY
        for (sy in -REACH..REACH) for (sx in -REACH..REACH) {
            val e = difference(sx, sy, least)
            if (e < d) { d = e; bestX = sx; bestY = sy }
        }
        shiftX = bestX; shiftY = bestY
        return d
    }

    private fun meanAt(sx: Int, sy: Int): Float {
        var sum = 0f
        for (y in 0 until BY) for (x in 0 until BX) sum += grid[(BY0 + sy + y) * GW + BX0 + sx + x]
        return sum / (BX * BY)
    }

    private fun difference(sx: Int, sy: Int, least: Double): Double {
        val mean = meanAt(sx, sy)
        var diff = 0f
        var contrast = 0f
        for (y in 0 until BY) for (x in 0 until BX) {
            val c = grid[(BY0 + sy + y) * GW + BX0 + sx + x] - mean
            diff += abs(c - bestBlocks[y * BX + x])
            contrast += abs(c)
        }
        val n = BX * BY
        return diff / n / maxOf(contrast.toDouble() / n, bestContrast, least)
    }

    private fun keepPart() {
        val mean = meanAt(shiftX, shiftY)
        var contrast = 0f
        for (y in 0 until BY) for (x in 0 until BX) {
            val c = grid[(BY0 + shiftY + y) * GW + BX0 + shiftX + x] - mean
            bestBlocks[y * BX + x] = c
            contrast += abs(c)
        }
        bestContrast = contrast.toDouble() / (BX * BY)
    }

    /** Means (C) of the frame's BLOCK x BLOCK px blocks, into [grid]. */
    private fun blockMeans(raw: ShortArray) {
        grid.fill(0f)
        for (y in 0 until H) for (x in 0 until W) grid[y / BLOCK * GW + x / BLOCK] += (raw[y * W + x].toInt() and 0xFFFF) / 64f
        for (i in grid.indices) grid[i] /= (BLOCK * BLOCK).toFloat()
    }
}
