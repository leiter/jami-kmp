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

## M3 — a launching app — **done 2026-12-11** (`bbf67ca9`)

```
python3 scripts/make_macos_links.py            # once per daemon build
./gradlew :macos-app:bundleDebugApp            # → macos-app/build/Jami.app, ~2 min incremental
open macos-app/build/Jami.app                  # or run Contents/MacOS/Jami to see the log
```

- **`macos-app`**: Kotlin/Native executable (`macosArm64`, entry `net.jami.macos.main`), linking
  every archive in `lib-macos/` (discovered from the folder) plus `-lc++ -liconv -lresolv -lbz2
  -lsqlite3` and the frameworks from the M2 link test. `-lsqlite3` was the one addition: SQLDelight's
  native driver (Xcode adds it for iOS).
- **Thin shell**: `main()` calls `runJamiMacApp()` in `shared/src/macosMain/.../MacOSApp.kt` —
  Koin, `startJami()` (`MacOSApplicationHelper.kt`: the iOS `JamiLifecycle` minus CallKit, push
  and background suspension), `NSApplication` with a Hide/Quit menu, one Compose `Window`, and a
  `ViewModelStoreOwner` (Compose's macOS `Window` provides a LifecycleOwner but no ViewModel store,
  which NavHost and `viewModel()` require). Quit → `applicationWillTerminate` → `stopJami()`.
- **Bundle**: `assembleDebugApp` syncs the executable, `Info.plist` and the output of
  `macosArm64AggregateResources` (Compose reads `Contents/Resources/compose-resources/…` on macOS)
  into `macos-app/build/Jami.app`; `bundleDebugApp` ad-hoc signs it with `Jami.entitlements`.
  The manual task was used straight away rather than `nativeApplication { }`.
- **Sandbox instead of a custom data dir.** The daemon ignores the path the wrapper is given; on
  macOS it uses `$HOME/Library/Application Support/jami` and `…/Caches/jami` (`fileutils.cpp`),
  exactly where an official non-sandboxed Jami keeps its accounts. `MacOSDeviceRuntimeService`
  (`…/Jami`, the same folder on a case-insensitive disk), SQLDelight's default location,
  NSUserDefaults and the native logger (into the real `~/Documents`) all had the same problem.
  The App Sandbox (same entitlements as `jami-client-macos/data/Jami.entitlements`) moves all of
  them into `~/Library/Containers/net.jami.kmp.macos/` at once. Verified: the daemon reports
  `…/Containers/net.jami.kmp.macos/Data/Library/Application Support/jami`.
- `shared/build.gradle.kts`: the macOS targets no longer carry linker options (they pointed at
  the iOS device `lib/` and a nonexistent `-ljami`).
- **Watched**: the window showed the onboarding screen (create account / sign in), confirmed by
  the user; daemon init+start ≈ 3 s; ⌘Q → `applicationWillTerminate` → SIP shutdown → "Daemon
  stopped" → exit 0.
- First-launch log line `Error while parsing …/dring.yml` (YAML "invalid node") is the daemon
  reading a config file that does not exist yet; harmless, to compare with iOS's first launch.
- Not done here: app icon, localized Info.plist usage strings (`InfoPlist.strings`), the new
  `menu_hide_app`/`menu_quit_app` strings are English-only.

## M4 — account and chat — **done 2026-12-11** (user clicking on the Mac, peer = user's phone)

Watched, with the Mac log read alongside:
- create account (no username, no password) → `REGISTERED` on the DHT in about 1 s; name-server
  lookups during onboarding answered, so TLS from the sandbox works (gnutls's macOS keychain
  patch — no `CA_ROOT_FILE` needed, unlike iOS);
- search the phone's username, contact request from the Mac → conversation created, the phone's
  accept arrives as a member "join" event;
- text both ways, delivered and read status (status 2 → 3) on both;
- receive a photo (PNG, 4.3 MB) and a `.log` file (128 KB): both complete into
  `…/Containers/net.jami.kmp.macos/…/conversation_data/<conv>/`; the photo renders inline;
- reaction from the Mac (`onReactionAdded`), confirmed on the phone;
- German UI strings, avatar, presence dot, date chips — screenshot from the user.

Not yet: **sending** a file from the Mac (`FilePickerEffect` is an empty stub → M5), edits.

Findings (not macOS-specific):
- **iOS sends files named `jami_picked_<random>_<name>`.** `FilePicker.ios.kt` `copyToTemp` puts
  the stamp into the file name, and `ConversationFacade.sendFile` sends the file name as the
  display name, so every recipient sees it. Fix: copy into a unique temp *folder* under the
  original name. Needs a check on iOS.
- Image bubbles show the file header (paperclip, name, size) above the picture and crop tall
  images — shared `ChatScreen` code, same on every platform; a design question, left alone.

## M5 — platform services

Walk every `macosMain` actual and decide implement / stub-with-UI-message:
notifications (`UNUserNotificationCenter`, already in `MacOSNotificationService`), file
picker/saver (`NSOpenPanel`/`NSSavePanel`), share (`NSSharingServicePicker`), permissions
(AVCaptureDevice authorization), clipboard, app lifecycle (`NSApplication` active/inactive →
daemon connectivity), network change (`nw_path_monitor`, shared with iOS), window close vs. quit
(keep running in the menu bar? — decision for the user later), dark mode.

Progress (2026-12-11, `eb848a36`):
- **File picker — done, watched.** `FilePicker.macos.kt` was an empty stub; now `NSOpenPanel`
  with the iOS picker's MIME→UTType mapping. Returns the picked file itself (the sandbox grants
  access to panel-picked files for the process lifetime; `sendFile` copies it), so the real name
  is sent. Two screenshots sent to the phone under their real names.
- **File saver** — already `NSSavePanel`; not yet watched.
- **iOS file names** — `copyToTemp` copies into a unique folder now; not yet on a device build.
- **Sender preview** (shared, every platform): `ChatViewModel.appendMessage` built a live file
  message as an empty text row, so your own picture showed only after the peer's download
  finished. Now built from the model; `OutgoingFilePreviewTest`. Watched on the Mac: preview
  appears at once.

- **Notifications — written, not watched** (`8b528a93`): the delegate moved to appleMain and
  serves both; macOS message/request notifications now use the shared ids, keys and translated
  labels (they used ids no delegate knew, and a "conversationUri" key nothing read). macOS
  refuses permission to the ad-hoc signed bundle; deferred, see `doc/verification-queue.md` → E.

- **Share, settings link, image scaling, video thumbnails — written, not watched**
  (`fa37c02b`): share shows `NSSharingServicePicker` (it ran the first service unasked);
  `openAppSettings` opens Privacy & Security; `scaleImageBytes` scales with Skia (profile photos
  went out full size); video thumbnails via `AVAssetImageGenerator`.
- **Lifecycle — nothing to do, decided:** a Mac app is not suspended, so iOS's account release in
  the background does not apply; the official desktop client stays connected too. Network
  changes and wake from sleep reach the daemon through the shared `nw_path_monitor`.

- **Permissions — written, not watched:** `hasCameraPermission`/`hasMicrophonePermission`/
  `hasContactsPermission` returned true, so screens never asked and a refusal left the device dark
  with no way to Settings; now the real AVFoundation/Contacts status, as on iOS. The camera usage
  text no longer mentions QR scanning (a stub on macOS). Contacts has no sandbox entitlement, so
  it is refused — fine while macOS has no contacts feature.
- **Paste — written, not watched:** ⌘V in the message field sends files copied in Finder, or a
  copied image saved as PNG; text on the clipboard pastes as text. `clipboardFilesForPaste()`
  (expect; empty on the other platforms).
- **Take photo — written, not watched:** `CameraCaptureWindow`, an AVFoundation window with live
  preview, Take photo (Return) and Cancel (Esc); `ImageCaptureEffect` reported null before.
  Video recording stays unavailable.
- **Dark mode — to look at:** `JamiApp` uses `isSystemInDarkTheme()`, which Compose reads from
  the window's `effectiveAppearance` on macOS; whether it follows a live switch is unwatched.

Still open in M5: nothing unwatched-but-unwritten; the list above waits for a test session.

## M6 — audio calls

Progress (2026-12-11, written, not watched — checklist in `doc/verification-queue.md` → E):
- **Ringtone:** the daemon's default `/usr/local/share/jami/ringtones/default.opus` does not exist
  on a Mac ("is not a valid file" at every launch), so calls rang silently. The app bundles
  Android's ringtones (`Contents/Resources/ringtones`) and `MacOSRingtones.repairAccounts` points
  accounts without a usable ringtone there after the account load. Accounts created later get it
  at the next launch (as on Android).
- **Incoming call:** the shared navigation opens the call screen; `requestUserAttention`
  bounces the Dock icon when Jami is not in front (no focus stealing).
- **Microphone:** the shared call screen asks; it works on macOS since the permission checks
  report the real status (`af02fc09`).
- **Speaker button:** a flag only on the Mac; whether to hide it is open.

- The daemon owns audio on macOS (CoreAudio layer in libjami); no CallKit. Check the
  `HardwareService` macOS actual routes start/stop correctly and that ringtone playback works.
- Microphone permission prompt via the Info.plist key + `AVCaptureDevice.requestAccess`.
- Test macOS ↔ iOS sim (the sim's CallKit quirk: see memory/`doc/daemon-upgrade.md`).

## M7 — video and the collaborative editor

Progress (2026-12-11, video written, not watched — checklist in `doc/verification-queue.md` → E):
- **Approach changed from the plan:** no `NSView` overlay. The call controls are Compose drawn
  over the video, so a native view above the canvas would hide them. Instead the wrapper's
  `Renderer` (now compiled for macOS too) keeps each sink's newest frame converted to 32BGRA with
  `VTPixelTransferSession`; `copyFrameForSink:newerThan:…` hands it out, and the macOS
  `VideoRenderer` pulls once per display frame and draws it with Skia (aspect-fit, rotation,
  local preview mirrored). Two copies per frame; fine at 720p30 on Apple silicon.
- **Camera:** the daemon captures by itself on macOS (osxvideo); the local preview is its
  `camera://<uniqueID>` sink (`HardwareService.localVideoSinkId`).
- `HardwareService.decodingStarted/Stopped` register/unregister sinks, as on iOS (nothing did
  before, so no frame could arrive).
- `libJamiBridge_macos.a` rebuilt (`build-jamibridge.sh --macos-only` now adds the macOS daemon's
  contrib include for libavutil). The iOS archives were **not** rebuilt: they lack
  `copyFrameForSink:`, which iOS never calls; the next iOS wrapper rebuild picks it up.
- Not done: `VideoSurface.macos.kt` (conference participant grid) is still a placeholder;
  screen sharing.
- **Collaborative editor (2026-12-17):** `CollabEditorView.macos.kt` adds a WKWebView to the
  window's content view, above the Compose canvas, framed from `onGloballyPositioned` (pixels →
  points, flipped unless the content view is). The iOS scheme handler, bootstrap script and
  bridge carry over unchanged; PDF export uses the web view's print operation. A native view
  covers whatever Compose draws, so the screen passes `obscured` while a menu, dialog or the
  loading cover is up and the page hides meanwhile. No native rebuild was needed: the macOS
  daemon and `libJamiBridge_macos.a` already carried the collaborative API. Never watched run —
  `doc/verification-queue.md` → E.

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

**Decided 2026-12-11: Mac App Store / TestFlight** (not Developer ID + dmg), and packaging before
the collaborative editor (the editor stays "not available" on the Mac for now).

Written (2026-12-11):
- `macos-app/icon/AppIcon.icns`, made from the iOS icon by `scripts/make_macos_icon.swift` (macOS
  rounded square on Apple's grid, committed).
- `Info.plist`: bundle id, version and build number are Gradle properties (`macos.bundleId`,
  `macos.version`, `macos.buildNumber`); `CFBundleIconFile`; `ITSAppUsesNonExemptEncryption`
  false, as on iOS.
- `:macos-app:packageAppStore` → `package-appstore.sh`: embeds the Mac App Store profile, signs
  with Apple Distribution + hardened runtime + the sandbox entitlements plus application/team
  identifiers, verifies, and builds `build/Jami.pkg` with `productbuild`, signed with the
  installer certificate.
- `fastlane mac beta` (ios-app/fastlane/Fastfile): next TestFlight build number for macOS from
  App Store Connect, `packageAppStore`, `upload_to_testflight(app_platform: "osx")`.

Needed in the developer account before the first upload (the user's to do, or to approve):
1. App ID for the Mac app — `net.jami.kmp.macos`, or the iOS id `net.jami.iosapp` for universal
   purchase (one App Store Connect record, testers get both; pass `JAMI_MAC_BUNDLE_ID`).
2. App Store Connect: a macOS app record for a new id, or "Add platform → macOS" on the iOS app
   for the shared id.
3. A **Mac Installer Distribution** certificate (signs the .pkg); the keychain has only Apple
   Development and Apple Distribution. **Done 2026-12-11**: in the keychain as "3rd Party Mac
   Developer Installer: … (K4K982LMZ9)", which is the packaging default.
4. A **Mac App Store** provisioning profile for that id (default path in the lane:
   `~/Library/MobileDevice/Provisioning Profiles/Jami_KMP_macOS_App_Store.provisionprofile`).
   Must be the **Mac App Store Connect** type (Platform `OSX`, file ends `.provisionprofile`);
   the plain "App Store Connect" type is iOS (`.mobileprovision`) and was made by mistake once.

**All four done 2026-12-11.** The App Store Connect record for `net.jami.iosapp` is named
"WorldImagin" (the store name; the Dock shows `CFBundleDisplayName` "Jami"). First upload:
`fastlane mac beta` → macOS **1.0 (1)**, altool "UPLOAD SUCCEEDED", Delivery UUID 601559a5….
fastlane still exited 1, because altool logged a retried part ("network connection was lost")
as an ERROR line — read the altool block for "UPLOAD SUCCEEDED" before re-running, or the
re-run uploads a duplicate number. Never installed from TestFlight yet (verification queue).

## Open decisions for the user

1. ~~Commit `libJamiBridge_macos.a` like the iOS archives?~~ Yes (a10e18e7).
2. Window close: quit, or keep running for incoming calls/messages?
3. ~~Distribution target~~ Mac App Store / TestFlight (2026-12-11).
4. Intel (`macosX64`) ever, or drop the target?
5. ~~Bundle id~~ Universal purchase: store builds use `net.jami.iosapp` (2026-12-11); local debug
   builds keep `net.jami.kmp.macos` so their sandbox data stays. The iOS provisioning profile does
   not cover macOS: a **Mac App Store Connect** profile for `net.jami.iosapp` is needed.

## Out of scope

Push notifications (macOS keeps a live daemon connection instead), map view, Desktop JVM, Web.
