package io.github.mazengomaa.heatblend.ui

import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.usb.ConnState

/** The three live-view arrangements. */
enum class LiveMode { LandscapeNormal, PortraitNormal, Full }

/**
 * Full screen wins; otherwise landscape only when strictly wider than tall (a square view is portrait) and wide enough
 * for a picture beside the controls: half a split screen can be wider than tall and still too narrow for that.
 */
fun chooseLayout(widthDp: Float, heightDp: Float, fullScreen: Boolean): LiveMode = when {
    fullScreen -> LiveMode.Full
    widthDp > heightDp && widthDp >= LANDSCAPE_RESERVE_DP + LANDSCAPE_MIN_PICTURE_DP -> LiveMode.LandscapeNormal
    else -> LiveMode.PortraitNormal
}

/** The banner line for the camera link, or null while streaming (no banner). [blocked]: the camera permission is denied for good. */
fun connBannerText(s: ConnState, blocked: Boolean = false): String? = when (s) {
    ConnState.Streaming -> null
    ConnState.NoCamera -> "No camera. Plug in the thermal camera."
    ConnState.NeedPermission -> "USB permission needed"
    ConnState.NeedCameraPermission ->
        if (blocked) "Camera permission is off" // short: with "Open settings" it must fit the full-screen band
        else "Allow Camera to open the USB camera"
    ConnState.Connecting -> "Connecting..."
    is ConnState.Disconnected -> "Disconnected: ${s.reason}"
    is ConnState.Failed -> "Failed: ${s.message}"
}

/** True when the banner should offer a Connect button (the link is idle, not on its way up). */
fun connCanRetry(s: ConnState): Boolean = s != ConnState.Streaming && s != ConnState.Connecting

/**
 * The orientation to draw with while the screen is turned by [displayQuarterTurns] (Display.getRotation: 0..3).
 * The setting describes the phone held upright; the camera turns with the phone, so the picture turns back by the
 * screen's turn: `q - r`. The flip comes after that, so it is always left-right as seen on the screen.
 */
fun effectiveOrientation(setting: Orientation, displayQuarterTurns: Int): Orientation =
    Orientation(Math.floorMod(setting.quarterTurnsCw - displayQuarterTurns, 4), setting.flipX)

/** Landscape: the tool rail plus the narrowest strip-and-panel column that still works (dp). */
const val LANDSCAPE_RESERVE_DP = 84f + 260f

/** Landscape: the narrowest picture worth having beside the controls (dp); a narrower window stacks them. */
const val LANDSCAPE_MIN_PICTURE_DP = 200f

/** The picture's shorter side never gets smaller than this for the controls' sake (dp), only for the window's. */
const val MIN_PICTURE_DP = 150f

/** Portrait: the strip, the shortest panel that still works and the tool bar under the picture (dp). */
const val PORTRAIT_RESERVE_DP = 250f

/**
 * Portrait in a short window (split screen), where the picture keeps [MIN_PICTURE_DP]: the least height the controls
 * get (dp; the panel scrolls in it), and with the keypad or a whole-area panel open. With less room the page scrolls.
 */
const val PORTRAIT_MIN_CONTROLS_DP = 200f
const val PORTRAIT_MIN_KEYPAD_DP = 250f

/**
 * Full screen landscape: the readings band (at least 200, wider above font 1.5x so its values stay whole) plus the
 * controls band ([FULL_CONTROLS_DP]).
 */
fun fullLandscapeReserveDp(fontScale: Float): Float = 200f * maxOf(1f, fontScale / 1.5f) + FULL_CONTROLS_DP

/**
 * Full screen portrait: the bands' room (dp): above, the status, markers and Δ; below, the colour bar, the buttons'
 * line and a two-column grid of 6 tools (header + 3 rows). The fixed part is padding, bar and buttons; the rest is
 * text and grows with the user's font size ([fontScale]).
 */
fun fullPortraitReserveDp(fontScale: Float): Float = 110f + 166f * maxOf(1f, fontScale)

/** Full screen landscape: width of the band with the colour bar, Freeze and Exit. */
const val FULL_CONTROLS_DP = 128f

/** Full screen in a small window: one column of the round buttons beside the picture, or one row of them under it (dp). */
const val FULL_SMALL_BESIDE_DP = 44f + 2 * 12f
const val FULL_SMALL_UNDER_DP = 44f + 2 * 8f

/**
 * The picture's size in dp (width, height) for a [w] x [h] dp window: as large as the window allows (whole picture,
 * never cropped, [ratio] = width / height) while leaving [reserve] dp for the controls beside it ([landscape]) or
 * under it. It depends on the window only, so opening panels, adding tools or typing never changes it; on a large
 * phone the reserve is already free and the picture fills the width (portrait) or height (landscape).
 * In a window too small for both (split screen, a very large font) the picture's shorter side keeps [minShort] and the
 * controls get what is left.
 */
fun pictureSizeDp(
    w: Float, h: Float, ratio: Float, landscape: Boolean, reserve: Float, minShort: Float = MIN_PICTURE_DP,
): Pair<Float, Float> {
    val minH = minShort / minOf(1f, ratio) // the height at which the shorter side is minShort
    val room = if (landscape) (w - reserve) / ratio else h - reserve
    val ph = minOf(w / ratio, h, maxOf(room, minH)).coerceAtLeast(0f)
    return ph * ratio to ph
}
