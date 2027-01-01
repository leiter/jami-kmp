# Plan — four more hardware scenarios

**Status: in progress, 2027-01-01.** Branch `test/uiprobe-scenarios`. Supersedes nothing; extends
`doc/plan_scenarios-2026-12-31.md`, whose five phases are closed.

`participant-count` is deprioritised by the owner's decision on 2027-01-01. It stays in the
directory and still runs; it is simply not part of the regular set. That decision has a consequence
worth stating once: it was the only scenario that touched calls, so until phase 1 below lands,
calls have **no** hardware coverage at all.

## What these are chosen against

Ranked by *has broken before* x *fails silently* x *not already covered*. Explicitly **not** chosen:

- **Outbox delivery.** Looked like the obvious gap -- the existing scenario pins hold, persist and
  discard, and even asserts `no_log "sending 1 held message"` -- but the flush path carries six unit
  tests (`heldMessageIsSentOnlyWhenThePeerJoins`, `...WhenSyncingConversationBecomesReady`,
  `...SurvivesARestartAndIsSentAfterTheFirstSmartlistLoad`, plus ordering). The logic is covered.
  The only hardware-specific risk left is whether the real daemon reports liveness the way the fakes
  assume, and that rides along in phase 2 rather than earning a scenario.
- **The connectivity banner.** Already device-verified, and the `isConnected || isRegistered`
  tolerance means it legitimately lags a drop. A scenario would encode a timing window we accepted
  deliberately, and would then fail for being right.

## Phase 1 -- a 1:1 call, answered and ended

The headline feature, the most daemon-coupled code in the project, and broken twice: once by the
`.so` pairing, once by a joiner regression introduced while fixing something else. Now at zero
coverage.

Host places the call, peer answers, both show a connected call, peer ends it, host sees it end.
Oracles: the daemon's own call-state logs on both sides (`CURRENT`, then `OVER`) **and** the screen
on both sides, because delivery and display have come apart in this project before.

Cheaper than a group call and needs neither the Huawei nor three-party setup.

**It will ring, out loud, on both phones, on every run.** Nothing here changes ringer volume: that
is the owner's device setting, not a test fixture.

## Phase 2 -- invitation, accepted, and the first message into the new conversation

The highest-stakes path in this project's history. "Message sending broken" lived here for months --
the sender could not resolve its own conversation -- and was fixed with `onContactAdded` plus the
`awaitMemberJoined` gate. `message-roundtrip` covers only an *established* conversation, so the
fragile part, the first message into a brand-new one, is unguarded. It fails silently, and it is the
first thing a new user does.

**Blocked on a decision, not on work.** A fresh invitation cannot exist between two devices that are
already contacts. The two routes:

1. Remove the existing `peace4us` <-> `unitedhumans` contact. **Rejected.** Contact removal is local
   only and never notifies the peer, so it cannot be undone from our side, and it would destroy the
   conversation that four other scenarios depend on.
2. Add a **second account** to one phone, making the two identities strangers. Additive and
   deletable, but the run must switch the active account and switch back, mutating state the rest of
   the suite reads. An unattended suite that mutates shared state is how false failures start.

So the scenario is written against route 2 and parameterised (`--peer-account`), but adding the
account is the owner's call. Until then it is present and skipped, not silently passing.

## Phase 3 -- an incoming invitation reaches the screen

The invitation-silence defect (`d385cf6`): invitations arrived at the daemon and were never shown,
from a peer-keyed dedupe flag plus no merge at startup. Verified by hand once on the Pixel 7a on
2026-11-17 and never since. Notification and merge logic that fails into pure silence.

Same blocker as phase 2 and the same parameterisation; it reuses whatever that decision produces.
Asserts the request is visible **after a cold start**, since the missing startup merge was half the
original defect.

## Phase 4 -- a denied Call permission hides the call buttons

Conversation permissions went live on Android on 2026-11-26. Our `null` = *unreported* means
**allow**, deliberately unlike the reference client, and a denied `Call` hides the call buttons with
no message. Recent, intentionally divergent, and invisible when wrong.

Host creates a group, denies `Call`, and the scenario asserts the call buttons are absent for a
member while ordinary messaging still works -- so it pins both halves, the hiding and the fact that
nothing else was hidden with it. Then restores the permission and asserts the buttons return, so a
run leaves the group usable.

The group persists on both devices. That is additive, and removable through the app.

## Runner work these need

- `absent` already exists; phase 4 needs it scoped, which `near` provides.
- Phase 1 needs no new action. Phases 2 and 3 need account switching, which is ordinary taps.
- Anything else is added only when a phase actually proves it necessary, not up front.
