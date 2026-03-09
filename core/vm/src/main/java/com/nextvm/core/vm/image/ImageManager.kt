package com.nextvm.core.vm.image

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages VM disk images and QEMU binaries.
 *
 * On first launch, downloads pre-built VM runtime from GitHub Releases:
 * - QEMU binary (cross-compiled for Android ARM64)
 * - Minimal Android system image
 * - Linux kernel (GKI ARM64)
 *
 * Image layout on device:
 * ```
 * {filesDir}/vm/
 * ├── qemu/
 * │   ├── qemu-system-aarch64     (QEMU VM binary)
 * │   └── qemu-img                (disk image tool)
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
    private val downloadDir = File(context.cacheDir, "vm-download")

    val systemImagePath: String get() = File(imagesDir, "system.img").absolutePath
    val dataImagePath: String get() = File(imagesDir, "userdata.qcow2").absolutePath
    val kernelPath: String get() = File(imagesDir, "kernel").absolutePath
    val qemuBinaryPath: String get() = File(qemuDir, "qemu-system-aarch64").absolutePath

    init {
        imagesDir.mkdirs()
        qemuDir.mkdirs()
        downloadDir.mkdirs()
    }

    companion object {
        /**
         * GitHub Release URLs for VM runtime artifacts.
         * These are built by the build-vm-runtime.yml GitHub Actions workflow
         * and uploaded as release assets.
         *
         * Update RELEASE_TAG when publishing new runtime versions.
         */
        private const val GITHUB_REPO = "TanvirHossain2/NEXTVM"
        private const val RELEASE_TAG = "vm-runtime-v1.0.0"

        private const val QEMU_ARCHIVE = "qemu-android-arm64.tar.gz"
        private const val ANDROID_IMAGE_ARCHIVE = "nextvm-android-image.tar.gz"

        private fun releaseUrl(asset: String): String =
            "https://github.com/$GITHUB_REPO/releases/download/$RELEASE_TAG/$asset"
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
     */
    private fun createDataImage(file: File) {
        Timber.i("Creating user data image: ${file.absolutePath}")

        val qemuImg = File(qemuDir, "qemu-img")
        if (qemuImg.exists() && qemuImg.canExecute()) {
            val process = ProcessBuilder(
                qemuImg.absolutePath, "create",
                "-f", "qcow2",
                file.absolutePath,
                "4G"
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
     * Prepare the VM runtime — download from GitHub Releases or extract from assets.
     * Emits progress (0-100), or -1 on error.
     *
     * Download flow:
     * 1. Check if already downloaded → skip
     * 2. Try to extract from bundled APK assets → fast, no internet needed
     * 3. Download from GitHub Releases → first-time setup, needs internet
     */
    fun prepareRuntime(): Flow<Int> = flow {
        emit(0)

        // =====================================================================
        // Step 1: QEMU binary (0% → 40%)
        // =====================================================================
        if (!isQemuBinaryReady()) {
            Timber.i("QEMU binary not found, preparing...")

            // Try assets first (if bundled in APK)
            val extracted = extractAssetIfExists("qemu/qemu-system-aarch64", File(qemuBinaryPath))

            if (!extracted) {
                // Download from GitHub Releases
                Timber.i("Downloading QEMU from GitHub Releases...")
                val archiveFile = File(downloadDir, QEMU_ARCHIVE)

                val downloadSuccess = downloadFile(
                    url = releaseUrl(QEMU_ARCHIVE),
                    target = archiveFile,
                    onProgress = { percent ->
                        // Map download progress (0-100) to our range (5-35)
                        // Not emitting here since we're in a lambda, but logging
                    }
                )

                if (downloadSuccess) {
                    emit(20)
                    // Extract tar.gz
                    extractTarGz(archiveFile, qemuDir)
                    // Make binaries executable
                    qemuDir.listFiles()?.forEach { it.setExecutable(true) }
                    // Also check nested arm64-v8a directory
                    File(qemuDir, "arm64-v8a").listFiles()?.forEach { file ->
                        file.setExecutable(true)
                        // Move to qemu root dir
                        file.renameTo(File(qemuDir, file.name))
                    }
                    archiveFile.delete()
                    Timber.i("QEMU extracted successfully")
                } else {
                    Timber.e("Failed to download QEMU binary")
                    emit(-1)
                    return@flow
                }
            }
        }
        emit(40)

        // =====================================================================
        // Step 2: Android system image + kernel (40% → 85%)
        // =====================================================================
        if (!isSystemImageReady()) {
            Timber.i("System image not found, preparing...")

            // Try assets first
            val kernelExtracted = extractAssetIfExists("images/kernel", File(kernelPath))
            val systemExtracted = extractAssetIfExists("images/system.img", File(systemImagePath))

            if (!kernelExtracted || !systemExtracted) {
                // Download from GitHub Releases
                Timber.i("Downloading Android image from GitHub Releases...")
                val archiveFile = File(downloadDir, ANDROID_IMAGE_ARCHIVE)

                val downloadSuccess = downloadFile(
                    url = releaseUrl(ANDROID_IMAGE_ARCHIVE),
                    target = archiveFile,
                )

                if (downloadSuccess) {
                    emit(70)
                    extractTarGz(archiveFile, imagesDir)
                    archiveFile.delete()
                    Timber.i("Android image extracted successfully")
                } else {
                    Timber.e("Failed to download Android image")
                    emit(-1)
                    return@flow
                }
            }
        }
        emit(85)

        // =====================================================================
        // Step 3: User data image (85% → 95%)
        // =====================================================================
        ensureDataImage()
        emit(95)

        // =====================================================================
        // Step 4: Verify everything (95% → 100%)
        // =====================================================================
        val ready = isSystemImageReady() && isQemuBinaryReady()
        if (ready) {
            Timber.i("VM runtime ready!")
            Timber.i("  QEMU: $qemuBinaryPath (${File(qemuBinaryPath).length() / 1024}KB)")
            Timber.i("  System: $systemImagePath (${File(systemImagePath).length() / 1024}KB)")
            Timber.i("  Kernel: $kernelPath (${File(kernelPath).length() / 1024}KB)")
            Timber.i("  Data: $dataImagePath")

            // Cleanup download cache
            downloadDir.deleteRecursively()
            downloadDir.mkdirs()

            emit(100)
        } else {
            Timber.e("VM runtime preparation failed")
            Timber.e("  System ready: ${isSystemImageReady()}")
            Timber.e("  QEMU ready: ${isQemuBinaryReady()}")
            emit(-1)
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Download a file from URL with retry support.
     * Returns true if download succeeded.
     */
    private fun downloadFile(
        url: String,
        target: File,
        maxRetries: Int = 3,
        onProgress: ((Int) -> Unit)? = null,
    ): Boolean {
        repeat(maxRetries) { attempt ->
            try {
                Timber.i("Download attempt ${attempt + 1}/$maxRetries: $url")

                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 30_000
                connection.readTimeout = 60_000
                connection.instanceFollowRedirects = true

                // Support resume if partial download exists
                if (target.exists() && attempt > 0) {
                    connection.setRequestProperty("Range", "bytes=${target.length()}-")
                }

                val responseCode = connection.responseCode
                if (responseCode !in 200..299) {
                    Timber.w("HTTP $responseCode for $url")
                    connection.disconnect()
                    if (attempt < maxRetries - 1) {
                        Thread.sleep((attempt + 1) * 2000L) // Exponential backoff
                    }
                    return@repeat
                }

                val totalSize = connection.contentLength.toLong()
                var downloadedSize = 0L

                BufferedInputStream(connection.inputStream, 65536).use { input ->
                    FileOutputStream(target, responseCode == 206).use { output ->
                        val buffer = ByteArray(65536)
                        var bytesRead: Int

                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                            downloadedSize += bytesRead

                            if (totalSize > 0) {
                                val percent = ((downloadedSize * 100) / totalSize).toInt()
                                onProgress?.invoke(percent)
                            }
                        }
                    }
                }

                connection.disconnect()
                Timber.i("Download complete: ${target.name} (${target.length() / 1024}KB)")
                return true

            } catch (e: Exception) {
                Timber.e(e, "Download failed (attempt ${attempt + 1})")
                if (attempt < maxRetries - 1) {
                    Thread.sleep((attempt + 1) * 2000L)
                }
            }
        }

        return false
    }

    /**
     * Extract a .tar.gz archive to a target directory.
     */
    private fun extractTarGz(archive: File, targetDir: File) {
        Timber.i("Extracting ${archive.name} to ${targetDir.absolutePath}")

        targetDir.mkdirs()

        // Use system tar command (available on all Android devices)
        val process = ProcessBuilder(
            "tar", "xzf", archive.absolutePath, "-C", targetDir.absolutePath
        ).redirectErrorStream(true).start()

        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()

        if (exitCode != 0) {
            Timber.w("tar extraction failed (code $exitCode): $output")
            // Fallback: try Java-based extraction
            extractTarGzJava(archive, targetDir)
        } else {
            Timber.i("Extraction complete")
        }
    }

    /**
     * Java-based tar.gz extraction fallback.
     */
    private fun extractTarGzJava(archive: File, targetDir: File) {
        Timber.i("Using Java-based tar.gz extraction")

        try {
            GZIPInputStream(archive.inputStream()).use { gzis ->
                // Simple tar extraction — handles basic tar format
                val buffer = ByteArray(512) // tar block size
                while (true) {
                    // Read tar header block
                    val headerRead = gzis.read(buffer, 0, 512)
                    if (headerRead < 512) break

                    // Check for end-of-archive (two zero blocks)
                    if (buffer.all { it == 0.toByte() }) break

                    // Parse filename (offset 0, 100 bytes)
                    val filename = String(buffer, 0, 100).trimEnd('\u0000').trim()
                    if (filename.isEmpty()) break

                    // Parse file size (offset 124, 12 bytes, octal)
                    val sizeStr = String(buffer, 124, 12).trimEnd('\u0000').trim()
                    val fileSize = if (sizeStr.isNotEmpty()) {
                        sizeStr.toLongOrNull(8) ?: 0L
                    } else 0L

                    // Parse type flag (offset 156)
                    val typeFlag = buffer[156]

                    val outFile = File(targetDir, filename)

                    when (typeFlag.toInt().toChar()) {
                        '5', 'd' -> {
                            // Directory
                            outFile.mkdirs()
                        }
                        '0', '\u0000' -> {
                            // Regular file
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                var remaining = fileSize
                                val readBuf = ByteArray(8192)
                                while (remaining > 0) {
                                    val toRead = minOf(remaining, readBuf.size.toLong()).toInt()
                                    val read = gzis.read(readBuf, 0, toRead)
                                    if (read <= 0) break
                                    fos.write(readBuf, 0, read)
                                    remaining -= read
                                }
                            }
                            // Skip padding to 512-byte boundary
                            val padding = (512 - (fileSize % 512)) % 512
                            if (padding > 0) gzis.skip(padding)

                            Timber.d("Extracted: $filename ($fileSize bytes)")
                        }
                        else -> {
                            // Skip unknown types
                            val blocks = (fileSize + 511) / 512
                            gzis.skip(blocks * 512)
                        }
                    }
                }
            }
            Timber.i("Java tar.gz extraction complete")
        } catch (e: Exception) {
            Timber.e(e, "Java tar.gz extraction failed")
        }
    }

    /**
     * Extract a file from APK assets to local storage.
     * Returns true if extraction succeeded.
     */
    private fun extractAssetIfExists(assetPath: String, targetFile: File): Boolean {
        return try {
            context.assets.open(assetPath).use { input ->
                targetFile.parentFile?.mkdirs()
                targetFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 65536)
                }
            }
            if (assetPath.contains("qemu")) {
                targetFile.setExecutable(true)
            }
            Timber.i("Extracted asset: $assetPath -> ${targetFile.absolutePath}")
            true
        } catch (e: Exception) {
            Timber.d("Asset not bundled: $assetPath (will download from GitHub)")
            false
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
        qemuDir.deleteRecursively()
        imagesDir.mkdirs()
        qemuDir.mkdirs()
    }
}
