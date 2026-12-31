# API 26 (Huawei WAS-LX1A) — the app dies in every connected call

**Status: current.** Measured 2026-12-31 on `2XJDU17801002951`, Android 8.0.0, arm64-v8a, carrying
the `e2e-olive-salmon` fixture account. Companion to
`doc/findings-three-party-call-2026-12-31.md`, which found the first of these crashes while
testing something else.

## The headline

**A connected audio call kills the app on this device, it is not specific to group calls, and it
is not our bug** — the official client crashes identically on the same device (see below).
A plain 1:1 audio call reached `CURRENT` at 16:53:15.901 and the process aborted 0.9 s later.
That rules out the conference path, the participant roster, and everything else group-shaped.

The crash is in the daemon's audio layer, not in our Kotlin. No Jami frame appears on any of the
backtraces; the aborting thread is named by the platform.

## It is two different crashes, and the microphone permission decides which

This matters more than it looks, because the first crash was measured in a state no real user is
in. **`RECORD_AUDIO` was never granted on this device** until 2026-12-31 — `CAMERA` and
`MANAGE_OWN_CALLS` were, `RECORD_AUDIO` was not — so every call before that ran with capture
denied, and the app was putting up its own "Mikrofon-Berechtigung ist deaktiviert" dialog rather
than ringing.

| permission | aborting thread | abort message |
|---|---|---|
| mic **denied** | `Binder:<pid>_4` | `decWeak`/`decStrong() called … too many times` |
| mic **granted** | **`AudioRecord`** | `terminating due to uncaught exception … St9bad_alloc` |

With the permission granted the fault moves into the capture thread itself and becomes a **failed
allocation that nobody catches**. That is the one to chase: it is specific, it is C++, and it is
on a thread the daemon owns.

The denied-permission crash is the Binder reference-count corruption described in the companion
document. It is probably downstream of the same thing — an audio object released twice after the
capture path fails — but it is no longer the interesting case, because users grant the permission.

## It is not our bug: the official client crashes identically

**Measured 2026-12-31, after the above.** The official **cx.ring 507** APK — the very build whose
`libjami-core-jni.so` this repo ships — was installed on the same device, given its own fresh
account and the same runtime permissions, made a contact of the Pixel 7a, and placed an audio
call to it. Our app answered. cx.ring reached `CURRENT` and **aborted 100 ms later**:

    17:18:08.660  CallStateChange 3798853309459430->CURRENT
    17:18:08.760  F libc : Fatal signal 6 (SIGABRT), code -6 in tid 25170 (AudioRecord)
    17:18:08.864  F DEBUG: pid: 24232, tid: 25170, name: AudioRecord  >>> cx.ring <<<
    17:18:08.873  F DEBUG: Abort message: 'terminating due to uncaught exception
                           of type St9bad_alloc: std::bad_alloc'

Same thread name, same signal, same abort message as ours, at the same point in the call. The
process died and was restarted by the system with a new pid, landing back on the conversation
list with no call.

**So the defect is upstream, in the daemon, and nothing in our Kotlin can fix it.** That is worth
stating plainly because the instinct on finding a crash in your own app is to look for your own
mistake, and three separate hypotheses were chased here before the one experiment that could
settle attribution was run. It took twenty minutes and should have been first.

Two corollaries follow:

- The `getHardwareAudioFormat` callback was checked on the way and is **correct** — in fact more
  defensive than the reference's, and the daemon never calls it on either client.
- Neither we nor the reference calls `setAudioManager`, so the daemon chooses its own audio layer
  in both. There is no app-side lever being pulled differently.

### What can actually be done about it

1. **Try a newer daemon.** cx.ring **509**'s library is already archived at
   `../so-archive/official-cx.ring-509-arm64/`, and upstream may have fixed this. Testing it
   cheaply means the 509 *APK*, not the library: 509 exports 743 JNI entry points against our
   bindings' 712, so dropping it into this app aborts in `JNI_OnLoad`. The APK was downloaded on
   2026-12-28 and not kept.
2. **Report it upstream**, which is now a well-formed report: their own build, their own crash, a
   named device, a 100 ms reproduction.
3. **Patch the daemon ourselves** — blocked on a working native build, which this project's native
   build notes record as mixed-NDK and corrupt.

Option 1 decides whether this is a fix-by-upgrade or an open upstream bug, and it is the only one
that is cheap. It does not depend on the binding migration: the official APK carries its own
bindings and tests the daemon alone.

## Why the allocation plausibly fails

The device's audio configuration negotiation does not take the happy path. During these calls the
platform logs, repeatedly:

    getInputProfile could not find profile for device AUDIO_DEVICE_IN_BUILTIN_MIC, @:bottom,
        sampling rate 48000, format 0x5, channel mask 0xC, flags 0x30
    openWithConfig() - openMmapStream() returned status=-38

`-38` is `ENOSYS`. AAudio's MMAP path is unavailable here and the format negotiation is failing
through several candidates before settling. If the daemon derives a buffer size from a
configuration it was handed back as zero or nonsense, a `bad_alloc` is exactly what you would
expect. **This is a hypothesis fitted to the evidence, not a diagnosis** — confirming it needs
either the daemon's audio source or a symbolised build, neither of which we have, because the
`.so` here is extracted from the official cx.ring 507 APK.

API 26 is also where AAudio shipped, and AAudio is the whole reason this project's `minSdk` is 26
— `libjami-core-jni.so` links `libaaudio.so`. The device that proves the floor is reachable is the
device on which the thing that sets the floor does not work.

## What this device does do correctly

Worth stating, because it is easy to write the device off:

- The daemon initialises: PJSIP 2.15.1, GnuTLS 3.8.13, OpenDHT 4.4.99, account registers Online.
- Swarm messaging works, including the durable outbox end to end.
- An incoming 1:1 call presents a proper answerable UI — *"Eingehender Audioanruf"* from the
  caller, with answer and reject. Answering works and reaches `CURRENT`.
- It joins group calls and the host binds its audio.

Everything up to and including "the call is connected" is fine. It dies a second later.

## Two measurement errors made while finding this, recorded so they are not repeated

**An unanswered call is not a broken answer button.** A first attempt to answer produced
`BUSY`/486 with no accept logged, which looked like a defect in the answer path on API 26. It was
a mistap: a precise tap on the button's own centre connected the call. Nothing was filed, but the
wrong conclusion was one keystroke from being written down.

**The logcat buffers were 256 KiB.** On both Pixels, and the daemon's UPnP logging is torrential,
so `logcat -d` could return a window with the app's own lines already rotated out — which briefly
looked like "the incoming call never reached the app". All three are now set to 16 MiB. This
weakens *absence* claims made from polled dumps, though not from streamed captures, which read
continuously and lose nothing. The scenario runner polls, so its `no_log` assertions depend on the
buffer being large; that trade-off is now explicit rather than assumed.
