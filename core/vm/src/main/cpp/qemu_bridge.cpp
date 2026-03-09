/**
 * QEMU Bridge - JNI layer for managing QEMU virtual machine instances.
 *
 * This is the main entry point for the native VM engine. It manages:
 * - QEMU process lifecycle (init, start, stop, pause, resume)
 * - VM configuration (CPU, RAM, disk images, display)
 * - Communication between host Android app and guest Android OS
 *
 * Architecture:
 *   Kotlin (VmEngine) → JNI → qemu_bridge.cpp → QEMU library
 *                                                    ↓
 *                                           Guest Android (Minimal)
 */

#include <jni.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>

#include <string>
#include <vector>
#include <mutex>
#include <thread>
#include <atomic>
#include <functional>
#include <unistd.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <signal.h>
#include <cerrno>
#include <cstring>

#include "qemu_bridge.h"
#include "display_bridge.h"
#include "input_bridge.h"
#include "vm_config.h"

#define LOG_TAG "NEXTVM-QEMU"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

namespace nextvm {

// =============================================================================
// Global VM State
// =============================================================================

struct VmState {
    std::mutex mutex;
    std::atomic<bool> initialized{false};
    std::atomic<bool> running{false};
    std::atomic<bool> paused{false};

    // QEMU process
    pid_t qemu_pid = -1;
    std::thread qemu_thread;

    // Configuration
    VmConfig config;

    // Display bridge
    DisplayBridge display;

    // Input bridge
    InputBridge input;

    // Paths
    std::string data_dir;
    std::string cache_dir;
    std::string qemu_binary_path;
    std::string system_image_path;
    std::string data_image_path;
    std::string kernel_path;

    // Callbacks
    JavaVM* jvm = nullptr;
    jobject callback_ref = nullptr;
    jmethodID on_vm_state_changed = nullptr;
    jmethodID on_vm_error = nullptr;
    jmethodID on_display_ready = nullptr;
};

static VmState g_vm;

// =============================================================================
// Helper Functions
// =============================================================================

static JNIEnv* get_env() {
    JNIEnv* env = nullptr;
    if (g_vm.jvm) {
        g_vm.jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (!env) {
            g_vm.jvm->AttachCurrentThread(&env, nullptr);
        }
    }
    return env;
}

static void notify_state_changed(int state) {
    JNIEnv* env = get_env();
    if (env && g_vm.callback_ref && g_vm.on_vm_state_changed) {
        env->CallVoidMethod(g_vm.callback_ref, g_vm.on_vm_state_changed, state);
    }
}

static void notify_error(const std::string& error) {
    JNIEnv* env = get_env();
    if (env && g_vm.callback_ref && g_vm.on_vm_error) {
        jstring jerror = env->NewStringUTF(error.c_str());
        env->CallVoidMethod(g_vm.callback_ref, g_vm.on_vm_error, jerror);
        env->DeleteLocalRef(jerror);
    }
}

static bool file_exists(const std::string& path) {
    struct stat st;
    return stat(path.c_str(), &st) == 0;
}

// =============================================================================
// QEMU Process Management
// =============================================================================

/**
 * Build QEMU command line arguments for launching the minimal Android VM.
 *
 * Key decisions:
 * - Use virtio devices for best performance (virtio-gpu, virtio-input, virtio-blk)
 * - No audio, no USB passthrough — keep it minimal
 * - Memory and CPU configurable from Kotlin side
 * - KVM acceleration when /dev/kvm is available
 */
static std::vector<std::string> build_qemu_args(const VmConfig& cfg) {
    std::vector<std::string> args;

    args.push_back(g_vm.qemu_binary_path);

    // Machine type
    args.push_back("-machine");
    args.push_back("virt");

    // CPU
    args.push_back("-cpu");
    args.push_back(cfg.cpu_model.empty() ? "max" : cfg.cpu_model);

    args.push_back("-smp");
    args.push_back(std::to_string(cfg.cpu_cores));

    // Memory
    args.push_back("-m");
    args.push_back(std::to_string(cfg.ram_mb));

    // KVM acceleration if available
    if (cfg.enable_kvm && access("/dev/kvm", R_OK | W_OK) == 0) {
        args.push_back("-enable-kvm");
        LOGI("KVM acceleration enabled");
    } else {
        // TCG (software emulation) fallback
        args.push_back("-accel");
        args.push_back("tcg,thread=multi");
        LOGI("Using TCG software emulation (KVM not available)");
    }

    // Kernel
    if (!g_vm.kernel_path.empty() && file_exists(g_vm.kernel_path)) {
        args.push_back("-kernel");
        args.push_back(g_vm.kernel_path);

        // Kernel command line for minimal Android boot
        args.push_back("-append");
        args.push_back(
            "console=ttyAMA0 "
            "androidboot.hardware=ranchu "
            "androidboot.serialno=NEXTVM0001 "
            "androidboot.first_api_level=35 "
            "androidboot.selinux=permissive "
            "printk.devkmsg=on "
            "loop.max_part=7 "
            "quiet"
        );
    }

    // System image (read-only)
    if (file_exists(g_vm.system_image_path)) {
        args.push_back("-drive");
        args.push_back(
            "file=" + g_vm.system_image_path +
            ",format=raw,if=none,id=system,readonly=on"
        );
        args.push_back("-device");
        args.push_back("virtio-blk-device,drive=system");
    }

    // Data image (read-write, for app installation)
    if (file_exists(g_vm.data_image_path)) {
        args.push_back("-drive");
        args.push_back(
            "file=" + g_vm.data_image_path +
            ",format=qcow2,if=none,id=userdata"
        );
        args.push_back("-device");
        args.push_back("virtio-blk-device,drive=userdata");
    }

    // VirtIO GPU (for display output)
    args.push_back("-device");
    args.push_back("virtio-gpu-device");

    // VirtIO input (touch screen)
    args.push_back("-device");
    args.push_back("virtio-input-host-device");

    // VirtIO keyboard
    args.push_back("-device");
    args.push_back("virtio-keyboard-device");

    // Network (user mode NAT — guest can access internet through host)
    args.push_back("-netdev");
    args.push_back("user,id=net0");
    args.push_back("-device");
    args.push_back("virtio-net-device,netdev=net0");

    // ADB bridge (forward guest ADB to host port for app management)
    args.push_back("-netdev");
    args.push_back(
        "user,id=adb,hostfwd=tcp::" +
        std::to_string(cfg.adb_port) +
        "-:5555"
    );

    // No default devices we don't need
    args.push_back("-nodefaults");
    args.push_back("-no-user-config");

    // Serial console for debugging
    args.push_back("-serial");
    args.push_back("stdio");

    // Monitor via unix socket (for VM control commands)
    std::string monitor_socket = g_vm.data_dir + "/qemu-monitor.sock";
    args.push_back("-monitor");
    args.push_back("unix:" + monitor_socket + ",server,nowait");

    // Display output via VNC on localhost (we'll capture this)
    args.push_back("-vnc");
    args.push_back("localhost:" + std::to_string(cfg.vnc_display));

    return args;
}

/**
 * Main QEMU execution thread.
 * Forks a child process to run QEMU and monitors its lifecycle.
 */
static void qemu_thread_func() {
    LOGI("QEMU thread started");
    notify_state_changed(2); // STATE_BOOTING

    auto args = build_qemu_args(g_vm.config);

    // Convert to C-style argv
    std::vector<const char*> argv;
    for (const auto& arg : args) {
        argv.push_back(arg.c_str());
    }
    argv.push_back(nullptr);

    LOGI("Starting QEMU with %zu arguments", args.size());
    for (size_t i = 0; i < args.size(); i++) {
        LOGD("  argv[%zu] = %s", i, args[i].c_str());
    }

    // Fork and exec QEMU
    pid_t pid = fork();

    if (pid < 0) {
        LOGE("Failed to fork QEMU process: %s", strerror(errno));
        notify_error("Failed to start VM: fork failed");
        g_vm.running.store(false);
        notify_state_changed(0); // STATE_STOPPED
        return;
    }

    if (pid == 0) {
        // Child process — exec QEMU
        execv(g_vm.qemu_binary_path.c_str(),
              const_cast<char* const*>(argv.data()));
        // If we get here, exec failed
        _exit(127);
    }

    // Parent process
    g_vm.qemu_pid = pid;
    LOGI("QEMU started with PID %d", pid);
    notify_state_changed(3); // STATE_RUNNING

    // Wait for QEMU to exit
    int status = 0;
    while (g_vm.running.load()) {
        pid_t result = waitpid(pid, &status, WNOHANG);
        if (result == pid) {
            // QEMU exited
            if (WIFEXITED(status)) {
                LOGI("QEMU exited with code %d", WEXITSTATUS(status));
            } else if (WIFSIGNALED(status)) {
                LOGW("QEMU killed by signal %d", WTERMSIG(status));
            }
            break;
        } else if (result < 0 && errno != EINTR) {
            LOGE("waitpid error: %s", strerror(errno));
            break;
        }
        usleep(100000); // 100ms poll
    }

    g_vm.qemu_pid = -1;
    g_vm.running.store(false);
    g_vm.paused.store(false);
    notify_state_changed(0); // STATE_STOPPED
    LOGI("QEMU thread ended");
}

} // namespace nextvm

// =============================================================================
// JNI Exports
// =============================================================================

extern "C" {

using namespace nextvm;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    g_vm.jvm = vm;
    LOGI("NEXTVM QEMU bridge loaded");
    return JNI_VERSION_1_6;
}

/**
 * Initialize the VM engine with paths and configuration.
 */
JNIEXPORT jboolean JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeInit(
        JNIEnv* env, jobject /*thiz*/,
        jstring dataDir, jstring cacheDir) {

    std::lock_guard<std::mutex> lock(g_vm.mutex);

    if (g_vm.initialized.load()) {
        LOGW("VM engine already initialized");
        return JNI_TRUE;
    }

    const char* dataDirStr = env->GetStringUTFChars(dataDir, nullptr);
    const char* cacheDirStr = env->GetStringUTFChars(cacheDir, nullptr);

    g_vm.data_dir = dataDirStr;
    g_vm.cache_dir = cacheDirStr;

    env->ReleaseStringUTFChars(dataDir, dataDirStr);
    env->ReleaseStringUTFChars(cacheDir, cacheDirStr);

    // Set default paths
    g_vm.qemu_binary_path = g_vm.data_dir + "/qemu/qemu-system-aarch64";
    g_vm.system_image_path = g_vm.data_dir + "/images/system.img";
    g_vm.data_image_path = g_vm.data_dir + "/images/userdata.qcow2";
    g_vm.kernel_path = g_vm.data_dir + "/images/kernel";

    // Default config
    g_vm.config.cpu_cores = 2;
    g_vm.config.ram_mb = 512;
    g_vm.config.enable_kvm = true;
    g_vm.config.adb_port = 5556;
    g_vm.config.vnc_display = 1;

    g_vm.initialized.store(true);
    LOGI("VM engine initialized: data=%s", g_vm.data_dir.c_str());

    return JNI_TRUE;
}

/**
 * Set VM callback listener for state changes and errors.
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeSetCallback(
        JNIEnv* env, jobject /*thiz*/, jobject callback) {

    std::lock_guard<std::mutex> lock(g_vm.mutex);

    if (g_vm.callback_ref) {
        env->DeleteGlobalRef(g_vm.callback_ref);
    }

    g_vm.callback_ref = env->NewGlobalRef(callback);

    jclass cls = env->GetObjectClass(callback);
    g_vm.on_vm_state_changed = env->GetMethodID(cls, "onVmStateChanged", "(I)V");
    g_vm.on_vm_error = env->GetMethodID(cls, "onVmError", "(Ljava/lang/String;)V");
    g_vm.on_display_ready = env->GetMethodID(cls, "onDisplayReady", "(II)V");
}

/**
 * Configure VM parameters (CPU, RAM, etc.)
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeConfigureVm(
        JNIEnv* /*env*/, jobject /*thiz*/,
        jint cpuCores, jint ramMb, jboolean enableKvm,
        jint adbPort, jint vncDisplay) {

    std::lock_guard<std::mutex> lock(g_vm.mutex);

    g_vm.config.cpu_cores = cpuCores;
    g_vm.config.ram_mb = ramMb;
    g_vm.config.enable_kvm = enableKvm;
    g_vm.config.adb_port = adbPort;
    g_vm.config.vnc_display = vncDisplay;

    LOGI("VM configured: cores=%d, ram=%dMB, kvm=%d", cpuCores, ramMb, enableKvm);
}

/**
 * Set custom image paths for system, data, and kernel.
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeSetImagePaths(
        JNIEnv* env, jobject /*thiz*/,
        jstring systemImg, jstring dataImg, jstring kernel) {

    std::lock_guard<std::mutex> lock(g_vm.mutex);

    if (systemImg) {
        const char* s = env->GetStringUTFChars(systemImg, nullptr);
        g_vm.system_image_path = s;
        env->ReleaseStringUTFChars(systemImg, s);
    }
    if (dataImg) {
        const char* s = env->GetStringUTFChars(dataImg, nullptr);
        g_vm.data_image_path = s;
        env->ReleaseStringUTFChars(dataImg, s);
    }
    if (kernel) {
        const char* s = env->GetStringUTFChars(kernel, nullptr);
        g_vm.kernel_path = s;
        env->ReleaseStringUTFChars(kernel, s);
    }

    LOGI("Image paths updated: system=%s, data=%s, kernel=%s",
         g_vm.system_image_path.c_str(),
         g_vm.data_image_path.c_str(),
         g_vm.kernel_path.c_str());
}

/**
 * Start the VM. Launches QEMU in a separate thread.
 */
JNIEXPORT jboolean JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeStartVm(
        JNIEnv* /*env*/, jobject /*thiz*/) {

    std::lock_guard<std::mutex> lock(g_vm.mutex);

    if (!g_vm.initialized.load()) {
        LOGE("Cannot start VM: not initialized");
        return JNI_FALSE;
    }

    if (g_vm.running.load()) {
        LOGW("VM already running");
        return JNI_FALSE;
    }

    // Verify required files exist
    if (!file_exists(g_vm.qemu_binary_path)) {
        LOGE("QEMU binary not found: %s", g_vm.qemu_binary_path.c_str());
        notify_error("QEMU binary not found. Please download VM runtime first.");
        return JNI_FALSE;
    }

    if (!file_exists(g_vm.system_image_path)) {
        LOGE("System image not found: %s", g_vm.system_image_path.c_str());
        notify_error("System image not found. Please download VM image first.");
        return JNI_FALSE;
    }

    g_vm.running.store(true);
    notify_state_changed(1); // STATE_STARTING

    // Launch QEMU in background thread
    if (g_vm.qemu_thread.joinable()) {
        g_vm.qemu_thread.join();
    }
    g_vm.qemu_thread = std::thread(qemu_thread_func);

    return JNI_TRUE;
}

/**
 * Stop the VM gracefully.
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeStopVm(
        JNIEnv* /*env*/, jobject /*thiz*/) {

    std::lock_guard<std::mutex> lock(g_vm.mutex);

    if (!g_vm.running.load()) {
        return;
    }

    LOGI("Stopping VM...");
    g_vm.running.store(false);

    // Send SIGTERM to QEMU for graceful shutdown
    if (g_vm.qemu_pid > 0) {
        kill(g_vm.qemu_pid, SIGTERM);

        // Wait up to 5 seconds for graceful shutdown
        for (int i = 0; i < 50; i++) {
            int status;
            if (waitpid(g_vm.qemu_pid, &status, WNOHANG) == g_vm.qemu_pid) {
                LOGI("QEMU stopped gracefully");
                g_vm.qemu_pid = -1;
                break;
            }
            usleep(100000);
        }

        // Force kill if still running
        if (g_vm.qemu_pid > 0) {
            LOGW("Force killing QEMU");
            kill(g_vm.qemu_pid, SIGKILL);
            waitpid(g_vm.qemu_pid, nullptr, 0);
            g_vm.qemu_pid = -1;
        }
    }

    if (g_vm.qemu_thread.joinable()) {
        g_vm.qemu_thread.join();
    }

    notify_state_changed(0); // STATE_STOPPED
}

/**
 * Pause the VM (freeze guest CPU).
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativePauseVm(
        JNIEnv* /*env*/, jobject /*thiz*/) {

    if (g_vm.running.load() && g_vm.qemu_pid > 0) {
        kill(g_vm.qemu_pid, SIGSTOP);
        g_vm.paused.store(true);
        notify_state_changed(4); // STATE_PAUSED
        LOGI("VM paused");
    }
}

/**
 * Resume a paused VM.
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeResumeVm(
        JNIEnv* /*env*/, jobject /*thiz*/) {

    if (g_vm.paused.load() && g_vm.qemu_pid > 0) {
        kill(g_vm.qemu_pid, SIGCONT);
        g_vm.paused.store(false);
        notify_state_changed(3); // STATE_RUNNING
        LOGI("VM resumed");
    }
}

/**
 * Get current VM state.
 */
JNIEXPORT jint JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeGetVmState(
        JNIEnv* /*env*/, jobject /*thiz*/) {

    if (!g_vm.initialized.load()) return -1;
    if (g_vm.paused.load()) return 4;
    if (g_vm.running.load()) return 3;
    return 0;
}

/**
 * Check if KVM hardware acceleration is available.
 */
JNIEXPORT jboolean JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeIsKvmAvailable(
        JNIEnv* /*env*/, jobject /*thiz*/) {

    return access("/dev/kvm", R_OK | W_OK) == 0 ? JNI_TRUE : JNI_FALSE;
}

/**
 * Send touch event to the guest VM.
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeSendTouchEvent(
        JNIEnv* /*env*/, jobject /*thiz*/,
        jint action, jint x, jint y, jint pointerId) {

    g_vm.input.send_touch(action, x, y, pointerId);
}

/**
 * Send key event to the guest VM.
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeSendKeyEvent(
        JNIEnv* /*env*/, jobject /*thiz*/,
        jint keyCode, jboolean pressed) {

    g_vm.input.send_key(keyCode, pressed);
}

/**
 * Set the display surface for rendering guest framebuffer.
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeSetSurface(
        JNIEnv* env, jobject /*thiz*/, jobject surface) {

    if (surface) {
        ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
        g_vm.display.set_window(window);
        LOGI("Display surface set");
    } else {
        g_vm.display.set_window(nullptr);
        LOGI("Display surface cleared");
    }
}

/**
 * Cleanup all resources.
 */
JNIEXPORT void JNICALL
Java_com_nextvm_core_vm_engine_QemuBridge_nativeCleanup(
        JNIEnv* env, jobject /*thiz*/) {

    std::lock_guard<std::mutex> lock(g_vm.mutex);

    // Stop VM if running
    if (g_vm.running.load()) {
        g_vm.running.store(false);
        if (g_vm.qemu_pid > 0) {
            kill(g_vm.qemu_pid, SIGKILL);
            waitpid(g_vm.qemu_pid, nullptr, 0);
        }
    }

    if (g_vm.qemu_thread.joinable()) {
        g_vm.qemu_thread.join();
    }

    if (g_vm.callback_ref) {
        env->DeleteGlobalRef(g_vm.callback_ref);
        g_vm.callback_ref = nullptr;
    }

    g_vm.display.cleanup();
    g_vm.input.cleanup();
    g_vm.initialized.store(false);

    LOGI("VM engine cleaned up");
}

} // extern "C"
