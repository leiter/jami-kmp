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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.jami.model.Contact
import net.jami.model.Conversation
import net.jami.model.MemberRole
import net.jami.model.Profile
import net.jami.model.Uri
import net.jami.services.VCardService
import net.jami.services.AccountService
import net.jami.services.ContactEvent
import net.jami.services.ContactService
import net.jami.services.ConversationFacade
import net.jami.services.DeviceRuntimeService
import net.jami.services.LookupState
import net.jami.utils.VCardUtils
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.*
import org.jetbrains.compose.resources.getString

/**
 * State for the contact details screen.
 */
/**
 * How the last "add member" attempt went.
 *
 * The dialog takes free text, and the daemon takes a 40-hex account id and nothing else: it
 * answers a registered name with `addConversationMember: invalid contact URI` on its own log
 * and no callback at all, so a name typed here used to close the dialog and silently do
 * nothing (measured on a device, 2026-12-28). The name is therefore resolved first, and the
 * outcome has to reach the UI, which is what this is for.
 *
 * It is a state value rather than an event so that recomposing on it twice is harmless, as
 * with [ContactDetailsState.isGone].
 */
/**
 * How long to wait for the name server before calling an add a failure.
 *
 * The lookup suspends on a flow that simply never emits when the daemon cannot reach the
 * name server, so without a bound the dialog would sit on its spinner indefinitely.
 */
private const val NAME_LOOKUP_TIMEOUT_MS = 10_000L

sealed interface AddMemberResult {
    /** No attempt since the dialog was last opened or dismissed. */
    data object Idle : AddMemberResult

    /** Waiting on the name server. The dialog stays open and its confirm button is disabled. */
    data object Working : AddMemberResult

    /** Handed to the daemon. The dialog closes. */
    data object Added : AddMemberResult

    /** The name server has no such name, or will not accept it as one. */
    data object NotFound : AddMemberResult

    /** The name server could not be reached, or did not answer in time. Worth retrying. */
    data object LookupFailed : AddMemberResult
}

data class ContactDetailsState(
    val displayName: String = "",
    val username: String = "",
    val identityHash: String = "",
    val avatarBytes: ByteArray? = null,
    val isBlocked: Boolean = false,
    val isLoading: Boolean = false,
    val conversationType: String = "",
    val swarmId: String = "",
    val contactUri: String = "",
    val isSwarm: Boolean = false,
    /**
     * A swarm with more than two members. A 1:1 conversation is also a swarm, so [isSwarm]
     * cannot stand in for "this is a group": anything that belongs to a group and not to a
     * peer — the group's own picture and title, the admin edit affordance — keys off this.
     */
    val isGroup: Boolean = false,
    /**
     * A feed (daemon mode 5). A feed *is* a group — [net.jami.model.Conversation.Mode.isGroup]
     * includes it — so [isGroup] cannot tell the two apart, and the affordances that make no
     * sense in an announcement space need this.
     */
    val isFeed: Boolean = false,
    val isAdmin: Boolean = false,
    /**
     * The daemon's own say on whether this account may add a member, and ban or unban one.
     *
     * [isAdmin] is this client's reading of the member roles; these are what the daemon will
     * actually accept. Both are required for the ban/unban affordances — the role decides
     * whether the action makes sense, the grant whether it would be honoured — and a grant
     * defaults to true where the daemon does not report permissions at all.
     */
    val canAddMember: Boolean = true,
    val canBanUnbanMember: Boolean = true,
    /** The daemon's grant for editing a group's name and picture. */
    val canUpdateProfile: Boolean = true,
    /** The daemon's grant for leaving the conversation. */
    val canLeave: Boolean = true,
    val memberUris: List<String> = emptyList(),
    /** Per-member role (admin/member/invited/…), keyed by member URI. Swarm groups only. */
    val memberRoles: Map<String, MemberRole> = emptyMap(),
    /** Display names for [memberUris] where known; absent members show their id. */
    val memberNames: Map<String, String> = emptyMap(),
    /** The entry of [memberUris] that is this account, shown as "You". */
    val selfMemberUri: String? = null,
    /** Group title, editable by admins. Empty for 1:1 conversations. */
    val groupTitle: String = "",
    /**
     * What the list and the chat header call this conversation ([net.jami.model.Conversation.title]):
     * for a group without a name, its members. The header falls back to it, so an unnamed group
     * is not shown by its swarm id here alone (simulators, 2026-11-24).
     */
    val conversationTitle: String = "",
    /** Group avatar, editable by admins. Falls back to [avatarBytes] when unset. */
    val groupAvatarBytes: ByteArray? = null,
    /**
     * A 1:1 peer this user may give a name and photo of their own (jami-client-android: a
     * OneToOne conversation whose peer is not blocked). Local only; the peer never sees it.
     */
    val canEditContactProfile: Boolean = false,
    /** The name the user gave this peer, empty when none: prefills the rename dialog. */
    val customName: String = "",
    /** Whether the user gave this peer a photo of their own, so it can be removed again. */
    val hasCustomAvatar: Boolean = false,
    /**
     * The contact or conversation this screen was opened on no longer exists — it was deleted,
     * blocked, left, or removed from another device. The host navigates back when this turns
     * true; it is a state flag rather than an event so that acting on it twice is harmless.
     */
    val isGone: Boolean = false,
    /** How the last [ContactDetailsViewModel.addMember] call went; drives the add dialog. */
    val addMemberResult: AddMemberResult = AddMemberResult.Idle,
)

/**
 * ViewModel for the contact details screen.
 *
 * Displays detailed information about a contact and provides actions
 * for blocking, removing, or starting a conversation with them.
 */
class ContactDetailsViewModel(
    private val accountService: AccountService,
    private val contactService: ContactService,
    private val conversationFacade: ConversationFacade,
    private val deviceRuntimeService: DeviceRuntimeService,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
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
    private val vCardService: VCardService = VCardService(deviceRuntimeService)
) : ViewModel() {
    private val scope = scope

    private val _state = MutableStateFlow(ContactDetailsState())
    val state: StateFlow<ContactDetailsState> = _state.asStateFlow()

    private var currentContactUri: Uri? = null
    private var currentAccountId: String? = null

    /**
     * The profile [loadContact] resolved, kept so that a later refresh cannot undo it. A
     * presence ping carries no profile, and the contact cache does not always hold one
     * (`setCustomProfile` writes only the service's profile cache), so refreshing from the
     * contact alone used to demote a named peer to its 40-hex id.
     */
    private var currentProfile: Profile? = null

    /** The contact [loadContact] resolved: the conversation's own object, so a custom name set
     *  here reaches the list and the chat header without a reload. */
    private var currentContact: Contact? = null

    init {
        // Observe contact updates for real-time changes
        scope.launch {
            contactService.contactEvents.collect { event ->
                when (event) {
                    is ContactEvent.PresenceUpdated -> {
                        if (event.contact.uri == currentContactUri) {
                            refreshContact()
                        }
                    }
                    is ContactEvent.ProfileUpdated -> {
                        // Hand the profile over: it is the newest name and avatar there is, and
                        // the contact cache does not always carry it (setCustomProfile writes
                        // only the service's profile cache).
                        if (event.uri == currentContactUri) {
                            currentProfile = event.profile
                            refreshContact()
                        }
                    }
                    is ContactEvent.ContactRemoved -> {
                        // Also covers a removal made on another device: the daemon's
                        // contactRemoved signal reaches ContactService, which re-emits it here.
                        if (event.contact.uri == currentContactUri) markGone()
                    }
                    else -> { /* Other events */ }
                }
            }
        }
    }

    /**
     * Load contact details by conversation URI/ID string.
     *
     * @param uri URI or raw ring ID of the conversation/contact to display.
     */
    fun loadContact(uri: String) {
        scope.launch {
            _state.value = _state.value.copy(isLoading = true)
            try {
                val account = accountService.currentAccount.value ?: return@launch
                val accountId = account.accountId
                currentAccountId = accountId

                val contactUri = Uri.fromString(uri)
                currentContactUri = contactUri

                // Find the conversation first (conversationId may be a swarm ID)
                val conversation = account.getConversations().firstOrNull { conv ->
                    conv.uri.rawRingId == contactUri.rawRingId ||
                        conv.contactOrNull?.uri?.rawRingId == contactUri.rawRingId
                }

                // Resolve the contact — prefer the conversation's contact for correct name lookup.
                // contactOrNull, not contact: the match above also accepts a conversation by its
                // own raw id, which can be a group, and Conversation.contact throws for one.
                val resolvedContact = conversation?.contactOrNull
                val contact = resolvedContact
                    ?: contactService.findContact(accountId, contactUri)
                // [uri] is whatever the caller had — opened from a conversation it is the swarm
                // id, not the peer. Every action below (block, remove, call, start conversation)
                // addresses the *contact*, and handing the daemon a conversation id asks it to
                // act on a contact that does not exist: it does nothing and says nothing, so
                // "Delete contact" and "Block contact" were silently dead whenever this screen
                // was reached from a conversation. Keep the resolved peer from here on.
                currentContactUri = contact.uri
                currentContact = contact
                // Brings in the name and photo the user gave this peer, if any.
                contactService.restoreProfileFromDisk(accountId, contact)
                val profile = contactService.loadContactData(contact, accountId)
                currentProfile = profile

                // Through VCardService, which survives the daemon's 0-byte vcf placeholder.
                val avatarBytes = vCardService.loadPeerAvatar(accountId, contact.uri.rawRingId)

                val convType = when (conversation?.mode) {
                    Conversation.Mode.OneToOne -> getString(Res.string.conversation_type_private)
                    // A feed has its own mode and fell through to "" here, so the type row on a
                    // feed's details screen was simply blank -- the one conversation kind whose
                    // nature you most need told, since it decides whether you can post at all.
                    Conversation.Mode.Feed -> getString(Res.string.conversation_type_feed)
                    Conversation.Mode.AdminInvitesOnly -> getString(Res.string.conversation_type_group_admin_invites)
                    Conversation.Mode.InvitesOnly -> getString(Res.string.conversation_type_group_invite_only)
                    Conversation.Mode.Public -> getString(Res.string.conversation_type_group_public)
                    Conversation.Mode.Legacy -> getString(Res.string.conversation_type_legacy)
                    else -> ""
                }
                val isSwarm = conversation?.isSwarm == true
                val isGroup = conversation?.isGroup == true
                val isFeed = conversation?.isFeed == true
                // The bare id: every daemon call made with it (leave, add/remove/block member,
                // rename) expects it. `uri.uri` carried the "swarm:" prefix, and the daemon
                // matched no conversation — "Leave group" on a 1:1 did nothing (simulators,
                // 2026-11-18: `removeConversation … conversationId: swarm:e4edc3be…`).
                val swarmId = if (isSwarm) conversation!!.uri.rawRingId else ""
                val isAdmin = conversation?.isUserGroupAdmin() == true
                val canAddMember = conversation?.canAddMember() != false
                val canBanUnbanMember = conversation?.canBanUnbanMember() != false
                val canUpdateProfile = conversation?.canUpdateProfile() != false
                // Not conversation.canLeave(). Leaving is removeConversation(), a local
                // removal, and the daemon reports no `leave` grant on a feed — so gating on
                // one made a feed impossible to leave for everybody, admin and follower alike
                // (measured 2026-12-29, doc/verification-queue.md entry 16). The reference has
                // no `leave` permission at all: ConversationActionsFragment always shows the
                // control and calls removeConversation, which is what we call too. Leave() and
                // canLeave() stay for the daemon key they name; nothing reads them now.
                val canLeave = conversation?.isSwarm != false
                val memberUris = if (isSwarm) {
                    conversation!!.roles.keys.toList()
                } else emptyList()
                val memberRoles = if (isSwarm) conversation!!.roles.toMap() else emptyMap()
                // Names, not 40-hex ids, in the member list (seen on the simulators 2026-11-18).
                val memberContacts = memberUris.associateWith { conversation?.findContact(net.jami.model.Uri.fromString(it)) }
                val memberNames = memberContacts.mapNotNull { (uri, contact) ->
                    (contact?.displayName ?: contact?.username)?.takeIf { it.isNotBlank() }?.let { uri to it }
                }.toMap()
                val selfMemberUri = memberContacts.entries.firstOrNull { it.value?.isUser == true }?.key
                val groupProfile = if (isSwarm) conversation!!.profileFlow.value else Profile.EMPTY_PROFILE

                _state.value = ContactDetailsState(
                    displayName = profile.displayName?.takeIf { it.isNotBlank() }
                        ?: contact.displayUsername,
                    username = contact.username ?: "",
                    identityHash = contact.primaryNumber,
                    // The profile's avatar comes from VCardService: scaled to 512 px,
                    // disk-cached, and it keeps the last known picture when the peer's vcf is
                    // an empty placeholder. Prefer it over the raw, full-resolution vcf read
                    // below, which is only a fallback now.
                    avatarBytes = profile.avatar ?: avatarBytes,
                    isBlocked = contact.status == Contact.Status.BLOCKED,
                    isLoading = false,
                    conversationType = convType,
                    swarmId = swarmId,
                    contactUri = contact.uri.uri,
                    isSwarm = isSwarm,
                    isGroup = isGroup,
                    isFeed = isFeed,
                    isAdmin = isAdmin,
                    canAddMember = canAddMember,
                    canBanUnbanMember = canBanUnbanMember,
                    canUpdateProfile = canUpdateProfile,
                    canLeave = canLeave,
                    memberUris = memberUris,
                    memberRoles = memberRoles,
                    memberNames = memberNames,
                    selfMemberUri = selfMemberUri,
                    groupTitle = groupProfile.displayName ?: "",
                    conversationTitle = conversation?.title ?: "",
                    groupAvatarBytes = groupProfile.avatar,
                    canEditContactProfile = conversation?.mode == Conversation.Mode.OneToOne &&
                        contact.status != Contact.Status.BLOCKED,
                    customName = contact.customProfile.displayName.orEmpty(),
                    hasCustomAvatar = contact.customProfile.avatar != null,
                )
            } catch (e: Exception) {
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
     * Block or unblock the current contact.
     */
    fun blockContact() {
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val contactUri = currentContactUri ?: return@launch
            val isCurrentlyBlocked = _state.value.isBlocked

            if (isCurrentlyBlocked) {
                contactService.addContact(accountId, contactUri)
            } else {
                contactService.removeContact(accountId, contactUri, ban = true)
            }
            _state.value = _state.value.copy(isBlocked = !isCurrentlyBlocked)
            // The reference finishes this screen after every one of these actions (block,
            // unblock, delete, leave): what it showed is no longer what the contact is.
            markGone()
        }
    }

    /**
     * Remove the current contact from the contact list.
     */
    fun removeContact() {
        scope.launch {
            val accountId = currentAccountId ?: return@launch
            val contactUri = currentContactUri ?: return@launch
            contactService.removeContact(accountId, contactUri, ban = false)
            markGone()
        }
    }

    /**
     * Start or open a conversation with the current contact.
     *
     * @return The conversation URI, or null if no contact is loaded.
     */
    suspend fun startConversation(): String? {
        val accountId = currentAccountId ?: return null
        val contactUri = currentContactUri ?: return null
        return try {
            val conversation = conversationFacade.startConversation(accountId, contactUri)
            conversation.uri.uri
        } catch (e: Exception) {
            null
        }
    }

    fun leaveConversation() {
        val accountId = currentAccountId ?: return
        val swarmId = _state.value.swarmId.takeIf { it.isNotEmpty() } ?: return
        scope.launch {
            conversationFacade.removeConversation(accountId, Uri(Uri.SWARM_SCHEME, swarmId))
            markGone()
        }
    }

    /**
     * Add a member, given either a 40-hex account id or a registered name.
     *
     * The daemon only accepts the id. Given anything else it logs `addConversationMember:
     * invalid contact URI` and returns, with no error callback, so the caller cannot tell a
     * rejected add from an accepted one. A name is therefore resolved against the name server
     * here first — the same lookup the search field already does, which is why typing a name
     * worked there and not here.
     *
     * Reports through [ContactDetailsState.addMemberResult]; the dialog stays open until this
     * reaches [AddMemberResult.Added].
     */
    fun addMember(memberUri: String) {
        val accountId = currentAccountId ?: return
        val swarmId = _state.value.swarmId.takeIf { it.isNotEmpty() } ?: return
        val typed = memberUri.trim()
        if (typed.isEmpty()) return

        // An id, with or without a scheme, goes straight through: no round trip to ask the name
        // server about something it was never told.
        if (Uri.fromString(typed).isHexId) {
            conversationFacade.addConversationMember(accountId, swarmId, typed)
            _state.value = _state.value.copy(addMemberResult = AddMemberResult.Added)
            return
        }

        _state.value = _state.value.copy(addMemberResult = AddMemberResult.Working)
        scope.launch {
            // findRegistrationByName suspends on a flow until the daemon answers, and nothing
            // answers when the network is gone, so it needs a bound of its own.
            val found = withTimeoutOrNull(NAME_LOOKUP_TIMEOUT_MS) {
                accountService.findRegistrationByName(accountId, "", typed)
            }
            val result = when {
                found == null -> AddMemberResult.LookupFailed
                found.state == LookupState.Success && found.address.isNotEmpty() -> {
                    conversationFacade.addConversationMember(accountId, swarmId, found.address)
                    AddMemberResult.Added
                }
                found.state == LookupState.Success -> {
                    // Success with no address should not happen; treat it as not found rather
                    // than handing the daemon an empty string, which it would reject the same
                    // silent way as the name did.
                    AddMemberResult.NotFound
                }
                found.state == LookupState.NotFound || found.state == LookupState.Invalid ->
                    AddMemberResult.NotFound
                else -> AddMemberResult.LookupFailed
            }
            _state.value = _state.value.copy(addMemberResult = result)
        }
    }

    /** Put the add dialog back to its resting state, on dismissal or after a shown error. */
    fun clearAddMemberResult() {
        if (_state.value.addMemberResult != AddMemberResult.Idle) {
            _state.value = _state.value.copy(addMemberResult = AddMemberResult.Idle)
        }
    }

    /**
     * Block a member: in a swarm this *is* `removeConversationMember`. The daemon votes to kick
     * and, for an admin, resolves the vote as a ban and disconnects the peer — there is no
     * separate ban call and no ban flag.
     *
     * The row stays in the list, marked blocked, because that is the only place [unbanMember]
     * can be reached from; dropping it here would make the ban irreversible from the UI.
     */
    fun removeMember(memberUri: String) {
        val accountId = currentAccountId ?: return
        val swarmId = _state.value.swarmId.takeIf { it.isNotEmpty() } ?: return
        conversationFacade.removeConversationMember(accountId, swarmId, memberUri)
        setMemberRole(memberUri, MemberRole.BLOCKED)
    }

    /**
     * Unblock a member. Also not its own daemon call: `addConversationMember` on a banned member
     * is routed to the unban vote (`Conversation::addMember` → `voteUnban`), which only an admin
     * can resolve — and these actions are only offered to admins.
     */
    fun unbanMember(memberUri: String) {
        val accountId = currentAccountId ?: return
        val swarmId = _state.value.swarmId.takeIf { it.isNotEmpty() } ?: return
        conversationFacade.addConversationMember(accountId, swarmId, memberUri)
        setMemberRole(memberUri, MemberRole.MEMBER)
    }

    /**
     * Show the new role straight away. The daemon confirms it with a member event, but that
     * arrives after the commit is announced, which is too slow to feel like a response.
     */
    private fun setMemberRole(memberUri: String, role: MemberRole) {
        _state.value = _state.value.copy(
            memberRoles = _state.value.memberRoles + (memberUri to role),
            memberUris = if (memberUri in _state.value.memberUris) {
                _state.value.memberUris
            } else {
                _state.value.memberUris + memberUri
            },
        )
    }

    /**
     * Rename a swarm group (admin only — the daemon rejects this call otherwise).
     */
    fun updateGroupTitle(title: String) {
        val accountId = currentAccountId ?: return
        val swarmId = _state.value.swarmId.takeIf { it.isNotEmpty() } ?: return
        conversationFacade.updateConversationTitle(accountId, swarmId, title)
        _state.value = _state.value.copy(groupTitle = title)
    }

    /**
     * Update a swarm group's avatar (admin only — the daemon rejects this call otherwise).
     */
    /**
     * Set a group or feed's photo (admin only; the daemon enforces it), or clear it with null.
     *
     * Scaled first, to 512 on the longest side, exactly as the 1:1 path in [setContactAvatar]
     * already does and as the reference does for this very case
     * (`createScaledBitmap(source, 512).compress(JPEG, 90)` in its avatar dialog). This used to
     * send the picked file's raw bytes: a phone photo is several megabytes, base64 adds a third
     * more, and the result goes into the swarm's git history as a conversation-info commit.
     */
    fun updateGroupAvatar(avatarBytes: ByteArray?) {
        val accountId = currentAccountId ?: return
        val swarmId = _state.value.swarmId.takeIf { it.isNotEmpty() } ?: return
        val scaled = avatarBytes?.let { net.jami.ui.utils.scaleImageBytes(it, 512) }
        conversationFacade.updateConversationAvatar(accountId, swarmId, scaled)
        _state.value = _state.value.copy(groupAvatarBytes = scaled)
    }

    /**
     * Call this 1:1 peer [name] on this device, or go back to their own name with null or blank
     * (jami-client-android: rename / reset in the conversation details). Their photo stays.
     */
    fun setContactName(name: String?) {
        val contact = currentContact ?: return
        saveContactProfile(contact, name?.trim()?.takeIf { it.isNotEmpty() }, contact.customProfile.avatar)
    }

    /**
     * Give this 1:1 peer a photo of your own ([imageBytes], any size: scaled here like every
     * avatar), or go back to theirs with null. Their name stays.
     */
    fun setContactAvatar(imageBytes: ByteArray?) {
        val contact = currentContact ?: return
        val scaled = imageBytes?.let { net.jami.ui.utils.scaleImageBytes(it, 512) }
        saveContactProfile(contact, contact.customProfile.displayName, scaled)
    }

    private fun saveContactProfile(contact: Contact, name: String?, avatar: ByteArray?) {
        val accountId = currentAccountId ?: return
        val effective = contactService.saveCustomProfile(accountId, contact, name, avatar)
        currentProfile = effective
        _state.value = _state.value.copy(
            displayName = effective.displayName?.takeIf { it.isNotBlank() } ?: contact.displayUsername,
            // Set, not merged: removing your own photo of a peer who has none must clear it.
            avatarBytes = effective.avatar,
            customName = contact.customProfile.displayName.orEmpty(),
            hasCustomAvatar = contact.customProfile.avatar != null,
            // The member list names this peer too (its keys are member URIs, any form).
            memberNames = _state.value.memberNames + _state.value.memberUris
                .filter { net.jami.model.Uri.fromString(it).rawRingId == contact.uri.rawRingId }
                .associateWith { contact.displayUsername },
        )
    }

    /**
     * Mark the subject of this screen as gone, so the host navigates back.
     *
     * Without this the screen stayed open on a conversation that had just been deleted — the
     * delete appeared to do nothing, and every action on it afterwards addressed a contact the
     * daemon no longer had.
     */
    private fun markGone() {
        _state.value = _state.value.copy(isGone = true)
    }

    /**
     * Refresh the displayed contact from the cache (presence/profile changes).
     *
     * Names come from [currentProfile] first; the avatar is only ever replaced by a newer one,
     * never cleared — [loadContact] reads it from the vCard on disk, which no refresh re-reads.
     *
     * The contact may be missing from [ContactService]'s cache: that cache is filled lazily and
     * is keyed by the full URI string, while the peer this screen was opened on comes from the
     * conversation's own member list. Bailing out when it is absent is what kept a vCard that
     * arrived while the screen was open from ever being shown — the name only appeared after
     * closing and reopening the screen (seen on a device 2026-11-07). The profile alone is
     * enough to update the header, so each field now falls back to what is already displayed.
     */
    private fun refreshContact() {
        val contactUri = currentContactUri ?: return
        val accountId = currentAccountId ?: return
        val contact = contactService.findContactInCache(accountId, contactUri)
        val current = _state.value
        _state.value = current.copy(
            displayName = currentProfile?.displayName?.takeIf { it.isNotBlank() }
                ?: contact?.displayUsername ?: current.displayName,
            username = contact?.username ?: current.username,
            avatarBytes = currentProfile?.avatar ?: current.avatarBytes,
            isBlocked = contact?.let { it.status == Contact.Status.BLOCKED } ?: current.isBlocked,
        )
    }

    /**
     * Cancel the coroutine scope when this ViewModel is no longer needed.
     */
    public override fun onCleared() {
        scope.cancel()
    }
}
