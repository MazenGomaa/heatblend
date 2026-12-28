#pragma once
#include <atomic>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <shared_mutex>
#include <string>
#include <thread>
#include <vector>

#include "uvc/frame_assembler.h"

struct libusb_device_handle;
struct libusb_transfer;

namespace usb {

// Indices of the stats array (mirrored by NativeStats in Kotlin).
enum StatIndex {
    kPackets = 0, kBytes, kGood, kBad, kIsoCompleted, kIsoError, kIsoStall, kIsoOverflow,
    kIsoNoDevice, kResubmitFailed, kFramesDroppedRing, kStatCount
};

// One USB device on a file descriptor handed over by Android (libusb_wrap_sys_device). Not copyable.
// Thread-safe: open / startStream / stopStream / close are serialised by life_, stopStream is idempotent, and
// control / descriptors hold hmu_ shared while close / open take it exclusive, so the handle is never torn down
// under a running control transfer.
class Session {
public:
    Session();
    ~Session();

    std::string open(int fd);          // JSON
    std::string descriptors();         // JSON with raw device + configuration descriptors as hex
    int control(uint8_t requestType, uint8_t request, uint16_t value, uint16_t index,
                uint8_t* data, uint16_t length, unsigned timeoutMs);
    std::string startStream(int transfers, int packetsPerTransfer);  // JSON
    // >= 0: PTS of the frame copied into dst; -1 timeout; -2 device gone; -3 stopped.
    int64_t awaitFrame(uint8_t* dst, size_t capacity, int timeoutMs);
    void stats(int64_t* out, size_t n);
    void stopStream();
    void close();

    // Called from the libusb callback.
    void onTransfer(libusb_transfer* t);

private:
    void eventLoop();
    void publishFrame();
    void markGone();
    void stopStreamLocked();  // life_ held
    void closeLocked();       // life_ held

    std::mutex life_;
    std::shared_mutex hmu_;
    libusb_device_handle* h_ = nullptr;
    bool inited_ = false;
    bool claimed_[2] = {false, false};

    std::vector<libusb_transfer*> transfers_;
    std::vector<std::vector<uint8_t>> bufs_;
    // Transfers that were still in flight when stopStream gave up waiting. Never freed: libusb may still touch them.
    std::vector<libusb_transfer*> leakedTransfers_;
    std::vector<std::vector<std::vector<uint8_t>>> leakedBufs_;
    std::thread eventThread_;
    std::atomic<bool> eventStop_{false};
    std::atomic<bool> stopping_{false};
    std::atomic<bool> gone_{false};
    std::atomic<bool> streaming_{false};
    std::atomic<int> inflight_{0};

    uvc::FrameAssembler assembler_;

    static constexpr int kRing = 3;
    std::mutex mu_;
    std::condition_variable cv_;
    std::vector<uint8_t> ring_[kRing];
    uint32_t ringPts_[kRing] = {0, 0, 0};
    uint64_t latestSeq_ = 0;
    uint64_t deliveredSeq_ = 0;

    std::atomic<int64_t> stats_[kStatCount];
};

}  // namespace usb
