#pragma once

#include <cstdint>

namespace blend {

// YUV_420_888 to ARGB, full-range BT.601, integer maths: the same numbers as YuvToArgb.kt, pixel for pixel
// (pinned by the same hashes in YuvToArgbTest.kt and native-tests).
// y: yRow bytes per row. u, v: half resolution, uvRow bytes per row, uvPixel bytes between samples (1 planar,
// 2 interleaved). Writes width x height opaque pixels (0xAARRGGBB) into out, stride width.
void yuv_to_argb(const uint8_t* y, int yRow, const uint8_t* u, const uint8_t* v, int uvRow, int uvPixel, int width,
                 int height, uint32_t* out);

// Bytes the conversion reads from the y plane and from each chroma plane; 0 for a size it cannot convert.
int64_t yuv_y_bytes(int yRow, int width, int height);
int64_t yuv_uv_bytes(int uvRow, int uvPixel, int width, int height);

}  // namespace blend
