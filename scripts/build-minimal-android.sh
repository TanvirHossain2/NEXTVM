#!/bin/bash
# =============================================================================
# NEXTVM Minimal Android Image Builder
# =============================================================================
#
# This script builds a stripped-down Android system image specifically for
# running inside QEMU as NEXTVM's guest OS.
#
# What's INCLUDED (minimum needed to install & run apps):
#   - Linux kernel (minimal config, virtio drivers only)
#   - Bionic (libc, libm, libdl, liblog)
#   - ART Runtime (dalvikvm, dex2oat, libart.so)
#   - Binder IPC (libbinder.so, servicemanager)
#   - zygote + app_process (for spawning app processes)
#   - system_server with minimal services:
#       * PackageManagerService (install/uninstall APKs)
#       * ActivityManagerService (launch/manage apps)
#       * WindowManagerService (app window management)
#       * ContentProviderManager
#   - SurfaceFlinger (display rendering)
#   - Minimal init + init.rc scripts
#   - adbd (ADB daemon for host communication)
#
# What's EXCLUDED (everything we don't need):
#   - Telephony / Phone / SMS / RIL
#   - Camera framework
#   - Bluetooth / NFC / WiFi stack
#   - Settings app / SystemUI / Launcher
#   - Google Play Services / GMS
#   - Media codecs (optional, can be added)
#   - Location services
#   - Print / Accessibility / VPN
#   - All system apps (Calculator, Calendar, Clock, etc.)
#
# Prerequisites:
#   - AOSP source tree checked out (repo sync)
#   - ~100GB disk space for AOSP source
#   - ~16GB RAM for building
#   - Linux x86_64 build host
#
# Usage:
#   ./scripts/build-minimal-android.sh /path/to/aosp
#
# Output:
#   ./out/nextvm-images/
#   ├── kernel          (~5-10MB)
#   ├── system.img      (~150-200MB)
#   └── ramdisk.img     (~2-5MB)
#
# =============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
OUTPUT_DIR="$PROJECT_DIR/out/nextvm-images"

# AOSP source directory
AOSP_DIR="${1:-}"

if [ -z "$AOSP_DIR" ]; then
    echo "Usage: $0 /path/to/aosp-source"
    echo ""
    echo "Before running this script, you need to:"
    echo "  1. Install repo tool: https://source.android.com/docs/setup/download#installing-repo"
    echo "  2. Initialize AOSP source:"
    echo "     mkdir aosp && cd aosp"
    echo "     repo init -u https://android.googlesource.com/platform/manifest -b android-15.0.0_r1"
    echo "     repo sync -c -j8"
    echo "  3. Run this script with the AOSP path"
    exit 1
fi

if [ ! -f "$AOSP_DIR/build/envsetup.sh" ]; then
    echo "ERROR: Invalid AOSP directory. build/envsetup.sh not found."
    exit 1
fi

echo "================================================="
echo "  NEXTVM Minimal Android Image Builder"
echo "================================================="
echo ""
echo "AOSP source: $AOSP_DIR"
echo "Output dir:  $OUTPUT_DIR"
echo ""

# =============================================================================
# Step 1: Create custom product definition for NEXTVM
# =============================================================================

echo "[1/6] Creating NEXTVM product definition..."

NEXTVM_PRODUCT_DIR="$AOSP_DIR/device/nextvm/minimal"
mkdir -p "$NEXTVM_PRODUCT_DIR"

cat > "$NEXTVM_PRODUCT_DIR/AndroidProducts.mk" << 'PRODUCT_EOF'
PRODUCT_MAKEFILES := \
    $(LOCAL_DIR)/nextvm_minimal.mk

COMMON_LUNCH_CHOICES := \
    nextvm_minimal-userdebug
PRODUCT_EOF

cat > "$NEXTVM_PRODUCT_DIR/nextvm_minimal.mk" << 'PRODUCT_MK_EOF'
# =============================================================================
# NEXTVM Minimal Product Definition
# =============================================================================
# This defines the absolute minimum Android build for running inside QEMU
# as a guest OS focused on app installation and execution only.

$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit_only.mk)

# Minimal system — no telephony, no media, no extras
$(call inherit-product, $(SRC_TARGET_DIR)/product/generic_system.mk)

# ---- Product Info ----
PRODUCT_NAME := nextvm_minimal
PRODUCT_DEVICE := nextvm_virtual
PRODUCT_BRAND := NEXTVM
PRODUCT_MODEL := NEXTVM Virtual Device
PRODUCT_MANUFACTURER := NEXTVM

# ---- Minimal packages ----
# Core system (absolutely required)
PRODUCT_PACKAGES += \
    init \
    servicemanager \
    hwservicemanager \
    vndservicemanager \
    surfaceflinger \
    app_process \
    dalvikvm \
    dex2oat \
    linker \
    sh \
    toybox \
    adbd

# Framework (required for apps)
PRODUCT_PACKAGES += \
    framework \
    services \
    ext

# System libraries (required)
PRODUCT_PACKAGES += \
    libc \
    libm \
    libdl \
    liblog \
    libutils \
    libcutils \
    libbinder \
    libart \
    libandroid_runtime \
    libandroid \
    libgui \
    libui \
    libsurfaceflinger \
    libEGL \
    libGLESv2 \
    libhardware \
    libsqlite \
    libxml2 \
    libz

# ---- Remove everything we DON'T need ----
PRODUCT_PACKAGES_REMOVE += \
    Launcher3 \
    Settings \
    SystemUI \
    Telecom \
    TeleService \
    Phone \
    Contacts \
    ContactsProvider \
    Calendar \
    CalendarProvider \
    Camera2 \
    Gallery2 \
    Music \
    Browser2 \
    Email \
    Exchange2 \
    Calculator \
    Clock \
    DeskClock \
    SoundRecorder \
    Bluetooth \
    NfcNci \
    PrintSpooler \
    WallpaperCropper \
    BasicDreams \
    CaptivePortalLogin \
    CertInstaller \
    KeyChain \
    PacProcessor \
    ProxyHandler \
    ManagedProvisioning \
    MtpService

# ---- Minimal properties ----
PRODUCT_PROPERTY_OVERRIDES += \
    ro.debuggable=1 \
    ro.adb.secure=0 \
    persist.sys.usb.config=adb \
    ro.hardware.egl=swiftshader \
    ro.setupwizard.mode=DISABLED \
    ro.config.alarm_alert='' \
    ro.config.notification_sound='' \
    ro.config.ringtone='' \
    dalvik.vm.heapsize=256m \
    dalvik.vm.heapgrowthlimit=128m \
    dalvik.vm.heapstartsize=8m

# ---- Disable unnecessary services in init ----
PRODUCT_PROPERTY_OVERRIDES += \
    config.disable_bluetooth=true \
    config.disable_telephony=true \
    config.disable_nfc=true \
    config.disable_location=true \
    config.disable_media=true \
    config.disable_consumerir=true \
    config.disable_vrmanager=true \
    config.disable_serial=true

# ---- SELinux permissive (for easier guest app compatibility) ----
BOARD_KERNEL_CMDLINE += androidboot.selinux=permissive
PRODUCT_MK_EOF

# BoardConfig for virtual device
cat > "$NEXTVM_PRODUCT_DIR/BoardConfig.mk" << 'BOARD_EOF'
# =============================================================================
# NEXTVM Virtual Board Configuration
# =============================================================================
# Target for running inside QEMU with virtio devices

TARGET_ARCH := arm64
TARGET_ARCH_VARIANT := armv8-a
TARGET_CPU_ABI := arm64-v8a
TARGET_CPU_VARIANT := generic

# No secondary arch — 64-bit only to save space
# TARGET_2ND_ARCH :=

# Kernel
BOARD_KERNEL_BASE := 0x40000000
BOARD_KERNEL_PAGESIZE := 4096
TARGET_KERNEL_ARCH := arm64

# Partitions — keep small
BOARD_SYSTEMIMAGE_PARTITION_SIZE := 268435456  # 256MB
BOARD_USERDATAIMAGE_PARTITION_SIZE := 4294967296  # 4GB
BOARD_SYSTEMIMAGE_FILE_SYSTEM_TYPE := ext4
BOARD_USERDATAIMAGE_FILE_SYSTEM_TYPE := ext4

# Boot
BOARD_USES_GENERIC_KERNEL_IMAGE := true
BOARD_BOOT_HEADER_VERSION := 4

# Graphics — use SwiftShader (software rendering for QEMU)
BOARD_GPU_DRIVERS := swiftshader

# No hardware features
BOARD_HAVE_BLUETOOTH := false
BOARD_HAVE_WIFI := false
BOARD_HAVE_GPS := false
BOARD_HAVE_NFC := false
BOARD_HAVE_CAMERA := false

# Treble/VNDK
BOARD_VNDK_VERSION := current
BOARD_EOF

echo "  Product definition created at: $NEXTVM_PRODUCT_DIR"

# =============================================================================
# Step 2: Build the minimal system
# =============================================================================

echo "[2/6] Setting up build environment..."
cd "$AOSP_DIR"
source build/envsetup.sh
lunch nextvm_minimal-userdebug

echo "[3/6] Building minimal system image (this will take a while)..."
make -j$(nproc) systemimage

echo "[4/6] Building kernel..."
# Use the pre-built kernel for virtual devices if available
if [ -f "$AOSP_DIR/prebuilts/qemu-kernel/arm64/kernel-qemu2" ]; then
    cp "$AOSP_DIR/prebuilts/qemu-kernel/arm64/kernel-qemu2" "$OUTPUT_DIR/kernel"
    echo "  Using pre-built QEMU kernel"
else
    echo "  Building custom kernel..."
    # Build kernel separately if needed
    make -j$(nproc) kernel
fi

# =============================================================================
# Step 3: Collect output images
# =============================================================================

echo "[5/6] Collecting output images..."
mkdir -p "$OUTPUT_DIR"

# System image
SYSTEM_IMG="$AOSP_DIR/out/target/product/nextvm_virtual/system.img"
if [ -f "$SYSTEM_IMG" ]; then
    cp "$SYSTEM_IMG" "$OUTPUT_DIR/system.img"
    echo "  system.img: $(du -h "$OUTPUT_DIR/system.img" | cut -f1)"
else
    echo "  ERROR: system.img not found!"
    exit 1
fi

# Ramdisk
RAMDISK="$AOSP_DIR/out/target/product/nextvm_virtual/ramdisk.img"
if [ -f "$RAMDISK" ]; then
    cp "$RAMDISK" "$OUTPUT_DIR/ramdisk.img"
    echo "  ramdisk.img: $(du -h "$OUTPUT_DIR/ramdisk.img" | cut -f1)"
fi

# =============================================================================
# Step 4: Summary
# =============================================================================

echo "[6/6] Build complete!"
echo ""
echo "================================================="
echo "  Output images:"
echo "================================================="
ls -lh "$OUTPUT_DIR/"
echo ""
echo "Total size: $(du -sh "$OUTPUT_DIR" | cut -f1)"
echo ""
echo "Next steps:"
echo "  1. Copy these images to your Android project:"
echo "     cp -r $OUTPUT_DIR/* app/src/main/assets/images/"
echo ""
echo "  2. Or host them on a CDN for first-time download"
echo ""
echo "  3. Build QEMU for Android:"
echo "     ./scripts/build-qemu.sh"
echo ""
