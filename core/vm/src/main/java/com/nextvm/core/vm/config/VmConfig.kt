package com.nextvm.core.vm.config

/**
 * Configuration for the QEMU virtual machine.
 *
 * @param cpuCores Number of virtual CPU cores (1-4 recommended on phones)
 * @param ramMb RAM allocation in megabytes (256-1024 recommended)
 * @param enableKvm Use KVM hardware acceleration if available
 * @param adbPort Local port for ADB bridge to guest (for app management)
 * @param vncDisplay VNC display number for framebuffer capture
 * @param displayWidth Guest display width in pixels
 * @param displayHeight Guest display height in pixels
 * @param displayDpi Guest display density
 */
data class VmConfig(
    val cpuCores: Int = 2,
    val ramMb: Int = 512,
    val enableKvm: Boolean = true,
    val adbPort: Int = 5556,
    val vncDisplay: Int = 1,
    val displayWidth: Int = 720,
    val displayHeight: Int = 1280,
    val displayDpi: Int = 320,
) {
    companion object {
        /** Minimal config for low-end devices (1-2GB RAM phones) */
        val LOW_END = VmConfig(
            cpuCores = 1,
            ramMb = 256,
            displayWidth = 480,
            displayHeight = 854,
            displayDpi = 240,
        )

        /** Balanced config for mid-range devices (3-4GB RAM) */
        val MID_RANGE = VmConfig(
            cpuCores = 2,
            ramMb = 512,
            displayWidth = 720,
            displayHeight = 1280,
            displayDpi = 320,
        )

        /** High performance config for flagship devices (6GB+ RAM) */
        val HIGH_END = VmConfig(
            cpuCores = 4,
            ramMb = 1024,
            displayWidth = 1080,
            displayHeight = 1920,
            displayDpi = 480,
        )

        /**
         * Auto-detect best config based on device capabilities.
         */
        fun autoDetect(totalRamMb: Long): VmConfig {
            return when {
                totalRamMb < 3072 -> LOW_END
                totalRamMb < 6144 -> MID_RANGE
                else -> HIGH_END
            }
        }
    }
}
