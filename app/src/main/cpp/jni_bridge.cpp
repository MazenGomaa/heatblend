#include <jni.h>

#include <vector>

#include "blend/yuv_to_argb.h"
#include "render/picture_filter.h"
#include "render/smooth.h"
#include "usb/usb_session.h"

namespace {

usb::Session g_session;

jstring toJString(JNIEnv* env, const std::string& s) { return env->NewStringUTF(s.c_str()); }

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_io_github_mazengomaa_heatblend_NativeLib_nativeVersion(JNIEnv* env, jobject) {
    return env->NewStringUTF("0.1");
}

// Smooth: the Catmull-Rom upscale of a 256 x 192 raw frame (render/smooth.cpp). False (nothing written) on a wrong size.
JNIEXPORT jboolean JNICALL
Java_io_github_mazengomaa_heatblend_NativeLib_nativeSmooth(JNIEnv* env, jobject, jshortArray src, jint k, jshortArray out) {
    constexpr int kW = 256, kH = 192;
    if (src == nullptr || out == nullptr || k < 1 || k > 8) return JNI_FALSE;
    if (env->GetArrayLength(src) < kW * kH || env->GetArrayLength(out) < kW * kH * k * k) return JNI_FALSE;
    auto* s = static_cast<jshort*>(env->GetPrimitiveArrayCritical(src, nullptr));
    if (s == nullptr) return JNI_FALSE;
    auto* o = static_cast<jshort*>(env->GetPrimitiveArrayCritical(out, nullptr));
    if (o == nullptr) {
        env->ReleasePrimitiveArrayCritical(src, s, JNI_ABORT);
        return JNI_FALSE;
    }
    const bool ok = render::smooth_upscale(s, kW, kH, k, o);
    env->ReleasePrimitiveArrayCritical(out, o, 0);
    env->ReleasePrimitiveArrayCritical(src, s, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Noise filter / Detail boost of a 256 x 192 raw frame (render/picture_filter.cpp). False (nothing written) on a wrong size.
JNIEXPORT jboolean JNICALL
Java_io_github_mazengomaa_heatblend_NativeLib_nativePictureFilter(JNIEnv* env, jobject, jshortArray src, jfloat k, jboolean noise,
                                                        jboolean detail, jshortArray out) {
    constexpr int kW = 256, kH = 192;
    if (src == nullptr || out == nullptr) return JNI_FALSE;
    if (env->GetArrayLength(src) < kW * kH || env->GetArrayLength(out) < kW * kH) return JNI_FALSE;
    auto* s = static_cast<jshort*>(env->GetPrimitiveArrayCritical(src, nullptr));
    if (s == nullptr) return JNI_FALSE;
    auto* o = static_cast<jshort*>(env->GetPrimitiveArrayCritical(out, nullptr));
    if (o == nullptr) {
        env->ReleasePrimitiveArrayCritical(src, s, JNI_ABORT);
        return JNI_FALSE;
    }
    const bool ok = render::picture_filter(s, kW, kH, k, noise, detail, o);
    env->ReleasePrimitiveArrayCritical(out, o, 0);
    env->ReleasePrimitiveArrayCritical(src, s, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Blend: one phone camera frame to ARGB, straight from the image planes (direct buffers) into the ring's int array.
// False (nothing written) when a buffer is not direct or too short for the size given; the caller then converts in Kotlin.
JNIEXPORT jboolean JNICALL
Java_io_github_mazengomaa_heatblend_blend_NativeYuv_nativeConvert(JNIEnv* env, jobject, jobject y, jint yRow, jobject u, jobject v,
                                                        jint uvRow, jint uvPixel, jint width, jint height,
                                                        jintArray out) {
    if (y == nullptr || u == nullptr || v == nullptr || out == nullptr) return JNI_FALSE;
    const auto* yp = static_cast<const uint8_t*>(env->GetDirectBufferAddress(y));
    const auto* up = static_cast<const uint8_t*>(env->GetDirectBufferAddress(u));
    const auto* vp = static_cast<const uint8_t*>(env->GetDirectBufferAddress(v));
    if (yp == nullptr || up == nullptr || vp == nullptr) return JNI_FALSE;
    const int64_t yNeed = blend::yuv_y_bytes(yRow, width, height);
    const int64_t uvNeed = blend::yuv_uv_bytes(uvRow, uvPixel, width, height);
    if (yNeed == 0 || uvNeed == 0) return JNI_FALSE;
    if (env->GetDirectBufferCapacity(y) < yNeed || env->GetDirectBufferCapacity(u) < uvNeed ||
        env->GetDirectBufferCapacity(v) < uvNeed)
        return JNI_FALSE;
    if (static_cast<int64_t>(env->GetArrayLength(out)) < static_cast<int64_t>(width) * height) return JNI_FALSE;
    auto* dst = static_cast<uint32_t*>(env->GetPrimitiveArrayCritical(out, nullptr));
    if (dst == nullptr) return JNI_FALSE;
    blend::yuv_to_argb(yp, yRow, up, vp, uvRow, uvPixel, width, height, dst);
    env->ReleasePrimitiveArrayCritical(out, dst, 0);
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_io_github_mazengomaa_heatblend_usb_NativeUsbJni_open(JNIEnv* env, jobject, jint fd) {
    return toJString(env, g_session.open(fd));
}

JNIEXPORT jstring JNICALL
Java_io_github_mazengomaa_heatblend_usb_NativeUsbJni_descriptors(JNIEnv* env, jobject) {
    return toJString(env, g_session.descriptors());
}

JNIEXPORT jint JNICALL
Java_io_github_mazengomaa_heatblend_usb_NativeUsbJni_controlTransfer(JNIEnv* env, jobject, jint requestType, jint request,
                                                          jint value, jint index, jbyteArray data, jint length,
                                                          jint timeoutMs) {
    if (length < 0 || (data != nullptr && env->GetArrayLength(data) < length)) return -2;  // LIBUSB_ERROR_INVALID_PARAM
    std::vector<uint8_t> buf(static_cast<size_t>(length));
    const bool in = (requestType & 0x80) != 0;
    if (!in && length > 0 && data != nullptr) {
        env->GetByteArrayRegion(data, 0, length, reinterpret_cast<jbyte*>(buf.data()));
    }
    int r = g_session.control(static_cast<uint8_t>(requestType), static_cast<uint8_t>(request),
                              static_cast<uint16_t>(value), static_cast<uint16_t>(index), buf.data(),
                              static_cast<uint16_t>(length), static_cast<unsigned>(timeoutMs));
    if (in && r > 0 && data != nullptr) {
        env->SetByteArrayRegion(data, 0, r, reinterpret_cast<const jbyte*>(buf.data()));
    }
    return r;
}

JNIEXPORT jstring JNICALL
Java_io_github_mazengomaa_heatblend_usb_NativeUsbJni_startStream(JNIEnv* env, jobject, jint transfers, jint packets) {
    return toJString(env, g_session.startStream(transfers, packets));
}

JNIEXPORT jlong JNICALL
Java_io_github_mazengomaa_heatblend_usb_NativeUsbJni_awaitFrame(JNIEnv* env, jobject, jobject dst, jint timeoutMs) {
    void* p = env->GetDirectBufferAddress(dst);
    if (p == nullptr) return -3;
    return g_session.awaitFrame(static_cast<uint8_t*>(p), static_cast<size_t>(env->GetDirectBufferCapacity(dst)),
                                timeoutMs);
}

JNIEXPORT void JNICALL
Java_io_github_mazengomaa_heatblend_usb_NativeUsbJni_stats(JNIEnv* env, jobject, jlongArray out) {
    jsize n = env->GetArrayLength(out);
    std::vector<int64_t> tmp(static_cast<size_t>(n), 0);
    g_session.stats(tmp.data(), tmp.size());
    env->SetLongArrayRegion(out, 0, n, reinterpret_cast<const jlong*>(tmp.data()));
}

JNIEXPORT void JNICALL
Java_io_github_mazengomaa_heatblend_usb_NativeUsbJni_stopStream(JNIEnv*, jobject) {
    g_session.stopStream();
}

JNIEXPORT void JNICALL
Java_io_github_mazengomaa_heatblend_usb_NativeUsbJni_close(JNIEnv*, jobject) {
    g_session.close();
}

}  // extern "C"
