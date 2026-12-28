#pragma once
#include <array>
#include <cstdint>

namespace uvc {

constexpr uint32_t kFrameIntervalNs100 = 400000;  // 25 fps, the only rate offered

struct Probe {
    uint16_t bmHint;
    uint8_t format;
    uint8_t frame;
    uint32_t interval;
    uint32_t maxFrame;
    uint32_t maxPayload;
};

// 26-byte UVC 1.0 probe/commit block. bmHint = 1 (keep frame interval), format 1 (YUY2).
std::array<uint8_t, 26> buildProbe(uint8_t frameIndex = 2);

Probe parseProbe(const uint8_t* b);

// Smallest alt setting whose per-microframe payload carries maxPayload; -1 if none does.
int altForPayload(uint32_t maxPayload);

}  // namespace uvc
