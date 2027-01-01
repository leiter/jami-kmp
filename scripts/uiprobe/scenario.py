#!/usr/bin/env python3
"""scenario — run one task across several devices, by label, with assertions.

uiprobe drives ONE device and proves WHERE IT IS: each step carries a gate, a
set of labels that must be on screen, matched any-of so one device's wrapping
does not fail another's. That is the right primitive and this file does not
re-implement it; it imports it.

What a multi-device task needs on top is four things uiprobe has no notion of:

  roles        A scenario says host / peer1 / peer2 and is bound to serials at
               run time. Encoding serials would pin a test to the three phones
               that happened to be on the desk the day it was written.

  ordering     A group call is inherently sequential across devices: the host
               opens it, THEN a peer joins, THEN another. One device's step
               list cannot express "and now look at a different phone".

  outcomes     A gate proves which screen you are on. It cannot prove the host
               says "3 participants", nor that the daemon bound a joiner's
               audio. Both of the defects this file was written for were
               invisible to a gate: a frozen counter renders a perfectly valid
               label, and a Telecom race showed a SYSTEM dialog while the call
               underneath succeeded. So assertions here span screen text and
               logcat together, because neither alone sees the whole failure.

  the task     One sentence of what the scenario proves, so a red run reads as
               "a joiner's audio was never bound" and not "step 7 failed".

Known failures are named, not deleted. A scenario that documents a real defect
must keep asserting the correct behaviour, or the suite silently blesses the
bug. `known_fail` marks such an assertion with the finding that explains it:
the run stays green while it fails as predicted, and says so loudly if it ever
starts passing, which is the signal to drop the marker.

Every involved app is restarted before the steps run. A scenario that begins
wherever the last one left off is not reproducible, and the state that matters
here is not only the screen: a call left up, a conference not yet detached, or
a stale presence entry all change what the next run sees. Restarting is also
the one thing that CANNOT be asserted away -- defect 2 is invisible on a device
that has called before, so a run's starting state is part of its meaning.

A failing assertion captures the device it failed on twice -- uiprobe's dump
plus a plain screencap -- on purpose. The dump carries the labels actually on
screen, which is what makes the failure readable; the raw png is the copy that
survives when uiprobe's own capture is what broke. A log pattern says what the daemon did; only a picture says what
the person was looking at while it did it. The two defects found by hand on
2026-12-31 were both of that shape: the daemon succeeded and the screen lied.

Logcat is read with `logcat -d` against a buffer cleared at scenario start,
deliberately not a streamed capture. Streaming cost two dead captures in one
afternoon of manual testing -- a backgrounded adb dies with its shell, and a
failed command can write adb's help text over the log. Polling a cleared buffer
has no background process to leak and no file to corrupt.

`no_log` asserts a pattern never appears -- written for crashes, which is the
one thing a scenario should check even when it is testing something else. It
sleeps before looking, because a tombstone is written a moment after the action
that caused it.

An `absent` assertion may carry `recover`: a label to tap if the thing it
looked for IS there. Telecom's error dialog on API 26 covers the app, so a
later step on that device taps through to whatever is behind -- which is how a
run once ended up in Settings. The screenshot is taken first, so dismissing it
costs no evidence.

Usage:
    scenario.py list
    scenario.py show <name>
    scenario.py run  <name> --host <serial> --peer1 <serial> [--peer2 <serial>]
                           [--host-group "<label>"] [...] [--dry-run]

`--<role>-group` gives the conversation's label on that device, for scenarios
that must reopen it after the restart.
"""

import json
import re
import secrets
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import uiprobe  # noqa: E402

HERE = Path(__file__).resolve().parent
SCENARIOS = HERE / "scenarios"


def load(name):
    p = SCENARIOS / f"{name}.json"
    if not p.exists():
        raise SystemExit(f"no scenario {name!r} in {SCENARIOS}")
    return json.loads(p.read_text(encoding="utf-8"))


def names():
    SCENARIOS.mkdir(parents=True, exist_ok=True)
    return sorted(p.stem for p in SCENARIOS.glob("*.json"))


def logcat_clear(serial):
    # 16 MiB first, then clear. Both Pixels shipped at **256 KiB**, which the
    # daemon's UPnP logging fills in seconds: a `logcat -d` taken after an
    # action could come back with the app's own lines already rotated out,
    # which reads exactly like the app never doing the thing. Everything this
    # runner asserts about logs rests on the buffer outliving the step.
    #
    # Device formats differ (`16 MiB` on a Pixel, `16Mb` on EMUI) so the size
    # is set, not parsed, and a device that refuses is left as it was.
    subprocess.run(["adb", "-s", serial, "logcat", "-G", "16M"],
                   capture_output=True, timeout=30)
    subprocess.run(["adb", "-s", serial, "logcat", "-c"],
                   capture_output=True, timeout=30)


# The package whose notifications a scenario may read. **Hard-coded on purpose,
# and deliberately not settable from a scenario file.** `dumpsys notification`
# without a filter prints every app's notifications: running one unscoped on
# 2027-01-01 put the owner's unrelated personal notifications on screen. A
# scenario tests Jami, so it reads Jami's notifications and nothing else.
NOTIF_PKG = "net.jami.android"


def jami_notifications(serial):
    """Every live notification of NOTIF_PKG, as "title | text" lines.

    Needed because a UI dump does NOT include the notification shade unless it
    is expanded, so `see` cannot reach notification content. Phase 1 learned
    this the hard way: an assertion on the answer button failed on a run where
    the notification had in fact been posted (A13).

    Records are split on the NotificationRecord header and only those whose own
    header names NOTIF_PKG are kept, so a neighbouring app's record can never
    be read even though dumpsys prints them all.
    """
    r = subprocess.run(["adb", "-s", serial, "shell", "dumpsys", "notification", "--noredact"],
                       capture_output=True, text=True, errors="replace", timeout=60)
    out = []
    for chunk in r.stdout.split("NotificationRecord(")[1:]:
        head = chunk.split("\n", 1)[0]
        if f"pkg={NOTIF_PKG} " not in head and f"pkg={NOTIF_PKG}\n" not in head:
            continue
        def grab(key):
            m = re.search(re.escape(key) + r"=String \((.*?)\)\n", chunk, re.S)
            return (m.group(1).strip() if m else "")
        title, text = grab("android.title"), grab("android.text")
        if title or text:
            out.append(f"{title} | {text}")
    return out


def await_notification(serial, pattern, timeout):
    """Poll NOTIF_PKG's notifications until one matches. Returns (ok, what was there)."""
    deadline = time.time() + float(timeout)
    seen = []
    while True:
        seen = jami_notifications(serial)
        for line in seen:
            if re.search(pattern, line):
                return True, line
        if time.time() >= deadline:
            return False, ("; ".join(seen) if seen else "no Jami notification at all")
        time.sleep(2)


def logcat_dump(serial):
    r = subprocess.run(["adb", "-s", serial, "logcat", "-d"],
                       capture_output=True, text=True, errors="replace", timeout=60)
    return r.stdout


def await_log(serial, pattern, timeout, count=1):
    """Poll the cleared buffer until the pattern has matched `count` times.

    One device, always. **Never compare timestamps across roles**, and do not
    add an assertion that one device logged something before another did: the
    two Pixels' clocks differ by over a second, and in a measured camera switch
    the far end logged its stream restarting a second and a half *before* the
    host logged the switch that caused it. Ordering within one device's log is
    sound; ordering across two is not, and a scenario that assumes it will fail
    or pass for reasons that have nothing to do with the app.


    Returns (ok, how_many, first_match_line)."""
    rx = re.compile(pattern)
    deadline = time.time() + timeout
    seen, sample = 0, ""
    while True:
        hits = [l for l in logcat_dump(serial).splitlines() if rx.search(l)]
        seen = len(hits)
        if seen:
            sample = hits[0].strip()
        if seen >= count:
            return True, seen, sample
        if time.time() >= deadline:
            return False, seen, sample
        time.sleep(2.0)


def label_near(serial, label, anchor, tolerance=40):
    """Is `label` drawn in the same row as `anchor`?

    Presence on the conversation list is a sibling label, not part of the row's
    description: the row reads "peace4us, Datei gesendet, 1 Min." and a separate
    node reads "Online", and both report the same centre point. So "is the peer
    online" cannot be asked by label alone -- and asking it by label alone is
    actively misleading, because the account's own avatar contributes a permanent
    "Konto auswählen, Online". An `absent: Online` assertion over the whole screen
    could therefore never pass, not even once the defect it guards is fixed.

    Comparing centre points is what distinguishes the peer's dot from anyone
    else's. The tolerance is generous because the row and its children are
    centred together, not pixel-aligned.
    """
    ts = uiprobe.targets(uiprobe.snap(serial, "_near", shot=False))
    try:
        anchors = uiprobe.find(ts, anchor)
    except SystemExit:
        return False, f"anchor {anchor!r} not on screen"
    if not anchors:
        return False, f"anchor {anchor!r} not on screen"
    ax, ay = anchors[0]["point"]
    needle = label.lower()
    for t in ts:
        if needle in t["label"].lower():
            x, y = t["point"]
            if abs(x - ax) <= tolerance and abs(y - ay) <= tolerance:
                return True, f"{t['label']!r} at {t['point']} beside {anchor!r} at {anchors[0]['point']}"
    return False, f"no {label!r} in the row of {anchor!r} (at {anchors[0]['point']})"


def await_label(serial, label, timeout):
    """True once `label` is on screen, as a substring of some label.

    Substring, not exact: `uiprobe.wait_for` tests membership, and a sentence on
    screen is one label that runs past where a scenario would sensibly quote it.
    The outbox banner is "Warten auf die Annahme der Einladung. Ihre ..." and
    asking for the first half failed against text that was plainly there. A
    scenario should be able to name the words it means.

    This also tightens `absent`, in the right direction: asserting no
    "Teilnehmer" in a 1:1 now also rules out "2 Teilnehmer".
    """
    deadline = time.time() + timeout
    needle = label.lower()
    while True:
        have = uiprobe.all_labels(uiprobe.snap(serial, "_gate", shot=False))
        if any(needle in h.lower() for h in have):
            return True
        if time.time() >= deadline:
            return False
        time.sleep(1.0)


# Never navigate with BACK out of the app's top screen. BACK from the
# conversation list quits Jami, and these devices are somebody's own phones:
# the task behind Jami became visible and, being Google Wallet, demanded
# identity verification and ate the remainder of the run. Use `do: launch`,
# which lands on a known screen and cannot wander into another app.


def db_rows(serial, query, pkg="net.jami.android", db="databases/jami.db"):
    """Run a read-only query against the app's own database on the device.

    Some of what this app does is visible nowhere else. `SendQueueService.flush()`
    returns **silently** when a conversation is not live and logs only when it
    sends, so "no log line" is not evidence either way, and the durable outbox
    could only be verified by reading `outbox_message` directly. Anything the
    app persists but does not log is in the same position.

    The device has no `sqlite3`, so the file is copied out with `run-as` (the
    app is debuggable) and queried here. Read-only by construction: the copy is
    what gets queried, never the original, so a malformed query cannot damage
    the app's state.
    """
    if not re.match(r"(?is)^\s*select\b", query):
        raise SystemExit(f"db assertions are read-only; refusing {query!r}")
    SHOTS.mkdir(parents=True, exist_ok=True)
    local = SHOTS / f"_db_{serial}.sqlite"
    with open(local, "wb") as fh:
        r = subprocess.run(["adb", "-s", serial, "shell", "run-as", pkg, "cat", db],
                           stdout=fh, stderr=subprocess.PIPE, timeout=120)
    if r.returncode != 0 or local.stat().st_size == 0:
        raise SystemExit(f"could not read {db} from {pkg} on {serial}: "
                         f"{r.stderr.decode('utf-8', 'replace').strip() or 'empty file'}")
    q = subprocess.run(["sqlite3", str(local), query],
                       capture_output=True, text=True, errors="replace", timeout=60)
    if q.returncode != 0:
        raise SystemExit(f"sqlite3 rejected the query: {q.stderr.strip()}")
    return q.stdout


def long_press(serial, label, scope=None, index=None, timeout=12.0, hold_ms=900, scroll=False):
    """Press and hold a label, resolving its point from a fresh dump.

    The conversation list's own actions -- pin, mute, block, remove -- live only
    behind a long press; the overflow menu inside a conversation does not carry
    them. A scenario that creates a conversation therefore cannot clean up after
    itself without this.

    `input swipe` with identical start and end points is the long press: there is
    no `input longpress`, and `input tap` is too short to trigger one.
    """
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            d = uiprobe.denied(label)
            if d:
                raise SystemExit(f"refused: {label!r} matches the deny-list entry {d!r}")
            hits = uiprobe.find(uiprobe.targets(
                uiprobe.snap(serial, "_cursor", shot=False)), label, scope)
            if index is not None and len(hits) > 1:
                hits = [hits[index]]
            if len(hits) != 1:
                raise SystemExit(f"{len(hits)} matches for {label!r}")
            if not uiprobe.usable(hits[0], serial):
                raise SystemExit(f"{label!r} has no on-screen rectangle")
            x, y = hits[0]["point"]
            subprocess.run(["adb", "-s", serial, "shell", "input", "swipe",
                            str(x), str(y), str(x), str(y), str(hold_ms)],
                           capture_output=True, timeout=30)
            time.sleep(1.5)
            return hits[0]["point"]
        except SystemExit as e:
            last = e
            # Same opt-in as tap_steady, and for the same reason: a conversation
            # list row can be below the fold. This was missing, so a long press
            # worked only while the row happened to be on screen -- which it was,
            # until the list grew by one conversation.
            if scroll:
                uiprobe.scroll_down(serial)
            else:
                time.sleep(0.6)
    raise SystemExit(f"{label!r} never appeared to long-press within {timeout:.0f}s ({last})")


def file_rows(serial, find_args, pkg="net.jami.android"):
    """List files inside the app's own sandbox with `find`, read-only.

    A received file is the only honest proof that a transfer completed. The
    `interaction` table cannot say so -- swarm history lives in the daemon's git
    repository, not the local database, so that table is empty for a swarm -- and
    the chat bubble appears with a size before the bytes are necessarily there.
    The file under `files/conversations/<account>/<conversation>/` is the fact.

    `-delete` and `-exec` are refused: this reads, and a scenario that wants to
    change the device should say so somewhere a reader will see it.
    """
    for forbidden in ("-delete", "-exec", "-execdir", "-ok", "-fls", "-fprint"):
        if forbidden in find_args.split():
            raise SystemExit(f"file assertions are read-only; refusing {forbidden!r}")
    r = subprocess.run(["adb", "-s", serial, "shell", "run-as", pkg,
                        "find"] + find_args.split(),
                       capture_output=True, text=True, errors="replace", timeout=120)
    # `find` exits non-zero on an unreadable subtree while still listing the rest,
    # so stdout is what counts, not the status.
    return r.stdout


def background(serial, how="home", package="net.jami.android"):
    """Put the app into the background, the way a person would.

    Narrow on purpose, like `airplane`: two fixed ways, no arbitrary shell. Every
    call scenario before this one had both apps in the foreground, which is the
    least realistic configuration there is -- when a backgrounded phone fails to
    ring it fails silently, so nothing in the suite could see it.

    how="home"    HOME, the ordinary case: the process lives, the Activity stops.
    how="recents" swiped out of recents, which is the case most likely to fail:
                  the Activity is gone and anything the screen was driving with it.
                  `am kill` is the closest faithful equivalent that does not need a
                  gesture calibrated per device -- it stops the process while
                  leaving the app installed, enabled and its services restartable,
                  which is what a swipe does. It is NOT `force-stop`: that also
                  puts the app in the stopped state, where it receives no
                  broadcasts at all until the user launches it again, and would
                  prove something harsher than a swipe.

    Deliberately not Doze. That is a different question (deferred wakeups) from
    this one (does a backgrounded app notify at all), and a scenario that conflated
    them could not say which had failed.
    """
    if how not in ("home", "recents"):
        raise SystemExit(f"background takes home|recents, not {how!r}")
    subprocess.run(["adb", "-s", serial, "shell", "input", "keyevent", "3"],
                   capture_output=True, text=True, timeout=30)
    time.sleep(1)
    if how == "recents":
        subprocess.run(["adb", "-s", serial, "shell", "am", "kill", package],
                       capture_output=True, text=True, timeout=30)
        # `am kill` is refused for a foreground-importance process, silently. The
        # app runs a foreground service, so check rather than assume: a scenario
        # that believed the process was gone would be testing the `home` case
        # twice and reporting it as the harder one.
        time.sleep(2)
        pid = subprocess.run(["adb", "-s", serial, "shell", "pidof", package],
                             capture_output=True, text=True, timeout=30).stdout.strip()
        if pid:
            print(f"    note: {package} still running as pid {pid} after `am kill` — "
                  f"a foreground service keeps it alive, so this is the HOME case, "
                  f"not a swipe. Asserted behaviour is unchanged; the label is.")
    time.sleep(2)


def airplane(serial, state):
    """Turn a device's radios off or on.

    Narrow on purpose. A scenario needs to make a peer unreachable to test what
    the other side says about it, and the alternative -- a general `shell`
    action -- would let any scenario file run anything on somebody's phone. This
    does one thing, to one setting, and a scenario that uses it is expected to
    turn it back on in its last step.

    `cmd connectivity airplane-mode` exists from API 30; older devices take the
    settings write plus a broadcast, which needs root and is not attempted here.
    """
    if state not in ("on", "off"):
        raise SystemExit(f"airplane takes on|off, not {state!r}")
    r = subprocess.run(["adb", "-s", serial, "shell", "cmd", "connectivity",
                        "airplane-mode", "enable" if state == "on" else "disable"],
                       capture_output=True, text=True, timeout=60)
    time.sleep(6)
    got = subprocess.run(["adb", "-s", serial, "shell", "settings", "get",
                          "global", "airplane_mode_on"],
                         capture_output=True, text=True, timeout=30).stdout.strip()
    want = "1" if state == "on" else "0"
    if got != want:
        raise SystemExit(
            f"airplane mode on {serial} is {got!r}, wanted {want!r} "
            f"({r.stderr.strip() or 'no error reported'}). Restore it by hand before "
            f"trusting anything else: adb -s {serial} shell cmd connectivity airplane-mode disable")
    return got


def fill(label, role, bind, step_no):
    """Substitute `{placeholder}` in a label from the run's bindings.

    Some labels cannot live in a scenario file because they differ per device.
    A group with no name renders as its member list, and that list excludes
    self, so the same group reads differently on every phone. A contact's name
    is the same kind of thing. Both are bound at run time, per role:
    `{group}` reads `--host-group`, `{peer_name}` reads `--host-peer-name`,
    falling back to the unprefixed `--peer-name` when every role shares it.
    """
    if not label or "{" not in label:
        return label
    for ph in set(re.findall(r"\{([a-z_]+)\}", label)):
        # `{random_id}` is minted by the run, not passed in. The outbox only
        # engages for a peer the daemon still lists as `invited`, and an
        # established contact's conversation is live forever after, so a
        # repeatable test needs an account that has never answered and never
        # will. One per run, so runs cannot collide.
        if ph == "random_id" and "random_id" not in bind:
            bind["random_id"] = secrets.token_hex(20)
        # A short per-run token, for where a 40-hex id would be unreadable -- a
        # message body a human may later read on the device, for instance. Same
        # purpose as random_id: an assertion must be able to recognise this run's
        # own evidence and not an earlier run's.
        if ph == "token" and "token" not in bind:
            bind["token"] = secrets.token_hex(3)
        for key in (f"{role}_{ph}", ph):
            if key in bind:
                label = label.replace("{" + ph + "}", bind[key])
                break
        else:
            raise SystemExit(
                f"step {step_no} needs {ph!r} on {role}: pass --{role}-{ph.replace('_', '-')} \"...\"")
    return label


def tap_steady(serial, label, scope=None, index=None, timeout=12.0, scroll=False,
               owned_proof=None):
    """Tap a label that should already be on screen, retrying until it is.

    `uiprobe.tap` scrolls when it cannot find a label, which is right for a list
    and wrong here: the in-call controls auto-hide after about two seconds, so a
    label that is merely *late* looked missing, and the search for it scrolled
    the screen out from under the next step. Three taps failed this way in one
    afternoon; one of them scrolled a conversation list, and one landed in
    Settings because the caller fell back to a stale coordinate.

    So: retry on a fresh dump each time, and report the honest reason on
    timeout rather than the scroll count.

    `scroll=True` is the opposite case and has to be asked for by the step.
    A conversation list legitimately needs scrolling to reach a row below the
    fold, and refusing to scroll there fails just as confidently and just as
    wrongly. Which one a label needs is a property of the screen, not of the
    runner, so the scenario says.
    """
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            return uiprobe.tap(serial, label, scope, index=index, scroll=scroll,
                               owned_proof=owned_proof)["point"]
        except SystemExit as e:
            last = e
            time.sleep(0.6)
    raise SystemExit(f"{label!r} never appeared within {timeout:.0f}s ({last})")


class Result:
    def __init__(self):
        self.rows = []

    def add(self, n, role, verdict, what, detail=""):
        self.rows.append((n, role, verdict, what, detail))
        # Printed as it happens as well as in the summary: a device run is slow
        # enough that a silent terminal is indistinguishable from a hung one.
        print(f"   {n:>3} {verdict:<6} {role:<6} {what[:70]}", flush=True)

    def report(self, task):
        print()
        print(f"  TASK  {task}")
        print()
        for n, role, verdict, what, detail in self.rows:
            mark = {"ok": "  ok  ", "KNOWN": " known", "FAIL": " FAIL ",
                    "FIXED": " FIXED", "did": "  ..  ", "DRY": "  dry "}.get(verdict, verdict)
            line = f" {n:>3} {mark} {role:<6} {what}"
            print(line if not detail else f"{line}\n              {detail}")
        bad = [r for r in self.rows if r[2] == "FAIL"]
        known = [r for r in self.rows if r[2] == "KNOWN"]
        fixed = [r for r in self.rows if r[2] == "FIXED"]
        print()
        for n, role, _, what, _ in fixed:
            # Said loudly on purpose. A known_fail that starts passing is the
            # one result nobody is watching for, and leaving the marker on
            # would turn a real fix into a permanent asterisk.
            print(f"  FIXED — step {n} ({role}) passed, and is marked known_fail. "
                  f"Drop the marker:\n           {what}")
        if fixed:
            print()
        if bad:
            print(f"  FAILED — {len(bad)} assertion(s) broke, "
                  f"{len(known)} known defect(s) still failing as predicted")
        else:
            print(f"  passed — {len(known)} known defect(s) still failing as predicted"
                  + (f", {len(fixed)} now FIXED" if fixed else ""))
        return 1 if bad else 0


SHOTS = Path("/tmp/claude-1000/s/776382754260/scratchpad/shots")


def _switcher_open(serial):
    """True while the account-switcher sheet is up.

    Keyed on the sheet's own furniture -- its close affordance and drag handle --
    which exist nowhere else. NOT on "Konto auswaehlen": that is also the
    collapsed avatar's description on the conversation list, so it is there
    whether the sheet is open or shut, and keying on it would read every screen
    as "sheet open".
    """
    xml = Path(uiprobe.snap(serial, "_switcher", shot=False)).read_text(
        encoding="utf-8", errors="replace")
    return "Tabelle schlie" in xml or "Ziehpunkt" in xml


def _close_switcher(serial):
    """Shut the account switcher, and prove it shut.

    Written after this reader moved BOTH phones onto the owner's real accounts
    on 2027-01-01. The old version tapped the close affordance and assumed it
    landed. When the tap missed, the sheet stayed up, and a LATER tap -- the
    next step's, or the next call's -- landed on an account row and switched
    the account. A reader that can change what it reads is a bad reader.

    So: verify, retry, and abort the run rather than return with the sheet open.
    """
    for _ in range(3):
        if not _switcher_open(serial):
            return
        try:
            uiprobe.tap(serial, "Tabelle schlie\u00dfen", None, index=0)
        except SystemExit:
            pass
        time.sleep(1.5)
    if _switcher_open(serial):
        # BACK is forbidden everywhere else in this harness: from the app's top
        # screen it quits Jami and exposes whatever is behind it, which on the
        # owner's personal phone has included their wallet. It is safe HERE and
        # only here because the dump just proved a modal sheet is up, and BACK
        # dismisses that sheet instead of leaving the app.
        uiprobe.adb(serial, "shell", "input", "keyevent", "BACK")
        time.sleep(1.5)
    if _switcher_open(serial):
        raise SystemExit(
            f"refused to continue: the account switcher is still open on {serial}. "
            "A later tap would land on an account row and switch accounts, so this "
            "stops here rather than risk touching the wrong one.")


def current_account(serial):
    """Which account is active, read from the account switcher.

    The switcher lists the CURRENT account first. That is not a guess: the
    reference client's `currentAccount` setter reorders the list, and it was
    measured here on 2027-01-01 by switching and re-reading, across a restart,
    in both directions.

    Opens the sheet, reads it, and closes it again via [_close_switcher], which
    PROVES the sheet shut -- see there for why that matters -- so a scenario can
    assert the active account between steps without being left on a modal.

    Returns the name, or None when the sheet could not be read. Account names
    are the text entries between the "Konto auswählen" header and the
    "create account" row, with fingerprints, presence words and avatar
    initials filtered out -- those are decoration, not identity.
    """
    try:
        uiprobe.tap(serial, "Konto auswählen", None, index=0)
    except SystemExit:
        return None
    time.sleep(2.5)
    xml = Path(uiprobe.snap(serial, "_account", shot=False)).read_text(
        encoding="utf-8", errors="replace")
    names = []
    for m in re.finditer(r'text="([^"]*)"', xml):
        t = m.group(1).strip()
        if not t or re.fullmatch(r"[0-9a-f]{40}", t):
            continue
        if t in ("Online", "Offline", "Abwesend") or len(t) <= 2:
            continue
        if t.startswith("Konto auswählen") or t.startswith("Erstellen Sie"):
            continue
        names.append(t)
    _close_switcher(serial)
    return names[0] if names else None


def shade(serial, how="open"):
    """Open or close the notification shade.

    Narrow on purpose, in the style of `airplane` and `background`: a general
    `shell` action would let any scenario file run anything on somebody's
    phone. Only needed because an unexpanded shade is invisible to a UI dump,
    so a notification cannot be TAPPED without opening it first -- reading one
    goes through jami_notifications() instead, which needs no interaction.
    """
    cmd = "expand-notifications" if how == "open" else "collapse"
    subprocess.run(["adb", "-s", serial, "shell", "cmd", "statusbar", cmd],
                   capture_output=True, text=True, timeout=30)
    time.sleep(1.5)


def shoot(serial, role, n, run_id):
    """Capture the device an assertion failed on, TWICE, by two routes.

    uiprobe.snap gives the ui dump beside its screenshot, which is what makes a
    failure diagnosable -- the labels it actually saw. A plain `screencap` is
    taken as well, deliberately redundant: the dump is the useful artefact and
    the raw png is the one that still exists when uiprobe's own capture is the
    thing that broke. A screenshot is worthless if it is missing exactly when
    something went wrong, which is the only time anybody looks for it."""
    out = []
    try:
        out.append(str(uiprobe.snap(serial, f"{n:02d}_{role}_FAIL", run=run_id, shot=True)))
    except Exception as e:
        out.append(f"(uiprobe snap failed: {type(e).__name__})")
    try:
        SHOTS.mkdir(parents=True, exist_ok=True)
        png = SHOTS / f"{run_id}_{n:02d}_{role}.png"
        r = subprocess.run(["adb", "-s", serial, "exec-out", "screencap", "-p"],
                           capture_output=True, timeout=60)
        if r.returncode == 0 and r.stdout:
            png.write_bytes(r.stdout)
            out.append(str(png))
        else:
            out.append("(screencap returned nothing)")
    except Exception as e:
        out.append(f"(screencap failed: {type(e).__name__})")
    return " + ".join(out)


def expand_repeats(steps, depth=0):
    """Flatten `{"do": "repeat", "times": n, "steps": [...]}` into n copies.

    A defect whose failure mode is *flakiness* cannot be guarded by a scenario
    that does the thing once. The presence dot failed about one cold entry in
    four, so a single pass would have reported green on three runs out of four
    while the bug was fully present. Repeating is the assertion.

    Flattened rather than executed recursively, so step numbering, screenshots
    and the final report stay exactly as they are for every other scenario, and
    a failure names the iteration it happened in.
    """
    if depth > 4:
        raise SystemExit("repeat nested more than 4 deep; that is almost certainly a mistake")
    out = []
    for step in steps:
        if step.get("do") != "repeat":
            out.append(step)
            continue
        times = int(step.get("times", 1))
        if times < 1:
            raise SystemExit(f"repeat needs times >= 1, got {times}")
        inner = expand_repeats(step.get("steps", []), depth + 1)
        if not inner:
            raise SystemExit("repeat has no steps")
        for n in range(1, times + 1):
            for st in inner:
                copy = dict(st)
                tag = f"[{n}/{times}]"
                copy["note"] = f"{tag} {st.get('note') or st.get('label') or st.get('pattern') or st.get('query') or st.get('find') or ''}".strip()
                out.append(copy)
    return out


def run(name, bind, dry=False):
    sc = load(name)
    sc = dict(sc, steps=expand_repeats(sc["steps"]))
    res = Result()
    run_id = f"scenario-{name}-{time.strftime('%H%M%S')}"

    missing = [r for r in sc.get("roles", []) if r not in bind]
    if missing:
        raise SystemExit(f"scenario {name!r} needs role(s) {missing}: pass --<role> <serial>")

    print(f"\n  {sc['task']}\n")
    for p in sc.get("preconditions", []):
        print(f"  precondition: {p}")
    if sc.get("preconditions"):
        print()

    if not dry:
        if sc.get("restart", True):
            for role in sc.get("roles", []):
                print(f"  restarting the app on {role} ({bind[role]})", flush=True)
                uiprobe.launch(bind[role], "jami")
        # Cleared AFTER the restart, so the buffer holds this run and not the
        # start-up noise of the app it replaced.
        for role in sc.get("roles", []):
            logcat_clear(bind[role])

    stop_run = False  # set by a failed precondition; see the `account` assertion
    for i, step in enumerate(sc["steps"], 1):
        role = step.get("role", "")
        serial = bind.get(role)
        what = (step.get("note") or step.get("label") or step.get("pattern")
                or step.get("query") or step.get("find", ""))
        if dry:
            # Resolve placeholders here too. A dry run exists to catch a missing
            # binding before any device is touched, and printing a literal
            # `{peer_name}` back at the operator does the opposite.
            if "label" in step:
                what = fill(step["label"], role, bind, i)
            elif "pattern" in step:
                # Patterns too: `{peer_name}` inside one would otherwise print
                # back unresolved and read as a binding that is missing when it
                # is not, or hide one that really is. `fill` only touches
                # `{lower_case}` placeholders, so a regex quantifier such as
                # `\d{3}` passes through untouched.
                what = fill(step["pattern"], role, bind, i)
            res.add(i, role, "DRY", what)
            continue

        kind = step.get("assert")
        try:
            # Labels in assertions get the same run-time substitution as labels
            # in actions: a scenario should be able to say `{group}` wherever a
            # label is read, not only where one is tapped.
            if "label" in step:
                step = dict(step, label=fill(step["label"], role, bind, i))
            # Placeholders in what an assertion EXPECTS, not only in labels. A
            # scenario that writes a fixed string cannot tell its own row from one
            # an earlier run abandoned: this assertion passed while a leftover
            # "outbox-scenario" row sat in the table, and would equally have passed
            # with this run's row still there. Per-run values are what make
            # "the row is gone" mean this run's row.
            for key in ("expect", "expect_none"):
                if key in step:
                    step = dict(step, **{key: fill(step[key], role, bind, i)})

            if kind == "log":
                ok, seen, sample = await_log(
                    serial, step["pattern"], step.get("within", 25),
                    step.get("count", 1))
                detail = sample if sample else f"no line matched {step['pattern']!r}"
                if ok:
                    res.add(i, role, "FIXED" if step.get("known_fail") else "ok",
                            what, detail)
                elif step.get("known_fail"):
                    res.add(i, role, "KNOWN", what,
                            f"{step['known_fail']} — saw {seen}, wanted {step.get('count',1)}"
                            f"\n              shot: {shoot(serial, role, i, run_id)}")
                else:
                    res.add(i, role, "FAIL", what,
                            f"saw {seen}, wanted {step.get('count',1)}; {detail}"
                            f"\n              shot: {shoot(serial, role, i, run_id)}")
            elif kind == "account":
                # The precondition that keeps a run off the owner's real
                # accounts. Nothing else checks it: before this, a run started
                # with the wrong account active would silently exercise
                # `unitedhumans` / `peace4us` and look like a pass.
                want = fill(step["label"], role, bind, i)
                got = current_account(serial)
                if got == want:
                    res.add(i, role, "FIXED" if step.get("known_fail") else "ok",
                            what, f"active account is {got!r}")
                else:
                    # ABORT, not just a red line. This was a real trap: the
                    # first version only recorded the failure, and the run
                    # carried on and created a conversation under whatever
                    # account WAS active -- the exact thing the precondition
                    # exists to prevent. Measured 2027-01-01.
                    stop_run = True
                    if got is None:
                        # Not the same failure, and saying "wanted X, got None"
                        # reads as the wrong account when it is really an
                        # unreadable one: the switcher lives on the conversation
                        # list, and the app restores its last screen. Put a
                        # `launch` ahead of this assertion.
                        why_not = ("could not read the account switcher (is this phone "
                                   "on the conversation list? put a `launch` step before "
                                   f"this one) — wanted {want!r}")
                    else:
                        why_not = (f"active account is {got!r}, wanted {want!r}")
                    res.add(i, role, "FAIL", what,
                            f"{why_not} — stopping the run rather than touching "
                            f"the wrong account"
                            f"\n              shot: {shoot(serial, role, i, run_id)}")
            elif kind == "notification":
                # Reads the shade rather than the app window -- see
                # jami_notifications(). Jami's notifications only.
                ok, detail = await_notification(
                    serial, fill(step["pattern"], role, bind, i), step.get("within", 30))
                if ok:
                    res.add(i, role, "FIXED" if step.get("known_fail") else "ok", what, detail)
                elif step.get("known_fail"):
                    res.add(i, role, "KNOWN", what,
                            f"{step['known_fail']} — shade held: {detail}"
                            f"\n              shot: {shoot(serial, role, i, run_id)}")
                else:
                    res.add(i, role, "FAIL", what,
                            f"no Jami notification matched; shade held: {detail}"
                            f"\n              shot: {shoot(serial, role, i, run_id)}")
            elif kind == "see":
                if step.get("near"):
                    deadline = time.time() + float(step.get("within", 15))
                    ok, detail = label_near(serial, step["label"], fill(step["near"], role, bind, i))
                    while not ok and time.time() < deadline:
                        time.sleep(1.5)
                        ok, detail = label_near(serial, step["label"], fill(step["near"], role, bind, i))
                else:
                    ok = await_label(serial, step["label"], step.get("within", 15))
                if ok:
                    res.add(i, role, "FIXED" if step.get("known_fail") else "ok", what)
                elif step.get("known_fail"):
                    res.add(i, role, "KNOWN", what,
                            f"{step['known_fail']} — {step['label']!r} never appeared"
                            f"\n              shot: {shoot(serial, role, i, run_id)}")
                else:
                    res.add(i, role, "FAIL", what,
                            f"{step['label']!r} never appeared"
                            f"\n              shot: {shoot(serial, role, i, run_id)}")
            elif kind == "no_log":
                # The opposite of `log`: a pattern that must NOT appear. Waits
                # first, because the thing most worth asserting the absence of
                # is a crash, and a crash lands a moment AFTER the action that
                # caused it -- asserting immediately would pass before the
                # tombstone is written.
                time.sleep(float(step.get("within", 10)))
                hits = [l for l in logcat_dump(serial).splitlines()
                        if re.search(step["pattern"], l)]
                if not hits:
                    res.add(i, role, "FIXED" if step.get("known_fail") else "ok", what)
                else:
                    detail = (f"{len(hits)} line(s) matched {step['pattern']!r}, first:"
                              f"\n              {hits[0].strip()}"
                              f"\n              shot: {shoot(serial, role, i, run_id)}")
                    res.add(i, role, "KNOWN" if step.get("known_fail") else "FAIL",
                            what,
                            (f"{step['known_fail']} — " + detail) if step.get("known_fail")
                            else detail)
            elif kind == "absent":
                if step.get("near"):
                    # Give it the full window to appear before declaring it absent,
                    # exactly as `expect_none` does for the database.
                    time.sleep(float(step.get("within", 6)))
                    present, why_near = label_near(
                        serial, step["label"], fill(step["near"], role, bind, i))
                    ok = not present
                else:
                    ok = not await_label(serial, step["label"], step.get("within", 6))
                    why_near = None
                if ok:
                    res.add(i, role, "FIXED" if step.get("known_fail") else "ok", what,
                            why_near)
                else:
                    detail = ((f"{why_near}\n              " if why_near else "")
                              + f"{step['label']!r} was on screen and should not be"
                              f"\n              shot: {shoot(serial, role, i, run_id)}")
                    # A dialog this assertion catches is usually also IN THE WAY:
                    # Telecom's covers the app on the Huawei, and anything the
                    # scenario does on that device afterwards taps through to
                    # whatever is behind it. `recover` dismisses it, AFTER the
                    # screenshot, so the evidence is kept and the run can go on.
                    # The recovery is reported, never silent -- a run that
                    # quietly tidied away the thing it was testing for would be
                    # worse than one that stalled.
                    if step.get("recover"):
                        try:
                            uiprobe._act(serial, "tap", step["recover"], None, None)
                            detail += f"\n              recovered: tapped {step['recover']!r} to clear it"
                        except SystemExit as e:
                            detail += f"\n              recovery failed: {e}"
                    res.add(i, role, "KNOWN" if step.get("known_fail") else "FAIL",
                            what,
                            (f"{step['known_fail']} — " + detail) if step.get("known_fail")
                            else detail)
            elif kind == "file":
                # Same shape as `db`: poll for presence, wait the window out for
                # absence. A transfer lands asynchronously, so the file is often a
                # second or two behind the event that announced it.
                pat = step.get("expect") or step.get("expect_none")
                negative = "expect_none" in step
                window = float(step.get("timeout", 25))
                if negative:
                    time.sleep(window)
                    out = file_rows(serial, step["find"], step.get("package", "net.jami.android"))
                    hit = bool(re.search(pat, out))
                else:
                    end, out, hit = time.time() + window, "", False
                    while time.time() < end:
                        out = file_rows(serial, step["find"], step.get("package", "net.jami.android"))
                        hit = bool(re.search(pat, out))
                        if hit:
                            break
                        time.sleep(2.0)
                good = (not hit) if negative else hit
                found = "\n              ".join(out.strip().splitlines()[:4]) or "(nothing)"
                if good:
                    res.add(i, role, "FIXED" if step.get("known_fail") else "ok", what,
                            None if negative else found)
                else:
                    detail = (f"{'still there' if negative else 'never appeared'}: {pat!r}"
                              f"\n              found: {found}")
                    res.add(i, role, "KNOWN" if step.get("known_fail") else "FAIL", what,
                            (f"{step['known_fail']} — " + detail) if step.get("known_fail") else detail)
            elif kind == "db":
                # Poll: the app writes asynchronously, so a row can be a moment
                # behind the action that caused it. `expect` is a regex matched
                # against the query's output; `expect_none` asserts the opposite,
                # and waits the full window first, because proving a row is gone
                # means giving it time to appear.
                pat = step.get("expect") or step.get("expect_none")
                negative = "expect_none" in step
                window = float(step.get("timeout", 20))
                if negative:
                    time.sleep(window)
                    out = db_rows(serial, step["query"], step.get("package", "net.jami.android"))
                    hit = bool(re.search(pat, out))
                else:
                    end, out, hit = time.time() + window, "", False
                    while time.time() < end:
                        out = db_rows(serial, step["query"], step.get("package", "net.jami.android"))
                        hit = bool(re.search(pat, out))
                        if hit:
                            break
                        time.sleep(1.5)
                good = (not hit) if negative else hit
                rows = "\n              ".join(out.strip().splitlines()[:4]) or "(no rows)"
                if good:
                    res.add(i, role, "FIXED" if step.get("known_fail") else "ok", what,
                            None if negative else f"{rows}")
                else:
                    detail = (f"{'still present' if negative else 'never matched'}: {pat!r}"
                              f"\n              rows: {rows}")
                    res.add(i, role, "KNOWN" if step.get("known_fail") else "FAIL", what,
                            (f"{step['known_fail']} — " + detail) if step.get("known_fail") else detail)
            elif kind:
                raise SystemExit(f"step {i}: unknown assert {kind!r}")
            else:
                action = step["do"]
                # A group with no name renders as its member list, which differs
                # on every device because the list excludes self. So the label
                # cannot live in the scenario; it is bound per role at run time.
                lbl = step.get("label")
                lbl = fill(lbl, role, bind, i)
                # `owned` is a step's proof that a DENY-listed target belongs to
                # this run -- normally `{token}`, which is minted per run, so a
                # conversation that already existed cannot carry it. Filled like
                # a label, and passed only to `tap`. See uiprobe.tap().
                owned = fill(step.get("owned"), role, bind, i)
                step = dict(step, label=lbl)
                if action == "wait":
                    time.sleep(float(step.get("seconds", 3)))
                elif action == "airplane":
                    airplane(serial, step.get("state", "off"))
                elif action == "background":
                    background(serial, step.get("how", "home"))
                elif action == "shade":
                    shade(serial, step.get("how", "open"))
                elif action == "clear_log":
                    # Open a fresh log window mid-run, so a later `log` assertion
                    # can only match something that happens AFTER this point.
                    #
                    # Needed because a swarm announces a commit to its author too:
                    # the sender gets its own message back as onMessageReceived. A
                    # round-trip scenario that asserted that pattern on the sender
                    # after the reply was sent matched the sender's OWN earlier
                    # message and passed while proving nothing -- caught on
                    # 2027-01-01 by noticing the two roles logged the same msgId.
                    logcat_clear(serial)
                elif action == "long_press":
                    long_press(serial, lbl, step.get("scope"), step.get("index"),
                               float(step.get("timeout", 12)),
                               scroll=bool(step.get("scroll", False)))
                elif action == "tap":
                    tap_steady(serial, step.get("label"), step.get("scope"),
                               step.get("index"), float(step.get("timeout", 12)),
                               bool(step.get("scroll", False)), owned_proof=owned)
                else:
                    uiprobe._act(serial, action, step.get("label"),
                                 step.get("scope"), step.get("index"))
                res.add(i, role, "did", what)
        except SystemExit as e:
            res.add(i, role, "FAIL", what, str(e).replace("\n", " "))
            break
        except Exception as e:  # a device going away should not look like a defect
            res.add(i, role, "FAIL", what, f"{type(e).__name__}: {e}")
            break
        if stop_run:
            break

    return res.report(sc["task"])


def main(argv):
    if not argv or argv[0] in ("-h", "--help"):
        print(__doc__)
        return 0
    cmd = argv[0]
    if cmd == "list":
        for n in names():
            sc = load(n)
            print(f"  {n}\n      {sc['task']}")
        return 0
    if cmd == "show":
        print(json.dumps(load(argv[1]), indent=1, ensure_ascii=False))
        return 0
    if cmd == "run":
        name, rest, bind, dry = argv[1], argv[2:], {}, False
        i = 0
        while i < len(rest):
            a = rest[i]
            if a == "--dry-run":
                dry = True
                i += 1
            elif a.startswith("--"):
                # --peer1-group reads better on a command line than
                # --peer1_group; the lookup key is the underscored one.
                bind[a[2:].replace("-", "_")] = rest[i + 1]
                i += 2
            else:
                raise SystemExit(f"unexpected argument {a!r}")
        return run(name, bind, dry)
    raise SystemExit(f"unknown command {cmd!r}")


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
