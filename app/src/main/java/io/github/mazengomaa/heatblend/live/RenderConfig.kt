package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.TempScale

/**
 * Everything the renderer needs besides the frame. Read once per render; treat it as immutable.
 * [alarmHighRaw] / [alarmLowRaw] are raw thresholds (also the isotherm), made by the caller with
 * `scale.celsiusToRaw` (or `scale.shownToRaw` for a value in the display unit); null = off.
 * [flatOffsets] is a per-pixel raw offset (W * H) subtracted before every reading (null: none);
 * [flattenB] is the flatten b those offsets came from (for capture metadata; null with no offsets).
 */
data class RenderConfig(
    val palette: PaletteId = PaletteId.IRON,
    val rangeMode: RangeMode = RangeMode.Auto,
    val scale: TempScale,
    val alarmHighRaw: Int? = null,
    val alarmLowRaw: Int? = null,
    val flatOffsets: IntArray? = null,
    val flattenB: Double? = null,
    val tools: List<MeasureTool> = emptyList(),
    /** Difference mode (Extras): the reference and range; null = off. */
    val diff: DiffConfig? = null,
    /** Smooth picture: 1 (off), 2 or 4 output pixels per sensor pixel for the screen and photos (display only). */
    val smoothing: Int = 1,
    /** Noise filter and Detail boost ([io.github.mazengomaa.heatblend.core.PictureFilter]): the picture only, never a reading. */
    val noiseFilter: Boolean = false,
    val detailBoost: Boolean = false,
)
