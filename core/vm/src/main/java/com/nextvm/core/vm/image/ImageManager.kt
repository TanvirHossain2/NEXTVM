package com.nextvm.core.vm.image

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages VM disk images and QEMU binaries.
 *
 * Responsibilities:
 * - Verify/extract pre-bundled minimal Android system image
 * - Create and manage user data image (qcow2 format)
 * - Provide paths to kernel, system.img, userdata.qcow2
 * - Handle image downloads for first-time setup
 *
 * Image layout:
 * ```
 * {filesDir}/
 * ├── qemu/
 * │   └── qemu-system-aarch64     (QEMU binary)
 * └── images/
 *     ├── kernel                   (Linux kernel)
 *     ├── system.img               (Minimal Android - read only)
 *     └── userdata.qcow2           (User data - apps installed here)
 * ```
 */
@Singleton
class ImageManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val baseDir = File(context.filesDir, "vm")
    private val imagesDir = File(baseDir, "images")
    private val qemuDir = File(baseDir, "qemu")

    val systemImagePath: String get() = File(imagesDir, "system.img").absolutePath
    val dataImagePath: String get() = File(imagesDir, "userdata.qcow2").absolutePath
    val kernelPath: String get() = File(imagesDir, "kernel").absolutePath
    val qemuBinaryPath: String get() = File(qemuDir, "qemu-system-aarch64").absolutePath

    init {
        imagesDir.mkdirs()
        qemuDir.mkdirs()
    }

    /**
     * Check if the minimal Android system image is available and valid.
     */
    suspend fun isSystemImageReady(): Boolean {
        val systemImg = File(systemImagePath)
        val kernel = File(kernelPath)
        return systemImg.exists() && systemImg.length() > 0 &&
                kernel.exists() && kernel.length() > 0
    }

    /**
     * Check if QEMU binary is available and executable.
     */
    suspend fun isQemuBinaryReady(): Boolean {
        val binary = File(qemuBinaryPath)
        return binary.exists() && binary.canExecute()
    }

    /**
     * Check if user data image exists, create if not.
     */
    suspend fun ensureDataImage() {
        val dataImg = File(dataImagePath)
        if (!dataImg.exists()) {
            createDataImage(dataImg)
        }
    }

    /**
     * Create a new qcow2 user data image for app storage.
     * Uses qemu-img to create a sparse image.
     */
    private fun createDataImage(file: File) {
        Timber.i("Creating user data image: ${file.absolutePath}")

        val qemuImg = File(qemuDir, "qemu-img")
        if (qemuImg.exists() && qemuImg.canExecute()) {
            // Use qemu-img to create a proper qcow2 image
            val process = ProcessBuilder(
                qemuImg.absolutePath, "create",
                "-f", "qcow2",
                file.absolutePath,
                "4G" // 4GB sparse data partition
            ).start()

            val exitCode = process.waitFor()
            if (exitCode == 0) {
                Timber.i("Data image created: 4GB qcow2")
                return
            }
            Timber.w("qemu-img failed with exit code $exitCode")
        }

        // Fallback: create a raw sparse image
        Timber.i("Creating raw sparse data image (fallback)")
        file.createNewFile()
        val raf = java.io.RandomAccessFile(file, "rw")
        raf.setLength(4L * 1024 * 1024 * 1024) // 4GB sparse
        raf.close()
    }

    /**
     * Prepare the VM runtime — download/extract QEMU binary and system image.
     * Emits progress (0-100).
     */
    fun prepareRuntime(): Flow<Int> = flow {
        emit(0)

        // Step 1: Extract QEMU binary from assets if bundled
        if (!isQemuBinaryReady()) {
            extractAssetIfExists("qemu/qemu-system-aarch64", File(qemuBinaryPath))
            emit(30)
        } else {
            emit(30)
        }

        // Step 2: Extract kernel from assets
        val kernelFile = File(kernelPath)
        if (!kernelFile.exists()) {
            extractAssetIfExists("images/kernel", kernelFile)
            emit(50)
        } else {
            emit(50)
        }

        // Step 3: Extract system image from assets
        val systemImg = File(systemImagePath)
        if (!systemImg.exists()) {
            extractAssetIfExists("images/system.img", systemImg)
            emit(80)
        } else {
            emit(80)
        }

        // Step 4: Create data image
        ensureDataImage()
        emit(90)

        // Step 5: Verify everything
        val ready = isSystemImageReady() && isQemuBinaryReady()
        if (ready) {
            Timber.i("VM runtime ready")
            emit(100)
        } else {
            Timber.e("VM runtime preparation failed — images not found")
            emit(-1) // Error indicator
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Extract a file from APK assets to local storage.
     */
    private fun extractAssetIfExists(assetPath: String, targetFile: File) {
        try {
            context.assets.open(assetPath).use { input ->
                targetFile.parentFile?.mkdirs()
                targetFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 8192)
                }
            }
            // Make executable if it's a binary
            if (assetPath.contains("qemu")) {
                targetFile.setExecutable(true)
            }
            Timber.i("Extracted asset: $assetPath → ${targetFile.absolutePath}")
        } catch (e: Exception) {
            Timber.w("Asset not found: $assetPath (will need external download)")
        }
    }

    /**
     * Get total size of all VM images on disk.
     */
    fun getTotalImageSizeBytes(): Long {
        return imagesDir.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() } +
                qemuDir.walkTopDown()
                    .filter { it.isFile }
                    .sumOf { it.length() }
    }

    /**
     * Delete all VM images and data (factory reset).
     */
    fun deleteAllImages() {
        Timber.w("Deleting all VM images")
        imagesDir.deleteRecursively()
        imagesDir.mkdirs()
    }
}
