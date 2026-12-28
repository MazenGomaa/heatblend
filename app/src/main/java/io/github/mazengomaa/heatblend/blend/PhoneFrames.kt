package io.github.mazengomaa.heatblend.blend

import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

/** What the phone camera is, for the default alignment and the log. [fpsRange] is the AE target range asked for. */
data class PhoneCamInfo(
    val hfovDeg: Double,
    val focalMm: Double,
    val sensorWidthMm: Double,
    val sensorOrientation: Int,
    val timestampRealtime: Boolean,
    val fpsRange: Pair<Int, Int>?,
    val width: Int,
    val height: Int,
)

/** The phone camera's pictures for Blend. Frames carry elapsedRealtimeNanos times, the clock of the thermal frames. */
interface PhoneFrameSource {
    fun start()
    fun stop()
    /** Between [start] and [stop] (or an error): the camera is open or opening. */
    val running: Boolean
    val frames: PhoneFrameRing
    /** Subject distance from the autofocus, for the log only: metres (infinity at the far end); null while unknown or stopped. */
    val focusDistanceM: StateFlow<Double?>
    /** Known once the camera has been opened. */
    val info: StateFlow<PhoneCamInfo?>
    /** Called (any thread) when the source stopped by itself after an error, so its owner can start it again later. */
    var onFailed: (() -> Unit)?
}

/**
 * Fixed slots of ARGB pictures (in the camera's sensor orientation) with their times. One writer fills a free slot
 * ([beginWrite] .. [endWrite]); readers take the slot nearest a time ([acquireNearest]) and hold it until [release].
 * A held slot or the one being written is never handed out for writing / reading; the writer reuses the oldest free
 * slot. A slot's memory (1.2 MB at the full size) is made when it is first written, so without Blend there is none; nothing
 * allocates after that.
 */
class PhoneFrameRing(val slots: Int = 12, val maxWidth: Int = 640, val maxHeight: Int = 480) {
    private val lock = Any()
    private val pixels = arrayOfNulls<IntArray>(slots)
    private val times = LongArray(slots)
    private val widths = IntArray(slots)
    private val heights = IntArray(slots)
    private val readers = IntArray(slots)
    private val valid = BooleanArray(slots)
    private var writing = -1

    /** A free slot to fill, or -1 when every slot is held by a reader (the frame is dropped). */
    fun beginWrite(): Int = synchronized(lock) {
        var best = -1
        for (i in 0 until slots) {
            if (readers[i] > 0 || i == writing) continue
            if (!valid[i]) { best = i; break }
            if (best < 0 || times[i] < times[best]) best = i
        }
        if (best >= 0) {
            if (pixels[best] == null) pixels[best] = IntArray(maxWidth * maxHeight)
            valid[best] = false; writing = best
        }
        best
    }

    /** Publishes the slot from [beginWrite] as a [width] x [height] picture taken at [timeNs]. */
    fun endWrite(slot: Int, width: Int, height: Int, timeNs: Long) = synchronized(lock) {
        require(width * height <= maxWidth * maxHeight)
        widths[slot] = width; heights[slot] = height; times[slot] = timeNs
        valid[slot] = true
        if (writing == slot) writing = -1
    }

    /**
     * The readable slot whose time is nearest [timeNs], now held; -1 when there is none, or when the nearest is more
     * than [maxAgeNs] away (a stale phone picture is not paired with a thermal frame).
     */
    fun acquireNearest(timeNs: Long, maxAgeNs: Long = 500_000_000L): Int = synchronized(lock) {
        var best = -1
        var bestDiff = Long.MAX_VALUE
        for (i in 0 until slots) {
            if (!valid[i]) continue
            val d = abs(times[i] - timeNs).let { if (it < 0) Long.MAX_VALUE else it } // abs(MIN_VALUE) overflow
            if (d < bestDiff || (d == bestDiff && best >= 0 && times[i] > times[best])) { best = i; bestDiff = d }
        }
        if (best >= 0 && bestDiff > maxAgeNs) best = -1
        if (best >= 0) readers[best]++
        best
    }

    /** The oldest readable slot taken after [timeNs], now held; -1 when there is none (Measure sync walks the frames). */
    fun acquireAfter(timeNs: Long): Int = synchronized(lock) {
        var best = -1
        for (i in 0 until slots) {
            if (!valid[i] || times[i] <= timeNs) continue
            if (best < 0 || times[i] < times[best]) best = i
        }
        if (best >= 0) readers[best]++
        best
    }

    fun release(slot: Int) = synchronized(lock) { if (readers[slot] > 0) readers[slot]-- }

    /** Forgets every frame (on stop); slots still held stay intact until released. */
    fun clear() = synchronized(lock) {
        valid.fill(false)
        writing = -1
    }

    /** The slot's pixels, row-major with a stride of [width]; read only while held, written only between begin/end. */
    fun pixels(slot: Int): IntArray = pixels[slot]!!

    /** Tests: slots with memory. */
    internal fun allocatedForTest(): Int = synchronized(lock) { pixels.count { it != null } }
    fun width(slot: Int): Int = widths[slot]
    fun height(slot: Int): Int = heights[slot]
    fun timeNs(slot: Int): Long = times[slot]
}

/**
 * AE target fps range: exactly [25,25], else [24,30], else the narrowest range holding 25, else the range closest
 * to 25 (narrowest on a tie). The thermal camera runs at 25 fps.
 */
fun choosePhoneFps(ranges: List<Pair<Int, Int>>): Pair<Int, Int>? {
    if (25 to 25 in ranges) return 25 to 25
    if (24 to 30 in ranges) return 24 to 30
    ranges.filter { 25 in it.first..it.second }.minByOrNull { it.second - it.first }?.let { return it }
    return ranges.minWithOrNull(compareBy({ if (it.second < 25) 25 - it.second else it.first - 25 }, { it.second - it.first }))
}

/** YUV output size: the largest 4:3 at most 640 wide, else the largest of any shape at most 640 wide, else the smallest. */
fun choosePhoneSize(sizes: List<Pair<Int, Int>>): Pair<Int, Int> {
    val small = sizes.filter { it.first <= 640 && it.second <= 480 }
    return small.filter { it.first * 3 == it.second * 4 }.maxByOrNull { it.first }
        ?: small.maxByOrNull { it.first * it.second }
        ?: sizes.minByOrNull { it.first * it.second }
        ?: (640 to 480)
}

/**
 * Camera times on the elapsedRealtimeNanos clock when the camera's own clock is unknown. Every image arrives some delay
 * after it was taken, the first one often much more, so the offset is the smallest (arrival - camera time) of the first
 * second; then it stays. Camera thread.
 */
class UnknownClock {
    private var offsetNs = Long.MAX_VALUE
    private var firstNs = 0L

    /** The time of the image the camera stamped [cameraNs] and that arrived at [arrivedNs]. */
    fun toElapsed(cameraNs: Long, arrivedNs: Long): Long {
        if (offsetNs == Long.MAX_VALUE) firstNs = cameraNs
        if (cameraNs - firstNs <= 1_000_000_000L) offsetNs = minOf(offsetNs, arrivedNs - cameraNs)
        return cameraNs + offsetNs
    }
}

/** LENS_FOCUS_DISTANCE (dioptres) to metres: 0 is infinity; closer than 0.1 m reads 0.1 m; null stays null. */
fun focusMetres(diopters: Float?): Double? = when {
    diopters == null -> null
    diopters <= 0f -> Double.POSITIVE_INFINITY
    else -> maxOf(0.1, 1.0 / diopters)
}

/** CaptureResult values: the autofocus is sweeping / the lens is moving. */
private const val AF_PASSIVE_SCAN = 1
private const val AF_ACTIVE_SCAN = 3
private const val LENS_MOVING = 1

/**
 * The focus distance after one more capture result: the lens position while the autofocus sweeps is not the subject's
 * distance, so the last one ([prev]) stays until the lens rests. Without a last one the sweep's value is used.
 * [afState], [lensState]: CONTROL_AF_STATE and LENS_STATE, null when the camera does not say.
 */
fun focusUpdate(prev: Double?, diopters: Float?, afState: Int?, lensState: Int?): Double? {
    val sweeping = afState == AF_PASSIVE_SCAN || afState == AF_ACTIVE_SCAN || lensState == LENS_MOVING
    return if (sweeping && prev != null) prev else focusMetres(diopters)
}
