package net.jami.services

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.model.ConfigKey
import net.jami.model.SwarmMessage
import net.jami.model.Interaction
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
import kotlin.test.assertTrue

/**
 * A picture you send shows as a picture as soon as its message arrives, not once the peer has
 * downloaded it. Found on macOS (2026-12-11), same on every platform: the live message path built
 * file messages as empty text rows, and only the next transfer event — the peer's download
 * finishing — rebuilt them from the model.
 */
class OutgoingFilePreviewTest {

    private companion object {
        const val ACC = "acc1"
        const val CONV = "conv1"
        const val ME = "me"
        const val BOB = "bob"
        const val FILE_ID = "m1_42"
        const val PATH = "/conversation_data/conv1/m1_42.png"
    }

    private suspend fun TestScope.openChat(stub: StubDaemonBridge, runtime: StubDeviceRuntimeService): ChatViewModel {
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

        // The live echo of our own file message. The daemon already holds the whole file.
        stack.conversationFacade.onMessageReceived(
            ACC, CONV,
            SwarmMessage(
                id = "m1",
                type = "application/data-transfer+json",
                linearizedParent = "",
                body = mapOf(
                    "author" to ME, "displayName" to "photo.png", "fileId" to FILE_ID,
                    "totalSize" to "10", "timestamp" to "1",
                ),
            ),
        )
        advanceUntilIdle()
        return vm
    }

    @Test
    fun aSentPictureIsAPictureBeforeThePeerDownloadsIt() = runTest {
        val stub = StubDaemonBridge()
        stub.fileTransferInfos[FILE_ID] = FileTransferInfo(path = PATH, totalSize = 10, bytesProgress = 10)
        val runtime = StubDeviceRuntimeService()
        runtime.existingFiles += PATH

        val vm = openChat(stub, runtime)

        val item = assertNotNull(vm.state.value.messages.firstOrNull { it.id == "m1" })
        assertEquals(MessageType.Transfer, item.type)
        assertTrue(item.isPicture)
        assertTrue(item.isOutgoing)
        assertEquals(Interaction.TransferStatus.TRANSFER_FINISHED, item.transferStatus)
        assertEquals(PATH, item.destinationPath)
        assertEquals(1, vm.state.value.messages.count { it.id == "m1" })
    }
}
