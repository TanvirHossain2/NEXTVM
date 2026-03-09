/**
 * DisplayBridge - Renders guest VM framebuffer onto Android's ANativeWindow.
 *
 * This captures the QEMU VNC output and renders it to the app's SurfaceView,
 * making the guest Android OS visible within the host app.
 */

#include "display_bridge.h"
#include <android/log.h>
#include <android/native_window.h>
#include <cstring>

#define LOG_TAG "NEXTVM-Display"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace nextvm {

void DisplayBridge::set_window(ANativeWindow* window) {
    std::lock_guard<std::mutex> lock(mutex_);

    if (window_) {
        ANativeWindow_release(window_);
    }

    window_ = window;

    if (window_) {
        ANativeWindow_setBuffersGeometry(window_, width_, height_,
                                         AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM);
        LOGI("Display window set: %dx%d", width_, height_);
    }
}

void DisplayBridge::render_frame(const void* pixels, int width, int height, int stride) {
    std::lock_guard<std::mutex> lock(mutex_);

    if (!window_ || !pixels) return;

    ANativeWindow_Buffer buffer;
    if (ANativeWindow_lock(window_, &buffer, nullptr) != 0) {
        LOGE("Failed to lock window buffer");
        return;
    }

    // Copy framebuffer pixels to the surface
    const uint8_t* src = static_cast<const uint8_t*>(pixels);
    uint8_t* dst = static_cast<uint8_t*>(buffer.bits);

    int copy_width = std::min(width, buffer.width);
    int copy_height = std::min(height, buffer.height);
    int src_stride = stride > 0 ? stride : width * 4;
    int dst_stride = buffer.stride * 4;

    for (int y = 0; y < copy_height; y++) {
        memcpy(dst + y * dst_stride, src + y * src_stride, copy_width * 4);
    }

    ANativeWindow_unlockAndPost(window_);
}

void DisplayBridge::set_resolution(int width, int height) {
    std::lock_guard<std::mutex> lock(mutex_);
    width_ = width;
    height_ = height;

    if (window_) {
        ANativeWindow_setBuffersGeometry(window_, width_, height_,
                                         AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM);
    }

    LOGI("Resolution changed: %dx%d", width, height);
}

void DisplayBridge::cleanup() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (window_) {
        ANativeWindow_release(window_);
        window_ = nullptr;
    }
}

} // namespace nextvm
