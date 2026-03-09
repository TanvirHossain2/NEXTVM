package com.nextvm.core.vm.engine

import android.view.Surface
import timber.log.Timber

/**
 * JNI bridge to the native QEMU VM engine.
 *
 * This class maps 1:1 with the native functions in qemu_bridge.cpp.
 * Use [VmEngine] for higher-level VM management.
 */
internal class QemuBridge {

    companion object {
        init {
            try {
                System.loadLibrary("nextvm-qemu-bridge")
                Timber.i("QEMU bridge native library loaded")
            } catch (e: UnsatisfiedLinkError) {
                Timber.e(e, "Failed to load QEMU bridge library")
            }
        }
    }

    // -- Lifecycle --
    external fun nativeInit(dataDir: String, cacheDir: String): Boolean
    external fun nativeSetCallback(callback: VmCallback)
    external fun nativeStartVm(): Boolean
    external fun nativeStopVm()
    external fun nativePauseVm()
    external fun nativeResumeVm()
    external fun nativeCleanup()
    external fun nativeGetVmState(): Int

    // -- Configuration --
    external fun nativeConfigureVm(
        cpuCores: Int,
        ramMb: Int,
        enableKvm: Boolean,
        adbPort: Int,
        vncDisplay: Int,
    )

    external fun nativeSetImagePaths(
        systemImg: String?,
        dataImg: String?,
        kernel: String?,
    )

    // -- Display --
    external fun nativeSetSurface(surface: Surface?)

    // -- Input --
    external fun nativeSendTouchEvent(action: Int, x: Int, y: Int, pointerId: Int)
    external fun nativeSendKeyEvent(keyCode: Int, pressed: Boolean)

    // -- Query --
    external fun nativeIsKvmAvailable(): Boolean
}

/**
 * Callback interface for VM state changes.
 * Called from native code — method signatures must match JNI expectations.
 */
interface VmCallback {
    fun onVmStateChanged(state: Int)
    fun onVmError(error: String)
    fun onDisplayReady(width: Int, height: Int)
}
