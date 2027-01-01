/*
 *  Copyright (C) 2004-2027 Savoir-faire Linux Inc.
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

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.model.ConfigKey
import net.jami.viewmodel.TestServiceStack
import net.jami.viewmodel.makeTestServiceStack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A group call does not ring anybody.
 *
 * The daemon announces it on the conversation and nothing else happens, so the "group call in
 * progress" notification is the only thing that can reach a peer whose app is in the background.
 * `showGroupCallNotification` had **no caller in production** -- the only references were in its
 * own test -- so that peer was never told at all, and the only notification they ever saw was the
 * ongoing-call one that appears once they have already joined. Reported from the device on
 * 2027-01-01 (queue entry A10).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupCallNotificationTest {

    private companion object {
        const val ACC = "acc1"
        const val ME = "me"
        const val BOB = "bob"
        const val GROUP = "group1"
        const val ONE_TO_ONE = "direct1"
    }

    /** `mode` 2 is InvitesOnly -- a group. 0 is OneToOne. */
    private suspend fun TestScope.stack(mode: String, convId: String): TestServiceStack {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf(ACC)
        stub.accountDetails[ACC] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to "RING",
            ConfigKey.ACCOUNT_USERNAME.key to ME,
        )
        stub.conversations[ACC] = listOf(convId)
        stub.conversationInfo[convId] = mapOf("mode" to mode, "title" to "thanksGroup")
        stub.conversationMembers[convId] = listOf(
            mapOf("uri" to ME, "role" to "admin"),
            mapOf("uri" to BOB, "role" to "member"),
        )
        val stack = makeTestServiceStack(stub, this)
        stack.accountService.loadAccounts()
        advanceUntilIdle()
        stack.conversationFacade.onConversationReady(ACC, convId)
        advanceUntilIdle()
        return stack
    }

    private suspend fun TestScope.group(): TestServiceStack = stack("2", GROUP)

    /** One active call, as the daemon reports it. */
    private fun call(host: String = BOB) = mapOf("id" to "conf1", "uri" to host, "device" to "dev1")

    private suspend fun TestScope.callsChange(
        stack: TestServiceStack,
        calls: List<Map<String, String>>,
        convId: String = GROUP,
    ) {
        stack.conversationFacade.onActiveCallsChanged(ACC, convId, calls)
        advanceUntilIdle()
    }

    @Test
    fun aRunningGroupCallTellsAPeerWhoIsNotLookingAtTheChat() = runTest {
        val stack = group()

        callsChange(stack, listOf(call()))

        assertEquals(listOf(GROUP), stack.notificationService.shownGroupCalls)
    }

    /**
     * Asked for explicitly on 2027-01-01: somebody reading the conversation can already see the
     * running-call banner, so a notification would only be noise. Same gate the message
     * notification uses.
     */
    @Test
    fun theChatBeingOnScreenSuppressesIt() = runTest {
        val stack = group()
        stack.accountService.getAccount(ACC)!!.getSwarm(GROUP)!!.isVisible = true

        callsChange(stack, listOf(call()))

        assertTrue(
            stack.notificationService.shownGroupCalls.isEmpty(),
            "a peer looking at the chat was notified anyway",
        )
    }

    /** And one already standing comes down when they open the chat by any other route. */
    @Test
    fun openingTheChatTakesAStandingPromptDown() = runTest {
        val stack = group()
        callsChange(stack, listOf(call()))
        assertEquals(listOf(GROUP), stack.notificationService.shownGroupCalls)

        val conversation = stack.accountService.getAccount(ACC)!!.getSwarm(GROUP)!!
        stack.conversationFacade.onConversationVisible(conversation)

        assertTrue(GROUP in stack.notificationService.removedGroupCalls)
    }

    @Test
    fun theCallEndingTakesItDown() = runTest {
        val stack = group()
        callsChange(stack, listOf(call()))

        callsChange(stack, emptyList())

        assertTrue(GROUP in stack.notificationService.removedGroupCalls)
    }

    /**
     * A 1:1 is rung by the daemon, so a join prompt there would be both wrong and a second
     * notification for the same call.
     */
    @Test
    fun aOneToOneCallGetsNoJoinPrompt() = runTest {
        val stack = stack("0", ONE_TO_ONE)

        callsChange(stack, listOf(call()), convId = ONE_TO_ONE)

        assertTrue(
            stack.notificationService.shownGroupCalls.isEmpty(),
            "a 1:1 call raised a group-call join prompt",
        )
    }

    @Test
    fun aMutedConversationGetsNoJoinPrompt() = runTest {
        val stack = group()
        stack.settingsRepository.muteConversation(GROUP)
        advanceUntilIdle()

        callsChange(stack, listOf(call()))

        assertTrue(
            stack.notificationService.shownGroupCalls.isEmpty(),
            "a muted conversation raised a join prompt",
        )
    }
}
