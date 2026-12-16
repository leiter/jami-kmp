package net.jami.services

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.model.CollaborativeDocument
import net.jami.model.ConfigKey
import net.jami.model.SwarmMessage
import net.jami.repository.DraftRepository
import net.jami.testAudioRecorderService
import net.jami.ui.viewmodel.ChatViewModel
import net.jami.ui.viewmodel.MessageType
import net.jami.viewmodel.makeSendQueue
import net.jami.viewmodel.makeTestServiceStack
import net.jami.viewmodel.viewModelScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A document shared into the open chat shows at once, for the person it is shared with and for
 * its creator. Found on device (2026-12-16): the live message path built the announcement as an
 * empty row, so the document appeared only after leaving and reopening the chat.
 */
class LiveDocumentAnnouncementTest {

    private companion object {
        const val ACC = "acc1"
        const val CONV = "conv1"
        const val ME = "me"
        const val BOB = "bob"
        const val DOC = "doc1"
    }

    private suspend fun TestScope.openChatAndAnnounce(author: String, typeInBody: Boolean = false): ChatViewModel {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf(ACC)
        stub.accountDetails[ACC] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to "RING",
            ConfigKey.ACCOUNT_USERNAME.key to ME,
        )
        stub.conversations[ACC] = listOf(CONV)
        stub.conversationInfo[CONV] = mapOf("mode" to "0")
        stub.conversationMembers[CONV] = listOf(
            mapOf("uri" to ME, "role" to "admin"),
            mapOf("uri" to BOB, "role" to "member"),
        )
        val runtime = StubDeviceRuntimeService()
        val stack = makeTestServiceStack(stub, this, deviceRuntimeService = runtime)
        val queue = makeSendQueue(stub, stack.accountService, stack.conversationFacade, this)
        stack.accountService.loadAccounts()
        advanceUntilIdle()
        stack.conversationFacade.onConversationReady(ACC, CONV)
        advanceUntilIdle()

        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            stack.conversationFacade, stack.accountService, runtime,
            DraftRepository(InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(), queue, vmScope,
        )
        vm.loadConversation(CONV)
        advanceUntilIdle()
        stack.conversationFacade.onSwarmLoaded(1L, ACC, CONV, emptyList())
        stack.accountService.resolveSwarmLoaded(1L, ACC, CONV, emptyList())
        advanceUntilIdle()

        val body = mapOf(
            "author" to author, "uri" to DOC, "displayName" to "Notes",
            "mimeType" to CollaborativeDocument.MIME_RICH_TEXT, "timestamp" to "1",
        )
        stack.conversationFacade.onMessageReceived(
            ACC, CONV,
            SwarmMessage(
                id = "m1",
                type = if (typeInBody) "" else CollaborativeDocument.COMMIT_TYPE,
                linearizedParent = "",
                body = if (typeInBody) body + ("type" to CollaborativeDocument.COMMIT_TYPE) else body,
            ),
        )
        advanceUntilIdle()
        return vm
    }

    private fun ChatViewModel.assertDocumentRow(outgoing: Boolean) {
        val item = assertNotNull(state.value.messages.firstOrNull { it.id == "m1" })
        assertEquals(MessageType.CollabDoc, item.type)
        assertEquals(DOC, item.documentId)
        assertEquals("Notes", item.text)
        assertEquals(outgoing, item.isOutgoing)
        assertEquals(1, state.value.messages.count { it.id == "m1" })
    }

    @Test
    fun aDocumentSharedWithMeShowsInTheOpenChat() = runTest {
        openChatAndAnnounce(author = BOB).assertDocumentRow(outgoing = false)
    }

    @Test
    fun aDocumentICreateShowsInTheOpenChat() = runTest {
        openChatAndAnnounce(author = ME).assertDocumentRow(outgoing = true)
    }

    @Test
    fun theTypeMayComeInTheBody() = runTest {
        openChatAndAnnounce(author = BOB, typeInBody = true).assertDocumentRow(outgoing = false)
    }
}
