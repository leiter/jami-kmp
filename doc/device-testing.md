# Driving the App on Real Devices, by Label

**Status:** current — written 2026-12-28, during the first three-device run.
**Tool:** `python3 scripts/uiprobe/uiprobe.py`
**Origin:** ported from the `newverse` project's `scripts/uiprobe/`, whose
`doc/guides/ui-automation-by-label.md` explains the rule in more detail.

The point is that this session can tap, read the result and tap again on a real
phone without a person reading the screen aloud. It replaces recording
coordinates by hand.

---

## The rule everything rests on

Compose publishes its semantics into the accessibility tree, so
`uiautomator dump` returns every on-screen node with absolute pixel bounds. But
**the clickable node carries no label.** Measured on the Pixel 7a home screen,
2026-12-28:

| Measure | Value |
|---|---|
| nodes in the dump | 80 |
| nodes with a `resource-id` | **1** |
| clickable nodes | 11 |
| clickable nodes with any `text` or `content-desc` | **0** |

The labels sit on separate, non-clickable descendant nodes. So selecting "the
node whose text is X" finds something untappable. The rule that works:

> **label node → nearest clickable ancestor → centre of that ancestor's bounds**

### Coordinates are derived, never stored

A point is computed from a dump taken moments before the tap and thrown away
after. It is not a recorded asset. Reasons measured in this project:

1. **The same control sits at different heights on different devices.** The
   three filter chips are at `y=360` on the Pixel 7a and `y=305` on the Pixel 2,
   which are both 1080px wide at 420dpi — the Pixel 2 runs `font_scale` 1.15.
2. **Layout shifts mid-session.** Opening the keyboard moved the composer from
   `y=1699` to `y=931` in a single step of the contact-request flow.
3. **The list reorders.** A conversation jumps to the top when a message
   arrives, so a row's position is a function of when you look.

Stored pixel values have exactly one legitimate use: a regression expectation
("this used to be here"), never an input.

---

## The devices

| Role | Device | Serial | Android | Screen | Account |
|------|--------|--------|---------|--------|---------|
| A | Pixel 7a | `37281JEHN03065` | 17 (API 37) | 1080×2400 @420 | `unitedhumans` (`3f3dad8b328eb995`) |
| B | Pixel 2 | `FA7AJ1A06417` | 11 (API 30) | 1080×1920 @420, font 1.15 | `peace4us` (`6705bac9db28184e`) |
| ~~C~~ | Huawei BAH-L09 | `XMRNU17B29115402` | 7.0 (API 24) | 1200×1920 @272 | **cannot run the app** |

### Device C cannot run Jami, and that is not a device fault

The app installs and starts, then spins forever:

```
E DaemonBridge: Failed to load native library 'jami-core-jni':
    dlopen failed: library "libaaudio.so" not found
E DaemonLifecycle: daemon start failed (attempt 5): init() returned false
W DaemonLifecycle: giving up after 5 attempts; waiting for an external trigger
```

`libaaudio.so` is a hard `DT_NEEDED` of `libjami-core-jni.so` (`readelf -d`),
and AAudio first shipped in **API 26**. `androidMinSdk` was raised from 24 to 26
on 2026-12-28 because of this. Our Kotlin would run on 24; the daemon will not.

**The user-visible symptom is a permanent loading spinner with no error.** If a
device ever hangs there, check the API level before anything else.

---

## Everything is in German, except where it isn't

All three devices are `de-DE`, so the app renders German for every key that has
a translation: `Alle`, `Ungelesen`, `Gruppen`, `Anfragen (n)`, `Menü`,
`Nachricht schreiben`, `Senden`, `Annehmen`.

**The feeds screens come up in English on the same device**, because none of the
feeds keys has a `values-de` entry and Compose falls back to `values/`. So a
single flow crosses languages: a German search screen carries an English
`New Feed` chip. `VOLATILE` and `DENY` in `uiprobe.py` list both languages for
this reason.

---

## A measured regression expectation: the filter chips

Stored pixels are an input to nothing, but they make a fair *expectation*. The home screen's
filter chips are the one place this has already paid off.

When the Feeds chip took the row to five, the fifth chip had nowhere to go — the row was a
plain `Row(Modifier.fillMaxWidth())`, which squeezes rather than scrolls:

| Chip | Pixel 7a, before | Pixel 2, before | After (LazyRow) |
|------|------------------|-----------------|-----------------|
| Alle / Ungelesen / Gruppen / Feeds | h=37 | h=43 | unchanged |
| **Anfragen** | **90x79** (two lines) | **29x337** (a one-character sliver) | **113x43**, 203x43 once scrolled |

The Pixel 2 is the harsher case only because of its 1.15 font scale.

Both of these were missed because `targets` was the wrong tool. It answers **what can be
pressed**: it drops any label with no clickable ancestor, and prints centre points, not sizes.
Twice in one session that misled —

- an empty requests screen printed nothing and read as blank, when
  "Keine ausstehenden Einladungen" had been rendering correctly all along;
- a chip squeezed to a one-character sliver looked no different from a healthy one.

So there is now a second command. **`targets` for what can be pressed, `labels` for what is on
the screen:**

    python3 scripts/uiprobe/uiprobe.py labels tmp/uiprobe/s5/44-B-home.xml

      * Alle                                            54x37      [84,342][138,379]
      * Anfragen                                        29x337     [968,242][997,579]
        Keine ausstehenden Einladungen                 692x56      [194,1164][886,1220]

`*` marks the tappable. Every label is listed with width, height and bounds, so a broken layout
shows up as a number out of line with its neighbours rather than having to be found by hand in
the XML. `json-labels` gives the same thing as JSON. Checking a layout, or whether something is
on screen at all, starts here.

---

## Where the label rule does not apply

The collaborative-document editor is a Quill page in a `WebView`. Its body is a single
unlabeled `android.webkit.WebView` / `android.widget.EditText` filling
`[0,415][1080,2337]` — one node, no label, not even `clickable`. There is nothing for
`tap` to address, so the caret is placed with a bare `adb shell input tap` at a point
**derived from that same dump**, and the text is read back from the `EditText` node's
`text` attribute to confirm it landed.

The toolbar above it is fine — `Fett`, `Kursiv`, `Unterstreichen` and the rest all carry
content descriptions and resolve normally. It is only the document canvas that is opaque.

---

## Safety

`tap` refuses any label matching `DENY`, checked case-insensitively as a
substring, and prints what it refused instead of tapping:

```
refused: 'Konto löschen' matches the deny-list entry 'konto löschen'
refused: 'Verlassen' matches the deny-list entry 'verlassen'
```

The list covers account deletion and sign-out, device revocation, leaving or
deleting a conversation, blocking and contact removal, message deletion,
account export, password changes and resets — in both languages. Devices A and
B hold the user's own accounts, and this machine has no archive for either, so
a wrong tap there is not recoverable.

`PRIVATE` drops emails, phone numbers and 40-hex fingerprints from recorded
flows outright, rather than redacting them.

---

## Usage

```bash
P="python3 scripts/uiprobe/uiprobe.py"
A=37281JEHN03065
$P devices
$P snap    $A 01-home myrun          # screenshot + hierarchy into tmp/uiprobe/myrun/
$P targets tmp/uiprobe/myrun/01-home.xml
$P tap     $A "Anfragen (1)"
$P tap     $A "unitedhumans" - 1     # scope "-" skipped, disambiguate by index
$P type    $A "probe-1 hello"        # ASCII only; adb input cannot send umlauts
$P key     $A BACK
```

`tap` lists the candidates and refuses rather than guessing when a label is
ambiguous. Output goes to `tmp/uiprobe/<run>/`, which is gitignored.

Flows recorded with `rec` / `play` live in `scripts/uiprobe/flows/` and hold
**labels, never coordinates**.

## Per-device logging (`scripts/uiprobe/devlog.py`, 2027-01-02)

Every device session until now read the log the same way: `logcat -c`, do the thing,
`logcat -d | grep`. That keeps only what the grep matched and throws away everything before
the clear — which is how A13's mechanism stayed unestablished, the evidence for the
interesting run having been wiped by the run after it.

    devlog.py start [serial ...]     # default: every attached device
    devlog.py status
    devlog.py stop [serial ...]      # only what it started, by pid
    devlog.py tail <serial> [n]

Two files per phone under `tmp/logs/` (gitignored, capped at 200 MB and rotated to `.1`):
`<serial>.log` follows **Jami's pid only**, and `<serial>.crash.log` carries native crash
output (`DEBUG`, `libc:F`, `AndroidRuntime:E`) which cannot be pid-filtered because the
process is already gone.

**The main stream is scoped to Jami on purpose.** The Pixel 7a is the owner's personal phone,
and an unfiltered capture records every app on it — the same exposure the notification reader
is scoped to avoid. Verified after the change: only Jami's pids and only Jami/daemon tags
appear in the file.

**The trap, which cost a first version.** `adb logcat --pid` does **not** exit when that
process dies: it stays open and silently emits nothing. A loop that waits for the stream to
end therefore waits forever, and the file sits there looking healthy while recording nothing —
exactly the failure the script exists to prevent, and invisible unless you check the file
grows. It now polls `pidof` and re-attaches, writing `===== devlog: attached to pid N =====`
markers so a restart is legible instead of an unexplained gap. Proven by force-stopping the
app and watching the file keep growing across the gap.
