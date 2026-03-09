#pragma once

#include <string>

namespace nextvm {

/**
 * VM configuration matching VmConfig.kt on the Kotlin side.
 */
struct VmConfig {
    int cpu_cores = 2;
    int ram_mb = 512;
    bool enable_kvm = true;
    int adb_port = 5556;
    int vnc_display = 1;
    std::string cpu_model;  // empty = "max" (best available)
};

} // namespace nextvm
