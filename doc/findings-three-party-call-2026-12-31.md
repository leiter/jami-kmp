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

### 1. The host's participant count never moves — "1 participant" with three people in the call

The host showed `1 participant` throughout, with two participants bound. Read twice, minutes
apart, so not a stale frame. The joiners show **no count at all** — only *Sprechend* and a timer.

The mechanism looks structural rather than arithmetic: **`onConferenceInfosUpdated` is not wired
anywhere in the codebase.** `getConferenceInfos` exists as a *pull* API on `DaemonBridge`, with no
caller on the hot path, and `participantCount` is assigned in exactly one place
(`CallViewModel:1406`, `conf.participants.size`) inside the conference-update handler. So nothing
pushes a participant change to the call screen. `onConfStateChange` does fire repeatedly during
the call (`state=CURRENT` at 15:51:26, :27 and 15:51:54), so the daemon is talking; we are not
listening to the callback that carries the roster.

Note this is **not** the fix made earlier the same day. That fix corrected the *rendering* — a
hardcoded English literal that also excluded the host — and it is doing its job: the host alone
correctly read `1 participant`. What that fix could not reveal, and no unit test can, is that the
number feeding it is frozen. The two defects were stacked, and fixing the visible one exposed the
one underneath only once a third device existed to make "1" obviously wrong.

### 2. A fresh install loses its first call to a Telecom race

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
