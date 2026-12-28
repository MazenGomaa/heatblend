package io.github.mazengomaa.heatblend.core

/**
 * Non-blank frames after the blank start during which an FFC onset is not taken as the camera's calibration
 * (1 s). Seen on a phone: identical frames right after the blank phase looked like an FFC and opened the
 * "Calibrating..." gate about 4 s early, on an uncorrected picture.
 */
const val STARTUP_FFC_FRAMES = 25

/** Frame-rate, blank-phase, PTS-step and FFC statistics for the stream. Written by one thread, read by others. */
class StreamStats {
    data class Snapshot(
        val fps: Double,
        val framesTotal: Long,
        val blankFrames: Long,
        val blankPhaseMs: Long?,
        val ptsStepMinTicks: Long?,
        val ptsStepMeanTicks: Double?,
        val ptsStepMaxTicks: Long?,
        val ffcEvents: Int,
        /** FFC onsets from [STARTUP_FFC_FRAMES] non-blank frames on: real calibrations (opens the picture gate). */
        val calibrationFfcEvents: Int,
    )

    private val window = 25
    private val arrivals = LongArray(window + 1)
    private var arrivalCount = 0
    private var total = 0L
    private var blankFrames = 0L
    private var firstArrival = 0L
    private var blankPhaseMs: Long? = null
    private var lastPts = -1L
    private var stepMin = Long.MAX_VALUE
    private var stepMax = Long.MIN_VALUE
    private var stepSum = 0L
    private var steps = 0L
    private var prevFfc = false
    private var ffcEvents = 0
    private var calibrationFfcEvents = 0
    private var nonBlankFrames = 0L

    @Synchronized
    fun onFrame(ptsTicks: Long, arrivalNanos: Long, blank: Boolean, ffc: Boolean) {
        if (total == 0L) firstArrival = arrivalNanos
        total++
        arrivals[(arrivalCount++) % arrivals.size] = arrivalNanos
        if (blank) {
            blankFrames++
        } else if (blankPhaseMs == null) {
            blankPhaseMs = (arrivalNanos - firstArrival) / 1_000_000
        }
        if (lastPts >= 0) {
            val step = (ptsTicks - lastPts) and 0xFFFF_FFFFL // 32-bit PTS wraps
            stepMin = minOf(stepMin, step)
            stepMax = maxOf(stepMax, step)
            stepSum += step
            steps++
        }
        lastPts = ptsTicks and 0xFFFF_FFFFL
        if (ffc && !prevFfc) {
            ffcEvents++
            if (nonBlankFrames >= STARTUP_FFC_FRAMES) calibrationFfcEvents++
        }
        prevFfc = ffc
        if (!blank) nonBlankFrames++
    }

    /** FFC onsets so far, without a snapshot (the gain switch polls it on every frame of its freeze). */
    @Synchronized
    fun ffcEventCount(): Int = ffcEvents

    /** Real calibrations so far ([Snapshot.calibrationFfcEvents]), without a snapshot: asked on every frame. */
    @Synchronized
    fun calibrationFfcEventCount(): Int = calibrationFfcEvents

    /** The frame rate over the last frames ([Snapshot.fps]), without a snapshot: asked on every frame. */
    @Synchronized
    fun fps(): Double {
        val n = minOf(arrivalCount, arrivals.size)
        if (n < 2) return 0.0
        val newest = arrivals[(arrivalCount - 1) % arrivals.size]
        val oldest = arrivals[(arrivalCount - n) % arrivals.size]
        return if (newest > oldest) (n - 1) * 1e9 / (newest - oldest) else 0.0
    }

    @Synchronized
    fun snapshot(): Snapshot {
        return Snapshot(
            fps = fps(),
            framesTotal = total,
            blankFrames = blankFrames,
            blankPhaseMs = blankPhaseMs,
            ptsStepMinTicks = if (steps > 0) stepMin else null,
            ptsStepMeanTicks = if (steps > 0) stepSum.toDouble() / steps else null,
            ptsStepMaxTicks = if (steps > 0) stepMax else null,
            ffcEvents = ffcEvents,
            calibrationFfcEvents = calibrationFfcEvents,
        )
    }
}

fun StreamStats.Snapshot.toFields(): Map<String, Any?> = mapOf(
    "fps" to fps,
    "frames" to framesTotal,
    "blankFrames" to blankFrames,
    "blankPhaseMs" to blankPhaseMs,
    "ptsStepMin" to ptsStepMinTicks,
    "ptsStepMean" to ptsStepMeanTicks,
    "ptsStepMax" to ptsStepMaxTicks,
    "ffcEvents" to ffcEvents,
    "calibrationFfcEvents" to calibrationFfcEvents,
)
