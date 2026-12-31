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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import net.jami.model.CallHistory
import net.jami.model.Contact
import net.jami.model.DataTransfer
import net.jami.model.Interaction
import net.jami.model.TextMessage
import net.jami.model.Uri
import net.jami.model.settings.ConversationSort
import net.jami.repository.SettingsRepository
import net.jami.services.AccountEvent
import net.jami.services.AccountService
import net.jami.services.ContactEvent
import net.jami.services.ContactService
import net.jami.services.ConversationFacade
import net.jami.services.ConversationEvent
import net.jami.services.DeviceRuntimeService
import net.jami.services.VCardService
import net.jami.utils.Log
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.*
import org.jetbrains.compose.resources.getString

/**
 * Item representing an account in the account switcher.
 */
data class AccountItem(
    val accountId: String,
    val displayName: String,
    val subtitle: String,
    val avatarBytes: ByteArray?,
    val isCurrentAccount: Boolean,
    /** Three-valued, so the dot can show "connecting" rather than only on/off. */
    val presenceStatus: Contact.PresenceStatus,
)

enum class ConversationFilter { ALL, UNREAD, GROUPS, FEEDS, REQUESTS }

/**
 * Item representing a conversation in the list.
 */
data class ConversationItem(
    val id: String,
    /** The contact's ring ID — used for presence matching. Null for group conversations. */
    val contactId: String?,
    val displayName: String,
    val lastMessage: String,
    val timestamp: Long,
    val unreadCount: Int,
    val avatarBytes: ByteArray?,
    /**
     * The peer's presence on the daemon's three levels. This used to be an `isOnline` boolean,
     * which could not tell a live connection from a stale DHT announcement — see
     * `toAvatarPresence`.
     */
    val presenceStatus: Contact.PresenceStatus,
    /** False when the last interaction has not been read yet — drives bold styling. */
    val isRead: Boolean,
    val isGroup: Boolean = false,
    /**
     * An announcement space. A feed is also a group, so this narrows [isGroup] rather than
     * replacing it — and the Groups filter deliberately leaves feeds out, as the reference does.
     */
    val isFeed: Boolean = false,
    val isMuted: Boolean = false,
    val isPinned: Boolean = false,
    /**
     * The swarm has synced no members yet, so [displayName] is empty and the row should show the
     * localized "Syncing…" instead. See [net.jami.model.Conversation.isUnnamedSyncing].
     */
    val isSyncing: Boolean = false,
    /**
     * A call is running in this swarm right now, hosted by some member — possibly not us.
     *
     * A Jami group call rings nobody: the daemon announces it to the conversation and members
     * join by placing a call to the swarm, which attaches them to the running conference. So
     * this flag is the *only* thing that tells anyone the call is happening. Without it a group
     * call was one the host held alone, because nothing on screen ever mentioned it
     * (gap C.1, found on hardware 2026-12-31).
     */
    val hasActiveCall: Boolean = false,
)

/**
 * State for the conversations list screen.
 */
data class ConversationsState(
    val conversations: List<ConversationItem> = emptyList(),
    val isLoading: Boolean = false,
    val searchQuery: String = "",
    val pendingRequests: Int = 0,
    val pendingRequestItems: List<PendingRequestItem> = emptyList(),
    val currentAccountAvatarBytes: ByteArray? = null,
    /** True when the current account is registered with the daemon. */
    /** The active account's own presence, three-valued like a contact's. */
    val accountPresence: Contact.PresenceStatus = Contact.PresenceStatus.OFFLINE,
    /**
     * Shown as a strip above the list; null when the account can reach its peers.
     *
     * The reference has no banner on its smartlist — this screen is where you land, and a dead
     * network is worth knowing before picking someone to message.
     */
    val connectivityBanner: ConnectivityBanner? = null,
    val accounts: List<AccountItem> = emptyList(),
    val activeFilter: ConversationFilter = ConversationFilter.ALL,
    /**
     * Whether this account has any feed at all, which decides if the Feeds chip is offered.
     *
     * Counted over the unfiltered list, not [conversations] — otherwise selecting another filter
     * would hide the chip that got you there.
     */
    val hasFeeds: Boolean = false,
    /**
     * Mirrors the DHT-synced `compactMode` UI setting: the conversation list renders at a
     * tighter density when true. The setting was stored and shown in Settings but read by
     * nothing (B16 in `doc/manual-test-plan-2026-09-10.md`).
     */
    val isCompactMode: Boolean = false,
)

/**
 * ViewModel for the conversations list screen.
 *
 * Observes account changes and conversation events to keep the conversation
 * list up to date. Supports search filtering and pull-to-refresh.
 */
class ConversationsViewModel(
    private val accountService: AccountService,
    private val conversationFacade: ConversationFacade,
    private val deviceRuntimeService: DeviceRuntimeService,
    private val contactService: ContactService,
    private val vCardService: VCardService,
    private val settingsRepository: SettingsRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /**
     * The source of device connectivity, for the offline strip. Optional for the same reasons as
     * in [ChatViewModel]: tests do not care, it is a platform `expect` class common code cannot
     * construct, and when absent connectivity reads as up rather than down.
     */
    private val hardwareService: net.jami.services.expect.HardwareService? = null,
) : ViewModel() {
    companion object {
        private const val TAG = "ConversationsVM"
    }

    private val scope = scope

    private val _state = MutableStateFlow(ConversationsState())
    val state: StateFlow<ConversationsState> = _state.asStateFlow()

    /** Full unfiltered list; preserved so filter changes don't require a daemon round-trip. */
    private var cachedConversations: List<ConversationItem> = emptyList()

    /** Cached pending request items; refreshed on every loadConversations(). */
    private var cachedRequests: List<PendingRequestItem> = emptyList()

    /** Tracks (accountId, contactRawRingId) pairs that have an active presence subscription. */
    private val subscribedBuddies = mutableSetOf<Pair<String, String>>()

    init {
        // The strip follows whichever account is current: switching accounts switches what this
        // list shows, so it must switch what it reports about reachability too.
        scope.launch {
            connectivityBannerFlow(hardwareService, accountService) {
                accountService.currentAccount.value?.accountId
            }.collect { banner ->
                _state.value = _state.value.copy(connectivityBanner = banner)
            }
        }

        // Observe current account changes and reload conversations
        scope.launch {
            accountService.currentAccount.filterNotNull().collect { account ->
                loadConversations()
            }
        }

        // Observe conversation events to refresh the list
        scope.launch {
            conversationFacade.conversationEvents.collect { event ->
                when (event) {
                    is ConversationEvent.MessageReceived,
                    is ConversationEvent.MessageUpdated,
                    is ConversationEvent.MessageStatusChanged,
                    is ConversationEvent.ConversationReady,
                    is ConversationEvent.ConversationRemoved,
                    is ConversationEvent.ConversationRequestReceived,
                    // A group or feed photo, title or description changed — the row draws all
                    // three, so it has to be redrawn.
                    is ConversationEvent.ConversationProfileUpdated,
                    // Unread styling after a chat was read, and the end of a facade smartlist
                    // reload (REGISTERED / reconnect) that no other event reports.
                    is ConversationEvent.MessagesRead,
                    // A group call started or ended somewhere in a swarm. The row is the only
                    // place this is ever announced — nobody is rung — so missing it means
                    // missing the call entirely.
                    is ConversationEvent.ActiveCallsChanged,
                    is ConversationEvent.ConversationsLoaded -> {
                        loadConversations()
                    }
                    else -> { /* Other events don't require list refresh */ }
                }
            }
        }

        // When the daemon signals AccountsChanged the conversation list in the account model has
        // just been (re-)populated by ConversationFacade.  Reload here so the UI reflects the
        // updated list without waiting for a user gesture.
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.AccountsChanged) {
                    loadConversations()
                }
            }
        }

        // Reload pending requests on incoming trust requests (old-protocol contacts)
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.IncomingTrustRequest) {
                    loadConversations()
                }
            }
        }

        // Registered name resolved for a contact — refresh to show username instead of ring ID.
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.RegisteredNameFound && event.state == 0 && event.name.isNotEmpty()) {
                    loadConversations()
                }
            }
        }

        // When account becomes REGISTERED: update own status dot and re-subscribe to all
        // contact presence. subscribeBuddy called pre-registration is queued by the daemon
        // but DHT presence replies only arrive once the account is on the DHT network.
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.RegistrationStateChanged) {
                    val account = accountService.currentAccount.value ?: return@collect
                    if (event.accountId == account.accountId) {
                        _state.value = _state.value.copy(accountPresence = account.presenceStatus)
                        if (account.isRegistered) {
                            // Clear the subscription set so buildConversationItems() re-subscribes
                            subscribedBuddies.clear()
                            loadConversations()
                        }
                    }
                }
            }
        }

        // A contact's profile (name/avatar) arrived: ContactService has already invalidated the
        // VCardService avatar cache, so a reload picks up the new vcf without an app restart.
        scope.launch {
            contactService.contactEvents.collect { event ->
                if (event is ContactEvent.ProfileUpdated &&
                    event.accountId == accountService.currentAccount.value?.accountId
                ) {
                    loadConversations()
                }
            }
        }

        // Own account profile received from another device.
        // Fast path: decode base64 photo from the event payload.
        // Slow path: reload conversations (reads updated profile.vcf the daemon wrote to disk).
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.ProfileReceived) {
                    // AccountService just rewrote profile.vcf; drop the cached copy so the reload
                    // below (top bar + account sheet) reads the new one.
                    vCardService.invalidateLocal(event.accountId)
                    if (event.photo.isNotEmpty()) {
                        val avatarBytes = decodeProfilePhoto(event.photo)
                        if (avatarBytes != null) {
                            _state.value = _state.value.copy(currentAccountAvatarBytes = avatarBytes)
                        }
                    }
                    // Also reload from disk — the daemon writes profile.vcf before firing this callback.
                    loadConversations()
                }
            }
        }

        // Compact mode is DHT-synced too, so mirror it into the state for the list to read.
        scope.launch {
            settingsRepository.uiSettings
                .map { it.compactMode }
                .distinctUntilChanged()
                .collect { compact ->
                    _state.value = _state.value.copy(isCompactMode = compact)
                }
        }

        // The sort preference is DHT-synced, so it can change from another device as well as
        // from this one's Settings screen. Re-sort the cached list rather than reloading:
        // nothing about the items changed, only their order.
        scope.launch {
            settingsRepository.uiSettings
                .map { it.conversationSort }
                .distinctUntilChanged()
                .drop(1) // the current value is already reflected by the initial load
                .collect { resortCachedConversations() }
        }

        // React to presence changes: match on contactId (ring ID), not conversation swarm ID.
        scope.launch {
            Log.d(TAG, "Starting presence event collector")
            contactService.contactEvents.collect { event ->
                if (event is ContactEvent.PresenceUpdated) {
                    val contactRawId = event.contact.uri.rawRingId
                    val presence = event.contact.presenceStatus.value
                    Log.d(TAG, "PresenceUpdated received: contactRawId=$contactRawId presence=$presence")
                    val matchingItems = cachedConversations.filter { it.contactId == contactRawId }
                    Log.d(TAG, "Found ${matchingItems.size} matching conversation items for $contactRawId")
                    if (matchingItems.isEmpty()) {
                        Log.w(TAG, "No matching conversation for presence update. Available contactIds: ${cachedConversations.map { it.contactId }}")
                    }
                    cachedConversations = cachedConversations.map { item ->
                        if (item.contactId == contactRawId) item.copy(presenceStatus = presence)
                        else item
                    }
                    _state.value = _state.value.copy(
                        conversations = applyFilter(cachedConversations, _state.value.activeFilter)
                    )
                    Log.d(TAG, "State updated with presence change")
                }
            }
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeProfilePhoto(photo: String): ByteArray? = try {
        Base64.decode(photo.replace("\\s".toRegex(), ""))
    } catch (e: Exception) {
        null
    }

    /**
     * Load conversations for the current account.
     */
    fun loadConversations() {
        scope.launch {
            _state.value = _state.value.copy(isLoading = true)
            try {
                val account = accountService.currentAccount.value ?: return@launch
                val accountId = account.accountId
                val query = _state.value.searchQuery.lowercase()

                // Build pending request items (union of in-memory pending + daemon-sourced)
                val seen = mutableSetOf<String>()
                val pending = mutableListOf<PendingRequestItem>()
                for (conv in account.getPending()) {
                    val item = PendingRequestItem.fromPending(accountId, conv) ?: continue
                    if (seen.add(item.conversationUri.rawRingId)) pending.add(item)
                }
                // Through the facade, not AccountService: the facade applies the
                // "block unknown contacts" filter.
                val daemonRequests = conversationFacade.getConversationRequests(accountId)
                for (req in daemonRequests) {
                    val item = PendingRequestItem.fromDaemonRequest(accountId, account, req)
                        ?: continue
                    if (seen.add(item.conversationUri.rawRingId)) pending.add(item)
                }
                cachedRequests = pending
                val pendingCount = pending.size

                // Load current account avatar from local VCard (scaled + cached)
                val accountAvatarBytes = vCardService.loadLocalAvatar(accountId)

                // Build conversation items from the facade
                val conversations = buildConversationItems(accountId, query)

                // Re-sync presence from Contact objects. During buildConversationItems(),
                // presence subscriptions trigger daemon callbacks that update Contact.presenceStatus.
                // But buildConversationItems() may have read the value before the update.
                // Re-read now to get the latest presence state.
                val syncedConversations = conversations.map { item ->
                    if (item.contactId != null) {
                        val contact = account.getConversations()
                            .mapNotNull { it.contactOrNull }
                            .find { it.uri.rawRingId == item.contactId }
                        if (contact != null && contact.presenceStatus.value != item.presenceStatus) {
                            Log.d(TAG, "Re-syncing presence for ${item.contactId}: ${item.presenceStatus} -> ${contact.presenceStatus.value}")
                            item.copy(presenceStatus = contact.presenceStatus.value)
                        } else item
                    } else item
                }

                val accountItems = buildAccountItems()

                cachedConversations = syncedConversations
                _state.value = _state.value.copy(
                    conversations = applyFilter(syncedConversations, _state.value.activeFilter),
                    hasFeeds = syncedConversations.any { it.isFeed },
                    isLoading = false,
                    pendingRequests = pendingCount,
                    pendingRequestItems = cachedRequests,
                    // Not `?: previous`: null is a real state (avatar removed, or an account
                    // without one), and keeping the previous bytes showed a stale/foreign picture.
                    currentAccountAvatarBytes = accountAvatarBytes,
                    accountPresence = account.presenceStatus,
                    accounts = accountItems,
                )
            } catch (e: Exception) {
                // Was swallowed silently, which showed an empty conversation list with no
                // indication anything had gone wrong — the hardest kind of failure to
                // diagnose from a user report.
                Log.e(TAG, "loadConversations failed", e)
                _state.value = _state.value.copy(isLoading = false)
            } finally {
                // Cleared here rather than on each path: the `?: return@launch` above exits
                // the coroutine without unwinding to the catch block, which left isLoading
                // stuck true whenever there was no current account — a spinner that never
                // stopped. Covers the success path too.
                _state.value = _state.value.copy(isLoading = false)
            }
        }
    }

    /**
     * Search conversations by query string.
     */
    fun search(query: String) {
        _state.value = _state.value.copy(searchQuery = query)
        loadConversations()
    }

    /**
     * Pull-to-refresh: reload conversations from daemon.
     */
    fun refresh() {
        loadConversations()
    }

    /**
     * Switch the active filter. Re-applies immediately from the cached list without hitting the daemon.
     */
    fun setFilter(filter: ConversationFilter) {
        _state.value = _state.value.copy(
            activeFilter = filter,
            conversations = applyFilter(cachedConversations, filter),
            pendingRequestItems = if (filter == ConversationFilter.REQUESTS) cachedRequests else _state.value.pendingRequestItems,
        )
    }

    private fun applyFilter(all: List<ConversationItem>, filter: ConversationFilter): List<ConversationItem> =
        when (filter) {
            ConversationFilter.ALL -> all
            ConversationFilter.UNREAD -> all.filter { !it.isRead }
            // Feeds excluded: they have their own filter, and listing an announcement space
            // among group chats is what the reference avoids too (ConversationFilter.Groups).
            ConversationFilter.GROUPS -> all.filter { it.isGroup && !it.isFeed }
            ConversationFilter.FEEDS -> all.filter { it.isFeed }
            ConversationFilter.REQUESTS -> emptyList()
        }

    fun acceptRequest(item: PendingRequestItem) {
        scope.launch {
            try {
                val account = accountService.currentAccount.value ?: return@launch
                val conv = account.getPending().firstOrNull { it.uri == item.conversationUri }
                if (conv != null) {
                    conversationFacade.acceptRequest(conv)
                } else {
                    accountService.acceptTrustRequest(item.accountId, item.conversationUri)
                }
                loadConversations()
            } catch (e: Exception) {
                Log.e(TAG, "acceptRequest: error", e)
            }
        }
    }

    fun discardRequest(item: PendingRequestItem) {
        scope.launch {
            try {
                conversationFacade.discardRequest(item.accountId, item.conversationUri)
                loadConversations()
            } catch (e: Exception) {
                Log.e(TAG, "discardRequest: error", e)
            }
        }
    }

    fun blockRequest(item: PendingRequestItem) {
        scope.launch {
            try {
                conversationFacade.blockConversation(item.accountId, item.conversationUri)
                loadConversations()
            } catch (e: Exception) {
                Log.e(TAG, "blockRequest: error", e)
            }
        }
    }

    /**
     * Remove a conversation by its ID.
     */
    fun removeConversation(conversationId: String) {
        scope.launch {
            val accountId = accountService.currentAccount.value?.accountId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
            conversationFacade.removeConversation(accountId, conversationUri)
            loadConversations()
        }
    }

    /**
     * Toggle the muted state of a conversation. ConversationFacade posts no message
     * notification for a muted conversation; calls still ring.
     */
    fun toggleConversationMute(conversationId: String) {
        if (settingsRepository.isConversationMuted(conversationId)) {
            settingsRepository.unmuteConversation(conversationId)
        } else {
            settingsRepository.muteConversation(conversationId)
        }
        loadConversations()
    }

    /**
     * Toggle the pinned state of a conversation. Pinned conversations float to the top
     * of the list (see buildConversationItems sorting).
     */
    fun toggleConversationPin(conversationId: String) {
        val pinned = settingsRepository.getConversationSettings(conversationId).pinned
        settingsRepository.pinConversation(conversationId, !pinned)
        loadConversations()
    }

    /**
     * Block a conversation: removes the underlying contact (and the swarm) so no further
     * messages or calls are received from it.
     */
    fun blockConversation(conversationId: String) {
        scope.launch {
            val accountId = accountService.currentAccount.value?.accountId ?: return@launch
            val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
            conversationFacade.blockConversation(accountId, conversationUri)
            loadConversations()
        }
    }

    /**
     * Delete the contact behind a 1:1 conversation, which is the only way to make it go for good.
     *
     * [removeConversation] *leaves* a 1:1, and the daemon answers by starting a replacement, so
     * the row comes back. The reference client offers both actions on a 1:1 for exactly this
     * reason; see `doc/decision-1to1-deletion.md`. Meaningless for a group, which has no single
     * contact behind it.
     *
     * @param contactId the peer's raw ring id, from [ConversationItem.contactId].
     */
    fun removeContact(contactId: String) {
        scope.launch {
            val accountId = accountService.currentAccount.value?.accountId ?: return@launch
            contactService.removeContact(accountId, Uri.fromId(contactId), ban = false)
            loadConversations()
        }
    }

    /**
     * Build conversation item list from the current account.
     */
    private suspend fun buildConversationItems(accountId: String, query: String): List<ConversationItem> {
        val account = accountService.getAccount(accountId) ?: return emptyList()
        val conversations = account.getConversations()

        // Deleting a live 1:1 makes the daemon start a replacement at once, and the peer joins it
        // while keeping the ended copy -- so one person can own two rows. Collect the contacts that
        // have a live 1:1 so the superseded, ended copies can be dropped below.
        //
        // Deliberately not keyed on Contact.conversationUri: that flow is set by whichever 1:1
        // swarm was added last (Account.setConversation), so with the ended copy loaded after the
        // live one it would hide the wrong row. See doc/decision-1to1-deletion.md.
        val contactsWithLiveOneToOne = conversations
            .filter { !it.isGroup && !it.isEnded }
            .mapNotNull { runCatching { it.contact }.getOrNull()?.uri?.uri }
            .toSet()

        return conversations.mapNotNull { conversation ->
            val isGroup = conversation.isGroup
            // contact throws for group conversations with >2 members
            val contact = if (isGroup) null else conversation.contact

            // An ended 1:1 whose contact already has a live one is the abandoned half of a
            // delete-and-recreate. Hidden, not removed: calling removeConversation on it would
            // trigger another recreation.
            if (!isGroup && conversation.isEnded && contact?.uri?.uri in contactsWithLiveOneToOne) {
                return@mapNotNull null
            }

            // Subscribe to presence for this contact if not already subscribed.
            if (contact != null) {
                val key = accountId to contact.uri.rawRingId
                if (subscribedBuddies.add(key)) {
                    Log.d(TAG, "Subscribing to presence for contact ${contact.uri.rawRingId}")
                    contactService.subscribeBuddy(accountId, contact.uri, true)
                }
            }

            // Conversation.title applies the reference's rule, which names a group's members
            // instead of showing its swarm id.
            val displayName = conversation.title

            // Filter by query
            if (query.isNotEmpty() && !displayName.lowercase().contains(query)) {
                return@mapNotNull null
            }

            val lastEvent = conversation.lastEvent
            val lastMessage = if (lastEvent != null) getLastEventSummary(lastEvent) else ""
            val timestamp = lastEvent?.timestamp ?: 0L
            val isRead = lastEvent?.isRead ?: true

            // A group or feed carries its own photo in the swarm profile; only a 1:1 takes its
            // picture from the peer's vCard. The swarm profile was never consulted here, so a
            // feed avatar set in the details screen appeared there and nowhere else — the row
            // kept drawing initials.
            val swarmAvatar = conversation.profileFlow.value.avatar?.takeIf { it.isNotEmpty() }
            val avatarBytes = swarmAvatar
                // Load contact avatar (scaled + disk-cached via VCardService)
                ?: contact?.let { c -> vCardService.loadPeerAvatar(accountId, c.uri.rawRingId) }

            val convId = conversation.uri.rawRingId
            val convSettings = settingsRepository.getConversationSettings(convId)

            ConversationItem(
                id = convId,
                contactId = contact?.uri?.rawRingId,
                displayName = displayName,
                lastMessage = lastMessage,
                timestamp = timestamp,
                // Was hardcoded 0, which meant the badge in the list
                // (HomeScreen's `if (conversation.unreadCount > 0)`) could never appear.
                unreadCount = conversation.unreadMessageCount(),
                avatarBytes = avatarBytes,
                presenceStatus = contact?.presenceStatus?.value ?: Contact.PresenceStatus.OFFLINE,
                isRead = isRead,
                isGroup = isGroup,
                isFeed = conversation.isFeed,
                isMuted = settingsRepository.isConversationMuted(convId),
                isPinned = convSettings.pinned,
                isSyncing = conversation.isUnnamedSyncing,
                hasActiveCall = conversation.activeCallsFlow.value.isNotEmpty(),
            )
        }
            // Pinned conversations always float to the top; the order within each group comes
            // from the user's `conversationSort` preference.
            // Note: ConversationFacade also sorts by timestamp, but we keep this as the
            // authoritative ordering for the list (pin- and preference-awareness live only here).
            .sortedWith(conversationComparator())
    }

    /**
     * Ordering for the conversation list.
     *
     * Pinned conversations come first under every sort mode — matching the reference client,
     * where pinning is an override rather than one sort option among others. The remaining
     * order follows [UiSettings.conversationSort], which used to be stored and displayed in
     * Settings but never read here (B15 in `doc/manual-test-plan-2026-09-10.md`).
     *
     * Every mode ends with a timestamp tiebreak so the order is total and therefore stable:
     * two conversations with the same name, or both unread, keep a predictable position
     * instead of shuffling between reloads.
     */
    private fun conversationComparator(): Comparator<ConversationItem> {
        val pinnedFirst = compareByDescending<ConversationItem> { it.isPinned }
        return when (settingsRepository.uiSettings.value.conversationSort) {
            ConversationSort.LAST_ACTIVITY ->
                pinnedFirst.thenByDescending { it.timestamp }
            ConversationSort.ALPHABETICAL ->
                pinnedFirst
                    .thenBy { it.displayName.lowercase() }
                    .thenByDescending { it.timestamp }
            ConversationSort.UNREAD_FIRST ->
                pinnedFirst
                    .thenByDescending { it.unreadCount > 0 }
                    .thenByDescending { it.timestamp }
        }
    }

    /**
     * Re-sort the cached list in place. Used when the sort preference changes: the items
     * themselves are unchanged, so there is no reason to go back to the daemon.
     */
    private fun resortCachedConversations() {
        cachedConversations = cachedConversations.sortedWith(conversationComparator())
        _state.value = _state.value.copy(
            conversations = applyFilter(cachedConversations, _state.value.activeFilter)
        )
    }

    /**
     * Switch the active account. The conversation list refreshes automatically via the
     * currentAccount Flow observer in init.
     */
    fun switchAccount(accountId: String) {
        val account = accountService.getAccount(accountId) ?: return
        accountService.setCurrentAccount(account)
    }

    private fun buildAccountItems(): List<AccountItem> {
        val currentId = accountService.currentAccount.value?.accountId
        return accountService.accounts.value.map { acc ->
            val avatarBytes = vCardService.loadLocalAvatar(acc.accountId)
            val name = acc.displayName.ifEmpty { acc.registeredName.ifEmpty { acc.alias.ifEmpty { acc.username } } }
            val subtitle = if (acc.registeredName.isNotEmpty()) acc.username else ""
            AccountItem(
                accountId = acc.accountId,
                displayName = name.ifEmpty { acc.accountId },
                subtitle = subtitle,
                avatarBytes = avatarBytes,
                isCurrentAccount = acc.accountId == currentId,
                presenceStatus = acc.presenceStatus,
            )
        }
    }

    private suspend fun getLastEventSummary(event: Interaction): String = when (event.type) {
        Interaction.InteractionType.TEXT -> {
            val body = event.body ?: ""
            if (event.isIncoming) body
            else "${getString(Res.string.you_txt_prefix)} $body"
        }
        Interaction.InteractionType.CALL -> {
            val call = event as? CallHistory
            when {
                call == null -> getString(Res.string.notif_incoming_call)
                call.isMissed && call.isIncoming -> getString(Res.string.notif_missed_incoming_call)
                call.isMissed -> getString(Res.string.notif_missed_outgoing_call)
                call.isIncoming -> getString(Res.string.hist_in_call, call.durationString)
                else -> getString(Res.string.hist_out_call, call.durationString)
            }
        }
        Interaction.InteractionType.DATA_TRANSFER -> {
            if (event.isIncoming) getString(Res.string.hist_file_received)
            else getString(Res.string.hist_file_sent)
        }
        else -> ""
    }

    /**
     * Cancel the coroutine scope and release all presence subscriptions.
     */
    public override fun onCleared() {
        val accountId = accountService.currentAccount.value?.accountId
        if (accountId != null) {
            for ((subAccountId, rawRingId) in subscribedBuddies) {
                contactService.subscribeBuddy(subAccountId, Uri.fromString(rawRingId), false)
            }
        }
        subscribedBuddies.clear()
        scope.cancel()
    }
}
