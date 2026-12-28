#include "fake_libusb.h"

#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <mutex>
#include <thread>

#include "libusb.h"

using fakeusb::Bytes;
using fakeusb::Control;

struct libusb_device_handle { int dummy; };
struct libusb_device { int dummy; };

namespace {

struct State {
    std::deque<Bytes> packets;
    std::vector<libusb_transfer*> queued, cancelled, live;
    std::vector<int> alts;
    std::vector<Control> controls;
    std::vector<std::string> misuse;
    Bytes probe;
    bool gone = false;
    int handles = 0, inits = 0, claimed = 0;
    int submitFailAt = -1, submitFailCode = 0, startSubmits = 0;
    int resubmitFails = 0, resubmitFailCode = 0;
    int failClaim = -1;
};

std::mutex mu;
State st;
libusb_device_handle handle;
libusb_device device;
thread_local bool inCallback = false;

bool has(const std::vector<libusb_transfer*>& v, const libusb_transfer* t) { return std::find(v.begin(), v.end(), t) != v.end(); }

void needHandle(const char* what, const libusb_device_handle* h) {
    if (h != &handle || st.handles == 0) st.misuse.push_back(std::string(what) + " without an open handle");
}

}  // namespace

namespace fakeusb {
void reset() { std::lock_guard<std::mutex> g(mu); st = State(); }
void feed(const std::vector<Bytes>& p) { std::lock_guard<std::mutex> g(mu); st.packets.insert(st.packets.end(), p.begin(), p.end()); }
void unplug() { std::lock_guard<std::mutex> g(mu); st.gone = true; }
void failSubmitAt(int n, int code) { std::lock_guard<std::mutex> g(mu); st.submitFailAt = n; st.submitFailCode = code; }
void failResubmits(int n, int code) { std::lock_guard<std::mutex> g(mu); st.resubmitFails = n; st.resubmitFailCode = code; }
void failClaim(int i) { std::lock_guard<std::mutex> g(mu); st.failClaim = i; }
size_t pendingPackets() { std::lock_guard<std::mutex> g(mu); return st.packets.size(); }
int queuedTransfers() { std::lock_guard<std::mutex> g(mu); return static_cast<int>(st.queued.size()); }
int liveTransfers() { std::lock_guard<std::mutex> g(mu); return static_cast<int>(st.live.size()); }
int openHandles() { std::lock_guard<std::mutex> g(mu); return st.handles; }
int inits() { std::lock_guard<std::mutex> g(mu); return st.inits; }
int claimed() { std::lock_guard<std::mutex> g(mu); return st.claimed; }
std::vector<int> alts() { std::lock_guard<std::mutex> g(mu); return st.alts; }
std::vector<Control> controls() { std::lock_guard<std::mutex> g(mu); return st.controls; }
std::vector<std::string> misuse() { std::lock_guard<std::mutex> g(mu); return st.misuse; }
}  // namespace fakeusb

extern "C" {

int LIBUSB_CALLV libusb_set_option(libusb_context*, enum libusb_option, ...) { return 0; }

int LIBUSB_CALL libusb_init(libusb_context**) { std::lock_guard<std::mutex> g(mu); ++st.inits; return 0; }

void LIBUSB_CALL libusb_exit(libusb_context*) {
    std::lock_guard<std::mutex> g(mu);
    if (st.handles > 0) st.misuse.push_back("libusb_exit with an open handle");
    --st.inits;
}

int LIBUSB_CALL libusb_wrap_sys_device(libusb_context*, intptr_t, libusb_device_handle** h) {
    std::lock_guard<std::mutex> g(mu);
    if (st.gone) return LIBUSB_ERROR_NO_DEVICE;
    ++st.handles;
    *h = &handle;
    return 0;
}

void LIBUSB_CALL libusb_close(libusb_device_handle* h) {
    std::lock_guard<std::mutex> g(mu);
    needHandle("libusb_close", h);
    if (!st.queued.empty() || !st.cancelled.empty()) st.misuse.push_back("libusb_close with transfers in flight");
    --st.handles;
}

libusb_device* LIBUSB_CALL libusb_get_device(libusb_device_handle*) { return &device; }
int LIBUSB_CALL libusb_kernel_driver_active(libusb_device_handle*, int) { return 0; }
int LIBUSB_CALL libusb_detach_kernel_driver(libusb_device_handle*, int) { return 0; }

int LIBUSB_CALL libusb_claim_interface(libusb_device_handle* h, int i) {
    std::lock_guard<std::mutex> g(mu);
    needHandle("libusb_claim_interface", h);
    if (i == st.failClaim) return LIBUSB_ERROR_BUSY;
    ++st.claimed;
    return 0;
}

int LIBUSB_CALL libusb_release_interface(libusb_device_handle* h, int) {
    std::lock_guard<std::mutex> g(mu);
    needHandle("libusb_release_interface", h);
    --st.claimed;
    return 0;
}

int LIBUSB_CALL libusb_set_interface_alt_setting(libusb_device_handle* h, int, int alt) {
    std::lock_guard<std::mutex> g(mu);
    needHandle("libusb_set_interface_alt_setting", h);
    if (st.gone) return LIBUSB_ERROR_NO_DEVICE;
    if (!st.queued.empty()) st.misuse.push_back("alt setting changed with transfers in flight");
    st.alts.push_back(alt);
    st.startSubmits = 0;
    return 0;
}

int LIBUSB_CALL libusb_control_transfer(libusb_device_handle* h, uint8_t type, uint8_t request, uint16_t value,
                                        uint16_t index, unsigned char* data, uint16_t length, unsigned) {
    std::lock_guard<std::mutex> g(mu);
    needHandle("libusb_control_transfer", h);
    if (st.gone) return LIBUSB_ERROR_NO_DEVICE;
    st.controls.push_back({type, request, value, index, (type & 0x80) ? Bytes() : Bytes(data, data + length)});
    if (type == 0x21 && value == 0x0100) st.probe.assign(data, data + length);
    if (type == 0xA1 && length == 26) {  // the camera's answer: 196,608 B frames, 1,536 B per microframe
        st.probe.resize(26);
        const uint32_t v[2] = {196608, 1536};
        std::memcpy(&st.probe[18], v, 8);
        std::memcpy(data, st.probe.data(), 26);
    }
    return length;
}

// Alt 4 as the camera describes it: 768 B x 2 per microframe.
int LIBUSB_CALL libusb_get_active_config_descriptor(libusb_device*, libusb_config_descriptor** out) {
    static libusb_endpoint_descriptor ep{};
    static libusb_interface_descriptor alts[2]{};
    static libusb_interface intf{};
    static libusb_config_descriptor cfg{};
    ep.bEndpointAddress = 0x81;
    ep.wMaxPacketSize = 768 | (1 << 11);
    alts[0].bInterfaceNumber = alts[1].bInterfaceNumber = 1;
    alts[1].bAlternateSetting = 4;
    alts[1].bNumEndpoints = 1;
    alts[1].endpoint = &ep;
    intf.altsetting = alts;
    intf.num_altsetting = 2;
    cfg.bNumInterfaces = 1;
    cfg.interface = &intf;
    *out = &cfg;
    return 0;
}

void LIBUSB_CALL libusb_free_config_descriptor(libusb_config_descriptor*) {}

libusb_transfer* LIBUSB_CALL libusb_alloc_transfer(int packets) {
    auto* t = static_cast<libusb_transfer*>(
        std::calloc(1, sizeof(libusb_transfer) + static_cast<size_t>(packets) * sizeof(libusb_iso_packet_descriptor)));
    std::lock_guard<std::mutex> g(mu);
    st.live.push_back(t);
    return t;
}

void LIBUSB_CALL libusb_free_transfer(libusb_transfer* t) {
    std::lock_guard<std::mutex> g(mu);
    if (!has(st.live, t)) { st.misuse.push_back("transfer freed twice"); return; }
    if (has(st.queued, t) || has(st.cancelled, t)) st.misuse.push_back("transfer freed in flight");
    st.live.erase(std::find(st.live.begin(), st.live.end(), t));
    std::free(t);
}

int LIBUSB_CALL libusb_submit_transfer(libusb_transfer* t) {
    std::lock_guard<std::mutex> g(mu);
    needHandle("libusb_submit_transfer", t->dev_handle);
    if (st.gone) return LIBUSB_ERROR_NO_DEVICE;
    if (inCallback) {
        if (st.resubmitFails > 0) { --st.resubmitFails; return st.resubmitFailCode; }
    } else if (int n = st.startSubmits++; st.submitFailAt >= 0 && n >= st.submitFailAt) {
        return st.submitFailCode;
    }
    st.queued.push_back(t);
    return 0;
}

int LIBUSB_CALL libusb_cancel_transfer(libusb_transfer* t) {
    std::lock_guard<std::mutex> g(mu);
    if (!has(st.live, t)) { st.misuse.push_back("cancel of a freed transfer"); return LIBUSB_ERROR_NOT_FOUND; }
    auto it = std::find(st.queued.begin(), st.queued.end(), t);
    if (it == st.queued.end()) return LIBUSB_ERROR_NOT_FOUND;
    st.queued.erase(it);
    st.cancelled.push_back(t);
    return 0;
}

// Completes at most one transfer per call, in the order they were queued.
int LIBUSB_CALL libusb_handle_events_timeout_completed(libusb_context*, struct timeval*, int*) {
    libusb_transfer* t = nullptr;
    {
        std::lock_guard<std::mutex> g(mu);
        if (!st.cancelled.empty()) {
            t = st.cancelled.front();
            st.cancelled.erase(st.cancelled.begin());
            t->status = LIBUSB_TRANSFER_CANCELLED;
        } else if (!st.queued.empty() && (st.gone || !st.packets.empty())) {
            t = st.queued.front();
            st.queued.erase(st.queued.begin());
            t->status = st.gone ? LIBUSB_TRANSFER_NO_DEVICE : LIBUSB_TRANSFER_COMPLETED;
            for (int i = 0; !st.gone && i < t->num_iso_packets; ++i) {
                auto& d = t->iso_packet_desc[i];
                d.status = LIBUSB_TRANSFER_COMPLETED;
                d.actual_length = 0;
                if (st.packets.empty()) continue;
                const Bytes p = std::move(st.packets.front());
                st.packets.pop_front();
                if (p.size() > d.length) { st.misuse.push_back("packet larger than its slot"); continue; }
                std::memcpy(t->buffer + static_cast<size_t>(i) * d.length, p.data(), p.size());
                d.actual_length = static_cast<unsigned>(p.size());
            }
        }
    }
    if (!t) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
        return 0;
    }
    inCallback = true;
    t->callback(t);
    inCallback = false;
    return 0;
}

const char* LIBUSB_CALL libusb_error_name(int code) {
    switch (code) {
        case LIBUSB_ERROR_IO: return "LIBUSB_ERROR_IO";
        case LIBUSB_ERROR_NO_DEVICE: return "LIBUSB_ERROR_NO_DEVICE";
        case LIBUSB_ERROR_BUSY: return "LIBUSB_ERROR_BUSY";
        default: return "LIBUSB_ERROR";
    }
}

}  // extern "C"
