# Upgrading the libjami daemon

_Findings from 2026-11-20. Method: the SWIG bindings jami-kmp compiles against were diffed
against every `JamiService.*` call site and every callback override in `jami-client-android` at
`7e8edd73e` (2026-11-19), whose client code targets a **newer** daemon than either repo has
checked out. Arity was compared mechanically, not by eye._

## STATE: this repo runs the official APK's `.so` (2026-11-26, re-checked 2026-12-08)

**The branch carries SWIG bindings that no library in git matches, because `jniLibs/*.so` is
gitignored and cannot be committed.** A fresh clone therefore builds and then fails at *runtime*:
the committed bindings declare `getConversationPermissions` and a five-argument `swarmLoaded`,
neither of which exists in an older library. Symptoms are `UnsatisfiedLinkError` on peer services
and conversation history that never loads.

The bindings in the tree are **not** the `4117f880c` generation this document was written against,
whatever earlier revisions of this section said. Read off the committed files on 2026-12-08:
**712 natives, `addExposedService`/`ExposedService` (not `SharedService`), no `BlobMap`, 5-argument
`swarmLoaded`, `getConversationPermissions` present** — that is the daemon-4995 / cx.ring-507 API
level. The `4117f880c` generation declared 738 natives (739 JNI exports in its library),
`SharedService` and `BlobMap`, so a `4117f880c` library will not load against these bindings at all.

There is no way to make git enforce this pairing; it is the structural hazard described under
"How the daemon reaches jami-kmp", in its sharpest form.

**Building the library yourself is no longer the answer, and `4117f880c` is not the known-good
revision.** That advice stood here from 2026-11-21 until 2026-11-26 and was wrong in both halves:

- **`4117f880c` is known bad.** It starts, registers and delivers a real permission vector — which
  is why it looked good on 2026-11-21 — but it **SIGSEGVs in `Sdp::printSession`**
  (`sdp.cpp:1296`, `pjmedia_sdp_attr_remove_all`) on every *outgoing* call, so calling is
  impossible. iOS saw the matching failure at the same revision: the callee's daemon opened the SIP
  channel and never processed the INVITE, 408 after 32 s (see "iOS back to `8e1637a66`" below).
- **The local contrib tree that produced it was corrupt**, not merely a bad daemon revision. It
  held 17 NDK-29 archives next to 10 NDK-30 ones with mismatched LTO. A mixed-NDK contrib does not
  fail as a build error — it links fine and then presents as memory corruption at runtime, which is
  exactly the shape of the crash above. Any "this revision is broken" conclusion drawn from a
  locally built `.so` is unsafe until contrib has been rebuilt clean in one NDK.

**Known-good state, verified on a Pixel 7a and in the tree on 2026-12-08:** `arm64-v8a` runs the
`libjami-core-jni.so` **extracted from the official cx.ring 507 APK** (33.7 MB, with that APK's own
`libc++_shared.so`). Calls work. The daemon revision was never the fault.

The pairing is checkable by count, and this is the fastest way to tell a good pair from a bad one:

```bash
grep -c 'native ' shared/src/androidMain/java/net/jami/daemon/JamiServiceJNI.java   # 712
nm -D --defined-only <libjami-core-jni.so> \
  | grep -c Java_net_jami_daemon_JamiServiceJNI_                                    # must also be 712
```

Match `native ` and not `public final static native`: the 712th is the private
`swig_module_init()`, which is exported like the rest, so this grep equals the export count
exactly. Counting only the public ones gives 711 and needs a +1 fudge.

Counts on the libraries kept in `../so-archive/` (see its README):

| Library | JNI exports | Verdict |
|---|---|---|
| `official-cx.ring-507-arm64` | 712 | **in the tree, calls work** |
| `daemon-4995-e62dfcb61-arm64` (local build) | 712 | pairs, untested for calls |
| `official-cx.ring-503-arm64` | 677 | too old for these bindings |
| `daemon-4117f880c-arm64` (local build) | 739 | known bad — SIGSEGV on outgoing call |

`x86_64/` in `android-app/src/androidMain/jniLibs/` still holds the February 2026 libraries and is
stale; only `arm64-v8a` has been brought forward.

## What moving to 509 means — measured, 2026-12-28

The official **cx.ring 509** APK (`20261218-01`, F-Droid) was downloaded and its library compared
symbol-by-symbol against the 507 library this repo runs. The result is the concrete answer to "what
does the next bump cost and buy", replacing the guesswork this document carried before. The library
is archived at `../so-archive/official-cx.ring-509-arm64/` and is **not installed**.

    507: 712 JNI exports      (pairs with the committed bindings)
    509: 743 JNI exports      (does not — would abort in JNI_OnLoad)

### It buys: contact and account metadata — and that is what unblocks contact lists

Six new entry points plus the container they need:

- `getContactMetadata` / `setContactMetadata`, `getAccountMetadata` / `setAccountMetadata`
- the `ContactMetadataChanged` and `AccountMetadataChanged` callbacks
- `BlobMap`, a new SWIG container (15 of the 38 new symbols are its iterator plumbing) carrying the
  `MetadataMap` these APIs take

Read the daemon's own header comments before designing anything on this: contact metadata is
**account-private binary registers attached to an active contact, synchronized only with this
account's own devices and never shared with the contact**. Removing or banning a contact discards
it silently; re-adding starts empty; device syncs and account archives carry it. Writes are a
PATCH with per-key millisecond stamps, and a successful no-op returns true *without* emitting the
change callback. So this is a private annotation store, not a shared property — which is exactly
the right shape for contact lists, and quite different from what a name like "labels" suggests.

Also new: a `conversationAdded` conversation callback, an `outgoingFileTransferEvent` transfer
callback, and a second `startFeedConversation` overload taking `(accountId, profile,
inviteAllContacts)` — the 1-argument form that 507 exports is still there, so **feeds do not need
this bump** (see `plan_feeds.md`); the overload only adds creating a feed with a profile and
inviting current *and future* contacts without enrolling them until they subscribe.

### It costs: five call sites that break, and regenerated bindings

Seven symbols disappear, and jami-kmp calls five of them:

| Gone in 509 | Replacement | jami-kmp calls it |
|---|---|---|
| `addExposedService` | `addSharedService` | **yes** |
| `getExposedServices` | `getSharedServices` | **yes** |
| `removeExposedService` | `removeSharedService` | **yes** |
| `updateExposedService` | `updateSharedService` | **yes** |
| `Callback_onConferenceInfosUpdated` | `Callback_conferenceInfosUpdated` | **yes** (the `on` prefix is dropped) |
| `startFeedConversation` (1-arg symbol) | two SWIG overloads | not yet |

This confirms the long-standing note that `ExposedService` became `SharedService`: it is now
measured rather than expected. The rename is mechanical, but it is a *rename*, so nothing warns —
the app links and then aborts at startup.

**The bindings must be regenerated** regardless of the renames, because 743 ≠ 712 and the pairing
is checked by count. Everything in "What the newer daemon requires" below still applies, including
the `swarmLoaded` fifth-argument change.

### Reading of it

This is a real piece of work, not a drop-in: regenerate 743 bindings, fix five call sites, re-verify
the pairing, and re-test calls on hardware — against a verification queue that is already deferred.
It buys exactly one blocked feature (contact lists) plus two callbacks. So it is worth doing
deliberately, and worth **not** coupling to feature work that does not need it.

## Why this document exists

Not to be confused with `plan_daemon_stability_sync.md` (2026-09-06), which is about *how* this
client drives the daemon it already has — callback ordering, load gating, sync health. This
document is only about moving to a newer daemon generation: which APIs changed and what the bump
costs.


jami-kmp is pinned to a daemon generation from around 2026-08. The reference client has moved
past it and now calls APIs that do not exist in our bindings. Three of those gaps are additive
and cost nothing; two force code changes, and one of them is a hard compile break. This records
which is which so the bump is not re-derived from scratch.

---

## How the daemon reaches jami-kmp

There is no daemon build in this repo. The pipeline is manual and in two halves that are
**tracked differently** — which is the main hazard:

| Artifact | Location | Tracked |
|---|---|---|
| `libjami-core-jni.so`, `libc++_shared.so` | `android-app/src/androidMain/jniLibs/<abi>/` | **No** — `.gitignore:7` |
| SWIG Java bindings (24 files, incl. `JamiService.java`, `ConversationCallback.java`) | `shared/src/androidMain/java/net/jami/daemon/` | **Yes** — committed |

`../pipe_so_files.sh` builds the daemon through `jami-client-android`'s Gradle (which runs SWIG as
part of its own build) and copies the resulting `.so` here. The Java bindings were copied by hand
at some point and committed.

In `jami-client-android` those same bindings are gitignored and regenerated on every build
(`jami-android/.gitignore:33`), so they cannot drift there. **jami-kmp is the only place where the
bindings can go stale against the `.so`**, and that mismatch is invisible to the compiler: it
surfaces as `UnsatisfiedLinkError` at runtime, on whichever code path first touches a missing
symbol.

### This drift is already real (pre-existing, 2026-11-20)

| ABI | `.so` date | Has `addExposedService`? |
|---|---|---|
| `arm64-v8a` | 2026-08-14 | yes — matches the committed bindings |
| `x86_64` | 2026-02-24 | **no** |

The committed bindings declare `addExposedService`, so the peer/exposed-services path throws
`UnsatisfiedLinkError` on an x86_64 emulator. Device builds (arm64) are consistent. Treat an
x86_64 emulator result as untrustworthy until its `.so` is refreshed, or drop the folder —
`pipe_so_files.sh` already suggests removing it.

---

## What the newer daemon requires

### 1. `swarmLoaded` gained a fifth parameter — the hard break

```
bindings today:  swarmLoaded(id, accountId, conversationId, messages)
newer daemon:    swarmLoaded(id, accountId, conversationId, messages, permissions: StringVect)
```

`DaemonBridge.android.kt` overrides the four-argument form. After the bump that `override`
overrides nothing and Kotlin fails the compile — the good failure mode, loud rather than silent.

**This is also where conversation permissions arrive.** The newer daemon has two channels:
`getConversationPermissions(accountId, conversationId)` (pull) and this fifth argument (push, on
every history load). The reference applies the pushed set directly —
`AccountService.swarmLoadedNow` → `conversation.setPermissions(permissions)`
(`libjamiclient/.../AccountService.kt:1714`).

`Conversation.setPermissions` already exists here and is already consumed by the UI, so wiring the
push channel is one line inside the forced signature fix. See
[conversation permissions](#conversation-permissions-follow-up) below.

### 1a. `onConferenceInfosUpdated` → `conferenceInfosUpdated` — a second forced rename

**Added 2026-11-20 after generating the real bindings.** This document originally claimed
`swarmLoaded` was the *only* signature change. It is not: `Callback::onConferenceInfosUpdated`
(2 args) is **removed** and replaced by `conferenceInfosUpdated` with the same two arguments.
jami-kmp overrides the old name (`DaemonBridge.android.kt:1084`), so this too fails the compile
after the bump. Predicting from the reference client's call sites missed it because the reference
had already been updated to the new name, so the symbol simply never appeared in the diff of
"what they call that we do not".

### 2. `ExposedService` → `SharedService` — a pure rename

Four methods, identical shapes, new spelling:

| Ours | Newer daemon |
|---|---|
| `addExposedService(accountId, StringMap)` | `addSharedService` |
| `updateExposedService(accountId, StringMap)` | `updateSharedService` |
| `removeExposedService(accountId, serviceId)` | `removeSharedService` |
| `getExposedServices(accountId)` | `getSharedServices` |

Four one-word edits in `DaemonBridge.android.kt` (~lines 352-361), plus the iOS wrapper
equivalents. Direction confirmed: the pinned daemon submodule
(`jami-client-android/daemon` @ `354abca11`, 2026-08-12) still declares the `Exposed` spelling in
`src/jami/networkservice_interface.h`, and the newer client calls only the `Shared` form.

### 3. Seven new callbacks — additive, no action needed

`collaborativeAttachmentAdded`, `collaborativeAwarenessChanged`, `collaborativeDocumentRemoved`,
`collaborativeDocumentRenamed`, `collaborativeDocumentUpdate`, `collaborativeParticipantLeft`,
`contactMetadataChanged`.

SWIG director classes carry **concrete no-op bodies**, not abstract methods, so jami-kmp's
`object : ConversationCallback()` subclasses keep compiling and simply ignore new signals. Nothing
breaks by not implementing them; they are the entry points for collaborative documents and contact
labels when those are wanted.

### 4. Additive pull-side APIs — no action needed

Nothing jami-kmp calls disappears except the four renamed above. Checked specifically because they
looked like renames and are not — the reference calls **both** members of each pair, side by side:

| Old (we use) | New (also exists) | Evidence |
|---|---|---|
| `connectivityChanged()` | `networkInterfaceChanged()` | `HardwareService.kt:122` and `:127` |
| `getKnownRingDevices(accountId)` | `getDeviceList(accountId)` (richer, returns detail maps) | `AccountService.kt:854` and `:842` |

New and unused by us: the `collaborative*` family (15 calls), `setContactMetadata` /
`getContactMetadata`, `startFeedConversation`, `getConversationPermissions`,
`getConversationPreferences` additions.

**Verified against generated bindings, 2026-11-20.** `swig 4.2.0` was run over
`origin/master` (`4117f880c`, 2026-10-14, 263 commits past our pin) in a throwaway worktree —
`make-swig.sh` needs no C++ build — and the output diffed against the committed bindings. The
real numbers, replacing the earlier estimates from call sites:

| | |
|---|---|
| `JamiService` methods | 253 → 278 (29 added, 4 removed) |
| Methods removed | exactly the four `ExposedService` ones |
| Callback signature changes | `swarmLoaded` 4 → 5 args |
| Callbacks renamed | `onConferenceInfosUpdated` → `conferenceInfosUpdated` |
| Callbacks added | 10 (6 collaborative + `collaborativeDocumentReplicated`, `contactMetadataChanged`, `accountMetadataChanged`, `BlobMap::clear`) |
| New binding class | `BlobMap.java` (24 → 25 files) |

So jami-kmp has **three** forced changes, not two: `swarmLoaded`, `conferenceInfosUpdated`, and
the four renamed service calls. Everything else is additive.

---

## Platform work that comes with any bump

- **iOS** — `JamiBridgeWrapper` must be rebuilt on a Mac (`doc/apple-bridge-rebuild.md`), and
  `scripts/make_device_links.py` re-run: when the daemon submodule moves its dependency set
  changes, so `lib/` and the `OTHER_LDFLAGS` in `project.pbxproj` go stale. That fails at **link**
  time, never compile time. `build-jamibridge.sh` overwrites tracked `.a` files — commit unrelated
  work first.
- **macOS** — already does not compile (~95 errors); a bump neither helps nor worsens it.
- **Desktop / Web** — no-op and REST stubs; the bridge methods only need the new signatures to
  keep overriding, which for an additive change means nothing at all.

### iOS bump to `4117f880c`, as done (2026-11-24)

What the Android-side findings above did not cover:

- **`yffi` was already there.** `jami-client-ios` pinned daemon `bff4656` (2026-09), which already
  had the Y-CRDT package, and its contrib had built `libyrs.a` for device and simulator. The
  recipe has an iOS branch (`aarch64-apple-ios`, `aarch64-apple-ios-sim`, `x86_64-apple-ios`);
  those Rust targets must be installed.
- **Daemon branch:** `jami-client-ios/daemon` on local branch `ios-kmp-4117` = `4117f880c` plus
  the local nettle `install-here` fix (`9b5c99963`). It conflicts with upstream's new
  `CCPIC="$(PIC)"` configure line, so it is re-applied by hand on every bump. Upstream
  `jami-client-ios` itself pins `8e1637a66`, an ancestor of `4117f880c` with the same contrib
  versions and the same permission APIs.
- **`compile-ios.sh` deletes `DEPS/` and `xcframework/` before it builds**, and jami-kmp's
  `lib/` and `lib-sim/` links point into them. Clone them first (`cp -cR`, near-free on APFS).
  It also wipes `DEPS/` on every run, so build all slices in one run (`--platform=all`) rather
  than one run per platform. The previous build was Debug; this one is too.
- **Contrib rebuilds only what changed version** (new tarball, so a fresh unpack and rebuild):
  ffmpeg 6.1.3 → 9.0.2, opendht 4.3.1 → 4.4.99, libgit2 1.8 → 1.9.7, dhtnet, pjproject and
  webrtc-audio-processing. Recipes that changed without a version bump (gmp URL, gnutls
  `--enable-dtls-srtp-support`, harfbuzz, nettle) are not rebuilt; none mattered — the existing
  iOS `libgnutls.a` already exports the `gnutls_srtp_*` functions.
- **The wrapper compiles against a copy of the libjami headers** in
  `shared/src/nativeInterop/cinterop/headers/`. Refresh the changed ones from the daemon's
  `src/jami/` (six files this time; `networkservice_interface.h` stays out, the wrapper does not
  use it).
- **The wrapper has its own forced changes:** `CallSignal::OnConferenceInfosUpdated` →
  `ConferenceInfosUpdated`, and the `SwarmLoaded` handler takes the permission vector (delegate
  `onMessagesLoaded:…:permissions:`). `getConversationPermissions:conversationId:` was added, so
  `DaemonBridge.ios.kt` now carries both permission channels. The header is `NS_ASSUME_NONNULL`,
  so Kotlin sees `permissions` as non-null `List<*>`.
- **Result:** 48 device / 47 arm64-simulator libraries (no `libvpx`, by design), the same set as
  before, so `make_device_links.py --check` reported no drift and `OTHER_LDFLAGS` were unchanged.
  The wrapper archives went from 1223 to 1306 methods; the iOS stages compiled cleanly against the
  ffmpeg 9 headers, and the macOS stage failed as it always does.

### iOS back to `8e1637a66`, clean Release build (2026-11-26)

The 4117 build broke calls. On two simulators (CallKit bypassed, since the simulator's CallKit
ends outgoing calls itself) the caller sent its INVITE over the SIP channel, the callee's daemon
opened the channel and never processed the INVITE, and the caller got 408 after 32 s. TestFlight
build 52 (still on the September daemon `bff4656`) calls to and from Android on a device; 53 and
54 (4117) were never checked. Android saw the same symptom with its locally built library and
fixed it by taking the official one (`fcace87a`).

- **Revision:** `8e1637a66`, the one upstream `jami-client-ios` pins and ships, and the API
  level of the official Android library (it lacks the metadata calls and
  `startFeedConversation` that `fcace87a` removed). Daemon branch `ios-kmp-8e16` = `8e1637a66` +
  the nettle fix (`f3ad801b2`).
- **Clean:** `daemon/contrib/native-*-iPhone*`, the contrib prefixes `daemon/contrib/{arm64,
  x86_64}-iPhone*` and `daemon/build-ios-*` were deleted first, so every contrib package was
  rebuilt in one session with Xcode 26.4.1. The 4117 build had reused 23 archives from September.
- **Release:** `./compile-ios.sh --platform=all --release` (`gas-preprocessor.pl` from
  `daemon/extras/tools/build/bin` on `PATH`).
- **Wrapper:** headers refreshed from `8e1637a66` (the exact reverse of the 4117 header diff) and
  `ConferenceInfosUpdated` → `OnConferenceInfosUpdated` again. `SwarmLoaded`'s permission vector
  and `getConversationPermissions` exist at this revision, so nothing else changes. 1306 methods.
- Same library set (48 / 47), no drift.

---

## Host prerequisites, as actually found (2026-11-21)

The build is driven entirely by Gradle — `app/build.gradle.kts` passes `-DBUILD_CONTRIB=ON`, so
the daemon's CMake builds contrib as well. There is no separate contrib step to run by hand.

| Need | Where it comes from | Status on this host |
|---|---|---|
| NDK `30.0.16248370` | `app/build.gradle.kts: ndkVersion` | `~/Android/Sdk/ndk/` — present |
| cmake `4.1.2` | `externalNativeBuild { cmake { version } }` | `~/Android/Sdk/cmake/4.1.2` — present (the *system* cmake is 3.22.1 and is not what Gradle uses) |
| swig ≥ 4.0 | `bin/jni/make-swig.sh` | 4.2.0 — present |
| ninja | SDK or system | system 1.10.1; note `~/Android/Sdk/cmake/4.1.2/bin` ships no ninja of its own |
| disk | contrib + NDK | needs well over 12 GB free; ~21 GB is reclaimable from stale `~/.gradle/caches/<version>` dirs, `build-cache-1` and `jars-9`, none of which force a re-download (`modules-2` does — keep it) |

**The daemon submodule carries a local patch that a checkout silently drops.**
`contrib/src/main.mak` has `CMAKE_INTERPROCEDURAL_OPTIMIZATION` flipped to `OFF` at the Android
`CMAKE` definition (line ~423) — an LTO workaround for this host. Stash it, check out, pop it:

```bash
cd jami-client-android/daemon
git stash push -m "local LTO-off build patch" contrib/src/main.mak
git checkout <new-rev>
git stash pop
```

There is a *second* `INTERPROCEDURAL_OPTIMIZATION=ON` further down (line ~436). It is not a
missed patch site: it sits in the non-Android branch of the makefile and is gated by
`ifdef ENABLE_LTO`, so it has no effect here.

### A new contrib dependency will not build itself — and Rust is now one

Two failures, both avoidable, before the first successful native build:

**1. `yrs` (Y-CRDT) needs a Rust toolchain.** The collaborative-document work added
`contrib/src/yffi`, a Rust package, and `CMakeLists.txt` declares
`pkg_search_module (yrs REQUIRED ...)` with **no option to disable it**. There is also no cheaper
pin to hide behind: the collab commits merged *after* our old pin (despite earlier author dates),
and `getConversationPermissions` (`622a3f5ce`, 2026-10-05) came later still — so **any** revision
with conversation permissions also requires Rust. Install it without touching the shell profile;
the recipe falls back to `$HOME/.cargo/bin/cargo` on its own:

```bash
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh -s -- -y --no-modify-path --profile minimal
~/.cargo/bin/rustup target add aarch64-linux-android
```

**2. The Gradle run does not build contrib.** `BUILD_CONTRIB=ON` registers a *build-time* target,
but `pkg_search_module(... REQUIRED)` runs at CMake **configure** time — so a contrib package that
does not exist yet fails configure before contrib is ever built, in about ten seconds, with
`None of the required '<pkg>' found`. The August build only worked because contrib was already
complete. Any bump that introduces a dependency therefore needs the new package built by hand
first:

```bash
cd jami-client-android/daemon/contrib/build-aarch64-linux-android
PATH="$HOME/.cargo/bin:$PATH" make .yffi      # one stamp target per package
```

Everything else in the August contrib tree stayed valid across a 263-commit jump — opendht,
dhtnet, libgit2, ffmpeg, pjproject and the rest all resolved untouched — so only the genuinely
new package needs building, not the whole tree.

Build and copy (arm64 only, as `pipe_so_files.sh` does):

```bash
cd jami-client-android/jami-android
./gradlew assembleNoPushDebug -Parchs=arm64-v8a
cp app/build/intermediates/merged_jni_libs/noPushDebug/*/out/arm64-v8a/*.so \
   ../../jami-kmp/android-app/src/androidMain/jniLibs/arm64-v8a/
```

## Checklist for the bump

1. Bump `jami-client-android/daemon` to the revision that actually has the wanted APIs, and
   confirm with `grep -rl "<apiName>" daemon/src/jami/*.h` before building — the client's HEAD is
   ahead of its own submodule, so its code is not proof the pinned daemon has the call.
2. Build via `pipe_so_files.sh` and copy the `.so` for **every** ABI being shipped, not just
   arm64 (see the drift table above).
3. Copy the regenerated bindings from
   `jami-client-android/jami-android/libjamiclient/src/main/java/net/jami/daemon/` into
   `shared/src/androidMain/java/net/jami/daemon/` and commit them in the same commit as the `.so`
   refresh, so the pair cannot separate.
4. Fix the `swarmLoaded` override (forced) and wire the pushed permission set. **Already done** at
   the API level in the tree — see "Conversation permissions follow-up" below.
5. Rename the four `ExposedService` calls. **Not yet needed:** the committed bindings are still at
   the `ExposedService` API level; this only bites on a bump past it.
6. Rebuild the Apple wrapper on a Mac and relink.
7. Verify a daemon symbol actually resolves at runtime, not just that it compiles —
   `strings libjami-core-jni.so | grep <apiName>` catches a stale `.so` before a device does.

---

## Conversation permissions follow-up — done, both channels live

**Closed. All three edits below are in the tree** (verified by reading the sources on 2026-12-08;
live on Android since 2026-11-26). `Conversation.permissionsFlow` still reads an unreported
permission set as *permissive*, deliberately unlike the reference client, so an older library
degrades to "everything allowed" rather than locking the UI.

1. ~~`DaemonBridge.android.kt`~~ — `getConversationPermissions` returns
   `JamiService.getConversationPermissions(accountId, conversationId).toList()`
   (`DaemonBridge.android.kt:499`).
2. ~~`DaemonBridge.ios.kt`~~ — the same against the rebuilt wrapper
   (`appleMain/.../DaemonBridge:527`).
3. ~~The forced `swarmLoaded` fix~~ — the five-argument override passes the permission vector to
   `callbacks.onSwarmLoaded` (`DaemonBridge.android.kt:1254`), so the push channel runs alongside
   the pull one.

The permission model, enforcement and UI gating themselves landed in `8f0f8a5`. One consequence
worth knowing before debugging a "missing button": a denied `Call` permission silently hides the
call buttons.

`ConversationFacade.refreshConversationPermissions` already covers the pull side at the four
points the reference uses (swarm indexed, smartlist pass, conversation ready, member event).
