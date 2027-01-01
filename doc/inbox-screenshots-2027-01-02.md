# Screenshot inbox — 18 session captures handed over 2027-01-02

**Status: a sorting desk, not a document to trust.** Written 2027-01-02 from 18 screenshots of
Claude Code sessions taken 2026-12-27 … 2027-01-01. Every item below is transcribed from a picture
of a terminal, so it is *a record of what a session said*, not a verified claim. Sort each line into
its real home and delete this file; nothing should cite it.

Sources live outside the repo, in `~/Bilder/Bildschirmfotos/`, named by timestamp.

## Five are NOT this project — do not file them here

Screenshots of 2026-12-27 (12:30, 12:36, 13:52) and 2026-12-28 (08:50, 18:48), sessions titled
**"Voting mode integration"**, belong to a different codebase: a Bluetooth/BLE mesh chat app, named
**BLUE-KMP** in the 18:48 capture. Its vocabulary is its own — `transportId`, `ServerChatViewModel`,
`peerDirectory`, `ContactDao.touch`, `Envelope.Relayable`, `sendAsServer`, MAC-named rows, an "F0"
release gate, "M6's event table". None of it maps onto Jami's daemon, swarms, accounts or
conversations.

They are easy to mistake for ours because the *shape* matches: two phones, a Pixel 2 and a 7a, a
minSdk argument, iOS work blocked for want of a Mac, and the same habit of ranking defects before
fixing them. Content decides, not vocabulary overlap. **Hand these to that project.**

The remaining 13 are jami-kmp and are sorted below.

## Already captured — verify and discard the screenshot

| capture | what it says | where it already lives |
|---|---|---|
| 12-31 17:23 ×2 | the Huawei audio crash is **upstream's**: official cx.ring 507 on the same phone died identically, `AudioRecord` SIGABRT / `std::bad_alloc` 100 ms after CURRENT; `getHardwareAudioFormat` and `setAudioManager` cleared as suspects | `doc/findings-api26-audio-2026-12-31.md`; commit `291a1d3d` |
| 2027-01-01 16:19 | leaving a group call didn't leave it (`isSimpleCall` regression dated 2026-12-31) and the stuck rejoin watchdog | commit `53dda43d`; `doc/daemon-bug-rejoin-no-channeled-socket.md`, drafted, **not filed upstream** |
| 12-29 09:58 | the six-commit wrap-up; names `34eb2791`, which is the `uiprobe labels` commit | in git |
| 2027-01-01 22:50 and 23:00 | this session's own merge summary and the `ios-extensions` advice | this conversation; A13–A21 in the queue |

## Not recorded anywhere — the reason to keep this file

From the **2026-12-28 23:35** pair, explicitly marked in the capture as *"Observed in the dumps;
never written down."* I checked: they are still unwritten.

1. **A feed offers affordances it should not have.** Its details screen showed Audio and Video call
   buttons, "Gruppentitel bearbeiten", "Kontakt blockieren" and "Kontakt löschen" — contact and
   group language on an announcement space. → `doc/verification-queue.md` as an observation.
   **Note the tension worth resolving first:** A19 measured a feed reporting no `call` permission
   at all, in either the admin's or the member's view, and a denied `Call` is supposed to hide those
   buttons. Either the capture predates that behaviour or something overrides it. Do not file it as
   a defect until one of the two is re-measured on a device.
2. **Feed posts render as chat bubbles** — own posts right-aligned and blue inside the card.
   `doc/plan_feeds.md:15` states the opposite intent ("**post cards** instead of chat bubbles"), so
   this is a deviation from a written plan, not a matter of taste. → a gap-analysis punch-list item.
3. **The filter chip row overflows** — five chips do not fit a plain `fillMaxWidth()` Row; the fifth
   wraps on the 7a and collapses to a 29px-wide sliver on the Pixel 2. Called a regression from the
   Feeds chip. The capture ends with "yes please fix it", but I found **no commit** that fixes a
   chip row; `34eb2791`, named in the next capture, is the `labels` tool. → check `HomeScreen.kt`
   on a device before re-reporting; it may be fixed, may not.
4. **`uiprobe targets` hides unclickable text**, which cost that session a wrong bug report. The
   capture says `all_labels` "exists in the code but has no CLI command"; the `labels` command
   landed the next morning as `34eb2791`. → likely closed; confirm and drop.

## Stale or superseded — read, then discard

- **12-28 10:34 ×2** — the proposal to refresh the gap analysis, which names `../gap-analysis-2026-11.md`
  as wrong in two opposite directions (feeds called daemon-blocked when they are not; "~18 locales
  behind" when it was nearer two). That file **no longer exists**; `doc/gap-analysis-2026-12.md`
  replaced it and `CLAUDE.md` now points there. The TV decision (`doc/plan_tv.md`, 2026-12-12) and
  the "upstream shipped the entire feed UI in December" argument against it are still live — and
  still unrecorded as a *reconsideration*. → one line in `doc/plan_tv.md` if that argument still
  stands.
- **12-28 23:35** item 4, "a failed daemon start is silent" — superseded on 2026-12-29 by
  `AppState.DaemonFailed`, which is in `CLAUDE.md`. Discard.
- **12-28 23:35** item 5, the feed invitation naming the inviter rather than the feed — already
  queue entry 14. **12-28 23:35** item 6, add-member taking free text — queue entry 15, and this
  session confirmed the dialog still takes a typed Jami-ID.
- **12-31 08:43** — the device-session wrap-up and its six remaining checks (presence flip timing,
  camera profile photo, feed/group photo, media gallery scroll, Bluetooth routing, a real call from
  the details buttons). These overlap the verification queue; reconcile rather than re-add.
- **12-31 11:22** — the group-call join strip, including the session's own note that it *introduced*
  a regression by showing the join strip to the host. Landed in `1e0a51cf` / `53dda43d`.
- **12-31 17:10** — what the Huawei is and is not good for: a floor oracle for the minSdk 26 claim,
  a fresh-install oracle, a third party in group calls; not a UI or performance judge. Not a defect,
  but a **standing decision about test hardware** that is written nowhere. → `doc/device-testing.md`.

## One thing the pile says about the documentation itself

Four separate captures spend their opening paragraphs re-deriving what is already written down, and
one of them argues from a gap analysis that had been deleted. The cost is not the screenshots, it is
that a session's findings stay in its scrollback unless someone copies them out — which is how three
observed defects above reached 2027 unrecorded. `doc/README.md` already says which documents are
current; what is missing is the habit of writing the finding at the moment it is found.
