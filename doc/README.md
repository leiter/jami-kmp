# Which document to trust

Assembled 2026-12-28, because there are **59 tracked Markdown files** here and nothing said
which of them describe the project as it is. Most carry an honest status banner of their own;
the problem was never dishonesty, it was that you had to open all of them to find that out.

The rule this index exists to enforce: **a document is either current or it is history, and it
says which in its first three lines.** If you write a new one, give it a status line and add it
below. If you supersede one, say so at the top of the file you superseded — do not leave the
reader to infer it from a date in the filename.

Two things to know before trusting any file here:

- **Dated filenames are the date of writing, not of last truth.** `open-tasks-2026-11-24.md` is
  still the live list; `manual-test-plan-2026-09-10.md` is history. The date tells you nothing
  about which.
- **Counts go stale fastest.** Every figure in the docs on 2026-12-08 was wrong by 2026-12-11,
  because collaborative documents landed in between and added 15 daemon functions, 7 callbacks
  and five screens. Recount before quoting; the method is written beside each figure.

---

## Start here

| File | What it is |
|---|---|
| [`../README.md`](../README.md) | What the project is, and how to build it. The front door. |
| [`../CLAUDE.md`](../CLAUDE.md) | The working agreement: ground rules, architecture, versions, CI, and the build facts worth not re-deriving. Read first. |
| [`../STATUS.md`](../STATUS.md) | What is implemented, and **Known Gaps**. The pointer target for "is X done?" |
| [`open-tasks-2026-11-24.md`](open-tasks-2026-11-24.md) | **The open-task list.** Checked against the code when written; items closed since are struck through in place. |
| [`verification-queue.md`](verification-queue.md) | Written, compiles, **never watched run on hardware**. Deferred by decision on 2026-12-08. Not a coding backlog — check it before "fixing" something that was simply never tried. |
| [`inbox-screenshots-2027-01-02.md`](inbox-screenshots-2027-01-02.md) | **A sorting desk, not a source.** 18 session screenshots triaged: 5 belong to another project, 4 findings were never written down anywhere, the rest are captured or stale. Sort its items into their real homes and delete it; nothing should cite it. |
| [`resume-2026-12-31.md`](resume-2026-12-31.md) | **Where the 2026-12-31 session stopped**, what is proven, what is parked, and the next steps with the groundwork already measured. Read it before resuming scenario work or the presence dot. |
| [`KNOWN-ISSUES.md`](KNOWN-ISSUES.md) | Live defects, newest first. |
| [`../Permissions.md`](../Permissions.md) | Android permissions and the platform behaviour behind them. |
| [`gap-analysis-2026-12.md`](gap-analysis-2026-12.md) | **Current parity analysis** against `jami-client-android` @ `444aae0ec`. Corrects two claims the November one got wrong. Carries the punch list. |
| [`mini-plans/README.md`](mini-plans/README.md) | Index for the six daemon-API audits in `mini-plans/` — 89 findings, **one still open** (the plugin system). Read its caveats before planning off any finding. |

## Decisions

| File | Status |
|---|---|
| [`decision-1to1-deletion.md`](decision-1to1-deletion.md) | Decided and implemented 2026-12-08. The New Conversation redesign stays parked. |
| [`findings-protocol-2026-11.md`](findings-protocol-2026-11.md) | Device-session findings, symptom/cause tables, and the parked 1:1 decision's history. |

## Plans

| File | Status |
|---|---|
| [`plan_tv.md`](plan_tv.md) | **Live, not started.** Android TV first (decided 2026-12-12); Apple TV parked after a partial spike. The largest planned-but-unwritten work. |
| [`plan_macos.md`](plan_macos.md) | **Live.** macOS runs and reached TestFlight 2026-12-11; calls and video unverified. |
| [`plan_plugin_system.md`](plan_plugin_system.md) | **Blocked on a product decision** — are plugins wanted on mobile at all? |
| [`plan_daemon_stability_sync.md`](plan_daemon_stability_sync.md) | 2026-09-06 comparison and improvement plan; partly absorbed by the mini-plans. |
| [`plan_feeds.md`](plan_feeds.md) | **Done** — all six phases 2026-12-28, CI-green; run on Android phones and created on an iPhone, macOS not run; see the verification queue. |
| [`plan_collaborative_documents.md`](plan_collaborative_documents.md) | **Done** — phases 0–6 implemented 2026-12-11. Android compiled but not run; see the verification queue. |
| [`plan_call_recording.md`](plan_call_recording.md) | **Done on Android**; iOS and macOS still stubbed. |
| [`plan_viewmodel_lifecycle_leak_fix.md`](plan_viewmodel_lifecycle_leak_fix.md) | **Done**, verified in source 2026-11-07. |
| [`plan_calling_todos.md`](plan_calling_todos.md) | **Done**, all three phases. |
| [`plan_ui_logic_separation_qt_ipc.md`](plan_ui_logic_separation_qt_ipc.md) | **Dormant.** No code written. |

## Reference — how to do a thing

| File | What it answers |
|---|---|
| [`daemon-upgrade.md`](daemon-upgrade.md) | Which libjami pairs with the committed SWIG bindings, and what breaks when it moves. Has a STATE section — read it before swapping a `.so`. |
| [`apple-bridge-rebuild.md`](apple-bridge-rebuild.md) | Rebuilding the Obj-C++ wrapper archives, per-commit checklist and hazards. Needs a Mac. |
| [`ios-video-pipeline.md`](ios-video-pipeline.md) | How iOS video is wired, and what is still open (PiP). |
| [`push-notifications.md`](push-notifications.md) | Both client halves are done; delivery is blocked on a push-capable DHT proxy. Infrastructure, not code. |
| [`end2endTesting.md`](end2endTesting.md) | The on-device e2e harness design; implemented. |
| [`device-testing.md`](device-testing.md) | Driving the real phones over adb **by label, not by coordinates**; the three devices, and why one of them cannot run the app at all. |
| [`implementation_summary.md`](implementation_summary.md) | The harness's own build status. |
| [`play-console-special-use-justification.md`](play-console-special-use-justification.md) | Store-listing text for the restricted permissions. |
| [`../ios-app/fastlane/RELEASING.md`](../ios-app/fastlane/RELEASING.md) | iOS release archives, including why they need ~6 GB of Gradle heap. |
| [`../shared/src/nativeInterop/cinterop/JamiBridge/README.md`](../shared/src/nativeInterop/cinterop/JamiBridge/README.md) | The Apple link setup and how it drifts. A fresh clone cannot link iOS without it. |
| [`../scripts/ios-two-sim/README.md`](../scripts/ios-two-sim/README.md) | The two-simulator harness. |
| [`../ios-app/jamiShareExtension/README.md`](../ios-app/jamiShareExtension/README.md) | Share extension; simulator-only until its App Group and App ID exist. |
| [`../ios-app/jamiNotificationExtension/README.md`](../ios-app/jamiNotificationExtension/README.md) | Notification service extension, and why it cannot decrypt yet. |

## History — accurate for their date, not for today

Kept because they carry evidence and reasoning that is still worth reading. **Do not plan off
them.** Each is superseded by something in "Start here".

- [`../todo.md`](../todo.md) — June 2026. Useful only for its P1–P4 framing.
- [`TODO.md`](TODO.md) — the long-form history and investigation write-ups behind many fixes.
  Its own header sends you to `open-tasks-2026-11-24.md` for what is open.
- [`ios-next-tasks-2026-11-11.md`](ios-next-tasks-2026-11-11.md),
  [`ios-task-queue-2026-11-09.md`](ios-task-queue-2026-11-09.md),
  [`solo-task-queue-2026-11-08.md`](solo-task-queue-2026-11-08.md),
  [`implementation-tasks-2026-11-05.md`](implementation-tasks-2026-11-05.md) — task queues,
  all replaced by `open-tasks-2026-11-24.md`.
- [`gap-analysis-medium-opportunities.md`](gap-analysis-medium-opportunities.md) — says so itself.
- [`testing-implementation-plan.md`](testing-implementation-plan.md) — all phases in place.
- [`stabilization-findings-2026-09-04.md`](stabilization-findings-2026-09-04.md) — the F-numbered
  findings other documents cite (F1/F4 are the outbox).
- [`conversation-facade-review-2026-09-18.md`](conversation-facade-review-2026-09-18.md),
  [`accessibility-audit-2026-09-30.md`](accessibility-audit-2026-09-30.md),
  [`android-drawables-analysis.md`](android-drawables-analysis.md),
  [`ios-native-parity-analysis.md`](ios-native-parity-analysis.md),
  [`../ios_implementation_gap.md`](../ios_implementation_gap.md) — audits; several items done since.
- [`manual-test-plan-2026-09-10.md`](manual-test-plan-2026-09-10.md),
  [`manual-test-plan-2026-11-19.md`](manual-test-plan-2026-11-19.md),
  [`two-device-verification-2026-10-29.md`](two-device-verification-2026-10-29.md),
  [`status-note-open-ends.md`](status-note-open-ends.md) — test plans and session records.
  `verification-queue.md` is what collects the steps still owed.

## `docs/` — a second folder, now one file

[`../docs/refine-video-call.md`](../docs/refine-video-call.md), which is history.
`docs/REST_BRIDGE_API.md` went with the Web/JS target on 2026-12-28. The split between `doc/`
and `docs/` is an accident, not a convention; new documents go in `doc/`.

## Not in this repository

The older cross-client gap analyses live one level up, beside the reference checkouts:
`../gap-analysis-2026-11.md`, `../gap-analysis-2026-08.md` and `../gap-analysis.md`. **All three
are history**, superseded by `gap-analysis-2026-12.md` above, which is in the repository precisely
because that outside location is part of why the November one stayed wrong for five weeks.
