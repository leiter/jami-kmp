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
package net.jami.viewmodel

import net.jami.testAudioRecorderService

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.jami.services.StubDaemonBridge
import net.jami.services.StubDeviceRuntimeService
import net.jami.ui.viewmodel.ChatViewModel
import net.jami.ui.viewmodel.DeliveryStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.jami.services.expect.AudioRecorderService

class ChatViewModelTest {

    private fun makeVm(
        stub: StubDaemonBridge,
        scope: kotlinx.coroutines.test.TestScope
    ): ChatViewModel {
        val accountService = makeAccountService(stub, scope)
        val contactService = makeContactService(stub, accountService, scope)
        val callService = makeCallService(stub, accountService, scope = scope)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, scope)
        // The ViewModel's own collectors must not be children of the TestScope either, or
        // runTest waits on them and fails with UncompletedCoroutinesError after a minute.
        val vmScope = scope.viewModelScope()
        return ChatViewModel(facade, accountService, StubDeviceRuntimeService(), net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(), makeSendQueue(stub, accountService, facade, scope), vmScope)
    }

    @Test
    fun initialStateIsEmpty() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        assertTrue(vm.state.value.messages.isEmpty())
        assertEquals("", vm.state.value.inputText)
        assertEquals("", vm.state.value.conversationTitle)
        assertFalse(vm.state.value.isLoading)
        assertFalse(vm.state.value.isSearchActive)
    }

    @Test
    fun updateInputSetsInputText() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.updateInput("Hello World")
        assertEquals("Hello World", vm.state.value.inputText)
    }

    @Test
    fun updateInputWithEmptyStringClearsText() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.updateInput("Hello")
        vm.updateInput("")
        assertEquals("", vm.state.value.inputText)
    }

    @Test
    fun sendMessageWithEmptyInputDoesNothing() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals("", vm.state.value.inputText)
        assertTrue(vm.state.value.messages.isEmpty())
    }

    @Test
    fun sendMessageWithTextClearsInput() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        prepareAccountInService(stub, accountService)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)
        val vm = ChatViewModel(facade, accountService, StubDeviceRuntimeService(), net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), viewModelScope()), testAudioRecorderService(), makeSendQueue(stub, accountService, facade, this), viewModelScope())
        vm.updateInput("Hello")
        // Load a conversation first so currentAccountId/conversationId are set
        vm.loadConversation("conv_001")
        advanceUntilIdle()
        vm.sendMessage()
        advanceUntilIdle()
        // Input cleared after send
        assertEquals("", vm.state.value.inputText)
    }

    @Test
    fun searchConversationWithEmptyQueryClearsResults() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.searchConversation("alice")
        vm.searchConversation("")
        advanceUntilIdle()
        assertEquals("", vm.state.value.searchQuery)
        assertTrue(vm.state.value.searchResults.isEmpty())
        // Clearing the text empties the results but leaves the search UI open — dismissing
        // it is a separate action, covered by closeSearchResetsSearchState.
        assertTrue(vm.state.value.isSearchActive)
    }

    @Test
    fun searchConversationWithQuerySetsSearchActive() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.searchConversation("hello")
        assertEquals("hello", vm.state.value.searchQuery)
        assertTrue(vm.state.value.isSearchActive)
    }

    @Test
    fun closeSearchResetsSearchState() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.searchConversation("hello")
        vm.closeSearch()
        assertEquals("", vm.state.value.searchQuery)
        assertTrue(vm.state.value.searchResults.isEmpty())
        assertFalse(vm.state.value.isSearchActive)
    }

    @Test
    fun loadConversationWithNoAccountDoesNotCrash() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.loadConversation("conv_001")
        advanceUntilIdle()
        // No account → early return after setting isLoading
        assertFalse(vm.state.value.isLoading)
    }

    @Test
    fun deleteMessageWithNoConversationDoesNotCrash() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.deleteMessage("msg_001")
        advanceUntilIdle()
        // No conversationId → early return, no crash
    }

    @Test
    fun editMessageWithNoConversationDoesNotCrash() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.editMessage("msg_001", "updated text")
        advanceUntilIdle()
        // No conversationId → early return, no crash
    }

    @Test
    fun sendingAnEditClearsTheComposer() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.updateInput("updated text")
        vm.editMessage("msg_001", "updated text")
        advanceUntilIdle()
        kotlin.test.assertEquals("", vm.state.value.inputText)
    }

    @Test
    fun loadMoreWithNoConversationDoesNotCrash() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)
        vm.loadMore()
        advanceUntilIdle()
        // No conversationId → early return, no crash
    }

    /**
     * The in-flight slot is claimed synchronously. It used to be set inside the launched
     * coroutine, so two scroll callbacks arriving before the dispatcher ran both passed the
     * guard and started overlapping daemon history loads.
     */
    @Test
    fun loadMoreClaimsTheInFlightSlotBeforeSuspending() = runTest {
        val stub = StubDaemonBridge()
        val vm = makeVm(stub, this)

        vm.loadMore()
        assertTrue(vm.state.value.isLoadingMore)

        advanceUntilIdle()
        assertFalse(vm.state.value.isLoadingMore)
    }

    /**
     * Deleting a contact closed the details screen but left the chat underneath it open on a
     * conversation the daemon had already dropped (seen on a device 2026-11-07). The removal
     * reaches the open chat as a ConversationRemoved event, whatever caused it — this screen,
     * the details screen, or another device.
     */
    @Test
    fun removingTheConversationMarksTheChatGone() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val account = prepareAccountInService(stub, accountService)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)

        // Without this the smartlist prune drops the conversation as unlisted by the daemon
        // and emits the very ConversationRemoved under test.
        stub.conversations[account.accountId] = listOf("1ead1ead")
        val conv = account.newSwarm("1ead1ead", net.jami.model.Conversation.Mode.OneToOne)
        conv.addContact(
            account.getContactFromCache(net.jami.model.Uri.fromId("alice")),
            net.jami.model.MemberRole.MEMBER,
        )
        account.conversationStarted(conv)

        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            facade, accountService, StubDeviceRuntimeService(),
            net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            makeSendQueue(stub, accountService, facade, this), vmScope
        )
        vm.loadConversation("1ead1ead")
        advanceUntilIdle()
        assertFalse(vm.state.value.isGone)

        facade.onConversationRemoved(account.accountId, "1ead1ead")
        advanceUntilIdle()

        assertTrue(vm.state.value.isGone)
    }

    /**
     * Losing the right to call while the chat is open must take the buttons away.
     *
     * `subscribeToPermissions` says in its own doc comment that a role change alters what this
     * account may do "without the conversation being reopened", and it does refresh
     * `state.permissions` on every `permissionsFlow` emission. But the call buttons in ChatScreen
     * are gated on `state.canCall`, which is computed once in `loadConversation` and never again —
     * so being banned from calling mid-conversation left the buttons on screen, and tapping one
     * reached a daemon that would refuse it. The same shape as the presence dot fixed earlier
     * today: the field the UI reads is not the field that gets refreshed.
     */
    @Test
    fun losingTheCallGrantWhileTheChatIsOpenTakesTheButtonsAway() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val account = prepareAccountInService(stub, accountService)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)

        stub.conversations[account.accountId] = listOf("ca11ca11")
        val conv = account.newSwarm("ca11ca11", net.jami.model.Conversation.Mode.OneToOne)
        conv.addContact(
            account.getContactFromCache(net.jami.model.Uri.fromId("alice")),
            net.jami.model.MemberRole.MEMBER,
        )
        // No grants set here: ConversationFacade re-reads them from the daemon on
        // conversationStarted, and StubDaemonBridge answers null -- unreported, which the model
        // reads as permissive. So the conversation starts permissive whatever is set before this,
        // and every change below is made after the load, where it actually takes effect.
        account.conversationStarted(conv)

        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            facade, accountService, StubDeviceRuntimeService(),
            net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            makeSendQueue(stub, accountService, facade, this), vmScope
        )
        vm.loadConversation("ca11ca11")
        advanceUntilIdle()
        assertTrue(vm.state.value.canCall, "the grant is held, so the buttons belong on screen")

        // Banned from calling, with the chat still open. Text is kept, so this is a narrowed
        // grant and not a conversation that has gone away entirely.
        conv.setPermissions(listOf(net.jami.model.ConversationPermission.Text.key))
        advanceUntilIdle()

        assertFalse(
            vm.state.value.permissions.call,
            "the permission model followed the change",
        )
        assertFalse(
            vm.state.value.canCall,
            "and so did the flag the call buttons are actually gated on",
        )
    }

    /** Regaining it puts them back, without needing the conversation reopened. */
    @Test
    fun regainingTheCallGrantRestoresTheButtons() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val account = prepareAccountInService(stub, accountService)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)

        stub.conversations[account.accountId] = listOf("ca11ca12")
        val conv = account.newSwarm("ca11ca12", net.jami.model.Conversation.Mode.OneToOne)
        conv.addContact(
            account.getContactFromCache(net.jami.model.Uri.fromId("alice")),
            net.jami.model.MemberRole.MEMBER,
        )
        account.conversationStarted(conv)

        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            facade, accountService, StubDeviceRuntimeService(),
            net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            makeSendQueue(stub, accountService, facade, this), vmScope
        )
        vm.loadConversation("ca11ca12")
        advanceUntilIdle()

        conv.setPermissions(listOf(net.jami.model.ConversationPermission.Text.key))
        advanceUntilIdle()
        assertFalse(vm.state.value.canCall, "no grant, no buttons")

        conv.setPermissions(
            listOf(
                net.jami.model.ConversationPermission.Text.key,
                net.jami.model.ConversationPermission.Call.key,
            )
        )
        advanceUntilIdle()

        assertTrue(vm.state.value.canCall, "the grant came back and so did the buttons")
    }

    /**
     * Hosting a conference is enough to place a call, so a refresh must not narrow the test to
     * the Call grant alone — the model ORs the two (`canPlaceCall`), and a refresh that checked
     * only `Call` would hide the buttons from someone entitled to host.
     */
    @Test
    fun theHostConferenceGrantAloneStillAllowsCallingAfterARefresh() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val account = prepareAccountInService(stub, accountService)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)

        stub.conversations[account.accountId] = listOf("ca11ca13")
        val conv = account.newSwarm("ca11ca13", net.jami.model.Conversation.Mode.OneToOne)
        conv.addContact(
            account.getContactFromCache(net.jami.model.Uri.fromId("alice")),
            net.jami.model.MemberRole.MEMBER,
        )
        account.conversationStarted(conv)

        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            facade, accountService, StubDeviceRuntimeService(),
            net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            makeSendQueue(stub, accountService, facade, this), vmScope
        )
        vm.loadConversation("ca11ca13")
        advanceUntilIdle()

        conv.setPermissions(listOf(net.jami.model.ConversationPermission.Text.key))
        advanceUntilIdle()
        assertFalse(vm.state.value.canCall, "narrowed to text only first, so the grant below is what restores it")

        conv.setPermissions(listOf(net.jami.model.ConversationPermission.HostConference.key))
        advanceUntilIdle()

        assertTrue(vm.state.value.canCall, "hosting a conference is its own route to a call")
    }

    /** Another conversation being removed is none of this screen's business. */
    @Test
    fun removingAnotherConversationLeavesTheChatOpen() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val account = prepareAccountInService(stub, accountService)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)

        stub.conversations[account.accountId] = listOf("1ead1ead", "beefbeef")
        account.conversationStarted(account.newSwarm("1ead1ead", net.jami.model.Conversation.Mode.OneToOne))
        account.conversationStarted(account.newSwarm("beefbeef", net.jami.model.Conversation.Mode.OneToOne))

        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            facade, accountService, StubDeviceRuntimeService(),
            net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            makeSendQueue(stub, accountService, facade, this), vmScope
        )
        vm.loadConversation("1ead1ead")
        advanceUntilIdle()

        facade.onConversationRemoved(account.accountId, "beefbeef")
        advanceUntilIdle()

        assertFalse(vm.state.value.isGone)
    }

    @Test
    fun onClearedDoesNotThrow() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)
        val vm = ChatViewModel(facade, accountService, StubDeviceRuntimeService(), net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), disposableScope()), testAudioRecorderService(), makeSendQueue(stub, accountService, facade, disposableScope()), disposableScope())
        vm.onCleared()
    }

    /**
     * The accept-an-invitation path navigated with `conversationUri.uri`, which carries the
     * `swarm:` scheme, while every other caller passes a bare id. `loadConversation` then built
     * `swarm:swarm:<id>`, found nothing, and fell back to showing the route argument as the
     * title — with no history loaded and nothing marked read. The id is now normalised, so a
     * scheme-prefixed argument resolves to the same conversation as a bare one.
     */
    @Test
    fun loadConversationAcceptsASchemePrefixedId() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val account = prepareAccountInService(stub, accountService)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)

        val conv = account.newSwarm("2cb2dbae", net.jami.model.Conversation.Mode.OneToOne)
        val alice = account.getContactFromCache(net.jami.model.Uri.fromId("alice"))
        conv.addContact(alice, net.jami.model.MemberRole.MEMBER)
        account.conversationStarted(conv)

        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            facade, accountService, StubDeviceRuntimeService(),
            net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            makeSendQueue(stub, accountService, facade, this), vmScope
        )
        vm.loadConversation("swarm:2cb2dbae")
        advanceUntilIdle()

        assertEquals(conv.title, vm.state.value.conversationTitle)
        assertEquals(alice.uri.uri, vm.state.value.peerUri)
    }

    /**
     * A freshly accepted invitation has no members yet. The header must not fall back to the
     * route argument (that is how the swarm URI ended up on screen), nor to an English literal
     * from the model: the title comes back empty with [ChatState.isTitleSyncing] set, and the
     * screen puts the localized "Syncing…" there.
     */
    @Test
    fun aSyncingConversationReportsAnEmptyTitleAndTheSyncingFlag() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val account = prepareAccountInService(stub, accountService)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)

        account.conversationStarted(
            account.newSwarm("syncingconv", net.jami.model.Conversation.Mode.Syncing)
        )

        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            facade, accountService, StubDeviceRuntimeService(),
            net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            makeSendQueue(stub, accountService, facade, this), vmScope
        )
        vm.loadConversation("syncingconv")
        advanceUntilIdle()

        assertEquals("", vm.state.value.conversationTitle, "no id, no English literal")
        assertTrue(vm.state.value.isTitleSyncing)
    }

    // ==================== Daemon delivery status (messaging plan F9) ====================

    /**
     * Sets up a chat with one outgoing message still in flight and returns its id, together with
     * the facade the daemon status callbacks go through. Time is deliberately not advanced past
     * the send watchdog, which would flip the bubble to FAILED by itself.
     */
    private fun kotlinx.coroutines.test.TestScope.chatWithPendingMessage(): Triple<ChatViewModel, net.jami.services.ConversationFacade, String> {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        prepareAccountInService(stub, accountService)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)
        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            facade, accountService, StubDeviceRuntimeService(),
            net.jami.repository.DraftRepository(net.jami.services.InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            makeSendQueue(stub, accountService, facade, this), vmScope
        )
        vm.loadConversation(CONVERSATION_ID)
        advanceUntilIdle()
        vm.updateInput("hi")
        vm.sendMessage()
        runCurrent()
        val pending = vm.state.value.messages.last { it.isOutgoing }
        // The conversation is not live in the stub, so SendQueueService holds the message in the
        // durable outbox: the bubble starts WAITING_TO_SYNC rather than SENDING. Either way it is
        // not yet a terminal state, which is all these tests need.
        assertTrue(
            pending.deliveryStatus == DeliveryStatus.WAITING_TO_SYNC ||
                pending.deliveryStatus == DeliveryStatus.SENDING
        )
        return Triple(vm, facade, pending.id)
    }

    private fun ChatViewModel.statusOf(messageId: String): DeliveryStatus =
        state.value.messages.first { it.id == messageId }.deliveryStatus

    /**
     * The daemon reports a failed send as code 4. It used to be read as INVALID (the client enum
     * listed an extra state at that index), fall through the status mapping, and leave the bubble
     * on "sending" until the local watchdog expired.
     */
    @Test
    fun aDaemonFailureMarksTheMessageFailed() = runTest {
        val (vm, facade, id) = chatWithPendingMessage()

        facade.onAccountMessageStatusChanged(TEST_ACCOUNT_ID, CONVERSATION_ID, id, PEER_URI, 4)
        runCurrent()

        assertEquals(DeliveryStatus.FAILED, vm.statusOf(id))
    }

    /** Code 5 is CANCELLED, which used to be read as FAILURE. It is also a failed send to the user. */
    @Test
    fun aCancelledSendMarksTheMessageFailed() = runTest {
        val (vm, facade, id) = chatWithPendingMessage()

        facade.onAccountMessageStatusChanged(TEST_ACCOUNT_ID, CONVERSATION_ID, id, PEER_URI, 5)
        runCurrent()

        assertEquals(DeliveryStatus.FAILED, vm.statusOf(id))
    }

    @Test
    fun theDaemonsSentAndDisplayedCodesStillMapToDeliveredAndRead() = runTest {
        val (vm, facade, id) = chatWithPendingMessage()

        facade.onAccountMessageStatusChanged(TEST_ACCOUNT_ID, CONVERSATION_ID, id, PEER_URI, 2)
        runCurrent()
        assertEquals(DeliveryStatus.DELIVERED, vm.statusOf(id))

        facade.onAccountMessageStatusChanged(TEST_ACCOUNT_ID, CONVERSATION_ID, id, PEER_URI, 3)
        runCurrent()
        assertEquals(DeliveryStatus.READ, vm.statusOf(id))
    }

    /** A late failure must not undo a delivery the user already saw. */
    @Test
    fun aFailureAfterDeliveryDoesNotDowngradeTheMessage() = runTest {
        val (vm, facade, id) = chatWithPendingMessage()

        facade.onAccountMessageStatusChanged(TEST_ACCOUNT_ID, CONVERSATION_ID, id, PEER_URI, 2)
        runCurrent()
        facade.onAccountMessageStatusChanged(TEST_ACCOUNT_ID, CONVERSATION_ID, id, PEER_URI, 4)
        runCurrent()

        assertEquals(DeliveryStatus.DELIVERED, vm.statusOf(id))
    }

    /** An unknown code from a newer daemon must leave the status alone rather than guess. */
    @Test
    fun anUnknownStatusCodeIsIgnored() = runTest {
        val (vm, facade, id) = chatWithPendingMessage()
        val before = vm.statusOf(id)

        facade.onAccountMessageStatusChanged(TEST_ACCOUNT_ID, CONVERSATION_ID, id, PEER_URI, 42)
        runCurrent()

        assertEquals(before, vm.statusOf(id))
    }

    private companion object {
        const val CONVERSATION_ID = "conv_001"
        const val PEER_URI = "peer000000000000000000000000000000000001"
    }
}
