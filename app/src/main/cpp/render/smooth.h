#pragma once

#include <cstdint>

namespace render {

// Smooth picture: Catmull-Rom upscale of a w x h raw frame by k into out ((w*k) x (h*k), row-major), clamped to the
// min / max of the 2 x 2 source cell. A line-for-line port of core/Smooth.kt (Smoother.run): bit-exact to it, so keep
// float where Kotlin has Float, the same operation order, and build without FMA contraction or fast-math.
// Values are unsigned 16-bit raw readings stored in int16_t. k in 1..8 (anything else writes nothing, returns false).
bool smooth_upscale(const int16_t* src, int w, int h, int k, int16_t* out);

// Java Math.round(float) (round half up, also for negatives). Exposed for the host test.
int round_half_up(float x);

}  // namespace render
