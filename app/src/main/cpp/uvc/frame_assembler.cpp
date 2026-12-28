#include "uvc/frame_assembler.h"

#include <algorithm>
#include <cstring>
#include <utility>

namespace uvc {

namespace {
constexpr uint8_t kFid = 0x01, kEof = 0x02, kPts = 0x04;
}

FrameAssembler::FrameAssembler(size_t expected)
    : expected_(expected), a_(expected), b_(expected), cur_(&a_), done_(&b_) {}

void FrameAssembler::reset() {
    cur_ = &a_;
    done_ = &b_;
    fill_ = 0;
    overflow_ = false;
    fid_ = -1;
    pts_ = donePts_ = 0;
    good = bad = 0;
}

bool FrameAssembler::feed(const uint8_t* p, size_t n) {
    if (p == nullptr || n < 2) return false;
    const uint8_t hle = p[0], bfh = p[1];
    if (hle < 2 || hle > n) return false;
    if ((bfh & kPts) && hle >= 6) {
        pts_ = static_cast<uint32_t>(p[2]) | (static_cast<uint32_t>(p[3]) << 8) |
               (static_cast<uint32_t>(p[4]) << 16) | (static_cast<uint32_t>(p[5]) << 24);
    }
    bool ready = false;
    const int fid = bfh & kFid;
    if (fid_ >= 0 && fid != fid_ && fill_ > 0) ready = finish();  // FID toggled without EOF
    fid_ = fid;
    const size_t len = n - hle;
    if (!overflow_) {
        if (fill_ + len > expected_) {
            overflow_ = true;
        } else {
            std::memcpy(cur_->data() + fill_, p + hle, len);
            fill_ += len;
        }
    }
    if (bfh & kEof) ready = finish() || ready;
    return ready;
}

bool FrameAssembler::finish() {
    bool ok = !overflow_ && fill_ == expected_;
    if (ok) {
        ++good;
        std::swap(cur_, done_);
        donePts_ = pts_;
    } else {
        ++bad;  // host dropped packets: discard, never patch
    }
    fill_ = 0;
    overflow_ = false;
    return ok;
}

}  // namespace uvc
