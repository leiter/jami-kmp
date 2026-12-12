# Plan: TV support (Android TV and tvOS)

Status: draft, 2026-12-12, branch `plan-tv`. Apple TV first; T0 spike in progress. No code has been written. Facts marked
**checked** were read in the source or the Gradle metadata today; everything else is an
assumption to settle in the milestone that names it.

## tvOS findings at a glance (2026-12-12)

Status: T0 spike in progress. Items 1–3 checked statically; nothing built yet. No blocker found
so far. Detail in "T0 results so far" below.

| # | Challenge | Finding | Status |
|---|---|---|---|
| 1 | UI | Compose UI 1.9.0 publishes no tvOS artifact: the TV UI must be native SwiftUI | checked |
| 2 | Shared logic | All logic dependencies publish tvOS (coroutines, serialization, datetime, Koin, Okio, Ktor, SQLDelight, lifecycle-viewmodel). Services, models, repository and database are free of Compose; 6 of 23 ViewModels resolve strings via compose-resources; 18 non-UI `expect`s need tvOS actuals. The module split is moderate | checked statically; compile spike open |
| 3 | Daemon build | No tvOS build exists anywhere; contrib (54 packages) knows only macOS and iOS. ffmpeg, pjproject and gnutls are the unknowns | open: build spike |
| 4 | Daemon behaviour | About 20 daemon files guard iOS behaviour with `TARGET_OS_IOS` (0 on tvOS), including the app-data path hook. Needs a `TARGET_OS_IPHONE` patch | checked statically |
| 5 | Storage | tvOS may purge local data; Jami keeps account keys locally, so the TV may only work as a re-linkable secondary device | open: needs simulator/device |
| 6 | Camera/mic | None on the box; only Continuity Camera (iPhone/iPad, tvOS 17+) | open |
| 7 | Background | No CallKit, no PushKit, suspended in background: calls and messages only while in front | platform fact, to confirm |
| 8 | Missing APIs | No WebKit (no collab editor, no links), no file picker | platform fact, to confirm |
| 9 | Input | Siri Remote focus navigation, on-screen keyboard, dictation, iPhone keyboard | design work |
| 10 | Testing | tvOS SDKs installed, **no tvOS simulator runtime**; no Apple TV known | open |
| 11 | Distribution | Can join the universal-purchase record; needs a tvOS profile, a layered icon, a top-shelf image and optionally a Top Shelf extension | known |

Next: install the tvOS simulator runtime, then build ffmpeg, pjproject and gnutls for the tvOS
simulator in a separate daemon worktree.

## Summary

There are two different jobs here, and they are not the same size:

- **Android TV** (track A) is what the reference client's `cx/ring/tv/` module does. It goes into
  the APK we already build: the daemon, `DaemonBridge`, services and ViewModels are unchanged.
  The work is a remote-control (D-pad) UI, TV-specific screens and a few manifest and service
  switches. The work is medium-sized and the risk is low.
- **tvOS** (track B) runs into two structural walls before any UI can be written.
  **Compose Multiplatform does not publish a tvOS UI** (checked, below), so `JamiApp()` cannot
  run on Apple TV. And **nobody builds libjami for tvOS**: `jami-client-ios` has no tvOS build
  and contrib has no `appletvos` platform. tvOS also has no persistent local storage guarantee,
  and Jami keeps an account's keys in local storage. Track B starts with a feasibility spike (T0)
  that ends in go or no-go, as the platform rules in `CLAUDE.md` allow.

**Decided 2026-12-12 (user): Apple TV first.** Track B's T0 spike runs now; track A waits.
T1 and later only after a "go".

---

## What the reference TV module is (read 2026-12-12)

`jami-client-android/jami-android/app/src/main/java/cx/ring/tv/`: 68 files, ~10 000 lines,
built on Leanback (`androidx.leanback`, `leanback-preference`, `tvprovider`). It is the same APK as the phone app.
`DeviceUtils.isTv()` (`UiModeManager.currentModeType == UI_MODE_TYPE_TELEVISION`) picks the TV
activities. The phone `HomeActivity` even forwards itself to `tv.main.HomeActivity` when a
buggy launcher starts it on a TV.

| Reference (tv/…) | What it does | KMP counterpart |
|---|---|---|
| `main/HomeActivity` + `MainFragment` + `MainPresenter` | Browse screen of card rows: **Contacts** (an "Add contact" card, then one card per conversation with presence), **Contact requests** (row only shown when non-empty), **Account settings** (edit profile, link new device, share-account QR card). Title bar: account avatar, alias, username, search and settings buttons. Background: live front-camera preview, blurred (`RenderEffect` on S+, RenderScript before). Opens the account wizard when there are no accounts | `HomeScreen` → new TV layout |
| `main/MainFragment.buildHomeChannel` + `ChannelActionHandler` | Android TV **home-screen channel** "Conversations": one preview program per conversation (avatar poster, title), deep link `jamitv://cx.ring/conversation/<account>/<uri>`; the receiver only logs | new (Android only) |
| `search/*` | Leanback search: rows "Search results" (directory) and "Conversations"; click → contact screen or call | `SearchScreen` (TV layout) |
| `contact/TVContactFragment` + `TVContactPresenter` | Detail screen: large avatar + name; actions **Video call**, **More**, plus **Add contact** / **Accept** / **Decline** / **Block** for requests and non-contacts, **Peer services** when the peer offers any. The conversation is shown **below the detail, on the same screen** | `ConversationDetailsScreen` + `ChatScreen` merged (TV layout) |
| `conversation/TvConversationFragment` + `TvConversationAdapter` (2 200 lines) | Messages + three big buttons: **Send text** = *speech recognition* (`RecognizerIntent`, no keyboard), **Send audio** = record with `MediaRecorder` then a play/send dialog, **Send media** = `camera/CustomCameraActivity` (photo or video) then a preview/send dialog. Save/open/share received files | `ChatScreen` (TV input bar) |
| `contact/more/TVContactMoreFragment` | Leanback preferences: Remove conversation, Delete contact / Leave group / Leave feed, each with a confirmation | `ConversationDetailsScreen` actions |
| `contact/TVPeerServicesFragment` | Dialog listing the peer's services, connect/disconnect tunnel, copy link, open URL | whatever KMP has for peer services (check) |
| `call/TVCallActivity` + `TVCallFragment` | Full-screen call: shows over the lock screen and turns the screen on, PiP on leave, any key or touch shows the controls and restarts their hide timer. Accept, decline, hang up, mute, add participant, conference participant overlay. No dial pad, no audio-route menu, no wake lock | `CallScreen` (TV layout) |
| `settings/TVSettingsFragment` (`tv_account_general_pref.xml`) | About; **auto-answer**; **rendezvous**; delete account; video: hardware encoding, bitrate, resolution (filtered to the camera's maximum) | subset of `AccountSettings*` / `AppSettings` |
| `account/TVAccountWizard`, `TVHomeAccountCreation`, `TVJamiAccountCreation`, `TVJamiAccountConnect` (JAMS), `TVJamiLinkAccount`, `TVProfileCreation` | GuidedStep onboarding: create, link, JAMS, profile | `WelcomeScreen`, `CreateAccountScreen`, `ImportAccountScreen`, `LinkDeviceImportScreen`, `ProfileSetupScreen` |
| `account/TVImportWizard` + `TVImportArchiveReceiverActivity` | Import a `.jac` backup; the receiver is a second **LEANBACK_LAUNCHER** entry and also takes `VIEW`/`SEND` of `*.jac` files | `ImportAccountScreen` + intent filter |
| `account/TVExportWizard` | Link a new device from the TV (the "add device" card) | existing link-device export flow |
| `account/TVShareActivity` | Full-screen QR of the account URI with a shared-element transition | existing share/QR screen |
| `about/*` | About details | `AboutScreen` |

TV switches **outside** `tv/` (checked):
- `CallServiceImpl`: on a TV, calls are always `CALL_ALLOWED` — no Telecom/ConnectionService.
- `NotificationServiceImpl`: on a TV a call notification is not posted; `startCallActivity`
  opens `TVCallActivity` directly; file-transfer notifications are skipped.
- `SharedPreferencesServiceImpl`: default video resolution **720** on TV, 480 on phones.
- `AvatarDrawable`: darker avatar background on TV.
- Manifest: `android.software.leanback` `required="false"`, camera/microphone/telephony features all optional,
  `WRITE_EPG_DATA` for the channel, `TVCallActivity` with `supportsPictureInPicture`.

---

## Track A — Android TV

### Design decisions (proposed)

1. **Same APK, same `MainActivity`, TV *layouts* rather than a second UI.** A form-factor flag
   (`LocalFormFactor` / `isTv` from `DeviceRuntimeService`) chosen at start-up; screens that differ
   on a TV get a TV composable next to the phone one and **share the ViewModel**. That follows the
   reference's behavioural model (same services, TV screens) without Leanback, which is
   View-based and would be a second UI toolkit in the app.
2. **TV composables in `commonMain`, plain Material 3 + focus modifiers, no `androidx.tv:tv-material`.**
   `tv-material` is Android-only. Keeping the TV screens in `commonMain` means D-pad/keyboard
   focus also works on macOS for free, and they stay available if Compose ever ships for tvOS.
   Cost: we write the focus ring, the "scale on focus" card and the row scrolling ourselves (small).
3. **Text input:** TV keyboard *and* voice. The reference supports voice only. Compose's
   `TextField` gets the Android TV IME. Speech recognition (`RecognizerIntent`) is an Android-only
   `expect` with a no-op elsewhere.

### Milestones

| # | Milestone | Done when |
|---|---|---|
| A0 | Device reality check | the ABI question below is answered; an arm64 Android TV emulator boots the current APK |
| A1 | Installable on TV | APK appears in the TV launcher with a banner, starts, onboarding works with the remote |
| A2 | D-pad navigation everywhere | every screen in the main graph can be reached and operated with the D-pad + Back only (no touch) |
| A3 | TV home + conversation | browse-row home, contact detail with conversation, requests row, search — reference parity |
| A4 | TV calls | incoming call takes over the screen (no Telecom), controls auto-hide, PiP, 720p default |
| A5 | TV settings + account flows | reference settings subset, `.jac` import entry point, link-device export, share QR |
| A6 | Home-screen channel | "Conversations" channel with deep links into a conversation |

### A0 — device reality check (do first, it can change the scope)

- **ABI.** The APK is `arm64-v8a` only (`android-app/build.gradle.kts:104`, checked). Many Android TV
  devices run a **32-bit userspace on a 64-bit CPU**. The Chromecast with Google TV is believed to
  be one. Such devices cannot install the APK at all. Check every target device with
  `adb shell getprop ro.product.cpu.abilist`. If the devices that matter are 32-bit, track A
  needs an `armeabi-v7a` `libjami-core-jni.so` paired with the same 712-native SWIG bindings
  (`doc/daemon-upgrade.md`). We have never had one, and the official cx.ring APK we take the
  library from would have to ship one.
- **Emulator.** Apple-silicon Android TV system images are arm64. The x86_64 images are excluded
  for the same 16 KB-alignment reason as phones. This Mac is iOS-only for Android work
  (memory: Android builds and jniLibs are on another machine), so A-track runs happen there.

### A1 — installable on TV

- Manifest (`android-app/src/androidMain/AndroidManifest.xml`): add `uses-feature`
  `android.software.leanback` and `android.hardware.touchscreen` both `required="false"`. Check
  that camera, microphone, telephony, bluetooth and location are all `required="false"`: any
  required feature hides the app in the TV Play Store. Add a `LEANBACK_LAUNCHER` category on
  `MainActivity`. Add an `android:banner` (320×180 xhdpi). Add a second `LEANBACK_LAUNCHER`
  intent filter (or an alias) for `.jac` import, as the reference has.
- `isTv()` in `androidMain` (`UiModeManager`), exposed through `DeviceRuntimeService` so common
  code can read it.
- `CallService.android` / `NotificationService.android`: TV branch as in the reference: no
  Telecom, no call notification, the call screen opens directly, no file-transfer notifications.
- Default video resolution 720 on TV (`video_resolution_default_tv`).
- Permissions: camera/microphone are usually *absent* on a TV, not denied. Screens must handle
  "no device" (`HardwareService` reports no camera) separately from "denied".

### A2 — D-pad navigation (the bulk of the work)

- Audit every screen for focusability: clickable rows, icon buttons, chips, the bottom bar,
  dialogs, bottom sheets (sheets are awkward on TV; use dialogs), the chat list (reverse
  layout, long-press menus → a "more" button or the menu key).
- Initial focus per screen (`FocusRequester` + `LaunchedEffect`) and focus restoration on Back
  (when a list returns, focus goes back to the item that was opened).
- A visible focus indicator in `JamiTheme` (border + slight scale), used by `JamiButton`,
  `JamiIconButton`, list items and cards.
- Only 3 files in `commonMain` handle keys or focus today (checked), so this is new ground.
  Compose UI tests with key events (`performKeyInput`) go into `commonTest` where they run
  headless.

### A3 — TV home and conversation

- **Home:** a vertical stack of horizontal card rows like the reference (Contacts with "Add
  contact" first; Contact requests when non-empty; Account: edit profile, link device, share QR),
  title bar with avatar, alias, search and settings. Fed by the existing `HomeViewModel` (the
  smartlist and pending lists are already there).
- **Blurred camera background:** skip in A3 (cosmetic, needs a camera most TVs lack). Use a
  static gradient; revisit later.
- **Contact + conversation:** one screen: detail header with actions (Video call, More,
  Accept/Decline/Block, Add contact), the message list below. Input bar: text field, a mic button
  (speech → text), Send audio (record → preview → send; reuse the existing voice-message
  recorder if KMP has one), Send media (a file picker. A camera capture screen only when a
  camera exists).
- **Search:** existing `SearchScreen` with a TV layout (results row, conversations row).

### A4 — TV calls

- The call screen from A1's direct launch, with show-when-locked / turn-screen-on (the shared
  call activity may already do this on phones: check).
- Controls: show on any key, hide after a timeout (reference `handleVisibilityTimer`).
- PiP on Home (already supported on phones via `PictureInPictureManager.android.kt`, checked).
- Hide audio-route and dial-pad controls on TV.
- Volume keys control the call stream (`volumeControlStream = STREAM_VOICE_CALL`).

### A5 — settings and account flows on TV

- Settings: one TV list with the reference subset (auto-answer, rendezvous, video hw encoding,
  bitrate, resolution filtered to the camera maximum, delete account, About). The full settings
  graph should still be reachable for parity.
- Onboarding: the existing screens with A2's focus work. QR scanning is not possible without a
  camera, so linking a device uses the PIN/code path only.
- `.jac` import from a file `VIEW`/`SEND` intent, plus the TV launcher entry.

### A6 — home-screen channel

- `androidx.tvprovider`: a preview channel "Conversations" (`navigation_item_conversation`), one
  program per conversation, avatar poster via `FileProvider` with read permission for the
  launcher, deep link into the conversation. The app already handles deep links (check the
  scheme), so the reference's `jamitv://` scheme can map onto the existing navigation.
- Refresh on smartlist change, throttled. Delete programs of removed conversations.

### Strings

Reuse the reference keys as they are (`tv_contact_row_header`, `tv_send_text`, `tv_send_audio`,
`tv_send_video`, `tv_action_more`, `tv_send_audio_dialog_message`, `tv_audio_play`/`pause`,
`tv_audio_recording`, `tv_dialog_send`, `tv_media_preview` in `strings.xml`;
`account_tv_settings_header`, `account_tv_add_contact`, `account_tv_about` and `tv_about_*` in
`strings_account.xml`), then `scripts/sync_android_strings.py` brings in their translations.

---

## Track B — tvOS

### Walls found today (checked)

1. **No Compose UI for tvOS.** Gradle module metadata in the local cache:
   `org.jetbrains.compose.ui:ui:1.10.1` publishes native variants for `ios_*` and `macos_*` only.
   `components-resources:1.10.1` is the same. `compose.runtime:1.10.1` *does* publish
   `tvos_arm64` / `tvos_simulator_arm64` / `tvos_x64`, and so do kotlinx-coroutines and
   kotlinx-serialization. So shared **logic** can compile for tvOS; the shared **UI** cannot.
   Navigation Compose, Koin Compose and `lifecycle-runtime-compose` depend on compose-ui and are
   out too. Not yet checked: Koin core, SQLDelight native driver, Okio, Ktor, kotlinx-datetime,
   atomicfu and JetBrains `lifecycle-viewmodel` (all 20 ViewModels extend it). Most are believed
   to publish tvOS. T0 checks every one of them.
2. **No libjami for tvOS.** `jami-client-ios` has no tvOS build (no `tvos`/`appletv` in its
   build scripts, checked); contrib has no `appletvos` / `appletvsimulator` platform. Every
   contrib package (ffmpeg, gnutls/nettle/gmp, pjproject, opendht, dhtnet, libgit2, …) has to be
   cross-built for a new SDK. tvOS marks `fork`, `exec*` and `system` unavailable, so any
   dependency that calls them fails to compile. That is the main unknown.
3. **Storage.** Apple's tvOS guidance is that local storage is limited, that an app should
   expect only its caches to be writable, and that caches can be purged; persistent data belongs
   in iCloud/CloudKit, and `NSUserDefaults` is capped (~500 KB). Jami keeps the account archive
   (private keys), the conversation git repositories and the SQL database locally. A purge would
   delete the account. The details are unverified and are T0's job. If it holds, a TV can only
   be a **linked secondary device**, never the only holder of an account, and the app must
   survive losing everything.

### Further tvOS constraints (to confirm in T0, from platform knowledge)

- **No camera or microphone on the box.** tvOS 17+ offers **Continuity Camera**: an iPhone or
  iPad acts as camera and microphone through `AVContinuityDevicePickerViewController`. Calls
  without one are receive-only at best. The daemon's iOS capture path and the wrapper's
  `#if TARGET_OS_IOS` blocks (`TARGET_OS_IOS` is 0 on tvOS) decide how much of the iOS video code
  carries over.
- **No CallKit, no PushKit**, and apps are suspended in the background. Incoming calls and
  messages arrive only while Jami is in front, which is acceptable for a TV.
- **No WebKit**: the collaborative editor (WKWebView) and opening peer-service URLs are impossible.
- **No document picker / Files.** Sending files is limited to photos (if any) and recordings.
- Text entry: on-screen keyboard, dictation, the iPhone keyboard via Continuity.
- **Top Shelf extension** is the counterpart of track A's home-screen channel.
- Distribution: tvOS can be added to the existing universal-purchase record (`net.jami.iosapp`,
  "WorldImagin") like macOS. It needs a tvOS App Store profile, a **layered app icon** (image
  stack) and a top-shelf image.

### UI strategy if T0 says "go"

Compose is not available, so the tvOS UI would be **SwiftUI over a Kotlin/Native framework of the
logic layer**. That needs:
- the module split from `doc/plan_ui_logic_separation_qt_ipc.md` Phase 1 (dormant since
  2026-11-07): services, models, repository, database, DI and ViewModels in a module with
  no compose-ui dependency, which `:shared`'s UI then uses. The IPC half of that plan is not
  needed. Kotlin/Native exports the framework directly;
- a Swift-friendly bridge for `StateFlow`/suspend functions (SKIE or KMP-NativeCoroutines: a new
  dependency, decision 6);
- a native SwiftUI screen set for TV: home, conversation, call, settings, link-device. It is
  roughly track A's screen list rewritten in Swift. Strings would come from the same XML through
  a generated `.strings` export.

This is the expensive part. It also departs from the "one Compose UI" architecture, which is why
it is a go/no-go decision rather than a task.

### Milestones

| # | Milestone | Done when |
|---|---|---|
| T0 | Feasibility spike | go/no-go written into this file, with evidence for each of the five questions below |
| T1 | Daemon for tvOS | `libjami-core.a` + contrib for `arm64-apple-tvos` and the tvOS simulator, at the iOS revision `f3ad801b2` |
| T2 | Wrapper for tvOS | `libJamiBridge_tvos.a` / `_tvossim.a` from `build-jamibridge.sh --tvos-only`; iOS/macOS archives untouched |
| T3 | Logic framework | `tvosArm64` + `tvosSimulatorArm64` targets on the logic module; a tvOS app starts the daemon and logs `REGISTERED` |
| T4 | SwiftUI shell + link device | link the TV to an existing account by PIN; home list; survives a cache purge (re-link) |
| T5 | Chat | conversations, text both ways, read status, receive images |
| T6 | Calls | audio/video receive; send via Continuity Camera |
| T7 | Top Shelf + packaging | Top Shelf extension, layered icon, `fastlane tvos beta` into the universal record |

### T0 — feasibility spike (cheap; run alongside track A)

1. **Dependencies:** for every `commonMain` dependency except compose-ui and the things built on
   it, check that its module metadata has `tvos_arm64` + `tvos_simulator_arm64`. List any gaps.
2. **Logic compiles:** in a throwaway branch, add `tvosSimulatorArm64()` with a source set that
   excludes `net/jami/ui/{screens,components,theme,…}` and count compile errors. That shows how
   tangled UI and logic really are (the 2026-06 survey found one Compose leak in models and one
   in ViewModels).
3. **Contrib:** configure contrib for `appletvsimulator` and build the three riskiest packages
   (ffmpeg, pjproject, gnutls). Record every `__TVOS_PROHIBITED` / unavailable-API error.
   Work in a separate worktree (like `~/Projects/jami-daemon-macos`) so the iOS daemon tree is
   untouched; follow the Homebrew `PKG_CONFIG_LIBDIR` and CMake-4 lessons from
   `doc/plan_macos.md` M1.
4. **Storage:** on the tvOS simulator *and* an Apple TV, try to write to Application Support and
   Documents, and record which writes work. Read Apple's current tvOS storage rules and quote them
   here.
5. **Continuity Camera:** check whether `AVCaptureDevice` lists the iPhone camera and microphone
   in a tvOS 17+ app, and what the daemon's AVFoundation capture would need to use it.

#### T0 results so far (2026-12-12)

**1. Dependencies — done, no gaps.** Module metadata fetched from Maven Central for the exact
versions in `libs.versions.toml`. All of them publish `tvos_arm64`, `tvos_simulator_arm64` and
`tvos_x64`: kotlinx-coroutines-core 1.10.1, atomicfu 0.27.0,
kotlinx-serialization-json 1.8.0, kotlinx-datetime 0.6.2, koin-core 4.1.0, okio 3.9.1,
ktor-client-core and ktor-client-darwin 3.0.1, SQLDelight runtime, coroutines-extensions and
native-driver 2.0.2, JetBrains `lifecycle-viewmodel` 2.9.1/2.9.4 (the base class of every
ViewModel), and compose-runtime 1.9.0. `compose.ui` 1.9.0 has none, which confirms wall 1.

**2. Logic/UI tangle — static count done; the compile spike is still to do.** In `commonMain`, files that
import Compose, compose-resources or navigation, outside the UI folders:
- `database`, `model` (29), `repository`, `services` (38): **none**.
- `di/ViewModelHelper.kt` (`@Composable` helper) and `utils/KeyboardUtils.kt` (a Modifier):
  both belong in the UI module.
- **6 of 23 ViewModels** use `org.jetbrains.compose.resources.getString(Res.string.…)` for
  user-visible messages (AccountSettings, ContactDetails, App, ProfileSetup, Conversations,
  ImportAccount). They have two fixes: emit a string key or a sealed message type and let the UI
  resolve it (the cleaner option), or keep compose-resources (it has no tvOS artifact, so that
  option fails).
- `ui/platform` (11 of 17), `ui/utils` (2 of 5), `ui/navigation`: UI side, they stay.
- 18 `expect` declarations sit in non-UI code and each needs a tvOS actual. 23 `appleMain` files
  already serve iOS and macOS. Of the 37 `iosMain` files, 16 import UIKit (most of UIKit exists
  on tvOS); `CallKitManager` and the collab editor cannot exist on tvOS.
- Estimate: the split is a moderate refactor (mostly moving files, plus 6 ViewModels changed),
  not a rewrite. The compile spike will give the real error count.

**3. Daemon — static check done; the contrib build is still to do.** At the iOS revision `f3ad801b2`:
- `system()` appears once, in the JACK audio layer (`preferences.cpp:347`), which is not built
  on Apple platforms. No `fork`/`exec` in the daemon's own sources. Contrib (54 packages) is
  unchecked; that needs the build.
- **The daemon's app-data hook is iOS-only.** `fileutils.cpp` asks the client for its data and
  cache paths (`GetAppDataPath` signal) only under `TARGET_OS_IOS`, and `TARGET_OS_IOS` is 0 on
  tvOS. So a tvOS build would silently take the macOS branch (`$HOME/Library/…`), and the same
  goes for `manager.cpp` (iOS extension flag, no ringtone playback in the daemon) and
  `jamiaccount.cpp` / `archive_account_manager.cpp`. About 20 files use the guard. A tvOS daemon
  needs a patch, `TARGET_OS_IOS` → `TARGET_OS_IPHONE` (true on iOS and tvOS) in the places
  where tvOS should behave like iOS. It is a reviewable diff, and it ties directly into item 4
  (where data may live).
- Contrib: `bootstrap` knows only macOS and iOS (`HAVE_IOS` from `BUILDFORIOS`), and `main.mak`
  sets `-miphoneos-version-min` / `-mios-simulator-version-min`. A tvOS platform means
  `-mappletvos-version-min` / `-mappletvsimulator-version-min`, the `appletvos` SDKs and a
  `compile-ios.sh` platform value. That is mechanical; the per-package failures are the unknown.

**Environment:** Xcode has the tvOS 26.4 and tvOS-simulator 26.4 SDKs, but **no tvOS simulator
runtime is installed** (`simctl list runtimes` shows iOS only). Items 4–5 need it
(`xcodebuild -downloadPlatform tvOS`, a few GB) or an Apple TV.

Go if 1–3 show a bounded amount of work and 4 allows a re-linkable secondary device. Otherwise
record the blocker and stop: tvOS is the kind of non-mobile platform `CLAUDE.md` allows to be
dropped.

Hardware: is there an Apple TV to test on? Memory says there are no physical devices for
Android. The tvOS simulator covers T1–T5, but not storage purging or Continuity Camera.

---

## Open decisions for the user

1. ~~**Scope**~~ Apple TV first (2026-12-12); track A later.
2. **Android TV devices:** which ones matter? If any run 32-bit userspace (likely the Chromecast
   with Google TV), do we take on an `armeabi-v7a` daemon library?
3. **TV UI approach (A):** TV layouts in `commonMain` sharing ViewModels (proposed), or a
   separate TV screen set in `androidMain` with `androidx.tv:tv-material`?
4. **Account creation on TV:** allow it as the reference does, or link-only? Link-only is
   required for tvOS if storage is purgeable.
5. **Blurred camera background on the TV home:** keep it for parity, or drop it?
6. **tvOS bridge library:** SKIE or KMP-NativeCoroutines? This only matters after a "go".
7. **Apple TV hardware** for T0 items 4–5?

## Out of scope

Leanback itself (we use Compose). Fire TV / Amazon Appstore packaging, Android TV push (FCM
works the same as on phones). watchOS. The collaborative editor on either TV platform.
