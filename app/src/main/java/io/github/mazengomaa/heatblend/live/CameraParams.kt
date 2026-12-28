package io.github.mazengomaa.heatblend.live

/**
 * The settings the camera computes its readings with. They belong to the frame: a held picture (Freeze, unplugged) was
 * measured with the values of its own time, whatever the settings say now.
 */
data class CameraParams(val emissivity: Double, val distanceM: Double, val ambientC: Double, val materialName: String?) {
    constructor(s: LiveSettings) : this(s.emissivity, s.distanceM, s.ambientC, s.materialName)

    /** [s] with these values ([s] itself when it has them already). */
    fun on(s: LiveSettings): LiveSettings =
        if (this == CameraParams(s)) s
        else s.copy(emissivity = emissivity, distanceM = distanceM, ambientC = ambientC, materialName = materialName)
}
