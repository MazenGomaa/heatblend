#pragma once

#include <cstdint>

namespace render {

// Noise filter and Detail boost of a w x h raw frame (unsigned 16-bit values stored in int16_t), display only. A port of
// core/PictureFilter.kt (what it does is described there), bit-exact to it: keep float, the same operation order, and
// build without FMA contraction or fast-math. k: the factor on every limit. False (nothing written) if w or h < 4.
bool picture_filter(const int16_t* src, int w, int h, float k, bool noise, bool detail, int16_t* out);

}  // namespace render
