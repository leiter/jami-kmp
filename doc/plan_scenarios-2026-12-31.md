# Plan — harden the scenario runner, then lock down what we fixed

**Status: in progress, started 2026-12-31.** Written after a day of driving three phones by hand,
during which every item below was learned from something that actually went wrong. Supersedes
nothing; companion to `doc/verification-queue.md`, which is where the verdicts land.

## Why this order

The scenario runner (`scripts/uiprobe/scenario.py`) works, but the afternoon exposed three ways it
can report a defect that is not there, and one class of truth it cannot reach at all. Encoding
more scenarios on top of that would mostly manufacture false findings. So the tooling is fixed
first, the freshly changed behaviour is pinned second, and new surface comes last.

---

## Phase 1 — three runner fixes, each from a failure today

**1.1 Tap by label, with retry.** The in-call controls auto-hide after about two seconds, so a
tap that depends on a dump taken moments earlier can find nothing. Today this produced `0 matches
after 6 scrolls` three times; once it scrolled the screen as a side effect, and once a stale
coordinate landed in Settings. `_act` should retry a label tap for a few seconds before failing,
and never scroll in search of a label the caller expects to be on screen.

**1.2 Enlarge the logcat buffer at scenario start.** Both Pixels were at **256 KiB**. Against the
daemon's UPnP logging that is small enough to lose the app's own lines between an action and the
`logcat -d` that reads them — which briefly looked like "the incoming call never reached the app".
Set 16 MiB per device alongside the existing `logcat -c`.

**1.3 Refuse cross-device time assertions.** The two Pixels' clocks differ by over a second: the
far end logged a stream restart *before* the host logged the switch that caused it. Nothing in the
runner should compare timestamps across roles, and the docstring should say why.

---

## Phase 2 — pin the participant count

`f40ffc17` changed conference behaviour, and the bug it fixed is of a kind unit tests cannot
reach: `HardwareService` is an `expect class` whose test actuals have no devices, and there is no
daemon. The scenario is three assertions:

- host in a two-party group call reads **2 Teilnehmer**
- the joiner reads **2 Teilnehmer**
- a plain 1:1, same build, reads **Sprechend** and *not* a count

The third carries the most weight. The joiner half of the fix works by letting the daemon's roster
overrule `Conference.isSimpleCall`, and it is safe only because a connected 1:1 receives no
conference info at all. A daemon that began sending it would silently turn every 1:1 into a
"2 Teilnehmer" conference, and only this assertion would notice.

---

## Phase 3 — a `db` assertion, and the outbox scenario it unlocks

`SendQueueService.flush()` returns **silently** when a conversation is not live; it logs only when
it sends. So "no log line" is not evidence, and the durable outbox could only be verified by
reading `outbox_message` out of the device's own `jami.db`. The device has no `sqlite3`, so the
route is `run-as <pkg> cat databases/jami.db` into the scratchpad, queried locally.

As a runner assertion: `{"assert": "db", "query": "...", "expect": "..."}`. Then encode the
durable outbox end to end — held, force-stop, restart, peer joins, sent, row gone — which today
took an afternoon by hand.

---

## Phase 4 — file transfer

The largest completely untested surface: a core feature with no hardware verification at all, and
a clean oracle that needs no new machinery beyond Phase 3's `run-as` (the received file either is
on disk on the peer or is not).

---

## Phase 5 — encode the open defects as `known_fail`

The runner reports **FIXED** when a `known_fail` starts passing, which makes the defect list
maintain itself. Two are worth encoding now:

- the screen-share consent timeout (`doc/verification-queue.md` § A3)
- the presence transition that never happens (§ A4) — this one earns its keep, because the open
  question is whether a *long* absence ever expires the state, and a scenario that runs
  occasionally answers that for nothing
