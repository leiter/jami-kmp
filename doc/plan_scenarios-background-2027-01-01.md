# Plan — a scenario session that finds defects before fixing them

**Status: written 2027-01-01. Phase 1 STARTED the same day and found a defect on its first run**
(`backgrounded-incoming-call.json`, queue entry A13). Phases 2-4 not started. The three
decisions it rests on were taken on 2027-01-01: background via HOME and swiped-from-recents, check
the notification permission before granting it, keep the two spent stranger accounts as disposable
fixtures.

## Context

Today's scenario work was productive but **backwards as discovery**. Of the seven scenarios now in
`scripts/uiprobe/scenarios/`, most either confirmed behaviour already understood (`message-roundtrip`,
`one-to-one-call`, `file-transfer`) or guarded a bug already fixed (`presence-dot`). Only
`participant-count` ever found something new, and that was a regression I had shipped an hour earlier.
The defects that did surface today — the presence dot, the stale `canCall`, the account-creation loop —
were found by *looking at code and devices*, not by a scenario.

This session inverts that. Each of the four scenarios targets a path **nobody has ever watched run**,
and each is written as an assertion of correct behaviour made *before* knowing whether it holds. A red
first run is the intended outcome, not a setback.

The runner already has the machinery for this and it is almost unused: `known_fail` (`scenario.py:581`
onward) marks an assertion that documents a real defect. The run stays green while it fails as
predicted and says so loudly the moment it starts passing. Exactly one scenario uses it today
(`three-party-group-call`). The header comment at `scenario.py:30` states the principle: *"Known
failures are named, not deleted. A scenario that documents a real defect must keep asserting the
correct behaviour, or the suite silently blesses the bug."*

Decisions taken before planning: background via **HOME and swiped-from-recents** (no Doze); the
notification permission is **checked first and granted via adb only if missing**; the two spent
stranger accounts on the Pixel 2 are **kept as disposable fixtures**.

## Method, applied to all four

1. Write the scenario asserting what *should* happen. Do not soften an assertion to make it pass.
2. `--dry-run` first: it resolves every label and binding before a device is touched.
3. Run cold on **both phones** where applicable. They are API 30 and API 37, either side of a large
   change in notification behaviour, with a minSdk floor of 26.
4. On a failure, establish whose it is before calling it a defect: compare the two devices, read the
   daemon log, and check whether the platform refused something. Today's session got a root cause
   wrong twice by guessing (a recomposition loop that was a coroutine; a lost update that was a
   missing subscription), so a guess goes in the queue entry labelled as a guess, or not at all.
5. Fix in-session when the cause is tractable. When it is not, mark the assertion `known_fail` with
   the finding that explains it — never delete or weaken it.
6. Document every finding in `doc/verification-queue.md` as a numbered entry (next is A10), including
   the measurement, the wrong guesses, and what settled it. One commit per scenario; a fix never
   rides along with an unrelated scenario.
7. **A scenario that passes first time is a result, not a failure of the session.** Report it as
   coverage gained and move on.

## Phase 1 — an incoming call while the app is backgrounded

The highest-value gap. `shared/src/androidMain/kotlin/net/jami/services/AndroidNotificationService.kt`
carries `setFullScreenIntent` (line 580) and `CATEGORY_CALL` (425, 544, 701), and **no test or scenario
has ever exercised any of it**. Every call scenario so far has both apps in the foreground, the least
realistic configuration there is. When this breaks the phone simply never rings, silently.

- Peer backgrounds with HOME; host places the call from the existing 1:1.
- Assert on the peer: `Showing call notification: \d+` in the log, **and** an answer affordance on
  screen. Both, because a log line proves the notification was built, not that it arrived.
- Assert the negative: `Call notifications disabled in settings` (line 403/484) must **not** appear —
  that branch silently suppresses everything and would otherwise read as a platform problem.
- Answer from the notification, then assert `state=CURRENT` on both sides, reusing the patterns
  `one-to-one-call.json` already proved.
- Then repeat with the peer **swiped out of recents**, which is the case most likely to fail.

## Phase 2 — a message notification while the app is backgrounded

The most common real usage: phone in a pocket.

- This must test the **daemon-alive** path — `JamiSyncService` runs as a foreground service
  (`JamiSyncService.kt:93`) — and explicitly **not push**. Push is a known gap (the DHT proxy sends
  it; a custom `google-services.json` never receives one), so a push assertion would fail for a reason
  already understood and teach nothing. The scenario notes must say this, or someone will later
  "fix" a deliberate omission.
- Peer on HOME; host sends a `{token}`-tagged message; assert the notification log line and the
  notification text carrying that token; tap it; assert it opens **that** conversation.
- Repeat swiped-from-recents.

## Phase 3 — leaving a conversation, and leaving a feed

`be83b439` made feeds permanently unleavable by gating `removeConversation` on a `leave` permission
the reference client has no concept of. Leaving is local-only, so a wrong gate strands the user with
no way out.

The semantics are subtler than they look, and the scenario must assert the *documented* behaviour
rather than the naive one — `ConversationsViewModel.kt:579-598` and `616-624`:

- `removeConversation` **leaves** a 1:1, and the daemon answers by starting a replacement, so the row
  comes back. That is correct, not a bug.
- `removeContact` is the only way to make a 1:1 go for good.
- An ended 1:1 whose contact already has a live one is **hidden, not removed**, because removing it
  would trigger another recreation.

Steps, all against a **spent stranger** so the real pair is untouched:

- Leave the stranger's 1:1; assert the replacement row appears (the documented behaviour).
- Then `removeContact`; assert it is gone **and stays gone across a relaunch** — a ghost row or a
  resurrected conversation is exactly what this is hunting.
- Create a throwaway feed, leave it, assert it is gone. This is the `be83b439` regression guard.

## Phase 4 — account switching shows the right conversations

Three accounts now live on the Pixel 2 and there is zero coverage. The teardown failure on the
invitation scenario's first run was precisely a per-screen difference in this area: the switcher does
not exist on the chat screen, which left the wrong account active.

- Switch to each account in turn and assert the list matches **that** account: `unitedhumans` and
  `thanksGroup` under `peace4us`; the stranger's own conversations under a stranger.
- Assert **no leakage** — the previous account's rows must be absent, not merely reordered. `near` or
  `absent` scoped per row, since a stale row is the failure mode worth catching.
- Always relaunch before reaching for the switcher, which is the lesson the teardown bug taught.

## Runner work, added only when a phase proves it necessary

`repeat`, `clear_log`, `near`, `db`, `file`, `long_press` and `airplane` already exist and cover most
of this. Expected additions:

- A narrow `background` action: HOME is `input keyevent 3`; swipe-from-recents needs care and may
  need a per-device gesture. Added narrowly like `airplane`, **not** as a general `shell` action — a
  general action would let any scenario file run anything on somebody's phone.
- Possibly a `notification` assertion that reads the shade rather than the app window, if the existing
  `see` cannot reach notification content.

## Device hygiene, carried from today

- Restore the active account on the Pixel 2 at the end of every run, and check it before believing any
  later failure.
- Never change ringer volume: the phones will ring, and that is the owner's setting.
- Never `BACK` out of the app's top screen — it quits Jami and exposes whatever is behind it.
- Stop every process this session starts, by pid, including forked Gradle test workers.

## Documentation produced

- `doc/plan_scenarios-background-2027-01-01.md` — this plan, committed to the repo per project
  convention, on the existing `test/uiprobe-scenarios` branch.
- `doc/verification-queue.md` — one entry per finding, from A10.
- `e2e-runner/harness-memory/README.md` — updated if a fixture is consumed or an account deleted.
- Each scenario file carries its own notes: what it proves, what it deliberately does not test, and
  every trap met while writing it.
