package com.nextvm.core.vm.engine

import android.content.Context
import android.view.Surface
import com.nextvm.core.vm.config.VmConfig
import com.nextvm.core.vm.image.ImageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * High-level VM engine that manages the full lifecycle of the QEMU virtual machine.
 *
 * This is the main entry point for the VM subsystem. It coordinates:
 * - QEMU native bridge initialization
 * - VM image management (download, extract, verify)
 * - VM lifecycle (start, stop, pause, resume)
 * - Display and input forwarding
 * - ADB bridge for app management in guest OS
 *
 * Usage:
 * ```
 * vmEngine.initialize()
 * vmEngine.configure(VmConfig.MID_RANGE)
 * vmEngine.start()
 * // ... VM is running, apps can be installed via ADB bridge
 * vmEngine.stop()
 * ```
 */
@Singleton
class VmEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val imageManager: ImageManager,
) : VmCallback {

    private val bridge = QemuBridge()

    private val _state = MutableStateFlow(VmState.STOPPED)
    val state: StateFlow<VmState> = _state.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _kvmAvailable = MutableStateFlow(false)
    val kvmAvailable: StateFlow<Boolean> = _kvmAvailable.asStateFlow()

    private var currentConfig: VmConfig = VmConfig.MID_RANGE
    private var initialized = false

    /**
     * Initialize the VM engine. Must be called before any other operations.
     */
    fun initialize(): Boolean {
        if (initialized) return true

        val dataDir = context.filesDir.absolutePath
        val cacheDir = context.cacheDir.absolutePath

        val result = bridge.nativeInit(dataDir, cacheDir)
        if (result) {
            bridge.nativeSetCallback(this)
            _kvmAvailable.value = bridge.nativeIsKvmAvailable()
            initialized = true
            Timber.i("VM engine initialized. KVM available: ${_kvmAvailable.value}")
        } else {
            Timber.e("Failed to initialize VM engine")
        }

        return result
    }

    /**
     * Configure VM parameters. Can be called before or while VM is stopped.
     */
    fun configure(config: VmConfig) {
        currentConfig = config
        bridge.nativeConfigureVm(
            cpuCores = config.cpuCores,
            ramMb = config.ramMb,
            enableKvm = config.enableKvm,
            adbPort = config.adbPort,
            vncDisplay = config.vncDisplay,
        )
        Timber.i("VM configured: ${config.cpuCores} cores, ${config.ramMb}MB RAM")
    }

    /**
     * Check if the VM runtime (QEMU binary + system image) is ready.
     */
    suspend fun isRuntimeReady(): Boolean {
        return imageManager.isSystemImageReady() && imageManager.isQemuBinaryReady()
    }

    /**
     * Download and prepare the VM runtime if not already available.
     * Returns a Flow of download progress (0-100).
     */
    suspend fun prepareRuntime() = imageManager.prepareRuntime()

    /**
     * Start the virtual machine.
     */
    fun start(): Boolean {
        if (!initialized) {
            Timber.e("Cannot start VM: not initialized")
            return false
        }

        if (_state.value == VmState.RUNNING || _state.value == VmState.BOOTING) {
            Timber.w("VM already running")
            return false
        }

        // Apply image paths
        bridge.nativeSetImagePaths(
            systemImg = imageManager.systemImagePath,
            dataImg = imageManager.dataImagePath,
            kernel = imageManager.kernelPath,
        )

        // Apply config
        configure(currentConfig)

        return bridge.nativeStartVm()
    }

    /**
     * Stop the virtual machine gracefully.
     */
    fun stop() {
        bridge.nativeStopVm()
    }

    /**
     * Pause the virtual machine (freeze guest CPU).
     */
    fun pause() {
        bridge.nativePauseVm()
    }

    /**
     * Resume a paused virtual machine.
     */
    fun resume() {
        bridge.nativeResumeVm()
    }

    /**
     * Set the Android Surface for rendering guest display.
     */
    fun setSurface(surface: Surface?) {
        bridge.nativeSetSurface(surface)
    }

    /**
     * Forward a touch event from the host app to the guest VM.
     */
    fun sendTouchEvent(action: Int, x: Int, y: Int, pointerId: Int = 0) {
        bridge.nativeSendTouchEvent(action, x, y, pointerId)
    }

    /**
     * Forward a key event from the host app to the guest VM.
     */
    fun sendKeyEvent(keyCode: Int, pressed: Boolean) {
        bridge.nativeSendKeyEvent(keyCode, pressed)
    }

    /**
     * Get ADB port for connecting to the guest OS.
     * Used by [AppInstaller] to install/manage apps in the VM.
     */
    fun getAdbPort(): Int = currentConfig.adbPort

    /**
     * Clean up all VM resources.
     */
    fun cleanup() {
        bridge.nativeCleanup()
        initialized = false
        _state.value = VmState.STOPPED
    }

    // -- VmCallback implementation (called from native) --

    override fun onVmStateChanged(state: Int) {
        val vmState = VmState.fromCode(state)
        _state.value = vmState
        Timber.i("VM state changed: $vmState")
    }

    override fun onVmError(error: String) {
        _error.value = error
        Timber.e("VM error: $error")
    }

    override fun onDisplayReady(width: Int, height: Int) {
        Timber.i("Guest display ready: ${width}x${height}")
    }
}
