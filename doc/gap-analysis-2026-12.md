# Gap Analysis: jami-client-android vs jami-kmp

**Status: current as of 2026-12-28, with feeds closed that evening** (§ C.1 and the § A table
carry the closure; everything else stands). Supersedes `../gap-analysis-2026-11.md` (2026-11-20), which
supersedes `../gap-analysis-2026-08.md` and `../gap-analysis.md`. All three are history.

**This one lives in the repository**, unlike its predecessors, which sit one level up beside the
reference checkouts. That location is part of why the November analysis stayed wrong for five
weeks: it was outside every index, outside CI, and outside anything that would prompt a reader to
check it. New analyses go in `doc/`.

Snapshots compared:
- `jami-client-android` @ `444aae0ec` (2026-12-27), daemon submodule pinned at `9096f4f3f`.
  Releases 508 (`20261208-01`) and 509 (`20261218-01`) shipped in this window.
- `jami-kmp` @ `ae1484f1` (2026-12-28), branch `main`.

Method, and how it differs from last time: every claim below was checked against **the library
that is actually in the tree**, not against the bindings and not against either project's status
documents. That distinction turned out to matter — see § B. Where a count is given, the command
that produces it is given with it.

---

## Headline

**The gap is narrower than the raw numbers say, and the numbers were the problem last time.**

Upstream calls 183 distinct `JamiService.*` entry points; jami-kmp calls 171. Read naively that is
41 APIs upstream uses and jami-kmp does not. Read carefully it is far less:

| | count | what it really is |
|---|---:|---|
| Plugin system | 20 | One feature, awaiting a product decision — not 20 gaps |
| `SharedService` family | 5 | **Not a gap.** jami-kmp calls the same five as `addExposedService` etc.; the daemon renamed them. Visible drift, not missing capability |
| Same job, different API | ~13 | e.g. upstream `networkInterfaceChanged`, jami-kmp `connectivityChanged`; upstream `getDeviceList`, jami-kmp `getKnownRingDevices` |
| **Contact lists** | 2 | Genuinely blocked — see § C |
| **Feeds** | 1 | ~~Genuinely missing~~ — built 2026-12-28, see § C.1 |

So the real functional gap is **feeds, contact lists, the plugin system, and message threads**
— feeds closed later the same day, leaving contact lists, the plugin system and message threads.
Two of November's five gaps have since closed: jami-kmp shipped **collaborative documents**
(2026-12-11, 19 files, 15 daemon entry points plus 7 callbacks) and **conversation permissions** (live 2026-11-26,
`model/ConversationPermission.kt`).

jami-kmp remains the only one of the two that targets anything but Android, and carries **1338
test cases across 146 files** against upstream's **386 across 54** — 3.5x, up from "roughly 3x".

---

## A. What changed upstream in this window

40 commits. By area:

- **Feeds — the whole feature (6 commits).** Post cards with inline comments (`b8a01d16d`),
  attachment alignment between posts and comments (`881f8d7a2`), membership notices hidden from
  the timeline (`ae1743bd3`), invitations preserved after leaving (`ad6af156b`), and the home
  list refreshes (`5cf8f3982`, `aeec7da14`). There is now a complete reference implementation,
  including `CreateFeedViewModel` and feed handling across 17 files.
- **Backup (4 commits).** Already ported here on 2026-12-28; see § D.
- **Contact lists (3).** `labels` renamed to `lists` (`efb963802`), the storage key aligned with
  Qt (`ba43c96e4`), and lists cleared on removal and block (`1690fb03a`).
- **Call and permission fixes (4).** Examined against jami-kmp in § E — **none apply**.
- **Conversation fixes (4).** Null contact (`c308f9807`), history pushed on send (`1fd508db5`),
  a file-bubble corner crash (`d79c4c673`), conversation-added handling (`1527320e6`).
- **Toolchain (8).** AGP, Gradle, dependencies, and the daemon pin moved twice. Upstream now
  builds on **compileSdk 37**, which is what blocks two pieces of our backup port (§ D).

## B. Corrections to the November analysis

Both of these would have misdirected planning, in opposite directions.

**"Feeds depend on daemon support that neither checkout has" (punch list P3 #6) is wrong.** The
library in this tree — the one extracted from the official cx.ring 507 APK — exports
`FeedConversation` natively:

    nm -D --defined-only so-archive/official-cx.ring-507-arm64/libjami-core-jni.so \
      | grep -c FeedConversation      # 1

Feeds are callable today, on the library already installed, with no daemon upgrade. Combined with
upstream having just shipped the entire UI, this went from "blocked" to "unblocked with a complete
reference" without anyone noticing.

**"Localization: 95 vs 113, ~18 behind" (§ B) is wrong — it is two.** Upstream has 114 `values-*`
directories to jami-kmp's 95, and the 19-way difference resolves as:

- **7 are not locales**: `night`, `v27`, `v29`, `v36`, `sw600dp`, `w820dp`, `h500dp-land` are
  Android resource qualifiers.
- **4 are BCP-47 spellings of locales jami-kmp already ships** under the older form:
  `b+zh+Hans`/`b+zh+Hant` against `zh-rCN`/`zh-rTW`, `b+sr+Cyrl` against `sr`, `b+es+419` against
  the Latin-American Spanish set.
- **6 are region variants whose base language jami-kmp ships**: `en-rGB`, `en-rIE`, `en-rUS`
  (English is the default `values/`), `es-rES`, `es-rVE` (alongside `es`, `es-rAR`, `es-rCO`,
  `es-rMX`), `nb-rNO` (alongside `nb`).
- **2 are genuinely missing languages**: Bodo (`brx`) and Odia (`or`).

**The method lesson.** Both errors came from counting rather than checking — a name in a list, a
directory count — and both survived five weeks because the document lived where nothing would
prompt a reader to test it. Counts in this document are given with the command that produces them
so the next reader can disagree cheaply.

## C. The real gaps, in the order they are worth doing

1. ~~**A member cannot join a hosted group call**~~ — **closed 2026-12-31**, found on hardware, not by reading.
   A Jami group call rings nobody. The host opens a conference and the daemon announces it to the
   swarm; every other member is told a call is *active* and must **join** it. The host half is
   correct here, and was watched working end to end: `placeCall` on the conversation id returns an
   empty call id — the expected result for a swarm, which the reference states outright at
   `CallService.kt:316` — the daemon creates the conference, attaches the host and binds audio,
   and the swarm receives `activeCalls=1`. Our client binds it through
   `subscribeToHostedConference` and the watchdog correctly stays quiet.

   The other half does not exist. `onActiveCallsChanged` reaches `ConversationFacade` and stops
   there: nothing in `ui/` renders it outside `CallScreen`'s in-call picker. The reference puts
   "Ongoing call" on the conversation list row (`SmartListViewHolder.kt:116`), which is how a
   member finds the call and joins.

   The telling detail: **`ongoing_call` is in our `values/strings.xml` and translated into 95
   locales, and no Kotlin anywhere in jami-kmp references it.** The string was resampled; the
   feature behind it never was. So a group call today is a call the host can hold alone — on two
   phones it looks like the callee "hanging up on its own", because nothing actionable ever
   appears and the row goes quiet when the host leaves.

   **CLOSED 2026-12-31** (`5e354d9c`, `84457b94`), verified on both phones. The conversation row
   shows "Ongoing call", the chat gets a tappable strip, and both are spoken. Proof from the
   host's daemon, which is the part no amount of reading could settle:

       [conf:1668409559499706] Adding call 2966162663169445
       [conf:1668409559499706] Binding participant audio: 2966162663169445 with 1 streams

   One conference, two devices. The joiner's `placeCall` returns a **real call id** where the
   host's returns an empty string — that asymmetry is how you tell joining from hosting.

   Two things the hardware taught that the gap above got wrong:

   - **There is no join API, and none was needed.** Joining *is* placing a call to the
     conversation; the daemon attaches the caller to the running conference. The reference's
     `ongoing_call_pane` (`ConversationPresenter.clickOnGoingPane` → `mConversation?.currentCall`)
     is "return to the call you are in", not "join someone else's". Our call button already did
     the right thing. The join was never missing — only the announcement was.
   - **Announcing it uncovered a crash that made group calls impossible anyway.** The host
     received a joining member as an ordinary incoming call and tried to post a second CallStyle
     notification for it; Android 14+ refuses one not backed by a foreground service, the throw
     landed on an unhandled dispatcher, and the host process died the moment anyone joined. It
     read on the phones as the host "hanging up by itself", and the joiner got SIP 481 because
     the far end genuinely had gone. Fixed in `84457b94`. Nothing had ever reached this fault
     because nobody had ever been able to join a group call to trigger it.

   Still open, each small and separate:

   - The host posts a *separate* per-call notification for a member joining a conference it
     already hosts. `84457b94` makes it harmless (a logged refusal) rather than correct.
   - **Returning** to an ongoing call from the chat. The reference has it via
     `goToCallActivity(conf.id)`; our call screen only knows how to place a call, not attach to a
     running one, so the strip is hidden from whoever is already in the call rather than offering
     a way back. Half-building this is how the regression below returns.

   Recorded because it cost a working call: while implementing this, the strip was shown to the
   host too. Tapping it placed a second call into a conference this device already hosted, the
   daemon refused the re-attach ("Invalid conference state in attach participant: current
   ACTIVE_ATTACHED") and **destroyed the conference**. `Conversation.currentCall`, not the
   announcement, is what says whether *this* device is in the call; conflating the two turns a
   join button into a hangup button.


2. **~~No bounded image cache~~ — CLOSED 2026-12-31, the day it was filed, with Coil 3.**
   Measured on the same Pixel 7a and the same 17-image conversation that produced the gap: peak
   PSS 421 -> 330 MB, and under continued scrolling it now *falls* (330 -> 310) where it used to
   climb (381 -> 421). That fall is the whole point — the cache evicts.

   One shared `ImageLoader`, bounded at 15% of available memory rather than Coil's 25% default,
   because this app also runs a daemon and must survive a video call on the same heap. Chat
   bubbles and both grids use `AsyncImage`, which sizes each decode from its own layout
   constraints, so the hand-picked pixel caps are gone. Two sites stayed hand-rolled on purpose:
   video thumbnails need a platform metadata retriever Coil does not cover in common code, and
   the viewer zooms to 8x so it cannot size from layout — showing one picture at a time, it was
   never what accumulated.

   **Still true, and smaller:** a critical trim-memory does not release the textures (Graphics
   holds at 118 MB). Bounded growth was the defect; prompt release under pressure was not, and
   the app now survives the case that killed it. Worth revisiting only if memory bites again.

   (Original entry: **decoded pictures are never evicted.**
   Image bitmaps are decoded by hand in a `LaunchedEffect` and held by `remember(path)` at four
   sites (chat bubbles, gallery tiles, Files tiles, the viewer). Nothing bounds the total and
   nothing evicts: on a Pixel 7a, scrolling a 17-image conversation drove Graphics memory to
   161 MB, where it **stayed through a critical trim-memory**. Heap memory is released properly;
   textures are not.

   This is the remainder of the crash fixed in `32315804`. Decoding at preview size (that commit)
   cut the per-image cost by roughly an order of magnitude and stopped the low-memory killer
   reaping the app, which is why this is a gap rather than an emergency. But cost per image times
   an unbounded count is still unbounded, so a long enough image-heavy conversation will grow
   until it is killed again.

   The fix is a shared bitmap cache with LRU eviction and a memory bound, keyed by path and
   requested size, replacing the per-composable `remember`. That is what Coil does, and why most
   Compose apps use it rather than hand-rolled decoding — the project already lists
   `coil-compose` knowledge as available tooling. Decide between adopting Coil 3 (KMP-capable,
   handles the Skia platforms too) and writing a small bounded cache behind the existing
   `toPreviewImageBitmap` call sites; the second keeps the dependency count down and is a day's
   work, the first is less code and better tested.)

3. **~~Feeds~~ — CLOSED the same day this was written.** Built in six phases, all on `main` and
   CI-green; see `plan_feeds.md` and `verification-queue.md` entry 14. The analysis below was
   right that it was unblocked and right about the single daemon entry point. It was wrong in one
   way worth recording: it assumed the work was *resampling* upstream. Two of the six phases found
   that upstream's own fixes did not apply here, while two defects upstream never had did — a
   permanently blank feed where no row is drawn, and an invitation whose kind was discarded. The
   reference tells you what to build, not what is broken in this codebase.

   (Original entry: jami-kmp has **zero** feed support: all 14 files matching `feed` in
   `commonMain` are *haptic feedback*. The daemon side is one entry point
   (`startFeedConversation`, present in the bindings and exported by the installed library) plus
   conversation-preference handling. The UI is six upstream commits old and can be resampled the
   way this project resamples everything else. This is the largest piece of ready-to-build work.)
4. **Contact lists — blocked on the library, not on effort.** `getContactMetadata` and
   `setContactMetadata` are **absent from jami-kmp's 712 bindings and absent from the 507
   library's exports**. Nothing can be built against them here until the daemon moves. Note also
   that building it from November's punch list as written would use the wrong name and the wrong
   storage key: upstream renamed `labels` to `lists` and aligned the key with Qt in this window.
5. **Message threads — open, unstarted.** Zero files in jami-kmp reference `threadId` or a thread
   state; upstream has three plus a threading test.
6. **Plugin system — still a product decision, not a technical one.** It is 20 of the 41
   API-difference entries and so dominates any naive reading of the gap, while being a single
   question: are plugins wanted on mobile at all? `doc/plan_plugin_system.md`.

Unblocked and simply unused, each present in the bindings and the installed library, each small:
`mutePlayback`/`isPlaybackMuted`, `setConferenceResolution`/`getConferenceResolution`,
`startRecordedFilePlayback`/`stopRecordedFilePlayback`, `getSupportedTlsMethod`, `getPasswordKey`.
None is load-bearing; they are listed so nobody re-derives the list.

## D. Where jami-kmp is ahead

29 daemon entry points are called here and not upstream. They cluster:

- **Certificate pinning and validation** (7): `pinCertificate`, `pinCertificatePath`,
  `unpinCertificate`, `unpinCertificatePath`, `getPinnedCertificates`, `getCertificatesByStatus`,
  `setCertificateStatus`.
- **Conference moderation** (`setModerator`, `setActiveStream`, `getConferenceInfos`).
- **Audio processing** (`setAgcState`, `setNoiseSuppressState`, `getNoiseSuppressState`,
  `setAudioMeterState`).
- **Conversation controls** (`setHistoryLimit`, `getHistoryLimit`, `countInteractions`,
  `setRingingTimeout`, `getRingingTimeout`).

Plus, as of 2026-12-28, **the backup agent is at parity with current upstream** — which it had not
been a week ago, in either direction. Two Android-17-only pieces are deliberately not ported
(`FullRestoreDataInput` transport validation and `onEstimateFullBackupBytes`), because they need
`compileSdk 37` and AGP 8.7.3 cannot resolve the `android-37.0` platform layout at all. That makes
the AGP 9 stage the blocker, and gives it a concrete payoff beyond currency.

## E. Upstream bug fixes checked against jami-kmp — none apply

Worth recording as checked, since assuming either way is how § B happened.

- **`be803e31d` "start call once after permission results"** — upstream initialized the call once
  per granted permission, placing outgoing calls twice. **Does not apply.** jami-kmp never
  initializes a call from a permission callback: `onMicPermissionResult` only restarts the audio
  layer, and `onCameraPermissionResult` returns early unless a call already exists.
- **`43971449f` "answer with camera granted while ringing"** — a camera granted mid-ring made the
  post-answer source change race the DTLS-SRTP handshake, leaving the first call after
  installation with neither audio nor video. **Does not apply as written.** jami-kmp requests
  camera only from a banner inside an established call (`CamPermissionBanner`), so the
  renegotiation cannot land mid-handshake. The underlying hazard is real, though: granting camera
  mid-call does trigger `requestMediaChange`, so a future automatic request *while ringing* would
  reintroduce exactly this bug. Do not add one.
- **`444aae0ec` "tv: request camera permission for video calls"** — no TV surface here yet. This
  is a known pitfall for `doc/plan_tv.md` rather than a gap.

## F. The daemon — the question is now answered

The two projects are still not on the same daemon: upstream moved its pin twice this window and
runs `9096f4f3f`, while jami-kmp runs the library from the official cx.ring **507** APK.

**Measured on 2026-12-28** by downloading the official **509** APK and diffing its exports (full
write-up in `daemon-upgrade.md` → "What moving to 509 means"; library archived, not installed):

    507: 712 JNI exports        509: 743

- **It unblocks contact lists.** `getContactMetadata`/`setContactMetadata` are present, with
  `getAccountMetadata`/`setAccountMetadata`, two new callbacks, and a `BlobMap` container. The
  daemon's own comments describe contact metadata as *account-private binary registers attached to
  a contact, synced only to this account's own devices and never shared with the contact* — a
  private annotation store, which is the right shape for lists and not what "labels" implied.
- **It costs five call sites plus regenerated bindings.** `addExposedService`,
  `getExposedServices`, `removeExposedService` and `updateExposedService` are gone, renamed to
  `SharedService` — jami-kmp calls all four — and `Callback_onConferenceInfosUpdated` lost its
  `on` prefix. All five are renames, so nothing warns: the app links and aborts at startup. 743 ≠
  712 means the bindings must be regenerated regardless.
- **Feeds do not need it.** The 1-argument `startFeedConversation` that 507 exports is still
  there; 509 only adds an overload taking a profile and an invite-all-contacts flag.

So § C's shape is confirmed from the library rather than inferred: feeds ready now, contact lists
behind one scoped bump that buys exactly that feature and two callbacks.

### F.1 A torn-down conference stops the peer from calling again — daemon, not client

**Found on two phones 2026-12-31, reproducible, and outside anything we can fix in Kotlin.**

After a group call ends, the next join from the same peer is never answered. The joiner's daemon
asks for a SIP channel and the host's daemon **logs nothing at all** — the request does not
reach it. The two calls are otherwise identical:

| | first join 14:52:44 | second join 14:52:59 |
|---|---|---|
| `placeCall` | returns a call id | returns a call id |
| `Ask <device> for a new SIP channel` | sent | sent |
| host answers | **~120 ms** | **never** |
| result | CONNECTING → RINGING → CURRENT in 331 ms | no state change, ever |

Between them the first call ended with `HUNGUP 487`, the host tearing down the conference.

What rules out the obvious explanations:

- **Not the network.** It reproduces with both phones on the same WiFi, and it reproduced
  identically when one was on mobile data. Switching changed nothing.
- **Not connectivity in general.** Messaging between the two devices keeps working throughout —
  a text message arrives from the host four seconds before the failing join. Only the SIP
  channel is unserved.
- **Not a stale announcement.** The swarm announces the correct conference and the correct host
  device, freshly, each time; the joiner dials exactly the right device. (This was mistaken for
  a stale entry at first, by reading device ids out of logs where each phone mostly prints its
  *peer's* id.)
- **Not `No channeled socket with this peer`.** That warning appears on the successful join too,
  0.7 s before it connects. It means there is no cached socket, not that opening one failed.

So something in the host daemon's connection manager stops serving SIP channel requests for a
peer once a conference with that peer has been destroyed.

**Refined 2026-12-31 by the scenario runner, and this corrects the first write-up.** That said
restarting the app does not clear it. It does. Two runs of
`scripts/uiprobe/scenarios/three-party-group-call.json` differed in exactly one thing:

| | app restarted first | joiner reached CURRENT |
|---|---|---|
| run 1 | no — second call of that app session | **never** |
| run 5 | yes — first call after the restart | yes, in 5 s |

Every failure seen on 2026-12-31 fits one rule: **the first join after an app restart works, a
later one does not.** The 14:52 pair reads the same way once it is lined up — the join at
14:52:44 succeeded and the one at 14:59 failed, and both were after the 14:51 restart. The
original claim came from noticing failures that happened to follow a restart without checking
that they were all *second* calls.

This matters for how it is reported: the trigger is a conference teardown in the running process,
not a persistent record somewhere. It also means the workaround is a restart, and that any test
of this feature must say which call of the session it is on — which is why the scenario makes it
a precondition.

**What the client does about it:** nothing, except fail honestly. A group-call join now gives up
after `FALLBACK_TIMEOUT_MS` and reports the failure, where it used to sit on "Calling…"
indefinitely with no connection, no error and no timeout.

**Before investing further, try a newer daemon.** We run the library from the official cx.ring
**507** APK (see above). This may already be fixed upstream; that check is cheap and comes first.
If it is not, it needs reporting against jami-daemon with the trace above, not more client work.

## Punch list

| # | Item | Blocked by | Size |
|---|---|---|---|
| 1 | ~~Feeds~~ | **done 2026-12-28**, see § C.3 | — |
| 2 | ~~Extract and verify the cx.ring 509 library~~ | **done 2026-12-28** | — |
| 3 | **Message threads** | nothing | medium |
| 4 | ~~Bodo (`brx`) and Odia (`or`) locales~~ | **done 2026-12-31** on `l10n-official-app-parity` | — |
| 5 | Small unused daemon APIs (§ C) | nothing | trivial each |
| 6 | **Contact lists** (as `lists`, with Qt's key) | the 509 bump — scoped, see below | medium |
| 7 | **Plugin system** | a product decision | large |
| 8 | Android-17 backup hardening | the AGP 9 stage (needs a Mac) | small |
| 9 | **Daemon: re-open a SIP channel after a conference ends** | § F.1 — try a newer daemon first | unknown |

Not in this list, deliberately: **Android TV**, which is a standing decision from 2026-12-12 with
its own plan (`doc/plan_tv.md`) and is not a parity gap — upstream's TV surface is long-standing
and was never counted as a gap here. And **push delivery**, which is infrastructure
(`doc/push-notifications.md`).
