package io.github.mazengomaa.heatblend.blend

/** When the phone camera runs: a blend mode, the CAMERA permission, and the Live or Align screen in front, or a video recording. */
object PhoneCamRule {
    fun shouldRun(mode: BlendMode, visible: Boolean, recording: Boolean, permission: Boolean): Boolean =
        mode != BlendMode.Thermal && permission && (visible || recording)
}
