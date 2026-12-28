#include "uvc/uvc_probe.h"

namespace uvc {

namespace {
void put16(uint8_t* p, uint16_t v) {
    p[0] = static_cast<uint8_t>(v);
    p[1] = static_cast<uint8_t>(v >> 8);
}
void put32(uint8_t* p, uint32_t v) {
    for (int i = 0; i < 4; ++i) p[i] = static_cast<uint8_t>(v >> (8 * i));
}
uint16_t get16(const uint8_t* p) { return static_cast<uint16_t>(p[0] | (p[1] << 8)); }
uint32_t get32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}
}  // namespace

std::array<uint8_t, 26> buildProbe(uint8_t frameIndex) {
    std::array<uint8_t, 26> b{};
    put16(&b[0], 0x0001);
    b[2] = 1;
    b[3] = frameIndex;
    put32(&b[4], kFrameIntervalNs100);
    return b;
}

Probe parseProbe(const uint8_t* b) {
    Probe p{};
    p.bmHint = get16(b);
    p.format = b[2];
    p.frame = b[3];
    p.interval = get32(b + 4);
    p.maxFrame = get32(b + 18);
    p.maxPayload = get32(b + 22);
    return p;
}

int altForPayload(uint32_t maxPayload) {
    static const uint32_t kAltBytes[] = {128, 512, 1024, 1536, 2048, 2688, 3072};  // alt 1..7
    for (int i = 0; i < 7; ++i)
        if (kAltBytes[i] >= maxPayload) return i + 1;
    return -1;
}

}  // namespace uvc
