# Plan — four more hardware scenarios

**Status: phases 1-3 done, phase 4 answered at unit level, 2027-01-01.** Branch `test/uiprobe-scenarios`. Supersedes nothing; extends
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

## Phase 1 -- a 1:1 call, answered and ended -- DONE

The headline feature, the most daemon-coupled code in the project, and broken twice: once by the
`.so` pairing, once by a joiner regression introduced while fixing something else. Now at zero
coverage.

Host places the call, peer answers, both show a connected call, peer ends it, host sees it end.
Oracles: the daemon's own call-state logs on both sides (`CURRENT`, then `OVER`) **and** the screen
on both sides, because delivery and display have come apart in this project before.

Cheaper than a group call and needs neither the Huawei nor three-party setup.

**It will ring, out loud, on both phones, on every run.** Nothing here changes ringer volume: that
is the owner's device setting, not a test fixture.

## Phase 2 -- invitation, accepted, and the first message -- DONE (hardware), scenario file UNRUN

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

## Phase 3 -- an incoming invitation reaches the screen -- DONE (hardware)

The invitation-silence defect (`d385cf6`): invitations arrived at the daemon and were never shown,
from a peer-keyed dedupe flag plus no merge at startup. Verified by hand once on the Pixel 7a on
2026-11-17 and never since. Notification and merge logic that fails into pure silence.

Same blocker as phase 2 and the same parameterisation; it reuses whatever that decision produces.
Asserts the request is visible **after a cold start**, since the missing startup merge was half the
original defect.

## Phase 4 -- a denied Call permission hides the call buttons -- NOT POSSIBLE AS A SCENARIO

Conversation permissions went live on Android on 2026-11-26. Our `null` = *unreported* means
**allow**, deliberately unlike the reference client, and a denied `Call` hides the call buttons with
no message. Recent, intentionally divergent, and invisible when wrong.

**The scenario cannot be written, because this client cannot produce the state it would test.**
Conversation permissions are read-only here: `DaemonBridgeApi.getConversationPermissions` is the pull
half and `SwarmLoaded`'s vector is the push half, and there is no setter anywhere -- not in the
bridge, not in the UI. `Conversation.setPermissions` is called only by `ConversationFacade` when the
daemon reports. So denying `Call` needs another client to do it (the official Android client is not
installed on either phone, checked 2026-11-26), and no amount of tapping reaches it.

The planned premise was also wrong: `canPlaceCall()` ORs `Call` with `HostConference`, so denying
`Call` alone does **not** hide the buttons. `ConversationPermissionTest` already pins that, along
with unreported-grants-everything, empty-grants-nothing, and the non-swarm case. The model layer is
well covered.

**What the phase found instead, looking for what was uncovered.** The call buttons are gated on
`ChatUiState.canCall`, which `loadConversation` computed **once**. `subscribeToPermissions` refreshed
`state.permissions` on every `permissionsFlow` emission -- and its own doc comment says a role change
must take effect "without the conversation being reopened" -- but it never touched `canCall`. Being
banned from calling mid-conversation therefore left the buttons on screen, and tapping one reached a
daemon that would refuse it. The same shape as the presence dot fixed earlier the same day: the field
the UI reads is not the field that gets refreshed.

Fixed by splitting the gate. `callPeerEligible` holds the half that cannot change (self-conversation,
or a peer that is this account), computed at load; the permission half is recomputed on every
emission via `canPlaceCall()` -- not the `Call` grant alone, which would have hidden the buttons from
someone entitled to host. Three tests in `ChatViewModelTest`, each verified red without the fix.

This is a unit-level answer to a phase that wanted a hardware one. The hardware half stays
unreachable until another client can set a grant.

## Runner work these need

- `absent` already exists; phase 4 needs it scoped, which `near` provides.
- Phase 1 needs no new action. Phases 2 and 3 need account switching, which is ordinary taps.
- Anything else is added only when a phase actually proves it necessary, not up front.


## How phases 2 and 3 were unblocked (2027-01-01)

The owner chose the second-account route over resetting the existing pair. A second account was
created on the Pixel 2 through the app: `e3a39c49a321abdd`, fingerprint
`a5abce69ee2131827b73a096591a4f24cffeeb83`, display name `scenario-stranger`, **no registered public
name** (a test account should not claim one permanently) and no password. Its archive is stored the
way the harness stores accounts -- `e2e-runner/harness-memory/fixtures/blobs/<fingerprint>.gz`, with
an `index.json` entry and an `accounts/acct__unnamed__nopw__a5abce69.json` descriptor -- and that
tree is gitignored, which matters because the blobs hold private keys. `harness-memory/README.md`
documents the layout and this account's purpose.

The owner also noted that **old archived accounts are available as a safety net**, which keeps the
contact-removal route open later: with an archive in hand, a mis-edit is recoverable.

Both phases then passed, driven by hand end to end: the invitation was sent by opening the
conversation (no message needed), the stranger showed `Anfragen (1)` and `1 ausstehende Einladung`,
accepting produced `onConversationReady`, and the host's first message into the new conversation
arrived and rendered. `scripts/uiprobe/scenarios/invitation-first-message.json` encodes exactly those
steps but has **never been executed as a file**, because running it consumes another stranger. Its
own notes say so; do not trust a green from it until it has run once.

Two things learned the hard way, both recorded in the scenario:

- The search result row is **index 1**, not 0 -- the field echoes what was typed. `targets` and
  `uiprobe.tap` order them oppositely, and on two different screens the correct index was opposite,
  so it must be checked per screen.
- A consuming fixture plus an account switch means a mid-run failure leaves the wrong account active
  on the peer, which the other five scenarios read.

Phase 4's hardware half remains impossible, for the reason above: nothing in this client can set a
permission.
