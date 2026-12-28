package io.github.mazengomaa.heatblend.blend

import io.github.mazengomaa.heatblend.core.BlendAlignment

/** Thermal: thermal only. Mix: the photo under the thermal picture at [BlendSettings.opacity]. Photo: the photo with the thermal markers and tools. PiP: thermal with a photo inset. */
enum class BlendMode { Thermal, Mix, Photo, PiP }

/**
 * The Blend panel's choices. [alignment] null = the default from the fields of view (BlendGeometry.defaultScale) and
 * the lens baseline; [syncMs] = how much later the thermal picture is than the phone's; [thermalBelow] = the side of
 * the default's offset (the thermal camera below the phone's lenses); [pipCorner] 0..3 = top-left, top-right, bottom-right, bottom-left.
 */
data class BlendSettings(
    val mode: BlendMode = BlendMode.Thermal,
    val opacity: Double = 0.5,
    val syncMs: Int = DEFAULT_SYNC_MS,
    val alignment: BlendAlignment? = null,
    val thermalBelow: Boolean = true,
    val pipCorner: Int = 3,
) {
    companion object {
        const val DEFAULT_SYNC_MS = 90
        const val MIN_SYNC_MS = -300
        const val MAX_SYNC_MS = 300
        /** Lens baseline: thermal camera on the USB port to the phone's main lens, along the long axis (Builder's call). */
        const val BASELINE_M = 0.15
    }
}
