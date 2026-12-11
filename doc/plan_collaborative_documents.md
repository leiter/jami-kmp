# Plan — collaborative documents in jami-kmp (Android + iOS)

**Status:** implemented on branch `collab-documents` (2026-12-11), phases 0–6; iOS run on two simulators, Android compiled but never run — see `doc/verification-queue.md` → G. Written 2026-12-10, after a read of the doc set and the code established
that this is the largest feature gap that is *callable on the library already in the tree*. iOS,
including the Apple wrapper rebuild, is in scope by decision taken with this plan.

## Context

The small-task backlog is spent: 88 of the 89 mini-plan findings are closed, the 2026-11-24
open-task list is almost entirely struck through, and everything whose only remaining step is a
device verdict was collected into `doc/verification-queue.md` and deferred on 2026-12-08. What is
left is subsystems nobody has started, and **collaborative documents is the largest feature the
reference client has that we have nothing of** — 15 daemon functions and 7 callbacks, with a real
UI and a bundled CRDT editor behind them.

Two things make it the right one to start now rather than later:

- **It is callable on the library already in the tree.** The committed SWIG bindings (the cx.ring
  507 / daemon-4995 generation, 712 natives) carry all 15 functions in
  `shared/src/androidMain/java/net/jami/daemon/JamiService.java:1000-1037` and the 7 callbacks in
  `ConversationCallback.java:122-147`. `Blob` has a real typemap with `getBytes`/`setBytes`
  (`Blob.java:177,181`), which is what a byte-faithful CRDT transport needs. Nothing here waits on
  a daemon upgrade — unlike contact labels, whose `setContactMetadata` is **absent** from these
  bindings, contrary to `gap-analysis-2026-11.md`'s P2.
- **We already model the permissions it needs and never use them.** `ConversationPermission.kt:48-52`
  carries `CreateDocument`, `DeleteDocument`, `UpdateDocument`, `AddDocumentAttachment` — five
  daemon-only keys beyond the reference's 14 — and they are enum-only dead weight today because
  there are no documents to permit. (Also worth correcting in the docs: that same gap analysis
  calls conversation permissions "nothing at all" as its P1. It is implemented and ahead of the
  reference: 19 keys, fetched in `ConversationFacade.kt:1498`, enforced in `AccountService.kt`,
  UI-gated via `ChatViewModel.kt:240-275`.)

iOS is in scope, including the wrapper rebuild — decided with this plan. That is the part with a
genuine unknown, so it is probed first rather than discovered in phase 6.

---

## What the reference built, and what of it we reuse

| Reference file | Lines | Our disposition |
|---|---|---|
| `libjamiclient/.../services/CollaborationService.kt` | 385 | Port wholesale; Rx `Single`/`Completable`/`PublishSubject` → suspend funs + `SharedFlow` |
| `libjamiclient/.../model/CollaborativeDocument.kt` | 90 | Port as-is (also holds `CollaborativeVersion`) |
| `libjamiclient/.../model/interaction/CollabDocument.kt` | 52 | Port onto our `Interaction` |
| `app/.../client/CollabEditorActivity.kt` | 1360 | **Do not port.** Re-express as a Compose screen + ViewModel; keep its JS call/callback protocol exactly |
| `app/.../fragments/CollabDocumentsFragment.kt` | 254 | Re-express as a Compose documents list |
| `app/src/collabeditor/` (Quill 2.0.3 + Yjs 13.6.20 + quill-cursors, esbuild, `node --test` suite) | ~1830 | **Reuse the source tree unchanged**, including its tests |

The editor bundle is the decisive reuse. The daemon never hands out text — content crosses the
boundary only as opaque Y-CRDT updates (lib0 v1) that the editor merges into its own replica — so
writing a Compose-native editor would mean owning a Kotlin CRDT and a Quill-delta equivalence
layer. The JS bundle already is that, it is GPL-3.0 from the same project, and its
`JamiQuillBinding` reconciles by diffing whole documents precisely so that concurrent typing
cannot diverge. We host it, we do not rewrite it.

---

## Phase 0 — two answers before any code

**Answered 2026-12-10, on the Mac:**

1. **Yes.** `nm -gU jami-client-ios/DEPS/arm64-iPhoneOS/lib/libjami-core.a` exports all 15
   `libjami::*Collaborative*` functions, and the collab section of that DEPS tree's
   `conversation_interface.h` is byte-identical to our cinterop copy. Phase 6 is a wrapper task,
   not a daemon-revision task.
2. **Commit the built bundle**, as recommended below.

Also found while starting: the reference checkout was not on this Mac; it is now a shallow clone at
`~/Projects/jami-client-android` (5e69006, 2026-12-09). The Android `.so` pair was extracted from
F-Droid's `cx.ring_507.apk` into the gitignored `android-app/src/androidMain/jniLibs/arm64-v8a/` —
712 exported natives against 712 declared, so it pairs. The 7th callback the plan counts is
`collaborativeDocumentReplicated`, which the reference does not consume; we do (it says when a
fetch-back of a locally removed document finished).

1. **Does the iOS daemon carry the collab API?** Our cinterop headers do
   (`shared/src/nativeInterop/cinterop/headers/conversation_interface.h:127-360`, all 15 functions
   and the signal structs), but `JamiBridgeWrapper.h` returns **0** hits for `ollaborative`, and iOS
   links against the sibling `jami-client-ios` DEPS at daemon `8e1637a66` — not the 507 generation
   Android runs. On the Mac, before anything else:
   `nm -gU <DEPS/arm64-iPhoneOS/lib/libjami*> | grep -i collaborative`. If the symbols are absent,
   iOS is gated on moving that submodule, and phase 6 becomes a daemon-revision task rather than a
   wrapper task. Everything in phases 1-5 is unaffected either way.
2. **How the JS bundle is delivered.** The reference has Gradle hand esbuild an asset directory, so
   the bundle is a build product. Recommendation here: copy `collabeditor/` into
   `shared/src/collabeditor/` and add a Gradle task that runs its `npm run build` into
   `shared/src/commonMain/composeResources/files/collab/`, **and commit the built output**, so a
   machine without node still builds. Document the rebuild in `CLAUDE.md` next to the existing
   "tracked binaries get overwritten" warnings, because this is a second artifact of that kind.

## Phase 1 — bridge and callbacks

Add to `DaemonBridgeApi` (`shared/src/commonMain/kotlin/net/jami/services/DaemonBridge.kt`, which
declares 168 methods today) the 15 functions, and to `DaemonCallbacks` the 7 events. Android actual
in `DaemonBridge.android.kt` alongside the existing `getConversationPermissions` wiring at
`:499-500`; desktop/JS take the usual no-op stubs; `StubDaemonBridge` gets controllable fields so
the service is testable without a daemon, as every other service is.

Three details that will not be guessed:

- **Bare hex conversation id, never `swarm:`.** The daemon rejects the prefixed form *silently*.
  Use `Uri.rawRingId` at every call site, as the reference's KDoc insists.
- **`Blob` lifetime.** Copy bytes out and `delete()` at once on the way in; on the way out build one
  `Blob`, `setBytes(data)` (a single JNI call — `Blob(byte[])` appends one element per call, which
  for a megabyte update is the whole difference) and `delete()` in a `finally`.
- **An empty update payload means "a closed replica changed"**, not "an edit". It carries no CRDT
  update and must be filtered before it reaches an editor.

## Phase 2 — service, models, and the conversation announcement

- `CollaborationService` in `shared/src/commonMain/kotlin/net/jami/services/`, in the shape of our
  existing services: suspend functions for the request/response calls, `SharedFlow` for the six
  event streams, plus the per-document filtered views the reference exposes (`updatesFor`,
  `awarenessFor`, `departuresFor`, `attachmentsFor`, `removalsFor`). Register in `jamiModule`.
  Callbacks arrive on the daemon's own thread, so hand off before anything reads a database or calls
  back into the daemon — the reference's `observeOn(Schedulers.io())` becomes an explicit dispatcher
  hop.
- `CollaborativeDocument` + `CollaborativeVersion` in `model/`, with `fromNative(Map<String,String>)`
  reading `id`, `displayName`, `mimeType`, `author`, `timestamp`, `storedLocally` (absent ⇒ true).
- **The chat announcement.** Our `Interaction.InteractionType` has `INVALID, TEXT, CALL, CONTACT,
  DATA_TRANSFER` (`model/Interaction.kt:285`); add `COLLAB_DOC`. The commit arrives as mime
  `application/collab-doc+json` with `uri`/`displayName`/`mimeType`, and is dispatched in
  `ConversationFacade.kt:1968-2052`, beside the existing `application/data-transfer+json`,
  `member` and `application/call-history+json` branches. Empty `uri` ⇒ `INVALID`, as in the
  reference.
- **A document removal is an *edit* of its announcement**, and is exempt from the `Edit`
  permission — see `AccountService.kt:604` in the reference, which skips the check when the edited
  target is a `COLLAB_DOC`. Our equivalent send path needs the same exemption or author-side
  removal will be refused.
- Permission gating reuses what exists: `Conversation.requirePermission` /
  `ConversationPermissionException` with the four document keys already defined.

## Phase 3 — documents, listed and announced

- A documents section in `ConversationDetailsScreen.kt` (which already has an unused
  `swarm_detail_no_document` string at `:1107`), with create, rename, remove-everywhere and
  remove-locally. `storedLocally = false` renders as present-but-not-held; opening fetches it back.
- A `COLLAB_DOC` bubble in `ChatScreen.kt`, carrying the creation name, opening the editor. The
  current name is asked of the daemon when shown, because it can be renamed after announcement.
- Strings go in `strings.xml` under the reference's key names where they exist (check
  `jami-client-android/jami-android/app/src/main/res/values/` first, per `CLAUDE.md`).

## Phase 4 — the editor host

- `CollabEditorView` as `expect @Composable fun` in `shared/src/commonMain/kotlin/net/jami/ui/platform/`,
  following the existing `OsmMapView` pattern exactly (`AndroidView` on Android,
  `UIKitView` on iOS, stubs elsewhere) — WebView on Android, `WKWebView` on iOS.
- **Serving the bundle.** The page loads nothing but itself under a strict CSP
  (`script-src 'self'`), so it needs a local origin: extract `composeResources/files/collab/` to
  app-private storage on first use, then `WebViewAssetLoader` on Android and a
  `WKURLSchemeHandler` (or `loadFileURL(allowingReadAccessTo:)`) on iOS. The committed CSP names
  `https://appassets.androidplatform.net` for `img-src`; that line becomes platform-dependent.
- **Keep the protocol byte-identical** to the reference's, since the JS half is unchanged.
  Host → page: `window.JamiEditor.{start, applyUpdate, stateVector, applyAwareness, removeCursor,
  toggle, setHeader, setFont, setSize, fonts, setList, setAlign, setLink, clearFormat, undo, redo,
  insertImage, attachmentAdded, setImageWidth, setEditable, exportAs, showVersion, leaveVersion,
  restoreVersion}`, called as `window.JamiEditor.<fn>(<args>)` with base64 for byte payloads.
  Page → host: `onReady`, `onUpdate(base64)`, `onAwareness(state)`, `onSelection(json)`, `onLog`
  — `addJavascriptInterface` named `JamiBridge` on Android, a `WKScriptMessageHandler` of the same
  name on iOS, where the `askEditor` round-trip becomes `evaluateJavaScript`'s completion handler.
- **The page starts itself** and signals `onReady` last; do not have the host drive `start`, or both
  sides wait for each other. Awareness state is `{"p":<caret>,"a":<anchor>}` in UTF-16 code units,
  relayed untouched by the daemon; an empty state withdraws this device's cursor.
- A `CollabEditorViewModel` owns open/close pairing (`openDocument` seeds the replica with the whole
  document as one update and **must** be paired with `closeDocument`), the update and awareness
  flows, and the formatting-toolbar state fed by `onSelection`.

## Phase 5 — history, attachments, export

Checkpoints via `getCollaborativeDocumentHistory` / `collaborativeDocumentStateAt` driving
`showVersion` / `leaveVersion` / `restoreVersion` (the binding pauses *painting* while a past
version is shown; the document keeps taking everyone's changes). Images via
`addCollaborativeAttachment` → `insertImage`, with `collaborativeAttachment` returning empty until
the bytes arrive and `attachmentsFor` saying when to ask again. Export reuses the bundle's
`export.js` through `exportAs`.

## Phase 6 — iOS

Driven by phase 0's answer. If the symbols are there: add the 15 methods and 7 callbacks to
`JamiBridgeWrapper.h`/`.mm`, rebuild with `build-jamibridge.sh` on the Mac — **this overwrites the
tracked `libJamiBridge_ios.a` / `libJamiBridge_iossim.a`, so commit unrelated work first** — wire
`DaemonBridge.apple.kt` beside its `getConversationPermissions` at `:527-528`, and verify the
archive with `nm <archive> | grep -cE '[-+]\[JamiBridgeWrapper '` rather than a global-symbol
listing. Then the `WKWebView` host. Treat this as its own pass: everything written for Apple on a
Linux host in this project has needed fixing on first Mac build (push took five, the certificate
slice yielded five bugs on its first simulator run).

---

## Critical files

**New (shared):** `services/CollaborationService.kt`, `model/CollaborativeDocument.kt`,
`model/interaction/CollabDocument.kt`, `ui/platform/CollabEditorView.kt` (+ 6 actuals),
`ui/screens/CollabEditorScreen.kt`, `ui/viewmodel/CollabEditorViewModel.kt`,
`shared/src/collabeditor/` (copied), `composeResources/files/collab/` (built).

**Modified:** `services/DaemonBridge.kt` and its Android/Apple actuals + stubs,
`services/ConversationFacade.kt` (commit dispatch ~`:1968-2052`, document refresh beside
`:1498`), `model/Interaction.kt` (`InteractionType`), `model/Conversation.kt` (document-permission
helpers beside `:400-469`), `ui/screens/ConversationDetailsScreen.kt`, `ui/screens/ChatScreen.kt`,
`ui/navigation/Screen.kt` (+ `JamiNavigation`), `di/JamiModule.kt`, `shared/build.gradle.kts`,
`CLAUDE.md`, `STATUS.md`, `doc/mini-plans/daemon-api-surface-audit.md`.

## Gotchas worth carrying into the work

- The `swarm:` prefix is rejected silently, not loudly.
- `openDocument` without a matching `closeDocument` leaks an editing session in the daemon.
- Two updates are never interchangeable even when their bytes coincide — the reference deliberately
  gives `DocumentUpdate` identity equality rather than comparing megabyte payloads.
- `removeCollaborativeDocument` is author-only (the removal is an edition, and the swarm takes an
  edition only from the author of what it edits); `removeCollaborativeDocumentLocally` is open to
  any member and tells the conversation nothing.
- Desktop and JS return `null` for permissions and will be permissive about documents too; that is
  consistent with how those targets already behave, not a new hole.
