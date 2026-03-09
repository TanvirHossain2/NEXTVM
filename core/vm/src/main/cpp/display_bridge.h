#pragma once

#include <android/native_window.h>
#include <mutex>
#include <atomic>

namespace nextvm {

/**
 * DisplayBridge - Renders guest VM framebuffer to Android Surface.
 *
 * The guest OS renders via VirtIO GPU → QEMU captures framebuffer →
 * VNC protocol → DisplayBridge reads pixels → ANativeWindow render.
 *
 * Flow:
 *   Guest SurfaceFlinger → virtio-gpu → QEMU → VNC → DisplayBridge → SurfaceView
 */
class DisplayBridge {
public:
    void set_window(ANativeWindow* window);
    void render_frame(const void* pixels, int width, int height, int stride);
    void set_resolution(int width, int height);
    void cleanup();

    int get_width() const { return width_; }
    int get_height() const { return height_; }
    bool is_ready() const { return window_ != nullptr; }

private:
    std::mutex mutex_;
    ANativeWindow* window_ = nullptr;
    int width_ = 720;
    int height_ = 1280;
};

} // namespace nextvm
