#pragma once

#include <mutex>
#include <string>

namespace nextvm {

/**
 * InputBridge - Forwards host touch/key events to the guest VM.
 *
 * Touch events from the app's SurfaceView are translated and sent to
 * QEMU's VirtIO input device, which the guest Android receives as
 * normal touch/key events.
 *
 * Flow:
 *   User touches SurfaceView → InputBridge → QEMU Monitor/VNC → virtio-input → Guest
 */
class InputBridge {
public:
    void set_monitor_socket(const std::string& path);
    void send_touch(int action, int x, int y, int pointer_id);
    void send_key(int key_code, bool pressed);
    void cleanup();

private:
    std::mutex mutex_;
    std::string monitor_socket_path_;
    int monitor_fd_ = -1;

    bool connect_monitor();
    void send_monitor_command(const std::string& cmd);
};

} // namespace nextvm
