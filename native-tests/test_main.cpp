// Host tests for the UVC probe and frame assembler.
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#include "blend/yuv_to_argb.h"
#include "render/picture_filter.h"
#include "render/smooth.h"
#include "uvc/frame_assembler.h"
#include "uvc/uvc_probe.h"

static int g_failures = 0;
#define CHECK(cond)                                                                    \
    do {                                                                               \
        if (!(cond)) {                                                                 \
            std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);                \
            ++g_failures;                                                              \
        }                                                                              \
    } while (0)

using Bytes = std::vector<uint8_t>;

static Bytes load(const std::string& name) {
    std::ifstream f(std::string(FIXTURE_DIR) + "/" + name, std::ios::binary);
    return Bytes(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
}

// Split a frame into UVC payloads like the camera does: 12-byte header, EOF on the last.
static std::vector<Bytes> packets(const Bytes& frame, int fid, uint32_t pts = 1234, bool eofOnLast = true) {
    const size_t sizes[4] = {524, 1036, 1536, 12};
    std::vector<Bytes> out;
    size_t i = 0, k = 0;
    while (i < frame.size()) {
        size_t want = sizes[k % 4] - 12;
        size_t n = std::min(want, frame.size() - i);
        ++k;
        if (n == 0) {
            Bytes p(12, 0);
            p[0] = 12;
            p[1] = static_cast<uint8_t>(0x0C | fid);
            out.push_back(p);
            continue;
        }
        bool eof = eofOnLast && (i + n >= frame.size());
        Bytes p(12, 0);
        p[0] = 12;
        p[1] = static_cast<uint8_t>(0x0C | fid | (eof ? 0x02 : 0) | 0x40);
        std::memcpy(&p[2], &pts, 4);
        p.insert(p.end(), frame.begin() + i, frame.begin() + i + n);
        out.push_back(p);
        i += n;
    }
    return out;
}

static void testAssemblerRoundtripAndDrop() {
    Bytes f1 = load("wall_01.bin"), f2 = load("iron_01.bin");
    CHECK(f1.size() == 196608 && f2.size() == 196608);
    uvc::FrameAssembler asmb;
    std::vector<Bytes> got;
    std::vector<uint32_t> ptses;
    auto feedAll = [&](const std::vector<Bytes>& ps) {
        for (const auto& p : ps)
            if (asmb.feed(p.data(), p.size())) {
                got.emplace_back(asmb.frame(), asmb.frame() + 196608);
                ptses.push_back(asmb.pts());
            }
    };
    feedAll(packets(f1, 0));
    feedAll(packets(f2, 1));
    CHECK(got.size() == 2);
    CHECK(got.size() == 2 && got[0] == f1 && got[1] == f2);
    CHECK(!ptses.empty() && ptses[0] == 1234);
    CHECK(asmb.good == 2 && asmb.bad == 0);

    auto lossy = packets(f1, 0);
    lossy.erase(lossy.begin() + 10);  // a dropped iso packet -> short frame -> discarded
    got.clear();
    feedAll(lossy);
    CHECK(got.empty());
    CHECK(asmb.bad == 1);
}

static void testAssemblerFidToggleWithoutEof() {
    Bytes f = load("wall_01.bin");
    uvc::FrameAssembler asmb;
    std::vector<Bytes> got;
    for (const auto& p : packets(f, 0, 1234, /*eofOnLast=*/false))
        if (asmb.feed(p.data(), p.size())) got.emplace_back(asmb.frame(), asmb.frame() + 196608);
    CHECK(got.empty());
    Bytes next(12, 0);  // next frame starts (FID 1)
    next[0] = 12;
    next[1] = 0x01;
    if (asmb.feed(next.data(), next.size())) got.emplace_back(asmb.frame(), asmb.frame() + 196608);
    CHECK(got.size() == 1 && got[0] == f);
}

static void testAssemblerOverflowIsBad() {
    Bytes f = load("wall_01.bin");
    f.insert(f.end(), 12, 0xAB);  // 12 bytes too long
    uvc::FrameAssembler asmb;
    int frames = 0;
    for (const auto& p : packets(f, 0))
        if (asmb.feed(p.data(), p.size())) ++frames;
    CHECK(frames == 0);
    CHECK(asmb.bad == 1 && asmb.good == 0);
}

static void testAssemblerIgnoresGarbage() {
    uvc::FrameAssembler asmb;
    uint8_t one[1] = {5};
    uint8_t shortHdr[3] = {12, 0, 0};  // header length larger than the packet
    CHECK(!asmb.feed(one, 1));
    CHECK(!asmb.feed(shortHdr, 3));
    CHECK(!asmb.feed(nullptr, 0));
}

static void testProbeEncodings() {
    auto b = uvc::buildProbe(2);
    CHECK(b.size() == 26);
    uvc::Probe p = uvc::parseProbe(b.data());
    CHECK(p.format == 1 && p.frame == 2 && p.interval == 400000);
    CHECK(uvc::altForPayload(1536) == 4);
    CHECK(uvc::altForPayload(128) == 1);
    CHECK(uvc::altForPayload(3072) == 7);
    CHECK(uvc::altForPayload(3073) == -1);
    // parseProbe reads maxFrame / maxPayload from a device-style reply
    uint8_t reply[26] = {};
    reply[2] = 1;
    reply[3] = 2;
    uint32_t mf = 196608, mp = 1536;
    std::memcpy(reply + 18, &mf, 4);
    std::memcpy(reply + 22, &mp, 4);
    uvc::Probe r = uvc::parseProbe(reply);
    CHECK(r.maxFrame == 196608 && r.maxPayload == 1536);
}

static void testAssemblerReset() {
    Bytes f = load("wall_01.bin");
    uvc::FrameAssembler asmb;
    auto ps = packets(f, 0);
    for (size_t i = 0; i < 20; ++i) asmb.feed(ps[i].data(), ps[i].size());  // partial frame in flight
    asmb.reset();
    CHECK(asmb.good == 0 && asmb.bad == 0);
    int frames = 0;
    for (const auto& p : packets(f, 0))
        if (asmb.feed(p.data(), p.size())) {
            ++frames;
            CHECK(Bytes(asmb.frame(), asmb.frame() + 196608) == f);
        }
    CHECK(frames == 1 && asmb.good == 1 && asmb.bad == 0);
}

// The same three pictures, generator and pinned hashes as YuvToArgbTest.kt (thePixelsOfThreeFixedPicturesArePinned).
static uint64_t yuvVectorHash(uint32_t seed, int w, int h, int yRow, int uvRow, int uvPixel) {
    uint32_t x = seed;
    auto fill = [&x](Bytes& a) {
        for (auto& b : a) {
            x = x * 1103515245u + 12345u;
            b = static_cast<uint8_t>(x >> 16);
        }
    };
    const int ch = (h + 1) / 2;
    Bytes y(static_cast<size_t>(yRow) * h), u, v;
    fill(y);
    const uint8_t* vp;
    if (uvPixel == 1) {
        u.resize(static_cast<size_t>(uvRow) * ch);
        v.resize(static_cast<size_t>(uvRow) * ch);
        fill(u);
        fill(v);
        vp = v.data();
    } else {
        u.resize(static_cast<size_t>(uvRow) * ch + 1);
        fill(u);
        vp = u.data() + 1;
    }
    CHECK(blend::yuv_y_bytes(yRow, w, h) > 0 && blend::yuv_y_bytes(yRow, w, h) <= static_cast<int64_t>(y.size()));
    CHECK(blend::yuv_uv_bytes(uvRow, uvPixel, w, h) > 0);
    CHECK(blend::yuv_uv_bytes(uvRow, uvPixel, w, h) <= static_cast<int64_t>(u.size()) - (uvPixel == 1 ? 0 : 1));
    std::vector<uint32_t> out(static_cast<size_t>(w) * h + 1, 0x12345678u);
    blend::yuv_to_argb(y.data(), yRow, u.data(), vp, uvRow, uvPixel, w, h, out.data());
    CHECK(out.back() == 0x12345678u);  // nothing written past the picture
    uint64_t hash = 0xcbf29ce484222325ull;
    for (size_t i = 0; i + 1 < out.size(); ++i)
        for (int sh = 0; sh < 32; sh += 8) {
            hash ^= (out[i] >> sh) & 0xFFu;
            hash *= 0x100000001b3ull;
        }
    return hash;
}

static void testYuvToArgbPinnedPictures() {
    const uint64_t a = yuvVectorHash(1, 640, 480, 640, 320, 1);
    const uint64_t b = yuvVectorHash(2, 6, 4, 8, 8, 2);
    const uint64_t c = yuvVectorHash(3, 5, 3, 7, 5, 1);
    std::printf("yuv hashes: %lld %lld %lld\n", static_cast<long long>(a), static_cast<long long>(b), static_cast<long long>(c));
    CHECK(static_cast<int64_t>(a) == 4142267196471353725LL);
    CHECK(static_cast<int64_t>(b) == 6006104197194182203LL);
    CHECK(static_cast<int64_t>(c) == -6238471935243190821LL);
}

static void testYuvSizes() {
    CHECK(blend::yuv_y_bytes(640, 640, 480) == 640 * 480);
    CHECK(blend::yuv_y_bytes(8, 6, 4) == 30);
    CHECK(blend::yuv_y_bytes(5, 6, 4) == 0);  // row shorter than the picture
    CHECK(blend::yuv_uv_bytes(320, 1, 640, 480) == 320 * 240);
    CHECK(blend::yuv_uv_bytes(640, 2, 640, 480) == 239 * 640 + 319 * 2 + 1);  // interleaved: the last sample has no pair byte
    CHECK(blend::yuv_uv_bytes(5, 1, 5, 3) == 5 + 2 + 1);
    CHECK(blend::yuv_uv_bytes(2, 1, 5, 3) == 0);  // row shorter than its samples
    CHECK(blend::yuv_uv_bytes(320, 0, 640, 480) == 0);
    CHECK(blend::yuv_y_bytes(640, 0, 480) == 0 && blend::yuv_uv_bytes(320, 1, 640, 0) == 0);
}

// Smooth: native output must equal the Kotlin output byte for byte (fixtures written by SmoothFixtureTest).
static Bytes loadSmooth(const std::string& name) {
    std::ifstream f(std::string(SMOOTH_FIXTURE_DIR) + "/" + name, std::ios::binary);
    return Bytes(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
}

static void testSmoothMatchesKotlin() {
    const int w = 256, h = 192;
    const Bytes in = loadSmooth("smooth_input.bin");
    CHECK(in.size() == static_cast<size_t>(w) * h * 2);
    if (in.size() != static_cast<size_t>(w) * h * 2) return;
    std::vector<int16_t> src(w * h);
    std::memcpy(src.data(), in.data(), in.size());  // little-endian host, like the phone
    for (int k : {2, 4}) {
        const Bytes want = loadSmooth(k == 2 ? "smooth_k2.bin" : "smooth_k4.bin");
        std::vector<int16_t> out(static_cast<size_t>(w) * k * h * k);
        CHECK(render::smooth_upscale(src.data(), w, h, k, out.data()));
        CHECK(want.size() == out.size() * 2);
        if (want.size() == out.size() * 2) CHECK(std::memcmp(want.data(), out.data(), want.size()) == 0);
    }
}

// Noise filter / Detail boost: native output must equal the Kotlin output (fixtures written by PictureFilterFixtureTest).
static void testPictureFilterMatchesKotlin() {
    const int w = 256, h = 192;
    const size_t bytes = static_cast<size_t>(w) * h * 2;
    struct Case { const char* in; const char* want; float k; bool noise, detail; };
    const Case cases[] = {
        {"smooth_input.bin", "filter_noise.bin", 1.0f, true, false},
        {"smooth_input.bin", "filter_detail.bin", 1.0f, false, true},
        {"smooth_input.bin", "filter_both.bin", 1.0f, true, true},
        {"filter_input_high.bin", "filter_both_high.bin", 7.0f, true, true},
    };
    for (const Case& c : cases) {
        const Bytes in = loadSmooth(c.in), want = loadSmooth(c.want);
        CHECK(in.size() == bytes && want.size() == bytes);
        if (in.size() != bytes || want.size() != bytes) continue;
        std::vector<int16_t> src(w * h), out(w * h);
        std::memcpy(src.data(), in.data(), bytes);
        CHECK(render::picture_filter(src.data(), w, h, c.k, c.noise, c.detail, out.data()));
        CHECK(std::memcmp(want.data(), out.data(), bytes) == 0);
    }
}

static void testRoundHalfUp() {
    CHECK(render::round_half_up(0.49999997f) == 0);  // a float add of 0.5f would give 1
    CHECK(render::round_half_up(0.5f) == 1);
    CHECK(render::round_half_up(-0.5f) == 0);
    CHECK(render::round_half_up(-0.50000006f) == -1);
    CHECK(render::round_half_up(2.5f) == 3);
}

int main() {
    testRoundHalfUp();
    testSmoothMatchesKotlin();
    testPictureFilterMatchesKotlin();
    testYuvToArgbPinnedPictures();
    testYuvSizes();
    testAssemblerRoundtripAndDrop();
    testAssemblerFidToggleWithoutEof();
    testAssemblerOverflowIsBad();
    testAssemblerIgnoresGarbage();
    testAssemblerReset();
    testProbeEncodings();
    if (g_failures == 0) {
        std::printf("all native tests passed\n");
        return 0;
    }
    std::printf("%d native check(s) failed\n", g_failures);
    return 1;
}
