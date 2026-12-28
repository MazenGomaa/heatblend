#pragma once
#include <cstddef>
#include <cstdint>
#include <vector>

namespace uvc {

constexpr size_t kCombinedFrameBytes = 196608;  // 256x384 YUYV: image half + raw thermal half

// Reassembles frames from UVC payloads (one iso packet = one payload, possibly empty).
// Header: HLE (12 on this device), BFH flags, PTS (4 B), SCR (6 B). End of frame = EOF bit or FID toggle.
// Only frames of exactly `expected` bytes are emitted; short or oversized ones are counted and dropped.
// The ERR bit is set on normal packets on this device and is ignored. No allocation after construction.
class FrameAssembler {
public:
    explicit FrameAssembler(size_t expected = kCombinedFrameBytes);
    FrameAssembler(const FrameAssembler&) = delete;             // cur_/done_ point into this object
    FrameAssembler& operator=(const FrameAssembler&) = delete;

    // Drops any partial frame and zeroes the counters; keeps the buffers.
    void reset();

    // Returns true when a complete frame is ready (frame() / pts() are then valid until the next true).
    bool feed(const uint8_t* packet, size_t n);

    const uint8_t* frame() const { return done_->data(); }
    uint32_t pts() const { return donePts_; }

    uint64_t good = 0;
    uint64_t bad = 0;

private:
    bool finish();

    size_t expected_;
    std::vector<uint8_t> a_, b_;
    std::vector<uint8_t>* cur_;
    std::vector<uint8_t>* done_;
    size_t fill_ = 0;
    bool overflow_ = false;
    int fid_ = -1;
    uint32_t pts_ = 0;
    uint32_t donePts_ = 0;
};

}  // namespace uvc
