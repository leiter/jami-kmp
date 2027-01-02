# A third participant silences a group call, permanently

**Status: fixed and verified on hardware 2027-01-02** — all three devices heard each other for a
full call, and the count was right on every screen. Queue entries A22 and A23. The Telecom defect
underneath is only guarded against, not cured: see "The fix, in the order it matters".

**Cause established on hardware 2027-01-02.** Reproduced live on the owner's
own call (`unitedhumans`, `thanksGroup`), host Pixel 2 `FA7AJ1A06417`, participant Pixel 7a
`37281JEHN03065`, third party an iPhone with no debug access. Logs saved in
`tmp/logs/groupcall-2027-01-02/` — the Pixel 2's ring buffer rolled twice during the investigation,
so those files, not the device, are the evidence.

## Symptom

A two-party group call is fine. The moment a third device joins, **audio stops on every phone** and
never returns — not when the third leaves, not after ten minutes, not when the user presses Hold
then Resume. The call looks healthy throughout: the UI says the call is ongoing, ICE renegotiates,
both phones' audio hardware runs.

## Cause

Three faults in series. Only the third makes it permanent.

**1. Each Jami call is an independently holdable Telecom connection.** `JamiConnection` declares
`CAPABILITY_HOLD or CAPABILITY_SUPPORT_HOLD` for every call (`JamiConnection.kt:50`). Android
Telecom allows one active call at a time, so a second leg makes it hold the first:

    01:46:23.032  hold TC@12_1 → onHold: 5709853824302533 → Stopping all media → unbind ringbuffer
    01:46:24.324  hold TC@13_1 → onHold: 2271261751986269 → Stopping all media → unbind ringbuffer

`onHold` forwards straight to `callService.hold(...)` (`JamiConnection.kt:82`), so both legs lose
their media and their ringbuffer bindings within 1.3 s.

**2. Telecom never unholds, and neither do we.** `onUnhold` appears **zero** times in the whole
capture. Telecom has no reason to send one — nobody asked for a call to become active — and nothing
in our code reconciles the two. The daemon's last word on the surviving leg is

    01:46:24.325  call.cpp: [call:2271261751986269] emit client call state change HOLD, code 0

and there is no later state change for it. It stayed held for the next twenty minutes.

**3. The UI's Resume cannot reach a held member call.** This is why it is unrecoverable.
`CallService.unholdCallOrConference` branches on `conf.isSimpleCall` and, for a conference, calls the
daemon's **conference-level** resume. Watched live at 02:07:49:

    manager.cpp: [conf:5322565398781424] Resume conference
    conference.cpp: Attaching host · Binding host audio · ACTIVE_DETACHED -> ACTIVE_ATTACHED

The conference resumes and the host rebinds its own audio. The member call stays `HOLD`. The user
pressed Hold and then Resume on the real device: still silent, confirmed by ear.

## Why it looks like something else

`onConfStateChange: 5322565398781424 state=CURRENT` keeps firing the whole time, because the screen
renders the **conference** state while the conference's only call is held. The hold button even
reads "Halten", offering to hold a call that has been held for fifteen minutes. Every visible signal
says the call is fine.

## The fix, in the order it matters

1. **`CallService.unholdCallOrConference`** — resuming a conference must also resume member calls
   that are in `HOLD`. Without this, any hold a user did not initiate is unrecoverable, whatever
   caused it.
2. **`JamiConnection`** — a call that is part of a conference must not be an independently holdable
   Telecom connection. Either register one connection for the conference, use
   `android.telecom.Conference`, or drop `CAPABILITY_HOLD` on joining one.
3. **Log the divergence.** Nothing prints when a conference reports `CURRENT` while a member call is
   `HOLD`. One line would have made this obvious in seconds.

## Scope — this is not about iPhones or group calls

The third device was an iPhone, but nothing here is iOS-specific: it is the *second leg on the
Android host* that triggers Telecom's mutual exclusion. The same fault should follow from **an
incoming GSM call during any Jami call**, which is far more common than a three-way group call.
That generalisation is reasoned, not yet measured; it is the first thing to test after the fix.

## Method note

What cracked this was not reading more log. It was comparing two sources that must agree — the
daemon's `call.cpp` state machine against our own `CallService` callbacks — and then counting an
absence (`onUnhold = 0`). Along the way the live buffer produced a false finding, "the host never
started an audio sender", which the saved file disproved: five starts, all before the hold. Read
saved captures, not `logcat -d`, once a ring buffer has rolled.
