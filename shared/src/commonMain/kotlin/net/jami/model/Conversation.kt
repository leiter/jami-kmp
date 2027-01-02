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
package net.jami.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import net.jami.utils.Log

/**
 * Represents a conversation in Jami.
 *
 * A conversation can be:
 * - Legacy: A 1:1 contact view (not a swarm)
 * - Swarm: A group or 1:1 conversation with message history
 *
 * Ported from: jami-client-android libjamiclient
 * Changes:
 * - RxJava → Kotlin Flow
 * - Simplified interaction handling (full types in Task #5)
 * - Removed synchronized blocks (using coroutine-safe structures)
 */
class Conversation(
    val accountId: String,
    val uri: Uri,
    val contacts: MutableList<Contact> = mutableListOf(),
    initialMode: Mode = Mode.Legacy
) : ConversationHistory() {

    // ==================== Mode ====================

    private val _mode = MutableStateFlow(initialMode)
    val modeFlow: StateFlow<Mode> = _mode.asStateFlow()
    val mode: Mode get() = _mode.value

    /**
     * The daemon's own mode, kept beside a local placeholder state.
     *
     * [mode] holds `Syncing` or `Request` for a conversation this client is still waiting on,
     * and neither is a daemon mode, so the real one would otherwise be lost until the placeholder
     * resolves. Null when unknown — an older daemon, or metadata that carried no mode.
     */
    var requestMode: Mode? = null
        internal set

    // ==================== Roles ====================

    val roles: MutableMap<String, MemberRole> = mutableMapOf()

    // ==================== History ====================

    private val rawHistory: MutableMap<Long, Interaction> = mutableMapOf()
    private val aggregateHistory: MutableList<Interaction> = mutableListOf()
    private val messages: MutableMap<String, Interaction> = mutableMapOf()

    private var dirty: Boolean = false

    // ==================== Calls ====================

    private val currentCalls: MutableList<Conference> = mutableListOf()

    private val _calls = MutableStateFlow<List<Conference>>(emptyList())
    val callsFlow: StateFlow<List<Conference>> = _calls.asStateFlow()

    private val _activeCalls = MutableStateFlow<List<ActiveCall>>(emptyList())
    val activeCallsFlow: StateFlow<List<ActiveCall>> = _activeCalls.asStateFlow()

    val currentCall: Conference?
        get() = currentCalls.firstOrNull()

    // ==================== Permissions ====================

    /**
     * What the daemon says this account may do here, or null while it has not said.
     *
     * Null is not "nothing is allowed": it is "not reported yet", and every predicate below
     * reads it as permissive. The reference client treats an unloaded set as denying everything,
     * which is safe there because it fills the set synchronously the moment a swarm is
     * registered. Here the refresh is asynchronous and, on a daemon that predates
     * `getConversationPermissions`, never answers at all — so denying on null would silently
     * disable sending in every swarm. Fail open on unknown, enforce only what was actually
     * reported.
     */
    private val _permissions = MutableStateFlow<Set<String>?>(null)
    val permissionsFlow: StateFlow<Set<String>?> = _permissions.asStateFlow()

    // ==================== Updates ====================

    private val _updatedElements = MutableSharedFlow<Pair<Interaction, ElementStatus>>()
    val updatedElements: SharedFlow<Pair<Interaction, ElementStatus>> = _updatedElements.asSharedFlow()

    private val _cleared = MutableSharedFlow<List<Interaction>>()
    val cleared: SharedFlow<List<Interaction>> = _cleared.asSharedFlow()

    private val _contactUpdates = MutableStateFlow<List<Contact>>(contacts.toList())
    val contactUpdates: StateFlow<List<Contact>> = _contactUpdates.asStateFlow()

    // ==================== Last Event ====================

    private val _lastEvent = MutableStateFlow<Interaction?>(null)
    val lastEventFlow: StateFlow<Interaction?> = _lastEvent.asStateFlow()

    var lastEvent: Interaction?
        get() = _lastEvent.value
        set(value) { _lastEvent.value = value }

    val currentStateFlow: Flow<Pair<Interaction?, Boolean>> = combine(
        _lastEvent,
        _calls
    ) { event, calls ->
        val hasCurrentCall = calls.any { it.isOnGoing }
        Pair(event, hasCurrentCall)
    }

    // ==================== Message Tracking ====================

    /**
     * peer -> the last message they have read. Replaced wholesale, never mutated in place.
     *
     * The daemon writes this from its own thread while the chat screen reads it. As a
     * `MutableMap` that was a crash waiting for the timing: iterating it to build the read
     * markers threw `ConcurrentModificationException` out of a coroutine dispatcher with no
     * handler, which kills the process — seen opening a conversation on a Pixel 7a
     * (2026-12-31). Handing out an immutable snapshot makes the read side safe by
     * construction, so no caller has to remember to copy it.
     */
    val lastDisplayedMessages: Map<String, String> get() = _lastDisplayedMessages.value
    private val _lastDisplayedMessages = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Peers' restored read positions whose message has not been loaded yet (peer -> message). */
    private val pendingDisplayed: MutableMap<String, String> = mutableMapOf()
    var lastRead: String? = null
        private set
    var lastNotified: String? = null
        private set
    var lastSent: String? = null
        private set
    var lastElementLoaded: String? = null

    // ==================== Pagination State ====================

    /** Mutex protecting [_loadingDeferred] from concurrent access. */
    val loadingMutex = Mutex()

    private var _loadingDeferred: CompletableDeferred<Conversation>? = null

    /**
     * Returns the existing in-flight load deferred (deduplication) or creates a new one.
     * Caller must hold [loadingMutex].
     */
    internal fun startLoading(): CompletableDeferred<Conversation> {
        _loadingDeferred?.let { return it }
        return CompletableDeferred<Conversation>().also { _loadingDeferred = it }
    }

    /**
     * Give up on a load that never answered, so the next attempt starts a fresh one.
     *
     * Only clears the slot if [deferred] is still the one parked there, so a load that has since
     * been replaced is left alone. The abandoned deferred is deliberately not cancelled: every
     * awaiter reaches it through [AccountService.loadMore], which has its own timeout.
     *
     * Caller must hold [loadingMutex].
     */
    internal fun abandonLoading(deferred: CompletableDeferred<Conversation>): Boolean {
        if (_loadingDeferred !== deferred) return false
        _loadingDeferred = null
        return true
    }

    /**
     * Clears the in-flight deferred and returns it so the caller can complete it.
     * Caller must hold [loadingMutex] or call from the single writer path.
     */
    internal fun stopLoading(): CompletableDeferred<Conversation>? {
        val d = _loadingDeferred
        _loadingDeferred = null
        return d
    }

    // ==================== Composing ====================

    private val _composingStatus = MutableStateFlow(ComposingStatus.Idle)
    val composingStatusFlow: StateFlow<ComposingStatus> = _composingStatus.asStateFlow()

    // ==================== Profile ====================

    private val _profile = MutableStateFlow(Profile.EMPTY_PROFILE)
    val profileFlow: StateFlow<Profile> = _profile.asStateFlow()

    // ==================== Preferences ====================

    private val _color = MutableStateFlow(0)
    val colorFlow: StateFlow<Int> = _color.asStateFlow()

    private val _symbol = MutableStateFlow("")
    val symbolFlow: StateFlow<String> = _symbol.asStateFlow()

    private val _notificationEnabled = MutableStateFlow(true)
    val notificationEnabledFlow: StateFlow<Boolean> = _notificationEnabled.asStateFlow()
    val isNotificationEnabled: Boolean get() = _notificationEnabled.value

    // ==================== Visibility ====================

    private val _visible = MutableStateFlow(false)
    val visibleFlow: StateFlow<Boolean> = _visible.asStateFlow()

    var isVisible: Boolean
        get() = _visible.value
        set(value) { _visible.value = value }

    var isBubble: Boolean = false

    // ==================== Trust Request ====================

    var request: TrustRequest? = null

    // ==================== Constructors ====================

    constructor(accountId: String, contact: Contact) : this(
        accountId = accountId,
        uri = contact.uri,
        contacts = mutableListOf(contact),
        initialMode = Mode.Legacy
    ) {
        participant = contact.uri.uri
        _contactUpdates.value = contacts.toList()
    }

    constructor(accountId: String, uri: Uri, mode: Mode) : this(
        accountId = accountId,
        uri = uri,
        contacts = mutableListOf(),
        initialMode = mode
    )

    // ==================== Properties ====================

    val isSwarm: Boolean
        get() = uri.scheme == Uri.SWARM_SCHEME

    val contact: Contact?
        get() {
            if (contacts.size == 1) return contacts[0]
            if (isSwarm && contacts.size > 2) {
                throw IllegalStateException("getContact() called for group conversation of size ${contacts.size}")
            }
            return contacts.firstOrNull { !it.isUser }
        }

    /**
     * The other party of a 1:1 conversation, or null when there is no single one — including for
     * a group, where [contact] deliberately throws.
     *
     * Use this wherever conversations are walked as a list (search, the conversation list,
     * pending requests): [contact]'s throw is a guard for code that already knows it holds a 1:1
     * conversation, and a `?:` or `?.` on it does not catch anything, because it raises rather
     * than returning null.
     */
    /**
     * What to call this conversation, built the way the reference client builds it
     * (`ConversationItemViewModel.getTitle`): the profile name when it has one; the other party
     * for a 1:1; otherwise up to [MAX_TITLE_NAMES] member names, with `+ N` for the rest. A group
     * with no name is therefore shown by who is in it, not by its swarm id.
     *
     * Safe for a group, unlike [contact].
     */
    val title: String
        get() {
            profileFlow.value.displayName?.takeIf { it.isNotBlank() }?.let { return it }

            val others = contacts.filterNot { it.isUser }
            // Nothing to name it by. While syncing that is expected and temporary, and the row
            // wants "Syncing…" — but this is a model getter with no access to Compose resources,
            // so it yields an empty title and [isUnnamedSyncing] tells the UI which string to
            // put there. (The reference returns a hardcoded, untranslated "(Syncing)" here.)
            if (others.isEmpty()) return if (mode == Mode.Syncing) "" else uri.rawRingId
            if (others.size == 1) return others[0].displayUsername

            val names = others.map { it.displayUsername }.filter { it.isNotEmpty() }
            if (names.isEmpty()) return uri.rawRingId
            val shown = names.take(MAX_TITLE_NAMES)
            return shown.joinToString(", ") +
                if (names.size > shown.size) " + ${names.size - shown.size}" else ""
        }

    /**
     * True when [title] has nothing to name this conversation by and the swarm is still syncing,
     * so the UI should show its own localized "Syncing…" in place of the empty title. A freshly
     * accepted invitation is in this state until its members arrive.
     */
    val isUnnamedSyncing: Boolean
        get() = profileFlow.value.displayName.isNullOrBlank() &&
            contacts.none { !it.isUser } &&
            mode == Mode.Syncing

    val contactOrNull: Contact?
        get() = if (isGroup) null else contact

    /**
     * A group by size (more than the user and one peer), or by the mode its repository states.
     *
     * Size alone, the reference Android rule, read a group created with a single invitee as a
     * 1:1 with that peer: it was missing from the "Groups" filter, showed as a second chat with
     * the peer's name and avatar, opened contact details instead of group details, and
     * [Account.getByContact] could return it in place of the real 1:1 (two simulators,
     * 2026-11-24). jami-client-ios's `isCoredialog()` checks the type for the same reason.
     *
     * Only an explicit group [mode] counts. A 1:1 still cloning is [Mode.Syncing] and may claim
     * InvitesOnly in [requestMode] (see [isSwarmGroup]); neither is read here.
     */
    val isGroup: Boolean
        get() = isSwarm && (contacts.size > 2 || mode.isGroup)

    /**
     * A 1:1 swarm whose only member is this account — a conversation with oneself. Seen on a
     * device (A holding a swarm with its own fingerprint as admin and invited); it never syncs
     * and its call buttons dialled the own account. Hidden from search, no call buttons.
     */
    val isSelfConversation: Boolean
        get() = isSwarm && !isGroup && contacts.isNotEmpty() && contacts.all { it.isUser }

    val isLegacy: Boolean
        get() = mode == Mode.Legacy

    /**
     * An announcement space. Reads [Mode] directly rather than going through [isGroup], because a
     * feed is a feed regardless of how many members have joined it yet.
     */
    val isFeed: Boolean
        get() = mode == Mode.Feed

    /**
     * A pending invitation to a feed, which groups apart from ordinary requests.
     *
     * Reads [requestMode] because [mode] cannot carry this: a pending request is held as
     * [Mode.Request], a local state of this client rather than a daemon mode, so without the
     * daemon's own mode kept beside it an invitation to a feed is indistinguishable from one to a
     * group until it is accepted.
     */
    val isFeedRequest: Boolean
        get() = mode == Mode.Request && requestMode == Mode.Feed

    val isSyncing: Boolean
        get() = mode == Mode.Syncing

    val isSwarmGroup: Boolean
        get() = isSwarm && when (mode) {
            Mode.Request -> request?.mode != Mode.OneToOne
            // `Syncing` is not a shape, it is "the repo has not been cloned yet". Reading it
            // as "not OneToOne, therefore a group" sent a 1:1 call to `swarm:<id>` — the daemon
            // answers that with an empty call id and the UI waits on "Calling…" forever.
            //
            // [requestMode] is not the answer either, though it was tried first: the daemon
            // cannot know a conversation's mode before it has cloned the repo that states it,
            // and on a still-cloning 1:1 it reports mode 2 (InvitesOnly), which is exactly what
            // `requestMode` then holds. Measured on a device 2026-11-07 on a 1:1 stuck cloning:
            // `mode=Syncing requestMode=InvitesOnly contacts=[peer, me]`.
            //
            // Membership is the signal that does survive: it comes from
            // `getConversationMembers`, not from the uncloned repo. A swarm whose member list
            // is the user plus at most one peer is a 1:1 — the same rule as [isGroup] and as
            // jami-client-android's own `isGroup()`. With no members loaded there is nothing to
            // judge by, so fall back to the mode the daemon claims.
            Mode.Syncing ->
                if (contacts.isNotEmpty()) contacts.size > 2
                else (requestMode ?: Mode.OneToOne) != Mode.OneToOne
            else -> mode != Mode.OneToOne
        }

    val isEnded: Boolean
        get() {
            val user = contacts.firstOrNull { it.isUser }
            val nonUserRoles = roles.filterKeys { it != user?.uri?.uri }.values
            if (nonUserRoles.isEmpty()) {
                return isSwarmGroup && !isUserGroupAdmin()
            }
            val allPeersGone = nonUserRoles.all { it == MemberRole.LEFT || it == MemberRole.BLOCKED }
            if (!allPeersGone) return false
            if (!isSwarmGroup) return true
            return !isUserGroupAdmin()
        }

    // ==================== Contact Management ====================

    fun addContact(contact: Contact, memberRole: MemberRole? = null) {
        memberRole?.let { roles[contact.uri.uri] = it }

        val allowContactAdding = when (mode) {
            Mode.OneToOne -> memberRole != MemberRole.BLOCKED
            else -> memberRole != MemberRole.BLOCKED && memberRole != MemberRole.LEFT
        }

        // Re-adding a known member (e.g. a role change from a member event) only updates its role.
        if (allowContactAdding && !contacts.contains(contact)) {
            contacts.add(contact)
        }
        _contactUpdates.value = contacts.toList()
    }

    /**
     * Mirrors libjamiclient: with no role the contact is simply removed; with a role, the role is
     * recorded and only a group member who LEFT is dropped from the list (a BLOCKED member stays,
     * shown with its role; 1:1 conversations always keep their peer).
     */
    fun removeContact(contact: Contact, memberRole: MemberRole? = null) {
        if (memberRole == null) {
            contacts.remove(contact)
        } else {
            roles[contact.uri.uri] = memberRole
            if (mode != Mode.OneToOne && memberRole == MemberRole.LEFT) {
                contacts.remove(contact)
            }
        }
        _contactUpdates.value = contacts.toList()
    }

    fun findContact(uri: Uri): Contact? = contacts.firstOrNull { it.uri == uri }

    fun getUser(): Contact? = contacts.firstOrNull { it.isUser }

    fun isUserGroupAdmin(): Boolean {
        if (!isSwarmGroup) return false
        return getUser()?.let { roles[it.uri.uri] == MemberRole.ADMIN } ?: false
    }

    // ==================== Permissions ====================

    /** Record the daemon's answer; null clears it back to "not reported". */
    fun setPermissions(permissions: Collection<String>?) {
        _permissions.value = permissions?.toSet()
    }

    /**
     * Whether [permission] is granted.
     *
     * A non-swarm conversation (SIP, legacy) has no permission model at all and grants
     * everything, as does a swarm whose permissions have not been reported — see [_permissions].
     */
    fun hasPermission(permission: ConversationPermission): Boolean {
        if (!isSwarm) return true
        val granted = _permissions.value ?: return true
        return permission.key in granted
    }

    /** Throws [ConversationPermissionException] unless [permission] is granted. */
    fun requirePermission(permission: ConversationPermission) {
        if (!hasPermission(permission)) throw ConversationPermissionException(permission)
    }

    /**
     * Sending a reply is a separate grant from sending a new message, so the composer's state
     * depends on whether a reply target is set.
     */
    fun canSendText(replyTo: String? = null): Boolean =
        hasPermission(
            if (replyTo.isNullOrEmpty()) ConversationPermission.Text
            else ConversationPermission.TextReply
        )

    fun canSendFile(replyTo: String? = null): Boolean =
        hasPermission(
            if (replyTo.isNullOrEmpty()) ConversationPermission.File
            else ConversationPermission.FileReply
        )

    /** Either grant is enough: hosting a conference implies being allowed to place the call. */
    fun canPlaceCall(): Boolean =
        hasPermission(ConversationPermission.Call) ||
            hasPermission(ConversationPermission.HostConference)

    fun canAddMember(): Boolean = hasPermission(ConversationPermission.AddMember)

    fun canBanUnbanMember(): Boolean = hasPermission(ConversationPermission.BanUnbanMember)

    /** A 1:1's profile is this device's own business; only a group's is permission-gated. */
    fun canUpdateProfile(): Boolean =
        !isSwarmGroup || hasPermission(ConversationPermission.UpdateProfile)

    fun canReact(): Boolean = hasPermission(ConversationPermission.Reaction)

    /** Whether this account may leave the conversation at all. */
    fun canLeave(): Boolean = hasPermission(ConversationPermission.Leave)

    fun canEditMessage(): Boolean = hasPermission(ConversationPermission.Edit)

    /**
     * Deleting a file is a separate grant from deleting a message, and a call entry is not a
     * commit anyone can delete — null means "no permission governs this", i.e. allowed.
     */
    private fun deletionPermission(type: Interaction.InteractionType?): ConversationPermission? =
        when (type) {
            Interaction.InteractionType.DATA_TRANSFER -> ConversationPermission.DeleteFile
            // A document announcement is retired through the collab API, by its author only.
            Interaction.InteractionType.CALL, Interaction.InteractionType.COLLAB_DOC -> null
            else -> ConversationPermission.Delete
        }

    // ---- Collaborative documents ----
    // Documents exist only in swarms; elsewhere these say no rather than "no model, allowed".
    //
    // And not in a feed, by mode rather than by permission. The reference decides it the same
    // way — `groupConversationDetailsTabs` ends with
    // `if (mode == Conversation.Mode.Feed) tabs else tabs + Documents` — and it has to be by
    // mode here, because `hasPermission` reads unreported permissions as *granted*: a feed whose
    // daemon says nothing about CreateDocument would otherwise offer "New document" in the
    // composer menu.

    fun canCreateDocument(): Boolean =
        isSwarm && !isFeed && hasPermission(ConversationPermission.CreateDocument)

    /** Retiring a document for everyone; the daemon additionally takes it only from its author. */
    fun canDeleteDocument(): Boolean = isSwarm && hasPermission(ConversationPermission.DeleteDocument)

    /** Editing a document's content and name. */
    fun canUpdateDocument(): Boolean = isSwarm && hasPermission(ConversationPermission.UpdateDocument)

    fun canAddDocumentAttachment(): Boolean = isSwarm && hasPermission(ConversationPermission.AddDocumentAttachment)

    fun canDeleteMessage(type: Interaction.InteractionType?): Boolean =
        deletionPermission(type)?.let(::hasPermission) ?: true

    fun requireMessageDeletion(type: Interaction.InteractionType?) {
        deletionPermission(type)?.let(::requirePermission)
    }

    // ==================== Mode ====================

    fun setMode(mode: Mode) {
        _mode.value = mode
    }

    // ==================== Composing ====================

    fun composingStatusChanged(contact: Contact, composing: ComposingStatus) {
        _composingStatus.value = composing
    }

    // ==================== Profile ====================

    fun setProfile(profile: Profile) {
        _profile.value = profile
    }

    // ==================== Calls ====================

    fun addConference(conference: Conference) {
        val existingIndex = currentCalls.indexOfFirst { it.id == conference.id }
        if (existingIndex >= 0) {
            currentCalls[existingIndex] = conference
        } else if (currentCalls.none { it === conference }) {
            currentCalls.add(conference)
        }
        _calls.value = currentCalls.toList()
    }

    fun removeConference(conference: Conference) {
        currentCalls.remove(conference)
        _calls.value = currentCalls.toList()
    }

    fun getConference(confId: String?): Conference? {
        val id = confId ?: return null
        return currentCalls.firstOrNull { it.id == id || it.getCallById(id) != null }
    }

    fun setActiveCalls(activeCalls: List<ActiveCall>) {
        _activeCalls.value = activeCalls
    }

    /**
     * Add a call history entry to the conversation.
     */
    suspend fun addCall(callHistory: CallHistory) {
        addElement(callHistory)
    }

    // ==================== Message Tracking ====================

    fun getMessage(messageId: String): Interaction? = messages[messageId]

    fun setLastMessageRead(lastMessageRead: String?) {
        lastRead = lastMessageRead
    }

    fun setLastMessageNotified(lastMessage: String?) {
        lastNotified = lastMessage
    }

    // ==================== History Operations ====================

    /**
     * Mark the loaded history as read. For a swarm, [lastRead] moves to the newest message.
     *
     * Diverges from libjamiclient, which only looks at the newest interaction: member events,
     * calls and files are created already read, so one of them at the bottom ended the walk
     * before it began and the texts above it stayed unread for good.
     *
     * @return the interactions that were unread, newest first.
     */
    suspend fun readMessages(): List<Interaction> {
        val interactions = mutableListOf<Interaction>()
        if (isSwarm) {
            // Snapshot first. `asReversed()` returns a live VIEW, so appending to
            // aggregateHistory from another coroutine while this walks it throws
            // ConcurrentModificationException and takes the process down -- watched on a Pixel 7a
            // 2027-01-02 02:30:31, crashing on chat open while a message arrived
            // (ChatViewModel.onEnter -> readMessages). Note the non-swarm branch below has always
            // used `reversed()`, which copies: the two paths were one word apart.
            for (i in aggregateHistory.toList().asReversed()) {
                if (i.isRead) continue
                i.read()
                interactions.add(i)
            }
            // Not a member event: peers draw our "read by" marker on this message.
            val newest = aggregateHistory.lastOrNull {
                it.messageId != null && it.type != Interaction.InteractionType.INVALID && it !is ContactEvent
            }
            if (newest != null) lastRead = newest.messageId
            aggregateHistory.lastOrNull { it.type != Interaction.InteractionType.INVALID }?.let { lastEvent = it }
            return interactions
        }
        for (e in rawHistory.values.reversed()) {
            if (e.type != Interaction.InteractionType.TEXT) continue
            if (e.isRead) break
            e.read()
            interactions.add(e)
        }
        interactions.firstOrNull { it.type != Interaction.InteractionType.INVALID }?.let {
            lastEvent = it
        }
        return interactions
    }

    /**
     * Incoming text messages newer than the last one that was read or notified.
     *
     * Ported from libjamiclient's `unreadTextMessages`: walk the history backwards and stop at
     * the first message already read or notified, since everything older has been seen too.
     * Outgoing messages are skipped rather than ending the walk — one's own reply does not mark
     * what came before it as read.
     *
     * Counted from the loaded history, not from the daemon: `countInteractions` cannot answer
     * this. Its fast log does not parse commits, so it can neither filter to text messages nor
     * exclude one's own, and its `authorUri` argument is a stop boundary rather than a filter.
     */
    fun unreadMessageCount(): Int {
        var count = 0
        // Snapshot: see readMessages. This is the other live-view walk, and it runs on the
        // conversation-list path, so a message arriving while the list renders could crash here
        // too.
        for (interaction in aggregateHistory.toList().asReversed()) {
            // The read position can be any commit: our own message, a call, a reaction. Checked
            // before anything is skipped, or the walk runs past it and re-counts read messages.
            if (lastRead != null && interaction.messageId == lastRead) break
            val isOutgoing = interaction.author == null || interaction.contact?.isUser == true
            if (isOutgoing) continue
            if (interaction.type != Interaction.InteractionType.TEXT) continue
            if (interaction.isRead || interaction.isNotified) break
            count++
        }
        return count
    }

    fun getSortedHistory(): List<Interaction> {
        sortHistory()
        return aggregateHistory.toList()
    }

    /**
     * Get the ID of the oldest valid message in history.
     * Used for backward pagination.
     */
    fun getOldestMessageId(): String? {
        return aggregateHistory.firstOrNull { 
            it.messageId != null && it.type != Interaction.InteractionType.INVALID 
        }?.messageId
    }

    private fun sortHistory() {
        if (dirty) {
            if (!isSwarm) {
                aggregateHistory.sortBy { it.timestamp }
            }
            lastEvent = aggregateHistory.lastOrNull { it.type != Interaction.InteractionType.INVALID }
            dirty = false
        }
    }

    suspend fun setHistory(loadedConversation: List<Interaction>) {
        dirty = true
        aggregateHistory.clear()
        for (interaction in loadedConversation) {
            val item = if (interaction.type == Interaction.InteractionType.CALL)
                CallHistory(interaction)
            else interaction
            setInteractionProperties(item)
            aggregateHistory.add(item)
            rawHistory[item.timestamp] = item
        }
        sortHistory()
    }

    suspend fun addElement(interaction: Interaction) {
        setInteractionProperties(interaction)
        dirty = true
        aggregateHistory.add(interaction)
        if (!isSwarm) {
            rawHistory[interaction.timestamp] = interaction
        }
        _updatedElements.emit(Pair(interaction, ElementStatus.ADD))
    }

    suspend fun addSwarmElement(interaction: Interaction, newMessage: Boolean) {
        val id = interaction.messageId ?: return
        if (messages.containsKey(id)) return
        messages[id] = interaction

        // Update lastDisplayedMessages and lastSent
        interaction.statusMap.entries.forEach { (key, value) ->
            val contact = findContact(Uri.fromString(key)) ?: return@forEach
            if (!contact.isUser) {
                if (value == Interaction.MessageStates.DISPLAYED) {
                    setLastMessageDisplayed(key, id)
                }
                if (value == Interaction.MessageStates.SUCCESS) {
                    setLastMessageSent(id)
                }
            }
        }

        pendingDisplayed.entries.filter { it.value == id }.forEach { (peer, _) ->
            pendingDisplayed.remove(peer)
            setLastMessageDisplayed(peer, id)
        }
        if (lastRead != null && lastRead == id) interaction.read()
        if (lastNotified != null && lastNotified == id) interaction.isNotified = true

        var newLeaf = false
        var added = false

        if (aggregateHistory.isEmpty() || aggregateHistory.last().messageId == interaction.parentId) {
            added = true
            newLeaf = true
            aggregateHistory.add(interaction)
            _updatedElements.emit(Pair(interaction, ElementStatus.ADD))
        } else {
            // Try to insert at correct position
            for (i in aggregateHistory.indices) {
                if (id == aggregateHistory[i].parentId) {
                    aggregateHistory.add(i, interaction)
                    _updatedElements.emit(Pair(interaction, ElementStatus.ADD))
                    added = true
                    newLeaf = !aggregateHistory.drop(i + 1)
                        .any { it.type != Interaction.InteractionType.INVALID }
                    break
                }
            }
            if (!added) {
                for (i in aggregateHistory.indices.reversed()) {
                    if (aggregateHistory[i].messageId == interaction.parentId) {
                        added = true
                        newLeaf = true
                        aggregateHistory.add(i + 1, interaction)
                        _updatedElements.emit(Pair(interaction, ElementStatus.ADD))
                        break
                    }
                }
            }
        }

        if (newLeaf) {
            if (isVisible) {
                interaction.read()
                setLastMessageRead(id)
            }
            if (interaction.type != Interaction.InteractionType.INVALID) {
                lastEvent = interaction
            }
        }

        if (!added) {
            // The parent commit is not in the loaded window, so the DAG gives us no position for
            // this message. It still has a timestamp, so put it where that says.
            //
            // It used to go to index 0. A message that arrived today then sat at the very top of
            // the conversation, ahead of all older history, and `injectDateSeparators` — correct
            // on a wrong list — drew a "Today" separator as the first row, with older messages
            // under it and today's real messages still at the bottom. Swarm history is never
            // re-sorted (`sortHistory` excludes swarms, because order is meant to come from the
            // DAG), so one bad insert survived until the conversation was rebuilt from scratch.
            //
            // The reference drops the message from the list here and keeps it only in `messages`,
            // which trades a visibly wrong position for a silently missing message. Ordering by
            // time keeps it and puts it in a defensible place.
            //
            // One known limit: `lastEvent` is deliberately left alone, so if this message is the
            // newest, the conversation list's preview still shows the previous one until the next
            // rebuild. That was equally true of both earlier behaviours.
            val successor = aggregateHistory.indexOfFirst { it.timestamp > interaction.timestamp }
            val index = if (successor < 0) aggregateHistory.size else successor
            Log.w(
                "Conversation",
                "Unable to attach interaction $id with parent ${interaction.parentId} - " +
                    "inserting by timestamp at $index of ${aggregateHistory.size}"
            )
            aggregateHistory.add(index, interaction)
            // The old code did not announce this at all, so the row appeared only on the next
            // full rebuild of the list.
            _updatedElements.emit(Pair(interaction, ElementStatus.ADD))
        }
    }

    suspend fun updateInteraction(element: Interaction) {
        if (isSwarm) {
            val e = messages[element.messageId]
            if (e != null) {
                e.status = element.status
                _updatedElements.emit(Pair(e, ElementStatus.UPDATE))
            }
        } else {
            setInteractionProperties(element)
            val time = element.timestamp
            rawHistory[time]?.let { txt ->
                if (txt.id == element.id) {
                    txt.status = element.status
                    _updatedElements.emit(Pair(txt, ElementStatus.UPDATE))
                }
            }
        }
    }

    /**
     * Apply an updated swarm message (edit, deletion, reactions) to the message already in the
     * model. Ported from libjamiclient `Conversation.updateSwarmMessage`.
     */
    suspend fun updateSwarmMessage(interaction: Interaction) {
        val existing = interaction.messageId?.let { getMessage(it) } ?: return
        interaction.parentId?.let { existing.updateParent(it) }
        existing.replaceEdits(interaction.history)
        existing.replaceReactions(interaction.reactions)
        existing.body = interaction.body
        interaction.edit?.let { existing.edit = it }
        if (interaction is DataTransfer && interaction.fileId == "") {
            (existing as? DataTransfer)?.fileId = interaction.fileId
            existing.transferStatus = Interaction.TransferStatus.FILE_REMOVED
        }
        _updatedElements.emit(Pair(existing, ElementStatus.UPDATE))
    }

    /**
     * Record a per-peer delivery status for a swarm message. Ported from libjamiclient
     * `Conversation.updateSwarmInteraction`.
     */
    suspend fun updateSwarmInteraction(
        messageId: String,
        contactUri: Uri,
        newStatus: Interaction.MessageStates,
    ) {
        val interaction = messages[messageId] ?: return
        if (newStatus == Interaction.MessageStates.DISPLAYED) {
            findContact(contactUri)?.let { contact ->
                if (!contact.isUser) {
                    setLastMessageDisplayed(contactUri.host, messageId)
                } else {
                    // Our own read position, also reported when another linked device read it.
                    interaction.read()
                    val current = lastRead?.let { getMessage(it) }
                    if (current == null || isAfter(current, interaction)) lastRead = messageId
                }
            }
        } else if (newStatus != Interaction.MessageStates.SENDING) {
            interaction.status = Interaction.InteractionStatus.SENDING
        }
        if (newStatus == Interaction.MessageStates.SUCCESS) {
            setLastMessageSent(messageId)
        }
        interaction.statusMap = interaction.statusMap + (contactUri.host to newStatus)
        _updatedElements.emit(Pair(interaction, ElementStatus.UPDATE))
    }

    suspend fun removeInteraction(interaction: Interaction) {
        val removed = if (isSwarm) {
            messages.remove(interaction.messageId)?.let {
                aggregateHistory.remove(it)
                true
            } ?: false
        } else {
            aggregateHistory.removeAll { it.id.toLong() == interaction.id.toLong() }
        }
        if (removed) {
            _updatedElements.emit(Pair(interaction, ElementStatus.REMOVE))
        }
    }

    suspend fun clearHistory(delete: Boolean) {
        aggregateHistory.clear()
        rawHistory.clear()
        dirty = false
        if (!delete && !isSwarm && contacts.size == 1) {
            // Re-add contact event placeholder
        }
        _cleared.emit(aggregateHistory.toList())
    }

    fun removeAll() {
        aggregateHistory.clear()
        currentCalls.clear()
        rawHistory.clear()
        dirty = true
    }

    private fun setInteractionProperties(interaction: Interaction) {
        interaction.account = accountId
        if (interaction.contact == null) {
            if (contacts.size == 1) {
                interaction.contact = contacts[0]
            } else if (interaction.author != null) {
                interaction.contact = findContact(Uri.fromString(interaction.author!!))
            }
        }
    }

    /**
     * A peer's read position as the daemon's member list stores it ("lastDisplayed"). Live
     * DISPLAYED statuses only cover what happens while the app runs, so without this a restart
     * lost every "read by" marker (two-simulator run, 2026-11-26). libjamiclient restores it on
     * load the same way; unlike there, a position whose message is not loaded yet waits for it.
     */
    fun restorePeerReadPosition(contactId: String, messageId: String) {
        if (messages.containsKey(messageId)) setLastMessageDisplayed(contactId, messageId)
        else pendingDisplayed[contactId] = messageId
    }

    private fun setLastMessageDisplayed(contactId: String, messageId: String) {
        val currentLast = lastDisplayedMessages[contactId]?.let { getMessage(it) }
        val newMessage = getMessage(messageId)

        if (newMessage?.type != Interaction.InteractionType.INVALID &&
            newMessage?.type != null &&
            (currentLast == null || isAfter(currentLast, newMessage))
        ) {
            _lastDisplayedMessages.value = _lastDisplayedMessages.value + (contactId to messageId)
        }
    }

    private fun setLastMessageSent(messageId: String) {
        val currentLast = lastSent?.let { getMessage(it) }
        val newMessage = getMessage(messageId)

        if (newMessage?.type != Interaction.InteractionType.INVALID &&
            newMessage?.type != null &&
            (currentLast == null || isAfter(currentLast, newMessage))
        ) {
            lastSent = messageId
        }
    }

    private fun isAfter(previous: Interaction, query: Interaction?): Boolean {
        var current = query
        return if (isSwarm) {
            while (current?.parentId != null) {
                if (current.parentId == previous.messageId) return true
                current = messages[current.parentId]
            }
            false
        } else {
            previous.timestamp < (query?.timestamp ?: 0L)
        }
    }

    // ==================== Preferences ====================

    fun setColor(color: Int) {
        _color.value = color
    }

    fun setSymbol(symbol: String) {
        _symbol.value = symbol
    }

    fun setNotification(enable: Boolean) {
        _notificationEnabled.value = enable
    }

    fun updatePreferences(preferences: Map<String, String>) {
        preferences[KEY_PREFERENCE_CONVERSATION_COLOR]?.let { colorValue ->
            // Color format is #RRGGBB, convert to AARRGGBB
            val colorInt = colorValue.removePrefix("#").toIntOrNull(16)
            _color.value = colorInt?.or(0xFF000000.toInt()) ?: 0
        } ?: run { _color.value = 0 }

        preferences[KEY_PREFERENCE_CONVERSATION_SYMBOL]?.let { symbolValue ->
            _symbol.value = symbolValue
        }

        preferences[KEY_PREFERENCE_CONVERSATION_NOTIFICATION]?.let { notifValue ->
            _notificationEnabled.value = notifValue.toBoolean()
        }
    }

    // ==================== Reactions ====================

    fun addReaction(reactionInteraction: Interaction, reactTo: String) {
        getMessage(reactTo)?.addReaction(reactionInteraction)
    }

    fun removeReaction(reactTo: String, id: String) {
        getMessage(reactTo)?.removeReaction(id)
    }

    // ==================== Equality ====================

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Conversation) return false
        return accountId == other.accountId && uri == other.uri
    }

    override fun hashCode(): Int {
        var result = accountId.hashCode()
        result = 31 * result + uri.hashCode()
        return result
    }

    override fun toString(): String =
        "Conversation(accountId=$accountId, uri=$uri, mode=$mode, contacts=${contacts.size})"

    // ==================== Nested Types ====================

    enum class ElementStatus {
        UPDATE, REMOVE, ADD
    }

    /**
     * How a conversation behaves.
     *
     * **Two numbering systems meet in this enum, and only some of it comes from the daemon.**
     * `OneToOne`, `AdminInvitesOnly`, `InvitesOnly`, `Public` and `Feed` are the daemon's
     * persisted modes; `Syncing`, `Legacy` and `Request` are local states this client assigns and
     * the daemon never reports. Parse a daemon value only through [fromDaemon] or
     * [fromDaemonOrNull] — the local states are deliberately absent from both.
     */
    enum class Mode {
        OneToOne,
        AdminInvitesOnly,
        InvitesOnly,
        Syncing,
        Public,
        Legacy,
        Request,

        /**
         * An announcement space: posts at the top level, replies rendered as inline comments.
         * A swarm group like any other on the wire — see `doc/plan_feeds.md`.
         */
        Feed;

        val isSwarm: Boolean
            get() = this == OneToOne || this == InvitesOnly || this == Public || this == Feed

        val isGroup: Boolean
            get() = this == AdminInvitesOnly || this == InvitesOnly || this == Public ||
                this == Feed

        val isFeed: Boolean
            get() = this == Feed

        companion object {
            /**
             * The daemon's own mode numbering. Note that **4 is absent** and 5 is [Feed]: the
             * daemon does not number these contiguously, and this client's local states do not
             * appear here at all.
             */
            fun fromDaemonOrNull(value: Int): Mode? = when (value) {
                0 -> OneToOne
                1 -> AdminInvitesOnly
                2 -> InvitesOnly
                3 -> Public
                5 -> Feed
                else -> null
            }

            fun fromDaemonOrNull(value: String?): Mode? =
                value?.toIntOrNull()?.let { fromDaemonOrNull(it) }

            /**
             * A daemon mode, falling back to [OneToOne] for anything unrecognised.
             *
             * The fallback is kept because it is what every call site already did, but it is a
             * poor one and the log line is the point: an unknown mode presented as a one-to-one
             * conversation is how a feed would have been rendered as a 1:1 before `Feed` existed
             * here. A new daemon mode will do the same again, so say so loudly.
             */
            fun fromDaemon(value: String?): Mode = fromDaemonOrNull(value) ?: run {
                if (value != null) {
                    Log.w("Conversation.Mode", "unknown daemon conversation mode '$value', treating as OneToOne")
                }
                OneToOne
            }

            @Deprecated(
                "Mixes the daemon's numbering with this client's local states; use fromDaemon.",
                ReplaceWith("fromDaemonOrNull(value)")
            )
            fun fromInt(value: Int): Mode = fromDaemonOrNull(value) ?: Request
        }
    }

    enum class ComposingStatus {
        Idle, Active;

        companion object {
            fun fromBoolean(composing: Boolean): ComposingStatus =
                if (composing) Active else Idle
        }
    }

    data class ActiveCall(
        val confId: String,
        val uri: String,
        val device: String
    ) {
        constructor(map: Map<String, String>) : this(
            confId = map[KEY_CONF_ID] ?: "",
            uri = map[KEY_URI] ?: "",
            device = map[KEY_DEVICE] ?: ""
        )

        companion object {
            const val KEY_CONF_ID = "id"
            const val KEY_URI = "uri"
            const val KEY_DEVICE = "device"
        }
    }

    interface ConversationActionCallback {
        fun removeConversation(accountId: String, conversationUri: Uri)
        fun clearConversation(accountId: String, conversationUri: Uri)
        fun copyContactNumberToClipboard(contactNumber: String)
    }

    companion object {
        /** `ConversationItemViewModel.MAX_NAMES` — how many members a group title names. */
        const val MAX_TITLE_NAMES = 3

        const val KEY_PREFERENCE_CONVERSATION_COLOR = "color"
        const val KEY_PREFERENCE_CONVERSATION_SYMBOL = "symbol"
        const val KEY_PREFERENCE_CONVERSATION_NOTIFICATION = "notification"
    }
}

/**
 * Member role in a group conversation.
 */
enum class MemberRole {
    ADMIN, MEMBER, INVITED, BLOCKED, LEFT, UNKNOWN;

    companion object {
        fun fromString(value: String): MemberRole = when (value) {
            "admin" -> ADMIN
            "member" -> MEMBER
            "invited" -> INVITED
            "banned" -> BLOCKED
            "left" -> LEFT
            "" -> UNKNOWN
            else -> UNKNOWN
        }
    }
}
