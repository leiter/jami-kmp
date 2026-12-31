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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import net.jami.model.AccountConfig
import net.jami.model.ConfigKey
import net.jami.model.Conversation
import net.jami.model.Uri
import net.jami.testHardwareService
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A page of swarm history has exactly one completion path — `resolveSwarmLoaded`, and only when the
 * daemon's callback still resolves to a cached swarm. A callback that never arrives, or that
 * arrives after the account was switched or the conversation dropped from the cache, used to leave
 * `loadMore` awaiting forever. The chat screen binds its loading spinner straight to that wait, so
 * the visible result was a refresh indicator that never stopped and could not be retried.
 */
class HistoryLoadTimeoutTest {

    private fun TestScope.serviceScope(): CoroutineScope =
        CoroutineScope(coroutineContext + SupervisorJob())

    private fun TestScope.accountService(stub: StubDaemonBridge) =
        AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), serviceScope())

    private fun stubWithAccount(): StubDaemonBridge = StubDaemonBridge().apply {
        accountIds = listOf("acc1")
        accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
    }

    /** A bare conversation, deliberately not in any account's cache — see the success case. */
    private fun conversation() =
        Conversation("acc1", Uri(Uri.SWARM_SCHEME, "conv1"), Conversation.Mode.OneToOne)

    @Test
    fun aLoadWhoseCallbackNeverArrivesGivesUpInsteadOfHangingForever() = runTest {
        val stub = stubWithAccount()
        val service = accountService(stub)
        val conv = conversation()

        // Nothing will ever call resolveSwarmLoaded for this one.
        val load = async { service.loadMore(conv) }
        // runCurrent, not advanceUntilIdle: the test clock is virtual, and advancing to idle would
        // jump straight past the timeout being tested.
        runCurrent()
        assertTrue(load.isActive, "it should still be waiting before the timeout elapses")

        advanceTimeBy(31_000)
        val result = withTimeoutOrNull(5_000) { load.await() }

        assertNotNull(result, "the load never returned, so the spinner would never have stopped")
    }

    @Test
    fun aLoadThatTimedOutCanBeRetried() = runTest {
        val stub = stubWithAccount()
        val service = accountService(stub)
        val conv = conversation()

        val first = async { service.loadMore(conv) }
        runCurrent()
        advanceTimeBy(31_000)
        withTimeoutOrNull(5_000) { first.await() }

        val requestsAfterFirst = stub.loadConversationCalls.size

        // The abandoned deferred must not be left parked on the conversation, or the retry would
        // await the dead one instead of asking the daemon again.
        val second = async { service.loadMore(conv) }
        runCurrent()

        assertTrue(
            stub.loadConversationCalls.size > requestsAfterFirst,
            "a retry after a timeout has to reach the daemon again",
        )
        advanceTimeBy(31_000)
        withTimeoutOrNull(5_000) { second.await() }
    }

    @Test
    fun aLoadThatAnswersInTimeReturnsItsConversation() = runTest {
        val stub = stubWithAccount()
        val service = accountService(stub)
        service.loadAccounts()
        advanceUntilIdle()

        // resolveSwarmLoaded completes the wait only for a conversation it can find on the
        // account, so the success path has to use that one rather than a bare instance. That
        // lookup failing is itself the hang this fix is about.
        val account = service.getAccount("acc1")
        assertNotNull(account, "the stub account should have loaded")
        val conv = account.newSwarm("conv1", Conversation.Mode.OneToOne)

        val load = async { service.loadMore(conv) }
        runCurrent()

        service.resolveSwarmLoaded(1L, "acc1", "conv1", emptyList())
        advanceUntilIdle()

        assertNotNull(
            withTimeoutOrNull(5_000) { load.await() },
            "a callback that arrives in time must still resolve the wait",
        )
    }
}
