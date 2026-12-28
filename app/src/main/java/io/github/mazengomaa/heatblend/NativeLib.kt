package io.github.mazengomaa.heatblend

object NativeLib {
    /** False where the native library is not there (JVM tests). */
    val loaded: Boolean = try {
        System.loadLibrary("heatblend")
        true
    } catch (_: Throwable) {
        false
    }

    external fun nativeVersion(): String

    /** Smooth upscale (maths of [io.github.mazengomaa.heatblend.core.Smoother]): [src] is W x H, [out] is (W x k) x (H x k). False if refused. */
    external fun nativeSmooth(src: ShortArray, k: Int, out: ShortArray): Boolean

    /** Noise filter / Detail boost (maths of [io.github.mazengomaa.heatblend.core.PictureFilter]): both arrays W x H. False if refused. */
    external fun nativePictureFilter(src: ShortArray, k: Float, noise: Boolean, detail: Boolean, out: ShortArray): Boolean
}
