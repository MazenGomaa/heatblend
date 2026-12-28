package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.TempScale

/** The text panels' update interval (panel readings, tool rows, profile). */
const val PANEL_INTERVAL_MS = 200L

/**
 * Raw high-alarm threshold for [shownC]: the smallest raw whose reading is at or above it, so the alarm trips exactly
 * when the reading reaches the threshold (never on a reading just below it that rounds to the nearest raw).
 */
fun highAlarmRaw(scale: TempScale, shownC: Double): Int = Math.ceil(scale.celsiusToRaw(shownC)).toInt()

/** Raw low-alarm threshold for [shownC]: the largest raw whose reading is at or below it. */
fun lowAlarmRaw(scale: TempScale, shownC: Double): Int = Math.floor(scale.celsiusToRaw(shownC)).toInt()

/**
 * Whether a rerender (settings, tools, Δ pair, Freeze) takes a fresh snapshot. [live]: frames are arriving and drawn
 * (not frozen, streaming, the stream's first frame taken). [frameShown]: the stream's last frame-driven render showed a
 * picture, so the held frame is the latest one and is re-processed (the next frame takes over within 40 ms); a drag
 * then never smooths AutoRange twice on one frame. Otherwise a live rerender snapshots; a frozen or unplugged one
 * always re-processes the held frame.
 */
fun rerenderFresh(live: Boolean, frameShown: Boolean): Boolean = live && !frameShown

/**
 * Whether a render updates the panel readings: every [PANEL_INTERVAL_MS]; a rerender with no frames coming (frozen,
 * unplugged) at once, since nothing follows it.
 */
fun panelDue(forced: Boolean, live: Boolean, sinceLastMs: Long): Boolean =
    (forced && !live) || sinceLastMs >= PANEL_INTERVAL_MS
