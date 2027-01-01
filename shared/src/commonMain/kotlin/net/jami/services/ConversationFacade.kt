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
package net.jami.services

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import net.jami.model.Account
import net.jami.model.Call
import net.jami.model.Call.CallStatus
import net.jami.model.CallHistory
import net.jami.model.CollabDocument
import net.jami.model.CollaborativeDocument
import net.jami.model.Conference
import net.jami.model.Contact
import net.jami.model.ContactEvent
import net.jami.model.ContactViewModel
import net.jami.model.Conversation
import net.jami.model.DataTransfer
import net.jami.model.Interaction
import net.jami.model.MemberRole
import net.jami.model.Profile
import net.jami.model.SwarmMessage
import net.jami.model.TextMessage
import net.jami.model.Uri
import net.jami.services.AccountEvent
import net.jami.services.expect.HardwareService
import net.jami.utils.Log
import net.jami.utils.currentTimeMillis

/**
 * Facade for conversation operations, coordinating between multiple services.
 *
 * This class handles:
 *
 * 
 * - Message sending and receiving
 * - File transfers
 * - Conversation history loading
 * - Call state management
 * - Notifications
 *
 * Ported from: jami-client-android libjamiclient
 * Changes:
 * - RxJava Observable/Single/Completable → Kotlin Flow/suspend functions
 * - CompositeDisposable → CoroutineScope
 * - Schedulers → Dispatchers
 */
/**
 * The filesystem half of [ConversationFacade.sendFile]: the outgoing file is put into the
 * conversation directory before the daemon is told about it. It is an interface so that the send
 * path can be tested without a real filesystem — everything the daemon is handed, the reply-to
 * parent included, is decided on the other side of this copy.
 */
interface ConversationFileStore {
    fun move(sourcePath: String, destinationPath: String): Boolean
    fun copy(sourcePath: String, destinationPath: String): Boolean
}

/** The real filesystem, used everywhere outside tests. */
object SystemConversationFileStore : ConversationFileStore {
    override fun move(sourcePath: String, destinationPath: String): Boolean =
        net.jami.utils.FileUtils.moveFile(sourcePath, destinationPath)

    override fun copy(sourcePath: String, destinationPath: String): Boolean =
        net.jami.utils.FileUtils.copyFile(sourcePath, destinationPath)
}

class ConversationFacade(
    private val historyService: HistoryService,
    private val callService: CallService,
    private val accountService: AccountService,
    private val contactService: ContactService,
    private val notificationService: NotificationService,
    private val hardwareService: HardwareService,
    private val deviceRuntimeService: DeviceRuntimeService,
    private val preferencesService: PreferencesService,
    private val daemonBridge: DaemonBridgeApi,
    private val settingsRepository: net.jami.repository.SettingsRepository,
    private val scope: CoroutineScope,
    private val fileStore: ConversationFileStore = SystemConversationFileStore,
) {
    private val _currentAccount = MutableStateFlow<Account?>(null)
    val currentAccountFlow: StateFlow<Account?> = _currentAccount.asStateFlow()

    private val _conversationEvents = MutableSharedFlow<ConversationEvent>()

    /**
     * Conversations that have already reached [ConversationEvent.ConversationReady], so a
     * collector attaching afterwards can be told. Keyed `accountId:conversationId`; an entry is
     * dropped when the conversation is removed.
     */
    private val readyConversations = mutableSetOf<String>()

    private fun readyKey(accountId: String, conversationId: String) = "$accountId:$conversationId"

    /**
     * A collector that attaches after a conversation has already gone live would otherwise never
     * hear about it: [_conversationEvents] has no replay, and `ConversationReady` fires from the
     * daemon's own cloning/loading, which routinely completes before any UI subscriber exists.
     *
     * Two call sites awaited exactly that event with no way to win the race —
     * `NewConversationViewModel.startConversation` falls back to
     * `conversationEvents.filterIsInstance<ConversationReady>().first()` only *after*
     * `startConversation` has thrown, and `CommandHandler` does the same in the harness. If the
     * conversation became ready in between, the first hung on `isLoading = true` forever and the
     * second burned its 30 s timeout.
     *
     * Backfilling closes it: a new subscriber is first told about every conversation already
     * known to be ready, then relays the live stream. This is the same fix, and the same
     * reasoning, as `AccountService.accountEvents` (see that property and `doc/TODO.md`'s
     * 2026-08-17 entry).
     *
     * Deliberately narrow, as there: only `ConversationReady` is backfilled, because "this
     * conversation is live" is a durable fact. Replaying one-shot events — a received message, a
     * member join, a conversation request — to a late subscriber would be actively wrong.
     */
    val conversationEvents: Flow<ConversationEvent> = _conversationEvents.asSharedFlow()
        .onSubscription {
            val known = synchronized(loadCoordLock) { readyConversations.toList() }
            for (key in known) {
                val accountId = key.substringBefore(':')
                val conversationId = key.substringAfter(':')
                emit(ConversationEvent.ConversationReady(accountId, conversationId))
            }
        }

    private val _conversationList = MutableStateFlow(ConversationList())
    val conversationList: StateFlow<ConversationList> = _conversationList.asStateFlow()

    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    // Track last sync timestamp per account
    private val lastSyncTimestamps = mutableMapOf<String, Long>()

    // ---- Per-account load coordination (plan phase 2: gate + single-flight) ----
    // libjamiclient gates its one-shot loadAccount() on
    //   registrationStateObservable.filter { it != UNLOADED && it != INITIALIZING }.firstElement()
    // so the smartlist is only built once the daemon has left INITIALIZING (archive decrypted,
    // conversation git repos enumerated). jami-kmp previously fired loadSmartlist from four
    // unsynchronised triggers, some while the daemon was still INITIALIZING -> getConversations()
    // came back empty/partial and the conversation was never indexed (F1), and two triggers could
    // run conversationStarted() for the same id concurrently.
    private val loadCoordLock = SynchronizedObject()
    private val loadMutexes = mutableMapOf<String, Mutex>()
    private val loadGates = mutableMapOf<String, CompletableDeferred<Unit>>()

    // ---- loadSmartlist idempotence (review finding #8) ----
    // loadSmartlist re-runs on many triggers (selection, AccountsChanged, REGISTERED, reconnect),
    // unlike libjamiclient which loads once. These make the side effects run once per
    // account/contact/conversation instead of on every run. Keys are "accountId:id".
    private val smartlistLoaded = mutableSetOf<String>()      // accountIds loaded at least once
    private val subscribedBuddies = mutableSetOf<String>()    // daemon refcounts subscribeBuddy
    private val requestedLookups = mutableSetOf<String>()     // REGISTERED handler retries these
    private val primedPreviews = mutableSetOf<String>()       // loadMore(8) already requested

    /** Adds [key] to [set] under the coordination lock; true only the first time. */
    private fun firstTime(set: MutableSet<String>, key: String): Boolean =
        synchronized(loadCoordLock) { set.add(key) }

    private fun forget(set: MutableSet<String>, key: String) {
        synchronized(loadCoordLock) { set.remove(key) }
    }

    private fun loadMutexFor(accountId: String): Mutex =
        synchronized(loadCoordLock) { loadMutexes.getOrPut(accountId) { Mutex() } }

    private fun loadGateFor(accountId: String): CompletableDeferred<Unit> =
        synchronized(loadCoordLock) { loadGates.getOrPut(accountId) { CompletableDeferred() } }

    /** Open the load gate once the daemon reports the account has left INITIALIZING. Idempotent. */
    private fun markAccountLoaded(accountId: String) {
        val gate = loadGateFor(accountId)
        if (!gate.isCompleted) gate.complete(Unit)
    }

    /**
     * Suspend until the account has left INITIALIZING at least once, capped by
     * [ACCOUNT_LOAD_GATE_TIMEOUT_MS] so a wedged daemon can't hang the send path forever.
     */
    private suspend fun awaitAccountLoaded(accountId: String) {
        if (loadGateFor(accountId).isCompleted) return
        val opened = withTimeoutOrNull(ACCOUNT_LOAD_GATE_TIMEOUT_MS) {
            loadGateFor(accountId).await(); true
        }
        if (opened == null) {
            Log.w(TAG, "awaitAccountLoaded($accountId): gate timed out after " +
                "${ACCOUNT_LOAD_GATE_TIMEOUT_MS}ms, proceeding anyway")
        }
    }

    init {
        // Subscribe to account changes. The first smartlist load is deferred until the load gate
        // opens (daemon left INITIALIZING) so we don't read an empty getConversations() (F1);
        // subsequent re-selections of an already-loaded account fall through immediately.
        scope.launch {
            accountService.currentAccount.collect { account ->
                _currentAccount.value = account
                if (account != null) {
                    // If the account is already past INITIALIZING when it is selected (e.g. it was
                    // loaded before this facade was constructed, or it is an offline SIP account),
                    // no RegistrationStateChanged will arrive to open the gate — open it here.
                    if (account.registrationState != net.jami.model.Account.RegistrationState.INITIALIZING) {
                        markAccountLoaded(account.accountId)
                    }
                    scope.launch {
                        awaitAccountLoaded(account.accountId)
                        loadSmartlist(account)
                    }
                }
            }
        }

        // Subscribe to call updates
        scope.launch {
            callService.callUpdates.collect { call ->
                onCallStateChange(call)
            }
        }

        // Subscribe to conference updates
        scope.launch {
            callService.conferenceUpdates.collect { conference ->
                onConfStateChange(conference)
            }
        }

        // Subscribe to connectivity changes - trigger sync when network becomes available
        scope.launch {
            var previouslyConnected = true
            hardwareService.connectivityState.collect { isConnected ->
                // Only refresh when transitioning from disconnected to connected
                if (isConnected && !previouslyConnected) {
                    Log.d(TAG, "Network connectivity restored, refreshing conversations")
                    refreshAllConversations()
                }
                previouslyConnected = isConnected
            }
        }

        // Reload the smartlist whenever the daemon signals that accounts have changed.
        // The currentAccount StateFlow only re-emits when the *value* changes; if loadAccounts()
        // reuses the same Account object (which it always does for an existing account), the
        // collector above never fires again and loadSmartlist() never re-runs.  AccountsChanged
        // fires after libjami has finished loading all conversation git repos from disk, so this
        // is the right moment to query getConversations() and get a non-empty result.
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.AccountsChanged) {
                    val account = accountService.currentAccount.value ?: return@collect
                    loadSmartlist(account)
                }
            }
        }

        // Registration-state transitions drive two things:
        //  - the load gate: the first state that is not INITIALIZING means the daemon has finished
        //    decrypting the archive and enumerating conversation git repos, so it is now safe to
        //    build the smartlist (mirrors libjamiclient's firstElement() gate).
        //  - on REGISTERED: reload the smartlist (peers may have pushed conversations that weren't
        //    in the local git repos yet) then retry any unresolved registered-name lookups.
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.RegistrationStateChanged) {
                    val account = accountService.getAccount(event.accountId) ?: return@collect
                    if (account.registrationState != net.jami.model.Account.RegistrationState.INITIALIZING) {
                        markAccountLoaded(event.accountId)
                    }
                    if (!account.isRegistered) return@collect
                    loadSmartlist(account)
                    for (conversation in account.getConversations()) {
                        for (contact in conversation.contacts) {
                            if (!contact.isUser && contact.username.isNullOrEmpty()) {
                                accountService.lookupAddress(account.accountId, contact.uri.rawRingId)
                            }
                        }
                    }
                }
            }
        }
    }

    // ==================== Conversation Preferences ====================

    /**
     * Set conversation preferences.
     * For swarm conversations, sends to daemon to sync across devices.
     * For legacy conversations, saves locally.
     */
    fun setConversationPreferences(
        accountId: String,
        conversationUri: Uri,
        preferences: Map<String, String>
    ) {
        // Local store first, so the UI reflects the change without waiting on the daemon.
        preferencesService.setConversationPreferences(accountId, conversationUri, preferences)
        // Then the daemon, which persists them in the swarm and syncs them to this user's other
        // devices; it echoes them back through ConversationPreferencesUpdated. Only swarm
        // conversations have daemon-side preferences — legacy/SIP ones stay local-only.
        if (conversationUri.isSwarm) {
            accountService.setConversationPreferences(accountId, conversationUri.rawRingId, preferences)
        }
    }

    /**
     * Pull the daemon's copy of a conversation's preferences into the local store.
     *
     * Without this the local store only ever learns about preferences this device set, so a
     * change made on another device stayed invisible until the user opened conversation
     * settings. Daemon values win; local-only keys are preserved.
     */
    internal fun refreshConversationPreferences(accountId: String, conversationId: String) {
        val daemonPrefs = daemonBridge.getConversationPreferences(accountId, conversationId)
        if (daemonPrefs.isEmpty()) return
        val conversationUri = Uri(Uri.SWARM_SCHEME, conversationId)
        val merged = preferencesService.getConversationPreferences(accountId, conversationUri) + daemonPrefs
        preferencesService.setConversationPreferences(accountId, conversationUri, merged)
    }

    // ==================== Conversation Access ====================

    /**
     * Get a conversation by account ID and URI.
     */
    fun getConversation(accountId: String, conversationUri: Uri): Conversation? {
        val account = accountService.getAccount(accountId)
        return findConversation(account, conversationUri)
    }

    /**
     * Start or get an existing conversation.
     */
    suspend fun startConversation(accountId: String, contactUri: Uri): Conversation {
        val account = getAccountWithSmartlist(accountId)
        return findConversation(account, contactUri)
            ?: throw IllegalStateException("Conversation not found for $contactUri")
    }

    /**
     * Get an account with its smartlist loaded.
     */
    suspend fun getAccountWithSmartlist(accountId: String): Account {
        val account = accountService.getAccount(accountId)
            ?: throw IllegalArgumentException("Account not found: $accountId")
        // Wait for the daemon to finish loading the account before reading getConversations() on
        // the send path — otherwise a send issued right after import/link resolves against an
        // empty conversation set and fails permanently (F1).
        if (account.registrationState != net.jami.model.Account.RegistrationState.INITIALIZING) {
            markAccountLoaded(accountId)
        }
        awaitAccountLoaded(accountId)
        // Like libjamiclient's cached historyLoader: the send/lookup paths only need the
        // smartlist to have been loaded once; later refreshes come from the account triggers.
        if (synchronized(loadCoordLock) { accountId !in smartlistLoaded }) {
            loadSmartlist(account)
        }
        return account
    }

    // ==================== Message Operations ====================

    /**
     * Mark a message as notified.
     */
    fun messageNotified(accountId: String, conversationUri: Uri, messageId: String) {
        val conversation = getConversation(accountId, conversationUri) ?: return
        conversation.getMessage(messageId)?.let { message ->
            message.isNotified = true
        }
        historyService.setMessageNotified(accountId, conversationUri, messageId)
    }

    /**
     * Mark messages as read.
     */
    suspend fun readMessages(accountId: String, contactUri: Uri): String? {
        val account = accountService.getAccount(accountId) ?: return null
        val conversation = findConversation(account, contactUri) ?: return null
        return readMessages(account, conversation, true)
    }

    /**
     * "Mark as read" from a message notification, on both platforms.
     *
     * The action can arrive when the app was relaunched just for it (iOS, from the lock
     * screen), before the account and its conversations are loaded — [readMessages] then
     * returned null without a trace and nothing was marked, so the conversation kept its
     * badge. This waits for the account's smartlist, marks the in-memory conversation read
     * (the list updates through [ConversationEvent.MessagesRead]) and always tells the daemon,
     * which persists the read position across restarts and sends the read receipt.
     *
     * @param conversationId the swarm id, with or without the `swarm:` prefix.
     * @return true when something was marked.
     */
    suspend fun markConversationRead(accountId: String, conversationId: String): Boolean {
        val uri = Uri(Uri.SWARM_SCHEME, conversationId.removePrefix(Uri.SWARM_SCHEME))
        val account = try {
            getAccountWithSmartlist(accountId)
        } catch (e: Exception) {
            Log.w(TAG, "markConversationRead: account $accountId unavailable: ${e.message}")
            return false
        }
        val conversation = findConversation(account, uri)
        if (conversation == null) {
            Log.w(TAG, "markConversationRead: no conversation ${uri.uri} in $accountId")
            return false
        }
        if (readMessages(account, conversation, true) != null) return true
        // Nothing unread in the loaded history (e.g. it is not loaded yet): still move the
        // daemon's read position to the newest message we know of.
        val newest = conversation.lastEvent?.messageId
        if (newest == null) {
            Log.w(TAG, "markConversationRead: nothing to mark in ${uri.uri}")
            return false
        }
        accountService.setMessageDisplayed(accountId, conversation.uri, newest)
        notificationService.cancelTextNotification(accountId, conversation.uri)
        _conversationEvents.emit(ConversationEvent.MessagesRead(accountId, conversation.uri.rawRingId))
        return true
    }

    /**
     * Mark messages as read for a conversation.
     */
    suspend fun readMessages(
        account: Account,
        conversation: Conversation,
        cancelNotification: Boolean
    ): String? {
        val lastMessage = readMessagesInternal(conversation) ?: return null

        // Always mark as displayed, like libjamiclient: the daemon syncs the read state to our
        // other devices and decides from the account's Account.sendReadReceipt setting whether
        // the peer gets a read receipt.
        accountService.setMessageDisplayed(account.accountId, conversation.uri, lastMessage)

        if (cancelNotification) {
            notificationService.cancelTextNotification(account.accountId, conversation.uri)
        }

        // Notify the conversation list so it can update bold/read styling.
        _conversationEvents.emit(
            ConversationEvent.MessagesRead(account.accountId, conversation.uri.rawRingId)
        )

        return lastMessage
    }

    private suspend fun readMessagesInternal(conversation: Conversation): String? {
        val previous = conversation.lastRead
        val messages = conversation.readMessages()
        if (conversation.isSwarm) {
            // The position also moves without anything unread: a call or file is created read.
            val position = conversation.lastRead ?: return null
            if (messages.isEmpty() && position == previous) return null
            historyService.setMessageNotified(conversation.accountId, conversation.uri, position)
            return position
        }
        var lastRead: String? = null
        for (message in messages) {
            val did = message.daemonId
            if (lastRead == null && did != null && did != 0L) {
                lastRead = did.toString(16)
            }
            historyService.updateInteraction(message, conversation.accountId)
        }
        return lastRead
    }

    /**
     * Send a text message to a conversation.
     */
    suspend fun sendTextMessage(
        conversation: Conversation,
        to: Uri,
        text: String,
        replyTo: String? = null
    ) {
        if (conversation.isSwarm) {
            accountService.sendConversationMessage(conversation.accountId, conversation.uri, text, replyTo)
            return
        }

        // For legacy: send via daemon and store locally
        // val id = mCallService.sendAccountTextMessage(conversation.accountId, to.rawUriString, text)
        val message = TextMessage(
            author = null,
            account = conversation.accountId,
            daemonId = null,
            conversation = conversation,
            message = text
        )
        if (conversation.isVisible) message.read()
        historyService.insertInteraction(conversation.accountId, conversation, message)
        conversation.addElement(message)
    }

    /**
     * Send a text message in a conference call.
     */
    suspend fun sendTextMessage(conversation: Conversation, conf: Conference, text: String) {
        callService.sendTextMessage(conf.accountId, conf.id, text)
        val message = TextMessage(
            author = null,
            account = conf.accountId,
            daemonId = conf.id,
            conversation = conversation,
            message = text
        )
        message.read()
        historyService.insertInteraction(conversation.accountId, conversation, message)
        conversation.addElement(message)
    }

    /**
     * Set composing status for a conversation.
     * Only sends if typing indicators are enabled in privacy settings.
     */
    fun setIsComposing(accountId: String, conversationUri: Uri, isComposing: Boolean) {
        // Check privacy setting before sending typing indicator
        if (!settingsRepository.privacySettings.value.typingIndicators) {
            return
        }
        callService.setIsComposing(accountId, conversationUri.uri, isComposing)
    }

    // ==================== File Transfer Operations ====================

    /**
     * Send a file to a conversation.
     *
     * @param replyTo the swarm message this file answers, or null for a normal send. The daemon
     *   takes it as `sendFile`'s `parent` and the peer sees the file as a reply, exactly as it
     *   does for text (datatransfer_interface.h sendFile).
     */
    suspend fun sendFile(conversation: Conversation, to: Uri, filePath: String, replyTo: String? = null) {
        if (!deviceRuntimeService.fileExists(filePath)) {
            throw IllegalArgumentException("File not found or not readable: $filePath")
        }

        if (conversation.isSwarm) {
            val fileName = filePath.substringAfterLast('/')
            val destPath = deviceRuntimeService.getNewConversationPath(
                conversation.accountId,
                conversation.uri.rawRingId,
                fileName
            )
            // Like libjamiclient's moveFile: the picker/camera/recorder hand us a copy the app made
            // in its own cache/temp dir, so move it instead of leaving a duplicate behind. Anything
            // else (e.g. a user's original file picked on desktop) is copied, never moved.
            val moved = isAppScratchFile(filePath) && fileStore.move(filePath, destPath)
            if (!moved && !fileStore.copy(filePath, destPath)) {
                Log.e(TAG, "sendFile: unable to store $filePath in the conversation, not sending")
                return
            }
            accountService.sendFile(
                conversation.accountId, conversation.uri.rawRingId, destPath, fileName,
                parent = replyTo.orEmpty(),
            )
        }
    }

    /** True when [path] is inside the app's own cache or temp directory (safe to move away). */
    private fun isAppScratchFile(path: String): Boolean =
        net.jami.utils.ScratchFiles.isScratch(path, deviceRuntimeService)

    /**
     * Delete a conversation file.
     */
    suspend fun deleteConversationFile(conversation: Conversation, transfer: DataTransfer) {
        if (transfer.transferStatus == Interaction.TransferStatus.TRANSFER_ONGOING) {
            accountService.cancelDataTransfer(
                conversation.accountId,
                conversation.uri.rawRingId,
                transfer.fileId ?: return
            )
        } else {
            // The daemon-reported path of the downloaded/sent file; storagePath is only a fallback.
            val path = transfer.destinationPath ?: deviceRuntimeService.getConversationPath(
                conversation.accountId,
                conversation.uri.rawRingId,
                transfer.storagePath
            )
            if (conversation.isSwarm) {
                try {
                    deviceRuntimeService.deleteFile(path)
                    transfer.bytesProgress = 0
                    transfer.destinationPath = null
                    transfer.transferStatus = Interaction.TransferStatus.FILE_AVAILABLE
                    conversation.updateInteraction(transfer)
                } catch (e: Exception) {
                    Log.e(TAG, "Can't delete file", e)
                }
            }
        }
    }

    /**
     * Delete a conversation item (message or file).
     */
    suspend fun deleteConversationItem(conversation: Conversation, element: Interaction) {
        if (conversation.isSwarm) {
            if (element is DataTransfer) {
                if (element.transferStatus == Interaction.TransferStatus.TRANSFER_ONGOING) {
                    element.fileId?.let { fileId ->
                        accountService.cancelDataTransfer(conversation.accountId, conversation.uri.rawRingId, fileId)
                    }
                }
                // Delete actual file
                val path = deviceRuntimeService.getConversationPath(
                    conversation.accountId,
                    conversation.uri.rawRingId,
                    element.storagePath
                )
                try {
                    deviceRuntimeService.deleteFile(path)
                    element.bytesProgress = 0
                    element.transferStatus = Interaction.TransferStatus.FILE_REMOVED
                } catch (e: Exception) {
                    Log.e(TAG, "Can't delete file", e)
                }
            }
            accountService.deleteConversationMessage(conversation.accountId, conversation.uri, element.messageId!!)
        } else {
            try {
                historyService.deleteInteraction(element.id.toLong(), element.account!!)
                conversation.removeInteraction(element)
            } catch (e: Exception) {
                Log.e(TAG, "Can't delete message", e)
            }
        }
    }


    /**
     * Cancel a file transfer.
     */
    fun cancelFileTransfer(accountId: String, conversationId: Uri, messageId: String?, fileId: String?) {
        if (fileId == null) return
        accountService.cancelDataTransfer(accountId, conversationId.rawRingId, fileId)
        notificationService.removeTransferNotification(accountId, conversationId, fileId)
    }

    /**
     * Accept/download an incoming file transfer.
     * Uses the transfer's displayName for the destination path so the saved file
     * has a proper filename (e.g. "photo.jpg") rather than a raw fileId hash.
     */
    fun acceptFileTransfer(conversation: Conversation, interactionId: String, fileId: String) {
        val transfer = conversation.getMessage(interactionId) as? DataTransfer
        // An explicit (re)download after a failure starts a new transfer: reset the status so the
        // transition guard in onDataTransferEvent accepts its events again.
        if (transfer != null && transfer.transferStatus.isError) {
            transfer.transferStatus = Interaction.TransferStatus.FILE_AVAILABLE
        }
        val displayName = transfer?.displayName?.takeIf { it.isNotEmpty() } ?: fileId
        val destPath = deviceRuntimeService.getNewConversationPath(
            conversation.accountId,
            conversation.uri.rawRingId,
            displayName
        )
        accountService.downloadFile(
            conversation.accountId,
            conversation.uri.rawRingId,
            interactionId,
            fileId,
            destPath
        )
    }

    /**
     * Get file transfer progress.
     */
    fun getFileTransferProgress(accountId: String, conversationId: String, fileId: String): FileTransferInfo? {
        return accountService.fileTransferInfo(accountId, conversationId, fileId)
    }

    // ==================== Trust Request Operations ====================

    /**
     * Accept a trust/conversation request.
     */
    fun acceptRequest(conversation: Conversation) {
        if (conversation.mode == Conversation.Mode.Request) {
            scope.launch {
                conversation.clearHistory(true)
            }
            conversation.setMode(Conversation.Mode.Syncing)
        }
        acceptRequest(conversation.accountId, conversation.uri)
    }

    /**
     * Accept a request the account model may not have loaded yet, by its URI — a notification
     * button pressed while the app was relaunched in the background (iOS). The overload taking
     * a [Conversation] also moves its mode on; this one leaves that to the daemon's
     * `conversationReady`, which the facade already handles.
     */
    fun acceptRequest(accountId: String, contactUri: Uri) {
        preferencesService.removeRequestPreferences(accountId, contactUri.rawRingId)
        accountService.acceptTrustRequest(accountId, contactUri)
        accountService.getAccount(accountId)?.let { refreshTrustRequestNotification(it) }
    }

    /**
     * Discard a trust request.
     */
    fun discardRequest(accountId: String, contactUri: Uri) {
        preferencesService.removeRequestPreferences(accountId, contactUri.rawRingId)
        accountService.discardTrustRequest(accountId, contactUri)
        accountService.getAccount(accountId)?.let { refreshTrustRequestNotification(it) }
    }

    /**
     * Bring the account's contact-request notification in line with its pending set.
     *
     * Nothing used to call [NotificationService.showIncomingTrustRequestNotification]: it was
     * implemented on all five platforms and invoked from none, so an incoming contact request
     * was completely silent — it appeared in the app's pending list and nowhere else. The
     * reference client subscribes to the account's pending set and renotifies on every change;
     * this is the same thing, called from each place the pending set moves.
     *
     * Called after the "block unknown contacts" gate in [onConversationRequestReceived], so a
     * withheld request stays silent too.
     */
    private fun refreshTrustRequestNotification(account: Account) {
        val pending = account.getPending()
        // Keyed by the request's own conversation id, not by the peer. Every trust request
        // carries a fresh conversation id, so a second invitation from a peer already flagged
        // is still new — keyed by peer it was silently deduped against the first one, for good.
        // Observed on the Pixel pair: a flag written on 2026-11-11 kept a genuine request
        // received on 2026-11-17 from ever notifying. See doc/TODO.md, 2026-11-17.
        val pendingKeys = pending.map { it.uri.rawRingId }.toSet()

        // Forget every flag whose request is no longer pending, whatever removed it: accept and
        // discard clear their own, but a request that left the pending set by any other route —
        // the peer withdrawing it, the contact being removed, the request becoming a contact —
        // left a flag behind for ever.
        val notified = preferencesService.notifiedRequests(account.accountId)
        for (stale in notified - pendingKeys) {
            Log.d(TAG, "refreshTrustRequestNotification: forgetting stale notified flag for $stale")
            preferencesService.removeRequestPreferences(account.accountId, stale)
        }

        if (pending.isEmpty()) {
            // Only when something was notified before: an account that has never had a request
            // has no notification to take down, and this now runs on every smartlist load.
            if (notified.isNotEmpty()) {
                notificationService.cancelTrustRequestNotification(account.accountId)
            }
            return
        }

        // Only notify when at least one request has not been notified before. The pending set
        // is republished whenever any request arrives or is answered, so without this the user
        // would get a fresh notification for requests they have already seen and left pending.
        var hasNewRequest = false
        for (key in pendingKeys) {
            if (!preferencesService.hasRequestBeenNotified(account.accountId, key)) {
                hasNewRequest = true
                preferencesService.setRequestNotified(account.accountId, key)
            }
        }
        if (!hasNewRequest) return

        notificationService.showIncomingTrustRequestNotification(account)
    }

    // ==================== Conversation Management ====================

    /**
     * Leave and remove a conversation, telling the other participants that we left.
     */
    suspend fun removeConversation(accountId: String, conversationUri: Uri) {
        // Kept for the unknown-account guard; nothing else needs the model here.
        accountService.getAccount(accountId)
            ?: throw IllegalArgumentException("Unknown account")

        if (conversationUri.isSwarm) {
            // Every swarm leaves the same way, 1:1 included, so the other participant is told.
            //
            // The reference client (and this one until 2026-11-17) removed the *contact* for a
            // 1:1 instead — "contact is strongly related", libjamiclient's ConversationFacade.
            // That reaches the daemon's `ConversationModule::removeContact`, which marks the
            // conversation removed and calls `removeRepository(force = true)`: the git repo is
            // erased on the spot and `Conversation::leave()` is never called, so no
            // `{type: member, action: remove}` commit is ever written and the peer hears
            // nothing — their conversation simply stops working. `removeConversation` commits
            // the leave, notifies the members and keeps the repo until a peer has synced it, so
            // the other side materialises a ContactEvent(REMOVED) and renders "<name> left the
            // conversation" like it does for a group.
            //
            // The contact is deliberately kept: leaving is not blocking, and a fresh 1:1 with
            // them can be started again. Contact details has its own remove and block actions
            // (`ContactDetailsViewModel.removeContact` / `blockContact`) for the other intent.
            accountService.removeConversation(accountId, conversationUri)
        } else {
            historyService.clearHistory(conversationUri.uri, accountId, true)
            accountService.removeContact(accountId, conversationUri.rawRingId, false)
        }
    }

    fun addConversationMember(accountId: String, conversationId: String, memberUri: String) {
        daemonBridge.addConversationMember(accountId, conversationId, memberUri)
    }

    fun removeConversationMember(accountId: String, conversationId: String, memberUri: String) {
        daemonBridge.removeConversationMember(accountId, conversationId, memberUri)
    }

    /**
     * Block a conversation.
     */
    suspend fun blockConversation(accountId: String, conversationUri: Uri) {
        if (conversationUri.isSwarm) {
            try {
                val conversation = startConversation(accountId, conversationUri)
                val contact = conversation.contact
                accountService.removeContact(accountId, contact!!.uri.rawRingId, true)
            } catch (e: Exception) {
                Log.e(TAG, "Error blocking conversation", e)
                accountService.removeConversation(accountId, conversationUri)
            }
        } else {
            accountService.removeContact(accountId, conversationUri.rawRingId, true)
        }
    }

    /**
     * Create a new group conversation.
     */
    suspend fun createConversation(accountId: String, contacts: Collection<Contact>): Conversation {
        val contactIds = contacts.map { it.primaryNumber }
        val conversationId = accountService.startConversation(accountId, contactIds)
        return startConversation(accountId, Uri(Uri.SWARM_SCHEME, conversationId))
    }

    /**
     * Clear conversation history.
     */
    suspend fun clearHistory(accountId: String, contactUri: Uri) {
        accountService.getAccount(accountId)?.let { account ->
            clearHistoryForAccount(account, contactUri)
        }
        historyService.clearHistory(contactUri.uri, accountId, false)
    }

    private fun clearHistoryForAccount(account: Account, contactUri: Uri) {
        // Clear history in the account's conversation cache
    }

    /**
     * Clear all history across all accounts.
     */
    suspend fun clearAllHistory() {
        val accounts = accountService.accounts.value
        historyService.clearHistory(accounts)
        for (account in accounts) {
            // Clear all conversations in each account
        }
    }

    // ==================== History Loading ====================

    /**
     * Load conversation history.
     */
    suspend fun loadConversationHistory(conversation: Conversation): Conversation {
        if ((!conversation.isSwarm && conversation.id == null) ||
            (conversation.isSwarm && conversation.mode == Conversation.Mode.Request)
        ) {
            return conversation
        }

        return if (conversation.isSwarm) {
            // Conversation.id is the local DB row id; the swarm id is the URI's ring id.
            refreshConversationPreferences(conversation.accountId, conversation.uri.rawRingId)
            accountService.loadMore(conversation)  // suspends until daemon callback
        } else {
            getConversationHistory(conversation)
        }
    }

    private suspend fun getConversationHistory(conversation: Conversation): Conversation {
        val history = historyService.getConversationHistory(
            conversation.accountId,
            conversation.id!!.toLong()
        )
        conversation.clearHistory(true)
        conversation.setHistory(history)
        return conversation
    }

    /**
     * Load the smartlist (recent conversations) for an account.
     *
     * Single-flight per account: the four triggers (account selected, AccountsChanged, REGISTERED,
     * send path) coalesce on a per-account [Mutex] instead of racing [Account.conversationStarted]
     * for the same conversation ids.
     */
    private suspend fun loadSmartlist(account: Account) {
        loadMutexFor(account.accountId).withLock { loadSmartlistLocked(account) }
    }

    private suspend fun loadSmartlistLocked(account: Account) {
        val startTime = currentTimeMillis()
        _syncState.value = SyncState.Syncing(account.accountId, startTime)

        try {
            if (account.isJami) {
                // Load swarm conversations from daemon
                val conversationIds = daemonBridge.getConversations(account.accountId)
            for (convId in conversationIds) {
                try {
                    val info = daemonBridge.getConversationInfo(account.accountId, convId)
                    // The daemon reports `syncing=true` while the conversation's git repo is still
                    // being cloned from a peer. Until that finishes the real mode isn't known and
                    // the conversation has no usable sync connection, so surface it as Syncing
                    // (mirrors libjamiclient AccountService.loadAccount) instead of defaulting to
                    // OneToOne and presenting a not-yet-bootstrapped conversation as ready.
                    val isSyncing = info["syncing"] == "true"
                    val realMode = Conversation.Mode.fromDaemon(info["mode"])
                    val mode = if (isSyncing) Conversation.Mode.Syncing else realMode
                    val conversation = account.getSwarm(convId)
                        ?: account.newSwarm(convId, mode)
                    conversation.setMode(mode)
                    refreshConversationPermissions(conversation)
                    if (isSyncing) {
                        conversation.requestMode = realMode
                        val created = (info["created"]?.toLongOrNull() ?: 0L) * 1000L
                        if (conversation.lastEvent == null && created > 0L) {
                            conversation.lastEvent = ContactEvent(created)
                        }
                    }

                    // Load members
                    val members = daemonBridge.getConversationMembers(account.accountId, convId)
                    for (member in members) {
                        applyDaemonMember(account, conversation, member)
                    }

                    // The swarm's own profile — title, photo and description.
                    applyConversationProfile(conversation, info)

                    // Preferences live in the swarm, so another device may have changed them
                    // while this one was away.
                    if (!isSyncing) refreshConversationPreferences(account.accountId, convId)

                    account.conversationStarted(conversation)

                    // Prime the last messages so smartlist previews and `lastEvent` are populated
                    // without opening the conversation (libjamiclient calls loadMore(conv, 8) during
                    // loadAccount). Fire-and-forget: a stuck daemon callback must not stall the whole
                    // smartlist load, so this is not awaited inline. loadMore() no-ops for Syncing.
                    if (!isSyncing && firstTime(primedPreviews, "${account.accountId}:$convId")) {
                        scope.launch {
                            try {
                                accountService.loadMore(conversation, SMARTLIST_PREVIEW_COUNT)
                            } catch (e: Exception) {
                                Log.w(TAG, "loadSmartlist: preview prime failed for $convId", e)
                            }
                        }
                    }

                    // Subscribe to presence and resolve registered names for each contact
                    for (contact in conversation.contacts) {
                        if (!contact.isUser) {
                            val contactKey = "${account.accountId}:${contact.uri.rawRingId}"
                            if (firstTime(subscribedBuddies, contactKey)) {
                                contactService.subscribeBuddy(account.accountId, contact.uri, true)
                            }
                            if (contact.username.isNullOrEmpty() && firstTime(requestedLookups, contactKey)) {
                                accountService.lookupAddress(account.accountId, contact.uri.rawRingId)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "loadSmartlist: failed to load conversation $convId", e)
                }
            }

            // Drop swarms the daemon no longer lists (e.g. removed on another device while we were
            // offline). Syncing/Request entries are skipped: those can be local placeholders
            // (AccountService.onContactAdded, requests) the daemon doesn't list yet.
            val listed = conversationIds.toSet()
            val stale = account.getConversations().filter { c ->
                c.isSwarm && c.uri.rawRingId !in listed &&
                    c.mode != Conversation.Mode.Syncing && c.mode != Conversation.Mode.Request
            }
            for (c in stale) {
                val convId = c.uri.rawRingId
                Log.i(TAG, "loadSmartlist: removing $convId, no longer listed by the daemon")
                account.removeSwarm(convId)
                forget(primedPreviews, "${account.accountId}:$convId")
                forget(readyConversations, readyKey(account.accountId, convId))
                // Launched, not awaited: _conversationEvents is unbuffered and loadSmartlist can
                // run from inside a subscriber (send path), which would then wait on itself.
                scope.launch {
                    _conversationEvents.emit(ConversationEvent.ConversationRemoved(account.accountId, convId))
                }
            }
            } else {
                // Load history for non-swarm (SIP) conversations
                val interactions = historyService.getSmartlist(account.accountId)
                // Process interactions and update conversations
            }

            // Requests the daemon holds for this account, including any that arrived while the
            // app was not running. Before the conversation list is published, so a pending
            // request is in the model by the time list screens react to ConversationsLoaded.
            if (account.isJami) mergeDaemonConversationRequests(account)

            // Publish updated conversation list
            // Sort by last event timestamp descending (most recent first)
            val conversations = account.getConversations()
                .sortedByDescending { it.lastEvent?.timestamp ?: 0L }
            _conversationList.value = ConversationList(conversations = conversations)
            synchronized(loadCoordLock) { smartlistLoaded.add(account.accountId) }
            // Tell list screens the reload finished (review finding #9) — they pull
            // account.getConversations() and otherwise miss REGISTERED/reconnect reloads.
            // Launched for the same reason as ConversationRemoved above.
            scope.launch { _conversationEvents.emit(ConversationEvent.ConversationsLoaded(account.accountId)) }

            // Update sync state. A conversation the daemon still reports as `syncing=true` has its
            // git repo cloning / is not bootstrapped and has no usable sync connection yet — the
            // app-side load loop finishing does NOT mean that conversation is live. Surface that as
            // Bootstrapping rather than a misleading Complete.
            val endTime = currentTimeMillis()
            lastSyncTimestamps[account.accountId] = endTime
            val stillSyncing = conversations.count { it.mode == Conversation.Mode.Syncing }
            _syncState.value = if (stillSyncing > 0) {
                SyncState.Bootstrapping(
                    accountId = account.accountId,
                    updatedAt = endTime,
                    conversationCount = conversations.size,
                    bootstrappingCount = stillSyncing
                )
            } else {
                SyncState.Complete(
                    accountId = account.accountId,
                    completedAt = endTime,
                    conversationCount = conversations.size
                )
            }

            Log.d(TAG, "Sync loop done for ${account.accountId}: ${conversations.size} conversations " +
                "($stillSyncing still bootstrapping) in ${endTime - startTime}ms")
        } catch (e: Exception) {
            val endTime = currentTimeMillis()
            _syncState.value = SyncState.Error(
                accountId = account.accountId,
                error = e.message ?: "Unknown error",
                failedAt = endTime
            )
            Log.e(TAG, "Sync failed for ${account.accountId}", e)
            throw e
        }
    }

    /**
     * Refresh conversations for a specific account.
     * Reloads conversation list from daemon.
     */
    fun refreshConversations(accountId: String) {
        scope.launch {
            val account = accountService.getAccount(accountId)
            if (account != null) {
                Log.d(TAG, "Refreshing conversations for account: $accountId")
                loadSmartlist(account)
            } else {
                Log.w(TAG, "Cannot refresh conversations: account $accountId not found")
            }
        }
    }

    /**
     * Refresh conversations for all accounts.
     * Useful when network connectivity is restored.
     */
    fun refreshAllConversations() {
        scope.launch {
            val accounts = accountService.accounts.value
            Log.d(TAG, "Refreshing conversations for ${accounts.size} accounts")
            for (account in accounts) {
                loadSmartlist(account)
            }
        }
    }

    /**
     * Get the last sync timestamp for an account.
     * @param accountId Account ID
     * @return Timestamp in milliseconds, or null if never synced
     */
    fun getLastSyncTimestamp(accountId: String): Long? {
        return lastSyncTimestamps[accountId]
    }

    /**
     * Snapshot the swarm-sync health of every conversation on [accountId], for the in-app debug
     * panel. Reads the daemon's current `getConversationInfo` / `getConversationMembers` plus the
     * locally loaded history — there is no daemon signal for per-conversation active-device counts,
     * so `activePeerCount` is the count of non-self members the daemon still lists with a role and
     * `bootstrapping` is `mode == Syncing` (the daemon's own "repo still cloning / not
     * bootstrapped" flag).
     */
    suspend fun snapshotConversationSyncInfo(accountId: String): List<ConversationSyncInfo> {
        val account = accountService.getAccount(accountId) ?: return emptyList()
        return account.getConversations().map { conversation ->
            val convId = conversation.uri.rawRingId
            val members = try {
                daemonBridge.getConversationMembers(accountId, convId)
            } catch (e: Exception) {
                Log.w(TAG, "snapshotConversationSyncInfo: getConversationMembers failed for $convId", e)
                emptyList()
            }
            val nonSelf = members.count { m ->
                val uri = m["uri"]
                uri != null && uri != account.username && !uri.endsWith(account.username)
            }
            val history = conversation.getSortedHistory()
            // The daemon's own commit count, not just what this client has paged in — the panel
            // is there to compare the two sides, and "msgs" meaning "messages I happen to have
            // loaded" made a healthy conversation look half-synced.
            val commitCount = try {
                daemonBridge.countInteractions(accountId, convId)
            } catch (e: Exception) {
                Log.w(TAG, "snapshotConversationSyncInfo: countInteractions failed for $convId", e)
                history.size
            }
            ConversationSyncInfo(
                conversationId = convId,
                uri = conversation.uri.uri,
                mode = conversation.mode,
                requestMode = conversation.requestMode,
                memberCount = members.size,
                activePeerCount = nonSelf,
                messageCount = commitCount,
                loadedMessageCount = history.size,
                lastCommitId = history.lastOrNull { it.messageId != null }?.messageId,
                bootstrapping = conversation.mode == Conversation.Mode.Syncing
            )
        }
    }

    /**
     * Drop the daemon's in-memory history for a conversation. Frees memory only: a swarm's
     * commits are in its git repository and come back on the next load.
     */
    fun clearDaemonCache(accountId: String, conversationId: String) {
        try {
            daemonBridge.clearCache(accountId, conversationId)
        } catch (e: Exception) {
            Log.w(TAG, "clearDaemonCache failed for $conversationId", e)
        }
    }

    /**
     * Total commits the daemon holds for a conversation. See [DaemonBridgeApi.countInteractions]
     * for what the count does and does not include.
     */
    fun countInteractions(accountId: String, conversationId: String): Int =
        try {
            daemonBridge.countInteractions(accountId, conversationId)
        } catch (e: Exception) {
            Log.w(TAG, "countInteractions failed for $conversationId", e)
            0
        }

    // ==================== Profile/Contact Operations ====================

    /**
     * Get loaded contacts for a conversation.
     */
    suspend fun getLoadedContact(
        accountId: String,
        conversation: Conversation?,
        contactIds: Collection<String>
    ): List<ContactViewModel> {
        val account = getAccountWithSmartlist(accountId)
        val contacts = contactIds.map { id ->
            conversation?.findContact(Uri.fromId(id))
                ?: getContactFromCache(account, Uri.fromId(id))
        }
        return contactService.observeContacts(accountId, contacts, false).first()
    }

    // ==================== Search ====================

    /**
     * Get search results for conversations.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getSearchResults(
        query: Flow<String>,
        currentAccount: Flow<Account> = currentAccountFlow.filterNotNull()
    ): Flow<ConversationList> {
        return currentAccount.flatMapLatest { account ->
            query.map { q ->
                val conversations = getConversationsForAccount(account)
                val filtered = if (q.isBlank()) {
                    emptyList()
                } else {
                    val lq = q.lowercase()
                    conversations.filter { conv ->
                        // Simple filter - full implementation would use contactService
                        conv.uri.uri.lowercase().contains(lq)
                    }
                }
                ConversationList(filtered, SearchResult(q, emptyList()), q)
            }
        }
    }

    /**
     * Get full conversation list with optional search.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getFullConversationList(
        currentAccount: Flow<Account>,
        query: Flow<String>,
        withBlocked: Boolean = false
    ): Flow<ConversationList> {
        return currentAccount.flatMapLatest { account ->
            query.map { q ->
                val conversations = getConversationsForAccount(account, withBlocked)
                val filtered = if (q.isBlank()) {
                    conversations
                } else {
                    val lq = q.lowercase()
                    conversations.filter { conv ->
                        conv.uri.uri.lowercase().contains(lq)
                    }
                }
                ConversationList(filtered, SearchResult.EMPTY_RESULT, q)
            }
        }
    }

    /**
     * Get conversation list for the current account.
     */
    fun getConversationList(currentAccount: Flow<Account>): Flow<ConversationList> {
        return currentAccount.map { account ->
            ConversationList(getConversationsForAccount(account))
        }
    }

    // ==================== Call State Handling ====================

    private suspend fun onCallStateChange(call: Call) {
        if (call.daemonId == null && call.confId == null) return

        val newState = call.callStatus
        val incomingCall = newState == CallStatus.RINGING && call.isIncoming
        Log.d(TAG, "onCallStateChange: callId=${call.daemonId} status=$newState isIncoming=${call.isIncoming} incomingCall=$incomingCall")
        val account = accountService.getAccount(call.account) ?: return
        val contact = call.contact
        val conversationUri = call.conversationUri

        val conversation = findConversationForCall(account, conversationUri, contact)

        // Populate call.contact before the notification fires so the notification shows a
        // human-readable name. Resolution priority:
        //   1. conversation's peer contact — already has profile/username from swarm sync
        //   2. 1:1 conversation found by peer URI   — also profile-loaded
        //   3. contact service cache               — may have username from earlier lookup
        //   4. account contact cache               — bare contact, at least has the URI
        if (call.contact == null) {
            call.contact = conversation?.contactOrNull
                ?: account.getByContact(call.peerUri)?.contactOrNull
                ?: contactService.findContactInCache(call.account, call.peerUri)
                ?: account.getContactFromCache(call.peerUri)
        }

        val conference = findOrCreateConference(conversation, call, newState)

        hardwareService.updateAudioState(conference, call, incomingCall, call.hasVideo())

        if ((newState.isRinging || newState == CallStatus.CURRENT) && call.timestamp == 0L) {
            call.timestamp = currentTimeMillis()
        }

        when {
            incomingCall -> {
                conference?.let { notificationService.handleCallNotification(it, false) }
                hardwareService.setPreviewSettings()
            }
            newState == CallStatus.CURRENT || newState == CallStatus.RINGING -> {
                conference?.let { notificationService.handleCallNotification(it, false) }
            }
            newState.isOver -> {
                handleCallEnded(call, conference, conversation, account)
            }
        }
    }

    private suspend fun handleCallEnded(
        call: Call,
        conference: Conference?,
        conversation: Conversation?,
        account: Account
    ) {
        if (conference != null) {
            notificationService.handleCallNotification(conference, true)
        } else {
            notificationService.removeCallNotification()
        }
        hardwareService.closeAudioState()

        val now = currentTimeMillis()
        if (call.timestamp == 0L) call.timestamp = now
        if (call.timestampEnd == 0L) call.timestampEnd = now

        if (conference != null && conference.removeParticipant(call) && conversation != null && !conversation.isSwarm) {
            val callHistory = CallHistory(call)
            historyService.insertInteraction(account.accountId, conversation, callHistory)
            conversation.addCall(callHistory)

            if (call.isIncoming && call.isMissed) {
                notificationService.showMissedCallNotification(call)
            }
        }

        if (conversation != null && conference != null &&
            conference.participants.isEmpty() && conference.hostCall == null) {
            conversation.removeConference(conference)
        }
    }

    /**
     * Detach a finished conference from its conversation.
     *
     * [CallService.onConferenceRemoved] drops the conference from its own map and marks it OVER,
     * but the `Conference` the conversation holds is a different reference and was never taken
     * off it. For an ordinary call that did not show, because `removeConference` also runs when
     * the last *participant call* ends. A hosted group call has no participant call for the host
     * — the host is attached, not a participant — so nothing ever cleared it and
     * `Conversation.currentCall` stayed non-null for the life of the process.
     *
     * That stale conference is read as "this device is in a call". After the group-call guard
     * landed (`5e354d9c`) it had teeth: the chat hid its call buttons while a call was in
     * progress, so once a group call ended the buttons never came back and **no further call
     * could be placed at all, in either direction** (two phones, 2026-12-31).
     */
    private fun onConfStateChange(conference: Conference) {
        Log.d(TAG, "onConfStateChange: ${conference.id} state=${conference.state}")
        if (conference.state?.isOver != true) return
        val account = accountService.getAccount(conference.accountId) ?: return
        // By conversation id when the conference carries one, else by looking for whoever holds
        // it. The id has been null here before, and a conference nobody detaches is read as
        // "this device is in a call" for the life of the process.
        val conversation = conference.conversationId?.let { account.getSwarm(it) }
            ?: account.getConversations().firstOrNull { it.getConference(conference.id) != null }
            ?: return
        conversation.removeConference(conference)
        Log.d(TAG, "onConfStateChange: detached ended conference ${conference.id} from ${conversation.uri.rawRingId}")
    }

    // ==================== Helper Functions ====================

    /**
     * Records one entry of the daemon's member list on [conversation].
     *
     * A member that is already present still gets its role. The usual case is the sender a
     * pending request was seeded with ([seedPendingRequest]), which carries no role: skipping
     * it left a non-admin's freshly accepted group with no peer holding a role, which
     * [Conversation.isEnded] reads as "everyone left", hiding the composer until a restart
     * (two-simulator run, 2026-11-24).
     */
    private fun applyDaemonMember(account: Account, conversation: Conversation, member: Map<String, String>) {
        val memberUri = member["uri"] ?: return
        restoreReadPosition(account, conversation, member)
        val uri = Uri.fromString(memberUri)
        val role = MemberRole.fromString(member["role"] ?: "")
        val existing = conversation.findContact(uri)
        if (existing != null) {
            conversation.addContact(existing, role)
        } else {
            val contact = account.getContactFromCache(uri)
            conversation.addContact(contact, role)
            contactService.restoreProfileFromDisk(account.accountId, contact)
        }
    }

    /**
     * The daemon keeps each member's last displayed message ("lastDisplayed" in the member
     * map) and syncs it across devices; for our own member it is the read position. Without
     * it a restart forgot what had been read, and the list counted read messages as unread
     * again (two-simulator run, 2026-11-18). For a peer it is their "read by" marker, lost on
     * restart until 2026-11-26. libjamiclient restores both on load.
     */
    private fun restoreReadPosition(account: Account, conversation: Conversation, member: Map<String, String>) {
        val lastDisplayed = member["lastDisplayed"]?.takeIf { it.isNotEmpty() } ?: return
        val memberUri = member["uri"] ?: return
        if (!account.isOwn(memberUri)) {
            conversation.restorePeerReadPosition(Uri.fromString(memberUri).host, lastDisplayed)
            return
        }
        conversation.setLastMessageRead(lastDisplayed)
        // Already loaded? Mark it now; later loads are matched in addSwarmElement.
        conversation.getMessage(lastDisplayed)?.read()
    }

    private fun findConversation(account: Account?, uri: Uri): Conversation? {
        if (account == null) return null
        return account.getByUri(uri) ?: account.getByContact(uri)
    }

    private fun findSwarmConversation(account: Account, swarmId: String): Conversation? {
        return account.getSwarm(swarmId)
    }

    private fun findConversationForCall(
        account: Account,
        conversationUri: Uri?,
        contact: Contact?
    ): Conversation? {
        return if (conversationUri == null) {
            if (contact == null) null
            else findConversation(account, contact.uri)
        } else {
            findConversation(account, conversationUri)
        }
    }

    private fun findOrCreateConference(
        conversation: Conversation?,
        call: Call,
        newState: CallStatus
    ): Conference? {
        if (newState == CallStatus.OVER) return null
        if (conversation == null) {
            // No conversation found (e.g. call contact not resolved yet).
            // Still create a transient Conference so the notification can be shown.
            return Conference(call)
        }
        return conversation.getConference(call.confId ?: call.daemonId) ?: run {
            Conference(call).also { conference ->
                conversation.addConference(conference)
            }
        }
    }

    // The account's own contact, not a fresh object: a detached Contact never receives the
    // name, profile or presence the rest of the app writes to the account's.
    private fun getContactFromCache(account: Account, uri: Uri): Contact =
        account.getContactFromCache(uri)

    private fun getConversationsForAccount(account: Account, withBlocked: Boolean = false): List<Conversation> {
        val allConversations = account.getConversations()
        val filtered = if (withBlocked) {
            allConversations.toList()
        } else {
            // Filter out blocked contacts (except in group conversations)
            allConversations.filter { conversation ->
                conversation.isGroup || conversation.contact?.isBlocked != true
            }
        }
        // Sort by last event timestamp descending (most recent first)
        return filtered.sortedByDescending { it.lastEvent?.timestamp ?: 0L }
    }

    // ==================== Daemon Callback Handlers ====================

    /**
     * Return the swarm [Conversation] for [conversationId], building and indexing it in place if it
     * isn't known locally yet.
     *
     * Phases 2-3 gate and order the normal load path, but a restore edge or a missed
     * `conversationReady` can still leave real daemon traffic (a message, a member join, a swarm
     * load, a file event) pointing at an id `getSwarm()` returns null for. Previously every such
     * handler did `?: return` and the traffic was dropped with nothing to rebuild the conversation
     * (the F1/F4 "silent no-op" shape). This self-heals from the daemon's own data instead.
     */
    /**
     * Re-read what this account may do in [conversation] from the daemon.
     *
     * Mirrors libjamiclient `AccountService.refreshConversationPermissions`, and is called from
     * the same three places it is: when a swarm is first indexed, when it becomes ready, and on
     * every member event — a role change (promotion, ban, unban) is exactly what alters the
     * grants, and the daemon sends no permission signal of its own.
     *
     * A null answer means the daemon does not report permissions, which leaves the conversation
     * permissive; see [Conversation.permissionsFlow].
     */
    internal fun refreshConversationPermissions(conversation: Conversation) {
        if (!conversation.isSwarm) return
        conversation.setPermissions(
            try {
                daemonBridge.getConversationPermissions(
                    conversation.accountId, conversation.uri.rawRingId
                )
            } catch (e: Exception) {
                Log.w(TAG, "refreshConversationPermissions failed for ${conversation.uri}", e)
                null
            }
        )
    }

    private suspend fun ensureSwarm(account: Account, conversationId: String): Conversation {
        account.getSwarm(conversationId)?.let { return it }
        Log.w(TAG, "ensureSwarm: rebuilding unknown conversation $conversationId for ${account.accountId}")

        val info = try {
            daemonBridge.getConversationInfo(account.accountId, conversationId)
        } catch (e: Exception) {
            Log.w(TAG, "ensureSwarm: getConversationInfo failed for $conversationId", e)
            emptyMap()
        }
        val isSyncing = info["syncing"] == "true"
        val realMode = Conversation.Mode.fromDaemon(info["mode"])
        val mode = if (isSyncing) Conversation.Mode.Syncing else realMode
        val conversation = account.newSwarm(conversationId, mode)
        conversation.setMode(mode)
        if (isSyncing) conversation.requestMode = realMode
        refreshConversationPermissions(conversation)

        try {
            for (member in daemonBridge.getConversationMembers(account.accountId, conversationId)) {
                applyDaemonMember(account, conversation, member)
            }
        } catch (e: Exception) {
            Log.w(TAG, "ensureSwarm: member load failed for $conversationId", e)
        }

        val title = info["title"]
        if (!title.isNullOrEmpty()) conversation.setProfile(Profile(title, null))

        account.conversationStarted(conversation)
        synchronized(loadCoordLock) { readyConversations.add(readyKey(account.accountId, conversationId)) }
        _conversationEvents.emit(ConversationEvent.ConversationReady(account.accountId, conversationId))
        return conversation
    }

    /**
     * Called when a conversation is ready to use.
     *
     * Mirrors libjamiclient `AccountService.conversationReadyNow`: the mode, profile and members
     * are loaded *before* [Account.conversationStarted], because that call is what links a 1:1
     * swarm to its contact (`contact.setConversationUri`) and drops the contact-keyed placeholder —
     * with no members yet, `conversation.contact` is null and the link silently never happens.
     * Runs on the per-conversation task queue (DaemonCallbacksImpl), so later events for this
     * conversation are applied after it is fully set up.
     */
    internal suspend fun onConversationReady(accountId: String, conversationId: String) {
        Log.d(TAG, "onConversationReady: $conversationId")

        val account = accountService.getAccount(accountId) ?: run {
            Log.w(TAG, "onConversationReady: account not found: $accountId")
            return
        }

        val info = try {
            daemonBridge.getConversationInfo(accountId, conversationId)
        } catch (e: Exception) {
            Log.e(TAG, "onConversationReady: failed to load conversation info", e)
            emptyMap()
        }
        val mode = Conversation.Mode.fromDaemon(info["mode"])

        val existing = account.getSwarm(conversationId)
        val conversation = existing ?: account.newSwarm(conversationId, mode)
        refreshConversationPermissions(conversation)
        // Only pass a mode to conversationStarted() when it actually changes (e.g. Request/Syncing
        // -> OneToOne), as the reference does.
        val newMode = if (existing != null && existing.mode != mode) mode else null

        applyConversationProfile(conversation, info)

        // Members first, so conversation.contact is resolvable when conversationStarted() runs.
        try {
            for (member in daemonBridge.getConversationMembers(accountId, conversationId)) {
                applyDaemonMember(account, conversation, member)
            }
        } catch (e: Exception) {
            Log.e(TAG, "onConversationReady: failed to load members", e)
        }

        account.conversationStarted(conversation, newMode)

        // Prime the last messages so the smartlist preview and lastEvent are populated (reference
        // calls loadMore(conversation, 8)). Fire-and-forget: loadMore() suspends until the
        // SwarmLoaded callback, which is delivered through this same per-conversation queue, so
        // awaiting it here would deadlock.
        if (firstTime(primedPreviews, "$accountId:$conversationId")) {
            scope.launch {
                try {
                    accountService.loadMore(conversation, SMARTLIST_PREVIEW_COUNT)
                } catch (e: Exception) {
                    Log.w(TAG, "onConversationReady: preview prime failed for $conversationId", e)
                }
            }
        }

        synchronized(loadCoordLock) { readyConversations.add(readyKey(accountId, conversationId)) }
        _conversationEvents.emit(ConversationEvent.ConversationReady(accountId, conversationId))
        Log.d(TAG, "onConversationReady: loaded conversation $conversationId")
    }

    /**
     * Called when a conversation is removed.
     */
    internal fun onConversationRemoved(accountId: String, conversationId: String) {
        Log.d(TAG, "onConversationRemoved: $conversationId")

        val account = accountService.getAccount(accountId) ?: run {
            Log.w(TAG, "onConversationRemoved: account not found: $accountId")
            return
        }

        // Remove from swarm conversations
        account.removeSwarm(conversationId)
        forget(primedPreviews, "$accountId:$conversationId")
        forget(readyConversations, readyKey(accountId, conversationId))
        scope.launch {
            _conversationEvents.emit(ConversationEvent.ConversationRemoved(accountId, conversationId))
        }
        Log.d(TAG, "onConversationRemoved: removed conversation $conversationId")
    }

    /**
     * Called when a conversation request is received.
     */
    internal fun onConversationRequestReceived(accountId: String, conversationId: String, metadata: Map<String, String>) {
        Log.d(TAG, "onConversationRequestReceived: $conversationId")

        val account = accountService.getAccount(accountId) ?: run {
            Log.w(TAG, "onConversationRequestReceived: account not found: $accountId")
            return
        }

        // "Block unknown contacts": a request from someone who is not already a contact never
        // reaches the pending list or the conversation list. Dropped rather than declined — the
        // daemon keeps the request, so turning the setting off shows it again (the daemon poll
        // in [getConversationRequests] is filtered by the same predicate), where declining it
        // here would destroy a request the user never got to see.
        if (isRequestFromBlockedUnknown(accountId, metadata["from"])) {
            Log.w(TAG, "onConversationRequestReceived: dropping request from a non-contact " +
                "(block unknown contacts is on): $conversationId")
            return
        }

        seedPendingRequest(account, conversationId, metadata)
        refreshTrustRequestNotification(account)
        scope.launch {
            _conversationEvents.emit(ConversationEvent.ConversationRequestReceived(accountId, conversationId, metadata))
        }
    }

    /**
     * Put a conversation request into the account's pending set, as both the live callback and
     * the startup merge need it.
     */
    private fun seedPendingRequest(account: Account, conversationId: String, metadata: Map<String, String>) {
        val conversation = account.getSwarm(conversationId)
            ?: account.newSwarm(conversationId, Conversation.Mode.Request)
        conversation.setMode(Conversation.Mode.Request)
        // Keep what the daemon said this is an invitation *to*. Mode.Request overwrites it above
        // because a pending request is a local state here, so without this the kind of
        // conversation is only learned on accepting it — and a feed invitation cannot be told
        // apart from a group one. Absent or unparsable metadata leaves it null rather than
        // guessing a mode.
        Conversation.Mode.fromDaemonOrNull(metadata["mode"])?.let { conversation.requestMode = it }

        // Set title/description from metadata if available
        val title = metadata["title"]
        if (!title.isNullOrEmpty()) {
            conversation.setProfile(Profile(title, null))
        }

        // Associate the sender as the conversation contact so the pending list can show their name.
        // Without this, conversation.contact is null and PendingRequestsViewModel filters out the item.
        val fromId = metadata["from"]
        if (!fromId.isNullOrEmpty()) {
            val senderUri = Uri.fromId(fromId)
            val contact = account.getContactFromCache(senderUri)
            if (conversation.findContact(senderUri) == null) {
                conversation.addContact(contact)
            }
        }

        account.addPendingConversation(conversation)
    }

    /**
     * Merge the requests the daemon is already holding into the account's pending set during a
     * smartlist load, then notify for any that are new.
     *
     * `onConversationRequestReceived` only fires for a request that arrives while the app is
     * running, and it was the sole producer of both the pending set and the request
     * notification. A request that landed while the app was stopped therefore notified nobody:
     * the Pixel 7a held B's invitation of 2026-11-17 13:40:13 in `convRequests` and stayed
     * silent across restarts, visible only to whoever opened the requests screen — the two
     * request screens poll the daemon themselves, which is why it showed there and nowhere
     * else. The same poll now feeds the model, so the notification no longer depends on the
     * app having been awake at the right moment. Filtered by [getConversationRequests], so
     * "block unknown contacts" still withholds a stranger's request.
     */
    private fun mergeDaemonConversationRequests(account: Account) {
        val requests = getConversationRequests(account.accountId)
        for (request in requests) {
            val conversationId = request["id"] ?: request["conversationId"] ?: continue
            seedPendingRequest(account, conversationId, request)
        }
        Log.d(TAG, "mergeDaemonConversationRequests: ${requests.size} held by the daemon " +
            "for ${account.accountId}")
        refreshTrustRequestNotification(account)
    }

    /**
     * Conversation requests the daemon is holding for [accountId], with requests from unknown
     * senders removed while the "block unknown contacts" privacy setting is on.
     *
     * The pending-request screens poll the daemon as well as reading the in-memory pending map,
     * to catch requests that arrived before the app started. Both of them go through here, so
     * the setting survives a restart: filtering only [onConversationRequestReceived] would hide
     * a stranger's request until the next launch and then show it.
     */
    fun getConversationRequests(accountId: String): List<Map<String, String>> {
        val requests = accountService.getConversationRequests(accountId)
        if (!settingsRepository.privacySettings.value.blockUnknownContacts) return requests
        return requests.filterNot { isRequestFromBlockedUnknown(accountId, it["from"]) }
    }

    /**
     * Whether a request from [fromId] must be withheld under the "block unknown contacts"
     * setting. A request with no sender is withheld too when the setting is on: there is no
     * way to establish that it came from a contact.
     */
    private fun isRequestFromBlockedUnknown(accountId: String, fromId: String?): Boolean {
        if (!settingsRepository.privacySettings.value.blockUnknownContacts) return false
        val senderUri = fromId?.takeIf { it.isNotEmpty() }?.let { Uri.fromId(it) } ?: return true
        return !daemonBridge.isConfirmedContact(accountId, senderUri)
    }

    /**
     * Called when a conversation request is declined.
     */
    internal fun onConversationRequestDeclined(accountId: String, conversationId: String) {
        Log.d(TAG, "onConversationRequestDeclined: $conversationId")

        val account = accountService.getAccount(accountId) ?: return
        account.removePendingConversation(Uri(Uri.SWARM_SCHEME, conversationId))
        refreshTrustRequestNotification(account)
    }

    /**
     * Called when a conversation member event occurs.
     *
     * Mirrors libjamiclient `conversationMemberEventNow`: the daemon's event code
     * (Add=0, Join=1, Remove=2, Block=3, Unblock=4) sets the member's role, and Remove/Block go
     * through [Conversation.removeContact] instead of leaving the member listed as before.
     */
    internal fun onConversationMemberEvent(accountId: String, conversationId: String, memberId: String, event: Int) {
        Log.d(TAG, "onConversationMemberEvent: $conversationId member=$memberId event=$event")

        val account = accountService.getAccount(accountId) ?: return

        scope.launch {
            // Self-heal: a member event (e.g. the peer's join into a just-created 1:1 swarm) can
            // arrive before we've indexed the conversation — build it instead of dropping the event.
            val conversation = ensureSwarm(account, conversationId)
            val uri = Uri.fromString(memberId)
            val contact = conversation.findContact(uri) ?: account.getContactFromCache(uri)
            when (event) {
                MEMBER_EVENT_ADD -> conversation.addContact(contact, MemberRole.INVITED)
                MEMBER_EVENT_JOIN, MEMBER_EVENT_UNBLOCK -> conversation.addContact(contact, MemberRole.MEMBER)
                MEMBER_EVENT_REMOVE -> conversation.removeContact(contact, MemberRole.LEFT)
                MEMBER_EVENT_BLOCK -> conversation.removeContact(contact, MemberRole.BLOCKED)
                else -> Log.w(TAG, "onConversationMemberEvent: unknown event $event")
            }
            refreshConversationPermissions(conversation)
            _conversationEvents.emit(ConversationEvent.MemberEvent(accountId, conversationId, memberId, event))
        }
    }

    /**
     * Called when a message is received.
     * Adds the message to the conversation model before emitting the event so that
     * any handler calling loadMessagesFromHistory() sees the updated history.
     */
    internal suspend fun onMessageReceived(accountId: String, conversationId: String, message: net.jami.model.SwarmMessage) {
        Log.d(TAG, "onMessageReceived: $conversationId msgId=${message.id}")
        val account = accountService.getAccount(accountId)
        // Self-heal: rebuild the conversation if the daemon delivered a message for an id we
        // haven't indexed yet, instead of dropping it.
        val conversation = account?.let { ensureSwarm(it, conversationId) }
        var isIncoming = false
        if (account != null && conversation != null) {
            val interaction = swarmMessageToInteraction(account, conversation, message)
            conversation.addSwarmElement(interaction, true)
            isIncoming = interaction.isIncoming
            // A new swarm file message arrives as FILE_AVAILABLE; the daemon sends no transfer
            // event until a download starts, so auto-accept here (libjamiclient routes new
            // DataTransfers through handleDataTransferEvent for the same reason).
            if (interaction is DataTransfer) autoAcceptIfAllowed(conversation, interaction)
            // An incoming message landing in the open chat is marked read by addSwarmElement();
            // tell the daemon too, so the peer gets the read receipt and our other devices see it
            // as read (libjamiclient parseNewMessage). Opening the chat covers the earlier ones.
            val messageId = interaction.messageId
            if (isIncoming && interaction.isRead && messageId != null) {
                accountService.setMessageDisplayed(accountId, conversation.uri, messageId)
            }
        }
        _conversationEvents.emit(ConversationEvent.MessageReceived(accountId, conversationId, message))

        // Here rather than in each platform's service, so muting holds everywhere. It was only
        // ever shown in the conversation list and silenced nothing. Nor for the chat the user is
        // looking at, as in the reference client.
        if (isIncoming && conversation?.isVisible == false &&
            !settingsRepository.isConversationMuted(conversationId)
        ) {
            notificationService.showTextNotification(conversation)
        }
    }

    /**
     * Download an incoming file right away when it is waiting for us and within the configured
     * auto-accept size (mirrors libjamiclient ConversationFacade.handleDataTransferEvent).
     */
    private fun autoAcceptIfAllowed(conversation: Conversation, transfer: DataTransfer) {
        if (!transfer.isIncoming) return
        val status = transfer.transferStatus
        if (status != Interaction.TransferStatus.FILE_AVAILABLE &&
            status != Interaction.TransferStatus.TRANSFER_AWAITING_HOST) return
        val messageId = transfer.messageId ?: return
        val fileId = transfer.fileId?.takeIf { it.isNotEmpty() } ?: return
        if (!autoDownloadAllowedOnCurrentNetwork()) return
        val maxSize = settingsRepository.fileTransferSettings.value.maxAutoAcceptSize
        if (transfer.canAutoAccept(maxSize.toInt())) {
            acceptFileTransfer(conversation, messageId, fileId)
        }
    }

    /**
     * Whether an incoming file may be downloaded unattended over the link that is up now.
     *
     * The `autoDownloadWifi` / `autoDownloadMobile` toggles were stored and shown in Settings
     * but consulted nowhere: the auto-accept decision looked only at the size limit, so a file
     * downloaded itself on mobile data however the user had set them (B13 in
     * `doc/manual-test-plan-2026-09-10.md`). An unmetered link is governed by `autoDownloadWifi`,
     * a metered one (cellular, or a phone hotspot) by `autoDownloadMobile`.
     *
     * Checked at every auto-accept site. Manual downloads never come through here — asking for
     * a file explicitly is the user overriding this setting, not violating it.
     */
    private fun autoDownloadAllowedOnCurrentNetwork(): Boolean {
        val settings = settingsRepository.fileTransferSettings.value
        val metered = hardwareService.isMeteredNetwork()
        val allowed = if (metered) settings.autoDownloadMobile else settings.autoDownloadWifi
        if (!allowed) {
            Log.d(TAG, "auto-download disabled for this network type (metered=$metered)")
        }
        return allowed
    }

    /**
     * Called when a message is updated.
     */
    internal fun onMessageUpdated(accountId: String, conversationId: String, message: net.jami.model.SwarmMessage) {
        Log.d(TAG, "onMessageUpdated: $conversationId msgId=${message.id}")
        scope.launch {
            // Apply the edit/deletion to the model too (libjamiclient swarmMessageUpdatedNow), so
            // list previews and a re-opened chat don't keep the pre-edit text.
            val account = accountService.getAccount(accountId)
            val conversation = account?.getSwarm(conversationId)
            if (account != null && conversation != null) {
                try {
                    conversation.updateSwarmMessage(swarmMessageToInteraction(account, conversation, message))
                } catch (e: Exception) {
                    Log.w(TAG, "onMessageUpdated: failed to apply ${message.id}", e)
                }
            }
            _conversationEvents.emit(ConversationEvent.MessageUpdated(accountId, conversationId, message))
        }
    }

    /**
     * Called when messages are found from search.
     * Delegates task resolution to AccountService, then emits the conversation event.
     */
    internal fun onMessagesFound(messageId: Long, accountId: String, conversationId: String, messages: List<Map<String, String>>) {
        Log.d(TAG, "onMessagesFound: id=$messageId $conversationId found=${messages.size}")
        accountService.onMessagesFound(messageId, accountId, conversationId, messages)
        scope.launch {
            _conversationEvents.emit(ConversationEvent.MessagesFound(accountId, conversationId, messages))
        }
    }

    /**
     * Called when swarm messages are loaded.
     * Populating the model first ensures loadMessagesFromHistory() in the ViewModel sees
     * a non-empty getSortedHistory() when it runs in response to this event.
     */
    internal suspend fun onSwarmLoaded(
        id: Long,
        accountId: String,
        conversationId: String,
        messages: List<net.jami.model.SwarmMessage>,
        permissions: List<String>? = null,
    ) {
        Log.d(TAG, "onSwarmLoaded: $conversationId messages=${messages.size} permissions=$permissions")

        val account = accountService.getAccount(accountId)
        // Self-heal: a swarm-load result for an unknown id means we missed the conversation on the
        // normal path — rebuild it rather than discarding the loaded history.
        val conversation = account?.let { ensureSwarm(it, conversationId) }

        if (account != null && conversation != null) {
            // The daemon states the grants with the history, so take them from here rather than
            // asking again. Only when it actually said something: null is "not reported", and
            // overwriting a known set with it would silently widen the conversation.
            if (permissions != null) conversation.setPermissions(permissions)
            for (message in messages) {
                try {
                    val interaction = swarmMessageToInteraction(account, conversation, message)
                    conversation.addSwarmElement(interaction, false)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse message ${message.id}: ${e.message}")
                }
            }
        }
        _conversationEvents.emit(ConversationEvent.SwarmLoaded(accountId, conversationId, messages))
    }

    /**
     * Converts a SwarmMessage from the daemon into an Interaction suitable for the conversation model.
     * Mirrors Android's AccountService.getInteractionFromSwarmMessage().
     *
     * Field mappings:
     * - message.id → interaction.messageId (via setSwarmInfo)
     * - message.linearizedParent → interaction.parentId (via setSwarmInfo)
     * - message.body["author"] → interaction.author
     * - message.timestamp * 1000 → interaction.timestamp (daemon: seconds, model: ms)
     * - message.body["body"] → interaction.body (text content)
     * - message.status → interaction.statusMap
     */
    private fun swarmMessageToInteraction(account: Account, conversation: Conversation, message: SwarmMessage): Interaction {
        val author = message.author
        // Daemon sends timestamp in seconds; multiply to get milliseconds.
        // For real-time callbacks the daemon may omit the timestamp field (returns 0),
        // so fall back to the current time so the conversation list always shows a time.
        val timestamp = if (message.timestamp > 0L) message.timestamp * 1000L else currentTimeMillis()
        val authorUri = Uri.fromString(author)
        val contact = conversation.findContact(authorUri) ?: account.getContactFromCache(authorUri)

        // The daemon sometimes puts the message type in body["type"] instead of the top-level
        // type field, so compute an effective type that falls back to the body entry.
        // Mirrors the detection logic used in letsJam/ConversationRepositoryImpl.kt.
        val bodyType = message.body["type"] ?: ""
        val effectiveType = message.type.ifEmpty { bodyType }
        val isFileMessage = effectiveType == "application/data-transfer+json"
            || bodyType == "application/data-transfer+json"
            || message.body.containsKey("fileId")
            || message.body.containsKey("tid")

        val interaction: Interaction = when {
            // Like libjamiclient getInteraction: the event is about the *invited* / *affected*
            // member, not the commit author (e.g. the admin who added someone). "initial" is only
            // shown in 1:1 conversations; in groups it is not a user-visible event.
            effectiveType == "initial" -> {
                val invited = message.body["invited"]?.ifEmpty { null }
                if (conversation.mode == Conversation.Mode.OneToOne && invited != null) {
                    val invitedUri = Uri.fromString(invited)
                    val invitedContact = conversation.findContact(invitedUri) ?: account.getContactFromCache(invitedUri)
                    ContactEvent(account.accountId, invitedContact, timestamp).setEvent(ContactEvent.Event.INVITED)
                } else {
                    Interaction(account.accountId).also { it.timestamp = timestamp }
                }
            }
            effectiveType == "member" -> {
                val action = message.body["action"] ?: ""
                val memberUri = message.body["uri"]?.ifEmpty { null }?.let { Uri.fromString(it) }
                val member = memberUri?.let { conversation.findContact(it) ?: account.getContactFromCache(it) } ?: contact
                // The commit's timestamp, not the contact's: see ContactEvent's three-argument
                // constructor. Dating these from the contact put a "Today" separator at the top
                // of every conversation.
                ContactEvent(account.accountId, member, timestamp).setEvent(ContactEvent.Event.fromConversationAction(action))
            }
            effectiveType == "text/plain" || effectiveType == "application/edited-message" ->
                TextMessage(
                    author = author.ifEmpty { null },
                    account = account.accountId,
                    timestamp = timestamp,
                    conversation = conversation,
                    message = message.textContent,
                    isIncoming = !contact.isUser,
                    replyToId = message.replyTo.ifEmpty { null }
                )
            isFileMessage -> {
                try {
                    val fileName = message.body["displayName"]?.ifEmpty { null }
                        ?: message.body["name"]?.ifEmpty { null }
                        ?: message.body["fileId"]
                        ?: message.body["tid"]
                        ?: ""
                    // fileId may be stored under "fileId" or "tid" (different daemon versions)
                    val fileId = message.body["fileId"]?.ifEmpty { null }
                        ?: message.body["tid"]?.let { "${message.id}_$it" }
                    val totalSizeFromMsg = message.body["totalSize"]?.toLongOrNull() ?: 0L
                    // Query daemon for current transfer progress and path; guard against JNI errors
                    val info = fileId?.let {
                        try {
                            daemonBridge.fileTransferInfo(account.accountId, conversation.uri.rawRingId, it)
                        } catch (e: Exception) {
                            Log.w(TAG, "fileTransferInfo failed for $it: ${e.message}")
                            null
                        }
                    }
                    val totalSize = if (info != null && info.totalSize > 0L) info.totalSize else totalSizeFromMsg
                    val bytesProgress = info?.bytesProgress ?: 0L
                    val filePath = info?.path
                    val isComplete = filePath != null
                        && deviceRuntimeService.fileExists(filePath)
                        && totalSize > 0L && bytesProgress >= totalSize
                    DataTransfer(
                        fileId = fileId,
                        accountId = account.accountId,
                        peerUri = author,
                        displayName = fileName,
                        isOutgoing = contact.isUser,
                        timestamp = timestamp,
                        totalSize = totalSize,
                        bytesProgress = bytesProgress
                    ).apply {
                        destinationPath = filePath
                        transferStatus = when {
                            isComplete -> Interaction.TransferStatus.TRANSFER_FINISHED
                            fileId.isNullOrEmpty() -> Interaction.TransferStatus.FILE_REMOVED
                            else -> Interaction.TransferStatus.FILE_AVAILABLE
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing data-transfer message ${message.id}", e)
                    // Return a base INVALID interaction so this message is silently skipped
                    Interaction(account.accountId).also { it.timestamp = timestamp }
                }
            }
            // The announcement of a collaborative document. No content: the document lives in
            // its own repository. Without an id there is nothing to open, so it is not shown.
            effectiveType == CollaborativeDocument.COMMIT_TYPE -> {
                val documentId = message.body["uri"]
                if (documentId.isNullOrEmpty()) {
                    Interaction(account.accountId).also { it.timestamp = timestamp }
                } else {
                    CollabDocument(
                        author = author.ifEmpty { null },
                        account = account.accountId,
                        timestamp = timestamp,
                        conversation = conversation,
                        documentId = documentId,
                        name = message.body["displayName"].orEmpty(),
                        mimeType = message.body["mimeType"]?.ifEmpty { null } ?: CollaborativeDocument.MIME_RICH_TEXT,
                        isIncoming = !contact.isUser,
                    )
                }
            }
            effectiveType == "application/call-history+json" -> CallHistory(
                daemonId = null,
                account = account.accountId,
                contactNumber = author.ifEmpty { null },
                direction = if (contact.isUser) Call.Direction.OUTGOING else Call.Direction.INCOMING,
                timestamp = timestamp
            ).apply {
                // Duration from daemon is in milliseconds; non-zero means the call was answered.
                message.body["duration"]?.toLongOrNull()?.let { duration = it }
                message.body["confId"]?.let { confId = it }
                message.body["device"]?.let { hostDevice = it }
                message.body["uri"]?.let { hostUri = it }
            }
            else -> Interaction(account.accountId).also { it.timestamp = timestamp }
        }

        // ContactEvents already carry the member they are about; everything else is the author's.
        if (interaction !is ContactEvent) interaction.contact = contact
        interaction.account = account.accountId
        interaction.reactToId = message.body["react-to"]?.ifEmpty { null }
        // Any message type may reply to another (libjamiclient AccountService sets it on all of them).
        if (interaction.replyToId == null) interaction.replyToId = message.replyTo.ifEmpty { null }
        // `body["edit"]` points at the *target* message id on the separate
        // "application/edited-message" event, not at whether this message itself was edited.
        // The actual per-message edit history lives in `message.editions` (mirrors the live
        // MessageUpdated-event fix in ChatViewModel.updateMessage()) — without this, messages
        // loaded from history/resync always report isEdited = false even when edited.
        interaction.edit = message.body["edit"]?.ifEmpty { null }
            ?: message.id.takeIf { message.editions.isNotEmpty() }
        interaction.setSwarmInfo(conversation.uri.rawRingId, message.id, message.linearizedParent.ifEmpty { null })
        // Previous versions of an edited message (libjamiclient getInteractionFromSwarmMessage
        // addEdits) — shown by the "Message history" action.
        if (message.editions.isNotEmpty()) {
            interaction.addEdits(message.editions.mapNotNull { edition ->
                val editBody = edition["body"] ?: return@mapNotNull null
                Interaction(account.accountId).apply {
                    body = editBody
                    this.timestamp = (edition["timestamp"]?.toLongOrNull() ?: 0L) * 1000L
                }
            })
        }
        interaction.statusMap = message.status.mapValues { Interaction.MessageStates.fromInt(it.value) }

        // Populate reactions from the history snapshot provided by the daemon. Prefer the full
        // entries: they carry each reaction's message id, needed to remove one later.
        if (message.reactionEntries.isNotEmpty()) {
            val reactionInteractions = message.reactionEntries.mapNotNull { entry ->
                val emoji = entry["body"]?.ifEmpty { null } ?: return@mapNotNull null
                val authorUri = net.jami.model.Uri.fromString(entry["author"] ?: "")
                val reactionContact = conversation.findContact(authorUri)
                    ?: account.getContactFromCache(authorUri)
                Interaction().apply {
                    body = emoji
                    this.contact = reactionContact
                    isIncoming = !reactionContact.isUser
                    entry["id"]?.ifEmpty { null }?.let { setSwarmInfo(conversation.uri.rawRingId, it, null) }
                }
            }
            interaction.addReactions(reactionInteractions)
        } else if (message.reactions.isNotEmpty()) {
            val reactionInteractions = message.reactions.flatMap { (emoji, authors) ->
                authors.mapNotNull { authorUri ->
                    val reactionContact = conversation.findContact(net.jami.model.Uri.fromString(authorUri))
                        ?: account.getContactFromCache(net.jami.model.Uri.fromString(authorUri))
                    Interaction().apply {
                        body = emoji
                        this.contact = reactionContact
                        isIncoming = !reactionContact.isUser
                    }
                }
            }
            interaction.addReactions(reactionInteractions)
        }

        return interaction
    }

    /**
     * Apply a swarm's stored profile — title, photo and description — from the daemon's
     * `conversationInfos` map.
     *
     * Both places that read that map used to take the title alone and pass `null` for the avatar,
     * so a group or feed photo existed only in memory, put there by a live
     * ConversationProfileUpdated callback, and was gone at the next launch. The map has carried
     * all three fields the whole time. A conversation with a photo but no title also got no
     * profile at all, because the guard tested the title only.
     */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    private fun applyConversationProfile(conversation: Conversation, info: Map<String, String>) {
        val title = info["title"]
        val description = info["description"]?.ifEmpty { null }
        val avatar = info["avatar"]?.ifEmpty { null }?.let {
            try {
                kotlin.io.encoding.Base64.decode(it)
            } catch (e: Exception) {
                Log.w(TAG, "applyConversationProfile: undecodable avatar on ${conversation.uri.rawRingId}", e)
                null
            }
        }
        if (title.isNullOrEmpty() && avatar == null && description == null) return
        conversation.setProfile(Profile(title, avatar, description))
    }

    /**
     * Called when conversation profile is updated.
     */
    internal fun onConversationProfileUpdated(accountId: String, conversationId: String, profile: Map<String, String>) {
        Log.d(TAG, "onConversationProfileUpdated: $conversationId")

        val account = accountService.getAccount(accountId) ?: return
        val conversation = account.getSwarm(conversationId) ?: return

        val title = profile["title"] ?: ""
        val description = profile["description"]
        // Only the changed fields are guaranteed to be present in the update map — decode a new
        // avatar when sent, otherwise keep the one already cached rather than wiping it to null.
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        val avatar = profile["avatar"]?.let {
            try {
                kotlin.io.encoding.Base64.decode(it)
            } catch (e: Exception) {
                null
            }
        } ?: conversation.profileFlow.value.avatar
        conversation.setProfile(Profile(title, avatar, description))
        scope.launch {
            _conversationEvents.emit(ConversationEvent.ConversationProfileUpdated(accountId, conversationId))
        }
    }

    /**
     * Update a swarm group's display title (admin only, enforced at the daemon layer).
     */
    fun updateConversationTitle(accountId: String, conversationId: String, title: String) {
        daemonBridge.updateConversationInfo(accountId, conversationId, mapOf("title" to title))
    }

    /**
     * Update a swarm group's avatar (admin only, enforced at the daemon layer).
     *
     * @param avatarBytes Raw image bytes, or null to clear the avatar.
     */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    fun updateConversationAvatar(accountId: String, conversationId: String, avatarBytes: ByteArray?) {
        val base64 = avatarBytes?.let { kotlin.io.encoding.Base64.encode(it) } ?: ""
        daemonBridge.updateConversationInfo(accountId, conversationId, mapOf("avatar" to base64))
    }

    /**
     * Called when conversation preferences are updated.
     */
    internal fun onConversationPreferencesUpdated(accountId: String, conversationId: String, preferences: Map<String, String>) {
        Log.d(TAG, "onConversationPreferencesUpdated: $conversationId")

        preferencesService.setConversationPreferences(accountId, Uri(Uri.SWARM_SCHEME, conversationId), preferences)
    }

    /**
     * Called when a reaction is added to a message.
     */
    internal fun onReactionAdded(accountId: String, conversationId: String, messageId: String, reaction: Map<String, String>) {
        Log.d(TAG, "onReactionAdded: $conversationId msgId=$messageId")
        val account = accountService.getAccount(accountId)
        val conversation = account?.getSwarm(conversationId)
        if (account != null && conversation != null) {
            val authorUri = reaction["author"] ?: ""
            val contact = if (authorUri.isEmpty()) account.getContactFromCache(net.jami.model.Uri.fromString(accountId))
                          else conversation.findContact(net.jami.model.Uri.fromString(authorUri))
                              ?: account.getContactFromCache(net.jami.model.Uri.fromString(authorUri))
            val reactionInteraction = Interaction().apply {
                body = reaction["body"] ?: ""
                this.contact = contact
                isIncoming = !contact.isUser
                reaction["id"]?.ifEmpty { null }?.let { setSwarmInfo(conversationId, it, null) }
            }
            conversation.addReaction(reactionInteraction, messageId)
        }
        scope.launch {
            _conversationEvents.emit(ConversationEvent.ReactionAdded(accountId, conversationId, messageId, reaction))
        }
    }

    /**
     * Called when a reaction is removed from a message.
     */
    internal fun onReactionRemoved(accountId: String, conversationId: String, messageId: String, reactionId: String) {
        Log.d(TAG, "onReactionRemoved: $conversationId msgId=$messageId reactionId=$reactionId")
        accountService.getAccount(accountId)?.getSwarm(conversationId)?.removeReaction(messageId, reactionId)
        scope.launch {
            _conversationEvents.emit(ConversationEvent.ReactionRemoved(accountId, conversationId, messageId, reactionId))
        }
    }

    /**
     * The daemon failed an operation on a conversation (swarm fetch/merge error, permission
     * denied on a member change, corrupt repository). The daemon keeps running, so the only
     * remedy is to tell the user their conversation is out of sync.
     *
     * Error codes come from the daemon's `ConversationError`; the message is daemon-authored
     * English, so it is logged and carried on the event for the UI to decide how to show it.
     */
    internal fun onConversationError(accountId: String, conversationId: String, code: Long, message: String) {
        Log.w(TAG, "onConversationError: $conversationId code=$code: $message")
        scope.launch {
            _conversationEvents.emit(
                ConversationEvent.ConversationError(accountId, conversationId, code, message)
            )
        }
    }

    /**
     * Called when active calls in a conversation change.
     */
    internal fun onActiveCallsChanged(accountId: String, conversationId: String, activeCalls: List<Map<String, String>>) {
        // The device of each announced call, not just how many there are. A join dials the
        // device the swarm names as hosting, so a stale entry sends it to the wrong phone —
        // a device that hosted earlier and is no longer in the call, which can be *this* one.
        // Without the ids in the log that is invisible: the count looks perfectly normal.
        Log.d(TAG, "onActiveCallsChanged: $conversationId calls=${activeCalls.size} " +
            activeCalls.joinToString(prefix = "[", postfix = "]") {
                "conf=${it["id"]} uri=${it["uri"]} device=${it["device"]}"
            })

        val account = accountService.getAccount(accountId) ?: return
        val conversation = account.getSwarm(conversationId) ?: return

        val calls = activeCalls.map { Conversation.ActiveCall(it) }
        conversation.setActiveCalls(calls)

        updateGroupCallNotification(conversation, conversationId, calls)

        scope.launch {
            _conversationEvents.emit(ConversationEvent.ActiveCallsChanged(accountId, conversationId, calls))
        }
    }

    /**
     * Tell a potential joiner that a group call is running -- or stop telling them.
     *
     * **A group call does not ring.** The daemon announces it on the conversation and nothing
     * else happens, so this notification is the only thing that can reach a peer whose app is in
     * the background. `showGroupCallNotification` has existed as long as the notification service
     * and had **no caller anywhere in production** -- the only references were in its own test --
     * so that peer was never told at all. Reported from the device on 2027-01-01 while the hex-id
     * title was being fixed (A10): the owner noticed the only notification they ever saw arrived
     * *after* they had already tapped to join, which is the ongoing-call notification for their
     * own call and correct in itself.
     *
     * This is the right place for it because it is where the peer learns a call exists at all --
     * `onActiveCallsChanged` is what raises the running-call banner on their conversation row, and
     * it is proven to fire on the joiner's phone.
     *
     * Deliberately **not** shown:
     * - **while the chat is on screen.** [Conversation.isVisible], the same gate the message
     *   notification uses: somebody reading the conversation can already see the banner, and
     *   asked for explicitly on 2027-01-01. [onConversationVisible] clears one that is already up.
     * - **when we are in the call ourselves.** The ongoing-call notification covers that, and
     *   otherwise both would stand at once. This also means joining *removes* the prompt.
     * - **for a 1:1**, where the daemon rings the peer properly and a prompt would be wrong.
     * - **when the conversation is muted**, mirroring the message path.
     */
    private fun updateGroupCallNotification(
        conversation: Conversation,
        conversationId: String,
        calls: List<Conversation.ActiveCall>,
    ) {
        if (!conversation.isGroup) return

        // A group call's peer uri *is* the swarm uri, so this is how our own call in this
        // conversation is recognised (the same fact that produced the hex title in A10).
        val weAreInIt = callService.getActiveCalls().any { it.peerUri.rawRingId == conversationId }

        val show = calls.isNotEmpty() &&
            !weAreInIt &&
            !conversation.isVisible &&
            !settingsRepository.isConversationMuted(conversationId)

        notificationService.showGroupCallNotification(conversation, remove = !show)
    }

    /**
     * The chat came on screen: take down a group-call prompt if one is standing.
     *
     * Suppressing at show time is not enough on its own, because nothing re-fires when the user
     * opens the conversation by some other route than the notification. This cannot ride along in
     * [readMessages], which returns early when there is nothing unread -- the common case for a
     * group whose call you are being invited to join.
     */
    fun onConversationVisible(conversation: Conversation) {
        if (conversation.isGroup) notificationService.showGroupCallNotification(conversation, remove = true)
    }

    /**
     * Called when account message status changes.
     */
    internal fun onAccountMessageStatusChanged(accountId: String, conversationId: String, messageId: String, contactId: String, status: Int) {
        Log.d(TAG, "onAccountMessageStatusChanged: $messageId status=$status")
        scope.launch {
            // Record the per-peer status in the model (libjamiclient accountMessageStatusChanged).
            accountService.getAccount(accountId)?.getSwarm(conversationId)?.updateSwarmInteraction(
                messageId, Uri.fromString(contactId), Interaction.MessageStates.fromInt(status)
            )
            _conversationEvents.emit(ConversationEvent.MessageStatusChanged(accountId, conversationId, messageId, contactId, status))
        }
    }

    /**
     * Called when composing status changes.
     */
    internal fun onComposingStatusChanged(accountId: String, conversationId: String, contactUri: String, status: Int) {
        Log.d(TAG, "onComposingStatusChanged: $contactUri status=$status")
        accountService.getAccount(accountId)?.getSwarm(conversationId)?.let { conversation ->
            conversation.findContact(Uri.fromString(contactUri))?.let { contact ->
                conversation.composingStatusChanged(contact, Conversation.ComposingStatus.fromBoolean(status == 1))
            }
        }
        scope.launch {
            _conversationEvents.emit(ConversationEvent.ComposingStatusChanged(accountId, conversationId, contactUri, status))
        }
    }

    /**
     * Called when a data transfer event occurs.
     */
    internal fun onDataTransferEvent(accountId: String, conversationId: String, interactionId: String, fileId: String, eventCode: Int) {
        Log.d(TAG, "onDataTransferEvent: $fileId event=$eventCode")

        scope.launch {
            // Update the transfer status in the conversation model
            val account = accountService.getAccount(accountId)
            // Self-heal: rebuild the conversation if a file event arrives for an unknown id.
            val conversation = account?.let { ensureSwarm(it, conversationId) }
            if (conversation != null) {
                // If the stored interaction is a plain Interaction (not DataTransfer), promote it.
                val transfer: DataTransfer? = when (val msg = conversation.getMessage(interactionId)) {
                    is DataTransfer -> msg
                    is Interaction -> DataTransfer(msg).also { conversation.updateInteraction(it) }
                    else -> null
                }

                // Raw libjami DataTransferEventCode (invalid=0, created=1, … ongoing=5,
                // finished=6, …) — same mapping as libjamiclient's TransferStatus.fromIntFile.
                val newStatus = Interaction.TransferStatus.fromIntFile(eventCode)
                    .takeIf { it != Interaction.TransferStatus.INVALID }

                if (transfer != null && newStatus != null && !transfer.canTransitionTo(newStatus)) {
                    // Transition guard (libjamiclient dataTransferEvent): ignore late/duplicate
                    // events that would regress a finished/failed/removed transfer.
                    Log.d(TAG, "onDataTransferEvent: ignoring ${transfer.transferStatus} -> $newStatus for $fileId")
                    return@launch
                }

                if (transfer != null && newStatus != null) {
                    transfer.transferStatus = newStatus
                    // Ensure fileId is always stored so the UI download button works
                    if (transfer.fileId.isNullOrEmpty()) {
                        transfer.fileId = fileId
                    }
                    // Update size/progress/path from daemon
                    val info = accountService.fileTransferInfo(accountId, conversationId, fileId)
                    if (info != null) {
                        transfer.totalSize = info.totalSize
                        transfer.bytesProgress = info.bytesProgress
                        if (newStatus == Interaction.TransferStatus.TRANSFER_FINISHED) {
                            transfer.destinationPath = info.path
                        }
                    }
                    // Auto-accept incoming file if within the configured size limit
                    if ((newStatus == Interaction.TransferStatus.TRANSFER_AWAITING_HOST ||
                         newStatus == Interaction.TransferStatus.FILE_AVAILABLE) &&
                        transfer.isIncoming) {
                        val maxSize = settingsRepository.fileTransferSettings.value.maxAutoAcceptSize
                        if (autoDownloadAllowedOnCurrentNetwork() && transfer.canAutoAccept(maxSize.toInt())) {
                            acceptFileTransfer(conversation, interactionId, fileId)
                        }
                    }
                    conversation.updateInteraction(transfer)

                    // The daemon sends no progress events while a transfer runs, so poll it like
                    // libjamiclient's DataTransferRefreshTask; stop once it is no longer ongoing.
                    val refreshKey = "$accountId:$conversationId:$fileId"
                    if (newStatus == Interaction.TransferStatus.TRANSFER_ONGOING) {
                        startProgressRefresh(refreshKey, accountId, conversationId, transfer.messageId ?: interactionId, fileId, transfer)
                    } else {
                        synchronized(loadCoordLock) { progressRefreshJobs.remove(refreshKey) }?.cancel()
                    }
                } else if (transfer == null && newStatus == Interaction.TransferStatus.TRANSFER_AWAITING_HOST) {
                    // Race condition: message not yet in conversation model but daemon already
                    // signalled AWAITING_HOST. Attempt auto-accept using size from fileTransferInfo.
                    val info = accountService.fileTransferInfo(accountId, conversationId, fileId)
                    val totalSize = info?.totalSize ?: 0L
                    val maxSize = settingsRepository.fileTransferSettings.value.maxAutoAcceptSize
                    // Accept when size is unknown (0) or within the limit
                    if (autoDownloadAllowedOnCurrentNetwork() && (totalSize == 0L || totalSize <= maxSize)) {
                        acceptFileTransfer(conversation, interactionId, fileId)
                    }
                }
            }

            _conversationEvents.emit(ConversationEvent.DataTransferEvent(accountId, conversationId, interactionId, fileId, eventCode))
        }
    }

    private val progressRefreshJobs = mutableMapOf<String, kotlinx.coroutines.Job>()

    /**
     * Re-read the transfer's progress every [DATA_TRANSFER_REFRESH_PERIOD_MS] while it is ongoing
     * and publish it as [ConversationEvent.DataTransferProgress] (a targeted update, not a full chat
     * rebuild). Ends by itself when the status leaves TRANSFER_ONGOING.
     */
    private fun startProgressRefresh(
        key: String,
        accountId: String,
        conversationId: String,
        interactionId: String,
        fileId: String,
        transfer: DataTransfer,
    ) {
        synchronized(loadCoordLock) {
            if (progressRefreshJobs[key]?.isActive == true) return
            progressRefreshJobs[key] = scope.launch {
                try {
                    while (transfer.transferStatus == Interaction.TransferStatus.TRANSFER_ONGOING) {
                        kotlinx.coroutines.delay(DATA_TRANSFER_REFRESH_PERIOD_MS)
                        if (transfer.transferStatus != Interaction.TransferStatus.TRANSFER_ONGOING) break
                        val info = try {
                            accountService.fileTransferInfo(accountId, conversationId, fileId)
                        } catch (e: Exception) {
                            Log.w(TAG, "progress refresh: fileTransferInfo failed for $fileId", e)
                            null
                        } ?: continue
                        if (info.totalSize > 0L) transfer.totalSize = info.totalSize
                        if (info.bytesProgress == transfer.bytesProgress) continue
                        transfer.bytesProgress = info.bytesProgress
                        _conversationEvents.emit(
                            ConversationEvent.DataTransferProgress(
                                accountId, conversationId, interactionId, fileId,
                                transfer.bytesProgress, transfer.totalSize,
                            )
                        )
                    }
                } finally {
                    synchronized(loadCoordLock) {
                        if (progressRefreshJobs[key] === kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]) {
                            progressRefreshJobs.remove(key)
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "ConversationFacade"

        /** Cap on how long the send path / first smartlist load waits for the daemon to leave
         *  INITIALIZING before proceeding regardless. */
        private const val ACCOUNT_LOAD_GATE_TIMEOUT_MS = 15_000L

        /** Progress polling interval for ongoing transfers (libjamiclient DATA_TRANSFER_REFRESH_PERIOD). */
        private const val DATA_TRANSFER_REFRESH_PERIOD_MS = 500L

        /** Messages primed per conversation during loadSmartlist (matches libjamiclient). */
        private const val SMARTLIST_PREVIEW_COUNT = 8

        // libjami ConversationMemberEvent codes (conversationMemberEvent signal).
        private const val MEMBER_EVENT_ADD = 0
        private const val MEMBER_EVENT_JOIN = 1
        private const val MEMBER_EVENT_REMOVE = 2
        private const val MEMBER_EVENT_BLOCK = 3
        private const val MEMBER_EVENT_UNBLOCK = 4
    }
}

/**
 * Holds search results for conversation search.
 */
data class SearchResult(
    val query: String,
    val result: List<Conversation>
) {
    companion object {
        val EMPTY_RESULT = SearchResult("", emptyList())
    }
}

/**
 * Holds a list of conversations with optional search results.
 */
data class ConversationList(
    val conversations: List<Conversation> = emptyList(),
    val searchResult: SearchResult = SearchResult.EMPTY_RESULT,
    val latestQuery: String = ""
) {
    fun isEmpty(): Boolean = conversations.isEmpty() && searchResult.result.isEmpty()

    fun getCombinedSize(): Int {
        if (searchResult.result.isEmpty()) return conversations.size
        if (conversations.isEmpty()) return searchResult.result.size + 1
        return conversations.size + searchResult.result.size + 2
    }

    operator fun get(index: Int): Conversation? {
        return if (searchResult.result.isEmpty()) {
            conversations.getOrNull(index)
        } else if (conversations.isEmpty() || index < searchResult.result.size + 1) {
            searchResult.result.getOrNull(index - 1)
        } else {
            conversations.getOrNull(index - searchResult.result.size - 2)
        }
    }

    fun getHeader(index: Int): ConversationItemViewModel.Title {
        return if (searchResult.result.isEmpty()) {
            ConversationItemViewModel.Title.None
        } else if (index == 0) {
            ConversationItemViewModel.Title.PublicDirectory
        } else if (conversations.isNotEmpty() && index == searchResult.result.size + 1) {
            ConversationItemViewModel.Title.Conversations
        } else {
            ConversationItemViewModel.Title.None
        }
    }
}

/**
 * Events emitted by ConversationFacade for daemon callbacks.
 */
sealed class ConversationEvent {
    /**
     * A swarm's own profile changed — its title, photo or description.
     *
     * Emitted so the conversation list can redraw. Without it a profile change reached the model
     * and nothing asked the list to look again, so a new group or feed photo (and a rename)
     * stayed invisible there until some unrelated event forced a reload.
     */
    data class ConversationProfileUpdated(
        val accountId: String,
        val conversationId: String
    ) : ConversationEvent()

    data class ConversationReady(
        val accountId: String,
        val conversationId: String
    ) : ConversationEvent()

    data class ConversationRemoved(
        val accountId: String,
        val conversationId: String
    ) : ConversationEvent()

    /**
     * The daemon reported an error for this conversation (sync/merge failure, denied member
     * change). [code] is the daemon's `ConversationError` code, [message] its own description.
     */
    data class ConversationError(
        val accountId: String,
        val conversationId: String,
        val code: Long,
        val message: String
    ) : ConversationEvent()

    data class ConversationRequestReceived(
        val accountId: String,
        val conversationId: String,
        val metadata: Map<String, String>
    ) : ConversationEvent()

    /**
     * A member's role changed in the conversation's swarm git repo (join/leave/ban/unban), as
     * seen by *this* device — i.e. once this device's daemon has pulled and processed the
     * commit, not merely once the member authored it locally. [action] mirrors the daemon's
     * `ConversationMemberEvent` signal: 0=add(invited), 1=join, 2=remove, 3=ban, 4=unban
     * (`jami-daemon/src/jamidht/conversation.cpp`).
     */
    data class MemberEvent(
        val accountId: String,
        val conversationId: String,
        val memberUri: String,
        val action: Int,
    ) : ConversationEvent()

    data class MessageReceived(
        val accountId: String,
        val conversationId: String,
        val message: SwarmMessage
    ) : ConversationEvent()

    data class MessageUpdated(
        val accountId: String,
        val conversationId: String,
        val message: SwarmMessage
    ) : ConversationEvent()

    data class SwarmLoaded(
        val accountId: String,
        val conversationId: String,
        val messages: List<SwarmMessage>
    ) : ConversationEvent()

    data class ReactionAdded(
        val accountId: String,
        val conversationId: String,
        val messageId: String,
        val reaction: Map<String, String>
    ) : ConversationEvent()

    data class ReactionRemoved(
        val accountId: String,
        val conversationId: String,
        val messageId: String,
        val reactionId: String
    ) : ConversationEvent()

    data class MessageStatusChanged(
        val accountId: String,
        val conversationId: String,
        val messageId: String,
        val contactId: String,
        val status: Int
    ) : ConversationEvent()

    data class ComposingStatusChanged(
        val accountId: String,
        val conversationId: String,
        val contactUri: String,
        val status: Int
    ) : ConversationEvent()

    data class DataTransferEvent(
        val accountId: String,
        val conversationId: String,
        val interactionId: String,
        val fileId: String,
        val eventCode: Int
    ) : ConversationEvent()

    data class ActiveCallsChanged(
        val accountId: String,
        val conversationId: String,
        val activeCalls: List<Conversation.ActiveCall>
    ) : ConversationEvent()

    data class MessagesRead(
        val accountId: String,
        val conversationId: String,
    ) : ConversationEvent()

    /** Periodic progress of an ongoing transfer (no daemon event exists for this). */
    data class DataTransferProgress(
        val accountId: String,
        val conversationId: String,
        val interactionId: String,
        val fileId: String,
        val bytesProgress: Long,
        val totalSize: Long,
    ) : ConversationEvent()

    /** A full smartlist (re)load for [accountId] finished; list screens should re-read. */
    data class ConversationsLoaded(
        val accountId: String
    ) : ConversationEvent()

    data class MessagesFound(
        val accountId: String,
        val conversationId: String,
        val messages: List<Map<String, String>>
    ) : ConversationEvent()
}

/**
 * Per-conversation swarm-sync health, for the in-app debug panel (plan phase 5).
 */
data class ConversationSyncInfo(
    val conversationId: String,
    val uri: String,
    val mode: Conversation.Mode,
    val requestMode: Conversation.Mode?,
    val memberCount: Int,
    /** Non-self members the daemon still lists with a role (best available "active peers" proxy). */
    val activePeerCount: Int,
    /** Commits the daemon has in the conversation's repository, of every kind. */
    val messageCount: Int,
    /** Interactions this client has loaded into memory, which is usually fewer. */
    val loadedMessageCount: Int = 0,
    val lastCommitId: String?,
    /** Daemon reports the conversation's git repo as still cloning / not bootstrapped. */
    val bootstrapping: Boolean,
)

/**
 * Sync state for conversation synchronization.
 * Used to provide UI feedback about sync operations.
 */
sealed class SyncState {
    /**
     * No sync operation in progress.
     */
    data object Idle : SyncState()

    /**
     * Sync operation in progress.
     * @param accountId Account being synced
     * @param startedAt Timestamp when sync started (milliseconds)
     */
    data class Syncing(
        val accountId: String,
        val startedAt: Long
    ) : SyncState()

    /**
     * The app-side load loop has finished, but at least one conversation is still
     * `Mode.Syncing` — its swarm git repo is cloning / not bootstrapped and it has no usable
     * sync connection yet. Distinct from [Complete] so the UI/tests don't treat a
     * not-yet-live conversation as fully synced.
     * @param bootstrappingCount conversations still in `Mode.Syncing`
     */
    data class Bootstrapping(
        val accountId: String,
        val updatedAt: Long,
        val conversationCount: Int,
        val bootstrappingCount: Int
    ) : SyncState()

    /**
     * Sync completed successfully.
     * @param accountId Account that was synced
     * @param completedAt Timestamp when sync completed (milliseconds)
     * @param conversationCount Number of conversations synced
     */
    data class Complete(
        val accountId: String,
        val completedAt: Long,
        val conversationCount: Int
    ) : SyncState()

    /**
     * Sync failed with an error.
     * @param accountId Account that failed to sync
     * @param error Error message
     * @param failedAt Timestamp when sync failed (milliseconds)
     */
    data class Error(
        val accountId: String,
        val error: String,
        val failedAt: Long
    ) : SyncState()
}
