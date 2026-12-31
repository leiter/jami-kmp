# Three-party group call — first run on three devices

**Status: current.** Measured 2026-12-31 on three phones, driven with `scripts/uiprobe`.
Companion to `doc/verification-queue.md`; the identity table lives there.

Host **Pixel 7a** (`unitedhumans`), joiners **Pixel 2** (`peace4us`) and **Huawei WAS-LX1A**
(`e2e-olive-salmon`, an e2e fixture account on a fresh install, API 26). A new group,
`de81c1d0…`, was created for this rather than reusing `thanksGroup`, so no conference had ever
been torn down in it — § F.1 of the gap analysis could not interfere.

## What worked

**The call itself.** Both joins attached to the one conference `2204439953287361` and had their
audio bound by the host:

    15:51:06  [conf:2204439953287361] Adding call 488815731069897   + Binding participant audio
    15:51:26  [conf:2204439953287361] Adding call 3607410344089823  + Binding participant audio

The Pixel 2 reached `CURRENT` 851 ms after placing, the Huawei 360 ms. The call ran 3:21 and the
host's teardown was clean (`state=OVER`, and the conference detached from the conversation — the
fix committed earlier the same day, firing in anger).

**The durable outbox, through the UI — closes a queue item.** Setting the group up needed the
Huawei as a contact, which incidentally walked the exact path the e2e scenario bypasses: a
message typed into a 1:1 that is not yet live.

    15:43:43  SendQueueService: held message 2 for 96d7b2eb… until it is live
    15:44:37  SendQueueService: conversation 96d7b2eb… is live; sending 1 held message(s)
    15:44:37  Huawei: onMessageReceived … msgId=6f3225946631283f…

and the sender's bubble then read *Gelesen von e2e-olive-salmon*. Held, released on the peer
joining, delivered, read. The across-a-restart half of that feature is still unwatched.

**The announcement names the right host**, which is worth stating because it was doubted on
2026-12-31: `device=a08f24eb…` is the Pixel 7a, and the joiners dialled it.

## Defects found

### 1. The host's participant count never moves — "1 participant" with three people in the call — FIXED

The host showed `1 participant` throughout, with two participants bound. Read twice, minutes
apart, so not a stale frame. The joiners show **no count at all** — only *Sprechend* and a timer.

**FIXED 2026-12-31. The explanation below was wrong and is kept because it was wrong in an
instructive way.** `onConferenceInfosUpdated` *is* wired, all the way through
`DaemonCallbacksImpl` to `CallService.onConferenceInfoUpdated`; it was never the problem. Guessing
at the mechanism from a reading of the code produced a confident, false diagnosis, and the real
cause only appeared once three collections were logged during a live call.

The real cause was in `onConferenceChanged`. It ended with:

    val remaining = conf.participants
    if (remaining.size == 1) { ...; _callUpdates.emit(lastCall); return@withLock }
    _conferenceUpdates.emit(conf)

Two faults in four lines. The emit came *after* an early return, so the one event that should
raise the count never reached the call screen; and the downgrade-to-a-plain-call was keyed on
`size == 1` alone, which misreads a **join**. On the host of a swarm group call the host is not
one of `participants` — only joiners are — so the first person to arrive took the conference to
exactly one participant and it was promptly torn back down into a plain call. The reference does
neither: it emits unconditionally, and gates the downgrade on a participant having actually been
*removed*.

Measured on the host during a live two-party group call, before the fix:

    onConferenceCreated: 5912… conv='a505c42c…' daemonParticipants=0 ours=0
    onConferenceInfoUpdated: 5912… raw=1 kept=1
    onConferenceChanged: 5912… state=ACTIVE_ATTACHED daemonParticipants=1 ours=1 unknown=0
    (no further CallViewModel update — the screen stayed at participants=0, "1 participant")

The joiner's missing count was a second, independent fault: `Conference.isSimpleCall` asked only
whether there was one local `Call` whose id matched the conference's, which is exactly a joiner's
situation, so `handleConferenceUpdate` returned early into plain-call rendering while the daemon
was reporting a two-person roster. It now also requires the daemon's roster not to contradict it.
That is safe because a plain 1:1 receives **no** conference info at all — measured, zero
`onConferenceInfoUpdated` on both ends of a connected 1:1, against two per update in a group call.

After the fix, on hardware: host **2 Teilnehmer**, joiner **2 Teilnehmer**, and a plain 1:1 still
reads *Sprechend* on both ends.

Note this is **not** the fix made earlier the same day. That fix corrected the *rendering* — a
hardcoded English literal that also excluded the host — and it is doing its job: the host alone
correctly read `1 participant`. What that fix could not reveal, and no unit test can, is that the
number feeding it is frozen. The two defects were stacked, and fixing the visible one exposed the
one underneath only once a third device existed to make "1" obviously wrong.

### 2. Our PhoneAccount declares the wrong URI scheme — `tel`, when we place `swarm:` calls

**Root-caused 2026-12-31, and this replaces the first explanation below, which was wrong.**

The dialog belongs to `com.android.server.telecom`, not to Jami:

    text="Anruf nicht verbunden; keine gültige Nummer eingegeben."
    package="com.android.server.telecom"

`dumpsys telecom` says why. The reference client and this one, side by side on these devices:

    cx.ring           Schemes: ring jami swarm sip
    net.jami.android  Schemes: tel

`JamiTelecomManager.registerPhoneAccount` builds the account with capabilities and nothing else,
and **never calls `addSupportedUriScheme`**, so Telecom defaults it to `tel`. We then hand it a
`swarm:` handle. Telecom validates the handle against the account's schemes, finds a `swarm:`
URI on a `tel`-only account, and reports it the only way it knows how: no valid number. The
Huawei logs the handle as `To address: tel:<40 hex>` — our swarm id passed off as a phone number.

The reference does it properly, `JamiApplication.kt:308`:

    .addSupportedUriScheme("ring")
    .addSupportedUriScheme("jami")
    .addSupportedUriScheme("swarm")
    .addSupportedUriScheme(PhoneAccount.SCHEME_SIP)

**Why only the Huawei shows it.** All three devices register `tel`, so all three are wrong; only
API 26's Telecom enforces the check. The Pixels let a self-managed account place a call on an
unsupported scheme. So this is a latent fault on every Android version that happens to be
visible on exactly one device here — and one that could start biting the Pixels after any
platform update that tightens the check.

**What was wrong with the first diagnosis.** It said a fresh install loses its first call to a
race, because the PhoneAccount was registered 4.5 s after `placeCall` on a device installed
minutes earlier. The timing was real but incidental: the dialog reappeared at 16:24, hours after
that registration, on a device that had by then called repeatedly. A race cannot explain a
failure that reproduces on every call. The registration-order observation is kept below because
it is true and may still be worth tidying, but it is not the cause.

<details><summary>The original, superseded explanation</summary>

### 2 (superseded). A fresh install loses its first call to a Telecom race

On the Huawei — installed minutes earlier — the first call drew a system error,
*"Anruf nicht verbunden; keine gültige Nummer"*, **while the call itself succeeded**: it reached
`CURRENT` and the host bound its audio. The UI said failure; the daemon said connected.

    15:51:24.342  placeCall ← JNI: callId='6792166625173168'
    15:51:24.703  Telecom: disconnectCause … CANCELED for call TC@1
    15:51:28.799  addOrReplacePhoneAccount(…JamiConnectionService…)
    15:51:28.803  JamiTelecomManager: PhoneAccount registered: jami

**The PhoneAccount was registered 4.5 seconds after the call was placed.** Telecom cancelled its
side because the account it needed did not exist yet. The other two phones had registered theirs
hours earlier and showed nothing, which is why this has never been seen: it needs a device whose
first-ever call happens within seconds of install.

Two details worth keeping. The registration came from **pid 17237, not the app's 15251** — a
second process that started late, which is plausibly the mechanism rather than a mere symptom.
And the registered account declares `Schemes: tel` while we place `swarm:` URIs, which fits the
"no valid number" wording; whether that is a second fault or only how Telecom phrases a missing
account is not yet established.

</details>

### 3. The join strip tells the user to "return to" a call they were never in

`ChatScreen:3238` labels the strip with `conversation_action_go_to_call` — *"Return to call"*,
*"Zurück zum Anruf"*. The strip is shown precisely when `hasActiveCall && !isInActiveCall`, i.e.
only to someone **not** in the call, so the wording is wrong every time it appears. The key is the
reference's and carries the reference's meaning: returning to a call you are already in. Joining
needs its own string.

### 4. The new plural is English on a German phone

`call_participant_count`, added the same morning, exists only in `values/`. A German device shows
`1 participant`. This is the documented fallback for a KMP-only key rather than a fault, but
German is otherwise effectively complete, so it stands out; one `values-de/` plural closes it.

## Open question, not a finding

The host's detach logged a conversation id that is not the group's:

    15:53:41  onConfStateChange: detached ended conference 2204439953287361 from 4078a673d74b…

The group is `de81c1d0…`. The detach fell through to the scan-every-conversation branch, which
means `conference.conversationId` was null, and it then matched `4078a673…`. Either a second
conversation holds a conference with the same id, or the match is wrong. The detach did its job
here, so this is not visibly broken — but it is unexplained, and it sits in code written the same
day.

## Not defects, checked and dismissed

- **No add-member control on the group details screen.** Correct: the Pixel 7a is not
  `thanksGroup`'s admin (`peace4us`, the Pixel 2, is). The feature exists —
  `ContactDetailsViewModel.addConversationMember`, used by `ConversationDetailsScreen`.
- **An unnamed group shows its 40-hex swarm id as the chat title** until members join, then
  switches to the member list. That is `Conversation.title`'s documented fallback order working.
- **Each device shows a different title for the same group** (host: "e2e-olive-salmon,
  peace4us"; Pixel 2: "unitedhumans, e2e-olive-salmon"). Correct — the member list excludes self.

## Added by the scenario runner, 2026-12-31

### 5. The same unnamed group is labelled with its members in a different order on the list and in the chat

On the **host** the conversation list row reads `peace4us, e2e-olive-salmon` while the chat and
call screens for that same group read `e2e-olive-salmon, peace4us`. The chat's order is
alphabetical and the list's is not, so these are two different orderings built by two different
paths, not one order rendered twice.

Both peers agree with themselves, which is why it took a third device to notice: on the Pixel 2
and the Huawei the host's own name sorts first either way, so the disagreement is invisible
there. Minor for a reader, but it makes a group's name unusable as a stable handle — the
scenario has to be told the label twice, once per screen, which is how it surfaced.

### F.1 is sharper than first written

Two runs that differed only in whether the app had been restarted settled what a day of manual
testing had not: **the first join after a restart works and a later one does not.** The
correction is recorded in the gap analysis; the short version is that the first write-up said a
restart does not clear it, and that was wrong.

### What the automation did and did not do

It did not find defects 1 or 2 — both were found by eye. What it did was make them *cheap to
re-check*, and it settled the F.1 question in two runs by varying one thing deliberately, which
is the part manual testing kept failing at: by hand, nobody tracks which call of the session they
are on.

It also earns its keep as a guard. The two known failures are asserted, not deleted, so the suite
cannot drift into blessing them, and it will say so the day either starts passing.

## 6. The Huawei dies in a group call — native Binder refcount corruption (API 26 only)

**Reported by the user, 2026-12-31; it happens on every join and is not caused by the scheme fix.**

    Abort message: 'decWeak called on 0x75c45365e0 too many times'
      #03 RefBase::weakref_type::decWeak      /system/lib64/libutils.so
      #04 IPCThreadState::executeCommand      /system/lib64/libbinder.so
      #05 IPCThreadState::getAndExecuteCommand

The process dies on a **Binder thread** (`Binder:<pid>_4`), and **no Jami frame appears on the
stack at all** — the whole backtrace is `libutils`/`libbinder`. Binder is being told to drop a
weak reference on an object whose count is already zero, so the damage was done earlier and
elsewhere; the abort is only where it is noticed.

It has happened twice with two different signals, which is the signature of memory corruption
rather than a single bad call site:

| when | signal | where |
|---|---|---|
| 15:51:24 | SIGABRT — `decWeak … too many times` | `decWeak` ← `executeCommand` |
| 16:35:21 | SIGSEGV at `0x0` | `decStrong` ← `processPendingDerefs` |

**It is tied in time to Telecom's rejection.** The first crash landed **43 ms** after Telecom set
`disconnectCause CANCELED` on our call:

    15:51:24.703  Telecom: setting disconnectCause for call TC@1 to … CANCELED
    15:51:24.746  F libc: Fatal signal 6 (SIGABRT) in Binder:15251_4

That 43 ms looked conclusive. **It was a coincidence, and the experiment below disproves the
reading built on it** — including my own statement that the warning and the crash were one event.
Both are triggered by the same act of joining a call; neither causes the other.

**It is specific to this device.** Fatal signals this session: Pixel 7a 0, Pixel 2 0, Huawei 1
(plus the later one). API 26 is the only platform here that both enforces Telecom's scheme check
and runs this older `libbinder`.

**The scheme fix did not stop it, and did not cause it.** The 15:51 crash predates the fix by
forty minutes, and a crash recurred at 16:35 after it. See the note on that fix below.

### What the URI-scheme fix did and did not do

`JamiTelecomManager` now declares `ring jami swarm sip`, matching the reference, and `dumpsys
telecom` confirms it on the device. That corrected a real and objectively wrong declaration: we
were registering a `tel`-only account and handing it `swarm:` handles.

**It did not make the dialog go away.** The scenario's step 14 still fails on the Huawei after the
fix. So the misdeclaration was real but is not what produces "no valid number", and the first
root-cause claim above is itself now only half right: the mechanism is consistent with what
Telecom reports, but fixing the declaration did not change the outcome. The remaining candidates
are the Binder corruption in § 6 taking the connection down before Telecom can use it, or
something else in the self-managed path on API 26.

The fix is kept because the declaration was wrong against the reference either way, the gate is
green, and it is latent on every other device. It is **not** kept on the grounds that it fixed
anything observable, because it did not.


### The experiment that settled it: Telecom is not involved in the crash

The whole Telecom integration was switched off on API 26 — no `registerPhoneAccount`, no
`reportOutgoingCall`, no `reportIncomingCall` — and the Huawei was made to join a group call.
(The change was temporary and has been reverted; the device is back on a normal build.)

**Two clean results, in opposite directions:**

- **The dialog went away.** Zero `com.android.server.telecom` nodes on screen. So the dialog *is*
  produced by our Telecom path — which also means it is ours to fix, and that the `jami:swarm:…`
  handle below is the live suspect now that the scheme declaration has been ruled out.
- **The crash happened anyway**, identically: `decStrong() called on 0x75e2878600 too many times`,
  on `Binder:21441_4`. Telecom is exonerated.

**What the crash actually is.** With Telecom gone, the preceding lines name the real neighbourhood:

    16:42:39.244  AudioFlinger: event 163
    16:42:39.246  AudioState: release session->not remove session id: 585, uid: 10100 refCount: 1
    16:42:39.246  AudioState: not stop auido out because auido active pid: 21441
    16:42:39.247  F libc: Fatal signal 6 (SIGABRT)          <- one millisecond later

An audio session is released and the process aborts a millisecond afterwards, over-releasing a
Binder reference. `AudioFlinger`, `AudioTrack` and AAudio are all Binder clients, and API 26 is
where AAudio was new — the same AAudio that sets this project's `minSdk`, because
`libjami-core-jni.so` links `libaaudio.so`. The host's own logs during these calls are full of
`openMmapStream() returned status=-38` and `getInputProfile could not find profile`, so the audio
path on this device is already not taking the happy route.

That makes the daemon's audio layer the prime suspect, not our Kotlin. It fits every fact: this
device only, on call start/teardown, on a Binder thread, with no Jami frame on the stack because
the over-release is inside the platform's own refcounting.

**What is still needed**, and why it is not cheap: a symbolised tombstone. We ship the `.so`
extracted from the official cx.ring 507 APK, so there are no symbols for it here, and the frames
that matter are in `libutils`/`libbinder` anyway. The practical next step is narrower — find
whether the crash needs the *call* or only the *audio*, by starting and stopping audio outside a
call on this device.

**Severity.** It kills the app. On the experiment run the call never reached `CURRENT` at all,
because the process died first; on an earlier run it connected and then died. Either way a
group call is not usable on this device, which puts it above the frozen participant count.