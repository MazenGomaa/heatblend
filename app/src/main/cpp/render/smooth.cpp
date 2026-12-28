#include "render/smooth.h"

#include <cmath>
#include <vector>

namespace render {
namespace {

struct Axis {
    std::vector<int> idx;    // n*k * 4 source taps
    std::vector<float> w;    // n*k * 4 weights
    std::vector<int> c0;     // cell top-left per output
};

// Port of Smoother.taps (Kotlin): s is a double, t and the weights are floats.
Axis makeAxis(int n, int k) {
    Axis a;
    const int outN = n * k;
    a.idx.resize(static_cast<size_t>(outN) * 4);
    a.w.resize(static_cast<size_t>(outN) * 4);
    a.c0.resize(outN);
    for (int o = 0; o < outN; ++o) {
        const double s = (o + 0.5) / k - 0.5;
        const int f = static_cast<int>(std::floor(s));
        const float t = static_cast<float>(s - f);
        const float t2 = t * t;
        const float t3 = t2 * t;
        const int b = o * 4;
        a.w[b] = (-t3 + 2.0f * t2 - t) / 2.0f;
        a.w[b + 1] = (3.0f * t3 - 5.0f * t2 + 2.0f) / 2.0f;
        a.w[b + 2] = (-3.0f * t3 + 4.0f * t2 + t) / 2.0f;
        a.w[b + 3] = (t3 - t2) / 2.0f;
        for (int j = 0; j < 4; ++j) {
            int v = f - 1 + j;
            a.idx[b + j] = v < 0 ? 0 : (v > n - 1 ? n - 1 : v);
        }
        a.c0[o] = f < 0 ? 0 : (f > n - 1 ? n - 1 : f);
    }
    return a;
}

// Tables and scratch for one (w, h, k), kept per thread so a frame allocates nothing after the first.
struct Cache {
    int w = 0, h = 0, k = 0;
    Axis ax, ay;
    std::vector<float> tmp;
    std::vector<int> lo, hi;
};


}  // namespace

// Java Math.round(float): the add is done in double, where it is exact for any float (a float add would round 0.49999997f up to 1).
int round_half_up(float x) { return static_cast<int>(std::floor(static_cast<double>(x) + 0.5)); }

bool smooth_upscale(const int16_t* src, int w, int h, int k, int16_t* out) {
    if (src == nullptr || out == nullptr || w <= 0 || h <= 0 || k < 1 || k > 8) return false;
    thread_local Cache c;
    if (c.w != w || c.h != h || c.k != k) {
        c.w = w; c.h = h; c.k = k;
        c.ax = makeAxis(w, k);
        c.ay = makeAxis(h, k);
        c.tmp.assign(static_cast<size_t>(w) * k * h, 0.0f);
        c.lo.assign(static_cast<size_t>(w) * h, 0);
        c.hi.assign(static_cast<size_t>(w) * h, 0);
    }
    const int outW = w * k;
    const int outH = h * k;
    auto px = [&](int i) { return static_cast<int>(static_cast<uint16_t>(src[i])); };

    for (int y = 0; y < h; ++y) {
        const int r0 = y * w;
        const int r1 = (y + 1 < h ? y + 1 : y) * w;
        for (int x = 0; x < w; ++x) {
            const int xb = x + 1 < w ? x + 1 : x;
            const int a = px(r0 + x), b = px(r0 + xb), cc = px(r1 + x), d = px(r1 + xb);
            const int ab = a < b ? a : b, cd = cc < d ? cc : d;
            const int AB = a > b ? a : b, CD = cc > d ? cc : d;
            c.lo[r0 + x] = ab < cd ? ab : cd;
            c.hi[r0 + x] = AB > CD ? AB : CD;
        }
    }
    for (int y = 0; y < h; ++y) {
        const int row = y * w;
        const int trow = y * outW;
        for (int ox = 0; ox < outW; ++ox) {
            const int b = ox * 4;
            c.tmp[trow + ox] = c.ax.w[b] * static_cast<float>(px(row + c.ax.idx[b])) +
                               c.ax.w[b + 1] * static_cast<float>(px(row + c.ax.idx[b + 1])) +
                               c.ax.w[b + 2] * static_cast<float>(px(row + c.ax.idx[b + 2])) +
                               c.ax.w[b + 3] * static_cast<float>(px(row + c.ax.idx[b + 3]));
        }
    }
    for (int oy = 0; oy < outH; ++oy) {
        const int b = oy * 4;
        const float* t0 = &c.tmp[static_cast<size_t>(c.ay.idx[b]) * outW];
        const float* t1 = &c.tmp[static_cast<size_t>(c.ay.idx[b + 1]) * outW];
        const float* t2 = &c.tmp[static_cast<size_t>(c.ay.idx[b + 2]) * outW];
        const float* t3 = &c.tmp[static_cast<size_t>(c.ay.idx[b + 3]) * outW];
        const float w0 = c.ay.w[b], w1 = c.ay.w[b + 1], w2 = c.ay.w[b + 2], w3 = c.ay.w[b + 3];
        const int cRow = c.ay.c0[oy] * w;
        const int orow = oy * outW;
        for (int ox = 0; ox < outW; ++ox) {
            const int v = round_half_up(w0 * t0[ox] + w1 * t1[ox] + w2 * t2[ox] + w3 * t3[ox]);
            const int cell = cRow + c.ax.c0[ox];
            const int lo = c.lo[cell], hi = c.hi[cell];
            out[orow + ox] = static_cast<int16_t>(v < lo ? lo : (v > hi ? hi : v));
        }
    }
    return true;
}

}  // namespace render
