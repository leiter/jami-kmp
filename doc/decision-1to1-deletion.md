# Decision — deleting a 1:1 conversation (2026-12-08)

Settles the parked decision recorded at `doc/findings-protocol-2026-11.md` →
"Parked decision — 1:1 deletion and conversation creation (2026-11-18, evening)". That section
keeps the reproduction; this file carries the decision and the plan.

## The problem, restated

Deleting a **live** 1:1 makes the deleter's daemon immediately start a replacement
(`ConversationModule::removeConversation` → `handleNewConversation`). The peer, being a contact,
joins the replacement silently and **keeps the ended copy** — so the peer ends up with two rows
for one person. Both sides deleting before they sync gives each a replacement, which is where
three rows come from.

Two separate symptoms follow from that one daemon behaviour, and they need different fixes:

| Side | Symptom | Fixed by |
|---|---|---|
| Peer (and the deleter in the mirror case) | a stale **ended** 1:1 row that never goes away | hiding superseded rows |
| Deleter | a dialog promising *"This action cannot be undone"*, after which the conversation is still there (empty) | correcting the list dialog's wording |

Hiding alone does **not** help the deleter: their replacement is *live*, not ended, so no
ended-row filter can touch it.

## Decision

**Keep `18e6461`** (a 1:1 "delete" leaves via `removeConversation`, so the peer sees "X left").
Reverting to the reference's behaviour — delete = remove the contact — would restore the silence
that `18e6461` was written to fix, where the peer's conversation just stops working with no
explanation.

Then two minimal changes:

1. **Hide superseded 1:1 rows.** An ended `ONE_TO_ONE` gets no list row when the same contact
   also has a non-ended 1:1. Hide only — see "Rejected" below on why we must not try to erase it.
2. **Make the conversation-list dialog say what it does** for a 1:1, and add the one action the
   list is missing.

### Rejected options

- **Option 1 as originally framed ("Clear history" vs "Remove contact").** The naming is wrong on
  both halves. There is no daemon call that clears a swarm's history — a swarm's history *is* its
  git repo — and the reference's action named "Clear" does not clear anything for a swarm: it
  leaves (see below). Its real history-clearing path only wipes local SQLite and is reachable only
  for a non-swarm conversation; the literal clear-history action in the details screen is
  commented out (`ConversationActionsFragment.kt:432-449`). Our own
  `Conversation.ConversationActionCallback.clearConversation` (`Conversation.kt:990`) is declared
  and implemented by nobody — dead code inherited from `libjamiclient`. What option 1 was
  reaching for is the leave/remove-contact pair below, which is what the reference actually has.
- **Option 3 (revert to the reference).** Re-breaks what `18e6461` fixed; see above.
- **Erasing the superseded swarm instead of hiding it.** Calling `removeConversation` on a 1:1
  whose contact is still present is *exactly* what triggers recreation. Doing it as cleanup would
  reproduce the recreation loop this decision exists to stop. The ended repo stays on disk and its
  messages become unreachable from the UI; that is the accepted cost.
- **A "previous conversation" entry point for the hidden history.** No screen exists for it, and
  someone who pressed delete is unlikely to want it. Not built.

### What the official client does — this is parity work, not invention

Traced through `jami-client-android` (2026-12-08). Both of its surfaces offer **two** actions on a
1:1, and its leave path is the same facade call we make:

| Surface | Action | Dialog | Ends in |
|---|---|---|---|
| List (`SmartListFragment.kt:230-241`) | `ACTION_CLEAR` → `SmartListPresenter.clearConversation` (`:84`) | `conversation_action_remove_title/message` | `removeConversation(accountId, uri, true)` → `mAccountService.removeConversation` — **the recreating leave path, identical to ours** |
| List | `ACTION_DELETE` → `SmartListPresenter.removeConversation` (`:110`) | `conversation_action_remove_this_title/message` | flag defaults to `false` → facade 1:1 branch → `removeContact` |
| Details (`ConversationActionsFragment.kt:325`) | `conversationRemove` → `launchClearAction` | `conversation_action_remove_title/message` | `removeConversation(…, true)` — leave |
| Details (`:269`) | `conversationDelete` → `launchDeleteSwarmOneToOneAction` | `conversation_action_remove_this_title/message` | `removeConversation(…)` → `removeContact` |

Note that for a swarm its action labelled "Clear" is **not** a history clear — it is a leave with an
honest dialog. The non-swarm branch of `clearConversation` is the only one that clears history.

So `18e6461` did not diverge from the reference in *behaviour*: the leave path exists there and is
offered on both surfaces. Where we diverge is that we **collapsed the list's two actions into one**
and labelled it `conversation_action_delete_this_title/message` — a string the reference uses
nowhere for a 1:1. Restoring the pair is parity work.

The **swipe gesture is ours alone**; the reference's list has no swipe-to-delete, so its mapping is
a free choice.

### Already correct — not touched

`ConversationDetailsScreen` already has the split, and both of its dialogs match their actions:

| Action | Dialog | Calls |
|---|---|---|
| "Delete contact" (`:837-863`) | `conversation_action_remove_this_title/message` — *"Delete this contact? / This will delete the contact and definitely clear the conversation history."* | `removeContact()` (`:570`) |
| "Leave conversation" (`:960-996`) | `conversation_action_remove_title/message` — *"Remove conversation? / This will remove this conversation without removing the contact."* | `leaveConversation()` (`:571`) |

The defect is confined to the conversation list.

## Status

**Implemented 2026-12-08.** Both parts are in `commonMain`, with five unit tests covering the
filter (`ConversationsViewModelTest`: hidden when superseded, independent of load order, a lone
ended 1:1 keeps its row, another peer's live 1:1 does not hide it, groups untouched). Suite: 1121
tests, 0 failures. The two-device behaviour is still unverified — `doc/verification-queue.md` §F.

## Plan

### 1. Hide superseded 1:1 rows

In `ConversationsViewModel.buildConversationItems` (`:560`), which already drops rows with
`mapNotNull` + `return@mapNotNull null` for the search query.

Before the `mapNotNull`, collect the contacts that have a **non-ended** 1:1:

```kotlin
val contactsWithLive1to1 = conversations
    .filter { !it.isGroup && !it.isEnded }
    .mapNotNull { runCatching { it.contact }.getOrNull()?.uri?.uri }
    .toSet()
```

then inside, drop the superseded row:

```kotlin
if (!isGroup && conversation.isEnded && contact?.uri?.uri in contactsWithLive1to1) {
    return@mapNotNull null
}
```

**Do not key this on `Contact.conversationUri`**, as the parked note suggested. That flow is set
by whichever 1:1 swarm was added last (`Account.kt:215`) and restored on removal
(`Account.kt:236`), so its value depends on daemon load order — if the ended copy is added after
the live one, a `conversationUri`-based predicate hides the wrong row. The pass above is
self-contained and order-independent.

`Conversation.isEnded` (`Conversation.kt:341`) already means "all non-user peers are LEFT or
BLOCKED", which is precisely the state the abandoned copy is in. `conversation.contact` throws
for groups with more than two members, hence the `isGroup` guard and `runCatching`.

### 2. Correct the conversation-list dialog, and add "Delete contact"

Two gestures feed one dialog today: swipe-end-to-start (`HomeScreen.kt:443-450`) and the
long-press menu's Delete (`:501`, `:903-922`), both setting `pendingDelete` and landing on
*"Delete this conversation? / This action cannot be undone."* (`:532-545`) →
`ConversationsViewModel.removeConversation` (`:512`) → the leave path.

That dialog is **true for a group** (you leave, nothing recreates, the row stays gone) and false
only for a 1:1. So the change is mode-aware, not a blanket rewiring. `ConversationItem` already
carries `isGroup` and `contactId` (`ConversationsViewModel.kt:76`, `:85`), so no state plumbing is
needed.

This restores the reference's pair, with the swipe gesture — which the reference does not have
— mapped to the reversible action:

| | Group | 1:1 |
|---|---|---|
| Swipe | unchanged — `conversation_action_delete_this_title/message` → leave | `conversation_action_remove_title/message` → leave |
| Menu "Delete" | as swipe | as swipe |
| Menu, new entry | — | "Delete contact" → `conversation_action_remove_this_title/message` → `removeContact` |

Principle: **swipe is the low-friction gesture, so it maps to the reversible action; the
irreversible one is reachable only from the menu and labels itself plainly.** This also gives the
list parity with the details screen.

All four strings already exist in `shared/src/commonMain/composeResources/values/strings.xml`
(`:353`, `:355`, `:360`, `:361`, `:364`, `:365`) and `delete_contact` at `:359`. **No new string
keys**, so no translation work.

The new menu entry needs a `removeContact(contactId)` path on `ConversationsViewModel` beside the
existing `removeConversation` (`:512`) — `contactService.removeContact(accountId, uri, ban = false)`,
matching `ContactDetailsViewModel.removeContact()`.

### 3. Not in scope

`ConversationFacade.removeConversation` (`:801`) is unchanged — its swarm branch is what
`18e6461` established and what the details screen's "Leave conversation" already relies on.

The dead `Conversation.ConversationActionCallback` (`Conversation.kt:990`) is left alone; removing
inherited code is a separate decision.

## Open and unconfirmed

- **The behaviour cannot be confirmed without a two-device run**, which is deferred
  (`doc/verification-queue.md`). What needs watching: after Alice leaves a 1:1, Bob is left with
  exactly one row, and Alice's replacement row appears empty rather than carrying the old history.
- **Both sides leaving while out of sync** gives each a live replacement. The filter hides the
  ended copies but leaves two *live* rows if the two replacements do not converge. Whether the
  daemon reconciles them via `findMatchingOneToOneConversation` is not established here.
- The related parked idea — redesigning New Conversation around the two real daemon modes — is
  untouched and stays parked in `doc/findings-protocol-2026-11.md`.
