# Plan — port the Jami plugin system (daemon-audit F3)

**Status:** not started. Written 2026-10-28, when `daemon-api-surface-audit.md` F3 became the
largest remaining item in the mini-plans after the contacts and security plans were worked down.

The audit entry is three lines long and says "Plugin System Not Ported — Major Gap, 19 daemon
functions, untouched". That is accurate but not plannable, so this file establishes what the surface
actually is, what the reference client built on it, and what the open questions are. It is a plan
for one feature, not a finding.

---

## Why this is the next big thing, and the one caveat

Every other open finding is a settings row or a small capability. This is a subsystem: an install
format, a file-management story, per-account and per-conversation state, and two different kinds of
handler. `CLAUDE.md` lists it under Known Gaps as "Chat plugins — Jami plugin system not ported to
KMP. Menu item shows a 'not yet supported' snackbar", which is today's entire implementation
(`ChatScreen.kt:836`).

**The caveat to settle before any code:** this is a desktop-first feature in the reference clients,
and nothing has established that users want it on mobile. Plugins are `.jpl` bundles the user
obtains and installs by hand; on Android that means a file picker and a copy into app storage, and
on iOS it means the Files app and an app-group container. A deliberate decision that mobile wants
this at all should precede the work — otherwise it is a large build for a feature the primary
platforms may not surface. Raise it before Phase 1.

---

## The actual API surface

The audit's "19 functions" undercounts, and the functions are not all the same kind of thing. All of
the following are present in the SWIG bindings (`shared/src/androidMain/java/net/jami/daemon/JamiService.java`)
and **none** is declared in `DaemonBridgeApi` — a grep for "plugin" in `DaemonBridge.kt` returns
zero. So every one of them needs a bridge method plus six platform actuals.

**Plugin lifecycle (8).** `installPlugin` → Int, `uninstallPlugin` → Int, `loadPlugin` → Boolean,
`unloadPlugin` → Boolean, `getInstalledPlugins` → StringVect, `getLoadedPlugins` → StringVect,
`getPluginsEnabled` → Boolean, `setPluginsEnabled`.

**Plugin preferences (4).** `getPluginDetails` → StringMap, `getPluginPreferences` → VectMap,
`getPluginPreferencesValues` → StringMap, `setPluginPreference` → Boolean,
`resetPluginPreferencesValues` → Boolean. (Five, counting the reset.)

**Handlers — the part the audit misses entirely (8).** `getChatHandlers`, `getChatHandlerDetails`,
`getChatHandlerStatus`, `toggleChatHandler`, and the four `CallMediaHandler` equivalents. These are
what a loaded plugin actually *exposes*, and they are per-account and per-conversation, not global.
The reference client's per-conversation UI (`PluginHandlersListFragment.kt:68`) calls
`toggleChatHandler(handlerId, accountId, conversationId.removePrefix("swarm:"), enabled)` — note the
`swarm:` prefix strip, which is the kind of detail that will not be guessed.

**Audio plugins are a different thing with a colliding name.** `getAudioPluginList`,
`setAudioPlugin` and `getCurrentAudioOutputPlugin` are ALSA/PulseAudio device plumbing, nothing to
do with `.jpl` extensions. They belong with audio device selection, which
`daemon-api-surface-audit.md` F1 already closed as not applicable to mobile. **Do not pull them into
this work** on the strength of the shared word "plugin".

---

## What the reference client built

The reference calls them **extensions**, not plugins, and splits the UI three ways
(`jami-client-android/jami-android/app/src/main/java/cx/ring/`):

| Reference file | Role |
|---|---|
| `settings/extensionssettings/ExtensionListSettingsFragment.kt` | the installed-extension list, global on/off |
| `settings/extensionssettings/ExtensionSettingsFragment.kt` | one extension's preferences |
| `extensions/ExtensionUtils.kt` | reads `getInstalledPlugins()` and maps paths to details |
| `fragments/PluginHandlersListFragment.kt` | per-conversation chat-handler toggles |
| `settings/SettingsFragment.kt` | the global "enable extensions" switch |

Naming decision to make early: follow the reference's user-facing "extensions" wording, or the
daemon's "plugin"? The daemon API says plugin, the reference UI says extension. Picking one and
documenting it in `CLAUDE.md` avoids a half-and-half vocabulary. Recommendation: **"extensions" in
UI strings, "plugin" in code that touches the daemon**, matching the reference.

---

## Phases

### Phase 1 — bridge and service layer, no UI

Add all 20 declarations to `DaemonBridgeApi` and implement the Android and iOS actuals; macOS,
desktop and JS take the usual stubs. Then a `PluginService` in `commonMain` holding the installed
list, loaded set, the global enabled flag, and a `StateFlow` the UI can bind to, in the shape of the
existing services.

Two things to verify rather than assume:

- **`installPlugin`/`uninstallPlugin` return `Int`, not `Boolean`.** Find the daemon's meaning for
  the non-zero values before mapping them to a UI message. Guessing a result code is exactly what
  made `reference_name_registration_codes` worth writing down.
- **Apple wrapper coverage.** `JamiBridgeWrapper.h` is the gate for iOS and macOS, and it has
  already blocked `connectivityChanged` and `setDefaultModerator`. Check whether the plugin and
  handler entry points are in the rebuilt 1096-method wrapper **before** planning the iOS half; if
  they are missing, that is a Mac-only `build-jamibridge.sh` rebuild that overwrites tracked
  binaries, and it should be batched with the other missing passthroughs rather than done alone.

### Phase 2 — install and file management

`installPlugin` takes a path to a `.jpl` on local storage, so this phase is mostly platform file
work, not daemon work: a picker, a copy into app-private storage, and `getInstalledPlugins()`
returning paths that must stay valid across app updates. `FilePickerEffect` already exists and is
used by the TLS certificate rows, so there is a pattern to follow.

Decide here what happens on uninstall of a plugin whose files the user has since deleted, and
whether an install is allowed while a call is active.

### Phase 3 — settings UI

An extensions list screen and a per-extension preferences screen, plus the global toggle. The
preferences are daemon-described (`getPluginPreferences` returns a `VectMap` of
key/type/label/value), so the screen is a **dynamic form built from daemon metadata**, not a
hand-written settings page. That is the one genuinely novel piece of UI in this plan: everything
else in the app renders a known, typed state. Expect the preference types to be undocumented and to
need reading off the reference's renderer.

### Phase 4 — handlers

The global list is useless on its own: a plugin does nothing until a handler is toggled on for a
conversation. Wire `getChatHandlers`/`toggleChatHandler` per conversation, replacing the
`ChatScreen.kt:836` snackbar, and `getCallMediaHandlers`/`toggleCallMediaHandler` for calls. Keep the
`swarm:` prefix strip the reference does.

### Phase 5 — iOS

Treat as a separate pass, not an afterthought. Everything written on a Linux host for Apple targets
in this project has needed fixing on first Mac build — push notifications took five fixes, the
certificate slice yielded five bugs on its first simulator run. The file-management half (Phase 2)
is where iOS will diverge most, because there is no equivalent of an Android file picker writing
into app-private storage.

---

## What this plan deliberately does not do

- It does not touch the audio-plugin functions. See above.
- It does not assume the audit's function count or categories. They were read off the interface
  headers, and `doc/mini-plans/README.md` carries a standing caveat that the header set is not the
  binding set — in this case the bindings turned out to be *more* complete than the audit implied
  (the handler API is there and unmentioned), which is the opposite of the usual direction.
- It sets no estimate. Phase 3's dynamic preference form and Phase 2's per-platform file story are
  both unknown-shaped until the daemon metadata is inspected, and a number invented now would only
  be quoted back later.

---

## iOS spike — bundled extensions (2026-12-13)

**Question:** can iOS have Jami extensions at all? A downloaded `.jpl` cannot work there: the
device runs only code signed with the app, so the daemon's `dlopen` of an unpacked `.dylib`
fails, even under TestFlight. The alternative tested here is extensions **built into the app**.

**Result: it works on the arm64 simulator.** Everything lives outside jami-kmp and outside the
app's daemon:

- Worktree `~/Projects/jami-daemon-ios-plugins` at `f3ad801b2`, the commit the app uses, which
  is detached. Build products are in its `spike/` folder.
- The existing simulator contrib (`jami-client-ios/daemon/contrib/arm64-iPhoneSimulator`) is
  reused read-only. Only minizip-ng 4.0.7 is added, from contrib's own tarball. The daemon
  needs it on Apple for `JAMI_PLUGIN=ON`. It was built with zlib and iconv only (no
  bzip2/lzma/zstd/crypto) into `spike/prefix-sim`.
- The daemon configures and builds with `-DJAMI_PLUGIN=ON`. It also needs
  `-I<prefix>/include`, because the code includes `<minizip/mz.h>`. The static
  `libjami-core.a` grows from 21.1 to 22.2 MB, plus 0.13 MB of minizip. The test program also
  needed `-lbz2`, which the app's link line does not have yet.
- AutoAnswer (jami-plugins `master`, only `AutoAnswer/` and `lib/` fetched) compiles for the
  simulator with plain `clang++`. It needs `-DMSGPACK_NO_BOOST`, and links contrib's
  yaml-cpp. The binary is **105 KB**.
- A C++ test program (`doc/patches/ios-extension-spike-main.cpp`), run with `simctl spawn`,
  shows:
  - `setPluginsEnabled(true)` and `loadPlugin(<folder>)`: true, with no `.jpl` and no install
    step. Only the certificate is missing, which leaves `author` empty.
  - `getLoadedPlugins`: lists the folder. `getChatHandlers`: "Bot", with icon and data path.
  - `setPluginPreference`: true. `unloadPlugin`: true.
  - A second process on the same data folder: the daemon reloads the plugin at start by itself.

**App Store layout.** Code must be a `.framework` in `App.app/Frameworks`, but the daemon only
looks for `<root>/lib<id>.dylib`. The patch `doc/patches/daemon-ios-bundled-extensions.patch`
(iOS only, 25 lines) changes two places:
- `getPluginDetails`: if the dylib is missing, the daemon uses
  `<root>/../../Frameworks/<id>.framework/<id>`.
- `getRootPathFromSoPath`: maps such a framework back to `App.app/JamiExtensions/<id>`.
  Without this, the plugin looked for its data next to its code.

With the patch, the layout below loads, and the data, icon and settings paths point to
`JamiExtensions/AutoAnswer/data`. The framework was signed ad hoc.
```
App.app/Frameworks/AutoAnswer.framework/{AutoAnswer, Info.plist}
App.app/JamiExtensions/AutoAnswer/{manifest.json, data/}
```

**Not shown by the spike:**
- A device run, where code signing is really enforced. The framework layout is the standard
  one for signed code, but it has not been run.
- App Store validation of an app with such frameworks.
- The bot actually answering a message, which needs two accounts.
- Account-level settings. `getPluginPreferencesValues(root, "")` was empty, and AutoAnswer's
  settings are all per account.
- Restarting the daemon inside one process (`fini` then `init`) hung. Apps never do that, so
  the restart was checked with two processes instead.

**What app integration needs** (not started):
1. A real daemon build with plugins for all three slices: minizip into contrib, or
   `--disable-plugin` dropped for minizip only. Then `-DJAMI_PLUGIN=ON` plus the patch, and
   `-lminizip -lbz2` in `OTHER_LDFLAGS`.
2. The plugin functions in `JamiBridgeWrapper` (none there today), which means rebuilding the
   tracked `.a` files. Then the Kotlin bridge.
3. In Xcode: build each bundled extension as a framework target (embed and sign), and copy
   its manifest and data to `JamiExtensions/`.
4. At first start the app calls `loadPlugin` for each bundled folder. There is no install
   from file on iOS.

## iOS integration (branch `ios-extensions`, 2026-12-13)

Bundled AutoAnswer ships in the iOS app. What is where:

- **Daemon.** Built with `JAMI_PLUGIN=ON` plus the three-file patch in
  `doc/patches/daemon-ios-bundled-extensions.patch`, in a separate worktree
  (`~/Projects/jami-daemon-ios-plugins`, detached at `f3ad801b2`, the jami-client-ios pin) with
  `scripts/compile_ios_daemon_extensions.sh` run from its `ios-top/` folder
  (`DAEMON_DIR=<worktree> ... --platform=all --release`). jami-client-ios is untouched.
- **Linking.** `lib/` and `lib-sim/` point into that worktree:
  `JAMI_XCFRAMEWORK=<worktree>/ios-top/xcframework python3 scripts/make_sim_links.py` and
  `JAMI_DEPS_LIB=<worktree>/ios-top/DEPS/arm64-iPhoneOS/lib python3 scripts/make_device_links.py`.
  The app links `-lminizip` (all three `OTHER_LDFLAGS` lists), so **relinking to a plain
  jami-client-ios daemon now fails at link time** (no `libminizip.a`). Remove `-lminizip` too if
  you go back.
- **Extension code.** `scripts/build_ios_extensions.sh` builds AutoAnswer at jami-plugins
  `121c93a8` into `ios-app/extensions/frameworks/{iphoneos,iphonesimulator}/AutoAnswer.framework`
  and copies its manifest and data to `ios-app/extensions/AutoAnswer/`. Both are committed
  (~1.2 MB), like the wrapper archives.
- **Embedding.** The iosApp build phase "Embed Jami extensions" copies the platform's frameworks
  into `Frameworks/`, the data into `JamiExtensions/`, and signs each framework.
- **App.** `ExtensionsService` (common) + `IOSBundledExtensions` list the bundle's extensions;
  `start()` moves a loaded bundle path to the current container path after an update (the app
  container path changes on reinstall). UI: Settings → Extensions (master switch, list, details
  with general and per-account preferences), chat input menu → "Chat extensions" sheet. Shown
  only when the daemon supports plugins (`DaemonBridgeApi.supportsExtensions`; Android: true,
  untested on hardware).

Verified on two simulators (iPhone 17 "Alice", iPhone Air "Bob"): extension listed, loaded,
account preferences shown and saved, bot switched on for one chat, Alice's "Hi" answered by Bob's
bot, a changed answer used at once, everything survives a relaunch. Not verified: a device run and
App Store processing of an embedded third-party framework.
