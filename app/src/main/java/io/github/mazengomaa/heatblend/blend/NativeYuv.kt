package io.github.mazengomaa.heatblend.blend

import java.nio.ByteBuffer

/**
 * [YuvToArgb] in the native library: the same pixels, read straight from the camera image's planes,
 * so there are no plane copies. Blend's conversion was the app's largest single cost in Kotlin.
 */
object NativeYuv {
    /** False where the native library is not there (JVM tests): [convert] then always returns false. */
    val available: Boolean = try {
        System.loadLibrary("heatblend")
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * Converts into [out] and returns true; false (nothing written) when the library is missing, a buffer is not direct
     * or one is too short for the sizes given. The caller then uses [YuvToArgb]. Reads from each buffer's start,
     * whatever its position.
     */
    fun convert(
        y: ByteBuffer, yRow: Int, u: ByteBuffer, v: ByteBuffer, uvRow: Int, uvPixel: Int, width: Int, height: Int, out: IntArray,
    ): Boolean {
        if (!available || !y.isDirect || !u.isDirect || !v.isDirect) return false
        return nativeConvert(y, yRow, u, v, uvRow, uvPixel, width, height, out)
    }

    private external fun nativeConvert(
        y: ByteBuffer, yRow: Int, u: ByteBuffer, v: ByteBuffer, uvRow: Int, uvPixel: Int, width: Int, height: Int, out: IntArray,
    ): Boolean
}
