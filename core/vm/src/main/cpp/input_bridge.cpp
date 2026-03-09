/**
 * InputBridge - Sends touch and key events to guest VM via QEMU monitor socket.
 *
 * Uses QEMU's Human Monitor Interface (HMI) commands to inject input:
 * - "mouse_move dx dy" for touch movement
 * - "mouse_button 1" for touch down
 * - "mouse_button 0" for touch up
 * - "sendkey <key>" for keyboard input
 */

#include "input_bridge.h"
#include <android/log.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <cerrno>
#include <cstring>

#define LOG_TAG "NEXTVM-Input"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Android MotionEvent action constants
#define ACTION_DOWN 0
#define ACTION_UP   1
#define ACTION_MOVE 2

namespace nextvm {

void InputBridge::set_monitor_socket(const std::string& path) {
    std::lock_guard<std::mutex> lock(mutex_);
    monitor_socket_path_ = path;
}

bool InputBridge::connect_monitor() {
    if (monitor_fd_ >= 0) return true;
    if (monitor_socket_path_.empty()) return false;

    monitor_fd_ = socket(AF_UNIX, SOCK_STREAM, 0);
    if (monitor_fd_ < 0) {
        LOGE("Failed to create socket: %s", strerror(errno));
        return false;
    }

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    strncpy(addr.sun_path, monitor_socket_path_.c_str(), sizeof(addr.sun_path) - 1);

    if (connect(monitor_fd_, reinterpret_cast<struct sockaddr*>(&addr),
                sizeof(addr)) < 0) {
        LOGE("Failed to connect to QEMU monitor: %s", strerror(errno));
        close(monitor_fd_);
        monitor_fd_ = -1;
        return false;
    }

    LOGI("Connected to QEMU monitor socket");
    return true;
}

void InputBridge::send_monitor_command(const std::string& cmd) {
    if (!connect_monitor()) return;

    std::string full_cmd = cmd + "\n";
    ssize_t sent = write(monitor_fd_, full_cmd.c_str(), full_cmd.size());
    if (sent < 0) {
        LOGE("Failed to send command: %s", strerror(errno));
        close(monitor_fd_);
        monitor_fd_ = -1;
    }
}

void InputBridge::send_touch(int action, int x, int y, int /*pointer_id*/) {
    std::lock_guard<std::mutex> lock(mutex_);

    // Move cursor to absolute position
    char cmd[128];
    snprintf(cmd, sizeof(cmd), "mouse_move %d %d 1", x, y);
    send_monitor_command(cmd);

    // Handle press/release
    switch (action) {
        case ACTION_DOWN:
            send_monitor_command("mouse_button 1");
            break;
        case ACTION_UP:
            send_monitor_command("mouse_button 0");
            break;
        case ACTION_MOVE:
            // Movement already handled above
            break;
    }
}

void InputBridge::send_key(int key_code, bool pressed) {
    std::lock_guard<std::mutex> lock(mutex_);

    // Map Android keycodes to QEMU key names
    const char* qemu_key = nullptr;
    switch (key_code) {
        case 4:   qemu_key = "esc"; break;       // KEYCODE_BACK → ESC
        case 3:   qemu_key = "home"; break;       // KEYCODE_HOME
        case 82:  qemu_key = "menu"; break;       // KEYCODE_MENU
        case 24:  qemu_key = "volumeup"; break;   // KEYCODE_VOLUME_UP
        case 25:  qemu_key = "volumedown"; break; // KEYCODE_VOLUME_DOWN
        case 26:  qemu_key = "power"; break;      // KEYCODE_POWER
        case 66:  qemu_key = "ret"; break;        // KEYCODE_ENTER
        case 67:  qemu_key = "backspace"; break;  // KEYCODE_DEL
        case 19:  qemu_key = "up"; break;         // KEYCODE_DPAD_UP
        case 20:  qemu_key = "down"; break;       // KEYCODE_DPAD_DOWN
        case 21:  qemu_key = "left"; break;       // KEYCODE_DPAD_LEFT
        case 22:  qemu_key = "right"; break;      // KEYCODE_DPAD_RIGHT
        case 62:  qemu_key = "spc"; break;        // KEYCODE_SPACE
        case 61:  qemu_key = "tab"; break;        // KEYCODE_TAB
        default:
            // Handle letter keys (A-Z: keycodes 29-54)
            if (key_code >= 29 && key_code <= 54) {
                static char key_buf[4];
                key_buf[0] = 'a' + (key_code - 29);
                key_buf[1] = '\0';
                qemu_key = key_buf;
            }
            // Handle number keys (0-9: keycodes 7-16)
            else if (key_code >= 7 && key_code <= 16) {
                static char num_buf[4];
                num_buf[0] = '0' + (key_code - 7);
                num_buf[1] = '\0';
                qemu_key = num_buf;
            }
            break;
    }

    if (qemu_key) {
        char cmd[64];
        if (pressed) {
            snprintf(cmd, sizeof(cmd), "sendkey %s", qemu_key);
        } else {
            // QEMU sendkey handles both press and release
            return;
        }
        send_monitor_command(cmd);
    }
}

void InputBridge::cleanup() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (monitor_fd_ >= 0) {
        close(monitor_fd_);
        monitor_fd_ = -1;
    }
}

} // namespace nextvm
