#!/bin/bash
# =============================================================================
# NEXTVM QEMU Cross-Compilation Script
# =============================================================================
#
# Builds QEMU (qemu-system-aarch64) for Android using NDK.
# The resulting binary runs ON an Android phone and emulates ARM64 guest.
#
# Prerequisites:
#   - Android NDK r27+ installed
#   - QEMU source code (git clone https://gitlab.com/qemu-project/qemu.git)
#   - Linux x86_64 build host
#   - ninja, meson, pkg-config, glib-2.0 development packages
#
# Output:
#   ./out/qemu-android/
#   ├── arm64-v8a/
#   │   └── libqemu-system.so      (QEMU as shared library)
#   └── armeabi-v7a/
#       └── libqemu-system.so
#
# Usage:
#   export ANDROID_NDK=/path/to/ndk
#   ./scripts/build-qemu.sh /path/to/qemu-source
#
# =============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
OUTPUT_DIR="$PROJECT_DIR/out/qemu-android"

QEMU_SRC="${1:-}"
NDK="${ANDROID_NDK:-${ANDROID_NDK_HOME:-}}"
API_LEVEL=26  # minSdk

if [ -z "$QEMU_SRC" ]; then
    echo "Usage: $0 /path/to/qemu-source"
    echo ""
    echo "To get QEMU source:"
    echo "  git clone https://gitlab.com/qemu-project/qemu.git"
    echo "  cd qemu && git checkout v9.1.0"
    echo ""
    echo "Environment variables:"
    echo "  ANDROID_NDK=/path/to/android-ndk-r27"
    exit 1
fi

if [ -z "$NDK" ]; then
    echo "ERROR: ANDROID_NDK or ANDROID_NDK_HOME not set"
    exit 1
fi

if [ ! -f "$QEMU_SRC/configure" ]; then
    echo "ERROR: Invalid QEMU source directory"
    exit 1
fi

echo "================================================="
echo "  NEXTVM QEMU Builder"
echo "================================================="
echo ""
echo "QEMU source: $QEMU_SRC"
echo "NDK:         $NDK"
echo "API level:   $API_LEVEL"
echo "Output:      $OUTPUT_DIR"
echo ""

TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"

# =============================================================================
# Build for ARM64 (primary target — most modern phones)
# =============================================================================

build_for_arch() {
    local ARCH=$1
    local TRIPLE=$2
    local ABI=$3

    echo "Building QEMU for $ABI..."

    local BUILD_DIR="$QEMU_SRC/build-android-$ABI"
    local CC="$TOOLCHAIN/bin/${TRIPLE}${API_LEVEL}-clang"
    local CXX="$TOOLCHAIN/bin/${TRIPLE}${API_LEVEL}-clang++"

    rm -rf "$BUILD_DIR"
    mkdir -p "$BUILD_DIR"
    cd "$BUILD_DIR"

    # Configure QEMU with minimal features
    "$QEMU_SRC/configure" \
        --cross-prefix="${TRIPLE}-" \
        --cc="$CC" \
        --cxx="$CXX" \
        --target-list=aarch64-softmmu \
        --prefix="$OUTPUT_DIR/$ABI" \
        --disable-werror \
        --static \
        --disable-sdl \
        --disable-gtk \
        --disable-opengl \
        --disable-virglrenderer \
        --disable-xen \
        --disable-docs \
        --disable-guest-agent \
        --disable-tools \
        --disable-brlapi \
        --disable-bluez \
        --disable-cap-ng \
        --disable-curl \
        --disable-gnutls \
        --disable-libusb \
        --disable-smartcard \
        --disable-usb-redir \
        --disable-libssh \
        --disable-vnc-sasl \
        --disable-vte \
        --disable-spice \
        --disable-rdma \
        --disable-pvrdma \
        --enable-vnc \
        --enable-virtfs \
        --enable-kvm \
        --enable-tcg \
        --audio-drv-list= \
        --extra-cflags="-DANDROID -fPIC" \
        --extra-ldflags="-llog"

    echo "Compiling QEMU for $ABI..."
    make -j$(nproc)

    # Copy output
    mkdir -p "$OUTPUT_DIR/$ABI"
    cp "$BUILD_DIR/qemu-system-aarch64" "$OUTPUT_DIR/$ABI/"

    # Also create shared library version for JNI loading
    # Strip debug symbols to reduce size
    "${TOOLCHAIN}/bin/llvm-strip" "$OUTPUT_DIR/$ABI/qemu-system-aarch64"

    echo "  $ABI build complete: $(du -h "$OUTPUT_DIR/$ABI/qemu-system-aarch64" | cut -f1)"
}

# Build for ARM64 (primary)
build_for_arch "aarch64" "aarch64-linux-android" "arm64-v8a"

# Optionally build for ARM32
# build_for_arch "arm" "armv7a-linux-androideabi" "armeabi-v7a"

# =============================================================================
# Copy to project
# =============================================================================

echo ""
echo "================================================="
echo "  Build Complete!"
echo "================================================="
echo ""
ls -lhR "$OUTPUT_DIR/"
echo ""
echo "To integrate with NEXTVM project:"
echo "  mkdir -p core/vm/src/main/jniLibs/arm64-v8a/"
echo "  cp $OUTPUT_DIR/arm64-v8a/qemu-system-aarch64 \\"
echo "     core/vm/src/main/jniLibs/arm64-v8a/libqemu-system.so"
echo ""
echo "Or copy to app data directory at runtime:"
echo "  The ImageManager will handle this automatically."
echo ""
