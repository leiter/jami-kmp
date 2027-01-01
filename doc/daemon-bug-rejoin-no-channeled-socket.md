# Daemon bug report (draft): rejoining a swarm group call never connects

**Status:** Draft, written 2027-01-01. **Not filed.** Filing it on
`https://git.jami.net/savoirfairelinux/jami-daemon` is an outward-facing action and needs the
owner's go-ahead. Everything below was measured on two phones in this repo's harness.

The client-side half is already fixed (queue entry A12): leaving a group call now really leaves,
and a join that never connects is failed after the grace period instead of sitting on "Calling…"
forever. **This report is the part we cannot fix from a client.**

---

## Summary

After a participant leaves a hosted swarm group call, rejoining it never connects. `placeCall`
succeeds and returns a call id, the daemon logs `No channeled socket with this peer. Send request`,
and then **nothing further is ever emitted** — no state change, no conference, no error, no timeout.
The host never sees an INVITE and its conference roster keeps reporting one participant.

The first join in the same app session connects in about a second, so this is specific to
rejoining after the peer-to-peer channel has been torn down.

## Environment

- `libjami` as shipped in the official **cx.ring 507** APK, `arm64-v8a` (not a locally built
  daemon). 712 `JamiServiceJNI` natives, matching exports.
- Host: Pixel 7a, Android 17 (API 37). Peer: Pixel 2, Android 11 (API 30).
- Both on the same Wi-Fi, both accounts long-established contacts with a shared swarm group.

## Steps to reproduce

1. Host calls into a swarm group conversation: `placeCall(account, "swarm:<convId>")` returns
   `''`, and the daemon hosts a conference (`onConferenceCreated`, `onActiveCallsChanged calls=1`).
2. Peer joins the same conversation: `placeCall(account, "swarm:<convId>")` returns a real call id
   and reaches `CURRENT` in about a second. Host's roster: `raw=2 kept=2`.
3. Peer hangs up **its own call** (`hangUp(ownCallId)`). Host's roster correctly drops to
   `raw=1 kept=1`. The host stays in the call.
4. Wait about two minutes. The host is still hosting.
5. Peer joins again, exactly as in step 2.

## Expected

The join connects as it did in step 2.

## Actual

```
CallViewModel: initOutgoing: calling placeCall accountId=6705bac9db28184e uri=swarm:a505c42cb947432377a2da4089a6ce98c6736847
DaemonBridge: placeCall → JNI: accountId=6705bac9db28184e uri=swarm:a505c42cb947432377a2da4089a6ce98c6736847
DaemonBridge: placeCall ← JNI: callId='6466302350676911'
W jamiaccount.cpp: [call 6466302350676911] No channeled socket with this peer. Send request
```

Then silence. Over 90 seconds of observation:

- no `onCallStateChanged` for `6466302350676911` — it never leaves its initial state;
- no conference from the daemon;
- no error and no failure signal of any kind;
- on the **host**, nothing at all: no incoming call, no INVITE, `onConferenceInfoUpdated` keeps
  reporting `raw=1 kept=1`.

Reproduced twice, on two separate app sessions, with a clean logcat each time.

## Why it matters

A group call does not ring, so joining is the only way in. A participant who leaves a call and
changes their mind cannot get back into a call that is still running, and receives no indication of
why. Because the daemon emits no failure, a client cannot distinguish this from a slow connection
except by timing out, which is what we now do.

## Notes for whoever picks this up

- The call id is issued before the channel exists, so `placeCall` succeeding says nothing about
  reachability.
- "Send request" suggests a connection request goes out; what is missing is any terminal outcome
  when it is not answered.
- The **official Android client has no timeout for this case** (`CallPresenter` contains none), so
  it presents as an indefinite "Calling…" there too rather than as an error. That is worth saying in
  the report: it is not specific to this client.
