package com.nextvm.core.vm.bridge

import android.content.Context
import android.content.pm.PackageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages apps inside the guest VM through the ADB bridge.
 *
 * Provides a higher-level API over AdbBridge for:
 * - Copying APKs from host to guest and installing
 * - Tracking installed apps with their info
 * - Launching apps in the guest
 */
@Singleton
class VmAppManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val adbBridge: AdbBridge,
) {
    private val _installedApps = MutableStateFlow<List<VmInstalledApp>>(emptyList())
    val installedApps: StateFlow<List<VmInstalledApp>> = _installedApps.asStateFlow()

    /**
     * Install an APK from the host device into the guest VM.
     *
     * Process:
     * 1. Copy APK to guest via ADB push
     * 2. Install using pm install in guest
     * 3. Refresh installed apps list
     */
    suspend fun installFromHost(apkPath: String): Boolean {
        val apkFile = File(apkPath)
        if (!apkFile.exists()) {
            Timber.e("APK not found: $apkPath")
            return false
        }

        // Push APK to guest's tmp directory
        val guestTmpPath = "/data/local/tmp/${apkFile.name}"
        val pushResult = adbBridge.pushFile(apkPath, guestTmpPath)
        if (!pushResult.success) {
            Timber.e("Failed to push APK to guest: ${pushResult.output}")
            return false
        }

        // Install in guest
        val installResult = adbBridge.executeShellCommand(
            "pm", "install", "-r", guestTmpPath
        )

        // Cleanup tmp file
        adbBridge.executeShellCommand("rm", guestTmpPath)

        if (installResult.success && installResult.output.contains("Success")) {
            Timber.i("APK installed successfully in guest")
            refreshInstalledApps()
            return true
        }

        Timber.e("APK install failed: ${installResult.output}")
        return false
    }

    /**
     * Install an app from host by its package name.
     * Finds the APK on the host and installs it in the guest.
     */
    suspend fun cloneFromHost(packageName: String): Boolean {
        val hostPm = context.packageManager
        return try {
            @Suppress("DEPRECATION")
            val appInfo = hostPm.getApplicationInfo(packageName, 0)
            val apkPath = appInfo.sourceDir
            installFromHost(apkPath)
        } catch (e: PackageManager.NameNotFoundException) {
            Timber.e("Package not found on host: $packageName")
            false
        }
    }

    /**
     * Launch an app in the guest VM.
     */
    suspend fun launchApp(packageName: String): Boolean {
        val result = adbBridge.launchApp(packageName)
        return result.success
    }

    /**
     * Uninstall an app from the guest VM.
     */
    suspend fun uninstallApp(packageName: String): Boolean {
        val result = adbBridge.uninstallPackage(packageName)
        if (result.success) {
            refreshInstalledApps()
        }
        return result.success
    }

    /**
     * Force stop an app in the guest.
     */
    suspend fun forceStopApp(packageName: String): Boolean {
        return adbBridge.forceStopApp(packageName).success
    }

    /**
     * Refresh the list of installed apps from the guest.
     */
    suspend fun refreshInstalledApps() {
        val packages = adbBridge.listPackages()
        _installedApps.value = packages.map { pkg ->
            VmInstalledApp(packageName = pkg)
        }
        Timber.i("Guest has ${packages.size} installed apps")
    }
}

/**
 * Represents an app installed in the guest VM.
 */
data class VmInstalledApp(
    val packageName: String,
    val label: String? = null,
    val versionName: String? = null,
)
