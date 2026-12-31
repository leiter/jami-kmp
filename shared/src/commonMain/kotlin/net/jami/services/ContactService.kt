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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.jami.model.Contact
import net.jami.model.ContactViewModel
import net.jami.model.Conversation
import net.jami.model.Profile
import net.jami.model.Uri
import net.jami.model.settings.PresenceNote
import net.jami.ui.utils.scaleImageBytes
import net.jami.utils.Log

/**
 * Service for managing contacts and their profiles.
 *
 * Handles:
 * - Contact cache management per account
 * - Contact lookup by URI
 * - Profile loading (name, avatar)
 * - Presence subscription
 * - Contact events (added, removed, updated)
 *
 * Ported from: jami-client-android libjamiclient
 * Changes: RxJava → Kotlin Flow
 */
class ContactService(
    private val scope: CoroutineScope,
    private val accountService: AccountService,
    private val daemonBridge: DaemonBridgeApi,
    private val vCardService: VCardService
) {
    // Profile cache: accountId:contactUri -> Profile
    private val profileCache = mutableMapOf<String, Profile>()

    // Active presence subscriptions: accountId:contactUri -> refCount
    private val activeSubscriptions = mutableMapOf<String, Int>()
    private val subscriptionMutex = Mutex()

    // ---- Aggregate daemon presence subscriptions (contacts plan F2) ----
    // Three owners subscribe independently and each keeps its own bookkeeping:
    // ConversationFacade.subscribedBuddies (one per contact seen by a smartlist load),
    // ConversationsViewModel.subscribedBuddies (one per conversation row, released in onCleared)
    // and this service's own activeSubscriptions (one per observeContact collector). The daemon
    // reference-counts subscribeBuddy, so a single buddy can hold one to three daemon refs.
    //
    // Suspending presence wholesale on background therefore cannot be driven from any one of
    // those owners without either unsubscribing a buddy the others still hold, or leaving refs
    // behind on resume. [subscribeBuddy] is the one call they all pass through, so the aggregate
    // count lives here and only this class talks to the daemon about presence.
    private val presenceLock = SynchronizedObject()
    private val presenceRefs = mutableMapOf<PresenceSub, Int>()
    private var presenceSuspended = false

    /** Identifies a daemon presence subscription. Avoids parsing a composite string key back out. */
    private data class PresenceSub(val accountId: String, val rawRingId: String)

    // Events
    private val _contactEvents = MutableSharedFlow<ContactEvent>()
    val contactEvents: SharedFlow<ContactEvent> = _contactEvents.asSharedFlow()

    // ==================== Contact Cache ====================
    //
    // The Contact objects live in the account's cache (Account.getContactFromCache), the same
    // instances Conversation.contact, the conversation list, the call screen and the notification
    // code hold. This service used to keep a second map of its own, so a peer had two Contact
    // objects and a name or profile written to one never reached a screen following the other
    // (doc/TODO.md, "The call screen showed a peer's Jami ID…", 2026-11-19). It now only keeps
    // *which* peers are on the daemon's contact list: the account's cache also holds every peer the
    // app has merely asked about (call peers, group members, request senders), and those are not
    // contacts.

    // accountId -> (contactUri.uri -> Uri) of the daemon's contact list, banned contacts included.
    private val contactLists = mutableMapOf<String, MutableMap<String, Uri>>()
    private val contactListsLock = SynchronizedObject()

    private fun markListed(accountId: String, uri: Uri) = synchronized(contactListsLock) {
        contactLists.getOrPut(accountId) { mutableMapOf() }[uri.uri] = uri
    }

    private fun unmarkListed(accountId: String, uri: Uri) = synchronized(contactListsLock) {
        contactLists[accountId]?.remove(uri.uri)
    }

    /**
     * The account's contact for [uri], created if needed. For an account [AccountService] does
     * not hold (none in production; some tests) the contact is a detached, uncached object.
     */
    fun getContactFromCache(accountId: String, uri: Uri): Contact =
        accountService.getAccount(accountId)?.getContactFromCache(uri)
            ?: Contact(uri).also { Log.w(TAG, "getContactFromCache: unknown account $accountId, detached contact") }

    /**
     * The account's contact for [uri] if the app already has one.
     */
    fun findContactInCache(accountId: String, uri: Uri): Contact? =
        accountService.getAccount(accountId)?.findContactInCache(uri)

    /**
     * The account's contacts on the daemon's contact list (as loaded by [loadContacts] and kept
     * current by the daemon's contact signals), blocked ones included.
     */
    fun getCachedContacts(accountId: String): List<Contact> {
        val account = accountService.getAccount(accountId) ?: return emptyList()
        val uris = synchronized(contactListsLock) { contactLists[accountId]?.values?.toList() } ?: return emptyList()
        return uris.map { account.getContactFromCache(it) }
    }

    /**
     * Forget the contact list and profiles held for an account. The contacts themselves belong
     * to the account.
     */
    fun clearCache(accountId: String) {
        synchronized(contactListsLock) { contactLists.remove(accountId) }
        // Remove profile cache entries for this account
        profileCache.keys.filter { it.startsWith("$accountId:") }.forEach {
            profileCache.remove(it)
        }
    }

    // ==================== Contact Loading ====================

    /**
     * Load contacts from the daemon for an account.
     */
    fun loadContacts(accountId: String) {
        val contactsList = daemonBridge.getContacts(accountId)

        for (contactMap in contactsList) {
            val uriString = contactMap["uri"] ?: continue
            val uri = Uri.fromString(uriString)
            markListed(accountId, uri)
            val contact = getContactFromCache(accountId, uri)


            // Update contact properties from daemon data
            contactMap["added"]?.toLongOrNull()?.let { contact.addedDate = it }
            // Update contact status based on daemon data
            val isBanned = contactMap["banned"]?.toBoolean() ?: false
            val isConfirmed = contactMap["confirmed"]?.toBoolean() ?: false
            contact.status = when {
                isBanned -> Contact.Status.BLOCKED
                isConfirmed -> Contact.Status.CONFIRMED
                else -> Contact.Status.NO_REQUEST
            }
        }

        scope.launch {
            _contactEvents.emit(ContactEvent.ContactsLoaded(accountId, getCachedContacts(accountId)))
        }
    }

    /**
     * Get contact details from the daemon.
     */
    fun getContactDetails(accountId: String, uri: Uri): Map<String, String> {
        return daemonBridge.getContactDetails(accountId, uri.uri)
    }

    // ==================== Contact Operations ====================

    /**
     * Add a contact.
     */
    fun addContact(accountId: String, uri: Uri) {
        accountService.addContact(accountId, uri.uri)
        markListed(accountId, uri)
        val contact = getContactFromCache(accountId, uri)
        contact.status = Contact.Status.CONFIRMED
        scope.launch {
            _contactEvents.emit(ContactEvent.ContactAdded(accountId, contact))
        }
    }

    /**
     * Remove a contact.
     */
    fun removeContact(accountId: String, uri: Uri, ban: Boolean = false) {
        daemonBridge.removeContact(accountId, uri.uri, ban)
        val contact = findContactInCache(accountId, uri)
        // A ban keeps the peer on the daemon's list as blocked; onContactRemoved marks it.
        if (!ban) {
            unmarkListed(accountId, uri)
            contact?.status = Contact.Status.NO_REQUEST
        }
        if (contact != null) {
            scope.launch {
                _contactEvents.emit(ContactEvent.ContactRemoved(accountId, contact, ban))
            }
        }
    }

    // ==================== Daemon Contact Callbacks ====================

    /**
     * Daemon `contactAdded` signal. Keeps the contact cache in sync with contacts the daemon
     * adds on its own — most importantly when an account is imported from an archive: the
     * archive is decrypted asynchronously, so the initial [loadContacts] (run as soon as the
     * account appears) reads an empty list, and the restored contacts only arrive afterwards
     * through this signal (`ContactList::setContacts`).
     */
    fun onContactAdded(accountId: String, uri: String, confirmed: Boolean) {
        val parsed = Uri.fromString(uri)
        markListed(accountId, parsed)
        val contact = getContactFromCache(accountId, parsed)
        contact.status = if (confirmed) Contact.Status.CONFIRMED else Contact.Status.REQUEST_SENT
        scope.launch {
            _contactEvents.emit(ContactEvent.ContactAdded(accountId, contact))
        }
    }

    /**
     * Daemon `contactRemoved` signal. A banned contact stays known to the daemon (and is listed
     * as blocked), so it is kept in the cache as [Contact.Status.BLOCKED] instead of dropped.
     */
    fun onContactRemoved(accountId: String, uri: String, banned: Boolean) {
        val parsed = Uri.fromString(uri)
        val contact = findContactInCache(accountId, parsed) ?: return
        if (banned) {
            markListed(accountId, parsed)
            contact.status = Contact.Status.BLOCKED
        } else {
            unmarkListed(accountId, parsed)
            // The object stays: conversations and screens may still hold it.
            contact.status = Contact.Status.NO_REQUEST
        }
        scope.launch {
            _contactEvents.emit(ContactEvent.ContactRemoved(accountId, contact, banned))
        }
    }

    // ==================== Presence ====================

    /**
     * Subscribe to or release presence updates for a contact.
     *
     * Reference-counted: the daemon only hears about the first subscribe and the last
     * unsubscribe for a given buddy, so the several independent owners described above can each
     * hold their own ref without the daemon's own refcount drifting. An unsubscribe with no
     * matching subscribe is ignored rather than driving the daemon's count negative.
     *
     * While presence is suspended ([suspendPresence]) the refs are still tracked but nothing
     * reaches the daemon; [resumePresence] re-subscribes whatever is still referenced.
     */
    fun subscribeBuddy(accountId: String, uri: Uri, subscribe: Boolean) {
        val key = PresenceSub(accountId, uri.rawRingId)
        val callDaemon = synchronized(presenceLock) {
            val count = presenceRefs[key] ?: 0
            if (subscribe) {
                presenceRefs[key] = count + 1
                count == 0 && !presenceSuspended
            } else {
                if (count == 0) {
                    Log.d(TAG, "subscribeBuddy: unsubscribe with no matching subscribe for $key")
                    return
                }
                val remaining = count - 1
                if (remaining == 0) presenceRefs.remove(key) else presenceRefs[key] = remaining
                remaining == 0 && !presenceSuspended
            }
        }
        if (callDaemon) daemonBridge.subscribeBuddy(accountId, uri.rawRingId, subscribe)
    }

    /**
     * Drops every live presence subscription while keeping the refs that were taken out.
     *
     * Called when the app leaves the foreground. Presence is only worth receiving while
     * something can display it, and each subscription costs DHT traffic the daemon keeps
     * servicing for as long as the process lives — on Android that is for as long as
     * JamiDaemonService runs, and proxy-enabled accounts stay registered even across
     * [AccountService.setAccountsActive]. jami-client-ios does the same in
     * `sceneDidEnterBackground`.
     *
     * Idempotent, and pairs with [resumePresence].
     */
    fun suspendPresence() {
        val toRelease = synchronized(presenceLock) {
            if (presenceSuspended) return
            presenceSuspended = true
            presenceRefs.keys.toList()
        }
        Log.d(TAG, "suspendPresence: releasing ${toRelease.size} presence subscription(s)")
        for (sub in toRelease) {
            daemonBridge.subscribeBuddy(sub.accountId, sub.rawRingId, false)
        }
    }

    /**
     * Re-subscribes everything that is still referenced after a [suspendPresence].
     *
     * Called when the app returns to the foreground. Buddies whose last ref was released while
     * suspended are not re-subscribed, and buddies first referenced while suspended are picked
     * up here rather than being subscribed twice.
     *
     * Idempotent: a resume without a preceding suspend does nothing.
     */
    fun resumePresence() {
        val toRestore = synchronized(presenceLock) {
            if (!presenceSuspended) return
            presenceSuspended = false
            presenceRefs.keys.toList()
        }
        Log.d(TAG, "resumePresence: restoring ${toRestore.size} presence subscription(s)")
        for (sub in toRestore) {
            daemonBridge.subscribeBuddy(sub.accountId, sub.rawRingId, true)
        }
    }

    /** True while presence is suspended for background. Visible for tests and diagnostics. */
    val isPresenceSuspended: Boolean get() = synchronized(presenceLock) { presenceSuspended }

    /**
     * Handle presence update from daemon callback.
     */
    internal fun onPresenceUpdate(
        accountId: String,
        uriString: String,
        status: Int,
        lineStatus: String = ""
    ) {
        Log.d(TAG, "onPresenceUpdate: uriString=$uriString status=$status accountId=$accountId")
        val uri = Uri.fromString(uriString)
        Log.d(TAG, "onPresenceUpdate: parsed uri.uri=${uri.uri} rawRingId=${uri.rawRingId}")
        // Use Account's contact cache — the same objects held by Conversation.contact —
        // so that Contact.isOnline reflects immediately in the conversation list.
        val account = accountService.getAccount(accountId)
        if (account == null) {
            Log.w(TAG, "onPresenceUpdate: account not found for $accountId")
            return
        }
        val contact = account.getContactFromCache(uri)
        val presenceStatus = when (status) {
            0 -> Contact.PresenceStatus.OFFLINE
            1 -> Contact.PresenceStatus.AVAILABLE
            else -> Contact.PresenceStatus.CONNECTED
        }
        Log.d(TAG, "onPresenceUpdate: setting presence $presenceStatus for contact ${contact.uri.rawRingId}, isOnline will be ${presenceStatus != Contact.PresenceStatus.OFFLINE}")
        // Same question as the chat screen's subscription log: is this the object the open
        // conversation is actually watching? Identity is what matters here, not the uri.
        Log.d(TAG, "onPresenceUpdate: writing to cache contact ${contact.uri.rawRingId} obj=${contact.hashCode()}")
        contact.setPresence(presenceStatus)
        // lineStatus carries a published note only on the PIDF path (jamiaccount.cpp:4180); the
        // plain online/offline notifications send it empty, so an empty value means "nothing new
        // said" rather than "note cleared". Clearing is a note of PresenceNote.CLEARED, which
        // fromWire() turns back into an empty string.
        if (lineStatus.isNotEmpty()) {
            contact.setStatusNote(PresenceNote.fromWire(lineStatus))
        }
        scope.launch {
            _contactEvents.emit(ContactEvent.PresenceUpdated(accountId, contact))
            Log.d(TAG, "onPresenceUpdate: emitted PresenceUpdated event for ${contact.uri.rawRingId}")
        }
    }

    /**
     * A remote peer asked to subscribe to our presence (SIP presence-server flow).
     *
     * Jami accounts do not use server-side subscriptions — presence rides the DHT — so this is
     * recorded for diagnostics only. SIP deployments would prompt the user here.
     */
    internal fun onNewServerSubscriptionRequest(remoteUri: String) {
        Log.d(TAG, "newServerSubscriptionRequest from $remoteUri")
    }

    /**
     * The presence server rejected or failed a request for this account.
     */
    internal fun onPresenceServerError(accountId: String, error: String, message: String) {
        Log.w(TAG, "presence serverError [$accountId] $error: $message")
    }

    /**
     * Our subscription to a buddy's presence changed state (0 = inactive, 1 = active).
     *
     * A subscription dropping to inactive means we stop receiving that buddy's updates, so the
     * cached presence is stale rather than offline — mark it offline so the UI does not keep
     * showing a green dot for a contact we no longer track.
     */
    internal fun onPresenceSubscriptionStateChanged(accountId: String, buddyUri: String, state: Int) {
        Log.d(TAG, "presence subscriptionStateChanged [$accountId] $buddyUri state=$state")
        if (state != 0) return
        val account = accountService.getAccount(accountId) ?: return
        val contact = account.getContactFromCache(Uri.fromString(buddyUri))
        contact.setPresence(Contact.PresenceStatus.OFFLINE)
        scope.launch { _contactEvents.emit(ContactEvent.PresenceUpdated(accountId, contact)) }
    }

    /**
     * A peer was announced on the local network (nearby-peer discovery, not used by the UI yet).
     */
    internal fun onNearbyPeerNotification(accountId: String, peerId: String, state: Int, displayName: String) {
        Log.d(TAG, "nearbyPeerNotification [$accountId] $peerId state=$state name=$displayName")
    }

    /**
     * Handle profile received from daemon callback.
     */
    internal fun onProfileReceived(accountId: String, peerId: String, vcardPath: String) {
        scope.launch {
            val uri = Uri.fromString(peerId)
            val vcardContent = net.jami.utils.FileUtils.readText(vcardPath)
            if (vcardContent != null) {
                val vcard = net.jami.utils.VCardUtils.parseVCard(vcardContent)
                if (vcard != null && !vcard.isEmpty) {
                    // Scale the photo to ≤512 px before storing in the in-session profile cache
                    // (same as VCardService disk cache, keeps memory footprint small).
                    val scaledPhoto = vcard.photo?.let { scaleImageBytes(it, 512) }
                    val profile = Profile(
                        // An empty FN is a nameless vCard, not a name: stored as "" it would
                        // satisfy every `?:` fallback downstream and blank out the UI.
                        displayName = vcard.formattedName?.takeIf { it.isNotBlank() },
                        avatar = scaledPhoto
                    )
                    val cacheKey = "$accountId:${uri.uri}"
                    profileCache[cacheKey] = profile
                    // The account's contact — the one object every screen holds for this peer
                    // (libjamiclient profileReceived uses account.getContactFromCache too).
                    accountService.getAccount(accountId)?.getContactFromCache(uri)?.let { contact ->
                        if (!contact.isUser) contact.loadedProfile = profile
                    }
                    // Invalidate the VCardService disk + memory cache so the next
                    // buildConversationItems() call picks up the new vcf from disk.
                    vCardService.invalidatePeer(accountId, uri.rawRingId)
                    // The daemon also fires ProfileReceived with our *own* URI after a local
                    // updateProfile() (it rewrote profile.vcf) — drop the cached own avatar too,
                    // or the home top bar / account sheet keep the old picture until restart.
                    val account = accountService.getAccount(accountId)
                    if (account != null && Uri.fromString(account.username).rawRingId == uri.rawRingId) {
                        vCardService.invalidateLocal(accountId)
                    }
                    _contactEvents.emit(ContactEvent.ProfileUpdated(accountId, uri, profile))
                }
            }
            _contactEvents.emit(ContactEvent.ProfileReceived(accountId, uri, vcardPath))
        }
    }

    // ==================== Profile ====================

    /**
     * Gives [contact] the display name from the peer's stored vCard when nothing this session
     * has set one yet (see [VCardService.loadPeerName]). The avatar is left to VCardService,
     * which every avatar path already consults. A profile received later replaces it as usual.
     */
    fun restoreProfileFromDisk(accountId: String, contact: Contact) {
        if (contact.isUser) return
        // The name and photo the user gave this peer here, if any (see [saveCustomProfile]).
        if (contact.customProfile === Profile.EMPTY_PROFILE) {
            contact.customProfile = vCardService.loadCustomProfile(accountId, contact.uri.rawRingId)
        }
        if (contact.loadedProfile.displayName != null) return
        val name = vCardService.loadPeerName(accountId, contact.uri.rawRingId) ?: return
        contact.loadedProfile = Profile(displayName = name, avatar = contact.loadedProfile.avatar)
    }

    /**
     * Give [contact] the name and/or photo the user chose for them on this device, or clear either
     * with null (jami-client-android ConversationDetailsActivity: rename / profile photo of a
     * 1:1 peer). Persisted by [VCardService.saveCustomProfile] and restored at startup by
     * [restoreProfileFromDisk]; local only, the peer is never told.
     *
     * Emits [ContactEvent.ProfileUpdated] with the profile now in effect, so the list, the chat
     * header and the details screen redraw.
     *
     * @return the profile now in effect: the custom parts over the peer's own.
     */
    fun saveCustomProfile(accountId: String, contact: Contact, name: String?, avatar: ByteArray?): Profile {
        val rawId = contact.uri.rawRingId
        if (!vCardService.saveCustomProfile(accountId, rawId, name, avatar)) {
            Log.w(TAG, "saveCustomProfile: could not write the custom profile of $rawId")
        }
        contact.customProfile = vCardService.loadCustomProfile(accountId, rawId)
        profileCache.remove("$accountId:${contact.uri.uri}")
        val effective = Profile(contact.displayName, vCardService.loadPeerAvatar(accountId, rawId))
        scope.launch { _contactEvents.emit(ContactEvent.ProfileUpdated(accountId, contact.uri, effective)) }
        return effective
    }

    /**
     * Load contact profile (name and photo).
     */
    suspend fun loadContactData(contact: Contact, accountId: String): Profile {
        val cacheKey = "$accountId:${contact.uri.uri}"

        // Check cache first
        profileCache[cacheKey]?.let { return it }

        // Build a profile from what the contact already carries, plus the avatar the daemon
        // wrote to disk. This used to hardcode `avatar = null`, which left every screen that
        // asks for a contact's profile here — contact details, the call notification's
        // caller — with the one-letter fallback even when a picture was sitting in the vcf.
        val profile = Profile(
            displayName = contact.displayName?.ifEmpty { contact.username } ?: contact.username,
            avatar = vCardService.loadPeerAvatar(accountId, contact.uri.rawRingId)
        )

        profileCache[cacheKey] = profile
        return profile
    }

    /**
     * Set a custom profile for a contact.
     */
    fun setCustomProfile(accountId: String, uri: Uri, profile: Profile) {
        val cacheKey = "$accountId:${uri.uri}"
        profileCache[cacheKey] = profile
        scope.launch {
            _contactEvents.emit(ContactEvent.ProfileUpdated(accountId, uri, profile))
        }
    }

    // ==================== Observation ====================

    /**
     * Observe a single contact with optional presence.
     *
     * When [withPresence] is true, subscribes to buddy presence on flow start
     * and unsubscribes when the flow completes. Uses ref-counting so multiple
     * observers share the same subscription.
     */
    fun observeContact(
        accountId: String,
        contact: Contact,
        withPresence: Boolean
    ): Flow<ContactViewModel> {
        val subscriptionKey = "$accountId:${contact.uri.uri}"

        return contact.presenceStatus
            .combine(contactEvents) { presence, event ->
                // Re-emit on presence change or relevant contact event
                val profile = profileCache[subscriptionKey] ?: Profile.EMPTY_PROFILE
                ContactViewModel(
                    contact = contact,
                    profile = profile,
                    registeredName = contact.username,
                    presence = if (withPresence) presence else Contact.PresenceStatus.OFFLINE
                )
            }
            .onStart {
                if (withPresence) {
                    incrementSubscription(accountId, contact.uri, subscriptionKey)
                }
            }
            .onCompletion {
                if (withPresence) {
                    decrementSubscription(accountId, contact.uri, subscriptionKey)
                }
            }
    }

    private suspend fun incrementSubscription(accountId: String, uri: Uri, key: String) {
        subscriptionMutex.withLock {
            val count = activeSubscriptions[key] ?: 0
            if (count == 0) {
                subscribeBuddy(accountId, uri, true)
                Log.d(TAG, "Subscribed to presence: $key")
            }
            activeSubscriptions[key] = count + 1
        }
    }

    private suspend fun decrementSubscription(accountId: String, uri: Uri, key: String) {
        subscriptionMutex.withLock {
            val count = activeSubscriptions[key] ?: return
            val newCount = count - 1
            if (newCount <= 0) {
                activeSubscriptions.remove(key)
                subscribeBuddy(accountId, uri, false)
                Log.d(TAG, "Unsubscribed from presence: $key")
            } else {
                activeSubscriptions[key] = newCount
            }
        }
    }

    /**
     * Observe multiple contacts with presence updates.
     *
     * Combines presence flows from all contacts and emits updated list
     * whenever any contact's presence changes.
     */
    fun observeContacts(
        accountId: String,
        contacts: List<Contact>,
        withPresence: Boolean
    ): Flow<List<ContactViewModel>> {
        if (contacts.isEmpty()) {
            return flowOf(emptyList())
        }

        // Create individual flows for each contact
        val contactFlows = contacts.map { contact ->
            observeContact(accountId, contact, withPresence)
        }

        // Combine all flows - emits whenever any contact updates
        return combine(contactFlows) { viewModels ->
            viewModels.toList()
        }
    }

    /**
     * Get a loaded conversation view model.
     */
    suspend fun getLoadedConversation(conversation: Conversation): ConversationItemViewModel {
        val contacts = conversation.contacts
        val contactViewModels = contacts.map { contact ->
            val profile = loadContactData(contact, conversation.accountId)
            ContactViewModel(
                contact = contact,
                profile = profile,
                registeredName = contact.username,
                presence = Contact.PresenceStatus.OFFLINE
            )
        }

        return ConversationItemViewModel(
            conversation = conversation,
            profile = conversation.profileFlow.value,
            contacts = contactViewModels,
            hasPresence = false
        )
    }

    // ==================== Lookup ====================

    /**
     * Find a contact by URI, creating it if necessary.
     */
    fun findContact(accountId: String, uri: Uri): Contact {
        return getContactFromCache(accountId, uri)
    }

    /**
     * Find a contact by phone number or identifier.
     */
    fun findContactByNumber(accountId: String, number: String): Contact? {
        if (number.isEmpty()) return null
        return findContact(accountId, Uri.fromString(number))
    }

    companion object {
        private const val TAG = "ContactService"
    }
}

/**
 * Events emitted by ContactService.
 */
sealed class ContactEvent {
    data class ContactsLoaded(val accountId: String, val contacts: List<Contact>) : ContactEvent()
    data class ContactAdded(val accountId: String, val contact: Contact) : ContactEvent()
    data class ContactRemoved(val accountId: String, val contact: Contact, val banned: Boolean) : ContactEvent()
    data class PresenceUpdated(val accountId: String, val contact: Contact) : ContactEvent()
    data class ProfileUpdated(val accountId: String, val uri: Uri, val profile: Profile) : ContactEvent()
    data class ProfileReceived(val accountId: String, val uri: Uri, val vcardPath: String) : ContactEvent()
}

/**
 * View model for a conversation in a list.
 */
data class ConversationItemViewModel(
    val conversation: Conversation,
    val profile: Profile,
    val contacts: List<ContactViewModel>,
    val hasPresence: Boolean
) {
    val accountId: String get() = conversation.accountId
    val uri: Uri get() = conversation.uri
    val isSwarm: Boolean get() = conversation.isSwarm

    fun matches(query: String): Boolean {
        val lowerQuery = query.lowercase()
        if (profile.displayName?.lowercase()?.contains(lowerQuery) == true) return true
        for (contactVm in contacts) {
            if (contactVm.displayName.lowercase().contains(lowerQuery)) return true
            if (contactVm.contact.primaryNumber.lowercase().contains(lowerQuery)) return true
        }
        return false
    }

    enum class Title {
        None,
        Conversations,
        PublicDirectory
    }
}
