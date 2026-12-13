#!/bin/bash
#
# Builds the extensions bundled with the iOS app (doc/plan_plugin_system.md, "iOS") as
# frameworks, one per slice, plus their manifest and data:
#
#   ios-app/extensions/<id>/{manifest.json, data/}                         -> App.app/JamiExtensions/<id>
#   ios-app/extensions/frameworks/<iphoneos|iphonesimulator>/<id>.framework -> App.app/Frameworks
#
# The app copies them in its "Embed Jami extensions" build phase. Both are committed, like the
# wrapper archives, so an app build needs neither this script nor the plugin sources.
#
# Needs the extension-enabled daemon checkout (DAEMON_DIR, default the sibling worktree
# jami-daemon-ios-plugins) with its contrib built for both slices by
# scripts/compile_ios_daemon_extensions.sh: the plugin headers come from its src/, and
# yaml-cpp, which AutoAnswer links statically, from its contrib.
#
# The plugin sources are fetched from jami-plugins at a pinned commit into a fresh folder, or
# taken from JAMI_PLUGINS_SRC (a folder holding AutoAnswer/ and lib/).
set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
DAEMON_DIR="${DAEMON_DIR:-$(cd "$REPO/.." && pwd)/jami-daemon-ios-plugins}"
PLUGINS_COMMIT="121c93a8281b63ee909ed9b3186fa30da83ffa80"   # jami-plugins master, 2026-08-06
MIN_IOS="16.0"                                                # the app's deployment target
OUT="$REPO/ios-app/extensions"
EXTENSIONS=(AutoAnswer)

if [ -z "${JAMI_PLUGINS_SRC:-}" ]; then
  JAMI_PLUGINS_SRC="$(mktemp -d)"
  for part in "${EXTENSIONS[@]}" lib; do
    curl -sfL --max-time 300 \
      "https://git.jami.net/savoirfairelinux/jami-plugins/-/archive/$PLUGINS_COMMIT/jami-plugins-$PLUGINS_COMMIT.tar.gz?path=$part" \
      | tar xz -C "$JAMI_PLUGINS_SRC" --strip-components=1
  done
fi

for id in "${EXTENSIONS[@]}"; do
  src="$JAMI_PLUGINS_SRC/$id"
  rm -rf "$OUT/$id" && mkdir -p "$OUT/$id"
  cp "$src/manifest.json" "$OUT/$id/"
  cp -R "$src/data" "$OUT/$id/"

  for slice in iphoneos:iPhoneOS iphonesimulator:iPhoneSimulator; do
    sdk="${slice%%:*}"; contrib="$DAEMON_DIR/contrib/arm64-${slice#*:}"
    if [ "$sdk" = iphoneos ]; then target="arm64-apple-ios$MIN_IOS"; platform=iPhoneOS
    else target="arm64-apple-ios$MIN_IOS-simulator"; platform=iPhoneSimulator; fi
    fw="$OUT/frameworks/$sdk/$id.framework"
    rm -rf "$fw" && mkdir -p "$fw"
    # -DMSGPACK_NO_BOOST: the daemon's msgpack headers otherwise want boost/predef.
    xcrun -sdk "$sdk" clang++ -target "$target" -std=c++17 -O2 -fPIC -dynamiclib -DMSGPACK_NO_BOOST \
      -I"$src" -I"$JAMI_PLUGINS_SRC/lib" -I"$DAEMON_DIR/src" -I"$DAEMON_DIR/src/jami" -I"$contrib/include" \
      "$src"/*.cpp "$JAMI_PLUGINS_SRC/lib/common.cpp" \
      -L"$contrib/lib" -lyaml-cpp \
      -install_name "@rpath/$id.framework/$id" -o "$fw/$id"
    strip -x "$fw/$id"
    cat > "$fw/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>CFBundleDevelopmentRegion</key><string>en</string>
	<key>CFBundleExecutable</key><string>$id</string>
	<key>CFBundleIdentifier</key><string>net.jami.extension.$id</string>
	<key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
	<key>CFBundleName</key><string>$id</string>
	<key>CFBundlePackageType</key><string>FMWK</string>
	<key>CFBundleShortVersionString</key><string>$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["version"])' "$src/manifest.json")</string>
	<key>CFBundleVersion</key><string>1</string>
	<key>CFBundleSupportedPlatforms</key><array><string>$platform</string></array>
	<key>DTPlatformName</key><string>$sdk</string>
	<key>MinimumOSVersion</key><string>$MIN_IOS</string>
</dict>
</plist>
PLIST
    echo "$fw: $(stat -f %z "$fw/$id") bytes; links: $(otool -L "$fw/$id" | tail -n +2 | awk '{print $1}' | tr '\n' ' ')"
  done
done
