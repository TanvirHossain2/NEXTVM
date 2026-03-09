package com.nextvm.core.vm.bridge

import com.nextvm.core.vm.engine.VmEngine
import com.nextvm.core.vm.engine.VmState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.BufferedReader
import java.io.InputStreamReader
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ADB bridge for managing apps inside the guest VM.
 *
 * Since the guest is a real (minimal) Android OS, we use ADB protocol
 * to communicate with it. QEMU forwards guest's ADB port to localhost.
 *
 * This allows:
 * - Installing APKs in the guest
 * - Listing installed apps
 * - Launching apps
 * - Uninstalling apps
 * - Running shell commands in guest
 *
 * Connection:
 *   Host App → localhost:{adbPort} → QEMU NAT → Guest :5555 → Guest adbd
 */
@Singleton
class AdbBridge @Inject constructor(
    private val vmEngine: VmEngine,
) {
    private val adbHost = "localhost"
    private val adbPort: Int get() = vmEngine.getAdbPort()

    /**
     * Wait for guest ADB to become available after VM boot.
     * The guest needs time to boot and start adbd.
     */
    suspend fun waitForConnection(timeoutMs: Long = 60_000): Boolean = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()

        while (System.currentTimeMillis() - startTime < timeoutMs) {
            if (vmEngine.state.value != VmState.RUNNING &&
                vmEngine.state.value != VmState.BOOTING
            ) {
                Timber.w("VM not running, cannot connect ADB")
                return@withContext false
            }

            val result = executeAdbCommand("devices")
            if (result.success && result.output.contains("device")) {
                Timber.i("ADB connection established")
                return@withContext true
            }

            delay(2000) // Check every 2 seconds
        }

        Timber.e("ADB connection timeout")
        false
    }

    /**
     * Install an APK file into the guest VM.
     */
    suspend fun installApk(apkPath: String): AdbResult = withContext(Dispatchers.IO) {
        Timber.i("Installing APK: $apkPath")
        executeAdbCommand("install", "-r", apkPath)
    }

    /**
     * Uninstall a package from the guest VM.
     */
    suspend fun uninstallPackage(packageName: String): AdbResult = withContext(Dispatchers.IO) {
        Timber.i("Uninstalling: $packageName")
        executeAdbCommand("uninstall", packageName)
    }

    /**
     * Launch an app in the guest VM by package name.
     */
    suspend fun launchApp(packageName: String): AdbResult = withContext(Dispatchers.IO) {
        Timber.i("Launching: $packageName")
        executeShellCommand(
            "monkey", "-p", packageName,
            "-c", "android.intent.category.LAUNCHER", "1"
        )
    }

    /**
     * List all installed packages in the guest VM.
     */
    suspend fun listPackages(): List<String> = withContext(Dispatchers.IO) {
        val result = executeShellCommand("pm", "list", "packages", "-3")
        if (result.success) {
            result.output.lines()
                .filter { it.startsWith("package:") }
                .map { it.removePrefix("package:").trim() }
        } else {
            emptyList()
        }
    }

    /**
     * Get info about a specific package.
     */
    suspend fun getPackageInfo(packageName: String): AdbResult = withContext(Dispatchers.IO) {
        executeShellCommand("dumpsys", "package", packageName)
    }

    /**
     * Force stop an app in the guest.
     */
    suspend fun forceStopApp(packageName: String): AdbResult = withContext(Dispatchers.IO) {
        executeShellCommand("am", "force-stop", packageName)
    }

    /**
     * Push a file from host to guest filesystem.
     */
    suspend fun pushFile(localPath: String, remotePath: String): AdbResult =
        withContext(Dispatchers.IO) {
            executeAdbCommand("push", localPath, remotePath)
        }

    /**
     * Execute a shell command in the guest VM.
     */
    suspend fun executeShellCommand(vararg args: String): AdbResult = withContext(Dispatchers.IO) {
        executeAdbCommand("shell", *args)
    }

    /**
     * Execute an ADB command targeting the guest VM.
     */
    private fun executeAdbCommand(vararg args: String): AdbResult {
        return try {
            val command = mutableListOf(
                "adb", "-H", adbHost, "-P", adbPort.toString()
            ).apply {
                addAll(args)
            }

            val process = ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()

            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val output = reader.readText()
            val exitCode = process.waitFor()

            AdbResult(
                success = exitCode == 0,
                exitCode = exitCode,
                output = output.trim(),
            )
        } catch (e: Exception) {
            Timber.e(e, "ADB command failed: ${args.joinToString(" ")}")
            AdbResult(
                success = false,
                exitCode = -1,
                output = e.message ?: "Unknown error",
            )
        }
    }
}

/**
 * Result of an ADB command execution.
 */
data class AdbResult(
    val success: Boolean,
    val exitCode: Int,
    val output: String,
)
