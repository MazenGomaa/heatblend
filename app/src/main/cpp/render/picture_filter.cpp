#include "render/picture_filter.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace render {
namespace {

constexpr float kPatternLimit = 10.0f, kEdge = 4.0f, kKeepLimit = 5.0f, kBoostLimit = 40.0f;
constexpr float kQ0 = 0.270682149f, kQ1 = 0.216745321f, kQ2 = 0.111280758f, kQ3 = 0.0366328454f;
constexpr float kS1 = 0.706648278f, kS2 = 0.249352209f;

// Scratch, kept per thread so a frame allocates nothing after the first.
struct Buffers {
    std::vector<float> v, g, m, h, pad, padM, row;
    void size(int w, int hh) {
        const size_t n = static_cast<size_t>(w) * hh;
        if (v.size() == n && row.size() == static_cast<size_t>(w)) return;
        for (auto* b : {&v, &g, &m, &h}) b->assign(n, 0.0f);
        pad.assign(w + 6, 0.0f);
        padM.assign(w + 4, 0.0f);
        row.assign(w, 0.0f);
    }
};

inline float clampf(float x, float lo, float hi) {
    const float a = x > lo ? x : lo;
    return a < hi ? a : hi;
}

inline float weight(float d, float r) {
    const float a = 1.0f - d * d * r;
    const float b = a > 0.0f ? a : 0.0f;
    return b * b;
}

// PictureFilter.five for a whole row: v and m point at the five neighbours' rows (or the same row, shifted).
void five(const float* const v[5], const float* const m[5], float r, int w, float* __restrict o) {
    const float *v0 = v[0], *v1 = v[1], *v2 = v[2], *v3 = v[3], *v4 = v[4];
    const float *m0 = m[0], *m1 = m[1], *m2 = m[2], *m3 = m[3], *m4 = m[4];
    for (int x = 0; x < w; ++x) {
        const float w0 = weight(m0[x] - m2[x], r) * kS2;
        const float w1 = weight(m1[x] - m2[x], r) * kS1;
        const float w3 = weight(m3[x] - m2[x], r) * kS1;
        const float w4 = weight(m4[x] - m2[x], r) * kS2;
        o[x] = (v2[x] + w0 * v0[x] + w1 * v1[x] + w3 * v3[x] + w4 * v4[x]) / (1.0f + w0 + w1 + w3 + w4);
    }
}

void extend2(float* p, int w) {
    p[0] = p[1] = p[2];
    p[w + 2] = p[w + 3] = p[w + 1];
}

void removeNoise(Buffers& b, int w, int h, float k) {
    float* pad = b.pad.data();
    float* padM = b.padM.data();
    const float limit = kPatternLimit * k;
    for (int y = 0; y < h; ++y) {
        const float* v = &b.v[static_cast<size_t>(y) * w];
        float* __restrict g = &b.g[static_cast<size_t>(y) * w];
        for (int x = 0; x < w; ++x) {
            const float a = v[x > 0 ? x - 1 : 0], c = v[x + 1 < w ? x + 1 : w - 1];
            const float d = clampf((v[x] * 2.0f - a - c) * 0.25f, -limit, limit);
            pad[x + 3] = (x & 1) ? -d : d;
        }
        for (int i = 1; i <= 3; ++i) {
            pad[3 - i] = pad[3 + i];
            pad[w + 2 + i] = pad[w + 2 - i];
        }
        for (int x = 0; x < w; ++x) {
            const float* c = pad + x + 3;
            const float a = kQ0 * c[0] + kQ1 * (c[-1] + c[1]) + kQ2 * (c[-2] + c[2]) + kQ3 * (c[-3] + c[3]);
            g[x] = v[x] - ((x & 1) ? -a : a);
        }
    }
    auto row = [&](std::vector<float>& a, int y) { return &a[static_cast<size_t>(std::clamp(y, 0, h - 1)) * w]; };
    for (int y = 0; y < h; ++y) {
        const float *a = row(b.g, y - 1), *c = row(b.g, y), *d = row(b.g, y + 1);
        float* __restrict m = row(b.m, y);
        for (int x = 0; x < w; ++x) pad[x + 1] = a[x] + c[x] + d[x];
        pad[0] = pad[1];
        pad[w + 1] = pad[w];
        for (int x = 0; x < w; ++x) m[x] = (pad[x] + pad[x + 1] + pad[x + 2]) / 9.0f;
    }
    const float r = 1.0f / (5.0f * (kEdge * k) * (kEdge * k));
    for (int y = 0; y < h; ++y) {
        std::copy_n(row(b.g, y), w, pad + 2);
        std::copy_n(row(b.m, y), w, padM + 2);
        extend2(pad, w);
        extend2(padM, w);
        const float* v[5] = {pad, pad + 1, pad + 2, pad + 3, pad + 4};
        const float* m[5] = {padM, padM + 1, padM + 2, padM + 3, padM + 4};
        five(v, m, r, w, row(b.h, y));
    }
    const float t = kKeepLimit * k;
    for (int y = 0; y < h; ++y) {
        const float* v[5] = {row(b.h, y - 2), row(b.h, y - 1), row(b.h, y), row(b.h, y + 1), row(b.h, y + 2)};
        const float* m[5] = {row(b.m, y - 2), row(b.m, y - 1), row(b.m, y), row(b.m, y + 1), row(b.m, y + 2)};
        five(v, m, r, w, b.row.data());
        const float* g = row(b.g, y);
        const float* s = b.row.data();
        float* __restrict o = row(b.v, y);
        for (int x = 0; x < w; ++x) {
            const float rest = g[x] - s[x];
            o[x] = g[x] - rest * clampf(2.0f - std::fabs(rest) / t, 0.0f, 1.0f);
        }
    }
}

void boost(Buffers& b, int w, int h, float k) {
    float* pad = b.pad.data();
    const float limit = kBoostLimit * k;
    auto row = [&](int y) { return &b.v[static_cast<size_t>(std::clamp(y, 0, h - 1)) * w]; };
    for (int y = 0; y < h; ++y) {
        const float *a = row(y - 2), *c = row(y - 1), *v = row(y), *d = row(y + 1), *e = row(y + 2);
        for (int x = 0; x < w; ++x) pad[x + 2] = a[x] + c[x] + v[x] + d[x] + e[x];
        extend2(pad, w);
        float* __restrict o = &b.g[static_cast<size_t>(y) * w];
        for (int x = 0; x < w; ++x) {
            const float mean = (pad[x] + pad[x + 1] + pad[x + 2] + pad[x + 3] + pad[x + 4]) / 25.0f;
            o[x] = v[x] + clampf(v[x] - mean, -limit, limit);
        }
    }
    b.v.swap(b.g);
}

}  // namespace

bool picture_filter(const int16_t* src, int w, int h, float k, bool noise, bool detail, int16_t* out) {
    if (src == nullptr || out == nullptr || w < 4 || h < 4) return false;
    thread_local Buffers b;
    b.size(w, h);
    const int n = w * h;
    for (int i = 0; i < n; ++i) b.v[i] = static_cast<float>(static_cast<uint16_t>(src[i]));
    if (noise) removeNoise(b, w, h, k);
    if (detail) boost(b, w, h, k);
    const float* v = b.v.data();
    for (int i = 0; i < n; ++i) out[i] = static_cast<int16_t>(static_cast<int>(clampf(v[i], 0.0f, 65535.0f) + 0.5f));
    return true;
}

}  // namespace render
