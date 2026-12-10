/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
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

import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.jami.model.CollaborativeDocument
import net.jami.model.ConfigKey
import net.jami.model.ConversationPermission
import net.jami.model.SwarmMessage
import net.jami.model.Uri
import net.jami.repository.DraftRepository
import net.jami.testAudioRecorderService
import net.jami.ui.viewmodel.ChatDocumentEvent
import net.jami.ui.viewmodel.ChatViewModel
import net.jami.ui.viewmodel.CollabDocumentsEvent
import net.jami.ui.viewmodel.CollabDocumentsViewModel
import net.jami.ui.viewmodel.MessageType
import net.jami.viewmodel.TestServiceStack
import net.jami.viewmodel.makeTestServiceStack
import net.jami.viewmodel.viewModelScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The documents list (details tab) and the announcement in the chat. */
class CollabDocumentsUiTest {

    private companion object {
        const val ACC = "acc1"
        const val CONV = "conv1"
        const val ME = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val BOB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
    }

    private class Env(val stack: TestServiceStack, val collab: CollaborationService)

    private suspend fun TestScope.setUp(): Env {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf(ACC)
        stub.accountDetails[ACC] = mapOf(ConfigKey.ACCOUNT_TYPE.key to "RING", ConfigKey.ACCOUNT_USERNAME.key to ME)
        stub.conversations[ACC] = listOf(CONV)
        stub.conversationInfo[CONV] = mapOf("mode" to "2")
        stub.conversationMembers[CONV] = listOf(ME, BOB, "c".repeat(40)).map { mapOf("uri" to it, "role" to "member") }
        val stack = makeTestServiceStack(stub, viewModelScope())
        stack.accountService.loadAccounts()
        advanceUntilIdle()
        stack.conversationFacade.onConversationReady(ACC, CONV)
        advanceUntilIdle()
        val collab = CollaborationService(stub, stack.accountService, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        return Env(stack, collab)
    }

    private fun Env.grant(vararg permissions: ConversationPermission) {
        stack.conversationFacade.getConversation(ACC, Uri(Uri.SWARM_SCHEME, CONV))!!
            .setPermissions(permissions.map { it.key })
    }

    private fun Env.documentsViewModel(scope: kotlinx.coroutines.CoroutineScope) =
        CollabDocumentsViewModel(collab, stack.accountService, stack.conversationFacade, scope)

    // ==================== Documents list ====================

    @Test
    fun listsDocumentsAndOnlyTheAuthorMayRetireOne() = runTest {
        val env = setUp()
        env.stack.stub.collabDocuments["$ACC:$CONV"] = mutableListOf(
            mapOf("id" to "mine", "displayName" to "Mine", "author" to ME, "timestamp" to "10"),
            mapOf("id" to "bobs", "displayName" to "", "author" to BOB, "timestamp" to "5", "storedLocally" to "false"),
        )
        val vm = env.documentsViewModel(viewModelScope())
        vm.load(CONV)
        advanceUntilIdle()

        val rows = vm.state.value.documents
        assertFalse(vm.state.value.isLoading)
        assertEquals(listOf("mine", "bobs"), rows.map { it.id })
        assertTrue(rows[0].canRemoveEverywhere)
        assertFalse(rows[1].canRemoveEverywhere, "the daemon refuses anyone but the author")
        assertFalse(rows[1].storedLocally)
        assertEquals(10_000L, rows[0].timestamp, "seconds become milliseconds")
    }

    @Test
    fun theCreateButtonFollowsTheGrant() = runTest {
        val env = setUp()
        env.grant()
        val vm = env.documentsViewModel(viewModelScope())
        vm.load(CONV)
        advanceUntilIdle()
        assertFalse(vm.state.value.canCreate)

        env.grant(ConversationPermission.CreateDocument)
        advanceUntilIdle()
        assertTrue(vm.state.value.canCreate, "a role change shows the button without reopening")
    }

    @Test
    fun creatingOpensTheEditorAndRefusalSaysSo() = runTest {
        val env = setUp()
        env.grant(ConversationPermission.CreateDocument)
        val vm = env.documentsViewModel(viewModelScope())
        val events = mutableListOf<CollabDocumentsEvent>()
        vm.events.onEach { events += it }.launchIn(viewModelScope())
        vm.load(CONV)
        advanceUntilIdle()

        vm.create("Plan")
        advanceUntilIdle()
        val open = assertIs<CollabDocumentsEvent.OpenEditor>(events.single())
        assertEquals("Plan", open.name)
        assertEquals(CONV, open.conversationId)
        assertEquals(listOf("Plan"), vm.state.value.documents.map { it.name })

        env.stack.stub.collabCreateResult = ""
        vm.create("Refused")
        advanceUntilIdle()
        assertEquals(CollabDocumentsEvent.CreateFailed, events.last())
    }

    @Test
    fun theListIsRebuiltFromTheRemovalSignal() = runTest {
        val env = setUp()
        env.stack.stub.collabDocuments["$ACC:$CONV"] = mutableListOf(mapOf("id" to "d1", "displayName" to "Doc", "author" to ME))
        val vm = env.documentsViewModel(viewModelScope())
        vm.load(CONV)
        advanceUntilIdle()

        vm.remove(vm.state.value.documents.single(), everywhere = true)
        advanceUntilIdle()
        assertEquals(1, vm.state.value.documents.size, "nothing is dropped until the daemon says so")

        env.collab.onDocumentRemoved(ACC, CONV, "d1", true)
        advanceUntilIdle()
        assertTrue(vm.state.value.documents.isEmpty())
    }

    @Test
    fun aRefusedRemovalIsReported() = runTest {
        val env = setUp()
        env.stack.stub.collabDocuments["$ACC:$CONV"] = mutableListOf(mapOf("id" to "d1", "author" to ME))
        env.stack.stub.collabRemoveResult = false
        val vm = env.documentsViewModel(viewModelScope())
        val events = mutableListOf<CollabDocumentsEvent>()
        vm.events.onEach { events += it }.launchIn(viewModelScope())
        vm.load(CONV)
        advanceUntilIdle()
        vm.remove(vm.state.value.documents.single(), everywhere = true)
        advanceUntilIdle()
        assertEquals(listOf<CollabDocumentsEvent>(CollabDocumentsEvent.RemoveFailed(true)), events)
    }

    // ==================== The chat ====================

    private fun announcement(id: String, documentId: String, author: String) = SwarmMessage(
        id = id, type = CollaborativeDocument.COMMIT_TYPE, linearizedParent = "",
        body = mapOf("author" to author, "uri" to documentId, "displayName" to "Plan", "mimeType" to "text/html", "timestamp" to "1"),
    )

    private fun TestScope.chat(env: Env): ChatViewModel {
        val vmScope = viewModelScope()
        return ChatViewModel(
            env.stack.conversationFacade, env.stack.accountService, StubDeviceRuntimeService(),
            DraftRepository(InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            net.jami.viewmodel.makeSendQueue(env.stack.stub, env.stack.accountService, env.stack.conversationFacade, this),
            vmScope, collaborationService = env.collab,
        )
    }

    @Test
    fun anAnnouncementIsADocumentRowThatOpensAndFollowsRenames() = runTest {
        val env = setUp()
        env.grant(ConversationPermission.CreateDocument)
        env.stack.stub.collabDocuments["$ACC:$CONV"] = mutableListOf(mapOf("id" to "doc1", "displayName" to "Renamed plan"))
        val vm = chat(env)
        vm.loadConversation(CONV)
        runCurrent()
        val history = listOf(announcement("m1", "doc1", BOB))
        env.stack.conversationFacade.onSwarmLoaded(1L, ACC, CONV, history)
        env.stack.accountService.resolveSwarmLoaded(1L, ACC, CONV, history)
        advanceUntilIdle()

        val item = vm.state.value.messages.single { it.id == "m1" }
        assertEquals(MessageType.CollabDoc, item.type)
        assertEquals("doc1", item.documentId)
        assertEquals("Plan", item.text, "the creation name; the bubble asks for the current one")
        assertFalse(item.isEdited)
        assertFalse(vm.state.value.permissions.canDelete(MessageType.CollabDoc))
        assertTrue(vm.state.value.permissions.createDocument)
        assertEquals("Renamed plan", vm.documentName("doc1"))

        val renames = mutableListOf<String>()
        var retired = 0
        vm.documentRenames("doc1").onEach { renames += it }.launchIn(viewModelScope())
        vm.documentRetirements("doc1").onEach { retired++ }.launchIn(viewModelScope())
        advanceUntilIdle()
        env.collab.onDocumentRenamed(ACC, CONV, "doc1", "Final")
        env.collab.onDocumentRemoved(ACC, CONV, "doc1", false)
        env.collab.onDocumentRemoved(ACC, CONV, "doc1", true)
        advanceUntilIdle()
        assertEquals(listOf("Final"), renames)
        assertEquals(1, retired, "only a removal for everyone retires the announcement")

        val events = mutableListOf<ChatDocumentEvent>()
        vm.documentEvents.onEach { events += it }.launchIn(viewModelScope())
        advanceUntilIdle()
        vm.openDocument("doc1", "Final")
        vm.createDocument("New")
        advanceUntilIdle()
        assertEquals(ChatDocumentEvent.Open(ACC, CONV, "doc1", "Final"), events[0])
        assertEquals("New", assertIs<ChatDocumentEvent.Open>(events[1]).name)
    }
}
