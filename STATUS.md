# Jami KMP - Implementation Status

**Last Updated:** 2026-12-28. Counts recounted against the source today and corrected — the
2026-12-08 figures were taken three days before collaborative documents landed, so every one of
them was low. The 2026-12-08 header also said "no code has changed since 2026-11-27", which
stopped being true on 2026-12-11; a "nothing has changed" claim in a header ages badly and is not
repeated here. iOS is on daemon `8e1637a66`, *not* `4117f880c`, which broke calls.

Where to look: the open-task list is `doc/open-tasks-2026-11-24.md`; everything owed a device
verdict is in `doc/verification-queue.md`, deliberately deferred; `doc/README.md` says which of
the 59 documents are current and which are history.

**Version:** In Development
**Primary Platforms:** Android, iOS

---

## Known Gaps (moved from CLAUDE.md 2026-11-14; section last revised 2026-10-31, with later dated entries)


All major mobile features are implemented, including CallKit (iOS) and Telecom API/ConnectionService (Android). The remaining gaps are:

- **Duplicate 1:1 rows after deleting a conversation — decision parked (2026-11-18).** Deleting a
  live 1:1 makes the daemon start a new one that the peer joins silently while keeping the ended
  copy; reproduced on the simulators. Options and the related New Conversation redesign (two real
  modes, "separate conversation" with an existing peer):
  `doc/findings-protocol-2026-11.md` → "Parked decision — 1:1 deletion and conversation creation".

- **Push notifications** — Android (FCM) and iOS (APNs + PushKit) client integration are both done (2026-07-27, see `doc/push-notifications.md`). Delivery still needs a push-capable DHT proxy holding the FCM/APNs credentials for this app, so calls and messages currently still rely on the daemon running. The iOS half now compiles and runs (it was written on a Linux host, where Apple targets are skipped, and needed five fixes on the first Mac build — see `ios_implementation_gap.md` §4.1).
- **~~Apple wrapper batch~~ — closed 2026-11-11 for iOS.** The wrapper now exposes
`connectivityChanged`, `publish` (+ the presence callback carries status and `lineStatus`), a real
`libjami::sendFile` with `parent` (the old one sent the text `file://<path>` and never transferred
a file), `setAudioMeterState` + `AudioMeter`, `createConfFromParticipantList`, call recording
(+ `RecordingStateChanged`), a per-conversation `getConversationActiveCalls`, and six configuration
signals (`VolumeChanged`, `Error`, `StunStatusFailed`, hardware de/encoding, `MessageSend`). The
`.a` files were rebuilt, the app links and starts, and `iosSimulatorArm64Test` passes. None of these
paths has been exercised live yet. `setDefaultModerator` was dropped from the batch: default moderators go through
account details (`ConfigKey.DEFAULT_MODERATORS`) on every platform. macOS keeps stubs (its `.a` is not rebuilt).
See `doc/apple-bridge-rebuild.md`.
- **macOS target compiles (2026-11-26, `b9cdeba0`)** — *(superseded: the macOS app now runs and is on TestFlight, see "macOS" below)* 0 errors on macosArm64 and macosX64, from 98. The UIKit-free Darwin code (DaemonBridge, Settings, FileUtils, QR/Hash utils, biometrics, local prefs, …) now lives once in the `appleMain` source set; macOS got a current `HardwareService` actual. Kotlin compile, test compile and the static framework link pass; there is no macOS host app, so nothing has run. `build-jamibridge.sh`'s macOS stage still fails on UIKit code compiled against the macOS SDK.
- **iOS video in calls** — implemented 2026-11-11 (branch `ios-video-pipeline`); **exercised in
  a real call on 2026-11-18** (build 48, iPhone ↔ Pixel) and found broken in six distinct ways.
  All six were fixed in `1cbbc3b` and shipped as TestFlight build 50, which is **not itself
  re-verified**. Outgoing frames go via `getNewFrame`/`publishFrame`, incoming via a `SinkTarget`
  per sink rendered into an `AVSampleBufferDisplayLayer`.
  - The sharpest of the six was shared, not iOS: `CallViewModel.handleVideoEvent` took *every*
    started sink as the remote one, the daemon's own `camera://…` sink included, so the iPhone
    showed its own camera full screen as the received video.
  - Still open from that session: R1 (answering via CallKit turns our video off), R3, R4, R5, E1
    — see `doc/findings-protocol-2026-11.md` → "Video call test session (build 48…)" for the
    symptom/cause table, and `~/.claude/plans/ios-video-receive-end.md` for the plan items.
  - PiP still not done. See `doc/ios-video-pipeline.md` §0.
- **Android backup — ported from the reference client 2026-12-28; device verification owed.**
  The manifest declared `allowBackup="true"` with no rules of any kind, so Android auto-backup
  was free to copy the daemon's files directory — account private keys, every swarm's git
  repository, the message history and the SQLDelight database — to the user's Google Drive, and
  to restore it onto another device, which would leave two devices presenting one identity.

  The reference client's whole approach is now in `net.jami.android.backup`: every domain is
  excluded from both cloud backup and device transfer, `fullBackupContent="false"`, and
  `allowBackup` is a version-qualified bool that is **false below Android 16** — because the
  opt-out from restricted backup mode is only read from 16 on. The system's automatic machinery
  therefore carries nothing at all, and `JamiBackupAgent` is the only path data can take: it
  writes only for a local device-to-device transfer, refuses to run while the daemon is up,
  never exports `ring_device.key`/`.crt`, and stages a restore under `noBackupFilesDir` against
  a sender-written file count before publishing it. 18 Robolectric tests cover those rules.

  **Two caveats.** The settings half had to be re-authored rather than ported — jami-kmp keeps
  client settings in SQLDelight, not `SharedPreferences`, so `ClientSettingsBackup` carries the
  seven `KMP.Settings.*` documents under the same allowlist/validate/stage discipline. And two
  Android-17-only pieces are **not** ported, because AGP 8.7.3 cannot resolve the `android-37.0`
  platform layout and so `compileSdk` cannot be raised until the AGP 9 stage: the
  `FullRestoreDataInput` transport check on restore, and `onEstimateFullBackupBytes`. Both are
  marked in the source. **No transfer has been performed on hardware** — see
  `doc/verification-queue.md`.
- **~~Feeds~~ — built and run on two phones, 2026-12-28.** All six phases of
  `doc/plan_feeds.md` are on `main` and CI-green: daemon mode 5, the posts-and-comments
  projection, post-card rendering, history paging, invitation grouping, and the creation flow
  with a Feeds filter. Creating one works on Android and on iOS (created on an iPhone,
  reported 2026-12-30); macOS is wired but **not yet run** — `supportsFeedCreation` is false only where the bridge is a
  stub (desktop), and the entry point is left out there; reading and taking part in someone else's feed works on every platform.
  Two upstream fixes turned out not to apply here and two defects upstream never had did:
  see phases 4 and 5 in the plan.
  A feed was **created, posted to, commented on, invited to, joined and filtered on hardware**
  (Pixel 7a + Pixel 2). The piece that had only ever been assumed is now measured: the daemon
  reports `text` and `textReply` **separately** for a feed, so a follower genuinely gets
  `[textReply, fileReply, reaction, edit, delete, deleteFile]` without `text`, and the
  comment-only composer behaves accordingly. Still untested: attachments inside a post versus a
  comment, a feed whose history is only membership notices, the create-retry path, and whether
  the "Joinable feeds" heading ever renders — that last one needs a device holding a feed
  request and a conversation request at the same time. See `doc/verification-queue.md` entry 14,
  and entry 15 for the one bug the run found.
- **Message threads** — upstream has thread state and a threading test; jami-kmp has no reference
  to `threadId` anywhere. Open and unstarted.
- **Contact lists** — blocked on one scoped daemon bump, now measured. The official cx.ring 509
  library *does* export `getContactMetadata`/`setContactMetadata` (743 exports against the 712 the
  bindings declare), so the bump unblocks this and nothing else of substance. It costs regenerated
  bindings plus five renamed call sites — the four `ExposedService` → `SharedService` calls and
  `Callback_onConferenceInfosUpdated` — each a rename that aborts at startup rather than failing to
  compile. `doc/daemon-upgrade.md` → "What moving to 509 means". Note the daemon treats contact
  metadata as *account-private* registers never shared with the contact, so "lists" are private
  annotations, not a shared property.
- **Chat plugins** — Jami plugin system not ported to KMP. Menu item shows a "not yet supported" snackbar.
- **OsmMapView (Desktop/macOS)** — no viable JVM or AppKit map library in scope; shows coordinate text instead of a map.
- **Desktop DaemonBridge** — all 100+ methods are no-ops. Architectural blocker: SWIG-generated JNI classes conflict with KMP's Android plugin, requiring a separate JVM module. Deprioritised.
- **~~Web/JS platform~~ — dropped 2026-12-28.** The Kotlin/JS target, `shared/src/jsMain` (44 files), the `web-app` module, `kotlin-js-store/` and `docs/REST_BRIDGE_API.md` were removed. The daemon bridge there was never more than REST stubs against a server that was never written, and the source set had stopped compiling (107 errors) while `commonMain` moved on. `git log` keeps all of it; reviving it starts with the bridge server, not the client.
- **~~Sending into a not-yet-live 1:1 swarm~~ — closed 2026-09-18.** The daemon never delivers a message committed into a 1:1 swarm that has no peer device, so such sends are no longer handed to it: `SendQueueService` + `OutboxStore` hold them while the conversation is `Syncing` or the peer's role is `invited`, persist them, and send once the conversation is live — on `ConversationReady`, on the peer joining, or after the next smartlist load, so they survive a restart. Started from both hosts (`JamiApplication`, `IOSApplicationHelper`). Still outstanding: UI-driven verification on real devices — the `send-before-member-join` e2e scenario bypasses the outbox. See `doc/stabilization-findings-2026-09-04.md` (F1/F4).

---

## ✅ Fully Implemented & Working

### UI / Navigation
- 37 screen files with type-safe navigation (33 routes), 23 ViewModels, 36 services
  (recounted 2026-12-28)
- Loading, Onboarding, and Main navigation graphs
- Material 3 design with JamiTheme (semantic + component token layers)
- Reusable UI components (buttons, inputs, avatars, dialogs, etc.)
- Dark/light theme support with user preference
- Auto-navigate to incoming call screen when app is in foreground

### Calling
- Full call UI: incoming, outgoing, ongoing, held, conference states
- Video rendering (local preview + remote stream via VideoSink)
- Audio/video mute, speaker toggle, camera switch (the switch re-points the daemon's video
  source since 2026-12-31; before that the peer kept receiving the front camera — see
  `doc/verification-queue.md` → B)
- DTMF dialpad
- On-hold / resume
- Conference calls: participant grid, moderator controls (mute/kick/video/lock)
- Screen sharing (Android: VirtualDisplay → Surface → daemon, held up by a dedicated
  `mediaProjection` foreground service — required from API 34, added 2026-11-05, not yet
  run on a device)
- Picture-in-Picture (Android: PictureInPictureParams with auto-enter)
- Foreground auto-navigation to call screen (SharedFlow-based, avoids StateFlow dedup bug)
- Mic / camera permission banners in-call with re-request flow
- Ringtone + audio state management (HardwareService)
- Call history logged to SQLDelight
- CallKit integration (iOS): incoming calls use the native call UI and wake the device from background via `CXProvider`/`CXProviderDelegate`
- Telecom API / ConnectionService (Android): self-managed `PhoneAccount`, calls appear in the system call log and route through Bluetooth/car audio
- Push notifications (client side): FCM (Android) and APNs + PushKit VoIP (iOS) both wired to wake the daemon on push arrival — see Push Notifications below

### Conversation Features
- Conversation list sorted by last activity
- Message sending and receiving (text, emoji) — including the first send into a still-bootstrapping
  1:1 swarm, which used to be silently dropped (F1/F4 in `doc/stabilization-findings-2026-09-04.md`).
  A send into a conversation that is `Syncing`, or whose peer is still `invited`, now goes to the
  durable outbox (`SendQueueService` + `OutboxStore`) and is handed to the daemon on
  `ConversationReady`, on the peer joining, or after the next smartlist load — so it survives a
  restart. Started from both hosts (`JamiApplication` on Android, `IOSApplicationHelper` on iOS)
- Message drafts with auto-save
- Chat bubbles with sender names
- File sending and download
- Audio recording in chat (MediaRecorder / AVAudioRecorder)
- Location sharing with OpenStreetMap (Android + iOS with MapKit)
- Camera capture integration
- Message search and filtering
- Conversation list ordering: pinned first, then the user's **Conversation sort** choice —
  last activity, alphabetical, or unread first. The setting is DHT-synced, so a change made on
  another device re-sorts the open list without a reload (2026-10-31; was stored but unread
  before, B15)
- Group conversation management: add/remove members, leave conversation, rename group, change group avatar, admin role badges
- Link detection in chat messages
- Conversation media gallery (3-column grid of shared images/videos)
- Collaborative documents (2026-12-11, branch `collab-documents`): a Documents tab in
  conversation details, a document card in the chat, "New document" in the attach menu, and an
  editor (the reference's Quill + Yjs page in a WebView / WKWebView) with live cursors, rename,
  version history and restore, images, and export to PDF/HTML/Markdown/text. Permission-gated by
  the swarm's `CreateDocument`/`DeleteDocument`/… keys. iOS run on two simulators (live editing works both ways); Android compiled, never run; see
  `doc/verification-queue.md` → G

### Account Management
- Multi-account support and account switching
- Account creation: new Jami account, SIP account, import, link-device
- Profile management (avatar, display name)
- Account export/backup
- Biometric authentication (Android BiometricPrompt, iOS/macOS LocalAuthentication)
- System contacts sync (Android: ContactsContract lookup by SIP/IM address + PhoneLookup fallback, merged into Jami contacts)
- Device management
- Account migration dialog
- Certificate management (`CertificatesScreen`): list pinned certificates, pin from file, unpin,
  set trust status — rows collapsed on the SHA-1 fingerprint, every id acted on

### Contact Management
- Contact list, contact requests (accept/reject)
- Trust and block/unblock contacts
- Blocked contacts screen
- QR code generation (account sharing) and camera scanning (CameraX + ZXing on Android; AVFoundation on iOS)

### Notifications
- Android: full notification channel setup (calls, messages, file transfer, background service)
- iOS/macOS: UNUserNotificationCenter integration
- NotificationGuard: quiet hours with midnight wraparound, per-type control (calls, messages,
  requests). Quiet hours silence calls rather than hiding them (B12, 2026-11-06)
- "Block unknown contacts" is enforced on incoming calls and conversation requests
  (B14, 2026-11-06)
- Contact requests raise a notification. `showIncomingTrustRequestNotification` was implemented
  on all five platforms and called from none, so an incoming request was completely silent;
  `ConversationFacade` now drives it from every change to the account's pending set, deduped
  through the `req_` preference key, with Accept/Decline actions on Android (2026-11-06)
- Per-type notification control (calls / messages / requests) and quiet hours via NotificationGuard
- Full-screen intents for incoming calls (Android)
- Incoming call notification with Answer / Decline actions
- Ongoing call notification with Hang-up action
- Notification cancelled immediately when user answers from notification

### Settings
- SettingsRepository with reactive StateFlows (all settings DHT-synced)
- Privacy settings enforced: read receipts, typing indicators, link preview
- Notification settings enforced via NotificationGuard
- Call settings: auto-answer with configurable delay, video preference
- Per-conversation settings: mute, pin, custom notifications
- Draft persistence per conversation
- App appearance settings (theme, compact mode and conversation sort order all applied)
- System settings: start on boot, run in background (LocalPrefs)
- Debug logs viewer (`DebugLogsScreen`, Advanced → Debug logs) with share/export; logcat capture on Android
- Call recordings browser (`RecordingsScreen`) — list and play daemon-written recordings (Android)

### Background Services
- Android: JamiSyncService foreground service with timeout-based lifecycle
- iOS: background task scheduling
- Connectivity change handling; sync restart on network recovery

### Testing
- 152 Kotlin files in the test source sets (recounted 2026-12-08): commonTest 112, iosTest 14,
  desktopTest 12, androidUnitTest 5, macosTest 4, jsTest 4, androidInstrumentedTest 1. Of these
  **125 carry `@Test`** (commonTest 106, iosTest 10, desktopTest 8, androidInstrumentedTest 1);
  the rest are infrastructure — the per-platform `TestPlatformServices` / `PlatformTestKoin` /
  `TestHardwareService` / `TestDatabaseDriver` actuals, which is all macosTest and jsTest hold, plus
  the one androidUnitTest file carrying the seven Robolectric subclasses that inherit their test
  methods from commonTest. (The old "97 test files / 70 in commonTest" figure was already stale
  when it was last copied forward.)
- `:shared:iosSimulatorArm64Test` — **0 failures** (last run 2026-11-25, 1133 tests). This is
  the suite run on the Mac.
- `:shared:desktopTest` — **1162 tests, 0 failures** (2026-11-27, on the Android machine).
- `:shared:testDebugUnitTest` — **1116 tests, 0 failures** (2026-11-27). The common tests run
  against the *Android* actuals here. Seven classes need a real Context (platform services, or
  just reading a string resource, which on Android goes through the module's assets): they are
  excluded from this task by name and re-run under Robolectric by `net.jami.robolectric.*`
  subclasses in `src/androidUnitTest`, which inherit the test methods and add only the runtime
  setup. **Keep both halves in step** — dropping an exclusion puts that class back to failing
  here, not to being covered twice. Details: `doc/open-tasks-2026-11-24.md` → "Closed 2026-11-27".
  Those subclasses run at **SDK 36**, the project's compileSdk, on Robolectric 4.16.1 since
  2026-12-08 (they were pinned to SDK 34 because 4.14.1 shipped no runtime past API 35); 106 of the
  1116 tests above are the Robolectric ones.
- ViewModel tests, model tests, service integration tests, utility tests
- `runTest` + `advanceUntilIdle` pattern throughout
- `TestFixtures.kt` with stub `DaemonBridgeApi` for isolated ViewModel testing

---

## 🚧 Partially Implemented

### AppSettingsScreen
- All settings UI present and wired
- Screenshot blocking: **done on Android** (`WindowSecure.android.kt` adds/clears `FLAG_SECURE`
  reactively). On iOS it covers the window while `UIScreen.isCaptured` is true and in the
  app-switcher snapshot, but **screenshots themselves cannot be blocked through public API** —
  see `ios_implementation_gap.md` §3.3
- Audio/video hardware: noise suppression and echo cancellation are applied —
  `SettingsRepository` calls `DaemonBridge.setNoiseSuppression()` / `setEchoCancellation()` on
  load and on every toggle. (Android routes `setEchoCancellation` to the daemon's `setAgcState`,
  which is automatic gain control, not echo cancellation — noted in `ios_implementation_gap.md` §2.2)

### Settings stored but not applied

Flagged by reading the code on 2026-10-26. These are hypotheses from
`doc/manual-test-plan-2026-09-10.md` (B10–B16) that have **not been given a device verdict** — all
seven are queued in `doc/verification-queue.md` §A. The
static evidence still holds for the three below; B13, B15 and B16 were implemented on 2026-10-31
and have moved to the list after them.

- ~~**Notification sound / vibration toggles** (B10, B11)~~ — **closed in `11ada3b`** (found
  during the 2026-11-24 reconciliation): the settings now pick a notification channel that carries
  the chosen sound and vibration, since Android fixes both when a channel is created. A device
  verdict is still owed.

**Closed 2026-11-06** (code written; a device verdict is still owed):

- **Block unknown contacts** (B14) — enforced on the two surfaces a stranger can reach:
  `CallService.onIncomingCall` refuses a call from a non-contact before the call is registered
  or announced (so neither the notification, the call UI, Telecom nor CallKit sees it, and the
  caller is told rather than left on ringback), and `ConversationFacade` withholds a
  conversation request from a non-contact — both when it arrives and in the daemon poll the
  request screens do on launch, so the block survives a restart. Requests are *withheld, not
  declined*: the daemon keeps them, so turning the setting off reveals them again. The
  predicate (`DaemonBridgeApi.isConfirmedContact`) asks the daemon's contact list rather than a
  client cache, and treats a banned peer as not a contact. The per-account daemon setting
  `DHT.PublicInCalls` ("Allow incoming calls from unknown contacts", Account → Call settings)
  is deliberately left alone — it is the reference client's mechanism and separately
  user-editable, and writing one from the other would give the same behaviour two masters.

- **Quiet hours suppresses incoming calls** (B12) — quiet hours no longer hide a call, they
  silence it. `shouldShowCallNotification()` dropped the `!isInQuietHours` term, and a new
  `shouldSilenceCallNotification()` drives the choice of channel on Android: calls arriving in
  the window go to `CHANNEL_CALLS_SILENT`, which is `CHANNEL_CALLS` without sound or vibration
  and without `setBypassDnd`. A separate channel is the only way — from API 26 the channel owns
  the sound, so no builder call can mute one posted to `CHANNEL_CALLS`. Importance stays
  `HIGH`, so the heads-up banner and full-screen intent survive. iOS drops the notification
  sound on the same condition. Messages and requests keep the old suppression, and blocking a
  call outright is left to the system's own Do Not Disturb.

**Closed 2026-10-31** (code written; a device verdict is still owed, as it is for the two above):

- **Auto-download on Wi-Fi / mobile data** (B13) — `ConversationFacade` now gates every
  auto-accept site on `autoDownloadWifi` / `autoDownloadMobile`, chosen by
  `HardwareService.isMeteredNetwork()` (Android: `NET_CAPABILITY_NOT_METERED`, which also
  catches a metered Wi-Fi link and a phone hotspot; iOS: `nw_path_is_expensive`; desktop:
  always unmetered). Manual downloads are untouched — asking for a file is the user
  overriding the setting. The iOS half (`nw_path_is_expensive`) compiles since 2026-10-31
  (`:shared:compileKotlinIosSimulatorArm64` on a Mac); the cellular branch is still a device check.
- **Conversation sort order** (B15) — applied in `ConversationsViewModel.conversationComparator()`.
  Pinned conversations stay on top under every mode, as in the reference client; each mode ends
  with a timestamp tiebreak so the order is total and therefore stable across reloads.
- **Compact mode** (B16) — `ConversationsState.isCompactMode` mirrors the setting and
  `ConversationListItem` drops most of its vertical padding and its inter-line gap when it is on.

### File transfers
- Sending in swarm conversations, download, and the transfer UI — done
- Auto-accept is enforced in `ConversationFacade` against both the size limit and the
  Wi-Fi / mobile-data toggles (2026-10-31, B13 above)

### Account settings
- Profile editing, media, messages, advanced — done
- Change password and account export — **done** (both reach `DaemonBridge`; the earlier
  "deferred" note here was stale)

### Incoming call screen
- Incoming video calls now show the correct "incoming video call" string, and notification-driven
  accept resolves `hasVideo` from the call's media list
- The live camera preview while a video call is ringing and the separate "accept audio only"
  button are both present (`a79e345`; `CallViewModel.startIncomingPreview`, `onAcceptAudio` in
  `CallScreen.kt`). This line said they were missing until 2026-11-24.

## ❌ Not Yet Implemented

### Push Notifications — delivery infrastructure only
- Client integration (FCM/APNs token registration, `DaemonBridge.setPushNotificationConfig()`, wake-on-push) is done on both platforms
- The iOS half **now compiles and runs** — built on a Mac and launched in the simulator (2026-10-14)
- Still blocked: the push is sent by the DHT proxy, not the peer, and the public proxy only holds SFL's FCM credentials — needs a self-hosted `dhtnode --proxyserver` with this app's own Firebase/APNs server keys. See `doc/push-notifications.md`

### Chat Features
- Video recording in chat — deferred (requires Camera2 / AVFoundation capture session)
- Chat plugins — Jami plugin system not ported to KMP

### Maps
- OsmMapView on Desktop/macOS — shows coordinate text; no viable JVM or AppKit map library

### Desktop & Web Platforms
- Desktop DaemonBridge — all 100+ methods are no-ops; architectural blocker (SWIG/KMP conflict)
- Desktop/Web VideoSurface — placeholders only

---

## Platform Status

### Android
**Status:** 🟢 Production-ready for all implemented features

- JNI bridge to libjami via SWIG — working
- **Daemon library (2026-12-08):** `arm64-v8a` runs the `libjami-core-jni.so` **extracted from the
  official cx.ring 507 APK**; its 712 exported `Java_…JamiServiceJNI_*` symbols match the 712
  natives in the committed `JamiServiceJNI.java` exactly. Locally built daemon revisions are
  currently *not* usable: `4117f880c` SIGSEGVs in `Sdp::printSession` on every outgoing call, and
  the local contrib tree that produced it was a mixed NDK-29/NDK-30 build, which fails as memory
  corruption rather than as a build error. `arm64-v8a` is now the only ABI in the tree and the only
  one in `abiFilters`: the stale February 2026 `x86_64/` libraries (659 exports, so they could never
  have loaded) were moved out to `../so-archive/stale-x86_64-2026-02/` on 2026-12-08, and
  `armeabi-v7a` was dropped from `abiFilters`, which had listed it with no library to back it.
  Detail and the pairing check: `doc/daemon-upgrade.md` → "STATE"
- Full call stack: audio, video, conference, screen share, PiP
- Telecom API / ConnectionService integration (system call log, Bluetooth routing)
- FCM push client integration
- Notification system complete with settings enforcement
- Background sync operational
- 152 test-source files (see Testing section above)

### iOS
**Status:** 🟡 Good — core features working, platform integrations incomplete.
Built on a Mac and run in the simulator; the Obj-C++ wrapper `.a` files were rebuilt 2026-10-14
(1096 methods, all 153 header-declared ones present) and the Xcode simulator link is green.

- C interop bridge to libjami — working
- Core messaging, audio calling (1:1 and conference), profile management. Video in calls is
  implemented and was exercised on a device (see "iOS video in calls" under Known Gaps); R3–R5 and
  E1 plus PiP remain (`doc/open-tasks-2026-11-24.md` §2)
- On daemon `8e1637a66` (clean Release build) since 2026-11-26, the revision upstream iOS ships; 4117 broke calls. Conversation permissions reach the
  app through the wrapper (pull and push), checked on two simulators
- Notification system with settings enforcement
- QR camera scanning (AVFoundation)
- Location sharing (MapKit)
- Biometric auth (LocalAuthentication)
- CallKit integration for native incoming-call UI
- APNs + PushKit VoIP push client integration
- Certificate management screen (list / pin / unpin / trust), exercised on the simulator — five
  bugs found and fixed there (2026-10-14, `89d1443`)
- Wired 2026-11-11 (wrapper batch, `doc/apple-bridge-rebuild.md`): `connectivityChanged`, call
  recording, presence status note send/receive, file sends via `libjami::sendFile` with reply-to
  (previously no file was transferred at all), microphone level ring, conference from a contact
  list, six configuration signals. Builds, links and launches; not yet exercised live.
- Kotlin side compiles for Apple as of 2026-10-31 (`989ba1b`): the seven Linux-written commits
  touching `iosMain` since the last Mac session type-check and the Xcode simulator app links;
  none has been exercised on a simulator yet
- `iosX64` was removed from the build (2026-10-14): the simulator libraries are arm64-only, so that
  target could never link. Declared Apple targets are iosArm64, iosSimulatorArm64, macosArm64, macosX64

### macOS
**Status:** 🟡 Runs; on TestFlight as **1.0 (1)** (2026-12-11), most features never watched.
Plan and history: `doc/plan_macos.md` (M1–M8, all coded). Shared with iOS through the `appleMain`
source set: DaemonBridge, Settings, database driver, FileUtils/QR/Hash/Time/log utilities,
biometrics, notification delegate, local prefs, language, ringtone, battery, lock screen. Split per
target: HardwareService, PlatformModule, notification service, permissions, pickers, video, CallKit
and the rest of the UIKit-bound code.

- Host app `macos-app/` (Compose window, sandboxed, `Jami.entitlements`). Local builds use bundle
  id `net.jami.kmp.macos`; App Store builds share the iOS id `net.jami.iosapp` (universal
  purchase). Release: `fastlane mac beta` from `ios-app/`.
- Daemon built for macOS in the separate worktree `~/Projects/jami-daemon-macos`; the wrapper
  `lib/libJamiBridge_macos.a` is committed and rebuilt with `build-jamibridge.sh --macos-only`.
- Watched running (M3–M4, Mac ↔ phone): launch in the sandbox, account creation, contact request,
  messages with delivered/read status, receiving a photo and a file, reactions.
- Written but **never watched** (all in `doc/verification-queue.md` E): notifications (refused
  for the ad-hoc signed bundle; to be checked on the TestFlight build), share picker, paste
  images, take photo, permission prompts, audio calls + ringtone, video calls (frames pulled from
  the daemon's sinks and drawn by Compose).
- Missing: collaborative editor, group-call video surfaces, screen sharing, video *recording*
  in the chat, map view (coordinates only), push notifications.
- Open decisions: window-close behaviour, Intel (`macosX64` compiles but is not packaged).

### Desktop JVM
**Status:** 🟠 Shell only

- Window launches, Compose renders
- All daemon bridge methods are no-ops (deprioritised)

### Web/JS
**Status:** 🔴 Experimental / stub

- Daemon bridge is entirely REST stubs
- Candidate for removal if REST bridge server is not developed
