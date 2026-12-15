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

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.model.ConfigKey
import net.jami.model.Conversation
import net.jami.model.SwarmMessage
import net.jami.repository.DraftRepository
import net.jami.services.InMemoryClientSettingsStore
import net.jami.services.StubDaemonBridge
import net.jami.services.StubDeviceRuntimeService
import net.jami.testAudioRecorderService
import net.jami.ui.viewmodel.ChatViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A message counts as read only while its chat is on screen. Leaving the app with a chat open
 * used to keep it "visible", so messages nobody had seen were marked read and reported as such.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatVisibilityTest {

    private class Env(val stack: TestServiceStack, val vm: ChatViewModel) {
        val conversation: Conversation
            get() = stack.accountService.getAccount(ACC)!!.getSwarm(CONV)!!
        val displayed: List<String> get() = stack.stub.displayedMessages
        val notified: List<String> get() = stack.notificationService.shownMessages
    }

    private fun text(id: String, parent: String = "") = SwarmMessage(
        id = id, type = "text/plain", linearizedParent = parent,
        body = mapOf("author" to BOB, "body" to id, "timestamp" to "1"),
    )

    private suspend fun TestScope.chat(): Env {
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
        val stack = makeTestServiceStack(stub, this)
        stack.accountService.loadAccounts()
        advanceUntilIdle()
        stack.conversationFacade.onConversationReady(ACC, CONV)
        advanceUntilIdle()
        val vmScope = viewModelScope()
        val vm = ChatViewModel(
            stack.conversationFacade, stack.accountService, StubDeviceRuntimeService(),
            DraftRepository(InMemoryClientSettingsStore(), vmScope), testAudioRecorderService(),
            makeSendQueue(stub, stack.accountService, stack.conversationFacade, this), vmScope,
        )
        return Env(stack, vm)
    }

    private suspend fun TestScope.open(env: Env) {
        env.vm.onEnter(CONV)
        env.vm.loadConversation(CONV)
        advanceUntilIdle()
        env.stack.accountService.resolveSwarmLoaded(1L, ACC, CONV, emptyList())
        advanceUntilIdle()
    }

    private suspend fun TestScope.receive(env: Env, message: SwarmMessage) {
        env.stack.conversationFacade.onMessageReceived(ACC, CONV, message)
        advanceUntilIdle()
    }

    @Test
    fun aMessageInTheOpenChatIsRead() = runTest {
        val env = chat()
        open(env)

        receive(env, text("m1"))

        assertEquals(0, env.conversation.unreadMessageCount())
        assertEquals(listOf("m1"), env.displayed)
    }

    @Test
    fun aMessageWhileTheAppIsAwayStaysUnreadUntilTheReturn() = runTest {
        val env = chat()
        open(env)
        env.vm.onLeave()

        receive(env, text("m1"))
        receive(env, text("m2", "m1"))
        assertEquals(2, env.conversation.unreadMessageCount())
        assertEquals(emptyList(), env.displayed, "no read receipt for a message nobody saw")

        env.vm.onEnter(CONV)
        advanceUntilIdle()
        assertEquals(0, env.conversation.unreadMessageCount())
        assertEquals(listOf("m2"), env.displayed)
    }

    /** The history load can outlast the visit; finishing must not mark anything read. */
    @Test
    fun leavingDuringTheHistoryLoadReadsNothing() = runTest {
        val env = chat()
        env.vm.onEnter(CONV)
        env.vm.loadConversation(CONV)
        advanceUntilIdle()
        env.vm.onLeave()
        receive(env, text("m1"))

        env.stack.accountService.resolveSwarmLoaded(1L, ACC, CONV, emptyList())
        advanceUntilIdle()

        assertEquals(1, env.conversation.unreadMessageCount())
        assertEquals(emptyList(), env.displayed)
    }

    /** The user is looking at the message already; once they leave, it must notify again. */
    @Test
    fun onlyAChatThatIsNotOnScreenIsNotified() = runTest {
        val env = chat()
        open(env)
        receive(env, text("m1"))
        assertEquals(emptyList(), env.notified)

        env.vm.onLeave()
        receive(env, text("m2", "m1"))
        assertEquals(listOf(CONV), env.notified)
    }

    @Test
    fun closingTheScreenHidesTheChatAtOnce() = runTest {
        val env = chat()
        open(env)
        assertTrue(env.conversation.isVisible)

        env.vm.onCleared()

        assertFalse(env.conversation.isVisible)
    }

    private companion object {
        const val ACC = "acc1"
        const val CONV = "c0ffee"
        const val ME = "aaaa"
        const val BOB = "bbbb"
    }
}
