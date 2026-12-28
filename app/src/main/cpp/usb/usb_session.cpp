#include "usb/usb_session.h"

#include <android/log.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <mutex>

#include "libusb.h"
#include "uvc/uvc_probe.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "heatblend-usb", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "heatblend-usb", __VA_ARGS__)

namespace usb {

namespace {

constexpr uint8_t kVideoEndpoint = 0x81;
constexpr int kVideoInterface = 1;
constexpr unsigned kCtrlTimeoutMs = 1000;
constexpr int kMinTransfers = 8;  // about 32 ms of video

std::string jsonError(const char* what, int rc) {
    char b[256];
    std::snprintf(b, sizeof b, "{\"ok\":false,\"error\":\"%s: %s (%d)\"}", what, libusb_error_name(rc), rc);
    return b;
}

std::string toHex(const uint8_t* p, size_t n) {
    static const char* d = "0123456789abcdef";
    std::string s;
    s.reserve(n * 2);
    for (size_t i = 0; i < n; ++i) {
        s += d[p[i] >> 4];
        s += d[p[i] & 15];
    }
    return s;
}

// Last libusb log lines (kernel errno for failed submits shows up here, libusb only returns a coarse code).
std::mutex g_logMu;
std::string g_lastLibusbLog;

void LIBUSB_CALL libusbLog(libusb_context*, enum libusb_log_level, const char* str) {
    std::string m = str ? str : "";
    while (!m.empty() && (m.back() == '\n' || m.back() == '\r')) m.pop_back();
    for (auto& c : m)
        if (c == '"' || c == '\\' || static_cast<unsigned char>(c) < 32) c = ' ';
    LOGE("libusb: %s", m.c_str());
    std::lock_guard<std::mutex> g(g_logMu);
    if (!g_lastLibusbLog.empty()) g_lastLibusbLog += " | ";
    g_lastLibusbLog += m;
    if (g_lastLibusbLog.size() > 300) g_lastLibusbLog.erase(0, g_lastLibusbLog.size() - 300);
}

std::string takeLibusbLog() {
    std::lock_guard<std::mutex> g(g_logMu);
    std::string m;
    m.swap(g_lastLibusbLog);
    return m;
}

void LIBUSB_CALL transferCallback(libusb_transfer* t) {
    static_cast<Session*>(t->user_data)->onTransfer(t);
}

}  // namespace

Session::Session() : assembler_(uvc::kCombinedFrameBytes) {
    for (auto& r : ring_) r.assign(uvc::kCombinedFrameBytes, 0);
    for (auto& s : stats_) s.store(0);
}

Session::~Session() { close(); }

std::string Session::open(int fd) {
    std::lock_guard<std::mutex> life(life_);
    closeLocked();
    gone_ = false;
    for (auto& s : stats_) s.store(0);
    latestSeq_ = deliveredSeq_ = 0;

    // Android hands us an already-open fd: no device enumeration.
    libusb_set_option(nullptr, LIBUSB_OPTION_NO_DEVICE_DISCOVERY);
    libusb_set_option(nullptr, LIBUSB_OPTION_LOG_CB, libusbLog, LIBUSB_LOG_CB_GLOBAL);
    libusb_set_option(nullptr, LIBUSB_OPTION_LOG_LEVEL, LIBUSB_LOG_LEVEL_WARNING);
    int r = libusb_init(nullptr);
    if (r < 0) return jsonError("libusb_init", r);
    inited_ = true;
    libusb_device_handle* wrapped = nullptr;
    r = libusb_wrap_sys_device(nullptr, static_cast<intptr_t>(fd), &wrapped);
    if (r < 0) {
        std::string e = jsonError("libusb_wrap_sys_device", r);
        closeLocked();
        return e;
    }
    {
        std::unique_lock<std::shared_mutex> w(hmu_);
        h_ = wrapped;
    }

    int kernelActive[2] = {-1, -1};
    for (int i = 0; i < 2; ++i) {
        kernelActive[i] = libusb_kernel_driver_active(h_, i);
        if (kernelActive[i] == 1) {
            int d = libusb_detach_kernel_driver(h_, i);
            LOGI("detach kernel driver if%d -> %s", i, libusb_error_name(d));
        }
        int c = libusb_claim_interface(h_, i);
        if (c < 0) {
            char what[48];
            std::snprintf(what, sizeof what, "claim_interface(%d)", i);
            std::string e = jsonError(what, c);
            closeLocked();
            return e;
        }
        claimed_[i] = true;
    }
    char b[200];
    std::snprintf(b, sizeof b,
                  "{\"ok\":true,\"kernelDriverWasActive\":[%d,%d],\"claimed\":[true,true]}",
                  kernelActive[0], kernelActive[1]);
    return b;
}

std::string Session::descriptors() {
    std::shared_lock<std::shared_mutex> r_(hmu_);
    if (!h_) return "{\"ok\":false,\"error\":\"not open\"}";
    uint8_t dev[18] = {};
    int r = libusb_control_transfer(h_, 0x80, 0x06, 0x0100, 0, dev, sizeof dev, kCtrlTimeoutMs);
    if (r < 0) return jsonError("get device descriptor", r);
    uint8_t head[9] = {};
    r = libusb_control_transfer(h_, 0x80, 0x06, 0x0200, 0, head, sizeof head, kCtrlTimeoutMs);
    if (r < 0) return jsonError("get config descriptor header", r);
    uint16_t total = static_cast<uint16_t>(head[2] | (head[3] << 8));
    std::vector<uint8_t> cfg(total);
    r = libusb_control_transfer(h_, 0x80, 0x06, 0x0200, 0, cfg.data(), total, kCtrlTimeoutMs);
    if (r < 0) return jsonError("get config descriptor", r);
    return "{\"ok\":true,\"device\":\"" + toHex(dev, sizeof dev) + "\",\"config\":\"" +
           toHex(cfg.data(), static_cast<size_t>(r)) + "\"}";
}

int Session::control(uint8_t requestType, uint8_t request, uint16_t value, uint16_t index,
                     uint8_t* data, uint16_t length, unsigned timeoutMs) {
    std::shared_lock<std::shared_mutex> shared(hmu_);
    if (!h_) return LIBUSB_ERROR_NO_DEVICE;
    int r = libusb_control_transfer(h_, requestType, request, value, index, data, length, timeoutMs);
    if (r == LIBUSB_ERROR_NO_DEVICE) markGone();
    return r;
}

std::string Session::startStream(int transfers, int packetsPerTransfer) {
    std::lock_guard<std::mutex> life(life_);
    if (!h_) return "{\"ok\":false,\"error\":\"not open\"}";
    if (streaming_) return "{\"ok\":false,\"error\":\"already streaming\"}";
    transfers = std::max(1, transfers);
    packetsPerTransfer = std::max(1, packetsPerTransfer);

    int r = libusb_set_interface_alt_setting(h_, kVideoInterface, 0);
    if (r < 0) return jsonError("alt 0", r);

    // UVC probe / commit.
    auto probe = uvc::buildProbe(2);
    uint8_t reply[26] = {};
    int setProbe = libusb_control_transfer(h_, 0x21, 0x01, 0x0100, kVideoInterface, probe.data(), 26, kCtrlTimeoutMs);
    if (setProbe < 0) return jsonError("SET_CUR probe", setProbe);
    int getProbe = libusb_control_transfer(h_, 0xA1, 0x81, 0x0100, kVideoInterface, reply, 26, kCtrlTimeoutMs);
    if (getProbe < 0) return jsonError("GET_CUR probe", getProbe);
    uvc::Probe p = uvc::parseProbe(reply);
    int setCommit = libusb_control_transfer(h_, 0x21, 0x01, 0x0200, kVideoInterface, reply, 26, kCtrlTimeoutMs);
    if (setCommit < 0) return jsonError("SET_CUR commit", setCommit);

    int alt = uvc::altForPayload(p.maxPayload);
    if (alt < 0) {
        char b[160];
        std::snprintf(b, sizeof b, "{\"ok\":false,\"error\":\"no alt setting carries payload %u\"}", p.maxPayload);
        return b;
    }
    r = libusb_set_interface_alt_setting(h_, kVideoInterface, alt);
    if (r < 0) return jsonError("alt N", r);

    // Packet size of the video endpoint in the chosen alt setting (size x high-bandwidth multiplier).
    unsigned packetBytes = 0;
    libusb_config_descriptor* cfg = nullptr;
    if (libusb_get_active_config_descriptor(libusb_get_device(h_), &cfg) == 0) {
        for (int i = 0; i < cfg->bNumInterfaces; ++i) {
            const libusb_interface& intf = cfg->interface[i];
            for (int j = 0; j < intf.num_altsetting; ++j) {
                const libusb_interface_descriptor& as = intf.altsetting[j];
                if (as.bInterfaceNumber != kVideoInterface || as.bAlternateSetting != alt) continue;
                for (int k = 0; k < as.bNumEndpoints; ++k) {
                    if (as.endpoint[k].bEndpointAddress != kVideoEndpoint) continue;
                    unsigned w = as.endpoint[k].wMaxPacketSize;
                    packetBytes = (w & 0x7FF) * (((w >> 11) & 3) + 1);
                }
            }
        }
        libusb_free_config_descriptor(cfg);
    }
    if (packetBytes == 0) return "{\"ok\":false,\"error\":\"video endpoint not found in chosen alt setting\"}";

    assembler_.reset();
    {
        std::lock_guard<std::mutex> lk(mu_);
        deliveredSeq_ = latestSeq_;  // a frame nobody read before the last stop is not this stream's
    }
    stopping_ = false;
    eventStop_ = false;
    inflight_ = 0;
    transfers_.assign(static_cast<size_t>(transfers), nullptr);
    bufs_.assign(static_cast<size_t>(transfers), std::vector<uint8_t>(static_cast<size_t>(packetsPerTransfer) * packetBytes));
    streaming_ = true;
    eventThread_ = std::thread(&Session::eventLoop, this);

    int queued = transfers;
    for (int i = 0; i < transfers; ++i) {
        libusb_transfer* t = libusb_alloc_transfer(packetsPerTransfer);
        if (!t) {
            stopStreamLocked();
            return "{\"ok\":false,\"error\":\"libusb_alloc_transfer failed\"}";
        }
        libusb_fill_iso_transfer(t, h_, kVideoEndpoint, bufs_[static_cast<size_t>(i)].data(),
                                 static_cast<int>(bufs_[static_cast<size_t>(i)].size()), packetsPerTransfer,
                                 transferCallback, this, 0);
        libusb_set_iso_packet_lengths(t, packetBytes);
        transfers_[static_cast<size_t>(i)] = t;
        ++inflight_;
        int sr = libusb_submit_transfer(t);
        if (sr < 0 && i >= kMinTransfers && sr == LIBUSB_ERROR_IO) {
            // The Android 17 phone kernel refuses transfer #37 with ENOMEM (about 1.8 MB in flight). A shorter queue still streams.
            --inflight_;
            libusb_free_transfer(t);
            LOGE("iso queue limited to %d transfers: %s", i, takeLibusbLog().c_str());
            transfers_.resize(static_cast<size_t>(i));
            queued = i;
            break;
        }
        if (sr < 0) {
            --inflight_;
            stopStreamLocked();
            char eb[640];
            std::snprintf(eb, sizeof eb,
                          "{\"ok\":false,\"error\":\"submit iso transfer #%d: %s (%d); alt %d, %u B/packet x %d packets; libusb: %s\"}",
                          i, libusb_error_name(sr), sr, alt, packetBytes, packetsPerTransfer, takeLibusbLog().c_str());
            return eb;
        }
    }
    LOGI("stream started: alt %d, %u B/packet, %d x %d packets", alt, packetBytes, transfers, packetsPerTransfer);
    char b[320];
    std::snprintf(b, sizeof b,
                  "{\"ok\":true,\"alt\":%d,\"packetBytes\":%u,\"maxFrame\":%u,\"maxPayload\":%u,"
                  "\"transfers\":%d,\"queued\":%d,\"packets\":%d,\"setProbe\":%d,\"getProbe\":%d,\"setCommit\":%d}",
                  alt, packetBytes, p.maxFrame, p.maxPayload, transfers, queued, packetsPerTransfer, setProbe, getProbe,
                  setCommit);
    return b;
}

void Session::eventLoop() {
    while (!eventStop_) {
        timeval tv{0, 100000};
        int r = libusb_handle_events_timeout_completed(nullptr, &tv, nullptr);
        if (r == LIBUSB_ERROR_NO_DEVICE) {
            markGone();
        } else if (r < 0 && r != LIBUSB_ERROR_INTERRUPTED) {
            LOGE("handle_events: %s", libusb_error_name(r));
            usleep(10000);
        }
    }
}

void Session::onTransfer(libusb_transfer* t) {
    if (t->status == LIBUSB_TRANSFER_CANCELLED) {
        --inflight_;
        return;
    }
    switch (t->status) {
        case LIBUSB_TRANSFER_COMPLETED: ++stats_[kIsoCompleted]; break;
        case LIBUSB_TRANSFER_ERROR: ++stats_[kIsoError]; break;
        case LIBUSB_TRANSFER_STALL: ++stats_[kIsoStall]; break;
        case LIBUSB_TRANSFER_OVERFLOW: ++stats_[kIsoOverflow]; break;
        case LIBUSB_TRANSFER_NO_DEVICE:
            ++stats_[kIsoNoDevice];
            markGone();
            --inflight_;
            return;
        default: break;
    }
    for (int i = 0; i < t->num_iso_packets; ++i) {
        const libusb_iso_packet_descriptor& d = t->iso_packet_desc[i];
        switch (d.status) {
            case LIBUSB_TRANSFER_COMPLETED:
                if (d.actual_length > 0) {
                    ++stats_[kPackets];
                    stats_[kBytes] += d.actual_length;
                    if (assembler_.feed(libusb_get_iso_packet_buffer_simple(t, static_cast<unsigned>(i)), d.actual_length)) {
                        publishFrame();
                    }
                }
                break;
            case LIBUSB_TRANSFER_STALL: ++stats_[kIsoStall]; break;
            case LIBUSB_TRANSFER_OVERFLOW: ++stats_[kIsoOverflow]; break;
            case LIBUSB_TRANSFER_NO_DEVICE: ++stats_[kIsoNoDevice]; markGone(); break;
            default: ++stats_[kIsoError]; break;
        }
    }
    stats_[kGood].store(static_cast<int64_t>(assembler_.good));
    stats_[kBad].store(static_cast<int64_t>(assembler_.bad));

    if (stopping_ || gone_) {
        --inflight_;
        return;
    }
    int r = libusb_submit_transfer(t);
    if (r < 0) {
        ++stats_[kResubmitFailed];
        if (r == LIBUSB_ERROR_NO_DEVICE) markGone();
        --inflight_;
    }
}

void Session::publishFrame() {
    std::lock_guard<std::mutex> lk(mu_);
    size_t slot = static_cast<size_t>((latestSeq_ + 1) % kRing);
    std::memcpy(ring_[slot].data(), assembler_.frame(), uvc::kCombinedFrameBytes);
    ringPts_[slot] = assembler_.pts();
    ++latestSeq_;
    cv_.notify_all();
}

void Session::markGone() {
    if (!gone_.exchange(true)) LOGE("device gone");
    std::lock_guard<std::mutex> lk(mu_);
    cv_.notify_all();
}

int64_t Session::awaitFrame(uint8_t* dst, size_t capacity, int timeoutMs) {
    if (capacity < uvc::kCombinedFrameBytes) return -3;
    std::unique_lock<std::mutex> lk(mu_);
    cv_.wait_for(lk, std::chrono::milliseconds(timeoutMs),
                 [&] { return latestSeq_ > deliveredSeq_ || gone_ || !streaming_; });
    if (latestSeq_ > deliveredSeq_) {
        uint64_t behind = latestSeq_ - deliveredSeq_;
        if (behind > 1) stats_[kFramesDroppedRing] += static_cast<int64_t>(behind - 1);
        size_t slot = static_cast<size_t>(latestSeq_ % kRing);
        std::memcpy(dst, ring_[slot].data(), uvc::kCombinedFrameBytes);
        deliveredSeq_ = latestSeq_;
        return static_cast<int64_t>(ringPts_[slot]);
    }
    if (gone_) return -2;
    if (!streaming_) return -3;
    return -1;
}

void Session::stats(int64_t* out, size_t n) {
    for (size_t i = 0; i < n && i < kStatCount; ++i) out[i] = stats_[i].load();
}

void Session::stopStream() {
    std::lock_guard<std::mutex> life(life_);
    stopStreamLocked();
}

// Idempotent: the first caller to flip streaming_ does the teardown, anyone else returns at once.
void Session::stopStreamLocked() {
    if (!streaming_.exchange(false)) return;
    stopping_ = true;
    for (libusb_transfer* t : transfers_) {
        if (t) libusb_cancel_transfer(t);  // NOT_FOUND for an already-finished transfer is fine
    }
    for (int waited = 0; inflight_ > 0 && waited < 400; ++waited) usleep(5000);  // up to 2 s
    eventStop_ = true;
    if (eventThread_.joinable()) eventThread_.join();
    if (inflight_ > 0) {
        // libusb may still write into these; leaking them is safe, freeing them is not.
        LOGE("stopStream: %d transfer(s) still in flight, leaking them", inflight_.load());
        leakedTransfers_.insert(leakedTransfers_.end(), transfers_.begin(), transfers_.end());
        leakedBufs_.push_back(std::move(bufs_));
    } else {
        for (libusb_transfer* t : transfers_) {
            if (t) libusb_free_transfer(t);
        }
    }
    transfers_.clear();
    bufs_.clear();
    if (!gone_ && h_) libusb_set_interface_alt_setting(h_, kVideoInterface, 0);
    std::lock_guard<std::mutex> lk(mu_);
    cv_.notify_all();
}

void Session::close() {
    std::lock_guard<std::mutex> life(life_);
    closeLocked();
}

void Session::closeLocked() {
    stopStreamLocked();
    std::unique_lock<std::shared_mutex> w(hmu_);  // waits for any control transfer still running
    if (h_) {
        for (int i = 0; i < 2; ++i) {
            if (claimed_[i]) libusb_release_interface(h_, i);
            claimed_[i] = false;
        }
        libusb_close(h_);
        h_ = nullptr;
    }
    if (inited_) {
        libusb_exit(nullptr);
        inited_ = false;
    }
}

}  // namespace usb
