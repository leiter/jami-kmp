/*
 *  Copyright (C) 2004-2025 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package net.jami.ui.viewmodel

import androidx.lifecycle.ViewModel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.jami.services.VCardService
import net.jami.services.AccountEvent
import net.jami.services.expect.AudioRecorderService
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import net.jami.model.CallHistory
import net.jami.model.Contact
import net.jami.model.ContactEvent
import net.jami.model.ContactLocation
import net.jami.model.FeedPost
import net.jami.model.FeedTimeline
import net.jami.model.Account
import net.jami.model.Conversation
import net.jami.model.ConversationPermission
import net.jami.model.DataTransfer
import net.jami.model.Interaction
import net.jami.model.Uri
import net.jami.repository.DraftRepository
import net.jami.services.AccountService
import net.jami.services.ConversationFacade
import net.jami.services.ConversationEvent
import net.jami.services.DeviceRuntimeService
import net.jami.services.LocationUpdate
import net.jami.utils.Log
import net.jami.utils.StringUtils
import net.jami.utils.VCardUtils
import net.jami.ui.utils.Mentions

/**
 * Type of message content.
 */
enum class MessageType {
    Text,
    System,
    Call,
    Transfer,
    /** A collaborative document announcement. */
    CollabDoc,
    DateSeparator
}

/**
 * Item representing a single message or list decoration in the chat.
 *
 * All timestamps are in milliseconds.
 */
data class MessageItem(
    val id: String,
    val text: String,
    val author: String,
    /**
     * Raw ring id of the author, empty on an outgoing message and on list decorations.
     *
     * [author] is a display name and cannot stand in for it: two members of a group may carry
     * the same one, and a name resolves asynchronously, so grouping on it would regroup the
     * list the moment a lookup lands. Sequencing and the group avatar both key on this.
     */
    val authorUri: String = "",
    val timestamp: Long,
    val isOutgoing: Boolean,
    val type: MessageType = MessageType.Text,
    // Call-specific: filled when type == Call
    val isMissed: Boolean = false,
    val callDuration: Long = 0L,        // milliseconds; 0 = missed/unknown
    // Contact event: filled when type == System; resolved to localised string in composable
    val contactEventType: ContactEvent.Event? = null,
    // Collaborative document: filled when type == CollabDoc. [text] is the name it was created
    // with; the bubble asks for the current one. An edited announcement is a retired document.
    val documentId: String? = null,
    // Transfer-specific: filled when type == Transfer
    val transferStatus: Interaction.TransferStatus = Interaction.TransferStatus.INVALID,
    val totalSize: Long = 0L,
    val bytesProgress: Long = 0L,
    val fileId: String? = null,
    val isPicture: Boolean = false,
    val isAudio: Boolean = false,
    val isVideo: Boolean = false,
    /** Local path of the downloaded file; non-null only when TRANSFER_FINISHED. */
    val destinationPath: String? = null,
    val reactions: List<ReactionGroup> = emptyList(),
    val deliveryStatus: DeliveryStatus = DeliveryStatus.SENDING,
    val isEdited: Boolean = false,
    /** The message this one replies to, quoted above the bubble; null when it is not a reply. */
    val replyTo: ReplyPreview? = null,
    /**
     * This is the newest message the peers have acknowledged receiving
     * ([net.jami.model.Conversation.lastSent]). Only this one shows a delivered tick; the
     * reference client leaves every older delivered message unmarked.
     */
    val isLastSent: Boolean = false,
    /**
     * The peers whose read position is exactly this message
     * ([net.jami.model.Conversation.lastDisplayedMessages]). Rendered as their avatars beside
     * the bubble, which is how the reference — and every other modern messenger — shows who
     * has read how far. Empty on every other message, including older ones they have read.
     */
    val seenBy: List<SeenBy> = emptyList(),
    /**
     * First of a run of messages from one author, so this is the one that carries their name
     * (in a group) and the bubble's outer top corner.
     *
     * Both default to true, which makes every message a run of one — the ungrouped rendering
     * this screen had before [applySequencingTo] existed.
     */
    val isFirstInSequence: Boolean = true,
    /**
     * Last of that run: the one that carries the author's avatar (in a group), the timestamp
     * and the bubble's outer bottom corner.
     */
    val isLastInSequence: Boolean = true,
)

/**
 * A peer parked at a message because it is the last one they have read.
 *
 * [avatarBytes] is a `ByteArray`, so equality is written out by hand: the data class default
 * compares it by identity, and Compose would then redraw every bubble on each state update.
 */
class SeenBy(
    val uri: String,
    val displayName: String,
    val avatarBytes: ByteArray?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SeenBy) return false
        return uri == other.uri &&
            displayName == other.displayName &&
            (avatarBytes?.contentEquals(other.avatarBytes) ?: (other.avatarBytes == null))
    }

    override fun hashCode(): Int =
        (uri.hashCode() * 31 + displayName.hashCode()) * 31 + (avatarBytes?.contentHashCode() ?: 0)
}

/**
 * A quoted original message: shown above a reply bubble and in the composer while replying.
 */
data class ReplyPreview(
    val messageId: String,
    /** Display name of the original's author; null when it is the user's own message ("You"). */
    val author: String?,
    val text: String,
    /** False while the original is not in the loaded history yet; it is fetched in the background. */
    val isLoaded: Boolean = true,
)

/**
 * Aggregated delivery/read state for an outgoing message bubble.
 * SENDING = not yet confirmed, DELIVERED = remote received, READ = remote displayed,
 * FAILED = no daemon echo arrived within the send timeout,
 * WAITING_TO_SYNC = target 1:1 swarm is still bootstrapping; the message is held in memory and
 * flushed automatically once the conversation goes live (ConversationReady / peer join).
 */
enum class DeliveryStatus { SENDING, DELIVERED, READ, FAILED, WAITING_TO_SYNC }

/**
 * Why a message sent into this conversation right now cannot be delivered yet.
 *
 * libjami drops a message committed into a swarm with no peer device (finding F4), so such a
 * send is held in the durable outbox instead ([net.jami.services.SendQueueService]). That is
 * invisible on its own — the bubble carries a small clock glyph and nothing else — so the
 * composer says which of the two reasons applies. The reference client refuses the send
 * outright and shows the same two states as a banner.
 */
enum class MessageHold {
    /** The swarm's git repo is still being cloned from the peer. */
    SYNCING,

    /** A 1:1 whose peer the daemon still lists as only invited: they have not accepted yet. */
    AWAITING_PEER,
}

/**
 * A grouped emoji reaction: one entry per distinct emoji with an aggregated count.
 */
data class ReactionGroup(
    val emoji: String,
    val count: Int,
    val isMine: Boolean,
    val reactionIds: List<String> = emptyList(),
    /** Message ids of the current user's own reactions with this emoji (used to remove them). */
    val myReactionIds: List<String> = emptyList(),
)

/**
 * Information about a contact's shared location.
 */
data class ContactSharingInfo(
    val displayName: String,
    val location: ContactLocation,
)

/**
 * State for the chat / conversation detail screen.
 */
/**
 * What the daemon lets this account do in the open conversation, as the chat screen needs it.
 *
 * Every field defaults to true: a conversation whose permissions the daemon has not reported is
 * permissive (see [net.jami.model.Conversation.permissionsFlow]), and so is a SIP/legacy one,
 * which has no permission model at all. Sending a reply is a separate grant from sending a new
 * message, hence the pairs and the two helpers that pick between them.
 */
data class ChatPermissions(
    val sendText: Boolean = true,
    val sendTextReply: Boolean = true,
    val sendFile: Boolean = true,
    val sendFileReply: Boolean = true,
    val react: Boolean = true,
    val edit: Boolean = true,
    val deleteMessage: Boolean = true,
    val deleteFile: Boolean = true,
    val call: Boolean = true,
    /** Swarm-only, so false by default rather than permissive. */
    val createDocument: Boolean = false,
) {
    fun canSendText(replyTo: String?): Boolean =
        if (replyTo.isNullOrEmpty()) sendText else sendTextReply

    fun canSendFile(replyTo: String?): Boolean =
        if (replyTo.isNullOrEmpty()) sendFile else sendFileReply

    /** Deleting a file transfer is governed by its own grant; a call entry by neither. */
    fun canDelete(type: MessageType): Boolean = when (type) {
        MessageType.Transfer -> deleteFile
        MessageType.Call -> true
        // Retired through the documents list by its author, never deleted as a message.
        MessageType.CollabDoc -> false
        else -> deleteMessage
    }
}

/** Read this conversation's daemon grants into the shape the chat screen consumes. */
private fun Conversation.chatPermissions(): ChatPermissions = ChatPermissions(
    sendText = hasPermission(ConversationPermission.Text),
    sendTextReply = hasPermission(ConversationPermission.TextReply),
    sendFile = hasPermission(ConversationPermission.File),
    sendFileReply = hasPermission(ConversationPermission.FileReply),
    react = canReact(),
    edit = canEditMessage(),
    deleteMessage = hasPermission(ConversationPermission.Delete),
    deleteFile = hasPermission(ConversationPermission.DeleteFile),
    call = canPlaceCall(),
    createDocument = canCreateDocument(),
)

/** What the chat asks the screen to do about collaborative documents. */
sealed class ChatDocumentEvent {
    data class Open(val accountId: String, val conversationId: String, val documentId: String, val name: String) :
        ChatDocumentEvent()
    data object CreateFailed : ChatDocumentEvent()
}

data class ChatState(
    val messages: List<MessageItem> = emptyList(),
    val inputText: String = "",
    val conversationTitle: String = "",
    /** The swarm has synced no members yet: the header shows a localized "Syncing…". */
    val isTitleSyncing: Boolean = false,
    val contactAvatarBytes: ByteArray? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMoreHistory: Boolean = true,
    val isContactTyping: Boolean = false,
    /**
     * The peer's presence on the daemon's three levels. A boolean here could not distinguish a
     * live connection from a stale DHT announcement, so the header dot stayed green after the
     * peer's device had gone.
     */
    val contactPresence: Contact.PresenceStatus = Contact.PresenceStatus.OFFLINE,
    /** The status note the peer published, or empty when they have none. 1:1 conversations only. */
    val contactStatusNote: String = "",
    val searchQuery: String = "",
    val searchResults: List<MessageItem> = emptyList(),
    val isSearchActive: Boolean = false,
    /** Message to scroll to and briefly highlight after closing search. */
    val highlightedMessageId: String? = null,
    /** Whether a contact in this conversation is sharing their location. */
    val contactSharingLocation: ContactSharingInfo? = null,
    /**
     * The peer's ring ID URI (e.g. "ring:abc123…") for 1-to-1 conversations.
     * Empty for group conversations. Used as the call target instead of the
     * conversation ID — passing a conversation ID to placeCallWithMedia causes
     * "Found 0 device(s)" because the daemon treats it as an unknown ring ID.
     */
    val peerUri: String = "",
    /**
     * False when the only party to call would be this account itself (a self-conversation):
     * the call buttons are hidden instead of dialling the own id.
     */
    val canCall: Boolean = true,
    /**
     * A call is live in this swarm, hosted by any member. Nobody is rung for a group call — the
     * daemon only announces it to the conversation — so this is what makes it joinable at all
     * (gap C.1). Joining is just placing a call to the swarm: the daemon attaches the caller to
     * the running conference, which is why no separate join API exists here or in the reference.
     */
    val hasActiveCall: Boolean = false,
    /**
     * This device is *in* that call, as opposed to merely being told about it.
     *
     * The distinction is load-bearing. Placing a call into a conference this device already
     * hosts makes the daemon try to re-attach the host — "Invalid conference state in attach
     * participant: current ACTIVE_ATTACHED" — and then **destroys the conference**. So the strip
     * must offer to *return* here, never to join, and the call buttons must not place a second
     * call. Observed on two phones 2026-12-31: a working group call was torn down by pressing
     * call a second time.
     */
    val isInActiveCall: Boolean = false,
    /** True for SIP/legacy conversations that do not support messaging. */
    val isLegacy: Boolean = false,
    /**
     * Display names of this conversation's other members, for @mentions: what the composer
     * offers. Empty outside a group, where a mention has no one to disambiguate between.
     */
    val memberNames: List<String> = emptyList(),
    /**
     * What the bubbles highlight as mentions: [memberNames] plus our own name. Without our own,
     * a message mentioning us — the mention that matters most to the reader — showed as plain
     * text (two-simulator run, 2026-11-26). Empty outside a group.
     */
    val mentionNames: List<String> = emptyList(),
    /**
     * True for a group (swarm with more than two parties), false for a 1:1.
     *
     * The bubbles need it for the two rules the reference applies only in a group: the author's
     * name above the first message of a run, and their avatar beside the last. Naming the one
     * other person above every bubble of a 1:1 is noise, which is what this screen did before.
     */
    val isGroup: Boolean = false,
    /**
     * An announcement space: the timeline renders as post cards and replies as inline comments.
     * See `doc/plan_feeds.md`. A feed is also a group, so this narrows [isGroup] rather than
     * replacing it.
     */
    val isFeed: Boolean = false,
    /**
     * Ids of the posts whose comments are expanded.
     *
     * UI state rather than conversation state, and held here rather than in Compose so it
     * survives the list being rebuilt on every new message — which is constant in a live feed.
     */
    val expandedPosts: Set<String> = emptySet(),
    /**
     * Group members' avatars by raw ring id, for the avatar beside an incoming run.
     *
     * Read from disk once per peer and memoised, so the `ByteArray`s are the same instances on
     * every rebuild and this map compares equal across state updates despite `ByteArray`
     * equality being identity. Empty outside a group.
     */
    val memberAvatars: Map<String, ByteArray?> = emptyMap(),
    /** Members matching the mention being typed; empty when the user is not typing one. */
    val mentionSuggestions: List<String> = emptyList(),
    /** The message the next sent text replies to (composer reply bar); null when not replying. */
    val replyingTo: ReplyPreview? = null,
    /**
     * Daemon-reported error for this conversation (sync/merge failure, denied member change),
     * shown once as a snackbar and then cleared via [ChatViewModel.clearConversationError].
     */
    val conversationError: String? = null,
    /**
     * Set while a message sent now would be held in the durable outbox rather than delivered.
     * The composer shows a one-line notice; null means the conversation is live.
     */
    val messageHold: MessageHold? = null,
    /**
     * Every other member has left (or been blocked): nothing written here would reach anyone.
     * The composer gives way to "Conversation ended." — it stayed active after the peer left a
     * 1:1 (two simulators, 2026-11-18).
     */
    val isEnded: Boolean = false,
    /**
     * The conversation this screen is open on no longer exists — its contact was deleted or
     * blocked, the group was left, or it was removed from another device. The host navigates
     * back when this turns true; a state flag rather than an event, so acting on it twice is
     * harmless. Matches [net.jami.ui.viewmodel.ContactDetailsState.isGone]: deleting a contact
     * closed the details screen but left the chat underneath it open on a conversation the
     * daemon had already dropped (seen on a device 2026-11-07). The reference closes the whole
     * conversation.
     */
    /**
     * The grants that gate this screen's actions. The composer, the attach menu and the bubble
     * long-press menu read it rather than offering an action the daemon would refuse.
     */
    val permissions: ChatPermissions = ChatPermissions(),
    /**
     * Shown as a strip above the message list; null when the conversation can reach its peers.
     *
     * The composer is deliberately *not* disabled for either case — a message written offline is
     * still committed locally and delivered when the swarm comes back (and, for a not-yet-live
     * 1:1, held by the outbox). The reference does not disable it either; it only takes the call
     * buttons away when the account itself is off.
     */
    val connectivityBanner: ConnectivityBanner? = null,
    val isGone: Boolean = false,
) {
    /**
     * [messages] grouped into posts and their comments, for a feed.
     *
     * Derived rather than stored so it cannot drift from [messages], and empty for anything that
     * is not a feed so a caller cannot accidentally render an ordinary conversation as cards.
     */
    val feedPosts: List<FeedPost<MessageItem>>
        get() = if (!isFeed) emptyList() else FeedTimeline.project(
            items = messages,
            idOf = { it.id },
            replyToIdOf = { it.replyTo?.messageId },
            // Membership and creation notices stay in history but are not cards, matching the
            // reference client; a date separator is a list decoration, never a post.
            isRow = { it.contactEventType == null && it.type != MessageType.DateSeparator },
        )

    /**
     * How many rows the list actually draws.
     *
     * Not [messages] size: a feed hides creation and membership notices, so a conversation can
     * hold history and still draw nothing.
     */
    val renderedRowCount: Int
        get() = if (isFeed) feedPosts.size else messages.size

    /**
     * Whether more history should be requested even though the user has not scrolled.
     *
     * A feed whose loaded history is entirely membership notices draws no rows, so there is
     * nothing to scroll and the usual near-the-top trigger can never fire — the feed would stay
     * blank with its posts still unread on disk. Paging continues until a page adds no messages
     * at all, which is what clears [hasMoreHistory]; it is driven by that state changing rather
     * than by recursing.
     */
    val shouldPageWithoutScrolling: Boolean
        get() = hasMoreHistory && !isLoadingMore && renderedRowCount == 0

    /** Whether [postId]'s comments are showing. */
    fun isPostExpanded(postId: String): Boolean = postId in expandedPosts

    /**
     * What the composer should say it is for.
     *
     * The only feed-specific thing about the composer: whether a follower may post at all is
     * decided by [permissions], which already distinguishes a reply from a top-level message.
     */
    val composerIsForComment: Boolean
        get() = isFeed && replyingTo != null
}

/**
 * ViewModel for the chat screen displaying messages in a single conversation.
 *
 * Handles message loading, sending, and real-time updates via
 * ConversationFacade event observation.
 */
class ChatViewModel(
    private val conversationFacade: ConversationFacade,
    private val accountService: AccountService,
    private val deviceRuntimeService: DeviceRuntimeService,
    private val draftRepository: DraftRepository,
    private val audioRecorderService: AudioRecorderService,
    private val sendQueue: net.jami.services.SendQueueService,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /**
     * The source of device connectivity, for the "no network" banner.
     *
     * Optional because most tests have no interest in it and it is a platform `expect` class
     * with no constructor common code can call. When absent, connectivity is read as **up** —
     * never as down. Claiming "no network" because nothing is reporting one would be a lie, and
     * it matches the reference's own bias: `isConnected || isRegistered` prefers saying nothing
     * to crying offline at a working conversation. Production always supplies it through Koin.
     */
    private val hardwareService: net.jami.services.expect.HardwareService? = null,
    /**
     * Peer avatars go through [VCardService], never through a raw read of the vcf on disk.
     *
     * The daemon leaves a **0-byte** `profiles/{base64url(uri)}.vcf` behind when a profile
     * transfer starts and does not complete, and that placeholder is *newer* than the cached
     * picture. A raw read sees an empty file and reports "no avatar", blanking a picture the
     * device already has; [VCardService.loadPeerAvatar] knows that case and falls back to the
     * cache. This is why a peer's photo showed in the conversation list and a letter in the
     * chat header at the same moment (device, 2026-11-19): the list went through the service
     * and this screen did not.
     *
     * Defaulted so the many existing construction sites keep working; Koin passes the shared
     * singleton, which is what makes the in-memory cache common to every screen.
     */
    private val vCardService: VCardService = VCardService(deviceRuntimeService),
    /** Document announcements: their current name, renames, retirement, and creation. */
    private val collaborationService: net.jami.services.CollaborationService? = null,
) : ViewModel() {
    private val scope = scope

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state.asStateFlow()

    private var currentConversationId: String? = null

    /**
     * Whether the user can see this chat: false while another screen covers it or the app is in
     * the background. An arriving message counts as read only while true. See [onEnter], [onLeave].
     */
    @kotlin.concurrent.Volatile
    private var isOnScreen = true

    /** The conversation whose [Conversation.isVisible] this screen drives. */
    @kotlin.concurrent.Volatile
    private var shownConversation: Conversation? = null
    private var currentAccountId: String? = null
    private var searchJob: kotlinx.coroutines.Job? = null
    private var presenceJob: kotlinx.coroutines.Job? = null
    private var statusNoteJob: kotlinx.coroutines.Job? = null
    private var profileJob: kotlinx.coroutines.Job? = null
    private var permissionsJob: kotlinx.coroutines.Job? = null
    private var connectivityJob: kotlinx.coroutines.Job? = null
    /** Replied-to message ids already requested from the daemon (see [replyPreview]). */
    private val requestedReplyOriginals = mutableSetOf<String>()

    /** Ring ids already handed to the name service, so each is looked up at most once. */
    private val requestedNameLookups = mutableSetOf<String>()

    init {
        // A registered name resolved after a row was rendered: swap the hex id for the name.
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.RegisteredNameFound &&
                    event.state == 0 && event.name.isNotEmpty()
                ) {
                    applyResolvedName(event.address, event.name)
                }
            }
        }

        // A held message was handed to the daemon by SendQueueService (the conversation went
        // live): show its bubble as "sending" and arm the no-echo watchdog.
        scope.launch {
            sendQueue.dispatched.collect { entry ->
                if (entry.conversationId != currentConversationId) return@collect
                val bubbleId = outboxBubbleId(entry.id)
                _state.update { current ->
                    current.copy(messages = current.messages.map {
                        if (it.id == bubbleId) it.copy(deliveryStatus = DeliveryStatus.SENDING) else it
                    })
                }
                armSendWatchdog(bubbleId)
                refreshMessageHold()
            }
        }

        // Observe incoming message events for the active conversation
        scope.launch {
            conversationFacade.conversationEvents.collect { event ->
                val convId = currentConversationId ?: return@collect
                when (event) {
                    is ConversationEvent.MessageReceived -> {
                        if (event.conversationId == convId) {
                            appendMessage(event)
                        }
                    }
                    is ConversationEvent.ActiveCallsChanged -> {
                        if (event.conversationId == convId) {
                            val conversation = accountService.getAccount(event.accountId)
                                ?.getSwarm(convId)
                            _state.update { it.copy(
                                hasActiveCall = event.activeCalls.isNotEmpty(),
                                isInActiveCall = conversation.isThisDeviceInACall(),
                            ) }
                        }
                    }
                    is ConversationEvent.MessageUpdated -> {
                        if (event.conversationId == convId) {
                            updateMessage(event)
                        }
                    }
                    is ConversationEvent.SwarmLoaded -> {
                        if (event.conversationId == convId) {
                            loadMessagesFromHistory()
                            ensurePresenceSubscription()
                        }
                    }
                    is ConversationEvent.ComposingStatusChanged -> {
                        if (event.conversationId == convId) {
                            _state.update { it.copy(isContactTyping = event.status != 0) }
                        }
                    }
                    is ConversationEvent.MessagesFound -> {
                        if (event.conversationId == convId) {
                            handleSearchResults(event.messages)
                        }
                    }
                    is ConversationEvent.DataTransferEvent -> {
                        if (event.conversationId == convId) {
                            loadMessagesFromHistory()
                        }
                    }
                    is ConversationEvent.MessageStatusChanged -> {
                        if (event.conversationId == convId) updateDeliveryStatus(event)
                    }
                    is ConversationEvent.ConversationError -> {
                        if (event.conversationId == convId) {
                            _state.update { it.copy(conversationError = event.message) }
                        }
                    }
                    is ConversationEvent.DataTransferProgress -> {
                        if (event.conversationId == convId) {
                            // Targeted update: only this message's progress, no full rebuild.
                            _state.update { current ->
                                val idx = current.messages.indexOfFirst { it.id == event.interactionId }
                                if (idx < 0) return@update current
                                current.copy(messages = current.messages.toMutableList().also {
                                    it[idx] = it[idx].copy(
                                        bytesProgress = event.bytesProgress,
                                        totalSize = if (event.totalSize > 0L) event.totalSize else it[idx].totalSize,
                                    )
                                })
                            }
                        }
                    }
                    // The conversation may have become able to take messages (or stopped being
                    // able to): re-evaluate the composer notice.
                    // Also when the mode becomes known: a group opened straight after accepting
                    // its invitation loads before the clone finishes and reads as a 1:1, which
                    // left the joiner without @mention suggestions (two-simulator run,
                    // 2026-11-26).
                    is ConversationEvent.ConversationReady -> {
                        if (event.conversationId == convId) {
                            refreshMessageHold()
                            refreshMemberNames()
                            // The members may only now be known, which is the one thing the
                            // presence subscription needs and may not have had at load time.
                            ensurePresenceSubscription()
                        }
                    }
                    is ConversationEvent.MemberEvent -> {
                        if (event.conversationId == convId) {
                            refreshMessageHold()
                            refreshMemberNames()
                            // The members may only now be known, which is the one thing the
                            // presence subscription needs and may not have had at load time.
                            ensurePresenceSubscription()
                        }
                    }
                    is ConversationEvent.ConversationRemoved -> {
                        if (event.conversationId == convId) {
                            Log.d(TAG, "conversation $convId was removed; leaving the chat")
                            _state.update { it.copy(isGone = true) }
                        }
                    }
                    is ConversationEvent.ReactionAdded -> {
                        if (event.conversationId == convId) rebuildMessageReactions(event.messageId)
                    }
                    is ConversationEvent.ReactionRemoved -> {
                        if (event.conversationId == convId) rebuildMessageReactions(event.messageId)
                    }
                    else -> { /* Handled elsewhere */ }
                }
            }
        }
    }

    /**
     * Show or hide a post's comments.
     *
     * Unlike the reference client, opening a post's comments does not navigate anywhere: a feed
     * expands them in place. That is why feeds need no thread-navigation surface here, and why
     * this is a set rather than a current-root pointer — several posts can be open at once.
     */
    fun toggleFeedComments(postId: String) {
        if (postId.isEmpty()) return
        _state.value = _state.value.let { current ->
            current.copy(
                expandedPosts = if (postId in current.expandedPosts) {
                    current.expandedPosts - postId
                } else {
                    current.expandedPosts + postId
                }
            )
        }
    }

    /**
     * Load a conversation by its ID. Sets up observation and loads history.
     *
     * @param conversationId The swarm or legacy conversation ID.
     */
    fun loadConversation(requestedConversationId: String) {
        // Which instance is loading, and is it the one the screen renders? If two instances
        // load the same conversation and only one ever reaches subscribeToPresenceUpdates,
        // the other renders the default OFFLINE forever -- which is what leaving the screen
        // and coming back would repair.
        Log.d(TAG, "loadConversation $requestedConversationId vm=${this.hashCode()}")
        scope.launch {
            _state.update { it.copy(isLoading = true) }
            try {
                // Callers disagree about the scheme: the conversation list passes a bare id,
                // the accept-an-invitation path passes `swarm:<id>`. Unnormalised, the latter
                // built `swarm:swarm:<id>`, matched nothing, and left the screen showing its own
                // route argument as the title with no history and nothing marked read.
                // `Uri.fromString` is a no-op on an id that already has no scheme.
                val conversationId = Uri.fromString(requestedConversationId).rawRingId
                val account = accountService.currentAccount.value ?: return@launch
                currentAccountId = account.accountId
                currentConversationId = conversationId

                // Observe drafts for this account
                draftRepository.observeAccount(account.accountId)

                // Try swarm URI first; fall back to searching all conversations by rawRingId
                // for legacy (SIP) conversations whose URI uses ring:/sip: scheme, not swarm:.
                val swarmUri = Uri(Uri.SWARM_SCHEME, conversationId)
                val conversation = conversationFacade.getConversation(account.accountId, swarmUri)
                    ?: accountService.getAccount(account.accountId)
                        ?.getConversations()
                        ?.find { it.uri.rawRingId == conversationId }

                // `contact` throws for a group, and this whole block is inside a try/catch, so
                // reading it here used to abort the rest of loadConversation for any group chat
                // — the header fell back to the default state. `title` handles both.
                // A conversation with no members yet has a deliberately empty title; the
                // screen puts the localized "Syncing…" there, so do not fall back to the id.
                val isTitleSyncing = conversation?.isUnnamedSyncing == true
                val title = conversation?.title?.takeIf { it.isNotBlank() }
                    ?: if (isTitleSyncing) "" else conversationId
                // A group or feed has its own photo in the swarm profile; only a 1:1 takes its
                // picture from the peer's vCard, and `contactOrNull` is null for a group anyway.
                val avatarBytes = conversation?.profileFlow?.value?.avatar?.takeIf { it.isNotEmpty() }
                    ?: conversation?.contactOrNull?.let { contact ->
                        vCardService.loadPeerAvatar(account.accountId, contact.uri.rawRingId)
                    }
                val peerUri = conversation?.contactOrNull?.uri?.uri ?: ""
                val isLegacy = conversation?.isLegacy ?: false
                // The half of the call gate that cannot change while the chat is open.
                callPeerEligible =
                    conversation?.isSelfConversation != true && !account.isOwn(peerUri)
                Log.d(TAG, "loadConversation: id=$conversationId contact=${conversation?.contactOrNull?.uri} peerUri=$peerUri isGroup=${conversation?.isGroup} isLegacy=$isLegacy")
                _state.update { it.copy(
                    conversationTitle = title,
                    isTitleSyncing = isTitleSyncing,
                    memberNames = groupMemberNames(conversation),
                    mentionNames = groupMentionNames(conversation),
                    isGroup = conversation?.mode?.isGroup == true,
                    isFeed = conversation?.isFeed == true,
                    memberAvatars = groupMemberAvatars(conversation),
                    contactAvatarBytes = avatarBytes,
                    hasMoreHistory = true,
                    isLoadingMore = false,
                    replyingTo = null,
                    peerUri = peerUri,
                    canCall = callPeerEligible && conversation?.canPlaceCall() != false,
                    isLegacy = isLegacy,
                    permissions = conversation?.chatPermissions() ?: ChatPermissions(),
                    // Seeded here, not only from the event: a call that started before this
                    // screen opened has already been announced, and waiting for the next event
                    // would hide an in-progress call from whoever just walked in.
                    hasActiveCall = conversation?.activeCallsFlow?.value?.isNotEmpty() == true,
                    isInActiveCall = conversation.isThisDeviceInACall(),
                ) }
                conversation?.let(::subscribeToPermissions)
                observeConnectivity(account.accountId)
                // Before the history load below, which suspends until the daemon answers:
                // the composer notice must be right from the moment the screen appears.
                refreshMessageHold()

                // Mark conversation as visible and read all pending messages.
                // Mirrors Android ConversationPresenter.resume().
                if (conversation != null) {
                    if (shownConversation !== conversation) shownConversation?.isVisible = false
                    shownConversation = conversation
                    conversation.isVisible = isOnScreen
                    // Looking at the chat means the join prompt has done its job, or never
                    // should have been shown; the banner on screen says the same thing.
                    if (isOnScreen) conversationFacade.onConversationVisible(conversation)
                    // Before the history load too: it waits for the daemon without a timeout,
                    // and a load that never finished left the unread counter standing.
                    // Not when the user left meanwhile; onEnter() reads it on return.
                    if (isOnScreen) conversationFacade.readMessages(account, conversation, cancelNotification = true)
                    conversationFacade.loadConversationHistory(conversation)
                    if (isOnScreen) conversationFacade.readMessages(account, conversation, cancelNotification = true)
                }

                // Load saved draft for this conversation
                val draft = draftRepository.getDraft(conversationId)
                if (draft != null && draft.text.isNotEmpty()) {
                    _state.update { it.copy(inputText = draft.text) }
                }

                loadMessagesFromHistory()

                // Subscribe to presence updates for the contact
                ensurePresenceSubscription()
                conversation?.contactOrNull?.let { contact ->
                    subscribeToProfileUpdates(account.accountId, contact)
                }

                // Subscribe to location updates for this conversation
                subscribeToLocationUpdates(account.accountId, conversationId)
            } catch (e: Exception) {
                _state.update { it.copy(isLoading = false) }
            } finally {
                // Cleared here rather than on each path: the `?: return@launch` above exits
                // the coroutine without unwinding to the catch block, which left isLoading
                // stuck true whenever there was no current account — a spinner that never
                // stopped. Covers the success path too.
                _state.update { it.copy(isLoading = false) }
            }
        }
    }

    /**
     * Subscribe to location updates for the current conversation.
     */
    private fun subscribeToLocationUpdates(accountId: String, conversationId: String) {
        scope.launch {
            // Load any existing contact locations
            val existingLocations = accountService.getContactLocations(accountId, conversationId)
            if (existingLocations.isNotEmpty()) {
                // Get the first contact's location (for 1-to-1 conversations)
                val (contactUri, location) = existingLocations.entries.first()
                val account = accountService.getAccount(accountId) ?: return@launch
                val contact = account.getContactFromCache(Uri.fromId(contactUri))
                _state.update { it.copy(
                    contactSharingLocation = ContactSharingInfo(contact.displayUsername, location)
                ) }
            }

            // Subscribe to location updates
            accountService.locationUpdates
                .filter { it.accountId == accountId && it.conversationId == conversationId }
                .collect { update ->
                    when (update) {
                        is LocationUpdate.Position -> {
                            val account = accountService.getAccount(accountId) ?: return@collect
                            val contact = account.getContactFromCache(Uri.fromId(update.contactUri))
                            _state.update { it.copy(
                                contactSharingLocation = ContactSharingInfo(
                                    displayName = contact.displayUsername,
                                    location = update.location,
                                )
                            ) }
                        }
                        is LocationUpdate.Stop -> {
                            _state.update { it.copy(contactSharingLocation = null) }
                        }
                    }
                }
        }
    }

    /**
     * Subscribe to presence updates for the conversation contact.
     */
    /**
     * Whether this conversation has anybody callable in it at all, leaving permissions aside:
     * false for the self-conversation and for one whose only peer is this account.
     *
     * Kept because it cannot change while the chat is open, whereas the permission half of the
     * call gate can — see [subscribeToPermissions], which has to recompute `canCall` and would
     * otherwise have no way to know the unchanging half.
     */
    private var callPeerEligible: Boolean = true

    /** The contact the presence subscription is currently attached to, if any. */
    private var presenceContactUri: String? = null

    /**
     * Attach the presence subscription, now or as soon as the contact exists.
     *
     * The subscription used to be made once, inside `conversation?.contactOrNull?.let { ... }` at
     * the end of the conversation load. When the members had not resolved by that instant the
     * `?.let` did nothing, silently, and nothing ever retried: the screen then held the default
     * OFFLINE for as long as it stayed open, whatever the peer was really doing. Measured on a
     * Pixel 7a on 2027-01-01 — a failing entry logged no `presence subscribe` line at all, and the
     * composable read `flowValue=OFFLINE` straight from its own ViewModel. Leaving the screen and
     * returning repaired it because that ran the load again, which is what made it look random.
     *
     * So this is called from the load *and* from the events that mean "members are known now"
     * (ConversationReady, MemberEvent, SwarmLoaded). It is idempotent: re-attaching to the same
     * contact is skipped, and attaching to a different one cancels the old job first.
     */
    private fun ensurePresenceSubscription() {
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        val conversation =
            conversationFacade.getConversation(accountId, Uri(Uri.SWARM_SCHEME, conversationId))
        val contact = conversation?.contactOrNull ?: return
        if (presenceContactUri == contact.uri.uri && presenceJob?.isActive == true) return
        presenceContactUri = contact.uri.uri
        subscribeToPresenceUpdates(contact)
    }

    private fun subscribeToPresenceUpdates(contact: Contact) {
        presenceJob?.cancel()
        // The top bar's dot has been wrong on entry and right after leaving and returning.
        // Two candidate causes and this log separates them: either no update reaches this
        // screen at all (the conversation holds a Contact that is not the account cache's, so
        // ContactService writes presence to a different object), or updates arrive and the
        // screen does not follow them. Log the value the subscription starts from and every
        // value it is handed afterwards.
        Log.d(TAG, "presence subscribe ${contact.uri.rawRingId} obj=${contact.hashCode()} starts=${contact.presenceStatus.value} vm=${this.hashCode()}")
        presenceJob = scope.launch {
            contact.presenceStatus.collect { status ->
                Log.d(TAG, "presence update ${contact.uri.rawRingId} -> $status vm=${this@ChatViewModel.hashCode()}")
                _state.update { it.copy(contactPresence = status) }
                // Read back. If this prints the new value and the screen still shows the old
                // one, the state is right and the view is reading something else; if a later
                // line shows it reverted, some other coroutine captured _state.value before
                // this write and put its own copy back afterwards (a lost update).
            }
        }
        statusNoteJob?.cancel()
        statusNoteJob = scope.launch {
            contact.statusNote.collect { note ->
                _state.update { it.copy(contactStatusNote = note) }
            }
        }
    }

    /**
     * Watch device connectivity and this account's registration for the error strip.
     *
     * Pinned to the conversation's account rather than the current one: the chat stays open on
     * its own account even if another is switched to. See [connectivityBannerFlow] for why the
     * account is read through `accountEvents`.
     */
    private fun observeConnectivity(accountId: String) {
        connectivityJob?.cancel()
        connectivityJob = scope.launch {
            connectivityBannerFlow(hardwareService, accountService) { accountId }
                .collect { banner ->
                    _state.update { it.copy(connectivityBanner = banner) }
                }
        }
    }

    /**
     * Keep the screen's grants current while it is open.
     *
     * A role change — being promoted, banned or unbanned — alters what this account may do
     * without the conversation being reopened, and `ConversationFacade` re-reads the grants on
     * every member event, so this screen follows the flow rather than sampling it once.
     */
    private fun subscribeToPermissions(conversation: Conversation) {
        permissionsJob?.cancel()
        permissionsJob = scope.launch {
            conversation.permissionsFlow.collect {
                _state.update { state ->
                    state.copy(
                        permissions = conversation.chatPermissions(),
                        // The call buttons are gated on `canCall`, not on `permissions.call`, so
                        // refreshing only the latter left them on screen after a ban — tapping one
                        // then reached a daemon that would refuse it. `canPlaceCall()` rather than
                        // the Call grant alone, because hosting a conference is its own route.
                        canCall = callPeerEligible && conversation.canPlaceCall(),
                    )
                }
            }
        }
    }

    /**
     * Keep the chat header's name and avatar current when the peer's profile arrives while the
     * chat is open (ContactService sets Contact.loadedProfile on daemon ProfileReceived) — like
     * libjamiclient's observeContact, instead of only reading them once in loadConversation().
     */
    private fun subscribeToProfileUpdates(accountId: String, contact: Contact) {
        profileJob?.cancel()
        profileJob = scope.launch {
            // Skip the current value: loadConversation() has just rendered it.
            contact.profileFlow.drop(1).collect {
                val avatarBytes = vCardService.loadPeerAvatar(accountId, contact.uri.rawRingId)
                _state.update {
                    it.copy(conversationTitle = contact.displayUsername, contactAvatarBytes = avatarBytes)
                }
                // Rows rendered before the profile arrived ("<hex> has joined…") show the hex id
                // until the chat is reopened; give them the name now, as a resolved username does.
                contact.displayName?.let { applyResolvedName(contact.uri.rawRingId, it) }
            }
        }
    }

    /**
     * Send the current input text as a message.
     */
    fun sendMessage() {
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)

        val textToSend = _state.value.inputText.trim()
        if (textToSend.isEmpty()) return
        val replyTo = _state.value.replyingTo?.messageId
        _state.update { it.copy(inputText = "", replyingTo = null, mentionSuggestions = emptyList()) }

        // Stop the typing indicator on the recipient side immediately.
        conversationFacade.setIsComposing(accountId, conversationUri, false)

        scope.launch { draftRepository.clearDraft(conversationId) }

        sendOptimistic(accountId, conversationUri, textToSend, replyTo)
    }

    /**
     * Start replying to [messageId]: the composer shows the quoted message and the next sent text
     * carries it as `reply-to` (jami-android-client ConversationFragment.startReplyTo).
     */
    fun startReply(messageId: String) {
        val item = _state.value.messages.firstOrNull { it.id == messageId } ?: return
        if (!isReplyable(item)) return
        _state.update {
            it.copy(replyingTo = ReplyPreview(messageId, item.author.takeUnless { item.isOutgoing }, item.text))
        }
    }

    fun cancelReply() {
        _state.update { it.copy(replyingTo = null) }
    }

    /**
     * Consume the message the composer is replying to: returns its id and clears the banner, so
     * the send about to happen carries it exactly once. [sendMessage] does the same inline; a
     * file send goes through here because the picker, the camera and the recorder all land in
     * [sendFile] and each of them must clear the banner it was started from.
     */
    private fun takeReplyTo(): String? {
        val replyTo = _state.value.replyingTo?.messageId ?: return null
        _state.update { it.copy(replyingTo = null) }
        return replyTo
    }

    /** Only committed text and file messages can be replied to (not pending sends or events). */
    fun isReplyable(item: MessageItem): Boolean =
        (item.type == MessageType.Text || item.type == MessageType.Transfer) &&
            !item.id.startsWith("pending-") && !item.id.startsWith("outbox-")

    /**
     * Re-send a message that previously failed to get a daemon echo within [SEND_TIMEOUT_MS].
     * Drops the failed bubble and re-runs the same optimistic-send flow as [sendMessage].
     */
    fun retryMessage(messageId: String) {
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)

        val failed = _state.value.messages.firstOrNull { it.id == messageId } ?: return
        if (failed.deliveryStatus != DeliveryStatus.FAILED) return

        _state.update { current ->
            current.copy(messages = applySequencingTo(current.messages.filterNot { it.id == messageId }))
        }

        sendOptimistic(accountId, conversationUri, failed.text, failed.replyTo?.messageId)
    }

    /**
     * Insert an optimistic "sending" bubble, dispatch the daemon send, and arm a timeout that
     * flips the bubble to FAILED if [ConversationEvent.MessageReceived] never echoes it back.
     */
    private fun sendOptimistic(accountId: String, conversationUri: Uri, text: String, replyTo: String? = null) {
        val optimisticId = "pending-${Clock.System.now().toEpochMilliseconds()}"

        // A message committed while the swarm has no peer device (still syncing, or a 1:1 whose
        // peer has not joined) is never delivered by libjami (finding F4). Hold it in the durable
        // outbox instead; SendQueueService sends it once the conversation is live, even after an
        // app restart, and the bubble shows WAITING_TO_SYNC meanwhile.
        if (sendQueue.shouldHold(accountId, conversationUri)) {
            scope.launch {
                val entry = sendQueue.enqueue(accountId, conversationUri.rawRingId, text, replyTo)
                _state.update { current ->
                    val id = outboxBubbleId(entry.id)
                    // enqueue() may already have sent it (conversation went live meanwhile).
                    if (current.messages.any { it.id == id }) current
                    else current.copy(messages = applySequencingTo(current.messages + heldBubble(entry)))
                }
                refreshMessageHold()
            }
            return
        }

        val optimisticItem = MessageItem(
            id = optimisticId,
            text = text,
            author = "",
            timestamp = Clock.System.now().toEpochMilliseconds(),
            isOutgoing = true,
            type = MessageType.Text,
            deliveryStatus = DeliveryStatus.SENDING,
            replyTo = replyTo?.let { replyPreview(it) },
        )
        _state.update { it.copy(messages = applySequencingTo(it.messages + optimisticItem)) }

        dispatchSend(accountId, conversationUri, optimisticId, text, replyTo)
    }

    /**
     * Re-evaluate whether this conversation can take a message, for the composer notice.
     *
     * Asks [net.jami.services.SendQueueService] rather than deciding again here, so the notice
     * and the hold cannot disagree; the mode only picks the wording.
     */
    private fun refreshMessageHold() {
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        val uri = Uri(Uri.SWARM_SCHEME, conversationId)
        val hold = if (!sendQueue.shouldHold(accountId, uri)) {
            null
        } else if (conversationFacade.getConversation(accountId, uri)?.mode == Conversation.Mode.OneToOne) {
            // Live 1:1 whose peer is still only invited — the swarm exists, they have not joined.
            MessageHold.AWAITING_PEER
        } else {
            MessageHold.SYNCING
        }
        if (_state.value.messageHold != hold) {
            _state.update { it.copy(messageHold = hold) }
        }
        val ended = conversationFacade.getConversation(accountId, uri)?.isEnded == true
        if (_state.value.isEnded != ended) {
            _state.update { it.copy(isEnded = ended) }
        }
    }

    private fun outboxBubbleId(entryId: Long) = "outbox-$entryId"

    private fun heldBubble(entry: net.jami.services.OutboxEntry) = MessageItem(
        id = outboxBubbleId(entry.id),
        text = entry.body,
        author = "",
        timestamp = entry.createdAt,
        isOutgoing = true,
        type = MessageType.Text,
        deliveryStatus = DeliveryStatus.WAITING_TO_SYNC,
        replyTo = entry.replyTo?.let { replyPreview(it) },
    )

    /**
     * Fire the actual daemon send for an already-inserted optimistic bubble and arm the
     * no-echo -> FAILED watchdog. Shared by the immediate-send path and the deferred sync flush.
     */
    private fun dispatchSend(
        accountId: String, conversationUri: Uri, optimisticId: String, text: String, replyTo: String?,
    ) {
        scope.launch {
            accountService.sendConversationMessage(accountId, conversationUri, text, replyTo)
        }
        armSendWatchdog(optimisticId)
    }

    private fun armSendWatchdog(optimisticId: String) {
        // If the daemon never echoes this message back (network drop, rejected commit, …),
        // flip the still-pending bubble to FAILED instead of leaving it stuck on "sending"
        // forever. Reconciliation in appendMessage() cancels this by removing the item first.
        scope.launch {
            kotlinx.coroutines.delay(SEND_TIMEOUT_MS)
            _state.update { current ->
                val idx = current.messages.indexOfFirst { it.id == optimisticId }
                if (idx < 0) return@update current
                if (current.messages[idx].deliveryStatus != DeliveryStatus.SENDING) return@update current
                val messages = current.messages.toMutableList()
                messages[idx] = messages[idx].copy(deliveryStatus = DeliveryStatus.FAILED)
                current.copy(messages = messages)
            }
        }
    }

    /**
     * Send the default emoji (thumbs up) as a message.
     */
    fun sendEmoji() {
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)

            // Send thumbs up emoji
            accountService.sendConversationMessage(accountId, conversationUri, "👍")
        }
    }

    /**
     * Check if camera permission is granted.
     */
    fun hasCameraPermission(): Boolean {
        return deviceRuntimeService.hasCameraPermission()
    }

    /**
     * Check if location permission is granted.
     */
    fun hasLocationPermission(): Boolean {
        return deviceRuntimeService.hasLocationPermission()
    }

    /**
     * Send an image file as a message.
     *
     * @param imagePath Absolute path to the image file.
     */
    fun sendImage(imagePath: String) {
        val replyTo = takeReplyTo()
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)

            Log.i("ChatViewModel", "Sending image: $imagePath")

            // Get the conversation object
            val conversation = conversationFacade.getConversation(accountId, conversationUri)
            if (conversation != null) {
                conversationFacade.sendFile(conversation, conversationUri, imagePath, replyTo)
            } else {
                Log.e("ChatViewModel", "Failed to send image: conversation not found")
            }
        }
    }

    /**
     * Send any file as a message.
     *
     * @param filePath Absolute path to the file.
     */
    fun sendFile(filePath: String) {
        val replyTo = takeReplyTo()
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)

            Log.i("ChatViewModel", "Sending file: $filePath")

            // Get the conversation object
            val conversation = conversationFacade.getConversation(accountId, conversationUri)
            if (conversation != null) {
                conversationFacade.sendFile(conversation, conversationUri, filePath, replyTo)
            } else {
                Log.e("ChatViewModel", "Failed to send file: conversation not found")
            }
        }
    }

    // ==================== Audio Recording ====================

    private val _isRecordingAudio = MutableStateFlow(false)
    val isRecordingAudio: StateFlow<Boolean> = _isRecordingAudio.asStateFlow()

    fun startAudioRecording() {
        val path = "${deviceRuntimeService.getCachePath()}/recording_${Clock.System.now().epochSeconds}.m4a"
        audioRecorderService.startRecording(path)
        _isRecordingAudio.value = true
    }

    fun stopAudioRecording() {
        val path = audioRecorderService.stopRecording() ?: run {
            _isRecordingAudio.value = false
            return
        }
        _isRecordingAudio.value = false
        sendFile(path)
    }

    fun cancelAudioRecording() {
        audioRecorderService.cancelRecording()
        _isRecordingAudio.value = false
    }

    /**
     * Handle taking a picture with the camera.
     * This requires platform-specific implementation.
     */
    fun takePicture() {
        // Check camera permission
        if (!deviceRuntimeService.hasCameraPermission()) {
            // TODO: Request camera permission through platform-specific mechanism
            Log.w("ChatViewModel", "Camera permission not granted")
            return
        }

        // TODO: Platform-specific camera implementation
        // Android: Launch ACTION_IMAGE_CAPTURE intent
        // iOS: Use UIImagePickerController or Camera API
        // For now, this is a placeholder that demonstrates the flow
        Log.i("ChatViewModel", "takePicture called - platform-specific implementation needed")

        // Once image is captured, it should be sent via:
        // scope.launch {
        //     val accountId = currentAccountId ?: return@launch
        //     val conversationId = currentConversationId ?: return@launch
        //     val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
        //     conversationFacade.sendFile(accountId, conversationUri, filePath)
        // }
    }

    /**
     * Update the text input field.
     *
     * @param text New input text.
     */
    fun updateInput(text: String) {
        _state.update { it.copy(
            inputText = text,
            mentionSuggestions = mentionSuggestionsFor(text),
        ) }
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        conversationFacade.setIsComposing(accountId, Uri(Uri.SWARM_SCHEME, conversationId), text.isNotEmpty())

        // Save draft (with debouncing handled by DraftRepository)
        draftRepository.updateDraft(conversationId, text)
    }

    /**
     * Completes the mention being typed with [name], and closes the suggestion list.
     *
     * The mention goes out as the literal text `@name`: a swarm message has no mention field,
     * so this is what every other client will show, which is also why it reads correctly
     * there as the plain text the author typed.
     */
    fun insertMention(name: String) {
        updateInput(Mentions.complete(_state.value.inputText, name))
    }

    /** Members who match what has been typed after an `@`, or none if that is not happening. */
    private fun mentionSuggestionsFor(text: String): List<String> {
        val members = _state.value.memberNames
        if (members.isEmpty()) return emptyList()
        val query = Mentions.trailingQuery(text) ?: return emptyList()
        return Mentions.suggestions(query, members)
    }

    /** [groupMemberNames] plus our own name, for highlighting; see [ChatState.mentionNames]. */
    private fun groupMentionNames(conversation: Conversation?): List<String> {
        val others = groupMemberNames(conversation)
        if (conversation?.mode?.isGroup != true) return others
        val own = currentAccountId?.let { ownDisplayName(it) }
        return if (own.isNullOrBlank() || own in others) others else others + own
    }

    /**
     * Every member of a group, by the name the rest of the UI calls them.
     *
     * Empty for a 1:1 conversation: there is one other person and naming them adds nothing.
     */
    private fun groupMemberNames(conversation: Conversation?): List<String> {
        if (conversation?.mode?.isGroup != true) return emptyList()
        return conversation.contacts
            .filterNot { it.isUser }
            .map { displayNameFor(it, it.uri.uri) }
            .filter { it.isNotBlank() }
            .distinct()
    }

    /**
     * Group members' avatars by raw ring id, for the avatar beside an incoming run.
     *
     * Shares [peerAvatarCache] with the read markers, so a member pictured in both places is
     * read from disk once and the two maps hand out the same `ByteArray` instance — which is
     * what lets [ChatState.memberAvatars] compare equal across state updates. Empty for a 1:1,
     * where the bubbles draw no avatar at all.
     */
    private fun groupMemberAvatars(conversation: Conversation?): Map<String, ByteArray?> {
        if (conversation?.mode?.isGroup != true) return emptyMap()
        val accountId = currentAccountId ?: return emptyMap()
        return conversation.contacts
            .filterNot { it.isUser }
            .associate { contact ->
                val id = contact.uri.rawRingId
                id to peerAvatarCache.getOrPut(id) {
                    runCatching { vCardService.loadPeerAvatar(accountId, id) }.getOrNull()
                }
            }
    }

    private fun refreshMemberNames() {
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        val conversation =
            conversationFacade.getConversation(accountId, Uri(Uri.SWARM_SCHEME, conversationId))
        _state.update {
            it.copy(
                memberNames = groupMemberNames(conversation),
                mentionNames = groupMentionNames(conversation),
                isGroup = conversation?.mode?.isGroup == true,
                isFeed = conversation?.isFeed == true,
                memberAvatars = groupMemberAvatars(conversation),
            )
        }
    }

    // ==================== Collaborative documents ====================

    private val _documentEvents = MutableSharedFlow<ChatDocumentEvent>(extraBufferCapacity = 4)
    val documentEvents: SharedFlow<ChatDocumentEvent> = _documentEvents.asSharedFlow()

    private fun documentConversation(): Uri? = currentConversationId?.let { Uri(Uri.SWARM_SCHEME, it) }

    /** A document's current name — it may have been renamed since it was announced. */
    suspend fun documentName(documentId: String): String? {
        val service = collaborationService ?: return null
        val accountId = currentAccountId ?: return null
        val conversation = documentConversation() ?: return null
        return try {
            service.name(accountId, conversation, documentId).ifEmpty { null }
        } catch (e: Exception) {
            null
        }
    }

    /** Renames of one document while its announcement is on screen. */
    fun documentRenames(documentId: String): Flow<String> {
        val service = collaborationService ?: return emptyFlow()
        val accountId = currentAccountId ?: return emptyFlow()
        val conversation = documentConversation() ?: return emptyFlow()
        return service.renamesFor(accountId, conversation, documentId)
    }

    /**
     * Fires when a document is retired for every member. A removal from this device alone
     * leaves it announced and openable: opening is what fetches it back.
     */
    fun documentRetirements(documentId: String): Flow<Unit> {
        val service = collaborationService ?: return emptyFlow()
        val accountId = currentAccountId ?: return emptyFlow()
        val conversation = documentConversation() ?: return emptyFlow()
        return service.removalsFor(accountId, conversation, documentId).filter { it }.map { }
    }

    fun openDocument(documentId: String, name: String) {
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        _documentEvents.tryEmit(ChatDocumentEvent.Open(accountId, conversationId, documentId, name))
    }

    /** Create a document from the chat's menu and open it — the reference's promptNew. */
    fun createDocument(name: String) {
        val service = collaborationService ?: return
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        scope.launch {
            val documentId = try {
                service.createDocument(accountId, Uri(Uri.SWARM_SCHEME, conversationId), name)
            } catch (e: Exception) {
                Log.e(TAG, "createDocument", e)
                ""
            }
            _documentEvents.emit(
                if (documentId.isEmpty()) ChatDocumentEvent.CreateFailed
                else ChatDocumentEvent.Open(accountId, conversationId, documentId, name)
            )
        }
    }

    /**
     * Delete a message by its ID.
     */
    fun deleteMessage(messageId: String) {
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
            accountService.deleteConversationMessage(accountId, conversationUri, messageId)
        }
    }

    /**
     * "Delete file": remove only the local copy of a transferred file; the message stays and the
     * file can be downloaded again (jami-android-client deleteConversationFile).
     */
    fun deleteLocalFile(messageId: String) {
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            val conversation = conversationFacade.getConversation(
                accountId, Uri(Uri.SWARM_SCHEME, conversationId)
            ) ?: return@launch
            val transfer = conversation.getMessage(messageId) as? net.jami.model.DataTransfer ?: return@launch
            conversationFacade.deleteConversationFile(conversation, transfer)
            loadMessagesFromHistory()
        }
    }

    /**
     * All versions of an edited message, newest first, as (timestamp ms, text) — for the
     * "Message history" action. Empty when the message was never edited.
     */
    fun getEditHistory(messageId: String): List<Pair<Long, String>> {
        val accountId = currentAccountId ?: return emptyList()
        val conversationId = currentConversationId ?: return emptyList()
        val interaction = conversationFacade
            .getConversation(accountId, Uri(Uri.SWARM_SCHEME, conversationId))
            ?.getMessage(messageId) ?: return emptyList()
        val versions = interaction.history
            .mapNotNull { v -> v.body?.let { v.timestamp to it } }
            .distinctBy { it.second }
            .sortedByDescending { it.first }
        return if (versions.size > 1) versions else emptyList()
    }

    /**
     * Edit a message by its ID.
     */
    fun editMessage(messageId: String, newText: String) {
        // The edited text was put in the composer; it used to stay there after sending.
        _state.update { it.copy(inputText = "") }
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
            accountService.editConversationMessage(accountId, conversationUri, newText, messageId)
        }
    }

    /**
     * Accept (download) an incoming file transfer.
     */
    fun acceptTransfer(messageId: String, fileId: String) {
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
            val conversation = conversationFacade.getConversation(accountId, conversationUri) ?: return@launch
            conversationFacade.acceptFileTransfer(conversation, messageId, fileId)
        }
    }

    /**
     * Re-send a file transfer that failed (error, unjoinable peer, timeout, …). The file is
     * already stored in the conversation's local cache (see [ConversationFacade.sendFile]), so
     * retry just re-dispatches the daemon send from that path rather than re-copying it. Unlike
     * [retryMessage], the failed interaction is real swarm history and stays visible; this only
     * adds a new transfer attempt.
     */
    fun retryFileTransfer(messageId: String) {
        val failed = _state.value.messages.firstOrNull { it.id == messageId } ?: return
        if (!failed.transferStatus.isError) return
        val path = failed.destinationPath ?: return

        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            accountService.sendFile(
                accountId, conversationId, path, failed.text,
                parent = failed.replyTo?.messageId.orEmpty(),
            )
        }
    }

    /**
     * Cancel an ongoing or pending file transfer.
     */
    fun cancelTransfer(messageId: String, fileId: String) {
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            conversationFacade.cancelFileTransfer(
                accountId, Uri(Uri.SWARM_SCHEME, conversationId), messageId, fileId
            )
        }
    }

    /** Acknowledge the daemon conversation error after it has been shown to the user. */
    fun clearConversationError() {
        if (_state.value.conversationError != null) {
            _state.update { it.copy(conversationError = null) }
        }
    }

    /**
     * Clear the local history of the current conversation.
     */
    fun clearHistory() {
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
            val conversation = conversationFacade.getConversation(accountId, conversationUri) ?: return@launch
            conversation.clearHistory(delete = false)
            // The client's model was the only thing cleared before this: the daemon kept its own
            // loaded copy of the same history, so nothing was actually released. For a swarm the
            // commits remain in the git repository either way — this frees the memory, it does
            // not make the clear permanent.
            conversationFacade.clearDaemonCache(accountId, conversationId)
            _state.update { it.copy(messages = emptyList()) }
        }
    }

    /**
     * Load more (older) messages for the current conversation.
     * Called when user scrolls to the top of the message list.
     */
    fun loadMore() {
        // Claim the in-flight slot atomically. Testing `isLoadingMore` and setting it inside the
        // coroutine left a window in which two scroll callbacks both passed the check and ran
        // overlapping daemon loads, which can interleave history pages.
        val previousState = _state.getAndUpdate { current ->
            if (current.isLoadingMore || !current.hasMoreHistory) current
            else current.copy(isLoadingMore = true)
        }
        Log.d(TAG, "loadMore: isLoadingMore=${previousState.isLoadingMore} hasMoreHistory=${previousState.hasMoreHistory}")
        if (previousState.isLoadingMore || !previousState.hasMoreHistory) return

        scope.launch {
            val accountId = currentAccountId
            val conversationId = currentConversationId
            if (accountId == null || conversationId == null) {
                _state.update { it.copy(isLoadingMore = false) }
                return@launch
            }
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
            val conversation = conversationFacade.getConversation(accountId, conversationUri)
            if (conversation != null) {
                val previousCount = _state.value.messages.size
                try {
                    conversationFacade.loadConversationHistory(conversation)
                    loadMessagesFromHistory()
                    val newCount = _state.value.messages.size
                    val hasMore = newCount > previousCount
                    Log.d(TAG, "loadMore: previous=$previousCount new=$newCount hasMore=$hasMore")
                    _state.update { it.copy(
                        isLoadingMore = false,
                        hasMoreHistory = hasMore
                    ) }
                } catch (e: Exception) {
                    _state.update { it.copy(isLoadingMore = false) }
                    Log.w(TAG, "Failed to load more history: ${e.message}")
                }
            } else {
                _state.update { it.copy(isLoadingMore = false, hasMoreHistory = false) }
            }
        }
    }

    /**
     * Reload messages from the conversation's in-memory history.
     * Converts Interaction objects to MessageItems with proper type mapping,
     * then injects date separator items at day boundaries.
     */
    private fun loadMessagesFromHistory() {
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
        val conversation = conversationFacade.getConversation(accountId, conversationUri)

        if (conversation != null) {
            val history = conversation.getSortedHistory()
            val items = history.mapNotNull { interaction ->
                interactionToMessageItem(interaction)
            }
            // Keep not-yet-echoed sends visible across history rebuilds: in-flight optimistic
            // bubbles, and messages still held in the durable outbox (restored after a restart).
            val inFlight = _state.value.messages.filter { it.id.startsWith("pending-") }
            val held = sendQueue.queued(accountId, conversationId).map { heldBubble(it) }
            // Separators are injected over the pending bubbles too. They used to be concatenated
            // after the injection, so a send made just after midnight — the first message of a new
            // day — had no day separator above it until the daemon echoed it back.
            val withSeparators = injectDateSeparators(items + inFlight + held)
            _state.update { it.copy(
                messages = applySequencingTo(applyReadMarkers(withSeparators)),
                isLoading = false,
            ) }
            refreshMessageHold()
        } else {
            _state.update { it.copy(isLoading = false) }
        }
    }

    /**
     * Convert a single Interaction to a MessageItem, dispatching on interaction type.
     * Returns null for INVALID interactions (they should not be displayed).
     */
    private fun interactionToMessageItem(interaction: Interaction): MessageItem? {
        val id = interaction.messageId ?: interaction.id.toString()
        // Use the contact's display name/username instead of the raw Jami ID, and - this is
        // where it matters most, since a group's join/invite rows are rebuilt from the swarm log
        // before anything has resolved the new members - ask for the name when all we have is hex.
        val author = displayNameFor(interaction.contact, interaction.author ?: "")
        val timestamp = interaction.timestamp  // already milliseconds
        val isOutgoing = interaction.author == null || interaction.contact?.isUser == true
        // Identity, not presentation: see MessageItem.authorUri. Left empty on our own
        // messages, which never group across a peer's and never draw an avatar.
        val authorUri = if (isOutgoing) "" else interaction.contact?.uri?.rawRingId
            ?: interaction.author?.takeIf { it.isNotBlank() }?.let { Uri.fromString(it).rawRingId }
            ?: ""

        return when (interaction.type) {
            Interaction.InteractionType.COLLAB_DOC -> {
                val document = interaction as? net.jami.model.CollabDocument ?: return null
                MessageItem(
                    id = id, text = document.name, author = author, authorUri = authorUri,
                    timestamp = timestamp, isOutgoing = isOutgoing, type = MessageType.CollabDoc,
                    documentId = document.documentId,
                    // An announcement can only ever be edited to retire the document. Read from
                    // the message, not asked of the daemon for every row that scrolls by.
                    isEdited = interaction.edit != null,
                )
            }
            Interaction.InteractionType.TEXT -> MessageItem(
                id = id, text = interaction.body ?: "", author = author, authorUri = authorUri,
                timestamp = timestamp, isOutgoing = isOutgoing, type = MessageType.Text,
                reactions = groupReactions(interaction.reactions),
                deliveryStatus = if (isOutgoing) aggregateStatus(interaction.statusMap) else DeliveryStatus.SENDING,
                isEdited = interaction.edit != null,
                replyTo = interaction.replyToId?.let { replyPreview(it) },
            )
            Interaction.InteractionType.CALL -> {
                val call = interaction as? CallHistory
                MessageItem(
                    id = id, text = "", author = author, authorUri = authorUri,
                    timestamp = timestamp, isOutgoing = isOutgoing, type = MessageType.Call,
                    isMissed = call?.isMissed ?: true,
                    callDuration = call?.duration ?: 0L
                )
            }
            Interaction.InteractionType.CONTACT -> {
                val event = interaction as? ContactEvent
                MessageItem(
                    id = id, text = "", author = author, authorUri = authorUri,
                    timestamp = timestamp, isOutgoing = false, type = MessageType.System,
                    contactEventType = event?.event
                )
            }
            Interaction.InteractionType.DATA_TRANSFER -> {
                val transfer = interaction as? DataTransfer
                MessageItem(
                    id = id, text = interaction.body ?: "", author = author, authorUri = authorUri,
                    timestamp = timestamp, isOutgoing = isOutgoing, type = MessageType.Transfer,
                    transferStatus = transfer?.transferStatus ?: Interaction.TransferStatus.INVALID,
                    totalSize = transfer?.totalSize ?: 0L,
                    bytesProgress = transfer?.bytesProgress ?: 0L,
                    fileId = transfer?.fileId,
                    isPicture = transfer?.isPicture ?: false,
                    isAudio = transfer?.isAudio ?: false,
                    isVideo = transfer?.isVideo ?: false,
                    destinationPath = transfer?.destinationPath,
                    replyTo = interaction.replyToId?.let { replyPreview(it) },
                )
            }
            Interaction.InteractionType.INVALID -> null
        }
    }

    /**
     * The quoted original of a reply. When it is not in the loaded history (an older message),
     * the history is loaded up to it in the background — like libjamiclient's
     * loadSwarmUntil(replyTo) — and the resulting SwarmLoaded rebuild fills the preview in.
     */
    private fun replyPreview(messageId: String): ReplyPreview {
        val accountId = currentAccountId
        val conversation = accountId?.let { acc ->
            currentConversationId?.let { conversationFacade.getConversation(acc, Uri(Uri.SWARM_SCHEME, it)) }
        }
        val original = conversation?.getMessage(messageId)
        if (original == null) {
            if (conversation != null && requestedReplyOriginals.add(messageId)) {
                scope.launch {
                    try {
                        accountService.loadUntil(conversation, until = messageId)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to load replied-to message $messageId: ${e.message}")
                    }
                }
            }
            return ReplyPreview(messageId, author = null, text = "", isLoaded = false)
        }
        val isOwn = original.author == null || original.contact?.isUser == true
        return ReplyPreview(
            messageId = messageId,
            author = if (isOwn) null else original.contact?.displayUsername ?: original.author,
            text = original.body ?: "",
        )
    }

    /**
     * Insert DateSeparator items between messages that fall on different calendar days.
     * Separators are injected before the first message of each new day.
     */
    private fun injectDateSeparators(items: List<MessageItem>): List<MessageItem> {
        if (items.isEmpty()) return items
        val result = mutableListOf<MessageItem>()
        val tz = TimeZone.currentSystemDefault()
        var lastDate: LocalDate? = null
        for (item in items) {
            if (item.type == MessageType.DateSeparator) { result.add(item); continue }
            val itemDate = Instant.fromEpochMilliseconds(item.timestamp).toLocalDateTime(tz).date
            if (itemDate != lastDate) {
                result.add(
                    MessageItem(
                        id = "date_${item.timestamp}",
                        // The label is localized where it is drawn (DateSeparatorItem), from timestamp.
                        text = "",
                        author = "", timestamp = item.timestamp,
                        isOutgoing = false, type = MessageType.DateSeparator
                    )
                )
                lastDate = itemDate
            }
            result.add(item)
        }
        return result
    }

    /**
     * Resolve author ID (Jami URI) to display name using conversation contacts.
     *
     * A member who has never been looked up has neither a profile name nor a registered one, so
     * [Contact.displayUsername] falls back to the 40-hex id and the row reads as a wall of hex.
     * Ask the name service once per id; [AccountEvent.RegisteredNameFound] fills the rows in
     * when the answer arrives.
     */
    private fun resolveAuthorDisplayName(authorId: String): String {
        val accountId = currentAccountId ?: return authorId
        val conversationId = currentConversationId ?: return authorId

        val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
        val conversation = conversationFacade.getConversation(accountId, conversationUri) ?: return authorId

        val uri = Uri.fromString(authorId)
        // A member mentioned by an event is not necessarily in `contacts` yet (an invite names
        // someone who has not joined), so fall back to the account cache as the history path does.
        val contact = conversation.findContact(uri)
            ?: accountService.getAccount(accountId)?.getContactFromCache(uri)
        return displayNameFor(contact, authorId)
    }

    /**
     * What to show for a message's author or a member event's subject. Both the live path and
     * the history path go through here, so a row reads the same whether it arrived as a daemon
     * callback or was rebuilt from the swarm log.
     *
     * [Contact.displayUsername] falls back to the 40-hex id when neither a profile name nor a
     * registered one is known. Two cases then: the local user has nobody to ask - the self
     * Contact carries no profile - so take the identity the account already holds; anyone else
     * gets one name-service lookup, whose answer arrives as [AccountEvent.RegisteredNameFound]
     * and is patched in by [applyResolvedName].
     */
    private fun displayNameFor(contact: Contact?, fallbackId: String): String {
        val name = contact?.displayUsername ?: fallbackId
        val rawRingId = contact?.uri?.rawRingId ?: Uri.fromString(fallbackId).rawRingId
        if (name != rawRingId) return name
        val accountId = currentAccountId ?: return name
        if (contact?.isUser == true) return ownDisplayName(accountId) ?: name
        requestNameLookup(accountId, rawRingId)
        return name
    }

    /** What to call the local user in a system message: profile name, else registered name. */
    private fun ownDisplayName(accountId: String): String? {
        val account = accountService.getAccount(accountId) ?: return null
        return account.displayName.takeIf { it.isNotBlank() }
            ?: account.registeredName.takeIf { it.isNotBlank() }
            ?: account.alias.takeIf { it.isNotBlank() }
    }

    /** Ask the name service for [rawRingId] at most once per ViewModel. */
    private fun requestNameLookup(accountId: String, rawRingId: String) {
        if (rawRingId.isEmpty()) return
        if (!requestedNameLookups.add(rawRingId)) return
        accountService.lookupAddress(accountId, rawRingId)
    }

    /**
     * Replace a just-resolved id with its registered name everywhere it is on screen. The rows
     * hold a rendered string rather than a Contact, so nothing re-reads the name by itself.
     */
    private fun applyResolvedName(address: String, name: String) {
        if (name.isEmpty()) return
        val rawRingId = Uri.fromString(address).rawRingId
        _state.update { current ->
            if (current.messages.none { it.author == rawRingId }) return@update current
            current.copy(messages = current.messages.map {
                if (it.author == rawRingId) it.copy(author = name) else it
            })
        }
    }

    /**
     * Append a newly received message directly to the state for immediate display.
     * The model is also updated by ConversationFacade.onMessageReceived() so that
     * a subsequent loadMessagesFromHistory() will include this message too.
     *
     * Note: SwarmMessage.timestamp is in seconds; we convert to milliseconds here.
     */
    private fun appendMessage(event: ConversationEvent.MessageReceived) {
        val msg = event.message
        val current = _state.value.messages

        // Drop duplicate: the message was already shown optimistically or via a prior callback.
        if (current.any { it.id == msg.id }) return

        // A file is built from the model, not from the raw message: ConversationFacade has
        // already added it as a DataTransfer with status, size and path (an outgoing file is
        // FINISHED at once, the daemon reports it complete on the sender). Building it here
        // made an empty text row that only turned into the picture on the next transfer event —
        // the peer's download finishing — so the sender saw no preview until then.
        // A document announcement likewise: the raw message has no text, so the fallback below
        // made an empty row and the document only showed after leaving and reopening the chat.
        val effectiveType = msg.type.ifEmpty { msg.body["type"].orEmpty() }
        if (effectiveType == "application/data-transfer+json" ||
            effectiveType == net.jami.model.CollaborativeDocument.COMMIT_TYPE
        ) {
            loadMessagesFromHistory()
            return
        }

        val timestampMs = msg.timestamp * 1000L
        val displayName = resolveAuthorDisplayName(msg.author)

        // Determine outgoing by comparing the message author's ring ID against the
        // current account's Jami ID (account.username == the public-key hash).
        val accountUsername = currentAccountId
            ?.let { accountService.getAccount(it)?.username }
            ?: ""
        val isOutgoing = accountUsername.isNotEmpty() &&
            Uri.fromString(msg.author).rawRingId == accountUsername

        // For outgoing messages: remove the oldest optimistic placeholder (pending-*) that has
        // the same text, replacing it with the real daemon-assigned ID now that the echo has
        // arrived. Only the single oldest match is removed (not all matches) so that sending
        // identical text twice in a row doesn't collapse both pending bubbles on the first echo.
        val withoutOptimistic = if (isOutgoing) {
            val matchIndex = current.indexOfFirst {
                (it.id.startsWith("pending-") || it.id.startsWith("outbox-")) && it.text == msg.textContent
            }
            if (matchIndex >= 0) current.toMutableList().apply { removeAt(matchIndex) } else current
        } else {
            current
        }

        val item = when {
            msg.isCall -> {
                // Duration from daemon is in milliseconds; non-zero means the call was answered.
                val durationMs = msg.body["duration"]?.toLongOrNull() ?: 0L
                MessageItem(
                    id = msg.id, text = "", author = displayName,
                    timestamp = timestampMs, isOutgoing = isOutgoing,
                    type = MessageType.Call,
                    isMissed = durationMs == 0L,
                    callDuration = durationMs
                )
            }
            msg.isMember -> {
                val action = msg.body["action"] ?: ""
                // The sentence is about the member in body["uri"]; the commit author is whoever
                // performed the action, which for an invite is the *inviter*. Naming the author
                // made a live row read "alice was invited" when Alice had invited Bob, and the
                // row then changed identity on reload because the history path (
                // ConversationFacade.swarmMessageToInteraction) already used body["uri"].
                val subject = msg.body["uri"]?.ifEmpty { null } ?: msg.author
                MessageItem(
                    id = msg.id, text = "", author = resolveAuthorDisplayName(subject),
                    timestamp = timestampMs, isOutgoing = isOutgoing,
                    type = MessageType.System,
                    contactEventType = ContactEvent.Event.fromConversationAction(action)
                )
            }
            // "initial" is the conversation's creation commit. It only means "you were invited"
            // in a 1:1 conversation; in a group it is not a user-visible event (member adds come
            // through "member" events instead). The history path already drops it, so rendering
            // it live made a group show an "invited" row that vanished on reload.
            msg.type == "initial" && !isGroupConversation() -> MessageItem(
                id = msg.id, text = "", author = displayName,
                timestamp = timestampMs, isOutgoing = false,
                type = MessageType.System,
                contactEventType = ContactEvent.Event.INVITED
            )
            msg.type == "initial" -> null
            else -> MessageItem(
                id = msg.id,
                text = msg.textContent,
                author = displayName,
                timestamp = timestampMs,
                isOutgoing = isOutgoing,
                type = if (msg.isText) MessageType.Text else MessageType.System,
                replyTo = msg.replyTo.ifEmpty { null }?.let { replyPreview(it) },
            )
        }
        if (item == null) {
            if (withoutOptimistic !== current) {
                _state.update { it.copy(messages = applySequencingTo(withoutOptimistic)) }
            }
            return
        }
        _state.update { it.copy(messages = applySequencingTo(withoutOptimistic + item)) }
    }

    /** True when the open conversation is a swarm group rather than a 1:1. */
    private fun isGroupConversation(): Boolean {
        val accountId = currentAccountId ?: return false
        val conversationId = currentConversationId ?: return false
        val conversation = conversationFacade.getConversation(accountId, Uri(Uri.SWARM_SCHEME, conversationId))
        return conversation?.mode?.isGroup == true
    }

    /**
     * Update a message in the current list when it's been edited.
     */
    private fun updateMessage(event: ConversationEvent.MessageUpdated) {
        val msg = event.message
        val current = _state.value.messages
        val updated = current.map { item ->
            if (item.id == msg.id) {
                item.copy(text = msg.textContent, isEdited = msg.editions.isNotEmpty())
            } else {
                item
            }
        }
        _state.update { it.copy(messages = applySequencingTo(updated)) }
    }

    /**
     * Activate search mode without sending a query yet.
     * Called when the user taps the Search menu item.
     */
    fun openSearch() {
        _state.update { it.copy(
            isSearchActive = true,
            searchQuery = "",
            searchResults = emptyList(),
        ) }
    }

    /**
     * Search for messages in the current conversation.
     * Debounces input to avoid excessive daemon calls.
     */
    fun searchConversation(query: String) {
        _state.update { it.copy(searchQuery = query, isSearchActive = true) }

        // Cancel previous search
        searchJob?.cancel()

        if (query.isBlank()) {
            _state.update { it.copy(searchResults = emptyList()) }
            return
        }

        searchJob = scope.launch {
            // Debounce: wait before triggering search
            kotlinx.coroutines.delay(SEARCH_DEBOUNCE_MS)

            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
            accountService.searchConversation(accountId, conversationUri, query.trim())
        }
    }

    /**
     * Close search and scroll the main message list to the given message,
     * briefly highlighting it.
     */
    fun scrollToMessage(messageId: String) {
        closeSearch()
        _state.update { it.copy(highlightedMessageId = messageId) }
        scope.launch {
            kotlinx.coroutines.delay(1500)
            _state.update { it.copy(highlightedMessageId = null) }
        }
    }

    /**
     * Close the search UI and clear results.
     */
    fun closeSearch() {
        _state.update { it.copy(
            searchQuery = "",
            searchResults = emptyList(),
            isSearchActive = false,
        ) }
    }

    /**
     * Handle search results from the daemon.
     * Daemon timestamps are in seconds — convert to milliseconds.
     */
    private fun handleSearchResults(messages: List<Map<String, String>>) {
        val myId = currentAccountId ?: ""
        val items = messages.mapNotNull { msg ->
            val body = msg["body"] ?: return@mapNotNull null
            if (body.isEmpty()) return@mapNotNull null
            val author = msg["author"] ?: ""
            MessageItem(
                id = msg["id"] ?: "",
                text = body,
                author = author,
                timestamp = (msg["timestamp"]?.toLongOrNull() ?: 0L) * 1000L,
                isOutgoing = author.isEmpty() || author == myId,
                type = MessageType.Text
            )
        }
        _state.update { it.copy(searchResults = items) }
    }

    /**
     * The chat came on screen, or the app returned to the foreground with it open: what arrived
     * meanwhile is read now. Mirrors Android ConversationPresenter.resume().
     *
     * On first entry nothing is loaded yet and [loadConversation] does the reading.
     */
    fun onEnter(conversationId: String) {
        isOnScreen = true
        val conversation = shownConversation ?: return
        // The screen was handed another conversation; loadConversation() is about to switch.
        if (conversation.uri.rawRingId != Uri.fromString(conversationId).rawRingId) return
        conversation.isVisible = true
        scope.launch {
            val account = accountService.getAccount(conversation.accountId) ?: return@launch
            conversationFacade.readMessages(account, conversation, cancelNotification = true)
        }
    }

    /**
     * The chat is no longer on screen: the user navigated away, or the app went to the
     * background. Mirrors Android ConversationPresenter.pause().
     *
     * Not in a coroutine: [onCleared] cancels the scope right after, which could drop it.
     */
    fun onLeave() {
        isOnScreen = false
        shownConversation?.isVisible = false
    }

    /**
     * Cancel the coroutine scope when this ViewModel is no longer needed.
     */
    public override fun onCleared() {
        onLeave()
        scope.cancel()
    }

    fun sendReaction(messageId: String, emoji: String) {
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val conversationId = currentConversationId ?: return@launch
            accountService.sendConversationReaction(
                accountId,
                net.jami.model.Uri(net.jami.model.Uri.SWARM_SCHEME, conversationId),
                emoji,
                messageId,
            )
        }
    }

    /**
     * Remove the current user's own [emoji] reaction(s) from a message. Like jami-android-client
     * (ConversationPresenter.removeReaction) a reaction is removed by editing its reaction message
     * to an empty body; the daemon then fires ReactionRemoved, which updates the model and chip.
     */
    fun removeReaction(messageId: String, emoji: String) {
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        val group = _state.value.messages.firstOrNull { it.id == messageId }
            ?.reactions?.firstOrNull { it.emoji == emoji } ?: return
        if (group.myReactionIds.isEmpty()) {
            Log.w(TAG, "removeReaction: no own reaction id for $emoji on $messageId")
            return
        }
        scope.launch {
            val uri = net.jami.model.Uri(net.jami.model.Uri.SWARM_SCHEME, conversationId)
            group.myReactionIds.forEach { reactionId ->
                accountService.deleteConversationMessage(accountId, uri, reactionId)
            }
        }
    }

    private fun rebuildMessageReactions(messageId: String) {
        val accountId = currentAccountId ?: return
        val conversationId = currentConversationId ?: return
        val conversation = conversationFacade.getConversation(
            accountId, net.jami.model.Uri(net.jami.model.Uri.SWARM_SCHEME, conversationId)
        ) ?: return
        val interaction = conversation.getMessage(messageId) ?: return
        val newReactions = groupReactions(interaction.reactions)
        val msgs = _state.value.messages.toMutableList()
        val idx = msgs.indexOfFirst { it.id == messageId }
        if (idx >= 0) {
            msgs[idx] = msgs[idx].copy(reactions = newReactions)
            _state.update { it.copy(messages = msgs) }
        }
    }

    /**
     * Live delivery ticks: apply a daemon message-status change to the open chat. Previously the
     * status was only computed when the list was (re)built, so ticks lagged until a reload/restart.
     * ConversationFacade records the change in the model's statusMap before emitting, so the full
     * per-peer map is aggregated; the event's own status is the fallback if the message isn't in
     * the model. Never downgrades (e.g. READ back to DELIVERED from a late SUCCESS).
     */
    private fun updateDeliveryStatus(event: ConversationEvent.MessageStatusChanged) {
        val fromModel = conversationFacade
            .getConversation(event.accountId, Uri(Uri.SWARM_SCHEME, event.conversationId))
            ?.getMessage(event.messageId)
            ?.statusMap
            ?.let { aggregateStatus(it) }
        val newStatus = fromModel ?: when (Interaction.MessageStates.fromInt(event.status)) {
            Interaction.MessageStates.DISPLAYED -> DeliveryStatus.READ
            Interaction.MessageStates.SUCCESS -> DeliveryStatus.DELIVERED
            Interaction.MessageStates.FAILURE, Interaction.MessageStates.CANCELLED ->
                DeliveryStatus.FAILED
            else -> return
        }
        _state.update { current ->
            val idx = current.messages.indexOfFirst { it.id == event.messageId && it.isOutgoing }
            if (idx < 0) return@update current
            val old = current.messages[idx].deliveryStatus
            if (newStatus == DeliveryStatus.FAILED) {
                // A failure is terminal, so the no-downgrade guard below would drop it (it ranks
                // with SENDING). It must still not undo a delivery that already happened.
                if (old == DeliveryStatus.DELIVERED || old == DeliveryStatus.READ) return@update current
            } else if (deliveryRank(newStatus) <= deliveryRank(old)) return@update current
            // A status change can move lastSent or a read position, so the markers are
            // recomputed across the list, not just on the message that changed.
            current.copy(messages = applySequencingTo(applyReadMarkers(
                current.messages.toMutableList().also {
                    it[idx] = it[idx].copy(deliveryStatus = newStatus)
                }
            )))
        }
    }

    private fun deliveryRank(status: DeliveryStatus): Int = when (status) {
        DeliveryStatus.WAITING_TO_SYNC, DeliveryStatus.FAILED, DeliveryStatus.SENDING -> 0
        DeliveryStatus.DELIVERED -> 1
        DeliveryStatus.READ -> 2
    }

    /** Peer avatars for the read markers, read from disk once per peer per conversation. */
    private val peerAvatarCache = mutableMapOf<String, ByteArray?>()

    /**
     * Stamp the two conversation-level read-marker facts onto a freshly built message list.
     *
     * Neither can be derived from an interaction on its own: which message is
     * [net.jami.model.Conversation.lastSent], and which message each peer's read position sits
     * at, both change as new messages arrive — when message N becomes the last sent, N-1 has to
     * lose its tick. So this runs over the whole list whenever the list or a status changes,
     * rather than inside [interactionToMessageItem].
     *
     * Mirrors `ConversationAdapter.configureDisplayIndicator` in the reference client.
     */
    private fun applyReadMarkers(items: List<MessageItem>): List<MessageItem> {
        val accountId = currentAccountId ?: return items
        val conversationId = currentConversationId ?: return items
        val conversation = conversationFacade
            .getConversation(accountId, Uri(Uri.SWARM_SCHEME, conversationId)) ?: return items

        val lastSent = conversation.lastSent
        // messageId -> the peers parked there. The model already excludes our own URI.
        val readers = mutableMapOf<String, MutableList<SeenBy>>()
        for ((peerKey, messageId) in conversation.lastDisplayedMessages) {
            val contact = conversation.findContact(Uri.fromString(peerKey))
            if (contact?.isUser == true) continue
            val rawRingId = contact?.uri?.rawRingId ?: Uri.fromString(peerKey).rawRingId
            val avatar = peerAvatarCache.getOrPut(rawRingId) {
                runCatching { vCardService.loadPeerAvatar(accountId, rawRingId) }.getOrNull()
            }
            readers.getOrPut(messageId) { mutableListOf() }
                .add(SeenBy(rawRingId, displayNameFor(contact, peerKey), avatar))
        }

        return applyReadMarkersTo(items, lastSent, readers)
    }

    private fun aggregateStatus(statusMap: Map<String, Interaction.MessageStates>): DeliveryStatus {
        // Only peers count: the map also holds our own URI, whose DISPLAYED state (we obviously
        // read what we sent) would otherwise show every message as read. libjamiclient's
        // ConversationAdapter filters out entries whose contact isUser the same way.
        val ownId = currentAccountId?.let { accountService.getAccount(it) }
            ?.username?.let { Uri.fromString(it).rawRingId }
        val peers = if (ownId.isNullOrEmpty()) statusMap else statusMap.filterKeys { Uri.fromString(it).rawRingId != ownId }
        if (peers.isEmpty()) return DeliveryStatus.SENDING
        return when {
            peers.values.any { it == Interaction.MessageStates.DISPLAYED } -> DeliveryStatus.READ
            peers.values.any { it == Interaction.MessageStates.SUCCESS }   -> DeliveryStatus.DELIVERED
            // Only a failure for every peer is a failed message: in a group, one unreachable
            // member does not make a message that reached the others undelivered.
            peers.values.all {
                it == Interaction.MessageStates.FAILURE || it == Interaction.MessageStates.CANCELLED
            } -> DeliveryStatus.FAILED
            else -> DeliveryStatus.SENDING
        }
    }

    private fun groupReactions(reactions: List<Interaction>): List<ReactionGroup> =
        reactions.groupBy { it.body ?: "" }
            .filter { it.key.isNotEmpty() }
            .map { (emoji, list) ->
                ReactionGroup(
                    emoji = emoji,
                    count = list.size,
                    isMine = list.any { !it.isIncoming },
                    reactionIds = list.mapNotNull { it.messageId },
                    myReactionIds = list.filter { !it.isIncoming }.mapNotNull { it.messageId },
                )
            }

    companion object {
        private const val TAG = "ChatViewModel"
        private const val SEARCH_DEBOUNCE_MS = 300L
        private const val SEND_TIMEOUT_MS = 20_000L
    }
}

/**
 * How long a gap may be before two messages from one author stop reading as one run.
 *
 * The reference's value (`ConversationAdapter.isSeqBreak`, 10 minutes).
 */
internal const val SEQUENCE_GAP_MS = 10 * 60 * 1000L

/**
 * Mark each message as the first and/or last of a run by one author.
 *
 * A "run" is what every modern messenger draws as one visual block: consecutive messages from
 * the same person, close together in time, sharing a tail and — in a group — one name above and
 * one avatar beside. This screen had no such notion: every message was its own block, so a
 * group showed no avatars at all and a 1:1 repeated the peer's name above every bubble.
 *
 * The rule is `ConversationAdapter.isSeqBreak` / `isAlwaysSingleMsg` from the reference client,
 * translated to [MessageItem]. A run breaks when the direction changes, the author changes, the
 * later message is a reply (its quote needs the full header), either side is not a plain text
 * or call entry, the "is it only emoji" character of the two differs, or more than
 * [SEQUENCE_GAP_MS] separates them.
 *
 * Date separators need no special case: they are neither text nor call, so they are always
 * single and break the runs on both sides of them — which is exactly the reference's
 * `hasPermanentDateString` condition.
 *
 * Pure, so the whole of it is testable without a conversation or a composition.
 */
internal fun applySequencingTo(items: List<MessageItem>): List<MessageItem> {
    if (items.isEmpty()) return items
    return items.mapIndexed { i, item ->
        if (isAlwaysSingle(item)) {
            item.copy(isFirstInSequence = true, isLastInSequence = true)
        } else {
            val prev = items.getOrNull(i - 1)
            val next = items.getOrNull(i + 1)
            item.copy(
                isFirstInSequence = prev == null || isSeqBreak(prev, item),
                isLastInSequence = next == null || isSeqBreak(item, next),
            )
        }
    }
}

/**
 * A message that never joins a run: anything that is not plain text or a call entry (a file, a
 * system event, a date separator), and an emoji-only message, which the reference draws large
 * and unbubbled.
 */
private fun isAlwaysSingle(item: MessageItem): Boolean =
    (item.type != MessageType.Text && item.type != MessageType.Call) ||
        StringUtils.isOnlyEmoji(item.text)

/** True when [first] and [second], in list order, must not be drawn as one run. */
private fun isSeqBreak(first: MessageItem, second: MessageItem): Boolean =
    first.isOutgoing != second.isOutgoing ||
        first.authorUri != second.authorUri ||
        second.replyTo != null ||
        isAlwaysSingle(first) ||
        isAlwaysSingle(second) ||
        (second.timestamp - first.timestamp) > SEQUENCE_GAP_MS

/**
 * The read-marker pass itself, separated from reading the conversation so it can be tested.
 *
 * [lastSent] is the newest message the peers have acknowledged, [readers] maps a message id to
 * the peers whose read position sits on it. Incoming messages are untouched.
 */
internal fun applyReadMarkersTo(
    items: List<MessageItem>,
    lastSent: String?,
    readers: Map<String, List<SeenBy>>,
): List<MessageItem> {
    if (lastSent == null && readers.isEmpty()) return items
    return items.map { item ->
        if (!item.isOutgoing) item
        else item.copy(isLastSent = item.id == lastSent, seenBy = readers[item.id].orEmpty())
    }
}

/**
 * What an outgoing bubble shows at its trailing edge, following
 * `ConversationAdapter.configureDisplayIndicator` in the reference client.
 *
 * The point of the rule is that an indicator marks *how far the peers have got*, so it appears
 * at most twice in a conversation — a tick on the last sent message and avatars at each peer's
 * read position — instead of once per message, which is what jami-kmp showed until 2026-11-08.
 */
internal enum class DeliveryIndicatorKind {
    /** Nothing: an older delivered or read message, behind someone else's marker. */
    None,
    Sending,
    /** Double tick, only on [MessageItem.isLastSent]. */
    Delivered,
    Failed,
    WaitingToSync,
    /** One avatar per peer in [MessageItem.seenBy]. */
    SeenBy,
}

internal fun deliveryIndicatorFor(message: MessageItem): DeliveryIndicatorKind = when {
    !message.isOutgoing -> DeliveryIndicatorKind.None
    // Avatars win over any tick: they say strictly more.
    message.seenBy.isNotEmpty() -> DeliveryIndicatorKind.SeenBy
    message.deliveryStatus == DeliveryStatus.FAILED -> DeliveryIndicatorKind.Failed
    message.deliveryStatus == DeliveryStatus.WAITING_TO_SYNC -> DeliveryIndicatorKind.WaitingToSync
    message.deliveryStatus == DeliveryStatus.SENDING -> DeliveryIndicatorKind.Sending
    message.deliveryStatus == DeliveryStatus.DELIVERED && message.isLastSent ->
        DeliveryIndicatorKind.Delivered
    // Delivered-but-older, and read-but-not-a-marker, both show nothing.
    else -> DeliveryIndicatorKind.None
}

/**
 * Whether this device is in [this] conversation's call — as opposed to merely having a
 * `Conference` object still hanging off it.
 *
 * This gates the chat's "join" strip and its call buttons, so a wrong answer is expensive in
 * both directions: say yes too eagerly and the user cannot join or start a call at all; say no
 * while they are in one and tapping join destroys the conference they are hosting.
 *
 * It used to be `currentCall != null`, which asks a different question — is a conference
 * *attached* — and that has now been wrong twice. A conference stays attached when nothing
 * detaches it, and nothing does when the daemon reports no `conferenceRemoved`. Both times the
 * result was the same: the conversation row announced an ongoing call while the chat refused to
 * offer the banner to join it (two phones, 2026-12-31).
 *
 * So this asks whether the attached call is actually *running*. An ended conference answers no
 * even if it is never cleaned up, which makes the guard self-healing instead of dependent on a
 * detach that may never come. Cleaning it up is still right, and `ConversationFacade` does —
 * this just no longer rests on it.
 */
private fun net.jami.model.Conversation?.isThisDeviceInACall(): Boolean {
    val state = this?.currentCall?.state ?: return false
    return !state.isOver
}
