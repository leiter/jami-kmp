# Jami KMP — Development Guide

## Objective

Build a full-featured, cross-platform Jami client in **Kotlin Multiplatform + Compose Multiplatform**. The primary targets are **Android and iOS**. Desktop (JVM) and macOS are secondary — if a platform hits a hard architectural wall (daemon bridge, platform API, toolchain), it may be deprioritised or dropped rather than blocking mobile progress. **Web/JS was dropped on 2026-12-28** (see below); that rule has been exercised once and holds.

---

## Ground Rules

- **All implementation happens in `jami-kmp`.** Other repos are read-only references.
- **Mobile first.** Android is the primary development platform; iOS is the close second. All features must work correctly on both before other platforms are considered.
- When implementing any feature, account for all related concerns up front — do not ship partial features (see "Feature Completeness" below).
- **On a machine short of RAM (e.g. the 8 GB Mac), don't overwhelm it.** Check first (`sysctl hw.memsize` / `free -g`); with ample RAM this rule does not apply. One heavy build at a time: never several Gradle invocations side by side, and don't pack many compile targets (Android + Desktop + JS + iOS …) into one `./gradlew` call. Run them in sequence instead — three at once died with `OutOfMemoryError: GC overhead limit exceeded` (2026-12-11). Before a build, close resource-hungry processes that aren't needed: emulators, simulators, other projects' Gradle daemons. After building, stop Gradle (`./gradlew --stop`) and any simulator or emulator you started.

---

## Platform Priority

| Priority | Platform | Status |
|----------|----------|--------|
| 1 | Android | Primary — always working |
| 2 | iOS | Primary — must work |
| 3 | Desktop (JVM) | Secondary — best effort |
| 4 | macOS | Secondary — best effort |
| — | ~~Web/JS~~ | **Dropped 2026-12-28.** The target, `shared/src/jsMain`, `web-app/` and the REST-bridge spec are gone; `git log` keeps them. It never had a working daemon bridge and had stopped compiling (107 errors). Reviving it means a REST bridge server first. |

If a non-mobile platform requires disproportionate effort or hits a structural wall (e.g. daemon bridge cannot be realised), document the blocker and move on rather than compromising mobile quality.

---

## Reference Projects

`libjamiclient` is the **primary reference** for shared/domain logic. Service interfaces, models, business rules, and data flow in `shared/` should be guided by it — it embodies years of edge-case handling that should not be reinvented. That said, `libjamiclient` is Java/Android-centric; diverge from it freely when a pattern does not translate cleanly to KMP, when a Kotlin-idiomatic approach is clearly better, or when a Java/Android API has no multiplatform equivalent. The goal is **behavioural parity**, not structural mirroring.

`jami-android-client` is the **UI/UX reference**. Screens, navigation flows, interactions, and settings should be resampled to match it faithfully. Diverge when a platform constraint makes an exact match impractical, or when the KMP approach produces a clearly better result.

When in doubt about any implementation detail — logic **or** UI — read the reference source first, then apply judgement.

---

## Architecture

### Module Structure

```
jami-kmp/
├── shared/               # KMP shared module — ALL cross-platform code lives here
│   └── src/
│       ├── commonMain/kotlin/net/jami/
│       │   ├── di/           # Koin modules (JamiModule, KoinInit, ViewModelHelper)
│       │   ├── model/        # Domain data classes (Account, Call, Conversation, …)
│       │   │   ├── interaction/   # TextMessage, DataTransfer, CallHistory, …
│       │   │   └── settings/      # @Serializable settings models
│       │   ├── services/     # 36 services including ConversationFacade, SendQueueService
│       │   ├── repository/   # SettingsRepository, DraftRepository
│       │   ├── domain/       # Use cases
│       │   ├── ui/
│       │   │   ├── JamiApp.kt           # Root Compose entry point (all platforms)
│       │   │   ├── navigation/          # Screen (33 routes), JamiNavigation
│       │   │   ├── screens/             # 39 screen files
│       │   │   ├── viewmodel/           # 23 ViewModels
│       │   │   ├── components/          # Reusable components
│       │   │   │   ├── actions/         # JamiButton, JamiIconButton, JamiFilterChip
│       │   │   │   ├── content/         # JamiAvatar, JamiBadge, JamiToggle, JamiSectionTitle
│       │   │   │   ├── inputs/          # JamiSearchField, JamiMessageInput, JamiInputText
│       │   │   │   ├── navigation/      # JamiTopBar
│       │   │   │   ├── container/       # JamiScaffold
│       │   │   │   └── notification/    # JamiAlertDialog
│       │   │   └── theme/               # JamiTheme, JamiColors, JamiTypography, ThemeTokens
│       │   └── utils/        # Log, FileUtils, QRCodeUtils, HashUtils, StringUtils, …
│       ├── commonTest/       # 126 test files (ViewModel + model + service + utility tests)
│       ├── androidMain/      # JNI bridge, Android services, SharedPreferences, JNI libs
│       ├── iosMain/          # C interop bridge, Foundation/AVFoundation services
│       ├── appleMain/        # Darwin code shared by iOS and macOS (DaemonBridge, Settings, utils)
│       ├── macosMain/        # macOS AppKit services
│       ├── desktopMain/      # JVM/FFI daemon bridge, AWT/Swing helpers
├── android-app/          # Android host — thin shell, wires Koin + renders JamiApp
├── macos-app/            # macOS host — native AppKit app (Kotlin/Native), App Store packaging
├── desktop-app/          # Desktop JVM host — Compose Desktop window + entry point
```

### Key Patterns

| Concern | Approach |
|---------|----------|
| DI | Koin 4.1 — `jamiModule` (common) + `platformModule` (expect/actual) |
| State | `StateFlow` / `SharedFlow` + Kotlin coroutines (no RxJava, no LiveData) |
| Navigation | Jetpack Navigation Compose — type-safe `Screen` sealed class, 3 graphs: Loading / Onboarding / Main |
| UI | Material 3 with `JamiTheme` composition locals (colors, typography, tokens) |
| Database | SQLDelight 2.0 — platform-specific `DatabaseDriverFactory` |
| Testing | `runTest` + `advanceUntilIdle` + stub implementations in `TestFixtures.kt`. `:shared:testDebugUnitTest` re-runs the common tests against the Android actuals; classes needing a real `Context` are excluded there by name and re-run by Robolectric subclasses in `src/androidUnitTest/.../robolectric/` — keep the two lists in step |

### Key Tech Versions

- Kotlin 2.2.21 · Compose Multiplatform 1.9.3 · Koin 4.1.0
- Navigation Compose 2.9.1 · SQLDelight 2.0.2 · Coroutines 1.10.1
- Android Gradle Plugin 8.7.3 · Gradle 9.9.4
- Android min/compile/target SDK: **26** / 36 / 36 · JVM target 17
  - The floor is set by the daemon, not by our code. `libjami-core-jni.so` needs
    `libaaudio.so`, which arrived in API 26, so on API 24–25 the app installs, starts
    and never gets a daemon. Raised from 24 on 2026-12-28 after measuring it on a
    Huawei BAH-L09 (Android 7.0). Our Kotlin would still run on 24.
  - That failure used to be **silent** — an endless loading spinner, the diagnosis in
    logcat only. It now reaches the screen: `AppState.DaemonFailed` carries the daemon's
    own reason to a failure screen with a retry (2026-12-29). Verified on a Pixel 2 by
    building without `libjami-core-jni.so`, which is also the state of the APK CI builds.
- **Gradle runs on JDK 21, not 17.** "JVM target 17" is the bytecode the compilers emit; it is
  not the JDK the build runs on. `ROBOLECTRIC_SDK` is 36 and Robolectric refuses to build a
  sandbox for that on anything older ("Android SDK 36 requires Java 21"). Locally this is
  invisible because `JAVA_HOME` is Android Studio's bundled JBR 21.

---

## Feature Completeness

When implementing any screen or feature, always include **all** of the following concerns — do not defer them:

- **Runtime permissions** — camera, microphone, contacts, storage, notifications; handle denied/permanently-denied states gracefully
- **Platform settings integration** — notification channels (Android), ringtone, battery optimisation exemption, background execution
- **Account & profile state** — multi-account support, active-account switching, profile updates
- **Connectivity & lifecycle** — background/foreground transitions, daemon reconnect on network change, proper coroutine scope cleanup
- **Accessibility** — content descriptions, focus order, screen-reader compatibility
- **Localisation** — all user-visible strings via `Res.string.*` (never hardcoded)
- **Error & edge-case handling** — empty states, loading states, network errors, permission denial

A feature is **done** when it behaves like its `jami-android-client` counterpart end-to-end on Android and iOS, not just visually.

---

## String Resources

All user-visible strings live in `shared/src/commonMain/composeResources/`. The file structure mirrors `jami-android-client` exactly:

| File | Contents |
|------|----------|
| `strings.xml` | General UI strings not covered by the other files |
| `strings_account.xml` | Account settings, devices, export, security |
| `strings_call.xml` | In-call UI |
| `strings_content_description.xml` | Accessibility / content descriptions |
| `strings_preferences.xml` | App preferences / settings labels and summaries |

**Rules:**
- **No `strings_kmp.xml`.** It was a legacy scratch pad and is **gone from every locale folder** (verified 2026-12-08; every `values-*/` folder holds only files from the list above). Do not reintroduce it — when adding a new string, place it in one of the five files based on category.
- **Reuse Android key names.** Check `jami-client-android/jami-android/app/src/main/res/values/` first. If the same string exists there, use the identical key. This keeps translations in sync and makes it trivial to import new locales from the Android project.
- **When there is no Android equivalent** (new KMP-only screens/features), follow the same naming conventions: `screen_title_*`, `action_*`, `pref_*`, `account_*`, etc.
- **Locale folders** (`values-de/`, `values-fr/`, …) mirror the same 5-file structure. A locale file only needs the keys it overrides; everything else falls back to `values/`.
- `values/` is the canonical default (English). A key must exist there before it can be referenced as `Res.string.key` — adding it only in a locale folder will cause a compile error.
- **Importing translations:** `python3 scripts/sync_android_strings.py <jami-client-android>` takes Android's translations for every used key whose English still matches (add-only by default; `--update`, `--new-locales`, `--dry-run`). A KMP-only key whose English equals an Android string under another name can be mapped in `scripts/android_string_aliases.txt` — review the meaning first; identical English is not identical meaning. Chinese folders are script-checked (Simplified vs Traditional) and take a right-script sibling's string when upstream's is in the wrong one.
- **Strings the system reads itself** (iOS permission prompts, Android's background-service notification) are generated from the catalogue: after changing one, or adding a locale, run `python3 scripts/generate_native_strings.py`. Never edit `*.lproj/InfoPlist.strings` or `strings_service.xml` by hand.

**Coverage, measured 2026-12-29.** 1479 canonical keys across 95 locale folders (103 since
2026-12-31, when the 8 folders only upstream had were added; `brx`, `or` and the three `en-*` hold
1–13 strings each and otherwise show English), and **no
locale is complete**. The number that matters: **488 of those keys are KMP-only** — they do not
exist in upstream's English at all, so `sync_android_strings.py` can never supply them. For the
median locale, 476 keys are missing and 337 of those are KMP-only, i.e. about 70% of the gap is
structurally out of the import's reach. German is the exception and is now effectively complete (and watched rendering on hardware,
down to the feed-leave dialog):
its 40 remaining keys are all untranslatable by nature — URLs, `cacert.pem`, the `pref_*_key`
preference keys, the default emoji, company and product names, an empty string, and two words
that are the same in German ("Feeds", "Layout"). A key with no locale entry falls back to
`values/` and renders correct English, so the gap is a polish problem, not a defect.

Do **not** close the rest by machine translation. Nobody here can review 94 languages, and wrong
wording in the call, permission and account screens is worse for a user than English that is
right. The sustainable routes are contributing the KMP-only English upstream so its translators
reach them, or standing up a translation workflow — both decisions, not tasks.

- **Escaping:** Compose unescapes only `\n`, `\t`, `\uXXXX` and `\\`. Write `'`, `"`, `@` and `?` bare; `\'`, `\"`, `\@` and `\?` render with the backslash (`StringEscapingTest`).

---

## Collaborative Editor Bundle

The collaborative-document editor is a web page (Quill + Yjs) hosted in a WebView (Android) or
WKWebView (iOS). Its source is `shared/src/collabeditor/`, copied from jami-client-android's
`app/src/collabeditor` with two edits marked `jami-kmp` (the attachment base URL, and the CSP
allowing the iOS `jami-collab:` scheme). The **built** files under
`shared/src/commonMain/composeResources/files/collab/` are **committed**, so no machine needs
node to build the app — like the iOS wrapper archives, they are a tracked generated artifact.
After changing the source: `npm test` in `shared/src/collabeditor`, then
`./gradlew :shared:buildCollabEditor`, and commit the regenerated files with the source change.
The task is deliberately not wired into the build.

---

## Continuous Integration

`.github/workflows/ci.yml` runs on every push and pull request to `main`, and on `ci/**` so a
change to the workflow can prove itself without going through `main`. One job, sequential steps:

    :shared:desktopTest              common + desktop, Compose UI tests included
    :shared:testDebugUnitTest        the common suite against the Android actuals, Robolectric
    :android-app:testStandardDebugUnitTest   the android-app module's own tests, Robolectric
    :android-app:assembleStandardDebug
    :desktop-app:assemble
    :e2e-protocol:assemble + :e2e-runner:assemble

Run the same thing locally before pushing; the tasks are the whole gate, in that order.

**It cannot see iOS or macOS.** Apple targets are host-disabled on a Linux runner, so their
absence is silence, not a pass — they are still verified only on the Mac. The APK it builds has
no `libjami-core-jni.so` (gitignored) and cannot run.

**Two environment facts the gate depends on**, both of which cost a red run to learn:

- **Xvfb with a 24-bit screen.** The desktop suite needs a display, and not only for the Compose
  UI tests: on desktop, resolving a string resource reaches Compose's density calculation, which
  asks AWT for the screen resolution and throws `HeadlessException` without one. Inside a
  ViewModel `launch` that throw is swallowed, so the symptom is an empty name or a null error
  message, not a stack trace. `xvfb-run`'s default screen is 8-bit, which Skiko will not render
  on, so the depth is explicit.
- **JDK 21**, for the reason in "Key Tech Versions" above.

A failing run emits one annotation per failing test plus a job summary, so a red run is legible
from the run page and in a pull request without downloading the artifact. Full reports are
uploaded as `test-reports` on failure.

**Tests must not assert properties of the host.** Two did, and both passed everywhere until a
runner ran them: one asserted the machine has a microphone, the other that a conversation row
has four accessibility actions when a 1:1 has five.

---

## Documentation

**`doc/README.md` says which of the 59 Markdown files describe the project as it is, and which
are history.** Read it before trusting any document that is not named in this file — several
carry dates in their filenames that say nothing about whether they are still true, and every
count written before 2026-12-11 is low, because collaborative documents landed that day.

When you write a document, give it a status line in its first three lines and add it to that
index. When you supersede one, say so at the top of the file you superseded.

---

## Known Gaps

Current gaps and their status (push delivery, macOS unverified features, iOS video verification, desktop/web bridges, …) are tracked in **`STATUS.md` → "Known Gaps"**. Read it before starting work on any of those areas.
The whole open-task list, checked against the code, is **`doc/open-tasks-2026-11-24.md`**.
Parity against the reference client, with the punch list, is **`doc/gap-analysis-2026-12.md`** —
read that rather than the older analyses one level up, which are history and wrong in two places.

Features that are written and compile but have **never been watched run on hardware** are collected
in **`doc/verification-queue.md`** — deferred on purpose, and not a coding backlog. Check it before
concluding that something is broken, and before writing a fix for something that may simply never
have been tried.

## Daemon Bridge

The `DaemonBridge` expect class is the gateway to `libjami`. `DaemonBridgeApi` declares **184
methods** (plus **79** event methods in `DaemonCallbacks`), and the Android actual calls **172
distinct `JamiService.*` entry points** — recounted 2026-12-28 after feeds, which added
`startFeedConversation` to both, taking them from 183 and 171. `DaemonBridgeApi` also carries one
property, `supportsFeedCreation`, which these counts exclude. The figures before that day, 168/72/156,
were taken on 2026-12-08, three days before collaborative documents landed and added 15 functions
and 7 callbacks — which accounts for the rest of the difference. The older "235 methods" figure here counted
every `fun` declaration in `DaemonBridge.kt` — interface, callbacks and helpers together — so it is
not comparable; count the interface body if you want to reproduce this one.

| Platform | Implementation | Status |
|----------|---------------|--------|
| Android | JNI via SWIG-generated bindings + `libjami-core-jni.so` | Working, `arm64-v8a` only — the `.so` must be paired, see below |
| iOS | Kotlin/Native C interop via `JamiBridge.def` / `JamiBridgeWrapper.mm` | Working |
| macOS | Kotlin/Native C interop, shared with iOS via `appleMain` | Runs (`macos-app/`); TestFlight 1.0 (1) on 2026-12-11; calls/video unverified — see `doc/plan_macos.md` |
| Desktop | JVM FFI or socket bridge | No-op stubs (deprioritised) |

When adding a new daemon capability, add the method to `DaemonBridge` and implement it in at minimum the Android and iOS source sets. Other platforms are best-effort.

**The Android `.so` and the committed SWIG bindings are one unit.** `jniLibs/*.so` is gitignored, so
a clone carries bindings with no library; a mismatched pair aborts in `JNI_OnLoad`. Check the pairing
by count: `JamiServiceJNI.java` declares **712** natives (`grep -c 'native '` — including the
private `swig_module_init`, which is exported too) and the installed `libjami-core-jni.so` must
export exactly **712** `Java_net_jami_daemon_JamiServiceJNI_*` symbols
(`nm -D --defined-only <so> | grep -c Java_net_jami_daemon_JamiServiceJNI_`). The library in the tree
as of 2026-12-08 is the one extracted from the **official cx.ring 507 APK** — a locally built daemon
is *not* currently the known-good option. See `doc/daemon-upgrade.md` → "STATE".

`arm64-v8a` is the only ABI with a library, and so the only one in `abiFilters`. 32-bit ARM is
unsupported; `x86_64` is emulator-only and excluded because its jami-core libs are 4KB-aligned,
which would break the APK's 16KB page alignment.

### Building the iOS/macOS targets — read before a fresh checkout

**A fresh clone cannot link the iOS targets.** The native libraries under
`shared/src/nativeInterop/cinterop/lib/` (device) and `lib-sim/` (simulator) are
machine-specific symlinks into a sibling **`jami-client-ios`** checkout and are deliberately
not committed. Nothing in the Gradle build creates them, so Kotlin compiles cleanly and then
fails at *link* time with undefined libjami symbols.

- Simulator symlinks: `python3 scripts/make_sim_links.py`. Paths are derived from the script's
  own location; `JAMI_CLIENT_IOS` / `JAMI_XCFRAMEWORK` override them. It discovers the library
  set from the xcframework rather than enumerating it.
- Device symlinks: `python3 scripts/make_device_links.py` relinks `lib/` from
  `jami-client-ios/DEPS/arm64-iPhoneOS/lib/`; `--check` only reports. **This drifts.** When the
  daemon submodule moves, its dependency set changes and `lib/` plus the `OTHER_LDFLAGS` in
  `project.pbxproj` go stale — a link error, never a compile error. The script catches both
  (device link line only; it does not edit the pbxproj). See the drift section in
  `shared/src/nativeInterop/cinterop/JamiBridge/README.md`.
- **Release archives need ~6 GB of Gradle daemon heap**, and `org.gradle.jvmargs` is the only
  setting that controls it — the Kotlin/Native compile runs *inside* the Gradle daemon here, so
  `kotlin.native.jvmArgs` and `kotlin.daemon.jvm.options` are inert for it. Too little heap dies
  in `DevirtualizationAnalysis`, a Release-only LTO pass, which is why Debug and simulator builds
  never show the problem. On an 8 GB machine put the override in `~/.gradle/gradle.properties`
  (it wins over the project's) rather than the repo. Full detail, including why `./gradlew --stop`
  cannot be trusted and how to tell a dead build from a slow one:
  `ios-app/fastlane/RELEASING.md`.
- The only committed binaries are `lib/libJamiBridge_ios.a`, `lib/libJamiBridge_iossim.a` and
  `lib/libJamiBridge_macos.a`, the compiled ObjC++ wrapper. Rebuilding them with
  `shared/src/nativeInterop/cinterop/JamiBridge/build-jamibridge.sh` **overwrites tracked
  files** — commit unrelated work first. `--macos-only` rebuilds just the macOS one, against the
  daemon in the separate worktree `~/Projects/jami-daemon-macos` (`scripts/make_macos_links.py`
  links `lib-macos/`); details in `doc/plan_macos.md`.

Full detail, including the symptom when it is missing:
`shared/src/nativeInterop/cinterop/JamiBridge/README.md`.

---

## iOS/macOS build facts worth not re-deriving (2026-10-14)

- The Obj-C++ wrapper `.a` files were rebuilt on a Mac and committed (`5b4a17e`): **1096 methods,
  up from 875**, with all 153 header-declared methods present. The Xcode iOS-simulator build links
  and runs. `doc/apple-bridge-rebuild.md` carries the per-commit checklist and the hazards.
- **`iosX64` was removed** (`022e684`). `scripts/make_sim_links.py` links arm64-simulator slices
  only, so that target could never link — and it was what a generic simulator destination resolved
  to. Use an explicit arm64 destination, e.g. `-destination 'platform=iOS Simulator,name=iPhone 17 Pro'`.
- `nm -gU` finds **no** Obj-C methods — they are local (`t`) symbols. Verify the archive with
  `nm <archive> | grep -cE '[-+]\[JamiBridgeWrapper '`, not a global-symbol listing.
- A green `linkDebugFrameworkIosSimulatorArm64` does **not** prove the rebuild worked: the framework
  is built `isStatic = true` and tolerates undefined symbols; the real resolution happens in Xcode's
  app link via `OTHER_LDFLAGS`.
- `libvpx` has no arm64-simulator slice by design (ffmpeg is configured `--disable-libvpx` there), so
  `make_sim_links.py` printing "Created 48 symlinks / No arm64-simulator slice (1): libvpx" is correct.
