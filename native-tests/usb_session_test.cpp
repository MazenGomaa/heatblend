// Host tests of the native USB session (usb_session.cpp) on a scripted libusb (fake/).
#include <atomic>
#include <chrono>
#include <cstdio>
#include <functional>
#include <string>
#include <thread>
#include <vector>

#include "fake/fake_libusb.h"
#include "libusb.h"
#include "usb/usb_session.h"

using fakeusb::Bytes;

static int g_failures = 0;
#define CHECK(cond)                                                     \
    do {                                                                \
        if (!(cond)) {                                                  \
            std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); \
            ++g_failures;                                               \
        }                                                               \
    } while (0)

static bool waitFor(const std::function<bool()>& cond, int ms = 3000) {
    const auto end = std::chrono::steady_clock::now() + std::chrono::milliseconds(ms);
    while (!cond()) {
        if (std::chrono::steady_clock::now() > end) return false;
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return true;
}

static Bytes frameOf(uint8_t seed) {
    Bytes f(uvc::kCombinedFrameBytes);
    for (size_t i = 0; i < f.size(); ++i) f[i] = static_cast<uint8_t>(seed + i * 7 + i / 256);
    return f;
}

// One frame as the camera sends it: 12-byte headers, end-of-frame bit on the last packet.
static std::vector<Bytes> packets(const Bytes& frame, int fid, uint32_t pts) {
    std::vector<Bytes> out;
    for (size_t i = 0; i < frame.size();) {
        const size_t n = std::min<size_t>(1524, frame.size() - i);
        Bytes p(12, 0);
        p[0] = 12;
        p[1] = static_cast<uint8_t>(0x0C | fid | (i + n == frame.size() ? 0x02 : 0));
        for (int b = 0; b < 4; ++b) p[2 + b] = static_cast<uint8_t>(pts >> (8 * b));
        p.insert(p.end(), frame.begin() + static_cast<long>(i), frame.begin() + static_cast<long>(i + n));
        out.push_back(p);
        i += n;
    }
    return out;
}

static bool contains(const std::string& s, const char* part) { return s.find(part) != std::string::npos; }

struct Rig {
    usb::Session s;
    Bytes dst = Bytes(uvc::kCombinedFrameBytes);

    Rig() { fakeusb::reset(); }
    ~Rig() {  // after every test: nothing left open, nothing real libusb would crash on
        s.close();
        CHECK(fakeusb::liveTransfers() == 0);
        CHECK(fakeusb::openHandles() == 0);
        CHECK(fakeusb::inits() == 0);
        CHECK(fakeusb::claimed() == 0);
        for (const auto& m : fakeusb::misuse()) {
            std::printf("FAIL misuse: %s\n", m.c_str());
            ++g_failures;
        }
    }
    std::string start() { return s.startStream(12, 16); }
    void openAndStart() {
        CHECK(contains(s.open(3), "\"ok\":true"));
        CHECK(contains(start(), "\"ok\":true"));
    }
    int64_t stat(int i) {
        int64_t v[usb::kStatCount] = {};
        s.stats(v, usb::kStatCount);
        return v[i];
    }
    int64_t await(int ms = 3000) { return s.awaitFrame(dst.data(), dst.size(), ms); }
};

static void testStartNegotiates() {
    Rig r;
    CHECK(contains(r.start(), "not open"));
    CHECK(contains(r.s.open(3), "\"ok\":true"));
    const std::string j = r.start();
    CHECK(contains(j, "\"alt\":4,\"packetBytes\":1536"));
    CHECK(contains(j, "\"queued\":12"));
    CHECK(contains(r.start(), "already streaming"));
    CHECK((fakeusb::alts() == std::vector<int>{0, 4}));
    const auto c = fakeusb::controls();
    CHECK(c.size() == 3);
    if (c.size() == 3) {
        CHECK(c[0].type == 0x21 && c[0].value == 0x0100);
        CHECK(c[1].type == 0xA1 && c[1].value == 0x0100);
        CHECK(c[2].type == 0x21 && c[2].value == 0x0200);
        CHECK(c[2].data.size() == 26 && c[2].data[23] == 0x06);  // the camera's own answer is committed (1,536)
    }
    CHECK(fakeusb::queuedTransfers() == 12);
}

static void testFramesArriveWhole() {
    Rig r;
    r.openAndStart();
    CHECK(r.await(20) == -1);
    const Bytes f1 = frameOf(1), f2 = frameOf(2);
    fakeusb::feed(packets(f1, 0, 1000));
    CHECK(r.await() == 1000);
    CHECK(r.dst == f1);
    fakeusb::feed(packets(f2, 1, 2000));
    CHECK(r.await() == 2000);
    CHECK(r.dst == f2);
    CHECK(r.stat(usb::kGood) == 2 && r.stat(usb::kBad) == 0);
    CHECK(r.s.awaitFrame(r.dst.data(), 100, 0) == -3);  // buffer too small
}

static void testSlowReaderGetsTheNewest() {
    Rig r;
    r.openAndStart();
    for (int i = 0; i < 5; ++i) fakeusb::feed(packets(frameOf(static_cast<uint8_t>(i)), i & 1, 100u + static_cast<uint32_t>(i)));
    CHECK(waitFor([&] { return r.stat(usb::kGood) == 5; }));
    CHECK(r.await() == 104);
    CHECK(r.dst == frameOf(4));
    CHECK(r.stat(usb::kFramesDroppedRing) == 4);
    CHECK(r.await(20) == -1);
}

static void testStopEndsAWaitAndFreesAll() {
    Rig r;
    r.openAndStart();
    std::atomic<int64_t> got{0};
    std::thread reader([&] {
        Bytes d(uvc::kCombinedFrameBytes);
        got = r.s.awaitFrame(d.data(), d.size(), 10000);
    });
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
    r.s.stopStream();
    reader.join();
    CHECK(got == -3);
    CHECK(fakeusb::liveTransfers() == 0);
    CHECK(fakeusb::alts().back() == 0);
    const size_t alts = fakeusb::alts().size();
    r.s.stopStream();
    CHECK(fakeusb::alts().size() == alts);  // a second stop does nothing
}

// U8: the frame nobody read before the stop is not the first picture of the next stream.
static void testRestartDeliversNoOldFrame() {
    Rig r;
    r.openAndStart();
    fakeusb::feed(packets(frameOf(1), 0, 1000));
    CHECK(waitFor([&] { return r.stat(usb::kGood) == 1; }));
    r.s.stopStream();
    CHECK(contains(r.start(), "\"ok\":true"));
    CHECK(r.await(50) == -1);
    fakeusb::feed(packets(frameOf(2), 0, 2000));
    CHECK(r.await() == 2000);
    CHECK(r.dst == frameOf(2));
    CHECK(r.stat(usb::kFramesDroppedRing) == 0);
}

// The first half of a frame from before a stop is not joined to the next stream's data.
static void testRestartDropsAHalfFrame() {
    Rig r;
    r.openAndStart();
    auto half = packets(frameOf(1), 0, 1000);
    half.resize(half.size() / 2);
    fakeusb::feed(half);
    CHECK(waitFor([] { return fakeusb::pendingPackets() == 0; }));
    r.s.stopStream();
    CHECK(contains(r.start(), "\"ok\":true"));
    fakeusb::feed(packets(frameOf(2), 0, 2000));
    CHECK(r.await() == 2000);
    CHECK(r.dst == frameOf(2));
}

static void testUnplugWhileStreaming() {
    Rig r;
    r.openAndStart();
    std::atomic<int64_t> got{0};
    std::thread reader([&] {
        Bytes d(uvc::kCombinedFrameBytes);
        got = r.s.awaitFrame(d.data(), d.size(), 10000);
    });
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
    fakeusb::unplug();
    reader.join();
    CHECK(got == -2);
    CHECK(r.stat(usb::kIsoNoDevice) >= 1);
    uint8_t b = 0;
    CHECK(r.s.control(0xC1, 0x44, 0x0078, 0x0200, &b, 1, 100) == LIBUSB_ERROR_NO_DEVICE);
    const auto t0 = std::chrono::steady_clock::now();
    r.s.stopStream();
    CHECK(std::chrono::steady_clock::now() - t0 < std::chrono::milliseconds(1500));  // no wait for lost transfers
    CHECK(fakeusb::liveTransfers() == 0);
    r.s.close();
    CHECK(r.s.control(0xC1, 0x44, 0x0078, 0x0200, &b, 1, 100) == LIBUSB_ERROR_NO_DEVICE);
    CHECK(fakeusb::misuse().empty());

    fakeusb::reset();  // plugged in again
    r.openAndStart();
    CHECK(r.stat(usb::kIsoNoDevice) == 0);
    fakeusb::feed(packets(frameOf(3), 0, 3000));
    CHECK(r.await() == 3000);
}

static void testFailedResubmits() {
    Rig r;
    r.openAndStart();
    fakeusb::failResubmits(3, LIBUSB_ERROR_IO);
    for (uint32_t i = 0; i < 3; ++i) {
        fakeusb::feed(packets(frameOf(static_cast<uint8_t>(i)), static_cast<int>(i & 1), 10 + i));
        CHECK(r.await() == 10 + static_cast<int64_t>(i));  // the other transfers carry on
        CHECK(r.dst == frameOf(static_cast<uint8_t>(i)));
    }
    CHECK(r.stat(usb::kResubmitFailed) == 3);
    CHECK(waitFor([] { return fakeusb::queuedTransfers() == 9; }));
    r.s.stopStream();
    CHECK(fakeusb::liveTransfers() == 0);
    CHECK(contains(r.start(), "\"ok\":true"));
    CHECK(fakeusb::queuedTransfers() == 12);
    fakeusb::failResubmits(1, LIBUSB_ERROR_NO_DEVICE);
    fakeusb::feed({Bytes(12, 0)});
    CHECK(r.await() == -2);
}

static void testFailedStarts() {
    Rig r;
    CHECK(contains(r.s.open(3), "\"ok\":true"));
    fakeusb::failSubmitAt(2, LIBUSB_ERROR_IO);
    const std::string j = r.start();
    CHECK(contains(j, "\"ok\":false") && contains(j, "submit iso transfer #2: LIBUSB_ERROR_IO"));
    CHECK(fakeusb::liveTransfers() == 0);
    CHECK(fakeusb::alts().back() == 0);
    fakeusb::failSubmitAt(9, LIBUSB_ERROR_IO);  // a phone kernel with a limit: the shorter queue streams
    CHECK(contains(r.start(), "\"queued\":9"));
    CHECK(fakeusb::liveTransfers() == 9);
    fakeusb::feed(packets(frameOf(4), 0, 4000));
    CHECK(r.await() == 4000);
}

static void testFailedClaimClosesAll() {
    Rig r;
    fakeusb::failClaim(1);
    CHECK(contains(r.s.open(3), "claim_interface(1): LIBUSB_ERROR_BUSY"));
    CHECK(fakeusb::openHandles() == 0 && fakeusb::claimed() == 0 && fakeusb::inits() == 0);
}

int main() {
    testStartNegotiates();
    testFramesArriveWhole();
    testSlowReaderGetsTheNewest();
    testStopEndsAWaitAndFreesAll();
    testRestartDeliversNoOldFrame();
    testRestartDropsAHalfFrame();
    testUnplugWhileStreaming();
    testFailedResubmits();
    testFailedStarts();
    testFailedClaimClosesAll();
    if (g_failures == 0) {
        std::printf("all usb session tests passed\n");
        return 0;
    }
    std::printf("%d usb session check(s) failed\n", g_failures);
    return 1;
}
