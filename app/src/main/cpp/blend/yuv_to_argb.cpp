#include "blend/yuv_to_argb.h"

namespace blend {

namespace {
// clamp(x shr 10) of the Kotlin code: a negative x stays negative after the shift (0), 256 << 10 and above is 255.
// Written on the unshifted value, so it never shifts a negative number.
inline uint32_t ch(int32_t x) { return x < 0 ? 0u : (x >= (256 << 10) ? 255u : static_cast<uint32_t>(x >> 10)); }
}  // namespace

int64_t yuv_y_bytes(int yRow, int width, int height) {
    if (width <= 0 || height <= 0 || yRow < width) return 0;
    return static_cast<int64_t>(height - 1) * yRow + width;
}

int64_t yuv_uv_bytes(int uvRow, int uvPixel, int width, int height) {
    if (width <= 0 || height <= 0 || uvPixel < 1 || uvRow < 0) return 0;
    const int64_t cw = (width + 1) / 2, ch = (height + 1) / 2;
    if (ch > 1 && uvRow < (cw - 1) * uvPixel + 1) return 0;
    return (ch - 1) * uvRow + (cw - 1) * uvPixel + 1;
}

void yuv_to_argb(const uint8_t* y, int yRow, const uint8_t* u, const uint8_t* v, int uvRow, int uvPixel, int width,
                 int height, uint32_t* out) {
    for (int row = 0; row < height; row += 2) {
        const int rows = row + 1 < height ? 2 : 1;
        const uint8_t* uLine = u + static_cast<int64_t>(row >> 1) * uvRow;
        const uint8_t* vLine = v + static_cast<int64_t>(row >> 1) * uvRow;
        const uint8_t* y0 = y + static_cast<int64_t>(row) * yRow;
        const uint8_t* y1 = y0 + yRow;
        uint32_t* o0 = out + static_cast<int64_t>(row) * width;
        uint32_t* o1 = o0 + width;
        for (int col = 0; col < width; col += 2) {
            const int ci = (col >> 1) * uvPixel;
            const int32_t cb = static_cast<int32_t>(uLine[ci]) - 128;
            const int32_t cr = static_cast<int32_t>(vLine[ci]) - 128;
            // 1.402, 0.344136, 0.714136, 1.772 in 1/1024 steps, rounded
            const int32_t rd = 1436 * cr + 512;
            const int32_t gd = -352 * cb - 731 * cr + 512;
            const int32_t bd = 1815 * cb + 512;
            const int cols = col + 1 < width ? 2 : 1;
            for (int dx = 0; dx < cols; ++dx) {
                const int32_t a = static_cast<int32_t>(y0[col + dx]) << 10;
                o0[col + dx] = 0xFF000000u | (ch(a + rd) << 16) | (ch(a + gd) << 8) | ch(a + bd);
                if (rows == 2) {
                    const int32_t b = static_cast<int32_t>(y1[col + dx]) << 10;
                    o1[col + dx] = 0xFF000000u | (ch(b + rd) << 16) | (ch(b + gd) << 8) | ch(b + bd);
                }
            }
        }
    }
}

}  // namespace blend
