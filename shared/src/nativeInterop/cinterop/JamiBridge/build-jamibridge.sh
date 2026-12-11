#!/bin/bash
#
# Build JamiBridge static library for iOS/macOS
#
# This script compiles JamiBridgeWrapper.mm into a static library
# that can be linked with Kotlin/Native via cinterop.
#
# Prerequisites:
# - libjami.a in ../lib/
# - libjami headers in ../headers/
# - Xcode Command Line Tools installed
#

set -e

# --macos-only builds just libJamiBridge_macos.a and leaves the tracked iOS archives alone.
MACOS_ONLY=0
if [ "$1" = "--macos-only" ]; then
    MACOS_ONLY=1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CINTEROP_DIR="$(dirname "$SCRIPT_DIR")"

# Configuration
HEADERS_DIR="$CINTEROP_DIR/headers"
LIB_DIR="$CINTEROP_DIR/lib"
OUTPUT_DIR="$LIB_DIR"

# Build settings
CXX_FLAGS="-std=c++17 -fobjc-arc -fmodules -DNDEBUG -O2"
INCLUDE_FLAGS="-I$HEADERS_DIR -I$SCRIPT_DIR"

# FFmpeg libavutil headers for the video frame code (iOS only). Taken from the
# jami-client-ios dependency build the daemon itself was compiled against, so the
# AVFrame layout always matches the linked libavutil. Same sibling-checkout
# convention as scripts/make_sim_links.py; override with JAMI_CLIENT_IOS.
JAMI_CLIENT_IOS="${JAMI_CLIENT_IOS:-$(cd "$SCRIPT_DIR/../../../../../.." && pwd)/jami-client-ios}"
IOS_DEPS_INCLUDE="$JAMI_CLIENT_IOS/DEPS/arm64-iPhoneOS/include"
IOS_SIM_DEPS_INCLUDE="$JAMI_CLIENT_IOS/DEPS/arm64-iPhoneSimulator/include"
for dir in "$IOS_DEPS_INCLUDE" "$IOS_SIM_DEPS_INCLUDE"; do
    if [ "$MACOS_ONLY" = 0 ] && [ ! -f "$dir/libavutil/frame.h" ]; then
        echo "Error: libavutil headers not found in $dir"
        echo "Set JAMI_CLIENT_IOS to a jami-client-ios checkout with built DEPS."
        exit 1
    fi
done

echo "=== Building JamiBridge Static Library ==="
echo "Headers: $HEADERS_DIR"
echo "Output:  $OUTPUT_DIR"
echo ""

# Check prerequisites
if [ "$MACOS_ONLY" = 0 ] && [ ! -f "$LIB_DIR/libjami.a" ]; then
    echo "Error: libjami.a not found in $LIB_DIR"
    echo "Please copy libjami.a from gettogether or build it from jami-daemon"
    exit 1
fi

if [ ! -f "$HEADERS_DIR/jami.h" ]; then
    echo "Error: jami.h not found in $HEADERS_DIR"
    echo "Please copy libjami headers from gettogether or jami-daemon"
    exit 1
fi

# Detect architecture
ARCH=$(uname -m)
if [ "$ARCH" = "arm64" ]; then
    # 14.4: the minimum the macOS daemon contrib build picks (doc/plan_macos.md, M1)
    TARGET="arm64-apple-macos14.4"
    IOS_TARGET="arm64-apple-ios14.0"
else
    TARGET="x86_64-apple-macos14.4"
    IOS_TARGET="x86_64-apple-ios14.0-simulator"
fi

echo "Building for architecture: $ARCH"
echo ""

# Create output directory
mkdir -p "$OUTPUT_DIR"

# Build for macOS. The UIKit-only code is behind TARGET_OS_IOS since 2026-12-11, so this stage
# compiles again (doc/apple-bridge-rebuild.md hazard 3). It stays non-fatal in the full build so a
# macOS regression can never block an iOS wrapper rebuild; with --macos-only it is fatal.
# The video frame code is compiled for macOS too since M7, so it needs libavutil's headers from
# the macOS daemon build (contrib/<triplet>/include), the libavutil it links. Same sibling
# convention as scripts/make_macos_links.py; override with JAMI_DAEMON_MACOS.
JAMI_DAEMON_MACOS="${JAMI_DAEMON_MACOS:-$(cd "$SCRIPT_DIR/../../../../../.." && pwd)/jami-daemon-macos}"
MACOS_DEPS_INCLUDE="$(ls -d "$JAMI_DAEMON_MACOS"/contrib/*-apple-darwin*/include 2>/dev/null | head -1)"
if [ -z "$MACOS_DEPS_INCLUDE" ] || [ ! -f "$MACOS_DEPS_INCLUDE/libavutil/frame.h" ]; then
    echo "WARNING: libavutil headers not found under $JAMI_DAEMON_MACOS/contrib/*/include"
fi
echo "=== Compiling for macOS ($TARGET) ==="
if clang++ -c "$SCRIPT_DIR/JamiBridgeWrapper.mm" \
    -o "$OUTPUT_DIR/JamiBridgeWrapper_macos.o" \
    $CXX_FLAGS \
    $INCLUDE_FLAGS \
    ${MACOS_DEPS_INCLUDE:+-I"$MACOS_DEPS_INCLUDE"} \
    -target "$TARGET"; then
    echo "Creating libJamiBridge_macos.a..."
    ar rcs "$OUTPUT_DIR/libJamiBridge_macos.a" "$OUTPUT_DIR/JamiBridgeWrapper_macos.o"
else
    if [ "$MACOS_ONLY" = 1 ]; then
        echo "Error: macOS stage failed."
        exit 1
    fi
    echo "WARNING: macOS stage failed; libJamiBridge_macos.a not updated. Continuing with iOS."
fi

# Build for iOS (if on arm64 Mac)
if [ "$ARCH" = "arm64" ] && [ "$MACOS_ONLY" = 0 ]; then
    # Get SDK paths
    IOS_SDK=$(xcrun --sdk iphoneos --show-sdk-path)
    IOS_SIM_SDK=$(xcrun --sdk iphonesimulator --show-sdk-path)

    echo ""
    echo "=== Compiling for iOS ($IOS_TARGET) ==="
    echo "Using SDK: $IOS_SDK"
    clang++ -c "$SCRIPT_DIR/JamiBridgeWrapper.mm" \
        -o "$OUTPUT_DIR/JamiBridgeWrapper_ios.o" \
        $CXX_FLAGS \
        $INCLUDE_FLAGS \
        -isystem "$IOS_DEPS_INCLUDE" \
        -target "$IOS_TARGET" \
        -isysroot "$IOS_SDK"

    echo "Creating libJamiBridge_ios.a..."
    ar rcs "$OUTPUT_DIR/libJamiBridge_ios.a" "$OUTPUT_DIR/JamiBridgeWrapper_ios.o"

    # Also create iOS simulator build
    echo ""
    echo "=== Compiling for iOS Simulator ==="
    echo "Using SDK: $IOS_SIM_SDK"
    clang++ -c "$SCRIPT_DIR/JamiBridgeWrapper.mm" \
        -o "$OUTPUT_DIR/JamiBridgeWrapper_iossim.o" \
        $CXX_FLAGS \
        $INCLUDE_FLAGS \
        -isystem "$IOS_SIM_DEPS_INCLUDE" \
        -target "arm64-apple-ios14.0-simulator" \
        -isysroot "$IOS_SIM_SDK"

    echo "Creating libJamiBridge_iossim.a..."
    ar rcs "$OUTPUT_DIR/libJamiBridge_iossim.a" "$OUTPUT_DIR/JamiBridgeWrapper_iossim.o"
fi

# Cleanup object files
rm -f "$OUTPUT_DIR"/*.o

echo ""
echo "=== Build Complete ==="
echo ""
echo "Created libraries:"
ls -lh "$OUTPUT_DIR"/libJamiBridge*.a
echo ""
echo "Next steps:"
echo "1. Edit shared/build.gradle.kts"
echo "2. Set enableJamiBridgeCinterop = true"
echo "3. Rebuild the project"
