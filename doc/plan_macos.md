# Plan: bring up macOS

Status: draft, 2026-12-11. Nothing below has been run unless marked **done**.

## Why macOS next

- Daemon bridge, settings, database and utilities already live in `appleMain`, shared with iOS;
  `macosArm64`/`macosX64` compile with 0 errors since `b9cdeba0` (2026-11-26).
- Same Obj-C++ wrapper (`JamiBridgeWrapper.mm`) and the same libjami C++ API as iOS: no new
  bridge to write, unlike Desktop JVM (all no-ops, needs a separate SWIG/JNI module and a daemon
  per OS) or Web (needs a bridge server nobody has written).
- Runs natively on this Mac: no simulator, no emulator, cheap on 8 GB.
- Compose Multiplatform 1.9 ships `ui-macosarm64` with `androidx.compose.ui.window.Window`, so
  `JamiApp()` can be shown in a native window without an Xcode project.

Target: **macosArm64 only** for now. `macosX64` stays declared (it compiles) but gets no daemon
build; Intel Macs are out of scope until arm64 works.

## Milestones

| # | Milestone | Done when |
|---|---|---|
| M1 | Daemon libraries for macOS | `libjami-core.a` + contrib `.a` for arm64-apple-darwin, at the iOS revision |
| M2 | Wrapper builds for macOS | `libJamiBridge_macos.a` produced by `build-jamibridge.sh`, iOS archives unchanged |
| M3 | An app that launches | `macos-app` opens a window showing `JamiApp()`, daemon starts, logs reach the console |
| M4 | Account + chat | create account, add the iOS-simulator account, exchange messages and a file |
| M5 | Platform services | notifications, file pick/save, share, permissions, keychain-free settings, lifecycle |
| M6 | Calls (audio) | audio call macOS ↔ iOS sim, both directions |
| M7 | Video + editor | camera/video rendering and the collaborative editor via NSView overlay |
| M8 | Packaging | signed `.app` (+ optional `.dmg`), entitlements, hardened runtime; notarization later |

## M1 — daemon libraries (started 2026-12-11)

- Revision: **`f3ad801b2`** (= `8e1637a66` + nettle fix, branch `ios-kmp-8e16`), exactly what iOS
  ships (see `doc/daemon-upgrade.md`, "iOS back to 8e1637a66"). Never a newer daemon without a
  call test.
- Built in a **separate worktree** `~/Projects/jami-daemon-macos`, so the iOS daemon tree, its
  contrib dirs and the Oct-2026 leftover macOS build inside it are untouched. Contrib tarballs
  copied over to avoid re-downloading.
- Command (CMake builds contrib itself):
  ```
  cd ~/Projects/jami-daemon-macos && mkdir build-macos-arm64 && cd build-macos-arm64
  export PKG_CONFIG_LIBDIR=$PWD/../contrib/arm64-apple-darwin25.6.0/lib/pkgconfig  # see below
  MACOSX_DEPLOYMENT_TARGET=14.4 cmake .. -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_OSX_ARCHITECTURES=arm64 -DCMAKE_OSX_DEPLOYMENT_TARGET=14.4 \
    -DBUILD_CONTRIB=ON -DBUILD_TESTING=OFF -DJAMI_DBUS=OFF -DJAMI_JNI=OFF \
    -DJAMI_PLUGIN=OFF -DJAMI_VIDEO=ON -DJAMI_VIDEO_ACCEL=ON
  cmake --build . -j4
  ```
- Outputs: `build-macos-arm64/libjami-core.a`, `contrib/arm64-apple-darwin25.6.0/lib/*.a`.
- Check: `nm` shows the collab entry points (`libjami::createCollabDocument` & co.) and the symbol
  set matches what the iOS wrapper calls.
- Then: a `scripts/make_macos_links.py` (sibling of `make_sim_links.py`) that relinks
  `shared/src/nativeInterop/cinterop/lib-macos/` from the worktree. The current `lib-macos/`
  symlinks point into the **Oct-2026** build inside the iOS daemon tree (old revision) and must
  not be used.

**Homebrew trap (hit on the first attempt, 2026-12-11):** contrib skips any package that
`pkg-config` already finds. With Homebrew's `gmp` installed it skipped its own gmp, then built
nettle without it (contrib's LDFLAGS do not include `/opt/homebrew/lib`), so there was no
`hogweed` and gnutls's configure failed. `PKG_CONFIG_LIBDIR` pointed at the contrib folder hides
Homebrew's `.pc` files, and every dependency is built from contrib, as on iOS. Contrib picks
macOS 14.4 as its minimum version by itself; the daemon uses the same value.

**CMake 4 trap (second attempt):** contrib `minizip` (macOS-only) fetches its own zstd, and CMake
4.3 refuses the resulting export sets ("libzstd … in multiple other export sets"). Local,
uncommitted edit in the worktree: `-DMZ_ZSTD=OFF` in `contrib/src/minizip/rules.mak`, next to the
recipe's existing `-DMZ_BZIP2=OFF`. Nothing in Jami reads zstd-compressed zip entries.

Note: the folder name embeds the host OS version (`darwin25.6.0`); the script must glob it,
not hardcode it.

**Done 2026-12-11.** Third attempt built: `libjami-core.a` (20.6 MB) + 49 contrib archives. All 15
collab functions and 7 collab signals are in `libjami-core.a`. Headers in
`shared/src/nativeInterop/cinterop/headers/` are byte-identical to this revision's
`src/jami/*.h`. `python3 scripts/make_macos_links.py` relinks `lib-macos/` (51 links; the 53
October links into the iOS daemon tree are gone).

## M2 — wrapper for macOS — **done 2026-12-11**

`build-jamibridge.sh`'s macOS stage had always failed (hazard 3 in `doc/apple-bridge-rebuild.md`).
Three things did not compile against the macOS SDK, now all behind `#if TARGET_OS_IOS`:
- the UIKit document/image picker methods and their delegate classes — macOS gets stubs that
  complete with `nil`; the Kotlin side will use `NSOpenPanel` itself (M5);
- `libjami::addVideoDevice` / `removeVideoDevice` — declared only for Android and iOS in
  `videomanager_interface.h`; the macOS daemon enumerates AVFoundation cameras itself.

Results:
- `build-jamibridge.sh --macos-only` builds only `lib/libJamiBridge_macos.a` (target
  `arm64-apple-macos14.4`) and never touches the tracked iOS archives.
- Same 201 distinct `JamiBridgeWrapper` methods as the iOS object; device and simulator objects
  still compile with 0 errors and the same method count (iOS archives not rebuilt — the change is
  guards only).
- **Link test passed**: a tiny Obj-C++ `main` calling `[JamiBridgeWrapper shared]` linked
  against every `lib-macos/` archive and ran. Exactly these extra inputs were needed — the list
  for M3's linker options:
  ```
  -lc++ -liconv -lresolv -lbz2
  -framework Foundation AppKit AVFoundation CoreAudio AudioToolbox CoreMedia CoreVideo
             VideoToolbox Security SystemConfiguration IOKit CoreFoundation OpenGL CoreImage Metal
  ```
  (bzip2 is the only one that failed when missing; the framework list is generous and can be
  trimmed later.)
- `libJamiBridge_macos.a` is gitignored for now (`lib/.gitignore` allows only the two iOS
  archives) — open decision 1.
- Video sink (`#if TARGET_OS_IOS` at ~364) stays iOS-only until M7.

## M3 — a launching app

- New Gradle module **`macos-app`** (Kotlin/Native, `macosArm64`), depending on `:shared`:
  ```kotlin
  macosArm64 { binaries.executable { entryPoint = "net.jami.macos.main"
      linkerOpts("-L<lib-macos>", "-lJamiBridge_macos", "-ljami-core", <contrib libs>, "-lc++",
                 "-framework", "AVFoundation", "-framework", "CoreAudio", … ) } }
  ```
  `main()` → Koin init (same as iOS `MainViewController`) → `Window("Jami") { JamiApp() }`.
- Fix `shared/build.gradle.kts`: the macOS targets currently link against `lib/` (the **iOS
  device** folder) and `-ljami`; point them at `lib-macos/` and the real library names. The
  library list should come from the folder (like `make_sim_links.py` discovers it), not be typed.
- Bundle: a Gradle task assembles `Jami.app` (Info.plist with `NSMicrophoneUsageDescription`,
  `NSCameraUsageDescription`, bundle id `net.jami.kmp.macos`), ad-hoc signed for local runs.
  Compose's `nativeApplication { }` DSL is the alternative; try it first, fall back to the manual
  task if it fights the custom linker options.
- Data dir: the daemon must get `~/Library/Application Support/net.jami.kmp.macos/` (check what
  `appleMain` DaemonBridge passes; iOS uses the app container). Must not collide with an installed
  official Jami (`~/Library/Application Support/jami/`).
- Done when: window shows onboarding, daemon log shows startup, app quits cleanly (daemon `fini`).

## M4 — account and chat

- Create account, search the iOS-sim account (iPhone 17 / iPhone Air, never the iPhone 17 Pro),
  send/accept invitation, text, file transfer, reactions, edits.
- Name server, DHT/TURN connectivity, `MacOSDeviceRuntimeService` paths.
- Reference behaviour: `jami-client-android`; daemon-facing details: `jami-client-ios`.

## M5 — platform services

Walk every `macosMain` actual and decide implement / stub-with-UI-message:
notifications (`UNUserNotificationCenter`, already in `MacOSNotificationService`), file
picker/saver (`NSOpenPanel`/`NSSavePanel`), share (`NSSharingServicePicker`), permissions
(AVCaptureDevice authorization), clipboard, app lifecycle (`NSApplication` active/inactive →
daemon connectivity), network change (`nw_path_monitor`, shared with iOS), window close vs. quit
(keep running in the menu bar? — decision for the user later), dark mode.

## M6 — audio calls

- The daemon owns audio on macOS (CoreAudio layer in libjami); no CallKit. Check the
  `HardwareService` macOS actual routes start/stop correctly and that ringtone playback works.
- Microphone permission prompt via the Info.plist key + `AVCaptureDevice.requestAccess`.
- Test macOS ↔ iOS sim (the sim's CallKit quirk: see memory/`doc/daemon-upgrade.md`).

## M7 — video and the collaborative editor

Compose for macOS has no `NSView` interop composable (no `UIKitView` equivalent). Both features
need a native view over the Compose canvas:
- Approach: add an `NSView` (an `AVSampleBufferDisplayLayer`-backed view for video, `WKWebView` for
  the editor) as a subview of the window's `contentView`, above the Skia layer, positioned from
  `onGloballyPositioned`. Prototype with the editor first (WKWebView code from iOS mostly carries
  over: scheme handler, user script, bridge).
- Camera: the daemon captures via AVFoundation on macOS; the wrapper's video sink must be enabled
  for macOS (`#if TARGET_OS_IOS` → `TARGET_OS_OSX` branch with `CVPixelBuffer` delivery).
- Risk: highest of the plan. If the overlay approach fails, ship M1–M6 and record the blocker.

## M8 — packaging

Hardened runtime, entitlements (network client/server, audio input, camera, user-selected files),
Developer ID signing, `.dmg`, notarization. App Sandbox only if Mac App Store distribution is
wanted — decision for the user.

## Open decisions for the user

1. Commit `libJamiBridge_macos.a` like the iOS archives? (recommended: yes)
2. Window close: quit, or keep running for incoming calls/messages?
3. Distribution target: Developer ID + dmg, or Mac App Store (sandbox)?
4. Intel (`macosX64`) ever, or drop the target?

## Out of scope

Push notifications (macOS keeps a live daemon connection instead), map view, Desktop JVM, Web.
