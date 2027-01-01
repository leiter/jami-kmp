#!/usr/bin/env python3
"""
uiprobe - drive and inspect the Jami app over adb by *semantic label*, not by
remembered coordinates.

Ported from the newverse project (scripts/uiprobe), where the rule below was
measured rather than guessed. See doc/guides/ui-automation-by-label.md there,
and doc/device-testing.md here.

Why this exists
---------------
Compose publishes its semantics into the accessibility tree, so
`uiautomator dump` returns every on-screen node with absolute pixel bounds.
But the clickable node is often an anonymous `android.view.View` with empty
`resource-id`, `text` and `content-desc`; the labels live on separate,
*non-clickable* descendant nodes.

So the resolution rule everything here is built on is:

    label node  ->  nearest clickable ancestor  ->  centre of its bounds

Coordinates are therefore DERIVED at run time from a fresh dump, never
replayed from a recording. In this project three devices make that decisive:

    Pixel 7a   1080x2400 @420dpi   Android 17
    Pixel 2    1080x1920 @420dpi   Android 11
    BAH_L09    1200x1920 @272dpi   Android 7.0  (~706dp wide - tablet layout)

The tablet is a different density AND wide enough for a different Compose
branch, so a stored pixel table would be wrong on two devices out of three.

Where a label appears more than once (a contact name sits on every row), a
scope disambiguates it:

    uiprobe.py tap <serial> "Send" "Alice"

Scope is found first up the node tree, then geometrically, by testing whether
the target's CENTRE lies inside another labelled target's box.

Text input
----------
`adb shell input text` cannot send non-ASCII. `type` refuses non-ASCII rather
than send a half-typed string.

Safety
------
`tap` refuses anything matching DENY - account deletion, device revocation,
leaving or deleting a conversation, blocking or removing a contact. The
devices hold account keys that this machine cannot all restore.

The one way past it is `--owned <proof>` (`owned_proof=` in code): a string
that must be visible on the same screen as the denied label. A scenario passes
its run `{token}`, which is minted per run, so a conversation that already
existed cannot carry it and a mistargeted tap fails the check instead of
leaving somebody's real conversation. See `tap()` for the four conditions.

**The standing precondition, decided by the owner on 2027-01-01:** scenarios
work only under NAMED TEST ACCOUNTS, two per phone, so that everything they
create is test data whose loss does not matter. That is what makes relaxing
the guard reasonable at all. It does not extend to ACCOUNT-level destruction -
deleting an account, revoking a device, exporting or re-passwording one - which
stays denied everywhere, because an account key is not "created test data" and
this machine cannot restore them all.
"""

import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
RUNS = REPO / "tmp" / "uiprobe"
FLOWS = Path(__file__).resolve().parent / "flows"

# Labels whose text changes by the hour, the day or the contents of the basket.
# They are still captured in a flow, but never asserted on replay.
VOLATILE = [
    # The devices run de-DE, so the app renders German for every key that has a
    # translation. The feeds keys have none (no values-de entry), so the feeds
    # screens come up in English on the same device. Both languages below.
    r"\d{1,2}:\d{2}",                      # clock times on every message
    r"\d{1,2}[./]\d{1,2}[./]\d{2,4}",      # dates on separators
    r"\b(Today|Yesterday|Just now)\b",
    r"\b(Heute|Gestern|Gerade eben)\b",
    r"\b\d+\s+(second|minute|hour|day|week|month|year)s?\b",
    # German relative ages as the conversation list prints them: "1 Wo.", "5 Wo."
    r"\b\d+\s*(Sek|Min|Std|Tag|Tage|Tagen|Wo|Mon|Jahr|Jahre)\.?\b",
    r"\bago\b",
    # Counts move as messages, comments and invitations arrive.
    r"^\(?\d+\)?$",
    r"\b\d+ (new )?(message|reply|replies|comment|member|participant|invitation)s?\b",
    r"\b\d+ (Nachricht|Nachrichten|Antwort|Antworten|Kommentar|Kommentare|Mitglied|Mitglieder|Teilnehmer|Einladung|Einladungen)\b",
    r"\b\d+ (unread|selected|ungelesen|ausgewählt)\b",
    # Connection and sync state flips on its own.
    r"\b(Connecting|Connected|Disconnected|Offline|Online|Syncing|Searching|Trying)\b",
    r"\b(Verbinde|Verbunden|Getrennt|Synchronisier|Suche)\w*\b",
    r"\b(Sending|Sent|Delivered|Read|Failed)\b",
    r"\b(Senden|Gesendet|Zugestellt|Gelesen|Fehlgeschlagen)\b",
    # Call history lines on the conversation list change with every call.
    r"Anruf",
    # The messages this harness types carry a counter to tell runs apart.
    r"probe-\d+",
]


# Personal data. Dumps of the profile and checkout screens carry the buyer's
# email, phone and street in clear text. These labels are dropped outright --
# not redacted -- so a flow file committed to the repo holds none of it, and no
# step ever asserts on someone's personal details.
PRIVATE = [
    r"[^@\s]+@[^@\s]+\.[a-z]{2,}",          # email
    r"^\+?[\d][\d \-/()]{5,}$",             # phone number
    # A Jami account fingerprint or conversation id is 40 hex characters, and
    # it identifies the person holding the device. Two of these three devices
    # carry the user's own accounts, so fingerprints are dropped from flow
    # files outright rather than redacted.
    r"\b[0-9a-fA-F]{40}\b",
    r"\bjami:[0-9a-fA-F]{40}\b",
    r"\bring:[0-9a-fA-F]{40}\b",
]


def private(label):
    return any(re.search(p, label) for p in PRIVATE)


def volatile(label):
    if any(re.search(p, label) for p in VOLATILE):
        return True
    # Id-shaped: one word, no spaces, and a capital somewhere other than the
    # first letter — "xZZTYlPZ", an order id. German labels capitalise only the
    # first letter of a word, so "Bestellen" and "Abholdatum" are not caught.
    return bool(re.fullmatch(r"\S{6,}", label)
                and re.search(r"[a-z]", label)
                and re.search(r"[A-Z]", label[1:]))

# The last tap authorised past DENY, per device: {serial: (proof, when)}.
# Read by tap() so a confirmation dialog that does not name its target can
# still be confirmed. Short-lived by design.
_LAST_OWNED = {}

# Labels that must never be tapped. Matched case-insensitively as substrings.
DENY = [
    # Matched case-insensitively as substrings, so the German entries also
    # catch their inflected forms. The devices run de-DE; the feeds screens
    # come up in English because those keys have no translation, so both
    # languages are listed throughout.
    #
    # Account loss. Device A and B hold the user's own accounts; only device C
    # runs a fixture whose archive this machine still has.
    "delete account", "remove account", "delete this account",
    "konto löschen", "konto entfernen", "dieses konto löschen",
    "sign out", "log out", "logout", "abmelden", "ausloggen",
    # A revoked device cannot be un-revoked, and the account's other devices
    # are not all on this desk.
    "revoke", "unlink device", "remove device",
    "widerrufen", "gerät entfernen", "gerät trennen",
    # Conversation destruction. Leaving a swarm is one-way: rejoining needs a
    # fresh invitation from the other side.
    "leave conversation", "leave group", "leave feed", "leave this",
    "verlassen",
    "delete conversation", "delete group", "delete feed",
    "unterhaltung löschen", "gruppe löschen", "feed löschen",
    # "leeren" (empty) and "löschen" (delete) are both used by this UI: the feed
    # options menu says "Verlauf leeren" while other screens say "löschen".
    # Measured on device A, 2026-12-28 — the first list only had "löschen".
    "clear history", "clear conversation", "verlauf löschen", "verlauf leeren",
    # Blocking and contact removal are local but need the peer to re-invite.
    # "block" also catches the German "blockieren" as a substring.
    "block", "unblock", "remove contact", "delete contact",
    "kontakt entfernen", "kontakt löschen",
    # Message deletion destroys the very state these runs are checking.
    "delete message", "unsend", "remove message",
    "nachricht löschen", "nachricht entfernen",
    # Exporting writes the account key to shared storage.
    "export account", "backup account",
    "konto exportieren", "konto sichern", "sicherung erstellen",
    # Changing the password re-encrypts the archive, invalidating the copy in
    # e2e-runner/harness-memory.
    "change password", "set password",
    "passwort ändern", "passwort festlegen",
    # A factory-reset style entry in settings.
    "reset", "factory", "zurücksetzen",
]


# --------------------------------------------------------------------------
# adb
# --------------------------------------------------------------------------

def adb(serial, *args, binary=False):
    cmd = ["adb", "-s", serial, *args]
    r = subprocess.run(cmd, capture_output=True)
    if binary:
        return r.stdout
    return r.stdout.decode("utf-8", "replace")


def devices():
    out = subprocess.run(["adb", "devices"], capture_output=True, text=True).stdout
    return [l.split()[0] for l in out.splitlines()[1:] if l.strip().endswith("device")]


def envelope(serial):
    """Everything a coordinate is only meaningful relative to."""
    g = lambda p: adb(serial, "shell", "getprop", p).strip()
    size = adb(serial, "shell", "wm", "size").strip()
    dens = adb(serial, "shell", "wm", "density").strip()
    w = h = None
    m = re.search(r"(\d+)x(\d+)", size)
    if m:
        w, h = int(m.group(1)), int(m.group(2))
    md = re.search(r"(\d+)", dens)
    return {
        "serial": serial,
        "model": g("ro.product.model"),
        "android": g("ro.build.version.release"),
        "sdk": g("ro.build.version.sdk"),
        "width_px": w,
        "height_px": h,
        "density_dpi": int(md.group(1)) if md else None,
        "font_scale": adb(serial, "shell", "settings", "get", "system", "font_scale").strip(),
        "locale": g("persist.sys.locale") or g("ro.product.locale"),
        "captured_at": time.strftime("%Y-%m-%dT%H:%M:%S"),
    }


def foreground(serial):
    out = adb(serial, "shell", "dumpsys", "activity", "activities")
    m = re.search(r"topResumedActivity.*?\{[^}]*? ([\w.]+/[\w.$]+)", out)
    if not m:
        m = re.search(r"mResumedActivity.*?\{[^}]*? ([\w.]+/[\w.$]+)", out)
    return m.group(1) if m else None


# --------------------------------------------------------------------------
# capture
# --------------------------------------------------------------------------

def snap(serial, name, run=None, shot=True):
    """Dump the hierarchy (and a screenshot) and pull both. Returns the xml path."""
    out = RUNS / (run or serial)
    out.mkdir(parents=True, exist_ok=True)
    remote = f"/sdcard/nv_uiprobe_{name}.xml"
    # A dump fails for reasons that pass: an animation still running, the screen
    # asleep, uiautomator itself restarting. Only a run of failures is real, so a
    # whole suite is never lost to one bad moment.
    res = ""
    for attempt in range(4):
        if attempt:
            time.sleep(1.5 * attempt)
            adb(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
        res = adb(serial, "shell", "uiautomator", "dump", remote)
        if "dumped to" in res:
            break
        # An indefinite animation keeps the accessibility tree from going idle;
        # the compressed dump tolerates that where the plain one does not.
        time.sleep(1.5)
        res = adb(serial, "shell", "uiautomator", "dump", "--compressed", remote)
        if "dumped to" in res:
            break
    else:
        raise RuntimeError(f"uiautomator dump failed 4 times: {res.strip()!r}")
    xml = out / f"{name}.xml"
    adb(serial, "pull", remote, str(xml))
    adb(serial, "shell", "rm", remote)
    if shot:
        (out / f"{name}.png").write_bytes(adb(serial, "exec-out", "screencap", "-p", binary=True))
    return xml


# --------------------------------------------------------------------------
# resolution
# --------------------------------------------------------------------------

def _box(node):
    l, t, r, b = (int(v) for v in node.get("bounds").replace("][", ",").strip("[]").split(","))
    return l, t, r, b


def _parse(path):
    root = ET.parse(path).getroot()
    parent = {}
    for p in root.iter():
        for ch in p:
            parent[ch] = p
    return root, parent


def _ancestors(node, parent):
    out = []
    while node in parent:
        node = parent[node]
        out.append(node)
    return out


def _labels_in(node):
    return [l for n in node.iter("node") for l in [n.get("text") or n.get("content-desc")] if l]


def targets(path):
    """Every tappable thing on the screen, with the label that names it."""
    root, parent = _parse(path)
    # Every labelled node, tappable or not — needed for row scoping, because the
    # heading that names a button ("Persönliche Daten" beside "Bearbeiten") is
    # often plain text with no clickable ancestor at all.
    all_labels = []
    for n in root.iter("node"):
        lab = n.get("text") or n.get("content-desc")
        if lab:
            all_labels.append((lab, _box(n)))
    found, seen = [], set()
    for n in root.iter("node"):
        label = n.get("text") or n.get("content-desc")
        if not label:
            continue
        anc = _ancestors(n, parent)
        click = n if n.get("clickable") == "true" else next(
            (a for a in anc if a.get("clickable") == "true"), None)
        if click is None:
            continue
        l, t, r, b = _box(click)
        key = (label, l, t, r, b)
        if key in seen:
            continue
        seen.add(key)
        found.append({
            "label": label,
            "scope": None,
            "_click": click,
            "box": [l, t, r, b],
            "point": [(l + r) // 2, (t + b) // 2],
            "size": [r - l, b - t],
            "in_scrollable": any(a.get("scrollable") == "true" for a in anc),
            "enabled": click.get("enabled") == "true",
        })

    # Tier 1, geometric: the SMALLEST labelled target whose box contains this
    # target's centre. Smallest matters -- a product grid row contains two
    # cards, and scoping to the row would name the wrong product.
    area = lambda t: t["size"][0] * t["size"][1]
    for t in found:
        cx, cy = t["point"]
        outer = [o for o in found
                 if o is not t and "," in o["label"]
                 and o["box"][0] <= cx <= o["box"][2]
                 and o["box"][1] <= cy <= o["box"][3]
                 and area(o) > area(t)]
        if outer:
            t["scope"] = min(outer, key=area)["label"]

    # Labels sharing one point are aliases of a single target (a card's name,
    # its price, its unit). find() collapses them, so scoping them would only
    # invent a distinction -- and walking the tree from one would reach the
    # grid row holding the NEIGHBOURING card and name the wrong product.
    shared = {tuple(t["point"]) for t in found
              if sum(1 for o in found if o["point"] == t["point"]) > 1}

    # Tier 2, tree: nearest clickable ancestor carrying another label, used
    # only where boxes coincide so geometry cannot separate them.
    for t in found:
        if t["scope"] or tuple(t["point"]) in shared:
            continue
        for a in _ancestors(t["_click"], parent):
            if a.get("clickable") == "true":
                other = [x for x in _labels_in(a) if x != t["label"]]
                if other and _box(a) != tuple(t["box"]):
                    t["scope"] = other[0]
                    break

    # Row scope: the nearest label to the LEFT on the same row. This is what
    # names a bare "Bearbeiten" sitting at the end of a settings row.
    for t in found:
        if t["scope"] or tuple(t["point"]) in shared:
            continue
        cy = t["point"][1]
        row = [(lab, b) for lab, b in all_labels
               if lab != t["label"]
               and b[1] <= cy <= b[3]
               and b[2] <= t["box"][0] + 5]
        if row:
            t["scope"] = max(row, key=lambda lb: lb[1][2])[0]
    for t in found:
        t.pop("_click", None)
    return found


def find(ts, label, scope=None):
    """Exact label wins; then "label, extra…" (a card whose description trails
    its name); then a substring. Hits that share one point are one target
    wearing several labels (a nav item's text and its content-desc), so they
    collapse to one — ambiguity means two *places*, not two names."""
    exact = [t for t in ts if t["label"] == label]
    hits = exact or [t for t in ts if t["label"].startswith(label + ",")] \
        or [t for t in ts if label.lower() in t["label"].lower()]
    if scope:
        hits = [t for t in hits if t["scope"] and scope.lower() in t["scope"].lower()]
    out, seen = [], set()
    for h in hits:
        key = tuple(h["point"])
        if key not in seen:
            seen.add(key)
            out.append(h)
    # Top to bottom, then left to right, so an index means the same thing on
    # every run regardless of the order uiautomator happened to emit nodes in.
    out.sort(key=lambda h: (h["point"][1], h["point"][0]))
    return out


def labelled_nodes(path):
    """Every labelled node, tappable or not, with its geometry.

    `targets` is for tapping and drops a label with no clickable ancestor, because there is
    nothing to tap. That makes it the wrong tool for *reading* a screen, and twice in one
    session it misled:

      - An empty requests list printed nothing and read as a blank screen. It was rendering
        "Keine ausstehenden Einladungen" correctly the whole time; the string has no clickable
        ancestor, so `targets` never showed it (2026-12-28).
      - `targets` prints centre points and no sizes, so a filter chip squeezed to 29x337 — a
        one-character vertical sliver — looked no different from a healthy one.

    So this returns every label with width, height and bounds, and says which can be tapped.
    Reach for it when asking what is on the screen; reach for `targets` when asking what can
    be pressed.
    """
    root, parent = _parse(path)
    out = []
    for n in root.iter("node"):
        lab = n.get("text") or n.get("content-desc")
        if not lab:
            continue
        anc = _ancestors(n, parent)
        clickable = n.get("clickable") == "true" or any(
            a.get("clickable") == "true" for a in anc)
        l, t, r, b = _box(n)
        out.append({
            "label": lab,
            "box": [l, t, r, b],
            "size": [r - l, b - t],
            "point": [(l + r) // 2, (t + b) // 2],
            "tappable": clickable,
            "enabled": n.get("enabled") == "true",
            "in_scrollable": any(a.get("scrollable") == "true" for a in anc),
        })
    return out


def all_labels(path):
    """Every label on screen, tappable or not — the vocabulary a step asserts on."""
    return {n["label"] for n in labelled_nodes(path)}


def diff(path_a, path_b):
    a = {t["label"] for t in targets(path_a)}
    b = {t["label"] for t in targets(path_b)}
    return sorted(b - a), sorted(a - b)


# --------------------------------------------------------------------------
# actions
# --------------------------------------------------------------------------

def denied(label):
    low = label.lower()
    return next((d for d in DENY if d in low), None)


_SCREEN = {}


def screen_size(serial):
    if serial not in _SCREEN:
        e = envelope(serial)
        _SCREEN[serial] = (e["width_px"], e["height_px"])
    return _SCREEN[serial]


def usable(hit, serial):
    """A target with no rectangle cannot be tapped.

    On the Pixel 2 the product page's "In den Warenkorb" button reports bounds
    [0,0,0,0]: it is in the semantics tree but below the fold on a 1920px
    screen at font scale 1.15, where the Pixel 7a shows it without scrolling.
    Tapping its centre would have hit the top-left corner of the screen."""
    w, h = screen_size(serial)
    if hit["size"][0] <= 0 or hit["size"][1] <= 0:
        return False
    x, y = hit["point"]
    return 0 < x < w and 0 < y < h


def scroll_down(serial):
    w, h = screen_size(serial)
    adb(serial, "shell", "input", "swipe",
        str(w // 2), str(int(h * 0.75)), str(w // 2), str(int(h * 0.3)), "400")
    time.sleep(1.2)


def tap(serial, label, scope=None, settle=2.0, index=None, scroll=True,
        owned_proof=None):
    """Tap a label.

    `owned_proof` is the ONLY way past DENY, and it is deliberately narrow. It
    is a string that must be visible on the same screen as the denied label,
    and it exists so a scenario can clean up a conversation **it created in the
    same run** without opening the door to every other one.

    What makes it safe is where the proof comes from: a scenario passes its run
    `{token}`, which `scenario.py` mints fresh per run. A conversation that
    already existed cannot have this run's token in its name, so a mistargeted
    tap on one of the owner's real conversations fails the check rather than
    leaving it. Leaving a swarm is one-way -- rejoining needs a fresh invitation
    from the other side -- which is why the default stays "refuse".

    Four conditions, all required:
      - the proof is at least 6 characters, so a common word cannot serve;
      - it is not a substring of the denied label itself, which would be
        circular;
      - it is present in the dump the tap point is taken from, not an earlier
        one; and
      - the refusal message still names the entry, so a blocked tap is never
        silent.
    """
    d = denied(label)
    if d:
        # A confirmation dialog belongs to the action that opened it, and this
        # app's does NOT name its target: "Diesen Feed verlassen?" says only
        # that, so an on-screen proof cannot be satisfied on the second tap
        # (measured 2027-01-01). Rather than drop the proof, a tap authorised
        # moments ago on the SAME device with the SAME proof authorises the
        # follow-up. Narrow on purpose: same serial, same proof, 30 seconds.
        recent = _LAST_OWNED.get(serial, (None, 0.0))
        follow_up = (owned_proof and len(owned_proof) >= 6
                     and recent[0] == owned_proof
                     and time.time() - recent[1] < 30)
        if not follow_up:
            if not owned_proof or len(owned_proof) < 6:
                raise SystemExit(
                    f"refused: {label!r} matches the deny-list entry {d!r}")
            if owned_proof.lower() in label.lower():
                raise SystemExit(
                    f"refused: {label!r} matches the deny-list entry {d!r}; the "
                    f"owned-proof {owned_proof!r} is part of the label itself, "
                    f"which proves nothing")
            on_screen = snap(serial, "_ownedproof", shot=False)
            if owned_proof.lower() not in Path(on_screen).read_text(
                    encoding="utf-8", errors="replace").lower():
                raise SystemExit(
                    f"refused: {label!r} matches the deny-list entry {d!r}; "
                    f"{owned_proof!r} is not on this screen, so this is not a "
                    f"target the run created")
        _LAST_OWNED[serial] = (owned_proof, time.time())
    # Six, not three: the seller's own-buttons card holds five published
    # buttons and puts "Wünsche der Kunden" under all of them, further down
    # than three swipes reach.
    # `scroll=False` is for a caller that knows the label is already on screen
    # and will retry on a fresh dump instead -- scenario runs, where the in-call
    # controls auto-hide and a hunt for them scrolls the screen out from under
    # the next step.
    attempts = 7 if scroll else 1
    hits, scrolled = [], 0
    for attempt in range(attempts):
        ts = targets(snap(serial, "_cursor", shot=False))
        hits = find(ts, label, scope)
        if index is not None and len(hits) > 1:
            if index >= len(hits):
                raise SystemExit(
                    f"index {index} but only {len(hits)} matches for {label!r}")
            hits = [hits[index]]
        # No match at all can also mean "not scrolled to yet": a lazy list
        # leaves off-screen rows out of the dump entirely, so the pickup slot
        # for a market further down simply is not there to find.
        if not hits or (len(hits) == 1 and not usable(hits[0], serial)):
            if scroll and attempt < attempts - 1:
                scroll_down(serial)
                scrolled += 1
                continue
        break
    if len(hits) == 1 and not usable(hits[0], serial):
        raise SystemExit(
            f"refused: {label!r} has no on-screen rectangle after {scrolled} scrolls "
            f"(bounds {hits[0]['box']}) -- it is in the semantics tree but not laid out")
    if len(hits) != 1:
        extra = f" after {scrolled} scrolls" if scrolled else ""
        lines = [f"   index {i}: {h['label']!r} at {h['point']} scope={h['scope']!r}"
                 for i, h in enumerate(hits)]
        raise SystemExit(
            f"{len(hits)} matches for {label!r}" + (f" in {scope!r}" if scope else "")
            + extra + ("\n" + "\n".join(lines) if lines else ""))
    hit = hits[0]
    if not hit["enabled"]:
        raise SystemExit(f"refused: {label!r} is disabled")
    x, y = hit["point"]
    adb(serial, "shell", "input", "tap", str(x), str(y))
    time.sleep(settle)
    return hit


def type_text(serial, text):
    if not text.isascii():
        bad = "".join(sorted({c for c in text if not c.isascii()}))
        raise SystemExit(
            f"refused: {text!r} contains non-ASCII ({bad}). `adb shell input text` cannot "
            f"send it — it raises NullPointerException in InputShellCommand.sendText. "
            f"Use an ASCII substring, or install the ADBKeyBoard IME.")
    adb(serial, "shell", "input", "text", text.replace(" ", "%s"))


# --------------------------------------------------------------------------
# flows: record and replay
# --------------------------------------------------------------------------

def flow_path(name):
    FLOWS.mkdir(parents=True, exist_ok=True)
    return FLOWS / f"{name}.json"


def flow_load(name):
    p = flow_path(name)
    if p.exists():
        return json.loads(p.read_text(encoding="utf-8"))
    return {"name": name, "steps": []}


def flow_save(flow):
    flow_path(flow["name"]).write_text(
        json.dumps(flow, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")


APPS = {
    "jami": "net.jami.android/net.jami.android.MainActivity",
}


def launch(serial, which):
    """Force-stop and start the app, so a flow begins on a known screen
    instead of wherever the last one left off."""
    comp = APPS.get(which, which)
    adb(serial, "shell", "am", "force-stop", comp.split("/")[0])
    time.sleep(1.0)
    adb(serial, "shell", "am", "start", "-n", comp)
    time.sleep(5.0)


def _act(serial, action, arg, scope, index=None):
    """Perform one step. Returns the resolved point for a tap, else None."""
    if action == "launch":
        launch(serial, arg)
        return None
    if action == "tap":
        hit = tap(serial, arg, scope, index=index)
        return hit["point"]
    if action == "clear_field":
        # Empty the focused text field. Its length is unknown, and a DEL on an
        # already empty field is harmless, so send enough of them.
        adb(serial, "shell", "input", "keyevent", "KEYCODE_MOVE_END")
        for _ in range(int(arg or 12)):
            adb(serial, "shell", "input", "keyevent", "KEYCODE_DEL")
        time.sleep(1.0)
        return None
    if action == "tap_while":
        # Tap every target whose label contains this text, until none is left.
        # A reset flow cannot name the articles it has to clear out: the basket
        # may hold anything a previous run, or another person, left behind.
        for _ in range(12):
            ts = [t for t in targets(snap(serial, "_loop", shot=False))
                  if arg.lower() in t["label"].lower() and usable(t, serial)]
            if not ts:
                break
            if denied(ts[0]["label"]):
                raise SystemExit(f"refused: {ts[0]['label']!r} is on the deny-list")
            x, y = ts[0]["point"]
            adb(serial, "shell", "input", "tap", str(x), str(y))
            time.sleep(1.5)
        return None
    if action == "type":
        type_text(serial, arg)
    elif action == "key":
        adb(serial, "shell", "input", "keyevent", arg)
    elif action == "wait":
        pass
    else:
        raise SystemExit(f"unknown action {action!r}")
    time.sleep(1.5)
    return None


def gate_quality(label):
    """Is this label worth gating a step on?

    Auto-picked gates once settled on '/ kg', a fragment that exists only on a
    device where the price wraps across two nodes -- on the Pixel 2 the whole
    price is one label and every flow stalled. A gate has to be a phrase a
    human would recognise as naming the screen, not a scrap of layout.
    """
    if len(label) < 4:
        return False
    alnum = sum(c.isalnum() for c in label)
    if alnum / len(label) < 0.6:
        return False
    return True


def pick_gate(candidates, limit=5):
    good = sorted(c for c in candidates if gate_quality(c))
    # Longest first: the most descriptive labels identify a screen best.
    good.sort(key=lambda c: (-len(c), c))
    return sorted(good[:limit])


def regate(name):
    """Recompute every step's require from the labels stored at record time,
    using the current quality rule. No device needed."""
    flow = flow_load(name)
    earlier, changed = set(), 0
    for step in flow["steps"]:
        before = set(step.get("_before_labels", []))
        if step["action"] == "launch":
            # Everything seen before the launch is gone, and the labels
            # recorded against the launch step describe that vanished screen.
            # Neither may narrow the next step's choice of gate.
            earlier = set()
            continue
        elif step.get("gate_manual"):
            # A gate chosen by hand, for a reason written in the step's note --
            # usually that the automatic pick is off-screen on a shorter
            # device. Recomputing it would quietly undo that decision.
            earlier |= before
            continue
        else:
            usable = [l for l in before if not volatile(l) and not private(l)]
            fresh = pick_gate([l for l in usable if l not in earlier])
            # Labels new to this screen identify it best, but on another device
            # some of them do not exist -- the seller banner is dismissed on
            # the Pixel 2, and for several steps it was the only candidate.
            # Top up from the rest of the screen so a gate always has
            # alternatives to fall back on.
            if len(fresh) < 3:
                extra = [l for l in pick_gate(usable, limit=8) if l not in fresh]
                fresh = sorted(fresh + extra[:3 - len(fresh)])
            if fresh != step["require"]:
                step["require"] = fresh
                changed += 1
        earlier |= before
    flow_save(flow)
    return changed


def record(serial, name, action, arg, scope=None, index=None):
    """Perform an action and append it to the flow, with what it changed."""
    flow = flow_load(name)
    if not flow["steps"]:
        flow["recorded_on"] = envelope(serial)
    before = snap(serial, f"_rec{len(flow['steps']):02d}_before", run=f"rec-{name}")
    before_labels = all_labels(before)

    point = _act(serial, action, arg, scope, index)

    after = snap(serial, f"_rec{len(flow['steps']):02d}_after", run=f"rec-{name}")
    after_labels = all_labels(after)

    # A gate that says "this is the screen the step belongs on": labels present
    # now that were not present before any earlier step ran.
    earlier = set()
    for st in flow["steps"]:
        if st["action"] == "launch":
            earlier = set()
            continue
        earlier |= set(st.get("_before_labels", []))
    keep = lambda l: not volatile(l) and not private(l)
    # A launch normalises the app from wherever it was, so it has no
    # precondition. Gating it on the previous screen would make the flow
    # depend on exactly the thing launch exists to erase.
    gate = [] if action == "launch" else pick_gate(
        l for l in before_labels - earlier if keep(l))
    if not gate and action != "launch":
        gate = pick_gate((l for l in before_labels if keep(l)), limit=1)

    step = {
        "n": len(flow["steps"]) + 1,
        "action": action,
        "label": arg,
        "scope": scope,
        "index": index,
        "require": gate,
        "expect": {
            "appeared": sorted(l for l in after_labels - before_labels if keep(l)),
            "gone": sorted(l for l in before_labels - after_labels if keep(l)),
        },
        "point_when_recorded": point,
        "_before_labels": sorted(l for l in before_labels if not private(l)),
    }
    flow["steps"].append(step)
    flow_save(flow)
    return step


def wait_for(serial, labels, timeout=12.0):
    """Poll until ANY of these labels is on screen. Returns them all if none
    arrives.

    Any, not all: a screen does not look identical on every device. The Pixel 2
    renders a price as one label where the Pixel 7a splits it in two, and its
    copy of the app has the seller's banner dismissed. Demanding every recorded
    label turned those differences into eight failed flows; demanding one of
    them still proves which screen we are on."""
    if not labels:
        return []
    deadline = time.time() + timeout
    while time.time() < deadline:
        have = all_labels(snap(serial, "_gate", shot=False))
        if any(l in have for l in labels):
            return []
        time.sleep(1.0)
    return list(labels)


def flow_names(prefix=None):
    FLOWS.mkdir(parents=True, exist_ok=True)
    names = sorted(f.stem for f in FLOWS.glob("*.json"))
    return [n for n in names if not prefix or n.startswith(prefix)]


def play(serial, name, run=None, quiet=False):
    """Replay a flow, checking each step against what it changed when recorded."""
    flow = flow_load(name)
    run = run or f"play-{name}-{time.strftime('%H%M%S')}"
    results = []
    for step in flow["steps"]:
        n = step["n"]
        # An optional step is one whose screen may legitimately not be there --
        # a cleanup that only applies if earlier work left something behind.
        gate_timeout = 4.0 if step.get("optional") else 12.0
        missing = wait_for(serial, step["require"], timeout=gate_timeout)
        if missing:
            if step.get("optional"):
                results.append((n, "skip", f"not needed: {missing}"))
                continue
            results.append((n, "GATE", f"none of these arrived: {missing}"))
            break
        try:
            point = _act(serial, step["action"], step["label"], step.get("scope"),
                         step.get("index"))
        except SystemExit as e:
            if step.get("optional"):
                results.append((n, "skip", "not needed"))
                continue
            results.append((n, "FAIL", str(e).replace("\n", " ")))
            break
        after = all_labels(snap(serial, f"{n:02d}_after", run=run))
        # Filtered again here, not only at record time, so flows recorded
        # before a volatility rule existed still replay cleanly.
        want = [l for l in step["expect"]["appeared"]
                if not volatile(l) and not private(l)]
        # "appeared" is satisfied by ANY of the recorded labels, for the same
        # reason gates are: a screen recorded on one device does not render
        # label-for-label on another. All of them missing means the step did
        # not do what it did when recorded; some of them missing is the two
        # devices disagreeing about where a price wraps.
        missed = [] if (not want or any(l in after for l in want)) else want
        # "gone" is any-of too. Strictness here looked safe -- a label absent
        # on this device passes trivially -- but it is not: opening the seller
        # menu hides the nav label on the Pixel 7a and leaves it visible on the
        # Pixel 2, because the overlay covers less of a shorter screen.
        went = [l for l in step["expect"]["gone"]
                if not volatile(l) and not private(l)]
        lingered = [] if (not went or any(l not in after for l in went)) else went
        drift = ""
        if point and step.get("point_when_recorded") and point != step["point_when_recorded"]:
            drift = f" (point moved {step['point_when_recorded']} -> {point})"
        if missed or lingered:
            detail = ""
            if missed:
                detail += f" none of {missed} appeared"
            if lingered:
                detail += f" all of {lingered} still there"
            results.append((n, "DIFF", detail.strip() + drift))
        else:
            results.append((n, "ok", f"{step['action']} {step['label']!r}{drift}"))
    return results


# --------------------------------------------------------------------------
# cli
# --------------------------------------------------------------------------

USAGE = """uiprobe — tap and inspect by label, over adb

  uiprobe.py devices
  uiprobe.py envelope <serial>
  uiprobe.py snap     <serial> <name> [run]
  uiprobe.py targets  <xml>                    # what can be TAPPED, with tap points
  uiprobe.py labels   <xml>                    # what is ON SCREEN, with sizes and bounds
  uiprobe.py json     <xml>
  uiprobe.py json-labels <xml>
  uiprobe.py tap      <serial> <label> [scope|-] [index]
  uiprobe.py type     <serial> <text>          # ASCII only
  uiprobe.py key      <serial> <keyevent>      # e.g. BACK
  uiprobe.py diff     <xml-before> <xml-after>

  uiprobe.py rec      <serial> <flow> tap  "<label>" ["<scope>"|-] [index]
  uiprobe.py rec      <serial> <flow> type "<ascii>"
  uiprobe.py rec      <serial> <flow> key  <keyevent>
  uiprobe.py play     <serial> <flow>
  uiprobe.py suite    <serial> [name-prefix]
  uiprobe.py regate   [flow]                   # recompute gates offline
  uiprobe.py show     <flow>
"""


def main(argv):
    if len(argv) < 2:
        print(USAGE)
        return 1
    cmd = argv[1]

    if cmd == "devices":
        for s in devices():
            e = envelope(s)
            print(f"{s:20} {e['model']:10} API {e['sdk']:3} {e['width_px']}x{e['height_px']} "
                  f"@{e['density_dpi']}dpi font {e['font_scale']} {e['locale']}")

    elif cmd == "envelope":
        print(json.dumps(envelope(argv[2]), indent=1, ensure_ascii=False))

    elif cmd == "snap":
        run = argv[4] if len(argv) > 4 else None
        print(snap(argv[2], argv[3], run))

    elif cmd == "targets":
        ts = targets(argv[2])
        dup = {}
        for t in ts:
            dup[t["label"]] = dup.get(t["label"], 0) + 1
        for t in ts:
            sc = f"   in[{t['scope'][:34]}]" if dup[t["label"]] > 1 and t["scope"] else ""
            off = "" if t["enabled"] else "   (disabled)"
            print(f"{t['label'][:46]:48} {t['point'][0]:5},{t['point'][1]:5}{sc}{off}")

    elif cmd == "labels":
        # Everything on screen, not only what can be tapped. "*" marks the tappable.
        for n in labelled_nodes(argv[2]):
            mark = "*" if n["tappable"] else " "
            off = "  (disabled)" if not n["enabled"] else ""
            l, t, r, b = n["box"]
            print(f"{mark} {n['label'][:42]:44} {n['size'][0]:>5}x{n['size'][1]:<6} "
                  f"[{l},{t}][{r},{b}]{off}")

    elif cmd == "json":
        print(json.dumps(targets(argv[2]), indent=1, ensure_ascii=False))

    elif cmd == "json-labels":
        print(json.dumps(labelled_nodes(argv[2]), indent=1, ensure_ascii=False))

    elif cmd == "tap":
        # scope may be "-" to skip straight to an index, mirroring `rec`.
        scope = argv[4] if len(argv) > 4 and argv[4] != "-" else None
        # `--owned <proof>` is the scoped opt-in past DENY: see tap(). Parsed
        # off the end so the positional form is unchanged.
        owned = None
        rest = list(argv)
        if "--owned" in rest:
            k = rest.index("--owned")
            owned = rest[k + 1] if len(rest) > k + 1 else ""
            del rest[k:k + 2]
        idx = int(rest[5]) if len(rest) > 5 else None
        hit = tap(rest[2], rest[3], scope, index=idx, owned_proof=owned)
        print(f"tapped {hit['label']!r}"
              + (f" in {hit['scope']!r}" if hit["scope"] else "")
              + f" at {hit['point'][0]},{hit['point'][1]}")

    elif cmd == "type":
        type_text(argv[2], argv[3])
        print(f"typed {argv[3]!r}")

    elif cmd == "key":
        adb(argv[2], "shell", "input", "keyevent", argv[3])
        print(f"key {argv[3]}")

    elif cmd == "rec":
        serial, name, action, arg = argv[2], argv[3], argv[4], argv[5]
        scope = argv[6] if len(argv) > 6 and argv[6] != "-" else None
        idx = int(argv[7]) if len(argv) > 7 else None
        st = record(serial, name, action, arg, scope, idx)
        print(f"step {st['n']}: {action} {arg!r}"
              + (f" in {scope!r}" if scope else "")
              + (f" at {st['point_when_recorded']}" if st["point_when_recorded"] else ""))
        print(f"  require  {st['require']}")
        for a in st["expect"]["appeared"]:
            print(f"  + {a}")
        for g in st["expect"]["gone"]:
            print(f"  - {g}")

    elif cmd == "play":
        results = play(argv[2], argv[3])
        bad = 0
        for n, verdict, detail in results:
            print(f"{n:3} {verdict:5} {detail}")
            if verdict not in ("ok", "skip"):
                bad += 1
        print(f"\n{len(results)} steps, {len(results) - bad} ok, {bad} not ok")
        return 1 if bad else 0

    elif cmd == "regate":
        for name in ([argv[2]] if len(argv) > 2 else flow_names()):
            print(f"{name:26} {regate(name)} gates rewritten")

    elif cmd == "suite":
        serial = argv[2]
        prefix = argv[3] if len(argv) > 3 else None
        names = flow_names(prefix)
        # Reset first where one exists, so a suite does not inherit the state
        # left by whatever ran last.
        reset = [n for n in names if n.endswith("-reset-basket")]
        names = reset + [n for n in names if n not in reset]
        summary, failed = [], 0
        for name in names:
            # Run the reset before every flow, not only at the start. A flow
            # that fails half way leaves what it was carrying behind -- Möhren
            # in the basket -- and the next flow then meets "Warenkorb
            # aktualisieren" where it recorded "In den Warenkorb". One flow
            # failing should cost one flow, not every flow after it.
            if reset and name not in reset:
                try:
                    play(serial, reset[0], quiet=True)
                except Exception as exc:                   # noqa: BLE001
                    print(f"    (reset before {name} did not run: {exc})")
            results = play(serial, name)
            bad = [r for r in results if r[1] not in ("ok", "skip")]
            print(f"\n### {name}")
            for n, verdict, detail in results:
                print(f"{n:3} {verdict:5} {detail}")
            summary.append((name, len(results), len(bad)))
            failed += 1 if bad else 0
        print("\n" + "=" * 56)
        for name, steps, bad in summary:
            print(f"{name:26} {steps:3} steps  {'FAIL ' + str(bad) if bad else 'ok'}")
        print(f"{len(summary)} flows, {len(summary) - failed} green, {failed} failing")
        return 1 if failed else 0

    elif cmd == "show":
        flow = flow_load(argv[2])
        for st in flow["steps"]:
            print(f"{st['n']:3} {st['action']:5} {st['label']!r}"
                  + (f" in {st['scope']!r}" if st.get("scope") else ""))
            print(f"      require {st['require']}")

    elif cmd == "diff":
        appeared, gone = diff(argv[2], argv[3])
        for a in appeared:
            print(f"+ {a}")
        for g in gone:
            print(f"- {g}")

    else:
        print(USAGE)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
