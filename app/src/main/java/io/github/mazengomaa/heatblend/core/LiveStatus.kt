package io.github.mazengomaa.heatblend.core

/** True for [settleMs] after the first non-blank frame since construction or [reset]. */
class SettleClock(val settleMs: Long = 45_000) {
    private var startMs = -1L

    fun onNonBlankFrame(nowMs: Long) { if (startMs < 0) startMs = nowMs }

    fun reset() { startMs = -1L }

    fun isSettling(nowMs: Long): Boolean = startMs >= 0 && nowMs - startMs < settleMs
}

/**
 * Until the camera's first FFC after stream start, its picture is uncorrected sensor noise with meaningless readings.
 * Closed until an FFC has been seen, or [timeoutMs] after the first non-blank frame (fallback), since construction or
 * [reset].
 */
class FirstFfcGate(val timeoutMs: Long = 15_000) {
    private var startMs = -1L

    fun onNonBlankFrame(nowMs: Long) { if (startMs < 0) startMs = nowMs }

    fun reset() { startMs = -1L }

    fun isOpen(ffcSeen: Boolean, nowMs: Long): Boolean = ffcSeen || (startMs >= 0 && nowMs - startMs >= timeoutMs)
}

data class LiveStatus(
    val fps: Double,
    val rangeLabel: String,
    val calibrating: Boolean,
    val settling: Boolean,
    val blank: Boolean,
    /** Freeze is on: the picture and readings are of the held frame. */
    val frozen: Boolean = false,
    /** "Above 60.0 C" / "Over range" / "Below 5.0 C" while an alarm is tripped, else null. */
    val alarm: String? = null,
    /** The user calibration's badge for the current gain. */
    val cal: CalBadge = CalBadge.NONE,
    /** With [CalBadge.PARAMS_CHANGED]: only the ambient differs from the calibration's (else the emissivity does). */
    val calAmbientOnly: Boolean = false,
    /** A flatten (edge-ring) correction is active. */
    val flat: Boolean = false,
    /** A camera range (gain) switch is under way: the picture holds the last frame before it. */
    val switching: Boolean = false,
    /** Seconds left of an auto-shutter hold, or null when the camera's auto shutter is on. */
    val shutterHeldS: Int? = null,
    /** Difference mode is on (the picture shows the change since a reference). */
    val diff: Boolean = false,
    /** No setting reaches the camera on this connection (the wIndex probe failed). */
    val settingsBlocked: Boolean = false,
    /** The camera's auto shutter is off and could not be turned on again: the readings drift. */
    val shutterStuckOff: Boolean = false,
)

/**
 * The status line shown on the picture. [smallTarget]: the hottest spot is smaller than the spot tool, so its reading
 * may be low (it belongs to the picture, so it is shown with it and never hidden in a panel).
 */
fun statusText(s: LiveStatus, smallTarget: Boolean = false): String {
    if (s.blank) return if (s.frozen) "Waiting for picture... - Frozen" else "Waiting for picture..."
    val sb = StringBuilder()
    if (s.settingsBlocked) sb.append(SETTINGS_BLOCKED_STATUS).append(" - ")
    if (s.shutterStuckOff && s.shutterHeldS == null) sb.append(SHUTTER_STUCK_STATUS).append(" - ")
    sb.append(Math.round(s.fps)).append(" fps - ").append(s.rangeLabel)
    when (s.cal) {
        CalBadge.NONE -> Unit
        CalBadge.ACTIVE -> sb.append(" - ").append(CAL_OK_TEXT)
        CalBadge.PARAMS_CHANGED -> sb.append(" - ").append(if (s.calAmbientOnly) CAL_AMBIENT_TEXT else CAL_EMS_TEXT)
    }
    if (s.flat) sb.append(" - Flat")
    if (s.diff) sb.append(" - Diff")
    if (smallTarget) sb.append(" - ").append(SMALL_TARGET_STATUS)
    if (s.switching) sb.append(" - ").append(SWITCHING_STATUS) else if (s.calibrating) sb.append(" - Calibrating...")
    if (s.settling) sb.append(" - Settling")
    if (s.frozen) sb.append(" - Frozen")
    if (s.shutterHeldS != null) sb.append(" - ").append(shutterHeldText(s.shutterHeldS))
    if (s.alarm != null) sb.append(" - ").append(s.alarm)
    return sb.toString()
}

/**
 * The status on a frame that arrives while Freeze is on: only the live parts (fps, settling, shutter hold) follow the
 * camera; the picture's flags stay. Returns this same object when nothing changed (no allocation per frame).
 */
fun LiveStatus.frozenTick(fps: Double, settling: Boolean, shutterHeldS: Int?): LiveStatus =
    if (frozen && this.fps == fps && this.settling == settling && this.shutterHeldS == shutterHeldS) this
    else copy(fps = fps, settling = settling, shutterHeldS = shutterHeldS, frozen = true)

/** "Shutter held 1:42": the auto-shutter hold with [seconds] left. */
fun shutterHeldText(seconds: Int): String = String.format(java.util.Locale.US, "Shutter held %d:%02d", seconds / 60, seconds % 60)

/** The status line while the camera switches range (its gain-change FFC: about 4 s of identical frames). */
const val SWITCHING_STATUS = "Switching range…"

/** The camera did not answer after the connect: emissivity, range and shutter are not under the app's control. */
const val SETTINGS_BLOCKED_STATUS = "Settings not sent: replug the camera"

/** The camera did not take "auto shutter on" after a hold or a connect. */
const val SHUTTER_STUCK_STATUS = "Auto shutter off: replug the camera"

/** The small-target warning on the status line (the hottest spot is smaller than the spot tool). */
const val SMALL_TARGET_STATUS = "Small spot, move closer"

/** Starts the status line while a video records; drawn red on the picture and in full screen. */
const val REC_DOT = "●"

/** The status line's recording part: the red dot and the elapsed time, "● 01:05 - " (minutes grow past 59: "● 75:02 - "). */
fun recordingPrefix(elapsedMs: Long): String {
    val s = (elapsedMs / 1000).coerceAtLeast(0)
    return String.format(java.util.Locale.US, "%s %02d:%02d - ", REC_DOT, s / 60, s % 60)
}
