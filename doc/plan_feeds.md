# Plan: Feeds

**Status (2026-12-28): DONE — all six phases on `main`, each CI-green. Run on hardware**
between two Android phones, and created on an iPhone (`verification-queue.md` entry 14). Built on the **cx.ring 507 library already installed** — the
509 bump was not a prerequisite (`daemon-upgrade.md` → "What moving to 509 means"). Creating a feed
works on Android and iOS, is wired but not yet run on macOS, and is absent on desktop, whose bridge is a stub; reading one works everywhere.

Each phase records below what the code decided, including the two places where upstream's own
fixes did not apply here and two defects upstream never had.

## What a feed is

An announcement space. Upstream's own wording: *"A dedicated space for sharing announcements and
updates."* You create one with a name, people are invited and **join** it, and the timeline renders
as **post cards** instead of chat bubbles. Comments sit collapsed under each post with a count, and
expand inline. Closer to a channel than to a group chat.

Technically it is **not a new transport**. A feed is a swarm conversation in a new mode:

- `Conversation.Mode` gains an eighth value, `Feed`, which the daemon numbers **5** (note 4 is
  skipped). It counts as both a swarm and a group.
- Creation is one call, `startFeedConversation(accountId)`, returning a conversation id.
- **A post is an ordinary swarm message; a comment is an ordinary reply** — a message whose
  `replyToId` points at the post. Nothing new goes over the wire.

## What already exists here

This is why the feature is moderate rather than large. jami-kmp already has:

| Needed | Where it already is |
|---|---|
| Replies, with reply rendering | `ChatScreen.kt` (`message.replyTo`), 13 files |
| Reactions | 8 files; upstream reuses the ordinary reaction picker for feeds too |
| Member roles, admin checks | `Conversation.kt` (`roles`, `MemberRole`) |
| Swarm groups, invitations, requests | the conversation request flow |
| **Per-reply write permissions** | `ConversationPermission` — see below |

The last one is the happy accident. The permission enum already distinguishes `Text` from
`TextReply` and `File` from `FileReply`, and `Conversation.canSendText(replyTo)` /
`canSendFile(replyTo)` already take the reply target. Upstream gates a feed's composer with exactly
those two predicates and nothing else — the only feed-specific behaviour is the hint string. **So
"followers may comment but not post" is already expressible**: deny `Text`, allow `TextReply`. No
new permission concept, no feed-specific role check.

## What is not needed, despite appearances

Upstream built feeds on top of its **threading** implementation (`ConversationThreadState`,
`ConversationThreads`, thread roots), and jami-kmp has no threading at all. That looks like a
prerequisite and is not: for a feed, upstream's `openThread` does not navigate anywhere — it adds
the post id to `expandedFeedPosts` and re-renders inline. The thread *navigation* surface (separate
thread screen, thread drafts, scroll restoration) is bypassed entirely. What feeds need is the
reply **grouping**, computed from `replyToId`. Upstream reused threading because it had it.

General message threading stays a separate, still-open item.

## Phases

### 1. Model and daemon

- `Conversation.Mode`: add `Feed`; include it in `isSwarm` and `isGroup`; map daemon value `5` in
  `fromDaemonOrNull`. Today an unknown mode throws, so a feed arriving from the daemon is a crash
  waiting to happen — this phase alone is worth landing.
- `DaemonBridgeApi.startFeedConversation(accountId): String` + the Android actual; `commonMain`
  no-op for the stub platforms, as with every other bridge method.
- `Conversation.isFeed()` and the smartlist equivalent.

### 2. Timeline projection

A pure function from the message list to posts-with-comments: top-level messages in order, each
carrying its replies and a count. Keyed by `replyToId`, no daemon involvement, no UI. Lives beside
the other conversation logic in `commonMain` and is unit-testable without Compose, which is where
the correctness of this feature actually lives.

### 3. Feed rendering

The bulk of the work, in `ChatScreen` or a feed-specific sibling:

- post cards rather than bubbles, over the feed timeline background;
- comments collapsed under their post, expanded per-post, position preserved while scrolling;
- a comment count and a comment/react affordance per card;
- composer hint "Write a post" at top level, "Write a comment" when replying — gated by the
  existing `canSendText`/`canSendFile`.

Attachments render the same in a post and in a comment; upstream needed a follow-up commit
(`881f8d7a2`) to align them, so build them from one path.

**Done 2026-12-28, split 3a/3b.** 3a put the state on `ChatState` (`isFeed`, `expandedPosts`,
derived `feedPosts`, `composerIsForComment`). 3b is `FeedScreen.kt`: `feedPosts`, a `LazyListScope`
extension, and a private `FeedPostCard`.

The shape the code settled on, which is worth not re-deciding:

- **`messageContent` is a slot.** `ChatScreen` hoisted its per-message `when (message.type)` into
  one `@Composable (MessageItem) -> Unit` and passes it to the post cards. Attachments, reactions,
  edits and the long-press menu are therefore identical in a post, a comment and an ordinary
  bubble because there is one implementation, not two that agree. That is the `881f8d7a2` failure
  made unrepresentable rather than guarded against.
- **A `LazyListScope` extension, not a screen.** A feed changes how messages are *arranged*, not
  the scroll position, the reverse layout, the history-paging indicator, or the screen machinery
  around them — the file saver, snackbars, dictation, search and mentions, roughly a thousand
  lines. A second screen would have duplicated all of it. The feed is one branch in the list body.
- **The hint is the only feed-specific composer behaviour**, as predicted: `MessageInputBar` took
  a `composerHint` parameter and nothing else changed.

The post composer reuses `write_a_message` rather than a new string, matching the reference.

### 4. Timeline filtering

Creation and membership events stay in history but do not render as feed rows. The subtlety
upstream hit (`ae1743bd3`): a history page can contain *only* hidden events, and treating that as
"exhausted" silently truncates the feed. Paging must continue past such a page, and must do so on
the next render rather than recursively.

**Done 2026-12-28.** The hiding itself landed in 3a. What remained was the paging, and the defect
here turned out to be a different one from upstream's:

- **Upstream's truncation cannot happen in this client.** `loadMore` sets
  `hasMoreHistory = newCount > previousCount` over `messages`, which holds every message including
  the hidden ones, so a page of only membership notices still counts as progress. Nothing needed
  changing there.
- **The trigger was the real fault.** It required `totalItems > 0`, so a feed whose loaded history
  is entirely membership notices drew no rows, had nothing to scroll, and therefore never asked
  for its first page — it would have stayed blank forever with its posts sitting unread on disk.
  Not a truncated feed, an empty one.

The fix is `ChatState.shouldPageWithoutScrolling`, derived from `renderedRowCount` (which counts
drawn rows, not messages). Put on the state rather than in the `snapshotFlow` so it is unit-
testable without Compose. It terminates because `hasMoreHistory` clears once a page adds no
messages, and it advances on that state change rather than by recursing, as the plan asked.

It also fixes the same thing for an ordinary conversation, where an empty list likewise cannot be
scrolled.

### 5. Invitations

A feed left by a follower stays joinable until accepted or dismissed, which upstream had to
serialize against removal and readiness callbacks (`ad6af156b`). Reuses the existing request UI; a
"Joinable feeds" grouping in the conversation list.

**Done 2026-12-28.** As with phase 4, the hard part was already here and the gap was elsewhere.

- **The serialization needs nothing.** `ad6af156b` is one line — `dispatch` →
  `dispatchAndClose` on `conversationRemoved` — and `DaemonCallbacksImpl` already does exactly
  that: a per-(account, conversation) FIFO route whose key is torn down after `Removed`, so a
  later request for the same conversation starts a fresh generation instead of queueing behind a
  dead one. Its comment already cites `ConversationCallbackDispatcher`. `removeSwarm` also leaves
  `pending` untouched, so leaving a feed does not drop its invitation.
- **The gap was that a feed invitation could not be told apart from any other.**
  `seedPendingRequest` sets `Mode.Request` and discarded `metadata["mode"]`, so nothing
  downstream could know what the invitation was *to* until it was accepted — and "Joinable feeds"
  had nothing to filter on.

The fix keeps the daemon's mode in `Conversation.requestMode`, which already existed for exactly
this purpose with `Syncing`; its documentation now covers both placeholder states. `isFeedRequest`
reads it, `PendingRequestItem.isFeed` carries it, and `PendingRequestsState` exposes
`joinableFeeds` / `conversationRequests`.

Two details worth keeping:

- The daemon poll sets `isFeed` from the request metadata directly, not from the model: a request
  that poll finds may never have passed through the live callback, so `requestMode` can be unset
  for it.
- The headings appear only when both kinds are present, and an unknown mode is never assumed to be
  a feed — otherwise a stranger's conversation request would be filed under "Joinable feeds".

### 6. Creation and filtering

A create-feed flow (name, then `startFeedConversation`) and a "Feeds" filter in the conversation
list.

**Done 2026-12-28, and the plan is finished.**

`NewFeedDialog` asks for a name and description; the chip sits beside "New Group" in the search
screen, where the reference puts it (`frag_home.xml`). `ConversationFilter.FEEDS` filters the
list, and the chip appears only once the account has a feed.

Four things the code decided:

- **Creation is left out where it cannot work** (desktop; Apple too until 2026-12-28). `DaemonBridgeApi.supportsFeedCreation`
  is false where the bridge is a stub, and the chip is left out there rather than offered as a
  button that does nothing. Reading and taking part in someone else's feed needs no such call and
  works everywhere.
- **A failed name must be retried against the same feed.** A feed exists the moment the daemon
  returns its id, so `NewConversationViewModel` holds that id until the name is written. Without
  it, every retry would leave another nameless feed behind. The reference keeps the id in saved
  state for the same reason; there is a test for it.
- **The Groups filter excludes feeds**, because `Mode.Feed.isGroup` is true and an announcement
  space listed among group chats is wrong. This matches `ConversationFilter.Groups` upstream.
- **A blank id is a failure, not a conversation.** `AccountService.startFeedConversation` throws
  for a SIP account and for a blank id rather than returning one, so no caller can navigate to
  nothing.

A feed still needs a name here, unlike a collaborative document, which falls back to "Untitled":
an unnamed announcement space tells an invitee nothing about what they are joining.

## Deliberately out of scope

- **The 3-argument `startFeedConversation`** — `(accountId, profile, inviteAllContacts)`, which
  creates a feed with a profile and invites current *and future* contacts without enrolling them
  until they subscribe. It needs the 509 bump. The 1-argument form is enough for every phase above,
  and the overload is additive, so this costs nothing later.
- **General message threading**, per the note above.
- **Android TV**, which has no feed surface here because it has no surface at all yet.

## Strings

Reuse upstream's keys, per the string-resource rule in `CLAUDE.md`: `new_feed`, `create_feed`,
`feed_name`, `feed_creation_hint`, `feed_created`, `feed_created_at`, `feed_details`,
`feed_conversation_name`, `joinable_feeds`, `joinable_feed_message`, `join_feed`,
`conversation_filter_feeds`.

**Correction, 2026-12-28.** This list first named `feed_write_post`, `feed_write_comment`,
`feed_comment`, `feed_comment_count`, `feed_reply`, `feed_comments_expanded` and
`feed_comments_collapsed` as upstream keys. They are not: upstream has none of them. Its composer
hint is `write_a_message` for a post and `conversation_thread_reply_hint` for a comment, and its
comment count is the plural `conversation_thread_replies`. Checked against
`jami-android/app/src/main/res/values/strings.xml` and `ConversationFragment.kt:426`.

So: the post composer reuses `write_a_message`, which this client already has. The comment count
takes upstream's `conversation_thread_replies` key and English, so the translation import finds
it. `feed_write_comment`, `feed_comment`, `feed_no_comments` and `feed_hide_comments` are
KMP-only, because upstream's comment wording is "Reply in thread" — it has a thread surface and
this client deliberately does not, so that string would name something that is not there.
