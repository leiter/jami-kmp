# Permission Handling Audit: jami-kmp vs jami-client-android

Audit date: 2026-06-13 · Manifest re-checked against the code 2026-10-26, and the declared list
re-read from the manifest 2026-12-08 (see "Current manifest" near the end)

---

## Declared Permissions

### jami-client-android (reference)

| Permission | Type |
|---|---|
| INTERNET | Normal |
| ACCESS_NETWORK_STATE | Normal |
| ACCESS_WIFI_STATE | Normal |
| MODIFY_AUDIO_SETTINGS | Normal |
| CHANGE_WIFI_STATE | Normal |
| VIBRATE | Normal |
| WAKE_LOCK | Normal |
| RECEIVE_BOOT_COMPLETED | Normal |
| MANAGE_OWN_CALLS | Normal |
| RECORD_AUDIO | Dangerous |
| CAMERA | Dangerous |
| READ_CONTACTS | Dangerous |
| WRITE_CONTACTS | Dangerous |
| READ_PROFILE | Dangerous |
| ACCESS_COARSE_LOCATION | Dangerous |
| ACCESS_FINE_LOCATION | Dangerous |
| POST_NOTIFICATIONS | Dangerous (API 33+) |
| BLUETOOTH (maxSdkVersion=30) | Dangerous (legacy) |
| FOREGROUND_SERVICE | Foreground |
| FOREGROUND_SERVICE_CAMERA | Foreground |
| FOREGROUND_SERVICE_MICROPHONE | Foreground |
| FOREGROUND_SERVICE_LOCATION | Foreground |
| FOREGROUND_SERVICE_DATA_SYNC | Foreground |
| FOREGROUND_SERVICE_REMOTE_MESSAGING | Foreground |
| FOREGROUND_SERVICE_MEDIA_PROJECTION | Foreground |
| FOREGROUND_SERVICE_PHONE_CALL | Foreground |
| USE_FULL_SCREEN_INTENT | Other |

### jami-kmp (before fixes)

| Permission | Type | Status |
|---|---|---|
| INTERNET | Normal | OK |
| ACCESS_NETWORK_STATE | Normal | OK |
| RECORD_AUDIO | Dangerous | OK |
| CAMERA | Dangerous | OK |
| VIBRATE | Normal | OK |
| POST_NOTIFICATIONS | Dangerous (API 33+) | Declared but never requested |
| ACCESS_FINE_LOCATION | Dangerous | OK |
| ACCESS_COARSE_LOCATION | Dangerous | OK |
| MODIFY_AUDIO_SETTINGS | Normal | OK |
| WAKE_LOCK | Normal | OK |
| BLUETOOTH_CONNECT | Dangerous (API 31+) | OK (correct modernisation) |
| USE_FULL_SCREEN_INTENT | Other | OK |
| FOREGROUND_SERVICE | Foreground | OK |
| FOREGROUND_SERVICE_DATA_SYNC | Foreground | OK |
| RECEIVE_BOOT_COMPLETED | Normal | OK |

---

## Runtime Permission Request Sites

### jami-client-android

| Location | Permission | Trigger | Method |
|---|---|---|---|
| AccountWizardActivity | POST_NOTIFICATIONS | Account creation complete | requestPermissions() |
| HomeActivity | POST_NOTIFICATIONS | App startup (with rationale dialog) | registerForActivityResult |
| ScanFragment | CAMERA | Open QR scanner | registerForActivityResult |
| ProfilePhotoFragment | CAMERA | Take profile photo | registerForActivityResult |
| CallFragment | CAMERA | Accept/initiate video call | registerForActivityResult |
| ConversationFragment | RECORD_AUDIO | Tap audio capture | requestPermissions() |
| ConversationFragment | CAMERA | Tap camera in chat | requestPermissions() |
| LocationSharingFragment | ACCESS_FINE_LOCATION | Enable location sharing | requestPermissions() |
| HomeActivity | POST_NOTIFICATIONS (rationale) | Startup, after first denial | shouldShowRequestPermissionRationale() |

### jami-kmp (before fixes)

| Location | Permission | Trigger | Method |
|---|---|---|---|
| CallScreen.kt | CAMERA | Accept/initiate video call | PermissionRequesterEffect |
| CallScreen.kt | RECORD_AUDIO | Initiate outgoing call | PermissionRequesterEffect |
| ChatScreen.kt | CAMERA | Tap camera in chat | PermissionRequesterEffect |
| LocationSharingScreen.kt | ACCESS_FINE_LOCATION | Enable location sharing | PermissionRequesterEffect |
| QrCodeScannerView.android.kt | CAMERA | Open QR scanner | rememberLauncherForActivityResult |

---

## Gap Analysis

### P1 — Blocking

#### 1. POST_NOTIFICATIONS never requested
- `jami-client-android` requests at account creation and at app startup with rationale
- `jami-kmp`: `hasNotificationsPermission()` exists in `AndroidDeviceRuntimeService` but nothing ever triggers a request
- **Impact**: Users are never prompted → push notifications silently disabled

#### 2. Foreground service type permissions missing from manifest
Android 14 (API 34) enforces that every `foregroundServiceType` value used in `startForeground()` must have a matching `uses-permission` entry. The following were missing:

| Permission | Needed for |
|---|---|
| FOREGROUND_SERVICE_CAMERA | Video calls backgrounded |
| FOREGROUND_SERVICE_MICROPHONE | Audio calls backgrounded |
| FOREGROUND_SERVICE_LOCATION | Background location sharing |
| FOREGROUND_SERVICE_REMOTE_MESSAGING | Persistent messaging service |
| FOREGROUND_SERVICE_PHONE_CALL | Call handling |

Additionally, `CallNotificationService` and `JamiDaemonService` declared `foregroundServiceType="dataSync"` instead of the actual types they use at runtime.

### P2 — Feature-breaking

#### 3. READ_CONTACTS not declared in manifest; WRITE_CONTACTS missing entirely
- `READ_CONTACTS` was not in the manifest (despite being in `PermissionRequester.android.kt`)
- `WRITE_CONTACTS` not declared
- Contacts sync calls in `AndroidDeviceRuntimeService` will fail with a `SecurityException` at runtime
- No runtime request exists to prompt the user

#### 4. No first-run permission flow
- `jami-client-android` collects notifications permission at account creation completion
- `jami-kmp` `WelcomeScreen` / `CreateAccountScreen` / `AccountSummaryScreen` request no permissions
- Users land in the app with no permissions pre-granted

#### 5. No permission rationale handling
- `jami-client-android` uses `shouldShowRequestPermissionRationale()` + `SharedPreferences` tracking
- `jami-kmp` has no rationale dialogs — repeated denials silently fail with no explanation

### P3 — Polish

#### 6. READ_PROFILE not declared
Used in `jami-client-android` for profile name query during account setup. Not declared in kmp manifest.

---

## What Is Fine

- Camera / microphone on-demand flows (call, chat, QR scan) are correctly wired via `PermissionRequesterEffect`
- Location permission for location sharing is handled
- `BLUETOOTH_CONNECT` (API 31+) replaces legacy `BLUETOOTH` correctly

---

## Fixes Applied (2026-06-13)

### Fix 1 — Manifest: foreground service type permissions
Added to `android-app/src/androidMain/AndroidManifest.xml`:
- `FOREGROUND_SERVICE_CAMERA`
- `FOREGROUND_SERVICE_MICROPHONE`
- `FOREGROUND_SERVICE_LOCATION`
- `FOREGROUND_SERVICE_REMOTE_MESSAGING`
- `FOREGROUND_SERVICE_PHONE_CALL`
- `READ_CONTACTS`
- `WRITE_CONTACTS`

Updated service `foregroundServiceType` attributes:
- `CallNotificationService`: `dataSync` → `microphone|phoneCall`
- `JamiDaemonService`: `dataSync` → `dataSync|remoteMessaging`

### Fix 2 — POST_NOTIFICATIONS requested at end of onboarding
`AccountSummaryScreen` now fires `PermissionRequesterEffect(AppPermission.Notifications)` on first
composition. If denied, a `JamiAlertDialog` explains that notifications are needed for incoming
calls and messages. After the notifications result, contacts permission is requested sequentially.

### Fix 3 — Contacts permissions added to manifest and requested at onboarding
`READ_CONTACTS` and `WRITE_CONTACTS` added to the manifest. `AccountSummaryScreen` requests
`AppPermission.Contacts` sequentially after the notifications request completes.

### Fix 4 — Basic rationale handling for notifications denial
A `JamiAlertDialog` is shown when the user denies notifications, using the
`permission_dialog_post_notifications_blocked_message` string resource that explains
they can enable the permission in device settings.

---

## Post-audit addition — `FOREGROUND_SERVICE_SPECIAL_USE` (2026-07-24)

`JamiDaemonService` declares the `specialUse` foreground service type (subtype `jami_daemon`)
so it can be started from `BootReceiver` on Android 15+, which blocks `dataSync` foreground
services from `BOOT_COMPLETED` receivers. Unlike every other permission in this audit, this one
is **reviewed by Google Play at submission** — the written case, the per-type analysis, and the
`remoteMessaging` fallback are in
[`doc/play-console-special-use-justification.md`](doc/play-console-special-use-justification.md).

Note the manifest attribute must list every type `startForeground()` can pass
(`specialUse|dataSync|remoteMessaging`): the framework requires the runtime type to be a subset
of it, and the service only uses `specialUse` on API 34+.

---

## Post-audit addition — Telecom API / `MANAGE_OWN_CALLS` (2026-06-13)

`MANAGE_OWN_CALLS` (previously declared but unused) is now consumed by `JamiTelecomManager`/`JamiConnectionService`, which register a self-managed `PhoneAccount` and route calls through the system Telecom stack. See "Telecom API / ConnectionService" in `todo.md`.

## Remaining Gaps (out of scope for this pass)

- `READ_PROFILE` not declared (low priority — profile sync via daemon bridge)
- ~~`shouldShowRequestPermissionRationale()` pre-request rationale for camera/microphone~~ — done 2026-11-25 (`deb1f39`) in the Android `PermissionRequesterEffect`, for camera, microphone, location and contacts; iOS shows the blocked dialog instead (no rationale step there)
- `FOREGROUND_SERVICE_MEDIA_PROJECTION` — **this is no longer hypothetical: screen sharing is
  implemented.** See the manifest re-check below.
- ~~Persistent "open device settings" deep-link button in denial dialog~~ — done 2026-11-25 (`deb1f39`): `openAppSettings()` and `PermissionSettingsDialog`, used by the blocked dialog and onboarding's notifications dialog

---

## Current manifest, re-read 2026-12-08

`android-app/src/androidMain/AndroidManifest.xml` declares 26 permissions, in full:

`ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, `ACCESS_NETWORK_STATE`, `BLUETOOTH_CONNECT`,
`CAMERA`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_DATA_SYNC`,
`FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`,
`FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_PHONE_CALL`,
`FOREGROUND_SERVICE_REMOTE_MESSAGING`, `FOREGROUND_SERVICE_SPECIAL_USE`, `INTERNET`,
`MANAGE_OWN_CALLS`, `MODIFY_AUDIO_SETTINGS`, `POST_NOTIFICATIONS`, `READ_CONTACTS`,
`RECEIVE_BOOT_COMPLETED`, `RECORD_AUDIO`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`,
`USE_FULL_SCREEN_INTENT`, `VIBRATE`, `WAKE_LOCK`, `WRITE_CONTACTS`.

Two of those were missing from this list while it was dated 2026-10-26:
`FOREGROUND_SERVICE_MEDIA_PROJECTION` (added 2026-11-05 with `ScreenShareService`, and already
described in the table below) and `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.

So the "jami-kmp (before fixes)" table above is historical: `READ_CONTACTS` / `WRITE_CONTACTS`
(system-contact sync), `MANAGE_OWN_CALLS` (Telecom), and five further `FOREGROUND_SERVICE_*`
types have been added since.

Differences against the reference client that remain:

| Permission | Reference | jami-kmp | Note |
|---|---|---|---|
| `ACCESS_WIFI_STATE` / `CHANGE_WIFI_STATE` | declared | not declared | No observed use in KMP |
| `READ_PROFILE` | declared | not declared | Legacy; profile comes via the daemon |
| `BLUETOOTH` (maxSdkVersion 30) | declared | not declared | KMP declares only the modern `BLUETOOTH_CONNECT`; audio routing on API ≤30 is worth a check |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | declared | declared (2026-11-05) | Backed by `ScreenShareService`; see below |

### Screen sharing and `mediaProjection` — addressed 2026-11-05, device check still owed

Screen sharing is implemented on Android (`MainActivity` runs the `MediaProjectionManager`
consent flow, `CameraService.startScreenSharing()` wires the `VirtualDisplay` to the daemon's
`Surface`), and `compileSdk`/`targetSdk` are 36. From API 34 the platform will not redeem a
screen-capture consent token unless a foreground service of type `mediaProjection` is already
running — `getMediaProjection()` throws `SecurityException` otherwise — and neither the
permission nor such a service existed, while the token was redeemed straight out of
`onActivityResult`. So screen sharing could not have worked on any Android 14+ device.

Now: `FOREGROUND_SERVICE_MEDIA_PROJECTION` is declared and
`net.jami.services.ScreenShareService` carries the type. The consent result is handed to that
service, which enters the foreground **first** and only then redeems the token, because
`startForegroundService()` is asynchronous and the activity cannot know when `startForeground()`
has run. The type was deliberately not added to `CallNotificationService`: that service starts
for every call with no capture session to back the type with.

**The original diagnosis was read off the manifest and source and was never reproduced, and the
fix has not been run on a device either** — it is compiled and the manifest merges. One
screen-share attempt on an Android 14+ device settles both.
