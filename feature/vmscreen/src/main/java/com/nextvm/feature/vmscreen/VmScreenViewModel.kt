package com.nextvm.feature.vmscreen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nextvm.core.vm.bridge.VmAppManager
import com.nextvm.core.vm.bridge.VmInstalledApp
import com.nextvm.core.vm.config.VmConfig
import com.nextvm.core.vm.engine.VmEngine
import com.nextvm.core.vm.engine.VmState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * ViewModel for the VM display screen.
 *
 * Manages the VM lifecycle and provides UI state for:
 * - VM status (stopped, booting, running, paused)
 * - Runtime download progress
 * - Guest display rendering
 * - Installed apps in guest
 */
@HiltViewModel
class VmScreenViewModel @Inject constructor(
    private val vmEngine: VmEngine,
    private val vmAppManager: VmAppManager,
) : ViewModel() {

    private val _runtimeProgress = MutableStateFlow(-1) // -1 = not started
    val runtimeProgress: StateFlow<Int> = _runtimeProgress.asStateFlow()

    val uiState: StateFlow<VmScreenUiState> = combine(
        vmEngine.state,
        vmEngine.error,
        vmAppManager.installedApps,
        _runtimeProgress,
    ) { vmState, error, apps, progress ->
        VmScreenUiState(
            vmState = vmState,
            error = error,
            installedApps = apps,
            runtimeProgress = progress,
            kvmAvailable = vmEngine.kvmAvailable.value,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        VmScreenUiState(),
    )

    init {
        initializeEngine()
    }

    private fun initializeEngine() {
        viewModelScope.launch {
            vmEngine.initialize()

            // Auto-detect best config for this device
            val runtime = Runtime.getRuntime()
            val totalRam = runtime.maxMemory() / (1024 * 1024) // Approximate
            vmEngine.configure(VmConfig.autoDetect(totalRam))

            // Check if runtime is ready
            if (!vmEngine.isRuntimeReady()) {
                Timber.i("VM runtime not ready, starting preparation...")
                vmEngine.prepareRuntime().collect { progress ->
                    _runtimeProgress.value = progress
                }
            } else {
                _runtimeProgress.value = 100
            }
        }
    }

    fun startVm() {
        viewModelScope.launch {
            if (_runtimeProgress.value != 100) {
                Timber.w("Cannot start VM: runtime not ready")
                return@launch
            }
            vmEngine.start()
        }
    }

    fun stopVm() {
        vmEngine.stop()
    }

    fun pauseVm() {
        vmEngine.pause()
    }

    fun resumeVm() {
        vmEngine.resume()
    }

    fun installApk(apkPath: String) {
        viewModelScope.launch {
            vmAppManager.installFromHost(apkPath)
        }
    }

    fun cloneApp(packageName: String) {
        viewModelScope.launch {
            vmAppManager.cloneFromHost(packageName)
        }
    }

    fun launchGuestApp(packageName: String) {
        viewModelScope.launch {
            vmAppManager.launchApp(packageName)
        }
    }

    fun uninstallGuestApp(packageName: String) {
        viewModelScope.launch {
            vmAppManager.uninstallApp(packageName)
        }
    }

    override fun onCleared() {
        vmEngine.stop()
        super.onCleared()
    }
}

data class VmScreenUiState(
    val vmState: VmState = VmState.STOPPED,
    val error: String? = null,
    val installedApps: List<VmInstalledApp> = emptyList(),
    val runtimeProgress: Int = -1,
    val kvmAvailable: Boolean = false,
)
