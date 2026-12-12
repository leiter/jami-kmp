# Plan: TV support (Android TV and tvOS)

Status: draft, 2026-12-12, branch `plan-tv`. **Android TV first** (track A); Apple TV parked
after a partial T0 spike. No code has been written. Facts marked
**checked** were read in the source or the Gradle metadata today; everything else is an
assumption to settle in the milestone that names it.

## tvOS findings at a glance (2026-12-12)

Status: **parked 2026-12-12** (Android TV first). T0 items 1–3 checked statically; nothing built
yet. No blocker found so far. Detail in "T0 results so far" below; resume from "Next".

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

**Decided 2026-12-12 (user): Android TV first, Apple TV later.** (Apple TV was picked first the
same day; T0 items 1–3 were done, then the order was swapped.) Track A below is the
implementation plan. Track B resumes at T0 item 3, and T1+ only after a "go".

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
   `tv-material` is Android-only. Keeping the TV screens in `commonMain` lets them be tested on
   the desktop JVM without a TV, and they stay available if Compose ever ships for tvOS. (The
   focus *highlight* is TV-only, so the Mac gets no visible change from it.)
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
- **Test device (2026-12-12):** the user has a **Philips Android TV** at home for later testing.
  Run the ABI check on it first. Philips TVs (TP Vision) usually use MediaTek chips, and whether
  their Android runs 64-bit apps varies by model.
- **Emulator.** Apple-silicon Android TV system images are arm64. The x86_64 images are excluded
  for the same 16 KB-alignment reason as phones. This Mac is iOS-only for Android work
  (memory: Android builds and jniLibs are on another machine), so A-track runs happen there.

### Where the work runs and how it is checked

**Decided 2026-12-12 (user): use an Android TV emulator or device as little as possible,
ideally not at all.** Checks go, in this order, to:
1. Compose UI tests in `desktopTest` with key events (Tab, D-pad, `DirectionCenter`/Enter), with
   `LocalFormFactor` set to `Tv`. They cover focus, highlight and activation;
2. Robolectric tests in `androidUnitTest` for Android-only TV branches. Set the shadow's
   `currentModeType` (`ShadowUIModeManager`): the `television` qualifier alone does not change
   `UiModeManager` (found 2026-12-12);
3. an emulator run only for what neither can show: launcher entry, banner, Play feature
   filtering, starting the call screen from the background. Each such item is listed in
   `doc/verification-queue.md` rather than run straight away.

The bullets below are the fallback for step 3.

- **Build and run on the Android machine**, not this Mac. This 8 GB Mac has no `jniLibs`
  (memory), and an Android TV emulator next to Gradle would exceed its RAM. Common-code work
  (A2's components, the TV composables, their tests) can be written and unit-tested here with
  `:shared:desktopTest` / `allTests` one target at a time; the emulator runs happen there.
- Emulator: an arm64 "Android TV (1080p)" AVD, API 34, Google TV image. The remote is the
  emulator's D-pad, or `adb shell input keyevent DPAD_*`, which can be scripted for regression
  runs (Maestro also drives D-pad keys).
- Two-device checks (message, call) pair the TV emulator with a phone emulator or the iOS
  simulator, as in `memory/no-physical-device-testing`.
- Each milestone ends with an entry in `doc/verification-queue.md` for what was not watched.

Suggested commit order: A0 → A1 (one PR) → A2 components → A2 screens (several small commits)
→ A3 → A4 → A5 → A6. Each milestone keeps the phone UI unchanged, so it can merge on its own.

### A1 — installable on TV

Current state (checked): the manifest declares `CAMERA`, `RECORD_AUDIO` and `READ_CONTACTS` but
**no `uses-feature` at all**. Android derives `camera` as a required feature from `CAMERA`, which
alone hides the app from TVs in Play. `MainActivity` has only the `LAUNCHER` category. It
already calls `setShowWhenLocked`/`setTurnScreenOn` and supports PiP.

Steps:
1. **Manifest** (`android-app/src/androidMain/AndroidManifest.xml`): `uses-feature`
   `required="false"` for `android.software.leanback`, `android.hardware.touchscreen`,
   `camera`, `camera.any`, `camera.autofocus`, `microphone`, `telephony`, `bluetooth`, `wifi`,
   `location*`. Add `LEANBACK_LAUNCHER` to `MainActivity`'s MAIN filter and
   `android:banner="@drawable/tv_banner"` on `<application>` (320×180 xhdpi, made from the launcher
   icon + wordmark). Check with `aapt2 dump badging` that no feature is required.
2. **Form factor:** `isTv()` in `AndroidDeviceRuntimeService` (`UiModeManager`), added to the
   `DeviceRuntimeService` interface (false on every other platform). A `LocalFormFactor`
   composition local set in `JamiApp` from it; screens read that, never the service.
3. **Calls without Telecom:** in `JamiTelecomManager`, skip `registerPhoneAccount` /
   `addNewIncomingCall` / `placeCall` on a TV, as the reference's `CallServiceImpl` does (always
   `CALL_ALLOWED`). Audio focus and routing then follow the non-Telecom path that already
   exists for failures on older devices.
4. **Notifications:** in `AndroidNotificationService`, on a TV: no call notification. Start
   `MainActivity` with `net.jami.action.VIEW_CALL` directly. The full-screen intent around line
   525 already builds that intent. Starting an activity from the background is allowed for a
   foreground service on TV; check this on the emulator. Skip file-transfer notifications. Keep
   message notifications (Android TV shows them since 12; reference: unchanged).
5. **Video default:** `AppSettingsViewModel` reads `VIDEO_RESOLUTION` with default 480. Make the
   default 720 on a TV (reference `video_resolution_default_tv`). **Finding (checked):**
   the preference is only written and shown (`AppSettingsScreen`). Nothing applies it:
   `CameraService.kt` iterates its own `VIDEO_RESOLUTIONS` list. So the setting does nothing
   on phones either. Wire it into `CameraService`'s size choice first (a phone fix), then the TV
   default means something.
6. **Absent hardware vs. denied permission:** a TV usually has no camera and no microphone.
   The permission flows (`ui/platform/PermissionRequester`, `PermissionDialogs`) must not send
   the user to Settings for a device that does not exist. `HardwareService` should report
   "no camera" / "no microphone" so that video and audio buttons are disabled with an
   explanation.

Tests: `isTv` false-path unit tests stay green. A Robolectric test with
`UI_MODE_TYPE_TELEVISION` covers the Telecom bypass and the notification branch. Robolectric
supports `uiMode` qualifiers.

**A1 progress (2026-12-12), all six steps in code:**
1. Manifest: 14 optional `uses-feature`s, including `fingerprint`, which `USE_FINGERPRINT` from
   androidx.biometric implies in the merged manifest. Also `LEANBACK_LAUNCHER`, and
   `android:banner="@mipmap/ic_banner"`: the five densities (320×180 at xhdpi) were already in
   the repo, identical to the reference's, just never referenced. The merged `standardDebug`
   manifest has no required feature (checked there; `aapt2 dump badging` needs a built APK,
   which needs the `.so`, so it is not run on this Mac).
2. Form factor: done in A2. `isAndroidTv(context)` (`services/AndroidTv.kt`) is the one check
   behind `AndroidDeviceRuntimeService.isTv`, Telecom and notifications.
3. `JamiTelecomManager`: on a TV `telecomManager` is null, the same path as before API 26. No
   phone account, no `addNewIncomingCall`/`placeCall`.
4. `AndroidNotificationService` on a TV: an incoming ringing call opens `MainActivity` with
   `VIEW_CALL` once per call, with no call notification and no call foreground service.
   Outgoing calls are started from the app, which already shows them. It runs before the "call
   notifications" setting on purpose: that setting hides notifications, not calls. No transfer
   notifications. Message notifications unchanged.
5. Video resolution: `HardwareService.getCameraInfo` now passes the setting to the camera
   (`CameraService.sizeForResolution`, the reference's `parseResolution`). Before, it always
   used 720×480: **a phone fix too**. The default is 720 on a TV and 480 elsewhere
   (`LocalPrefKeys.videoResolutionDefault`). Not done: re-registering the camera when the setting
   changes (the reference's `onVideoResolutionChanged`), so a change applies after the next app
   start. That needs a new `expect` member on every platform's `HardwareService`; left for later.
6. Missing hardware: Android `hasMicrophone()` was always `true`. It now checks the feature flag,
   then the audio input devices (microphone types only, no permission needed). `CallViewModel`
   (`hasCamera()`/`hasMicrophone()`, checked on a TV only) skips permission prompts for hardware
   that is not there. It cancels an audio-only call with no microphone, showing the reference's
   `call_error_no_microphone` / `call_error_no_camera_no_microphone`. `CallScreen` hides the
   permission banners and greys out the camera button (`CallAction.enabled`).

Tests: `RobolectricTvCallTest` (4): no phone account on a TV, one on a phone; the call screen
opens once and no notification is posted; the resolution mapping. Its intents need a test
stand-in `net.jami.android.MainActivity` in `androidUnitTest`. Desktop suite 1223/1224 (the old
`ConversationRowSemanticsTest`). Android unit tests 1169/1169. iOS simulator compile is green.
What needs the TV is in `doc/verification-queue.md` → H.

### A2 — D-pad navigation (the bulk of the work)

**Progress 2026-12-12 (step 1 started, not committed yet):**
- `ui/theme/FormFactor.kt`: `FormFactor`, `LocalFormFactor` (provided in `JamiApp` from the new
  `DeviceRuntimeService.isTv`, which defaults to false; the Android override reads
  `UiModeManager`), and `Modifier.tvFocusHighlight(shape)`. The highlight is a 3 dp primary
  border plus 1.06 scale while focused, **TV only**: phones and the Mac are unchanged, since on
  the Mac every mouse click moves focus. A `TvFocusHighlighted` semantics key makes it testable.
- Applied in `JamiButton` (all three styles), `JamiIconButton`, `JamiFilterChip`, `JamiToggle`.
- Tests: `desktopTest/.../TvFocusHighlightTest` (4: highlight follows Tab, OK/Enter activate,
  toggle row, never on a phone); `androidUnitTest/.../RobolectricIsTvTest` (2). All pass;
  `:shared:compileDebugKotlinAndroid` is green. Native targets were not compiled (the change is
  common code plus one Android file).
- The rest of `desktopTest`: 1212/1213. The one failure,
  `ConversationRowSemanticsTest.theLongPressMenuIsReachableAsCustomActions`, predates this work:
  it expects 4 menu actions, and `179f758c` (2026-12-08) made the home menu 5 (remove
  conversation + delete contact). Not fixed here.
- **App-wide TV feedback (second pass, same day).** A count showed that screens mostly bypass
  the Jami components: about 67 Material `IconButton`s, 71 `TextButton`s, 45
  `DropdownMenuItem`s, 55 `Modifier.clickable` rows and 8 `combinedClickable`. Instead of editing
  each, `ProvideFormFactor` (used by `JamiApp`) installs two composition locals on a TV only:
  - `LocalIndication` → `TvFocusIndication`: tint + 3 dp primary border on the focused element,
    a stronger tint while pressed, no scale (rows are full width). It reaches every `clickable` /
    `combinedClickable` / `toggleable` / `selectable` that does not pass its own indication;
  - `LocalRippleConfiguration` → primary colour, focused alpha 0.32 (Material's default is 0.1),
    for every Material component's state layer.
  So `JamiTopBar` actions, list rows, menus and dialogs' text buttons are covered without edits.
  Three call sites opt out with `indication = null` (counted): `JamiAccountSwitch` and the home
  screen's account avatar now call `tvFocusHighlight` explicitly; the call screen's full-screen
  tap area (show/hide controls) stays without one, and A4 replaces it with "any key shows the
  controls".
- **`JamiToggle` is one stop now:** the row is `toggleable` (`Role.Switch`), and the inner `Switch`
  only shows the state (`onCheckedChange = null`). Before, a remote stopped twice and the row
  announced no on/off state to a screen reader, so this also changes phones (an accessibility
  improvement).
- Tests (`TvFocusHighlightTest`, 6): highlight follows Tab; OK/Enter activate; the toggle is one
  stop and OK toggles it; a focused plain `clickable` row gets the primary border (pixel
  check); the TV installs the strong Material focus layer and a phone keeps Material's default;
  a phone gets none of it. The Material state layer is checked through its configuration, not
  its pixels: it fades in, and on a cold JVM it was sometimes undrawn at capture time.
- **Step 2, long-press: no code needed (checked 2026-12-12).** Holding OK (or Enter) past the
  long-press timeout fires `combinedClickable`'s `onLongClick`, as Android Views do on a TV. All
  six long-press menus are `combinedClickable` (conversation rows, message bubbles), so a remote
  reaches them. Pinned by `TvRemoteInteractionTest.holdingOkIsALongPress`. The only
  `detectTapGestures` users are the media viewer (double-tap resets a pinch zoom, which a TV
  cannot do) and the call self-view (tap/double-tap; A4's TV call layout decides).
- **Step 3, sheets: done.** `components/container/JamiModalSheet`: Material's
  `ModalBottomSheet` on a phone (unchanged), a centred dialog on a TV (≤ 640 dp wide, ≤ 85 %
  high, Back closes). All 10 `ModalBottomSheet`s now use it (home account picker,
  conversation-details QR, account settings QR and link-device, contact picker, and the call
  screen's audio output, DTMF, chat, participants and transfer). None animated its
  `sheetState`, so nothing was lost. Tests: `TvRemoteInteractionTest` (dialog on a TV, Back
  dismisses; sheet on a phone).
- **Step 4, focus across navigation: mechanism done, applied to the home list.**
  `theme/TvFocusMemory.kt`: `rememberTvFocusMemory()` (saved with the screen's state) and
  `Modifier.tvFocusRestorable(memory, key, initial)`. On a TV the first row takes focus when the
  screen opens, and the opened row takes it back after Back; a phone gets nothing. Navigation
  Compose disposes the list while another screen shows, which is why Compose's own
  `focusRestorer` cannot do this. On `HomeScreen`'s conversation rows
  (`ConversationListItem` gained a `modifier`). Tests: `TvFocusMemoryTest` (navigation
  modelled with a `SaveableStateHolder`, as `NavHost` does). Known gap: if the remembered
  conversation was deleted meanwhile, nothing takes focus on return.
- Build note: on this 8 GB Mac the Kotlin compile daemon (capped at 2 GB in
  `~/.gradle/gradle.properties`) twice ran out of memory on a large recompile (`GC overhead
  limit exceeded`); after `./gradlew --stop` the same build passed. It is not a code problem.
- **Step 4, per-screen walk (2026-12-12):**
  - *Every screen:* `navigation/NavScreen.kt` `screen(...)` replaces `composable(...)` for all 34
    destinations and wraps each in `theme/TvScreenFocus`: on a TV, if nothing on the screen has
    focus once it is shown, its first focusable gets it. That is usually the top bar's back
    arrow: a fallback so no screen opens without a selection. All 26 top bars are Material
    `TopAppBar`s with their own back `IconButton`, so a generic rule cannot skip them; screens
    whose content matters set a start explicitly (below).
  - *Contact requests* (home tab and `PendingRequestsScreen`): start on the first request's
    Accept. `tvFocusRestorable` now wraps its item in a focus group, so it also works on a row
    of buttons (focus enters the first). Accepting opens the conversation and removes the row,
    so there is nothing to return to.
  - *Search:* unchanged. It already focuses its field on open (the Leanback convention) and
    clears its results on return.
  - *Chat:* start on the newest message, and return to the message a picture or file was opened
    from. Not the text field: focusing it opens the on-screen keyboard at once.
  - *Conversation details:* start on Video call (reference TV contact screen); both call buttons
    remember focus.
  - *Account settings* (`SettingsCardRow`) and *app settings* (`NavigationRow`): rows that open
    sub-screens get focus back after Back (keyed by label). Their start is the fallback.
  - *Welcome:* unchanged; it has no top bar, so the fallback starts on "Create account".
  - Timing (found in tests): right after an item appears, a focus request on its group can fail
    silently. `tvFocusRestorable` retries once per frame for 3 frames, and stops when focus has
    arrived anywhere; `TvScreenFocus` waits 5 frames, so explicit items always go first.
  - Tests: `TvScreenFocusTest` (3), and `TvFocusMemoryTest` gained the row-of-buttons case. All
    15 TV tests pass; the desktop suite is 1223/1224 (the old `ConversationRowSemanticsTest`).
- Still open in A2: D-pad order and Back on the remaining screens (onboarding forms, the other
  settings sub-screens, media, call) can only be judged on a screen, so it goes to the device
  session with the Philips TV. Any new `indication = null` needs `tvFocusHighlight`.
- Build note: when the Kotlin daemon runs out of memory, add
  `-Pkotlin.compiler.execution.strategy=in-process`; the compile then uses the Gradle daemon's
  6 GB.

Order: shared components first, then screens in the order a TV user meets them.
1. **Components** (`ui/components/`): a `Modifier.tvFocusHighlight()` (focus border + scale,
   colours from `JamiTheme`), applied inside `JamiButton`, `JamiIconButton`, `JamiFilterChip`,
   `JamiToggle`, list-row composables and `JamiTopBar` actions, so most screens inherit it.
2. **Long-press replacements:** every `combinedClickable(onLongClick=…)` gets a second way in on TV,
   either a trailing "more" icon button or the remote's menu key (`Key.Menu`) on the focused item.
   This affects message bubbles (react, reply, copy, delete), smartlist rows and media items.
3. **Bottom sheets → dialogs on TV:** `ModalBottomSheet` traps or loses focus on a remote.
   Show the same content in `JamiAlertDialog` when `LocalFormFactor` is TV.
4. **Screens**, in this order: Welcome → CreateAccount / LinkDeviceImport / ImportAccount →
   ProfileSetup → Home → Search → Chat → ConversationDetails → Call → settings screens → About.
   Per screen: initial focus, logical D-pad order (`focusProperties` where layout order is wrong),
   Back behaviour, focus restored on return.
5. **Text fields:** the TV IME covers the screen; make sure the send/next IME actions work and
   that Back closes the IME before it leaves the screen.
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
  Accept/Decline/Block, Add contact, Peer services), the message list below. Input bar: text
  field, a mic button (speech → text, `RecognizerIntent` behind an `expect` that is a no-op off
  Android), Send audio (the existing `AudioRecorderService` that `ChatViewModel` already uses for
  voice messages; add a play/send confirmation as in the reference), Send media (file picker; a
  camera capture screen only when a camera exists).
- **Peer services:** `PeerServicesService` exists in `commonMain` with tests, but no screen uses
  it (checked: only `DebugLogsViewModel` reads it, to list active tunnels in the log). The reference has it on TV *and* phone, so it
  is a phone gap too. Build it once as a dialog, out of A3's critical path.
- **New files:** `ui/screens/tv/TvHomeScreen.kt`, `TvConversationScreen.kt`, `TvCards.kt`
  (avatar card, icon card, card row). `HomeScreen`/`ChatScreen` choose the TV variant through
  `LocalFormFactor` at their top, and the ViewModels are unchanged.
- **Search:** existing `SearchScreen` with a TV layout (results row, conversations row).

**A3 progress (2026-12-12):**
- **Home, done.** `screens/tv/TvHomeScreen.kt` and `TvCards.kt` (contact card, icon card, titled
  card row). `HomeScreen` hands over to it on a TV, with the same `ConversationsViewModel` state
  and actions. Layout:
  - Title bar: avatar, account name, Search, Settings.
  - Connectivity strip.
  - Rows: Contacts ("Add contact" first, which opens search; then every conversation, with
    unread badges); Contact requests when there are any (a card opens an Accept / Decline /
    Block dialog); Account (Edit profile, Link account to other devices, Share my account).
  - Static gradient background instead of the blurred camera.
  - Focus starts on the newest conversation, or on "Add contact" when there is none, and
    returns to the card that was opened.
  - "Link" and "Share" open account settings with that sheet already showing: an optional
    `open` argument on `Screen.AccountSettings` (pattern `account_settings?open={open}`; the
    plain route still matches). The two sheet flags are `rememberSaveable`, so coming back
    from a sub-screen does not reopen the sheet.
- **Every TV dialog** (`JamiModalSheet` on a TV) now starts with its first control focused. A
  dialog window opened with nothing focused, which left a remote user stuck.
- **Conversation: changed plan.** No `TvConversationScreen`. `ChatScreen` already has what the
  reference's TV conversation offers: text, audio recording, media, calls in the top bar,
  details. Since A2 it also has remote focus (newest message first, focus memory). A TV copy
  of a 3,000-line screen would have to follow every phone fix by hand. The one thing a TV
  lacked was a way to write without a keyboard: **dictation**. `ui/platform/SpeechToText`
  (`rememberSpeechToText`, an `expect`) launches the system recogniser (`RecognizerIntent`) on
  Android, with a `<queries>` entry so it can be found on API 30+. It is null on every other
  platform. The chat input shows a voice button on a TV only, and appends the result to the
  field. The reference uses `SpeechRecognizer` with its own dialog; the system activity needs
  no RECORD_AUDIO grant and brings its own listening UI.
  Not done from the list above: the reference's send-audio confirmation (the phone flow is
  kept); a TV header layout for the chat (the phone top bar has the same actions).
- **Search: unchanged.** Its list already works with the remote. Card rows would change only
  the look.
- **Peer services: not started** (out of A3's critical path, as planned; a phone gap too).
- Tests: `TvHomeScreenTest` (3): starts on the newest conversation; Right / OK opens one; Left
  reaches "Add contact"; with no conversations it starts on "Add contact"; Down reaches a
  request, whose dialog starts on Accept and accepts. **Finding:** desktop Compose does not
  move focus on the arrow keys (only Tab), so the test calls `FocusManager.moveFocus`, which
  is what Android does for DPAD_*. OK (Enter) is a real key event. Desktop suite 1226/1227
  (the old `ConversationRowSemanticsTest`). Android and iOS simulator compile green.

### A4 — TV calls

- The call screen from A1's direct launch. Show-when-locked / turn-screen-on are already in
  `MainActivity` (checked, line ~256).
- Controls: show on any key, hide after a timeout (reference `handleVisibilityTimer`).
- PiP on Home (already supported on phones via `PictureInPictureManager.android.kt`, checked).
- Hide audio-route and dial-pad controls on TV.
- Volume keys control the call stream (`volumeControlStream = STREAM_VOICE_CALL`).

**A4 progress (2026-12-12):**
- **Controls for a remote** (`CallScreenContent`):
  - On a TV the controls start focused.
  - They hide after 5 s while there is a remote picture (the existing phone timer). Every
    key press restarts the timer.
  - While hidden, the screen itself holds focus (its `clickable`, no outline), so the next key
    arrives. That first key only shows the controls, and its key-up is swallowed too, so it
    does not also press the button it lands on. Back keeps its meaning.
  - Focus requests are retried per frame (`TV_FOCUS_ATTEMPTS`), as in A2.
- **Hidden on a TV:** the audio-route button (main row) and the dial pad (More).
- **Volume: nothing to add.** During a call `HardwareService` sets `MODE_IN_COMMUNICATION`, and
  in that mode Android sends the volume keys to the voice-call stream.
- **PiP: nothing to add.** `MainActivity.onUserLeaveHint` already enters PiP during a call.
  Whether the TV allows PiP is for the device (many Android TV models do not support it).
- **Show-when-locked:** already in `MainActivity`.
- Tests: `TvCallScreenTest` (2). Controls focused at start, hidden after the timeout, and OK
  shows them without muting. No dial pad on a TV. `CallScreenContent` became `internal` for
  this. Desktop suite 1228/1229 (the old `ConversationRowSemanticsTest`); Android and iOS
  simulator compile green.

### A5 — settings and account flows on TV

- Settings: one TV list with the reference subset (auto-answer, rendezvous, video hw encoding,
  bitrate, resolution filtered to the camera maximum, delete account, About). The full settings
  graph should still be reachable for parity.
- Onboarding: the existing screens with A2's focus work. QR scanning is not possible without a
  camera, so linking a device uses the PIN/code path only.
- `.jac` import from a file `VIEW`/`SEND` intent, plus the TV launcher entry.

**A5 progress (2026-12-12):**
- **Settings: plan changed, no TV subset list.** Every settings screen works with the remote
  since A2: focus on open, focus returning to the row, toggles as one stop. A second, TV-only
  list would need maintaining beside the full one. The full graph is reachable either way, which
  was the plan's parity requirement. Not done: limiting the resolution choices to the camera's
  maximum. On a camera-less TV the video settings do nothing either way.
- **Onboarding / linking without a camera:** on a TV the link-device sheet opens on the code
  entry and does not offer the QR scanner. Search shows no "QR code" chip.
- **`.jac` import from outside, on phones too** (the reference's `ImportArchiveReceiverActivity`,
  which this app lacked):
  - `MainActivity` takes a `VIEW` of a `content:` URI (`application/octet-stream`, as the
    reference's filter). It checks the display name for `.jac`, copies the file to the cache,
    and hands it to `ImportArchiveState`. That runs before the deep-link handler, which used
    to take any VIEW URI as a contact to search.
  - Both navigation graphs open the import screen while an archive waits. The main graph got
    its own `ImportAccount` route: with an account, the import adds a second one and returns
    home.
  - The import screen pre-fills the path, even if it was already open.
  - The reference's separate TV launcher entry for import is not copied: the onboarding
    Welcome screen already offers "Import account".
- Tests: `ImportArchiveStateTest` (2). Desktop suite 1230/1231 (the old
  `ConversationRowSemanticsTest`). Compiles: `:android-app` (`MainActivity`), shared Android,
  iOS simulator.

### A6 — home-screen channel

- `androidx.tvprovider`: a preview channel "Conversations" (`navigation_item_conversation`), one
  program per conversation, avatar poster via `FileProvider` with read permission for the
  launcher, deep link into the conversation. The app already handles deep links (check the
  scheme), so the reference's `jamitv://` scheme can map onto the existing navigation.
- Refresh on smartlist change, throttled. Delete programs of removed conversations.

**A6 progress (2026-12-12):**
- `services/AndroidTvHomeChannel.kt` (androidMain), `androidx.tvprovider:tvprovider:1.1.0`
  (the reference's version). As in the reference:
  - One preview channel, "Conversations" (`navigation_item_conversation`), created once. Its id
    is kept in prefs `tv_channels`; on later runs it is updated (so the name follows the
    language) and recreated only if gone.
  - The app icon as channel logo, best-effort.
  - `requestChannelBrowsable` on creation.
- Fed by the existing `ConversationShortcutPublisher`. It already follows the smartlist and
  skips unchanged lists, so no new observer and no throttle of our own.
  `AndroidConversationShortcuts` gets the channel on a TV only (Koin binding) and passes each
  list on.
- Each publish deletes the channel's programs and inserts one per conversation (`TYPE_CLIP`,
  most recent first by weight). Removed conversations disappear with it.
- A program opens its conversation with the launcher shortcut's own intent
  (`AndroidConversationShortcuts.conversationIntent`), not the reference's `jamitv://` scheme:
  `MainActivity` already handles it.
- Posters: the avatar as PNG in `cache/tv_channel/`, served by the existing FileProvider (new
  `tv_channel` path) with a read grant to the launcher. A conversation without a picture has
  no poster (the reference draws initials).
- Like the shortcuts, the channel shows the **4** most recent conversations (the publisher's
  limit).
- Tests: `RobolectricTvHomeChannelTest` against a stand-in `android.media.tv` provider. One
  channel, one program per conversation in order, whose intent opens that conversation in
  this package; a second publish reuses the channel and deletes before inserting. Android
  unit tests 1172/1172; `:android-app` compile and manifest merge green.

### Strings

Already in `values/` (checked): `tv_contact_row_header`, `account_tv_*`, `tv_about_*`.
Reuse the remaining reference keys as they are (`tv_contact_row_header`, `tv_send_text`, `tv_send_audio`,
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

1. ~~**Scope**~~ Android TV first, Apple TV later (2026-12-12; briefly the other way round the
   same day).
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
