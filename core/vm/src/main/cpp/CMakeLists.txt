cmake_minimum_required(VERSION 3.22)
project("nextvm-qemu-bridge" LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# =============================================================================
# QEMU Integration Bridge
# =============================================================================
# This native library provides JNI bindings for QEMU VM management.
# It handles:
#   1. QEMU process lifecycle (start/stop/pause/resume)
#   2. VirtIO display output (framebuffer → Android Surface)
#   3. VirtIO input injection (touch/keyboard → guest)
#   4. VM configuration and disk image management
#
# QEMU is loaded as a shared library (libqemu-system-aarch64.so) that must
# be pre-built and placed in the appropriate jniLibs directory.
# =============================================================================

# Pre-built QEMU library (must be built separately - see scripts/build-qemu.sh)
# For development, we provide stub implementations that can run without QEMU
add_library(qemu-system SHARED IMPORTED)
set_target_properties(qemu-system PROPERTIES
    IMPORTED_LOCATION "${CMAKE_SOURCE_DIR}/../../../../libs/${ANDROID_ABI}/libqemu-system.so"
    IMPORTED_NO_SONAME TRUE
)

# Main bridge library
add_library(nextvm-qemu-bridge SHARED
    qemu_bridge.cpp
    display_bridge.cpp
    input_bridge.cpp
    vm_config.cpp
)

target_include_directories(nextvm-qemu-bridge PRIVATE
    ${CMAKE_SOURCE_DIR}
)

target_link_libraries(nextvm-qemu-bridge
    android
    log
    jnigraphics     # For ANativeWindow / Surface rendering
    EGL
    GLESv2
)

# Link QEMU if available, otherwise use stubs
if(EXISTS "${CMAKE_SOURCE_DIR}/../../../../libs/${ANDROID_ABI}/libqemu-system.so")
    target_link_libraries(nextvm-qemu-bridge qemu-system)
    target_compile_definitions(nextvm-qemu-bridge PRIVATE QEMU_AVAILABLE=1)
else()
    target_compile_definitions(nextvm-qemu-bridge PRIVATE QEMU_AVAILABLE=0)
    message(WARNING "libqemu-system.so not found for ${ANDROID_ABI}. Building with stubs.")
endif()
