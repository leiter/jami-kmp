# Verification queue — what is written but never watched run

Assembled 2026-12-08 by collecting every "code written, device verdict still owed" line out of
`STATUS.md`, `Permissions.md`, `doc/manual-test-plan-2026-09-10.md`,
`doc/manual-test-plan-2026-11-19.md`, `doc/findings-protocol-2026-11.md` and
`doc/open-tasks-2026-11-24.md`.

**Nothing here is a coding task.** Every item is implemented and compiles; what is missing is
somebody watching it happen on hardware. They are collected because they had drifted into eight
different documents, so the real size of the backlog was invisible — and because they want one
sitting with two devices, not eight.

**Deliberately deferred to a later stage** (decided 2026-12-08). This file is the entry point
when that stage starts; it holds no steps of its own, only what to check and where the steps
already live.

## How to run it when the time comes

Devices, from `doc/manual-test-plan-2026-11-19.md` — always name one by serial, never let `adb`
pick:

| Serial | Device | Android | Role |
|---|---|---|---|
| `FA7AJ1A06417` | Pixel 2 | 11 (API 30) | call host; the only API ≤30 device here |
| `37281JEHN03065` | Pixel 7a | 17 | second party; also runs the official `cx.ring` |
| `2XJDU17801002951` | Huawei WAS-LX1A | **8.0.0 (API 26)** | third party, added 2026-12-31; carries an e2e fixture account, not a personal one |

**Identities, so nobody re-derives them from logs.** This cost most of 2026-12-31: each phone's
logcat mostly prints its *peer's* device id, so counting occurrences attributes them backwards.

| Device | account uri | device id |
|---|---|---|
| Pixel 7a | `66d57f55…` | `a08f24eb…` |
| Pixel 2 | `d9f8c7f0…` | `f090449a…` |
| Huawei | `cd2dcaba…` (`e2e-olive-salmon`) | `bb768fc9…` |

**The Huawei sits exactly on the `minSdk` floor**, and on 2026-12-31 it became the first hardware
to confirm that floor *from above*: the daemon initialises (PJSIP 2.15.1, GnuTLS 3.8.13, OpenDHT
4.4.99) and the account registers Online. The floor had only ever been measured from below, on a
BAH-L09 at API 24. Treat it as a strong oracle for the daemon boundary and a weak one for
anything visual — it is a decade behind the Pixel 7a, so a UI defect there needs attribution care.

It carries the **`e2e-olive-salmon`** fixture (`cd2dcaba…`, no password) rather than a personal
account, imported through the app's own picker flow. Two things that import established:

- The app holds **no `READ_EXTERNAL_STORAGE`** — a `pm grant` is refused outright with "has not
  requested permission". It reads an archive only through the picker's content URI and copies it
  into its own cache, so the path field cannot be typed into and **the import cannot be driven
  headlessly**. That last step needs a person, or a pre-seeded account directory.
- The success discriminator is the resolved fingerprint, exactly as recorded: `Found name for
  cd2dcaba…: e2e-olive-salmon`, not the optimistic `AccountAdded`.

**Fixture side effect:** importing added a device to that fixture account permanently. Its
archive was deleted from `/sdcard/Download` and the app's cache copy cleaned itself up, so no
private key is left on the device.

    ./gradlew :android-app:installStandardDebug      # app id net.jami.android

Before trusting any failure, rule out the SELinux reinstall race: a reinstall immediately before
a run can race `restorecon` and stall swarm git writes silently. Run `-x installHarnessDebug`
once before believing a "reproducible" delivery bug.

---

## A. Android settings that were fixed blind (B10–B16)

Seven settings were found stored-but-unapplied by reading the code, fixed, and never seen
working. Steps and the original symptom for each are in `doc/manual-test-plan-2026-09-10.md` at
the section named; `STATUS.md` → "Settings stored but not applied" carries what the fix does.

| Item | What to confirm | Steps | Fixed |
|---|---|---|---|
| B10 | Notification **sound** toggle actually silences a message notification | §B10 (line 456) | `11ada3b` |
| B11 | Notification **vibration** toggle likewise | §B11 (line 506) | `11ada3b` |
| B12 | A call inside quiet hours **still arrives**, silently — banner and full-screen intent intact, no sound | §B12 (line 533) | 2026-11-06 |
| B13 | Auto-download respects Wi-Fi vs mobile; **the cellular branch is the untested half** | §B13 (line 598) | 2026-10-31 |
| B14 | A non-contact's call is refused before ringback, and their conversation request is withheld — then reappears when the setting is turned off | §B14 (line 651) | 2026-11-06 |
| B15 | Alphabetical / unread-first sort, pinned still on top, order stable across a reload | §B15 (line 712) | 2026-10-31 |
| B16 | Compact mode visibly tightens the conversation rows | §B16 (line 750) | 2026-10-31 |

B10/B11 and B12 share a mechanism — from API 26 the *channel* owns sound and vibration — so they
are best checked together, and a pass on one is not a pass on the others.

## A1. Verified on hardware 2026-12-31 — the durable outbox, end to end

**PASS, including the across-a-restart half that had never been watched.** Pixel 7a against a
throwaway cx.ring account on the Huawei, chosen because the outbox only engages for a peer the
daemon still lists as `invited` — an established contact's conversation is live, so nothing is
held.

    17:35:39.695  pid 6894  held message 4 for 5829355f… until it is live
    (force-stop; app restarted)
    17:37:00.843  pid 7343  conversation 5829355f… is live; sending 1 held message(s)

Every link checked rather than inferred:

1. Held, with the log, in pid 6894.
2. **Survived the force-stop**: `SELECT id, conversation_id, body FROM outbox_message` on the
   device's own `jami.db`, read back after the restart, still carried the row. The device has no
   `sqlite3`, so the database was copied out with `run-as … cat` and queried locally.
3. **Sent by the post-restart process** — pid 7343, a different pid from the one that held it —
   when the peer accepted.
4. **Arrived**: the message is on the peer's screen.
5. The row was deleted after sending, and a second row held for a peer that never joins was
   correctly left alone.

**A trap worth knowing before trusting a log-based assertion here:** `SendQueueService.flush()`
returns *silently* when the conversation is not live. It logs only when it sends. So "no
SendQueueService line after a restart" is not evidence of anything, and an earlier reading of this
run as a failure was wrong for exactly that reason. The database is the oracle, not the log.

### Also PASS, measured the same way

**A message sent to an offline peer in an established 1:1 arrives on reconnect.** The Huawei was
put in airplane mode, the host sent, the host's UI showed the peer as *Abwesend*, and on
reconnection the message was received (`onMessageReceived` on swarm `96d7b2eb…`) and the sender's
bubble read *Zugestellt*. This is **not** the outbox — the swarm was already live, so the daemon
committed it and delivered on return. Worth separating, because it looks like the same test and
exercises a different mechanism.

### One observation, not yet a defect

**A message held for a peer who never joins stays in the outbox indefinitely.** Row 3 of this run
is addressed to a random, nonexistent account; `flushAll` will re-examine it at every app start,
find the conversation not live, and leave it. There is no expiry, and no user-visible way to
cancel it. Harmless today, and arguably correct for a peer who is merely slow to accept, but
nothing distinguishes "slow" from "never".

## A3. Verified on hardware 2026-12-31 — camera switch and screen share

Pixel 7a (API 37) calling the Pixel 2 (API 30), video both ways. The Huawei sat this one out: it
cannot hold a call (§ A2).

### The outgoing camera follows a camera switch — PASS

The fix's claim was that the *daemon's call input* now follows the switch, not only the local
preview. That is exactly what the daemon says, and it is a far better oracle than looking at a
picture:

    17:49:36.969  Start video RTP sender: input [camera://0] - muted [NO]
    17:50:11.386  Start video RTP sender: input [camera://1] - muted [NO]

And the far end observably re-establishes the stream each time, with a dimension change:

    17:50:08.555  decodingStopped()  3601034234740673
    17:50:09.677  decodingStarted()  3601034234740673  480x720

**The other two sub-checks this queue asked for cannot be performed at all**, and that is the
answer rather than a failure to test them. With video off, the switch-camera button is *replaced*
by `Halten`; during a screen share, likewise. So neither guarded path in `switchCamera()` — the
`isScreenSharing` branch and the `hasActiveVideo` early return — is reachable by a user. They are
defensive only, and `CallViewModelTest.switchCameraWithVideoOffDoesNotRenegotiate` covers what the
UI already prevents. Worth noting that the `isScreenSharing` branch's comment reasons about what
the user sees after pressing switch *during* a share, which the UI never offers.

### Screen sharing on Android 14+ — PASS

On API 37, consent is granted and the call's video source becomes the screen:

    17:58:17.223  ScreenShareService: screen share projection ready and handed to HardwareService
    17:58:19.034  Start video RTP sender: input [camera://desktop] - muted [NO]

The far end confirms it by decoding a screen-shaped frame, `1072x1616`, where the camera had been
sending `480x720`.

### DEFECT: a slow consent is silently discarded

`SCREEN_SHARE_PERMISSION_TIMEOUT_MS` is **30 s**, and on Android 14+ that is easy to exceed,
because the platform flow now takes more steps than it used to: the dialog defaults to *Eine App
teilen*, and sharing the whole screen means opening a selector, choosing *Gesamten Bildschirm
teilen*, and confirming — past a paragraph of warning text a first-time user will actually read.
Measured, exceeding it:

    17:56:11.078  Screen share permission request started
    17:56:41.072  startScreenShare: permission not granted within timeout, giving up
    17:56:48.872  Screen share permission granted, handed to ScreenShareService
    17:56:48.893  ScreenShareService: screen share projection ready and handed to HardwareService

The user completes the whole flow, grants the permission, and **nothing happens**: the RTP sender
stays on `camera://1`, the peer keeps seeing the camera, and the UI shows no error, no sharing
state and no way to retry beyond starting over.

**It does not leak.** `ScreenShareService`'s unconsumed check fires 60 s later, logs `projection
never consumed`, drops the projection and stops the foreground service — verified: the service is
gone and `dumpsys media_projection` names no holder. So this is a feedback and timing defect, not
a resource one. The fix is to tell the user, or to accept a late grant rather than discard it.

### Three notes for whoever automates this

- **`screencap` cannot see the remote video.** Far-end frames came back pure black (mean
  brightness 0.9/255) while the call was healthy and the screen on, because the video renders in a
  surface the screenshot does not capture. Comparing far-end pixels is not a usable oracle; the
  decoder's own `decodingStarted()` dimensions are.
- **The in-call controls auto-hide in about two seconds**, so a dump-then-tap can miss them, and a
  dump taken a moment too late returns only the video surfaces with no labels. That looked at
  first like the controls had no content descriptions — they do; the dump was simply late.
- **Device clocks are skewed.** The far end logged its stream restart ~1.5 s *before* the host
  logged the switch that caused it. Correlate within one device's log, never across two.

## A4. Presence, re-measured 2026-12-31 — the earlier verdict was right, for a sharper reason

Re-opened because the dots looked better than the recorded FAIL suggested, and because that FAIL
had been read off a *log line* (`status=1` → `AVAILABLE`) rather than off the screen. Reading the
screen is the right instinct: that log line is one **input** to presence, not the rendered state.

Measured properly, by mining the accessibility tree — presence is exposed as a per-row
`content-desc`, which is a far better oracle than the colour of a dot:

| contact | real state | shown |
|---|---|---|
| `peace4us` | **airplane mode 7 min** | **Online** |
| `e4fe5d25…` | never existed | Offline |
| `marco203` | dormant | Abwesend |
| `e2e-olive-salmon`, `24fc…`, `210e…` | running | Online |

So the verdict stands, but it is **narrower and more useful than "presence is broken"**: every
state renders correctly, and the app is right about every contact whose state it learned at
subscription time. What never happens is the **transition** — a contact the app has seen Online
is never moved off Online when its device disappears. Seven minutes, and a full app restart in
the middle of them, changed nothing.

Two hypotheses were tested and both failed, which is worth recording so they are not re-tried:

- *The dot does change and the log misled us.* It does not: six one-minute samples, all Online.
- *It is correct at subscription time, so a restart will show it.* It does not: restarted with
  the peer still in airplane mode, still Online. That one looked strong, because the two
  historical `Abwesend` sightings had both followed a restart. They must have another cause.

Still unknown, and now the only open question: whether a much longer absence — hours — ever
expires the state, and whether `Abwesend` is reachable at all for a contact that goes away rather
than one that was already away when first seen.

## A2. Blocked on a device defect — API 26

**The Huawei cannot hold a call.** A connected audio call, 1:1 or group, aborts the app about a
second after it connects, in the daemon's audio layer. Full record:
`doc/findings-api26-audio-2026-12-31.md`. Anything here that needs that device *in a call* is
blocked until it is fixed; everything that needs it for messaging, invitations or the outbox
works. **The official cx.ring 507 crashes identically on the same device**, so this is an
upstream daemon defect, not ours, and no Kotlin change will fix it.

**Open task, not started:** test whether the newer daemon fixes it, by running the official
**cx.ring 509** APK on that device. The APK is not on disk (it was downloaded 2026-12-28 and not
kept) and would need fetching from F-Droid. This tests the daemon alone and does not need the
binding migration, so it is the cheap discriminator between "fix by upgrade" and "open upstream
bug". Deferred 2026-12-31 by the user's decision to note it and move on.

**The device currently also carries the official cx.ring 507** and a throwaway account created for
the attribution experiment. Left installed deliberately. Account `24fc6558…`, no username, and a
contact of `unitedhumans`. It registers its own self-managed `PhoneAccount` and can ring, so a
scenario that drives that device by label should expect a second Jami client to be present.

**That device is pinned to portrait** (`accelerometer_rotation 0`, `user_rotation 0`), by the
user's decision 2026-12-31, and will not follow the phone when it is turned. This is deliberate
for scenario runs: `uiprobe` derives every tap from a fresh dump, so a rotation between the dump
and the tap invalidates the coordinate. Restore with `accelerometer_rotation 1` when the device
goes back to ordinary use.

## B. Things that could never have worked before the fix

These are the ones where the fix is load-bearing rather than cosmetic, so a verdict is worth more.

- **The outgoing camera follows a camera switch (Android).** **Closed 2026-12-31 — § A3.** Until 2026-12-31 `switchCamera()`
  only flipped the local preview; the daemon's call input stayed bound to the camera id chosen when
  video was turned on, which is always the front one, so the peer received the front camera however
  often the button was pressed. It now renegotiates the video source. **This cannot be covered by a
  test**: `HardwareService` is an `expect class`, and every actual a test host can reach has no
  camera and returns null from `changeCamera`, so only the guards are pinned
  (`CallViewModelTest.switchCameraWithVideoOffDoesNotRenegotiate`). On two phones in a video call,
  press switch-camera and check **on the far end** that the image changes; then with video off,
  press it and check video stays off; then during a screen share, press it and check the share
  survives. iOS never had the bug and should be re-checked once for a regression.

- **Screen sharing on Android 14+.** **Closed 2026-12-31 — § A3**, with one defect found. From API 34 the platform refuses to redeem a capture consent
  token unless a `mediaProjection` foreground service is already running. Neither the permission
  nor the service existed, so screen share cannot have worked on any Android 14+ device.
  `ScreenShareService` now enters the foreground first and only then redeems the token. **One
  screen-share attempt on the Pixel 7a settles both the diagnosis and the fix** — neither has ever
  been reproduced or confirmed. See `Permissions.md` → "Screen sharing and `mediaProjection`".
- **PASS 2026-12-31 — the durable outbox, through the UI.** Walked incidentally while making the
  Huawei a contact: held while the 1:1 was not live, released when the peer joined, delivered and
  read. Full trace in `doc/findings-three-party-call-2026-12-31.md`. The **across-a-restart** half
  is still unwatched.

- **The durable outbox, through the UI.** `SendQueueService` + `OutboxStore` hold a message sent
  into a `Syncing` 1:1 or one whose peer is still `invited`, and release it on `ConversationReady`,
  on the peer joining, or after the next smartlist load — including across a restart. **Closed
  2026-12-31 — see § A1 above, verified end to end including the restart.** The e2e
  scenario `send-before-member-join` **bypasses the outbox**, so the path a user actually takes is
  unverified. Add a contact, type immediately, and kill the app before the peer joins; the message
  must arrive once the conversation goes live. See `doc/stabilization-findings-2026-09-04.md`
  (F1/F4).

## B2. Added 2026-12-31 — small, and all on the conversation details screen

### Verified on hardware 2026-12-31 (Pixel 7a API 37, Pixel 2 API 30, both on `50a85f17` + the two fixes below)

Driven with `scripts/uiprobe`; screenshots read directly. **Two defects were found that no unit
test could have caught, and they had been hiding each other** — see `8d5da450` and `f6b18673`.

- **PASS — three-state presence.** All three states visible at once on both phones: a connected
  peer green, `marco203` and `MyMacTest` amber (announced, not connected), feeds/groups and
  offline contacts no dot, own account green. The amber state is exactly the case that used to
  render green, so the original report ("still showing green after the phone was shut down") is
  answered. Green and amber were separately confirmed by the user in use.
  See "The dot that never goes out" below for the one part left open.
- **PASS — 40dp row avatar and its dot.** Judged by eye from screenshots: the dot is findable at a
  glance at 420dpi on both phones, and offline rows carry no dot.
- **PASS — no Documents tab in a feed, with a control.** `Probe Feed` offers Details / Dateien /
  Mitglieder only. The group `thanksGroup` and a 1:1 both still offer `Dokumente`, so it is hidden
  for feeds alone and not everywhere.
- **PASS — a follower's view of a feed, with a control.** On the Pixel 2 (member) `Probe Feed` has
  no composer at all: no card, no read-only notice, no overflow button. On the Pixel 7a (poster)
  the composer is present — and carries no "Chat-Erweiterungen" item, so the plugin gate holds.
- **PASS — the Files tab, after two fixes.** A feed listed a video with its extracted thumbnail and
  play badge, an image, and an audio row with its size; a 1:1 listed two images, one as a generic
  tile because it is not downloaded here (the documented `hasPreview` rule, seen in the wild). The
  chips offer only the kinds present, and tapping `Videos` narrowed the grid.
- **PASS — call buttons present** on the 1:1 details screen (Audio and Video). Placing calls with
  them was confirmed separately later the same day — see the call-buttons entry below.
- **NOT TESTED, left for a session together:** section C's Bluetooth routing, and the media
  gallery's *depth* against a conversation that has more media than the chat pages in. (The camera profile photo, the feed/group photo and the call buttons — 1:1
  and group — were all since covered by the user; the group call turned up gap C.1.)
- **No sign of either chat bug.** Neither `no conversationLoaded within` nor
  `Unable to attach interaction` appeared in any logcat during the session. That is the absence of
  evidence, not evidence of absence — both are intermittent and neither was provoked.


Written and unit-tested where a unit test can reach; none of it has been looked at on a phone.

- **PASS 2026-12-31 (user-tested, traced in both daemons) — the audio and video call buttons on
  contact details**, from a **1:1**. They had been wired to a default no-op callback and did
  nothing at all. Both now place a real call that reaches the far device:

  | | caller (Pixel 7a) | callee (Pixel 2) | outcome |
  |---|---|---|---|
  | Audio | `2799471970325106`, `mediaCount=1` | `5931988079367479` rang | declined, `code=603` |
  | Video | `8700667931137334`, `mediaCount=2` | `6642841589762421` | answered, `status=CURRENT` ~15s |

  The video call established media rather than only ringing, so this covers the whole path and
  not just the button. Worth recording explicitly: the **audio** button offers `mediaCount=1` and
  starts no camera — the `type [VIDEO] ... source [camera://1]` line in a shared logcat belongs
  to the video call, and mistaking the two looks exactly like an audio call switching the camera on.

  **The group path, tested the same day: the host half passes, the member half does not exist.**
  Audio from a group's details screen placed the call correctly on the conversation id
  (`mediaCount=1`); the daemon created conference `5493038588182691`, attached the host, bound
  audio and announced `activeCalls=1` to the swarm; our client bound it and the hosted-conference
  watchdog correctly stayed quiet. The host hung up deliberately after ~11s and the teardown was
  clean.

  What is missing is the **other members' way in**: a group call rings nobody, so a member must
  join an announced call, and we render nothing to join from. `ongoing_call` is translated into 95
  locales and referenced from no Kotlin in the project. Recorded as gap C.1 in
  `gap-analysis-2026-12.md` — it is a missing feature, not a verification verdict, so it does not
  belong on this list.
- **The Files tab** (contacts, groups and feeds — one screen, so one grid). It was a hardcoded
  "You have no documents yet." Check: files that were never downloaded appear as named cells;
  pictures and videos that were downloaded show a thumbnail; the kind chips narrow the grid; a
  conversation with no files says so rather than spinning. Feeds especially — a feed's posts carry
  the media that first made this visible.
- **The media gallery** now reads the same daemon search instead of the chat's loaded history, so
  it should list media older than whatever the chat has paged in.

  **Partly checked 2026-12-31.** The gallery opens, runs the daemon search and renders what it
  finds — and its token was `2623607489`, above 2^31, so it was subject to the same dropped-answer
  bug as the Files tab until that morning. **The depth question is still open**: it was tried on a
  conversation holding two files whose history had been cleared, where the chat already showed
  everything (`found=2`). Proving the gallery reaches *past* the chat's paged-in history needs a
  conversation with real depth.

  **Deliberate divergence, decided by the user 2026-12-31 — do not "fix" this.** Our gallery
  filters `hasPreview` (`MediaGalleryScreen.kt:105`), so media not downloaded to this device is
  not listed; downloading it makes it appear. The reference does not filter — the `&& i.isComplete`
  in `ConversationGalleryFragment.kt:62` is commented out on purpose, so it lists media whether or
  not it is local. Ours was raised as an unintended divergence and kept on purpose: the behaviour
  is predictable, and the Files tab already lists the un-downloaded files as named tiles, so
  nothing is unreachable.
- **PASS 2026-12-31 (user-tested) — a feed's photo, end to end**, and a group's, which took the
  same path. Three separate defects fed the one symptom ("shows in the details screen, nowhere
  else, gone after a restart"): it was sent unscaled, the daemon's stored profile was never read
  back at launch, and neither the conversation list nor the chat header ever consulted the swarm
  profile. All three are answered: the photo reaches the conversation list row and the chat
  header, survives a restart, and arrives on the other device — the last being the part no unit
  test can reach, and the one that proves the daemon accepted the commit.
- **A follower's view of a feed.** No composer at all (no card, no "You cannot write in this
  conversation.", no overflow button), and the details screen has no Documents tab. Then check an
  admin still sees composer, Documents tab and all.
- **STILL BROKEN, reported again 2026-12-31 on the fixed build — the chat screen's stuck refresh
  spinner, and the stray "Today" separator.** Both fixes shipped that morning (`b770d99b`,
  `50a85f17`), and the user saw both symptoms again afterwards. **Treat the diagnosis below as
  wrong, or at best incomplete: neither fix addressed the real cause.**

  The strongest evidence for that: both fixes log when they engage, and on both phones
  `loadMore: no conversationLoaded within` and `Unable to attach interaction` have fired **zero**
  times. So the code paths that were changed are not the ones producing the symptom. (Caveat on
  that count: the buffers had been cleared earlier the same session, so it covers recent use, not
  the whole day.)

  What is actually needed next is a **reproduction**, which nobody has yet — it was found by
  reading, not by triggering, and the fix was shipped on that basis. Worth capturing when it next
  happens: which conversation, whether it had just been opened or scrolled back, and a logcat
  taken before the screen is left.

  The original, now-doubted reasoning follows.

  Both were found in
  source, not reproduced, so what needs watching is whether they stop happening in use — the
  reporter saw them "from time to time" with no known trigger.
  For the spinner: a lost `conversationLoaded` callback now gives up after 30s instead of waiting
  for ever. Watch logcat for `loadMore: no conversationLoaded within` — if that line appears in
  normal use, the timeout is doing its job but something upstream is dropping callbacks, which is
  worth its own look.
  For the ordering: watch for `Unable to attach interaction` with `inserting by timestamp`. That
  line firing is normal (it means a message arrived whose parent is outside the loaded window);
  what matters is that the message now appears in date order rather than at the top of the
  conversation. Note that the conversation list's last-message preview is **not** updated for such
  a message — a known, documented limit of the fix.
- **FAIL 2026-12-31 (measured, two phones) — absence does not become visible, and the premise is
  now disproved rather than merely unconfirmed.** The Pixel 2 was put into airplane mode by
  `adb shell cmd connectivity airplane-mode enable` and the Pixel 7a's logcat watched for 90 s.
  In that window the observer received **exactly one** presence update about the absent peer:

      onPresenceUpdate: uriString=d9f8c7f0... status=1 accountId=3f3dad8b328eb995

  `status=1` maps to `AVAILABLE` in `ContactService.onPresenceUpdate`. So 90 seconds into the
  peer's absence the daemon actively asserted that it was available — not silence that our UI
  misreads, but a wrong value we are faithfully displaying. `d9f8c7f0` is confirmed as the Pixel
  2's own user uri from its auth line and from the 7a's view of its device.

  **This is the cause of "the dot that never goes out"**, which was parked the same day as low
  priority on the assumption that it might be cosmetic. It is not ours: the three-level mapping
  is correct and unit-tested, and it is being fed `AVAILABLE` for a phone with its radio off.

  **What this does not settle:** whether the daemon ever expires the entry on a longer timescale.
  DHT presence has its own lifetime and 90 s may simply be shorter than it. A run of 10-15
  minutes would say whether absence arrives late or never, and that distinction decides whether
  anything can be done client-side (e.g. ageing a presence entry ourselves) or whether it has to
  be reported against the daemon. Until then, treat "never" as unproven.

- **Three-state presence, and whether absence actually becomes visible.** The reported symptom
  was a green dot surviving the peer's phone being shut down. The cause found in source was that
  the UI collapsed the daemon's three levels to a boolean, so CONNECTED and AVAILABLE both drew
  green; that part is fixed and unit-tested. What is **not** established is the premise it rests
  on: that the daemon promptly reports CONNECTED -> AVAILABLE when a peer's device goes away. No
  daemon source is checked out here, so this was inferred from the reference's two indicator
  colours, not read.
  Test it with two devices: watch the observer's logcat for `onPresenceUpdate` while the other
  phone is shut down, and note **how long** the flip to amber takes and whether it arrives at all.
  If no event arrives, the fix is cosmetic and the real defect is upstream of the UI — the dot
  would then stay amber instead of green, which is less wrong but still wrong. Expect the amber
  state to outlive the device regardless: nothing in Jami says "this peer is gone", so it persists
  until the DHT announcement expires.
- **PASS 2026-12-31 (user-tested) — taking a profile photo with the camera**, newly reachable in
  two places that only offered the gallery: the account's own avatar (Account settings) and a group
  or feed avatar (details screen, as admin). Tested **including with the camera permission
  revoked**, which is the branch that matters and the one that cannot be driven from a script: a
  refusal leaves the avatar alone instead of wedging the screen or writing an empty photo. The 1:1
  contact-photo path, which already had capture and now shares the same effect, shows no regression.
- **Conversation-list avatar at 40dp with a proportional presence dot.** The point of the change is
  how big it looks, so this one is only answerable by eye: the online dot should be findable at a
  glance, and an offline contact now shows no dot at all.

### The dot that never goes out — LOW PRIORITY, parked 2026-12-31

Green and amber behave correctly in use. What is unproven is whether a contact ever returns to
**no dot** once it has been seen.

Two paths can set OFFLINE, and across a full session on both phones **neither ever fired**:
`newBuddyNotification` arrived only with `status=1` and `status=2`, never `0`, and
`subscriptionStateChanged` was never called at all. So every dot-less row on screen is at its
construction-time default, not a state the daemon reported. Nothing has ever travelled back down.

This is most likely **not ours**. The reference calls `setPresence` from exactly one place,
`Account.presenceUpdate`, driven by that same callback, and its `subscriptionStateChanged` only
logs — so if the daemon does not send `0`, the official client is stuck on amber too. Our change
did not create this; it made it visible, by stopping AVAILABLE from borrowing CONNECTED's green.
The user's own testing agrees the behaviour matches the official client, which is why this is
parked rather than queued.

Caveat on the evidence: no peer actually left the network during that session, so "never seen"
is ~40 minutes with nothing to report, not a demonstration that the daemon withholds `0`.

To settle it, if it ever matters: take one phone off the network with
`adb shell svc wifi disable` + `svc data disable` (reversible over USB), then watch the other's
logcat for `onPresenceUpdate` for longer than the DHT announcement TTL — 10 minutes at least.
That single run answers both how fast green drops to amber and whether amber ever clears. If `0`
never arrives, the honest fix is a client-side staleness rule, not waiting on the daemon.

### Image memory — PASS 2026-12-31, with a bounded follow-up (gap C.2)

The reported symptom was the app dying with many images in a chat. It was not an exception: the
low-memory killer reaped it, burning 86% kernel CPU, and took Play Services and the Bluetooth
stack down with it. Cause and fix in `32315804`: every picture was decoded at full resolution.

Measured after the fix on a Pixel 7a, against a conversation holding **17 images**, scrolled end
to end and back twice — harsher than what killed it:

| stage | TOTAL PSS | Graphics |
|---|---|---|
| home screen | 272 MB | 69 MB |
| chat opened | 303 MB | 89 MB |
| scrolled through all 17 | 381 MB | 147 MB |
| scrolled up and down twice more | 421 MB | 161 MB |
| after a critical trim-memory | 351 MB | 161 MB |

No crash, no `lowmemorykiller` line, and the app gave memory back when asked: native heap
91 -> 31 MB, Java heap 28 -> 17 MB.

**Followed up the same day — gap C.2 is closed.** A shared Coil 3 loader bounded at 15% of
available memory replaced the per-composable `remember`. Re-measured identically: peak PSS
421 -> 330 MB, and under continued scrolling it now falls (330 -> 310) where it used to climb
(381 -> 421). What remains is that a critical trim does not release the textures (Graphics holds
at 118 MB) — bounded growth was the defect; prompt release was not.

**The original finding, for the record:** Graphics climbed and never returned — pinned at
161 MB through a *critical* trim. At the 1024 px cap a chat image is about 3 MB, so seventeen of
them is ~53 MB; the rest is decoded textures nothing evicts. Each bitmap is held by its own
`remember(destinationPath)` for as long as the item stays composed, and no bound exists on the
total. The catastrophic failure is gone; unbounded growth in a long image-heavy chat is not.

**A note on the build, since it cost an hour and will recur.** Two "fixes" that were not:
`mergeLibDexStandardDebug` failed mid-delete on a locked transform directory, and every later
build reused the damaged dex, which the app reported as
`NoClassDefFoundError: net/jami/ui/platform/AppLanguage` — a class with nothing to do with the
change. `./gradlew clean` did **not** cure it: `org.gradle.caching=true`, so 31 tasks came back
FROM-CACHE and refilled the damage. Only `rm -rf ~/.gradle/caches/build-cache-1` plus
`--no-build-cache` did. **The tell is the clock**: a real build of this project is ~2 minutes, so
a "BUILD SUCCESSFUL in 9s" after a clean means nothing was built. Suspect the cache before the code.

## C. Audio routing on API ≤30

`Permissions.md` notes the manifest declares only the modern `BLUETOOTH_CONNECT`, while the
reference client also declares legacy `BLUETOOTH` with `maxSdkVersion="30"`. The Pixel 2 is
API 30 — the only device here that can answer this. Pair a Bluetooth headset and place a call: if
routing works, the legacy permission is genuinely unnecessary and that row can be closed.

## D. iOS — needs the Mac and a device

- **TestFlight build 50 is unverified.** The six video defects from the build-48 session were all
  fixed in `1cbbc3b` and shipped, and nobody has looked since.
- **R1, R3, R4, R5, E1 still open** from that session — R1 is answering via CallKit turning our own
  video off. Symptom/cause table: `doc/findings-protocol-2026-11.md` → "Video call test session
  (build 48…)".
- **PiP on iOS** is not implemented at all — that one *is* a coding task, not a verdict.
  `doc/ios-video-pipeline.md` §0.
- **The whole 2026-11-11 wrapper batch has never been exercised live**: `connectivityChanged`,
  call recording, presence status note send/receive, `libjami::sendFile` with `parent` (the old
  path transferred no file whatsoever), the microphone level ring,
  `createConfFromParticipantList`, and six configuration signals. It builds, links and launches.
  `doc/apple-bridge-rebuild.md`.

## E. macOS

There is a host app since 2026-12-11 (`macos-app`, branch `macos-bringup`; plan and history in
`doc/plan_macos.md`). Watched: launch, account, invitation, chat, file send/receive, reactions.
`VideoRenderer` is still a black placeholder by design.

- **Notifications (deferred by the user, 2026-12-11).** `8b528a93` gives macOS the iOS delegate,
  ids and translated labels, but `requestAuthorization` answers "Notifications are not allowed
  for this application" for the ad-hoc signed bundle (launched directly and via `open`), so no
  banner was ever seen. Next: sign `Jami.app` with the Apple Development identity, relaunch with
  `open`, allow the prompt; then banner in background and foreground, click opens the chat,
  Reply and Mark as read, contact-request Accept/Decline.
- **Written for M5 on 2026-12-11, never watched** (one session with a phone covers them; details
  in `doc/plan_macos.md` → M5):
  - saving a received file (`NSSavePanel`)
  - share: the system share menu (`NSSharingServicePicker`) rather than the first service
  - "Open settings" in a permission dialog opens Privacy & Security
  - profile photo scaled before it goes into the vCard
  - video thumbnails in the chat
  - camera/microphone permission: real status, prompt, and the settings dialog after a refusal
  - ⌘V in the message field: a copied image sends as PNG, Finder-copied files send, text pastes
  - Take photo: the camera window (preview, Return takes, Esc cancels), photo sent
  - dark mode: follows the system, including a live switch
- **iOS, shared fix:** picked files keep their real name (`copyToTemp`); needs a device build.
- **M6 audio calls, written 2026-12-11, never watched** (Mac ↔ phone; details in
  `doc/plan_macos.md` → M6):
  - incoming call rings with the bundled ringtone (`MacOSRingtones` repairs the account's path at
    launch; log line "ringtone was … set to …/Contents/Resources/ringtones/default.opus")
  - the call screen opens; the Dock icon bounces when another app is in front
  - answering asks for the microphone once; audio both ways
  - mute/unmute; hang up from the Mac and from the phone
  - outgoing call from the Mac
  - the speaker button: on the Mac it only flips a flag (the system output plays either way) —
    decide whether to hide it
- **M7 video, written 2026-12-11, never watched** (Mac ↔ phone video call):
  - remote video appears and fills the area aspect-fit; a phone turned sideways shows upright
  - local preview (daemon camera sink) appears, mirrored; macOS asks for the camera once
  - the call controls stay visible and clickable over the video
  - video off/on, camera switch with a second camera, hang up: no frozen last frame, no crash
  - CPU use during a 720p call stays reasonable (Activity Monitor)
- **M8 TestFlight build 1.0 (1), uploaded 2026-12-11, never installed:**
  - App Store Connect processes it (no "invalid binary" mail); export compliance not asked
  - installs from the TestFlight app on the Mac, launches, sandbox container is
    `~/Library/Containers/net.jami.iosapp/` (not the debug `net.jami.kmp.macos` one)
  - icon in Dock/Launchpad, name "Jami"; notifications can now be allowed (a properly signed
    build — this is the deferred notification check above)
- **Collaborative editor (`CollabEditorView.macos.kt`, 2026-12-17, compiled, never watched):** a
  WKWebView laid over the Compose window on the editor's rectangle. Check with
  `./gradlew :macos-app:bundleDebugApp` and a conversation that has a document:
  - the page appears exactly over the editor area (not shifted by the title bar, not offset by
    the Retina scale) and follows when the window is resized
  - typing, the format bar, an inserted image and live edits from a phone all work
  - the overflow menu, the format-bar menus and every dialog show (the page hides while they are
    open), and the page comes back after
  - leaving the editor removes the page; going back into a chat shows no leftover web view
  - Export → PDF opens the print panel with the document, not blank pages
  - known gap: a snackbar at the bottom is drawn under the page

## F. 1:1 deletion — two devices, after the decision lands

Queued by `doc/decision-1to1-deletion.md` (2026-12-08). Nothing here can be checked on one device,
and none of it is checkable until the two changes in that document are implemented.

1. Alice leaves a live 1:1 from the conversation list. **Bob must end up with exactly one row** —
   the superseded ended copy stays hidden — and Bob should see "Alice left".
2. Alice's own replacement row appears **empty**, not carrying the old history, and her dialog said
   "remove this conversation without removing the contact" rather than "cannot be undone".
3. "Delete contact" from the list menu: the row goes and does not come back on either side.
4. Both sides leave while one is offline. Each gets a replacement; the filter hides the ended
   copies. **Open question:** whether the two live replacements converge, or whether one peer is
   left with two live rows. This is the case that produced three rows in the original report.
5. A **group** must be unaffected — leaving still says "Delete this conversation?" and the row
   stays gone.

## G. Collaborative documents — Android, and the rest of iOS

Branch `collab-documents`, `doc/plan_collaborative_documents.md`. **iOS was run on two simulators
on 2026-12-11** (Alice on the iPhone 17, Bob on the iPhone Air, the 1:1 swarm from 2026-11-14):
create from the chat menu, the chat card, typing, bold, reopen (state persisted, also across an
app restart), history, show a version, restore, export to HTML (picture embedded), image insert,
and between the two: the announcement and notification on Bob's side, Bob opening, text and
picture replicating, live typing both ways, the participant count up and back down on close.
Still owed:

1. **Android: partly watched on 2026-12-17** (Pixel 7a, branch `some-fixes-2`). The WebView host
   (`CollabEditorView.android.kt`) had never run and showed a blank area; the page loaded and
   handshook, but `html`/`body` resolved to 0px height inside a WebView that Compose's
   `AndroidView` had laid out wrap-content. Fixed in `c492fdd8` (MATCH_PARENT layout params) and
   watched since: the document renders with its text and pictures, and taking a picture out of a
   document plus anchoring it (`946d9882`) were exercised on the device. The iOS side hosts a
   `WKWebView` sized differently, so the fix is Android-only.
   Still owed on Android: the rest of the walk above — reopen across an app restart, history,
   show a version, restore, export to HTML, and two devices (announcement, Bob opening,
   replication, live typing both ways, the participant count up and back down on close).
2. **PDF export** (the print dialog) on either platform.
3. **Peer carets.** The count is right; whether the other caret is drawn with its name and colour
   was not looked at closely.
4. **Remove here / remove everywhere** from the Documents tab, and the "document was removed"
   dialog for whoever has it open.
5. **Rename by the author**, and that a non-author is not offered it.
6. **Permissions in a group** where the member lacks `CreateDocument`: no "New document" entry.
7. The reference client (cx.ring) and this one **editing the same document**.

## H. Android TV — the Philips TV (branch `plan-tv`)

`doc/plan_tv.md`, track A. Covered by desktop Compose tests and Robolectric
(`TvFocus*Test`, `TvRemoteInteractionTest`, `TvScreenFocusTest`, `RobolectricIsTvTest`,
`RobolectricTvCallTest`); what only a real TV shows. Before anything else: **A0**, the CPU
architecture (`adb shell getprop ro.product.cpu.abi` must say `arm64-v8a`, the only ABI the app
ships).

1. **Install and launcher:** the app appears on the TV home screen with the Jami banner
   (`LEANBACK_LAUNCHER`, `ic_banner`), and opens.
2. **Incoming call while the app is in the background:** the call screen comes up by itself
   (`AndroidNotificationService.openCallScreen`). Android may block an activity start from the
   background; if nothing appears, that is the finding.
3. **No Telecom:** calls work both ways with no system call UI.
4. **Microphone detection:** on the bare TV, `hasMicrophone()` is false: no permission prompt or
   banner, an audio-only call is cancelled with "No microphone detected". With a USB or
   Bluetooth headset plugged in it turns true.
5. **No camera:** the camera button is greyed out, no camera permission prompt.
6. **Remote walk:** D-pad order and Back on every screen, the focus outline, holding OK for the
   long-press menu, sheets as centred dialogs, focus returning after Back.
7. **Video resolution (phones too):** the setting now reaches the camera
   (`HardwareService.getCameraInfo`), and only at camera registration, i.e. after an app restart.
   Check the sent resolution in the call statistics after changing it and restarting.
8. **TV home** (A3): the rows, the cards' look at 10 feet, D-pad between rows, the request
   dialog, "Link account" and "Share my account" opening their sheets.
9. **Dictation:** the voice button in a chat starts the TV's recogniser; the spoken text lands
   in the message field. If the button is missing, the TV has no app for
   `RecognizerIntent.ACTION_RECOGNIZE_SPEECH`.
10. **Call screen** (A4): the controls hide during a video call and come back on any remote
    key without that key acting; the volume keys change the call volume (or, if the TV sends
    them to the HDMI/CEC amplifier, note that); Home during a call goes to picture-in-picture
    or, if the TV has no PiP, the call keeps running.
11. **Account archive from a file manager** (A5, **phones too**): opening a `.jac` file offers
    Jami, and the import screen opens with the file filled in. That covers no account
    (onboarding) and an existing one (adds a second, returns home). Another file type is
    ignored. On a TV, linking a device asks for the code only.
12. **Home-screen channel** (A6): a "Conversations" row appears on the TV home screen (or can
    be added in its customise-channels settings), with the recent conversations and their
    pictures; selecting one opens it; it follows new messages and removals.

13. **Device-to-device account transfer** (backup port, 2026-12-28). Needs two phones and the
    system transfer flow; nothing smaller exercises it, because the agent only writes when the
    platform hands it a device-to-device transport.
    - A **cloud backup** carries nothing: with `allowBackup` false below Android 16 there should
      be no backup at all there, and on 16+ `adb shell bmgr backupnow net.jami.android` should
      produce an empty payload rather than files.
    - A **transfer to a second phone** should bring the account and its conversations across, and
      the new device must appear as its *own* device in account settings — not as the old one.
      That is the `ring_device.key` exclusion doing its job; if the old device's name shows up,
      the exclusion has failed and the identity was cloned.
    - The **old phone must still work** afterwards: a transfer is a copy, not a handover.
    - A transfer **interrupted midway** must leave the receiving phone's existing account intact,
      since the staged copy is only published once the file count matches.
    - During a transfer the **daemon must be down**: no calls ring, and a push arriving mid-way
      does not start it (`RuntimeServiceGuard` should log the rejected start).

14. ~~**Feeds**~~ — **mostly verified on hardware 2026-12-28.** Pixel 7a (`unitedhumans`) as
    the feed owner, Pixel 2 (`peace4us`) as the follower, driven over adb with
    `scripts/uiprobe` (see `doc/device-testing.md`). Everything below was watched on the
    screens, not inferred. The run log and screenshots are in `tmp/uiprobe/s5/`, which is
    gitignored, so the verdicts rather than the artefacts are what survive here.
    - **Creating one** — verified. "New Feed" sits beside "Neue Gruppe" in search and renders in
      **English on a German device**, because the feeds keys have no `values-de` entry. Create is
      correctly **disabled while the name is blank**. The feed opened with its name on it, so the
      two-step id-then-profile write succeeded first time. *The retry-makes-no-second-feed path
      was therefore never exercised — it still rests only on its unit test.*
    - **Creating one on iOS** — verified on an iPhone, reported by the user 2026-12-30: the feed
      opened ready for its first post, and it survives an app restart (reported later the same
      day). **NOT tested:** anything on macOS.
    - **An invite from iPhone to Android** — works, with both phones on the shared Wi-Fi: reported
      reliable by the user 2026-12-30. The first attempt that day arrived only after a network
      change (Wi-Fi to mobile data). The cause was never established; the user suspected two
      different Jami daemons in use on the iPhone.
    - **A post renders as a card** — verified. The card carries the post, "No comments yet" and a
      "Comment" action; a comment collapses under it as "1 comment" / "2 comments" (the plural
      resolves), expands to "Hide comments", and the comment shows its reply quote.
    - **Attachments identical in a post and a comment** — **NOT tested.** Only text was sent.
    - **The invitation** — ~~named for the inviter~~ **fixed 2026-12-29**, and the cause was not
      where this entry guessed. The request did arrive and accepting it joined the feed with its
      name and full history; it simply read "unitedhumans" and a fingerprint instead of the feed.

      `metadata["title"]` was **not** unapplied, as suspected here: `seedPendingRequest()` wrote
      it to the conversation's profile all along. The ViewModel never read it — it took
      `contact.displayUsername` for every request, feed or not. The reference does distinguish
      them (`ActionHelper.launchAcceptInvitation` takes the conversation's title for a feed and
      the contact's username otherwise).

      Behind that sat a worse one: **`PendingRequestItem` was built in two places that had
      drifted.** `PendingRequestsViewModel` set `isFeed`; `ConversationsViewModel` — which feeds
      the home screen's Requests filter, the list actually on screen — never set it at all. So on
      that path nothing could be a feed, which is why the "Joinable feeds" heading was never
      seen: on the home list it was unreachable, not merely untested. Both now go through one
      `PendingRequestItem.fromPending`/`fromDaemonRequest`, with 8 tests on the builder.

      Verified on the Pixel 2: the invitation reads "Chips Test", with the inviter's id still
      beneath it so accepting and blocking still act on a person.

      Still untested: the **daemon-poll** branch. The one live invitation came through the
      in-memory path, so whether the daemon puts a `title` in `getConversationRequests` was never
      observed; a test pins the untitled fallback (the inviter, never a bare swarm id).
      **The leave-and-still-joinable half cannot be tested at all** — see entry 16.
    - **A feed of only membership notices must not stay blank** — **NOT tested.** The feed had a
      post from the start, so `shouldPageWithoutScrolling` never had to fire.
    - **The Feeds filter** — verified. The Feeds chip appears only once a feed exists, shows only
      the feed, and the Groups filter correctly **excludes** it while still listing the group.
    - **A follower who may comment but not post** — **verified, and the assumption behind it is
      now observed.** The daemon reports the two permission sets separately for a feed:

          owner     [text, textReply, file, fileReply, reaction, edit, delete,
                     deleteFile, addMember, banUnbanMember, updateProfile]
          follower  [textReply, fileReply, reaction, edit, delete, deleteFile]

      `text` is absent for the follower and `textReply` is present. On the follower the composer
      reads "In dieser Unterhaltung kann nicht geschrieben werden", switches to "Write a comment"
      on tapping Comment, accepts the comment, and reverts to the disabled state afterwards. This
      was the one piece of the feeds work that was flagged as assumed rather than observed.

15. ~~**Adding a member by registered name fails silently**~~ — **found and fixed 2026-12-28.**
    In a swarm's details, "Mitglied hinzufügen" took free text and enabled its confirm button for
    anything non-empty. The daemon accepts a 40-hex account id and nothing else; given a name it
    logged, to its own log only:

        E conversation_interface.cpp: addConversationMember: invalid contact URI `peace4us`

    and returned with no callback, so the dialog closed, nobody was added, and the user was told
    nothing. The main search field resolves the same name fine, so the two entry points disagreed.

    Fixed by resolving a non-id through `findRegistrationByName` — the lookup search already
    uses — before handing the address to the daemon, and by reporting the outcome through
    `ContactDetailsState.addMemberResult`. The dialog now stays open until the add is accepted,
    keeps what was typed, shows the failure in place, and tells "no such name" apart from "could
    not reach the name server", since only the second is worth retrying. A lookup is bounded at
    10s because the underlying flow simply never emits when the name server is unreachable.

    Verified on the Pixel 7a: a name that does not exist leaves the dialog open with the error
    and the text intact, editing the field clears the error, and `peace4us` resolved to
    `d9f8c7f0…` with no `invalid contact URI` in the log. Covered by `AddMemberByNameTest`
    (6 tests, desktop and Robolectric).

    Left alone deliberately: the field still takes free text at all. Upstream has no such bug
    because it picks a member from the contact list rather than accepting typed input, and
    changing that is a UI redesign rather than a fix.

16. ~~**A feed cannot be left**~~ — **found and fixed 2026-12-29**, within hours of being
    written down. `canLeave` was gated on the daemon's `leave` grant, and the daemon reports
    none for a feed. Measured on the Pixel 7a, one account, two conversations:

        group  [text, textReply, file, fileReply, reaction, hostConference, edit, delete,
                deleteFile, createDocument, deleteDocument, leave, addMember]
        feed   [text, textReply, file, fileReply, reaction, edit, delete, deleteFile,
                addMember, banUnbanMember, updateProfile]

    The follower's set on the Pixel 2 had none either, so it was not admin-versus-member:
    nobody could leave a feed, and a follower had no way out of an announcement space.

    **The gate was ours.** The reference has no `leave` permission in its enum at all —
    `ConversationPermission` there stops at the document grants, and nothing in it reads a
    `canLeave`. `ConversationActionsFragment` always shows the control, labels it `leave_feed`
    for a feed, and calls `removeConversation`. Ours calls `removeConversation` too: the gate
    sat over a **local removal**, keyed to a daemon grant that governs something else. So this
    was never the cx.ring 507 library, and the 509 bump would not have answered it — reading
    the reference did.

    Now gated on `isSwarm`. `ConversationPermission.Leave` and `Conversation.canLeave()` are
    left in place for the daemon key they name; nothing reads them.

    **Fully verified on the Pixel 7a, 2026-12-29**, including the part `7c9cec7f` recorded as
    unverified. A feed was left end to end: the details screen offers "Feed verlassen", the
    confirmation reads "Diesen Feed verlassen?" over "Dadurch wird der Feed aus Ihrer
    Unterhaltungsliste entfernt.", with "Abbrechen" beside it — each matching
    `values-de/strings.xml` character for character — and confirming removed the feed from the
    list while every other conversation stayed. So all four of `leave_feed`,
    `leave_feed_title`, `leave_feed_message` and `feed_name` have now been seen rendered in
    German, and the German side of the feed UI is done.

17. **iOS/macOS: switching networks without going offline** — found by reading, fixed 2026-12-30,
    **not yet watched on a device**. The path monitor told the daemon only when the device went
    offline or came back, so a direct Wi-Fi to mobile data switch (or Wi-Fi to Ethernet on a Mac)
    could go unreported and leave it on sockets bound to the old network. `NetworkPathTracker` now
    also reports a change of the preferred interface, but not the first path or repeats, because
    each report re-registers the account. Android already reported every switch. The reference iOS
    client checks only online/offline too, so here we differ from it on purpose.
    **To check:** on an iPhone with Jami open on Wi-Fi, turn Wi-Fi off in Settings; the log should
    read `Connectivity changed: connected=true interface=pdp_ip0`, or an offline/online pair, and
    a message should then arrive both ways. Moving between two Wi-Fi networks without going
    offline in between is still not detected.

### A24 — FIXED: the app crashed on opening a chat while a message arrived (2027-01-02)

Caught by the crash channel of the new per-device logging, not by anything being looked for. The
Pixel 7a died at **02:30:31** and restarted; nobody noticed at the time, and it is unrelated to the
group-call work happening the same minute.

```
java.util.ConcurrentModificationException
  at kotlin.collections.ReversedList$listIterator$1.next
  at net.jami.model.Conversation.readMessages(Conversation.kt:625)
  at net.jami.services.ConversationFacade.readMessagesInternal(ConversationFacade.kt:483)
  at net.jami.ui.viewmodel.ChatViewModel$onEnter$1(ChatViewModel.kt:2151)
```

Opening a chat walks the history backwards to mark it read. `asReversed()` returns a live **view**,
so an append from another coroutine during the walk throws. Ten lines below, the non-swarm branch of
the same function has always used `reversed()`, which copies — the two paths were one word apart.
`unreadMessageCount` had the same live-view walk, on the conversation-list path.

Both now iterate `toList().asReversed()`. Trace kept in
`tmp/logs/groupcall-2027-01-02/crash-7a-cme-0230.log`.

**This does not make the class thread-safe, and the class says it is.** Its header claims
"Removed synchronized blocks (using coroutine-safe structures)", but `aggregateHistory` is a plain
`mutableListOf()` with no lock, written from several coroutines; the file's only `Mutex` guards
`_loadingDeferred`. `lastOrNull`, `firstOrNull` and `sortBy` on that list are reachable from the
same races and are **not** fixed here. Confining writes to it, or guarding it, is a real piece of
work and is not done. What is fixed is the crash that was observed.

Not verified on hardware: reproducing it needs a message to land in the same instant a chat opens.
`:shared:desktopTest` and the Android compile are green.

---

### A23 — FIXED AND VERIFIED ON HARDWARE: a joiner showed 2 participants in a three-party call (2027-01-02)

Found because the owner asked whether the A22 fix also covered the participant count. It did not --
different path entirely -- but the question was right: **with three in an audio call the host
displayed 3 and both joiners displayed 2.** Owner-confirmed on the devices, and visible in the same
log lines as A22: host `participants=2 info=3`, joiner `participants=1 info=3`.

The screen rendered `participantCount + 1`, where `participantCount` was `conf.participants.size`.
That arithmetic is only right on the host: `participants` holds Call objects we hold, which on the
host is every remote leg, so +1 for ourselves is the truth. A joiner holds exactly **one** call --
its call to the host -- so +1 always yields 2, however many people are in the room.

`participantInfo`, the daemon's roster, already counts everyone including us, and was 3 on every
device. `participantCount` now means "everyone in the call, this device included"
(`CallViewModel.conferenceHeadcount`), falling back to the old arithmetic only while the roster is
empty, which it is before the first conference-info arrives. The screen no longer adds one.

**Third time this count has been wrong**, in both directions, which is why the rule now lives at
the source with the evidence attached rather than at the call site. The existing log line printing
all three collections — `participants`, `info`, and the daemon's own list — is what made this a
five-minute answer instead of another argument from guesses.

**Verified 2027-01-02 on the same three devices: the count was right on every phone.** The joiner's
roster read `info=3` from 02:22:05 onward and the screen showed 3, where before it would have said
2. Owner-confirmed on all three screens.

---

### A22 — FIXED AND VERIFIED ON HARDWARE: a third participant silences a group call for good (2027-01-02)

Full write-up: `doc/findings-groupcall-telecom-hold-2027-01-02.md`. Found on the owner's own live
call, not in a scenario.

A third device joins; audio dies on every phone and never comes back. Android Telecom holds both
legs (each Jami call is an independently holdable connection), `onHold` stops their media, and
**`onUnhold` never arrives — zero times in the whole capture**. The surviving leg's last daemon state
is `HOLD` at 01:46:24 and there is no later state change for it.

It is permanent because `CallService.unholdCallOrConference` resumes the **conference**, not its
member calls: watched live, Resume re-attached the host and rebound host audio while the held leg
stayed held. The user pressed Hold then Resume on the device and confirmed by ear that it was still
silent. The UI says `CURRENT` throughout, because it renders conference state over call state.

Not iOS-specific and not really about group calls: it is the second leg on the Android host that
trips Telecom. **An incoming GSM call during any Jami call should do the same** — reasoned, not yet
measured, and the first thing to test after the fix.

**Verified 2027-01-02, same three devices, owner confirmed by ear: all three heard each other for
the whole call.** The signature that killed the first call is gone. Same three-way window, both
phones:

| | before | after |
|---|---|---|
| `client call state change HOLD` | 2 on the host | **0 on both phones** |
| audio sender starts after the hold | **0** | 3 host / 2 joiner |
| outcome | silent for its entire life | ran 3 minutes, roster at 3 |

The guard is visibly what did it: `onHold: 1357731462269379 is in a conference — refusing` at
02:22:05.451, the opus decoder coming up 113 ms later instead of media stopping, and the roster
reading 3 at 02:22:06. Telecom asked to hold a conference leg **exactly once**. Three media stops
still occurred during the call, each followed by a sender restart — ordinary renegotiation, not the
fatal pattern, which was a stop with nothing after it.

`resumeHeldParticipants` never fired, so the recovery path is **unexercised**: the guard prevented
the hold before recovery was needed. It is still worth keeping — it is what makes a hold nobody
predicted survivable — but nothing here tested it.

**The Telecom defect itself is untouched.** We refuse its request; we do not stop it asking. The
cure is presenting a conference as one `android.telecom.Conference` instead of N holdable
connections, and until that exists the GSM-call case above is still open. Logs for both calls, the
failing and the passing one, are in `tmp/logs/groupcall-2027-01-02/`.

---

### A21 — FIXED: the details screen now says which kind of conversation it is (2027-01-01)

Asked for by the owner. Device-verified on all three kinds.

A conversation's details screen showed its kind only in a `DetailRow` far down the page — and for a
**feed it showed nothing at all**: `Conversation.Mode.Feed` had no branch in the type mapping
(`ContactDetailsViewModel.kt:283`) and fell through to `else -> ""`. The one kind whose nature most
needs stating, since it decides whether you can post at all, was the blank one.

Two changes. The mapping gains its missing `Mode.Feed` branch, with a new
`conversation_type_feed` (en + de; the word is the same in German, and "Feeds" is already on the
untranslatable list). And the header carries a coarse kind label in the same muted secondary line as
the registered username — feed before group, because a feed *is* a group and `isGroup` cannot tell
them apart. The precise mode stays in its row below ("Group (invite only)" and the rest); the header
answers "what am I looking at".

Not a badge or a chip on purpose: it adds a fact without competing with the name above it.

Verified on the Pixel 7a, each id checked so the right screen was being read:

| conversation | header reads |
|---|---|
| `permfeed`, `9a51fa4a…` | **Feed** |
| group, `a8065efd…` | **Gruppe** |
| 1:1, `a5abce69…` | **Privat** |

All three carry the display name "scenario-stranger", which is the ambiguity this removes: name,
avatar and member list looked identical across a feed, a group and a 1:1 with the same peer.
`:shared:desktopTest` green.

#### A harness fragility found while verifying, NOT a product defect

Those same three conversations made `backgrounded-message`'s `tap {peer_name}` ambiguous: the group
sorts above the 1:1 and carries the same label, so the last run sent its message into the **group**
while claiming to test the 1:1. It passed — the token round-trip works in either — which is the
problem: **a passing scenario was exercising the wrong conversation.** The run is only as specific
as its labels, and a test fixture named after a peer destroys that specificity. Either the scenario
must pin the conversation (by id, or by a row that names its kind) or the group must be renamed.
**Open**, and worth settling before trusting that scenario's next green.

---

### A20 — FIXED: the add-member gate, the switcher reader, and how a feed member gets back in (2027-01-01)

Three things, all device-verified on the test accounts. Follows A19, which found them.

#### 1. The add-member gate (FIXED, watched on both sides)

`ConversationDetailsScreen.kt` read `if (isAdmin && canAddMember)`, which made the daemon's
separate `addMember` grant unreachable by anyone but an admin. Now `if (isGroup && canAddMember)`:
permission plus group-ness, matching the reference (`ConversationDetailsActivity.kt:279`, which
adds `vm.isGroup()` and no role). `isGroup` is true for feeds and false for 1:1, which is exactly
upstream's `isGroup()`.

Built, installed on both phones, and all three cases watched:

| | before | after |
|---|---|---|
| group **member** (holds `addMember`) | hidden | **shown** |
| group **admin** | shown | shown |
| **1:1** swarm | hidden | hidden |

The before/after is a fair comparison: "Gruppe verlassen", the same card's last row, was visible in
both dumps, so the button's absence beforehand was not a scroll artefact. A feed member still sees
nothing, correctly — the daemon withholds the permission there.

Re-adding a **banned** member is untouched and stays admin-only: separate path, routed to the unban
vote.

No unit test. The gate is a condition inside a private composable, and a ViewModel test cannot reach
it; the device check is the real evidence and is recorded here instead of a green test that proves
less.

#### 2. How a former feed member regains membership (MEASURED, full cycle)

The owner's question, answered end to end rather than from the call surface. `scenario-stranger`
left `permfeed`, the feed's admin re-added them by Jami-ID, and they accepted:

- left: feed gone from the list, still gone after a restart
- admin's `Mitglied hinzufügen` → `ConversationRequestReceived: 9a51fa4a…` on the former member
- it appears as an ordinary request, `Anfragen (1)`, titled with the feed's name
- accepted: feed back in the list, **survives a restart**, permissions identical to before
  (`textReply, fileReply, reaction, edit, delete, deleteFile`)

So **re-adding someone whose role is `LEFT` works like a first invitation.** It was not obvious: the
reference routes `addMember` on a *banned* member to an unban vote, so `LEFT` could have behaved the
same way and silently done nothing.

**The admin is the only route.** A feed member has no `addMember`, there is no join-by-id in the
daemon, and the feed's Jami-ID and QR code — both offered on its details screen — cannot be used to
get back in. A leaver must ask the admin out of band. Where no reachable admin exists (a sole-member
feed, e.g. `probe-leave-01`, or what `leave-feed.json` creates) there is **no way back at all**, and
the leave dialog still calls this "removes the feed from your conversation list". That wording
remains **open**.

#### 3. The switcher reader can no longer move accounts (FIXED)

The A19 drift. `current_account()` tapped the sheet's close affordance and assumed it landed; a
missed tap left the sheet up and a later tap selected an account. Now `_close_switcher()` verifies
with `_switcher_open()`, retries three times, then — only because a dump has just proved a modal
sheet is up, which is the one place BACK is safe — presses BACK, and raises `SystemExit` rather than
return with the sheet open. `_switcher_open()` keys on the sheet's own furniture ("Tabelle
schließen", "Ziehpunkt"), **not** on "Konto auswählen", which is also the collapsed avatar's
description and would read every screen as open.

Watched: three consecutive reads on the host, same account each time, sheet proven shut, no drift.

#### 4. Restart before reading (owner's rule, applied)

The first test of the fixed reader returned `None` on both phones — they were still deep in a
details screen, where no switcher exists. The owner's rule: **restart the app before a scenario
unless the step relies on the state the previous one produced.**

Four scenarios asserted `{account}` *before* launching, so the precondition read a restored screen;
`backgrounded-incoming-call` had **no launch at all**. All four now launch first. The failure also
read misleadingly — "active account is None, wanted X" looks like the wrong account — so the abort
now distinguishes an unreadable switcher from a wrong one and names the missing `launch`.

Re-run after the reordering: `leave-feed` passes, `backgrounded-message` passes, all four dry-run
clean.

---

### A19 — MEASURED: what a feed grants a member, and a live add-member bug in groups (2027-01-01)

Not a scenario. An experiment run on two phones to answer a design question with evidence instead
of reasoning: **can an ordinary member invite someone?** Asked because the owner wants a former feed
participant re-invitable by a member. Test accounts only (`jamikmptest7a1` host, `scenario-stranger`
peer); `unitedhumans` and `peace4us` were never used.

Method: create the conversation on the host, add the peer by Jami-ID, accept on the peer, and read
`onSwarmLoaded: <id> messages=N permissions=[...]` **on each side**. The daemon reports the
permissions that apply to *that* account, so the two logs are the admin's and the member's views of
the same conversation.

#### The four measurements

| | permissions the daemon reports |
|---|---|
| feed, **admin** | text, textReply, file, fileReply, reaction, edit, delete, deleteFile, **addMember**, banUnbanMember, updateProfile |
| feed, **member** | textReply, fileReply, reaction, edit, delete, deleteFile |
| group, **member** | text, textReply, file, fileReply, reaction, hostConference, edit, delete, deleteFile, createDocument, deleteDocument, **leave**, **addMember** |

Feed ids `9a51fa4a…` (permfeed), group id `a8065efd…`.

#### What it settles

1. **A feed member cannot invite anyone.** No `addMember`. The owner's goal — a member re-inviting
   someone who left — is **not reachable from the client**; it needs the daemon to grant the
   permission. Our UI gate is irrelevant to it.
2. **A feed member cannot post, only reply.** `text` is absent, `textReply` present. That is the
   announcement model, enforced by the daemon rather than by us, and worth knowing before anyone
   "fixes" a feed member's missing composer.
3. **A group member *does* get `addMember`** — and our client hides the action anyway. Watched on
   the peer: holding the permission, the member's group details offered only "Gruppe verlassen",
   no "Mitglied hinzufügen". Cause is `ConversationDetailsScreen.kt:1060`, `if (isAdmin &&
   canAddMember)`. Upstream gates on the permission alone
   (`ConversationDetailsActivity.kt:279`), and combines with role only where it belongs
   (`isUserGroupAdmin() && canUpdateProfile()`). So this is ours, it is live, and it is a one-line
   divergence. **Not yet fixed — the owner has not decided.**
4. **Why `be83b439` made feeds unleavable, now with the measurement.** A feed reports **no `leave`
   permission at all**, in either view; a group member's list contains it. Gating
   `removeConversation` on `leave` therefore denied it for exactly feeds — which is what happened.
   The fix was right for the right reason, and there is now evidence rather than inference.

Also observed: the add-member dialog takes a typed **Jami-ID**, not a contact picker, and the feed
invitation arrives as an ordinary request, listed by the conversation's title.

#### A drift worth more than the experiment

Before starting, both phones had drifted onto the owner's **real** accounts — the 7a on
`unitedhumans`, the Pixel 2 on `peace4us`. No scenario had run against them (every one carries the
`{account}` precondition from A18, which is what made the drift visible), but the cause is mine:
`current_account()` opens the account switcher and closes it with a tap, and when that close tap
misses, the sheet stays open and a **later** tap lands on an account row. A reader that can change
what it reads is a bad reader. It needs to dismiss without tapping a list, or verify the sheet
closed. **Open.**

---

### A18 — PASSES: account switching, and the precondition that keeps runs off the real accounts (2027-01-01)

Phase 4, passed first run and on repeat. `scripts/uiprobe/scenarios/account-switch.json`, plus a new
`account` assertion that is worth more than the scenario it came from.

#### The scenario

Three accounts live on the Pixel 7a and there was **zero** coverage of switching between them. The
teardown failure on the invitation scenario's first run was exactly this: the switcher does not
exist on the chat screen, so a run ended with the wrong account active.

It switches to `jamikmptest7a1`, asserts the identity and that account's own conversation, relaunches
and asserts the choice survived, switches to `jamikmptest7a2`, and asserts `scenario-stranger` is
**absent** — the previous account's row must be gone, not merely pushed down the list — including
after a restart, where a cached list would show up. It ends by switching back to `jamikmptest7a1`,
the account the other scenarios expect, and proving it rather than hoping.

Only test accounts are used. `unitedhumans` sits on the same phone and is never switched to and
never asserted on.

#### The `account` assertion, and why it matters beyond Phase 4

Before it, **nothing checked which account a run was using.** A scenario started against the wrong
active account exercised the owner's real `unitedhumans` / `peace4us` pair and looked like a pass.
It is now the first step of `backgrounded-message`, `backgrounded-message-killed`,
`backgrounded-incoming-call` and `leave-feed`, via `--<role>-account`.

It reads the switcher, which lists the **current account first** — measured by switching and
re-reading in both directions, across a restart, not assumed; the reference client's
`currentAccount` setter reorders the list the same way.

Refuses in both directions, both watched: with no `--host-account` the run stops before a device is
touched (`step 1 needs 'account' on host`); with the wrong name it fails at step 1.

#### A trap in the first version of it, found by checking rather than trusting the message

The first version only **recorded** the failure and the run **carried on** — it created a feed under
whatever account happened to be active, which is the exact thing the precondition exists to prevent.
The message even read "so this stops here", which was simply untrue. The runner records assertion
failures and continues by design; only `SystemExit` broke the loop. A failed `account` precondition
now sets `stop_run` and breaks.

Worth generalising: **a precondition that does not abort is not a precondition.** If another one is
added, check that it stops the run, and check it by running it against a deliberately wrong value —
the message is not evidence.

---

### A17 — PASSES: a feed can be left, and the test accounts now carry the scenarios (2027-01-01)

Phase 3's feed half, three runs of three. `scripts/uiprobe/scenarios/leave-feed.json` — the
regression guard for `be83b439`, which once made feeds permanently unleavable by gating
`removeConversation` on a `leave` permission the reference client has no concept of.

The scenario creates the feed it leaves, named with the run's `{token}`, so it consumes no fixture
and leaves nothing behind. It creates, opens Unterhaltungsdetails, leaves through both taps, then
**restarts the app** and asserts the feed is still gone — a feed that reappears after a restart was
never left, which is exactly what the regression did.

#### The allow branch is now verified on hardware (it was not, in A15)

Both `Feed verlassen` taps go through `owned`, the scoped opt-in past the deny-list, and the guard
was watched refusing and allowing in the same session: no proof → refused; a proof not on screen →
refused; the proof on screen → allowed.

**One real gap in the mechanism, found by hitting it.** The confirm dialog **does not name its
target** — it says only "Diesen Feed verlassen?" — so an on-screen proof is *unsatisfiable on any
confirmation*. Rather than weaken the proof, a tap authorised moments ago on the same device with
the same proof now authorises the follow-up: same serial, same proof, 30 seconds. A confirmation
belongs to the action that opened it, so this adds no reach that the first tap did not already
have. Note it is per-process, so two separate `uiprobe.py` CLI calls will not chain — inside a
scenario run, which is one process, they do.

#### The test accounts now carry the scenarios

`jamikmptest7a1` (Pixel 7a) and `scenario-stranger` (Pixel 2) were made contacts by hand, and
**Phase 2 was re-run entirely under them and passed** — notification `jamikmptest7a1 | bg-5a6c36`,
conversation `e3a39c49a321abdd:swarm:…`. Invoke with:

    --host-peer-name scenario-stranger --peer-peer-name jamikmptest7a1

**Precondition, and not yet enforced by the runner:** the right account must already be active on
each phone. Nothing checks it, so a run against the wrong active account would silently test the
owner's real pair. Phase 4 is account switching and is the place to fix that.

**Still to repoint:** the other scenarios in `scripts/uiprobe/scenarios/` still default to
`unitedhumans` ↔ `peace4us` in their invocation.

#### The 1:1 half of Phase 3 is NOT done

Leaving a 1:1 and then `removeContact` — with the documented twist that `removeConversation` leaves
a 1:1 and the daemon starts a replacement, so the row comes back, and only `removeContact` makes it
go for good. It is now unblocked (the mechanism works, and the test accounts make it safe), but it
consumes the `jamikmptest7a1` ↔ `scenario-stranger` contact, which Phase 2 currently depends on.
Re-pairing is cheap — search the name, send, accept — but it should be a deliberate step, not a
side effect.

---

### A16 — TWO DEFECTS in account creation and settings, found while preparing test accounts (2027-01-01)

Both found while creating the two named test accounts the owner asked for on the Pixel 7a, and both
verified by a test that tells the two possible causes apart rather than by reasoning.

#### 1. A username chosen during account creation is never registered

The create screen offers "Benutzernamen wählen", checks the name against the name server and shows
**"Verfügbar"** — and then creates an account with **no registered name**. Account settings reads
"Kein registrierter Benutzername" afterwards.

**How it was established, rather than assumed:** the same name was typed again in the settings
dialog. A name that the creation flow *had* registered would come back "already taken" (state 3 —
see `reference_name_registration_codes`); it came back **"verfügbar"**, so it was never registered
at all. Registering it from account settings then worked first time.

So the capability is fine and only the creation path drops it. The user-visible damage is that
somebody who types a username while creating an account believes they own it, and they do not —
anyone can take it afterwards.

#### 2. Account settings shows the PREVIOUS account's state after a switch

Immediately after creating an account, the settings screen rendered `unitedhumans`'s details while
the new account was active. The visible symptom: the register-name dialog showed a **password
field** and kept its confirm button disabled, because `state.hasPassword` was the old account's.
The new account has no password, so the dialog demanded one that does not exist and **name
registration was impossible**.

`hasPassword` comes from the daemon detail `ACCOUNT_ARCHIVE_HAS_PASSWORD`
(`AccountSettingsViewModel.kt:452`), and the dialog's own logic is correct —
`enabled = canConfirm && (!state.hasPassword || password.isNotEmpty())`,
`AccountSettingsScreen.kt:1406`. The fault is that the screen is not reloaded for the new account.

**Ruled out by comparison:** `scenario-stranger`, a known passwordless account on the Pixel 2, shows
no password field in the same dialog, so the flag is read correctly in general. **Ruled out as a
display lag:** after a force-stop and relaunch the field was gone and registration worked.

It is plausibly the same family as the open note in `project_auth_on_account_switch` — the lock is
not re-checked on account change either — but that is a resemblance, not a shared root cause, and
is not claimed as one.

---

### A15 — RESOLVED (see A17): Phase 3 was blocked on a safety decision (2027-01-01)

Phase 3 of the background scenario plan is leaving a conversation and leaving a feed --- the
`be83b439` regression guard, since gating `removeConversation` on a `leave` permission once made
feeds permanently unleavable. **The flow is fully discovered and the scenario cannot be run**, for a
good reason.

#### The flow, measured on the Pixel 7a

    create:  Suchen oder hinzufügen → Neuer Feed → Feed-Name → Feed erstellen
    leave:   the feed → Weitere Optionen → Unterhaltungsdetails → Feed verlassen

Worth writing down: **leave is not in the conversation's options menu.** That menu holds only
Unterhaltungsdetails, Unterhaltung durchsuchen, Geteilte Medien and Verlauf leeren. Leaving is one
level deeper, in the details screen.

#### Why it stops there

`uiprobe.tap` refuses the tap:

    refused: 'Feed verlassen' matches the deny-list entry 'verlassen'

`uiprobe.py`'s `DENY` list blocks exactly what Phase 3 needs --- `verlassen`, `kontakt löschen`,
`unterhaltung löschen` --- and its reasoning is sound: *"Leaving a swarm is one-way: rejoining needs
a fresh invitation from the other side."* Today's A13 work is a reminder of how true that is. The
scenario runner calls `uiprobe.tap`, so it is bound by the same list; the guard is consistent, which
is how it should be.

**This is the owner's decision, not the agent's.** Weakening a destructive-action guard on somebody
else's phones is not a judgement call to make quietly. The options, with the recommendation first:

1. **A scoped opt-in**: a scenario may tap a denied label only when it names the exact target AND
   that target is one the scenario itself created in the same run (e.g. a feed whose name carries
   the run's `{token}`). The guard keeps protecting every pre-existing conversation, including the
   owner's real ones, while a self-made fixture can be cleaned up. Most work, least risk.
2. **Leave the guard alone and drop the destructive half of Phase 3.** The feed-leave regression
   (`be83b439`) then stays covered only by unit tests.
3. Remove the entries. Not recommended: the deny-list is the only thing standing between a
   mistargeted tap and a conversation that needs the other side to re-invite.

#### RESOLVED as a decision: the scoped opt-in, and the standing precondition

The owner chose the scoped opt-in, and then improved on it: **scenarios work only under named test
accounts, two per phone, so everything they create is test data whose loss does not matter.** That
precondition is what makes relaxing the guard reasonable; the opt-in is the mechanism.

`uiprobe.tap` now takes `--owned <proof>` / `owned_proof=`: a string that must be visible on the
same screen as the denied label. A scenario passes its run `{token}`, minted per run, so a
conversation that already existed cannot carry it. Four conditions, all required: at least 6
characters, not a substring of the label itself, present in the dump the tap point is taken from,
and the refusal still names the deny-list entry so a blocked tap is never silent.

**Account-level destruction stays denied everywhere** — deleting an account, revoking a device,
exporting or re-passwording one. An account key is not "created test data", and this machine cannot
restore them all.

Verified on device: the default still refuses, and a proof that is *not* on screen refuses with
`'zzzz-not-on-this-screen' is not on this screen, so this is not a target the run created`.
**The positive path is NOT yet verified** — the navigation to the feed's details screen kept
failing for an unrelated reason (the last row's computed tap point falls inside the gesture-nav
area, where the system swallows it), so the allow branch has never actually fired on hardware. Do
not treat it as working until it has.

#### The account inventory the precondition needs (measured 2027-01-01)

| phone | accounts |
|---|---|
| Pixel 7a `37281JEHN03065` | `unitedhumans` (`66d57f55…`) — **one only** |
| Pixel 2 `FA7AJ1A06417` | `peace4us` (`d9f8c7f0…`), `scenario-stranger`, `J2` — **three** |

So the rule is not yet satisfiable as written: **the Pixel 7a needs a second named test account**
before "two per phone" holds, and the Pixel 2 has one spare to designate or retire.

#### A loose end the agent created, and cannot clean up

Discovering the flow meant creating a feed. **`probe-leave-01` now exists on the Pixel 7a
(`0d2ae791860cd305211ee6d3a8c79fe1f1734b71`) and the agent cannot remove it**, because removing it
is exactly what the deny-list forbids. It is empty and harmless, but it is litter, and it is named
here so it is not mistaken later for a real conversation. Removing it by hand takes the flow above.

#### An unverified observation, recorded as unverified

`probe-leave-01` appears in the **Alle** list but under **neither Feeds nor Gruppen**, while its own
details screen calls it a feed and offers "Feed verlassen". The filters read
`ConversationsViewModel.kt:487-488` --- `GROUPS -> isGroup && !isFeed`, `FEEDS -> isFeed` --- and
`Conversation.isFeed` is `mode == Mode.Feed`, so a conversation in neither bucket has a mode that is
neither Feed nor group-shaped. `supportsFeedCreation` is `true` on Android and
`startFeedConversation` is wired, so it is not a missing daemon capability.

**This is not yet a defect claim.** The conversation's actual mode was not read, and a freshly
created feed with one member may simply not be group-shaped yet. Establish the mode before calling
it a bug --- three root causes were guessed wrong on 2027-01-01 by reasoning one step past the
evidence.

---

### A14 — PASSES: a message reaches a backgrounded phone, and its notification opens the chat (2027-01-01)

**Phase 2 of the background scenario plan. It passed first time, three runs of three.** That is a
result, not a wasted session: the path had never been watched run. Every message scenario before it
had both apps in the **foreground**, where the notification code is never reached at all.

`scripts/uiprobe/scenarios/backgrounded-message.json`, with
`backgrounded-message-killed.json` as the swipe variant.

What is now proven on hardware, peer on the home screen:

```
Showing individual text notification for conversation: 6705bac9…:swarm:4078a673…
shade held:  unitedhumans | bg-215f7d
tap → that conversation opens, with the message in it, under the right peer's name
```

The run's `{token}` is carried all the way into the shade, so a pass cannot come from a leftover
notification of an earlier run. `Message notifications disabled in settings` is pinned absent,
because that branch suppresses everything silently and would otherwise be chased as a delivery or
push problem.

**Deliberately not tested: push.** This exercises the **daemon-alive** path — `JamiSyncService`
keeps the daemon up as a foreground service, and that is what delivers here. Push is a known,
understood gap (the DHT proxy sends it; a custom `google-services.json` never receives one), so a
push assertion would fail for a reason already understood and teach nothing. The scenario notes say
so, because otherwise someone will later "fix" a deliberate omission.

**The swipe variant does not yet test a dead process, and says so.** `am kill` is refused while the
foreground service runs, and the runner prints `still running as pid … — a foreground service keeps
it alive, so this is the HOME case, not a swipe`. That is the honest outcome rather than a second
pass the file did not earn — and it reflects reality, since a user's swipe also leaves a foreground
service running. A genuinely dead process is only reachable with `force-stop`, which lands squarely
in the push gap above and is therefore out of scope.

#### Runner work this needed

- **A `notification` assertion that reads the shade.** `see` cannot: a UI dump does not include the
  notification shade unless it is expanded, which is the trap that cost Phase 1 a run (A13). Its
  package filter is **hard-coded in the runner and deliberately not settable from a scenario file**
  — an unscoped `dumpsys notification` prints every app's notifications, and one run of it put the
  owner's unrelated personal notifications on screen.
- **A narrow `shade` action** (open | close), in the style of `airplane` and `background`, because a
  notification cannot be *tapped* while the shade is closed. Reading one needs no interaction.
- **The dry run now resolves `pattern` as well as `label`.** It printed `bg-{token}` back
  unresolved, which reads as a missing binding when there is none — and would hide one that is.

#### Three scenario-authoring traps, each costing a run

`launch` needs `"label": "jami"`; `type` takes `label`, not `text`; and a tap on a conversation row
wants `index`, `scroll` and `timeout` like the proven `message-roundtrip.json`. Copy the nearest
working scenario rather than writing steps from the docstring.

---

### A13 — OPEN: an incoming call can reach a backgrounded phone and notify nobody (2027-01-01)

**Bisected to before this session: not a regression.** See the experiment below.

**Found by Phase 1 of the background scenario plan, on its first run** --- which is what a discovery
scenario is for. `scripts/uiprobe/scenarios/backgrounded-incoming-call.json`. The defect is marked
`known_fail` there rather than removed: weakened, the suite would silently bless a phone that does
not ring.

**Why nothing caught this before:** every call scenario until now had both apps in the
**foreground**, the least realistic configuration there is. `setFullScreenIntent` and
`CATEGORY_CALL` had never been exercised by any test or scenario, and when a backgrounded phone
fails to ring it fails *silently* --- no crash, no error, just a call nobody hears.

#### What is established

On a failing run the peer's daemon takes the call and the app never notifies:

```
16:35:49  CallService:       onCallStateChanged: callId=1143280824741788 state=INCOMING
16:35:49  CallService:       onCallStateChanged: creating 1143280824741788 as INCOMING
16:35:49  CallService:       onIncomingCall: callId=… from=66d57f55…@ring.dht
16:35:49  ConversationFacade: onCallStateChange: … status=CONNECTING isIncoming=true incomingCall=false
16:35:49  ConversationFacade: onCallStateChange: … status=INACTIVE   isIncoming=true incomingCall=false
            ← nothing for thirty seconds
16:36:19  CallService:       onCallStateChanged: … state=BUSY code=0
16:36:19  CallService:       onCallStateChanged: … state=OVER code=486
```

`ConversationFacade.onCallStateChange` decides with
`val incomingCall = newState == CallStatus.RINGING && call.isIncoming`. On a failing run it
**never observes RINGING** --- CONNECTING, CONNECTING, INACTIVE, INACTIVE, then BUSY and OVER --- so
`incomingCall` is false every time, no notification is built, and the call dies as BUSY/486 with the
user never knowing it came.

**It is intermittent.** Three consecutive attempts: notified, nothing at all, notified.

#### What was ruled out, by checking rather than assuming

- **Not introduced by this session's notification work.** The owner asked directly. That commit
  (`1e0a51cf`) only added `updateGroupCallNotification` inside `onActiveCallsChanged`; it never
  touched `onCallStateChange`. `git log -S` dates the `RINGING` condition to the **first commit** of
  the shared library.
- **Not a divergence from the reference.** Upstream's condition is identical
  (`libjamiclient/ConversationFacade.kt:607`), and so is the state mapping --- both map
  `"INCOMING", "RINGING" -> RINGING`, so `state=INCOMING` in our log is the raw daemon string being
  printed, not the mapped enum.
- **Not the settings guard.** `Call notifications disabled in settings` never appears; the scenario
  pins its absence on purpose, because that branch suppresses everything and would otherwise be
  chased as a platform or DHT problem.

#### The regression experiment (2027-01-01) --- it is NOT ours

The owner asked to settle it by bisection rather than by reading code: check out a commit from the
day before, build it, and run the same scenario. Done with a **worktree** at `03d622c4`
(2026-12-31, the last commit before this session's work), so the working tree was never disturbed.

Result, three runs each, same phones, same scenario:

| | run 1 | run 2 | run 3 |
|---|---|---|---|
| `03d622c4` (2026-12-31, before today) | notified | **nothing** | notified |
| `bc48dee1` (today) | notified | **nothing** | notified |

**Identical.** The defect is not a regression from this session's notification work, which confirms
by measurement what `git log -S` said by inspection.

**A lead worth following: both builds failed on run 2, not at random.** Three-of-three is far too
small to call it deterministic, but it points at state left behind by the *previous* call in the
same app session rather than at a thread race, and that is a sharper hypothesis than the one below.
Test it by varying the order: a cold start before every call, and two calls in a row without one.

Two traps met while running it, both worth knowing:

- **The worktree APK would not install** --- `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. The shared
  `android-app/debug.keystore` is gitignored, so the worktree fell back to `~/.android/debug.keystore`
  and signed with a different key. `android-app/build.gradle.kts:108` warns about exactly this.
  Copy the keystore into the worktree; **never** uninstall to force it, which would destroy the
  accounts on the phone.
- **It then started but had no daemon** --- `dlopen failed: library "libc++_shared.so" not found`.
  Both `jniLibs/arm64-v8a/*.so` are gitignored, not just `libjami-core-jni.so`. Copy the whole
  directory. The SWIG bindings matched (712/712) in both trees, so that pairing was never at issue.

#### Two assertion bugs of mine, found the same day

Both made the scenario lie, and both are recorded because the next person will make them too:

- **The log pattern could never match.** Written through a Python heredoc, `\\d+` survived into the
  JSON as two literal backslashes, so the regex looked for a backslash followed by `d`. Every
  "failing as predicted" verdict on that step was meaningless, including the first yesterday run.
  Check a pattern with `re.search` against a real log line before trusting a red.
- **The answer button is labelled `Annehmen`, not `Anruf annehmen`.** Read off a screenshot of the
  live heads-up. The original `see` assertion could not have passed on any build.

#### The ringtone, explained and NOT a defect

The owner reported the call ringing only once, and said it is long-standing for this case. It is
correct behaviour here: the Pixel 2 is in **vibrate mode** (`ringerMode=1`), and
`HardwareService.muteRingtoneIfSilenced` logs `mute=true` and silences the daemon's ringtone, which
is what it is for. Ruled out on the way: all 11 ringtones including `default.opus` are installed in
`files/ringtones`, and our `default.opus` is byte-identical to the reference's (171925 bytes,
37.2 s) --- the reference's ringtones are 27-43 s long, so continuous ringing comes from the file's
length, not from looping. The owner's ringer setting was **not** changed to test this.

#### What is NOT established

**The mechanism.** The daemon callbacks are handled on several threads (6827, 6831, 6823, 6775 in
the capture), which fits the intermittency, and `CallService.onCallStateChanged` looks correct on
reading --- it sets the state and publishes whether the call is new or existing. That is as far as
the evidence goes. Three root causes were guessed wrong earlier in the same day, so no further guess
is recorded here.

#### Two more symptoms, owner-observed, not yet diagnosed

Things no log shows, which only a person watching the phone can report:

- **It rings once, not continuously.** The app plays no ringtone at all --- the calls channel is
  deliberately `setSound(null, null)` and the **daemon** rings, via the account's `ringtonePath`
  that `AndroidRingtoneInstaller` points at a bundled file. So this is about what the daemon plays,
  or for how long.
- **The heads-up disappears quickly.** Which is ordinary Android behaviour for a heads-up, and is
  *why the scenario's first assertion was wrong*: it asserted `see Anruf annehmen` and failed on a
  run where the notification **had** been built. A UI dump does not include the notification shade
  unless it is expanded. The assertion now tests the facade's decision in the log, which is the
  claim actually being made. **Establish whose failure it is before calling anything a defect.**

Together these mean that even on a run that *does* notify, a backgrounded call rings once and shows
a banner for a few seconds. Whether that is correct for a call --- as against a sticky `CallStyle`
notification at high importance with a looping ringtone --- is the open question, and answering it
starts with comparing the channel importance and notification style against the reference client.

---

### A12 — FIXED (two client bugs) + one daemon bug: leaving a group call, and rejoining it (2027-01-01)

Found by the owner's own test plan: **join, leave, then rejoin after a while.** It turned up three
separate things, two of them ours.

#### 1. FIXED — leaving a group call did not leave it

The owner watched it directly: *"It doesn't hang up on pixel 2 call is still on."* The logs agreed.
The joiner's screen closed and reported `state=OVER`, while the daemon kept its call `CURRENT` and
the host went on counting two people (`onConferenceInfoUpdated raw=2 kept=2`, "2 Teilnehmer"),
minutes later.

`endCall` chose the daemon API from `Conference.isSimpleCall`:

```kotlin
conf != null && !conf.isSimpleCall -> callService.hangUpConference(accountId, conf.id)
callId != null                    -> callService.hangUp(accountId, callId)
```

A joiner holds exactly one call and the `Conference` wrapper is **keyed by that call's id**, so
`conf.id` is a *call* id. `hangUpConference` was handed it, the daemon held no conference under that
id and did nothing — while `CallService.hangUpConference` had already run `markEndedHere`, marking
the call ended locally. Hence a closed screen over a live call.

**This was a regression, with a date.** `isSimpleCall`'s `participantInfo.size <= 1` clause was
added on **2026-12-31** so a joiner's screen would render the daemon's roster — a *rendering* fix.
Before it, a joiner was a "simple call" and took the `hangUp(callId)` branch, which is correct. The
rendering change silently moved the hangup, which is how one flag came to answer two different
questions. `endCall` now asks `Conference.isConference` — does the daemon hold a conference under
this id? A host's does, because its `conversationId` is set, so the hosting path is untouched.

**Verified on two phones.** Before: peer `CURRENT` forever, host `raw=2 kept=2`, "2 Teilnehmer".
After: peer `CURRENT → HUNGUP → OVER`, host `raw=2` → **`raw=1 kept=1`**, "1 Teilnehmer".
`GroupCallLeaveTest` pins the three shapes involved.

#### 2. FIXED — a join the daemon never connects sat on "Calling…" forever

With leaving fixed, the rejoin was tried and **stuck**: 90 seconds on "Anruf wird aufgebaut…". The
15-second watchdog that exists precisely for this **never fired**.

`watchHostedConferenceStart` gives up only while `currentConference` is null — and a conference
wrapper *does* appear for the dead call, because `CallService` synthesises one keyed by the call
itself. `handleConferenceUpdate` ran once, `currentConference` became non-null, and the watchdog
returned satisfied that we were in. **A conference object existing proves nothing about a
connection.**

It could not simply be deleted, either: `handleConferenceUpdate` sets `callMode = Outgoing` whenever
`conf.isOnGoing` is false, which is a host's state while hosting alone, so dropping the guard would
have failed good hosted calls after 15 seconds. The discriminator is **our own call** — a host has
none (`placeCall` on a swarm returns `''`), a joiner has one that must reach `CURRENT`. New
`watchJoinedCallConnects(callId)` asks exactly that.

**Verified on two phones**: the rejoin now ends the screen and returns to the conversation, where
the banner still offers to join, instead of hanging. Two tests in `CallViewModelTest`; with the fix
reverted **1 of 31 fails**, and the companion test proves a host waiting alone is still not failed.

#### 3. NOT FIXABLE HERE — the rejoin itself never connects

The rejoin still does not connect, and that part is the daemon's:

```
DaemonBridge: placeCall ← JNI: callId='6466302350676911'
W jamiaccount.cpp: [call 6466302350676911] No channeled socket with this peer. Send request
```

…then nothing, for 90 seconds: no state change, no conference, no error, no timeout, and on the host
no INVITE at all (`raw=1 kept=1` throughout). Reproduced twice. The first join of a session connects
in about a second, so it is specific to rejoining after the channel has been torn down. This is the
failure `CallViewModel` has carried a comment about since 2026-12-31; it now has hard logs.

**No workaround exists in the official client**, which was checked rather than assumed: its
`placeCall` is the same `placeCallWithMedia` call with the same empty-id handling, there is no retry
or reconnect anywhere in its `CallService`/`ConversationFacade`, and `CallPresenter` has **no
timeout** — so upstream presents this as an indefinite "Calling…" too. Our watchdog is better than
upstream's behaviour here, not a patch over our own mistake.

Report drafted at [`doc/daemon-bug-rejoin-no-channeled-socket.md`](daemon-bug-rejoin-no-channeled-socket.md).
**Not filed** — that is outward-facing and needs the owner's go-ahead.

#### What this cost, and what found it

Five reproduction attempts over the day found nothing, because each one had the peer **join**, which
is the one thing that makes a group call behave. The owner's test plan — join, *leave*, rejoin —
found two real bugs on its first run. Worth remembering: the defects lived in the transitions, not
in the happy path.

---

### A11 — EXPLAINED: the group-call "hang up and re-establish" failures were nobody joining (2027-01-01)

**Reported by the owner:** "in a group call still has issues with hang up and reestablish call",
with a call history in `thanksGroup` **alternating** between successful calls and
`Ausgehender Anruf fehlgeschlagen` (00:16 / failed / 00:29 / failed / 00:34 / failed / incoming
00:55 / missed / 00:51 / failed / failed / 00:54).

**There is no establishment defect.** Hosting, hang-up and immediate re-establish were each driven
on two phones and worked every time. What the history records as a failure is a group call that
**nobody joined**.

#### The mechanism, proven rather than argued

`Call.setCallState` clears `isMissed` **only** when a call reaches `CURRENT` (`Call.kt:136-139`),
and the history renders `isMissed && isOutgoing` as `notif_missed_outgoing_call`
(`ChatScreen.kt:2002`). A hosted group call that no one ever joins never reaches `CURRENT`, so it
is written as a failed outgoing call although the conference itself was created normally.

Verified by **deliberately not joining**: host starts the call, peer left on HOME for 25 seconds,
host hangs up. The host sat on "1 Teilnehmer" with a working hangup button, the 15-second watchdog
correctly did **not** fire (`currentConference` was set, so `watchHostedConferenceStart` returns
early), and the history then showed `Ausgehender Anruf fehlgeschlagen`. That is the entry the owner
had been seeing.

#### Why it happened so often, and what actually fixed it

A group call does not ring. Until A10 was fixed earlier the same day, **no notification was ever
raised for a group call**, so the only way to join inside any reasonable window was to be looking at
the app already. Hence the alternation: the calls with a duration are the ones somebody happened to
see.

The end-to-end flow was then run with the fix in place --- peer **backgrounded**, host calls, peer
taps the notification, then the running-call banner. Both sides reached `state=CURRENT`, the host
showed **2 Teilnehmer**, and on hang-up `thanksGroup` recorded
**"Ausgehender Anruf von 01 mins 12 secs"**. A duration, not a failure.

#### Deliberately not changed

"Outgoing call failed" is a poor description of a call nobody joined, and the temptation is to give
a group its own wording. **The official client does exactly what we do** ---
`ConversationAdapter.kt:2154-2159` renders `callHistory.isMissed` on an outgoing call as
`notif_missed_outgoing_call`, with no group/1:1 distinction, and even flips the icon. So the
labelling is upstream's behaviour, not our defect, and changing it would be a divergence to decide
rather than a bug to fix.

#### Cost of getting here

Three reproduction attempts failed before this, **because each time the peer was driven to join** ---
so every call reached `CURRENT` and behaved perfectly. The defect only appears when nobody joins,
which is exactly the case an attentive operator never produces. The history, not the reproduction,
was the evidence that led anywhere.

---

### A10 — FIXED: a call notification announced the group as a hex string, on the joiner only (2027-01-01)

**Reported from the device**, and the report's precision is what made it findable. The owner's
words: a notification appears when one wants to join a group call; it is **not** device- or
API-dependent but **direction**-dependent, the **joiner** shows it; and, oddly, it appears *after*
the tap to join. It showed a hex string.

**Verified fixed on two phones.** The joiner's notification title now reads `thanksGroup`.

#### What it was

`AndroidNotificationService.kt` named the notification from `Conference.getBestName()`, which walks
`firstCall` -> the peer's `rawRingId.take(12)` -> the conference id. For a group call every one of
those is hex, because the call's peer uri *is* the swarm uri and so resolves to no contact.

The notification now prefers the conversation's own name. That needed **two** lookups, and the
second is the whole reason the defect was direction-dependent:

- A conference the daemon **hosts** carries `conversationId`, so `Account.getSwarm()` finds it.
  This is the host, and the host was never affected.
- A conference that was **joined** carries no conversation at all. The daemon hands a joiner an
  ordinary call id (`placeCall <- JNI: callId='3922729944257869'`, against the host's `callId=''`)
  and emits no `onConferenceCreated ... conv='...'`. Its peer uri is the swarm uri, which
  `Account.getByUri()` resolves to the same conversation.

A hex-looking answer is refused at the end rather than shown: "Ongoing call" says less but lies
less. `looksLikeARawId()` is deliberately crude and has a stated false positive --- see
`RawIdNameTest`.

#### Two things this cost, both worth not repeating

**I reported it fixed after unit tests, without installing the build.** The owner tested, correctly
said it was not fixed, and the reason was that the APK carrying the fix was built at 14:24 while the
phones were running builds from 11:02 and 12:52. The first fix was also only half of it --- it
covered the host's path, which was never the broken one. A notification fix is not verified until a
notification has been read off a device.

**`dumpsys notification` without a filter prints every app's notifications.** It exposed the
owner's unrelated personal notifications. Scope it to the package:
`awk '/pkg=net.jami.android/{f=1} f&&/android.title=String/{print; f=0}'`.

#### FIXED too: a backgrounded peer was never told a group call had started

The owner noticed the only notification arrived *after* tapping join. On looking closer that one is
**correct** --- it is the ongoing-call notification for their own joined call, which is what it
should be, and the owner agreed. The real defect was the notification that was missing entirely. `showGroupCallNotification(conversation, remove)` existed, built exactly the right thing
(title = the conversation, text = "group call in progress", `CATEGORY_CALL`, `setAutoCancel`) ---
and **nothing in production called it.** A search across `commonMain`, `androidMain` and
`android-app/src` found zero callers; the only references were in `NotificationServiceTest`.

**A group call does not ring anybody.** The daemon announces it on the conversation and nothing
else happens, so this notification was the only thing that could reach a backgrounded peer, and it
never fired. That peer was simply never told.

It is now called from `ConversationFacade.onActiveCallsChanged`, which is where the peer learns a
call exists at all --- the same event that raises their running-call banner, already proven to fire
on the joiner's phone. Suppressed, on purpose:

- **while the chat is on screen** (`Conversation.isVisible`, the gate the message notification
  already uses), asked for explicitly: somebody reading the conversation can see the banner.
  `onConversationVisible` also takes down one already standing, because nothing re-fires when the
  user opens the conversation by another route. It could not ride along in `readMessages`, which
  returns early when nothing is unread --- the common case here.
- **when we are in the call ourselves**, so joining removes the prompt and two notifications never
  stand at once.
- **for a 1:1**, where the daemon rings the peer properly.
- **when the conversation is muted.**

The notification was also not actionable --- no content intent, so tapping it did nothing. It now
opens the conversation, through the same intent shape the message notification uses.

**Verified on two phones.** Peer on HOME, host starts the call: `Showing group call notification`
with the title `thanksGroup` (previously no notification at all). Tapping it opened the
conversation, and `Removed group call notification` followed. The log timeline shows it standing
for 50 seconds with no flicker --- shown at 15:03:13.881, removed at 15:04:03.989 when the tap
opened the chat. That 50-second gap is worth keeping: the owner saw it "very shortly" and the
timeline is what distinguished a retracting notification from one dismissed by the tap.

`GroupCallNotificationTest` covers the six rules. **Three of its six fail with the production call
commented out**; the other three are suppression guards, which cannot fail while nothing is shown
at all but catch the removal of a gate later.

---

### A9 — FIXED: creating an account whose default name was taken looped forever (2027-01-01)

Found while making a stranger account for the invitation scenarios. **Reproducible, measured, not
diagnosed, not fixed.**

Tapping "Konto erstellen" on the account-creation form, with two accounts already present, takes the
app from idle to a runaway allocation loop and never creates the account:

    at idle, conversation list      0 GC events / 12s    0% CPU    203 MB
    sitting on the creation form    0 GC events / 12s    0% CPU    209 MB
    after tapping "Konto erstellen" 27 GC events / 18s  212% CPU    333 MB and climbing

After 18 seconds: no account directory on disk, no `addAccount`/`AccountAdded`/registration line in
the log, and **no log line from our own code at all**. The only repeated log entries are Google Play
Services auth noise, unrelated. The button itself disappears from the view hierarchy while the rest
of the form stays, and the app remains responsive enough for uiautomator to dump it.

The same action **worked** an hour earlier, going from one account to two (`e3a39c49a321abdd` was
created that way, on the same device and build). So either the third account is what breaks it, or
the difference is that the active account at the time was the freshly created, unregistered one
rather than the normal registered account.

No app-side log plus a hot CPU points at a recomposition loop rather than a service retry, but that
is a guess: nothing was measured to support it. Settling it needs method tracing, which is a
different job from the scenario work this came out of, so it was stopped here deliberately rather
than chased.

Device left clean: force-stopped, restarted, peer account switched back, 0% CPU.

Reproduce: Pixel 2 `FA7AJ1A06417`, two accounts present, Konto auswählen -> Erstellen Sie ein
Jami-Konto -> Konto erstellen, with no username and no password.

**Traced and fixed the same day.** The guess above -- a recomposition loop -- was **wrong**, and
measuring said so: the hot thread was not the main thread but `DefaultDispatcher-worker-6`, at about
128% of a core. Attaching over JDWP (`adb forward tcp:7777 jdwp:<pid>`, then `jdb`) put it exactly:

    PatternNative.compileImpl  <- Regex.<init>  <- AccountService.getNewAccountName (AccountService.kt:238)
                               <- AccountService.createJamiAccount (AccountService.kt:380)
                               <- AccountCreationViewModel$createAccount$1 (AccountCreationViewModel.kt:216)

`getNewAccountName` searched for a free name with

    name = prefix.replace(Regex("%[sd]"), num.toString()).trim()
    } while (accountsMap.values.any { it.alias == name })

and `createJamiAccount` passes the **literal** `"Jami"`, which carries no format specifier. So
`replace` handed back the prefix unchanged on every turn: the candidate never moved, the name stayed
taken, the condition stayed true, and each iteration compiled a fresh `Regex`. Hence a hot CPU, heavy
allocation and not one line of our own logging.

Why it looked like "the third account": the trigger is the default name being **taken**, not the
count. Going from one account to two worked because the existing account was `peace4us`, so "Jami"
was free and the function returned before the loop. The account created that way is itself called
"Jami", which is what took the name.

A second defect in the same function: the pattern `%[sd]` never matched a **positional** specifier,
and the reference client's own string is `"Jami account %1$s"` -- so even passing the reference's
prefix would have looped. Both are pinned by tests now.

Fixed by not letting the substitution be the only thing preventing a loop: the number is appended
when substituting did not place it, the search is bounded, the pattern accepts positional forms, and
the `Regex` is compiled once in the companion. Four tests in `AccountServiceIntegrationTest`.

**Note for the next person:** the loop does not suspend, so a regression **hangs** those tests rather
than failing them -- a red run here is a timeout, which is exactly why this reached a device. The red
state was confirmed by watching the forked test worker sit at 104% CPU on a test that should take
milliseconds.

Verified on the device after the fix: accounts 2 -> 3, **0 GC events** (was 27), **0% CPU** (was
212%), and the new account is named `Jami 2`.

### A8 — Phase 5 closed: one defect pinned in a test, one defect disproved (2027-01-01)

`doc/plan_scenarios-2026-12-31.md` phase 5 asked for both open defects to be encoded as `known_fail`
device scenarios. One is, one is not, and neither ended where the plan expected.

- **Presence transition** — written, and it refuted the defect. See the A4 correction above.
- **Screen-share consent timeout** — pinned as a **unit test**, not a scenario:
  `CallViewModelTest.aScreenShareConsentThatArrivesTooLateHasNothingLeftToResume`. It reaches the
  30-second bound naturally, because the desktop `HardwareService`'s `screenShareReady` is a
  `MutableSharedFlow` nothing emits on — which is precisely "consent never arrives".

  It was deliberately **not** made a device scenario. Driving it means repeatedly opening the
  platform's capture-consent dialog, which on API 34+ defaults to "share one app" and lists the
  owner's installed applications; an earlier run of this work put that list into a screenshot, which
  was deleted. A test harness should not photograph somebody's app inventory every time it runs, and
  nothing about this defect needs a real projection to demonstrate.

  What the test covers, precisely: once the bound expires the pending account and call are cleared,
  so a grant arriving afterwards has nothing to resume. It does not cover driving a late grant — that
  would need an injectable `HardwareService`, and `testHardwareService()` currently returns the real
  desktop one. The timeout itself is correct; what is missing is telling the user or asking again.
  The test pins the behaviour so a fix has something to change, and does not claim it is desirable.

### A4 is WRONG — presence does leave Online (corrected 2027-01-01)

A4 recorded that "presence never transitions off Online": a peer in airplane mode stayed Online for
seven minutes, through a running app and a restart. `scenarios/presence-transition.json` was written
to encode that as a `known_fail` and **refuted it instead**, twice: with the peer in airplane mode the
host's row for it leaves Online within about three and a half minutes, across a relaunch.

What A4 was missing is that the daemon has three levels, not two. Airplane mode costs the peer its
direct connection, CONNECTED -> AVAILABLE, which renders as **Abwesend** (Away) rather than Offline,
because its DHT presence lingers until it expires. A4 was watching for Offline, did not get it, and
concluded nothing had changed -- while the row had in fact already stopped claiming the peer was
Online. The first version of the scenario repeated the same mistake and failed against a row that was
correct, which is how it was caught.

Whether presence eventually reaches Offline is **still unmeasured**: it needs a wait long enough for
DHT presence to expire, which the scenario deliberately does not sit through. That is the open
question A4 should have asked.

The scenario asserts both halves on purpose: that the row stops saying Online, and that it positively
says Abwesend. The absent check alone would also pass on a row showing nothing at all -- which is not
hypothetical, since that is exactly the A7 symptom on the chat screen.

### A5 — Two defects the scenario runs found, both fixed (2026-12-31)

Neither came from reading code. Both came from driving the app on a phone and then reading the
database, which is the point of the two scenarios added that day.

- **A conversation you leave kept holding your messages** (`455687b6`). Removing a conversation
  deleted its `conversation` row and the daemon's repository and left its `outbox_message` rows
  behind, naming a swarm that no longer existed. Nothing could send them -- `flush` resolves the
  conversation first -- and nothing deleted them. `SendQueueService` now discards on
  `ConversationRemoved`, which both removal paths already emitted. Covered by
  `scenarios/durable-outbox.json` and a unit test that was verified to fail without the handler.
  **One orphan is left in place on the test Pixel 7a on purpose** (`outbox_message` id 3,
  "held-across-restart-172928"): clearing pre-existing orphans would mean deciding at startup that
  a row's conversation is absent, from a list that may not have finished loading, and being wrong
  there deletes a message somebody wrote.
- **"Heute" stood at the top of every conversation** (`3528f0a1`), above its own invitation and
  join events, with the real date separator below them. Not the separator logic, which was right:
  `ContactEvent(accountId, contact)` dates itself from the contact, falling back to *now*, and a
  cached contact has no `addedDate`, so swarm member commits claimed to have happened today. The
  reference passes the commit timestamp and always has. Verified before and after on the 7a: the
  conversation now opens on "28. Dezember 2026" and carries one separator per day, in order.

### A6 — What the two scenarios now cover, and what they cannot

`scripts/uiprobe/scenarios/participant-count.json` (27 steps, two Pixels) and `durable-outbox.json`
(22 steps, one) both pass. Between them they pin the group-call participant count on host and
joiner, a 1:1 showing a status rather than a count, and the whole durable-outbox chain including
a restart and the discard above.

Known limits, so they are not mistaken for broader coverage:

- The outbox scenario can prove a message is **held**, never that a held message is **delivered**:
  that needs a peer who joins later, and once a peer joins the conversation is live forever, so the
  run would not be repeatable. The delivery half is still only the one-off measurement in A1.
- `participant-count.json` depends on daemon defect **F.1** (a later join may never be told about a
  running call). Its `onActiveCallsChanged` step exists to say so: when that step fails, the daemon
  never announced the call, and it is not a regression in this app. Restart both apps and re-run.
- Neither covers three-party, which is where the count defect was originally seen. Two devices
  prove the arithmetic changed; they do not prove it keeps counting past two.

### A7 — FIXED: the chat top bar's presence dot was intermittently absent (2026-12-31, fixed 2027-01-01)

Reported from the device, reproduced, measured, and fixed on 2027-01-01. **Two causes, not one**,
and the measurements below that "ruled out" the data path were right — neither cause was on it.

**Cause 1, the one that actually produced the reported symptom: the subscription was never made.**
`conversation?.contactOrNull?.let { subscribeToPresenceUpdates(it) }` ran once, at the end of the
conversation load. When the members had not resolved by that instant the `?.let` did nothing,
silently, and nothing retried — so the screen held the default OFFLINE for as long as it stayed open.
A failing entry logs **no `presence subscribe` line at all**, and the composable reads
`flowValue=OFFLINE` directly from its own ViewModel. Leaving and returning repaired it because that
ran the load again, which is exactly what made it look random. Fixed by `ensurePresenceSubscription()`,
which is idempotent and is called from the load and from ConversationReady, MemberEvent and
SwarmLoaded — the events that mean "the members are known now".

**Cause 2, real but not the reported symptom: a lost update.** `_state.value = _state.value.copy(...)`
is a non-atomic read-modify-write, and `subscribeToPresenceUpdates` launches its collector at the end
of the same `try`, so the collector's write and the load's `finally` are adjacent by construction
rather than by chance. Measured directly: `load finally: presence read=OFFLINE wrote=OFFLINE` after the
collector had already set CONNECTED. In the runs where this was caught the dot was nonetheless
**correct**, because the collector wrote last — so this was not what the user saw, but it is a live
defect that would surface as staleness elsewhere. All 32 such writes in ChatViewModel are now
`_state.update { it.copy(...) }`; the file already used the atomic form in 20 places.

**Evidence, stated at its real strength.** Before: 4 failures in 17 cold entries (~24%). After cause 2
alone: 1 in 10 — improved but not gone, which is what showed cause 1 was separate. After both: **14 of
14, then 8 of 8 on the trimmed build**. At a 24% failure rate, 14 consecutive passes has about a 2%
chance of being luck, so this is strong evidence rather than proof.

**Not done:** the remaining 155 non-atomic writes in the other 13 ViewModels. The pattern is a defect
class and the conversation list already carries a hand-written repair for the same drift
(`ConversationsViewModel.kt:410`), but converting them all on the strength of one bug would be a large
diff with no measurement behind it. Worth doing per file, as each is touched.

The original parking note follows, kept because its eliminations are what narrowed this.

**The symptom is real and visual**, not an accessibility-label artefact. Cropping the dot region of
the top-bar avatar out of two captures of the same conversation, a failing and a passing entry:

    full4 (dot absent):  green px=0    of 1600
    full5 (dot drawn):   green px=256  of 1600

**Flaky:** 4 failures in 17 cold entries (force-stop, start, open the 1:1, read the avatar).
Leaving the screen and returning repairs it, which is what makes it look like a load-order problem.

**What is ruled out.** In a *failing* run the whole data path measures correct:

    presence subscribe d9f8c7f0... obj=1790703103 starts=CONNECTED vm=29157706
    presence update    d9f8c7f0... -> CONNECTED   vm=29157706
    presence state now=CONNECTED                  vm=29157706     <- read-back

- not a wrong `Contact` instance: `obj=1790703103` is the account cache's object, the same one
  `ContactService.onPresenceUpdate` writes to
- not a missing subscription: `subs=1` (though **one entry did show `subs=0`** — see below)
- not two ViewModels: `loads=1 subs=1` with the same `vm=`. An earlier capture that seemed to
  leave this open had used `tail -5`, which hides an earlier second `loadConversation`; re-measured
  with counts, there is only ever one
- not the mapping: `CONNECTED -> PresenceStatus.Online` is correct (`JamiAvatar.kt:84`)
- not the binding: the top bar passes `presenceStatus = state.contactPresence.toAvatarPresence()`
  and the screen collects with `collectAsState()`

**The surviving hypothesis, unconfirmed: a lost update.** The read-back proves the value
immediately after the write and not afterwards, while `loadConversation` keeps writing. The
pattern is non-atomic read-modify-write, `_state.value = _state.value.copy(...)`, at **187 call
sites across 14 ViewModels** (against 173 already using atomic `update {}`). A coroutine holding a
`_state.value` captured before the presence write, applying its copy after, reverts presence
silently and intermittently. That matches every measurement here.

**The one measurement that settles it:** log `_state.value.contactPresence` at the *end* of
`loadConversation` (its `finally`). If it reads OFFLINE after having read CONNECTED, it is the
clobber, and the fix is converting the affected writes to `update {}`.

**Also seen once and not explained:** an entry with `subs=0` — no subscription at all. That is a
second, separate failure mode: `conversation?.contactOrNull?.let { subscribeToPresenceUpdates(it) }`
makes no subscription when the contact has not resolved yet, and nothing retries. A fix for the
lost update would not address it.

**Secondary finding, same area:** the conversation list already carries a hand-written repair for
this drift ("buildConversationItems() may have read the value before the update. Re-read now...",
`ConversationsViewModel.kt:410`). Presence lives once in `Contact._presenceStatus` on the cached
contact and is then *copied* into each screen's UI state. The two candidate fixes are therefore
contained (atomic writes) or architectural (derive presence from one shared source so no screen
keeps a copy to lose). That choice is open.

**Left in the tree on purpose:** the diagnostic logs in `ChatViewModel` (`loadConversation`,
`presence subscribe`, `presence update`, `presence state now`) and `ContactService`
(`writing to cache contact ... obj=`). They cost one line each and re-deriving them cost an hour.

---

## Not in this queue, on purpose

- **Push delivery.** Blocked on a self-hosted `dhtnode --proxyserver` holding this app's own
  FCM/APNs credentials, not on client code. No device can move it. `doc/push-notifications.md`.
- **A clean-NDK contrib rebuild.** Was the critical path while the plan was to build the daemon
  locally; it is now **optional**, because `arm64-v8a` runs the library extracted from the official
  cx.ring 507 APK and calls work. Only needed if a daemon API newer than that library is wanted.
  `doc/daemon-upgrade.md` → "STATE".
