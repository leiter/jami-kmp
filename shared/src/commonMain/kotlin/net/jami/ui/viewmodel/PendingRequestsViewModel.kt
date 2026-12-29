package net.jami.ui.viewmodel

import androidx.lifecycle.ViewModel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.jami.model.Account
import net.jami.model.Conversation
import net.jami.model.Uri
import net.jami.services.AccountEvent
import net.jami.services.AccountService
import net.jami.services.ConversationEvent
import net.jami.services.ConversationFacade
import net.jami.utils.Log

data class PendingRequestItem(
    val accountId: String,
    val conversationUri: Uri,
    val displayName: String,
    val ringId: String,
    val avatarBytes: ByteArray? = null,
    /**
     * An invitation to a feed rather than to a conversation.
     *
     * Grouped apart in the list, because joining an announcement space is a different decision
     * from accepting someone's conversation: it is not reciprocal and carries no contact.
     */
    val isFeed: Boolean = false,
) {
    companion object {
        /**
         * One invitation from the account's in-memory pending set.
         *
         * Null when the conversation carries no contact — [seedPendingRequest] associates the
         * sender precisely so this does not happen, and an item with no contact could not be
         * accepted or blocked anyway.
         */
        fun fromPending(accountId: String, conv: Conversation): PendingRequestItem? {
            val contact = conv.contactOrNull ?: return null
            return PendingRequestItem(
                accountId = accountId,
                conversationUri = conv.uri,
                displayName = nameFor(
                    isFeed = conv.isFeedRequest,
                    // The profile name ConversationFacade.seedPendingRequest() wrote from the
                    // daemon's metadata["title"]. Conversation.title falls back to the one
                    // other member when there is no profile name, so a feed invitation the
                    // daemon sent untitled still reads as the inviter rather than as a swarm id.
                    feedTitle = conv.title,
                    contactName = contact.displayUsername,
                    fallback = contact.uri.rawRingId,
                ),
                ringId = contact.uri.rawRingId,
                isFeed = conv.isFeedRequest,
            )
        }

        /**
         * One invitation straight from the daemon's own request map, for requests that arrived
         * before the app started and so never passed through the live callback.
         *
         * Null when the daemon's entry has no id or no sender. [isFeed] comes from the
         * daemon's `mode` rather than the model, because a request found by this poll may
         * never have had its `requestMode` set.
         */
        fun fromDaemonRequest(
            accountId: String,
            account: Account,
            req: Map<String, String>,
        ): PendingRequestItem? {
            val convId = req["id"] ?: return null
            val fromId = req["from"] ?: return null
            val fromUri = Uri.fromId(fromId)
            val contact = account.getContactFromCache(fromUri)
            val isFeed = Conversation.Mode.fromDaemonOrNull(req["mode"]) == Conversation.Mode.Feed
            return PendingRequestItem(
                accountId = accountId,
                conversationUri = Uri(Uri.SWARM_SCHEME, convId),
                displayName = nameFor(
                    isFeed = isFeed,
                    // No conversation profile exists on this path: the daemon's own title is
                    // all there is.
                    feedTitle = req["title"].orEmpty(),
                    contactName = contact.displayUsername,
                    fallback = fromUri.rawRingId,
                ),
                ringId = fromUri.rawRingId,
                isFeed = isFeed,
            )
        }

        /**
         * What to call an invitation. A feed invitation is to the feed, not to whoever sent it,
         * which is how the reference names one too: `ActionHelper.launchAcceptInvitation` takes
         * the conversation's title for a feed and the contact's username for anything else.
         */
        private fun nameFor(
            isFeed: Boolean,
            feedTitle: String,
            contactName: String,
            fallback: String,
        ): String = when {
            isFeed -> feedTitle.ifEmpty { contactName }.ifEmpty { fallback }
            else -> contactName.ifEmpty { fallback }
        }
    }

    // ByteArray equality would break equals; suppress
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PendingRequestItem) return false
        return accountId == other.accountId && conversationUri == other.conversationUri
    }
    override fun hashCode() = 31 * accountId.hashCode() + conversationUri.hashCode()
}

data class PendingRequestsState(
    val requests: List<PendingRequestItem> = emptyList(),
    val isLoading: Boolean = false,
) {
    /** Invitations to feeds, shown under their own heading. */
    val joinableFeeds: List<PendingRequestItem>
        get() = requests.filter { it.isFeed }

    /** Everything else: invitations to conversations and groups. */
    val conversationRequests: List<PendingRequestItem>
        get() = requests.filter { !it.isFeed }
}

class PendingRequestsViewModel(
    private val accountService: AccountService,
    private val conversationFacade: ConversationFacade,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : ViewModel() {
    private val scope = scope
    private val _state = MutableStateFlow(PendingRequestsState())
    val state: StateFlow<PendingRequestsState> = _state.asStateFlow()

    init {
        load()
        observeEvents()
    }

    private fun observeEvents() {
        // Reload when a new swarm conversation request arrives
        scope.launch {
            conversationFacade.conversationEvents.collect { event ->
                if (event is ConversationEvent.ConversationRequestReceived) {
                    load()
                }
            }
        }
        // Reload when an old-protocol trust request arrives
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.IncomingTrustRequest) {
                    load()
                }
            }
        }
    }

    fun load() {
        scope.launch {
            _state.value = _state.value.copy(isLoading = true)
            try {
                val account = accountService.currentAccount.value ?: return@launch
                val seen = mutableSetOf<String>()
                val pending = mutableListOf<PendingRequestItem>()

                // In-memory pending map (populated by onConversationRequestReceived while running)
                for (conv in account.getPending()) {
                    val item = PendingRequestItem.fromPending(account.accountId, conv) ?: continue
                    if (seen.add(item.conversationUri.rawRingId)) pending.add(item)
                }

                // Daemon poll: catches requests that arrived before the app started
                // (startup race: onConversationRequestReceived may be dropped if account wasn't ready)
                // Through the facade, not AccountService: the facade applies the
                // "block unknown contacts" filter.
                val daemonRequests = conversationFacade.getConversationRequests(account.accountId)
                for (req in daemonRequests) {
                    val item = PendingRequestItem
                        .fromDaemonRequest(account.accountId, account, req) ?: continue
                    if (seen.add(item.conversationUri.rawRingId)) pending.add(item)
                }

                Log.d(TAG, "load: found ${pending.size} pending request(s)")
                _state.value = PendingRequestsState(requests = pending, isLoading = false)
            } catch (e: Exception) {
                Log.e(TAG, "load: error", e)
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

    fun accept(item: PendingRequestItem) {
        Log.d(TAG, "accept: ${item.ringId}")
        scope.launch {
            try {
                val account = accountService.currentAccount.value ?: return@launch
                val conv = account.getPending().firstOrNull { it.uri == item.conversationUri }
                if (conv != null) {
                    // Full path: has in-memory Conversation object, use facade for proper cleanup
                    conversationFacade.acceptRequest(conv)
                } else {
                    // Daemon-sourced: request wasn't in account.pending (startup race),
                    // accept directly via the daemon API
                    accountService.acceptTrustRequest(item.accountId, item.conversationUri)
                }
                load()
            } catch (e: Exception) {
                Log.e(TAG, "accept: error", e)
            }
        }
    }

    fun discard(item: PendingRequestItem) {
        Log.d(TAG, "discard: ${item.ringId}")
        scope.launch {
            try {
                conversationFacade.discardRequest(item.accountId, item.conversationUri)
                load()
            } catch (e: Exception) {
                Log.e(TAG, "discard: error", e)
            }
        }
    }

    fun block(item: PendingRequestItem) {
        Log.d(TAG, "block: ${item.ringId}")
        scope.launch {
            try {
                conversationFacade.blockConversation(item.accountId, item.conversationUri)
                load()
            } catch (e: Exception) {
                Log.e(TAG, "block: error", e)
            }
        }
    }

    public override fun onCleared() {
        scope.cancel()
    }

    companion object {
        private const val TAG = "PendingRequestsVM"
    }
}
