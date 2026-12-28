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

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.model.ConfigKey
import net.jami.services.StubDaemonBridge
import net.jami.services.StubDeviceRuntimeService
import net.jami.ui.viewmodel.AddMemberResult
import net.jami.ui.viewmodel.ContactDetailsViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Adding a swarm member by registered name.
 *
 * The daemon's `addConversationMember` takes a 40-hex account id and nothing else. Handed a
 * registered name it logs `addConversationMember: invalid contact URI` and returns, with no
 * error callback — so on a device (2026-12-28) typing a name closed the dialog, added nobody
 * and said nothing. The name is now resolved against the name server first, the way the search
 * field already did, and the outcome is reported.
 */
open class AddMemberByNameTest {

    private companion object {
        const val ACC = "acc1"
        const val CONV = "conv1"
        const val ME = "me"
        /** A real id is 40 hex characters; anything else must go through the name server. */
        const val BOB_ID = "d9f8c7f0bf768178542d402c6ae233072bfff6df"
        const val BOB_NAME = "peace4us"
    }

    private suspend fun TestScope.viewModel(
        lookups: Map<String, Int> = emptyMap(),
    ): Pair<ContactDetailsViewModel, StubDaemonBridge> {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf(ACC)
        stub.accountDetails[ACC] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to "RING",
            ConfigKey.ACCOUNT_USERNAME.key to ME,
        )
        stub.conversations[ACC] = listOf(CONV)
        // "2" = invites-only group, so the member section applies.
        stub.conversationInfo[CONV] = mapOf("mode" to "2")
        stub.conversationMembers[CONV] = listOf(mapOf("uri" to ME, "role" to "admin"))
        lookups.forEach { (name, state) -> stub.lookupNameResults[name] = state }

        val accountService = makeAccountService(stub, this)
        // The stub only calls back when something wires it to the service; nothing does by
        // default, so without this every lookup would simply time out and every case below
        // would read as LookupFailed.
        stub.onLookupNameCallback = { accountId, state, address, name, query ->
            accountService.onRegisteredNameFound(accountId, state, address, name, query)
        }
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)
        accountService.loadAccounts()
        advanceUntilIdle()
        facade.onConversationReady(ACC, CONV)
        advanceUntilIdle()

        val vm = ContactDetailsViewModel(
            accountService, contactService, facade, StubDeviceRuntimeService(), viewModelScope()
        )
        vm.loadContact(CONV)
        advanceUntilIdle()
        return vm to stub
    }

    @Test
    fun anAccountIdIsAddedWithoutAskingTheNameServer() = runTest {
        val (vm, stub) = viewModel()

        vm.addMember(BOB_ID)
        advanceUntilIdle()

        assertTrue((CONV to BOB_ID) in stub.addedConversationMembers)
        assertEquals(AddMemberResult.Added, vm.state.value.addMemberResult)
    }

    /** The bug: this used to reach the daemon verbatim and be dropped. */
    @Test
    fun aRegisteredNameIsResolvedBeforeItReachesTheDaemon() = runTest {
        val (vm, stub) = viewModel(lookups = mapOf(BOB_NAME to 0))

        vm.addMember(BOB_NAME)
        advanceUntilIdle()

        assertEquals(AddMemberResult.Added, vm.state.value.addMemberResult)
        // Whatever was added, it was not the name.
        assertTrue(
            stub.addedConversationMembers.none { it.second == BOB_NAME },
            "the raw name was handed to the daemon: ${stub.addedConversationMembers}",
        )
        assertEquals(1, stub.addedConversationMembers.size)
    }

    @Test
    fun anUnknownNameAddsNobodyAndSaysSo() = runTest {
        // 2 = NotFound.
        val (vm, stub) = viewModel(lookups = mapOf("nosuchname" to 2))

        vm.addMember("nosuchname")
        advanceUntilIdle()

        assertEquals(AddMemberResult.NotFound, vm.state.value.addMemberResult)
        assertTrue(stub.addedConversationMembers.isEmpty())
    }

    @Test
    fun aNameServerErrorIsReportedAsRetryableRatherThanAsABadName() = runTest {
        // 3 = NetworkError. Telling this apart from NotFound is the difference between "you
        // typed it wrong" and "try again", and only one of those is worth acting on.
        val (vm, stub) = viewModel(lookups = mapOf(BOB_NAME to 3))

        vm.addMember(BOB_NAME)
        advanceUntilIdle()

        assertEquals(AddMemberResult.LookupFailed, vm.state.value.addMemberResult)
        assertTrue(stub.addedConversationMembers.isEmpty())
    }

    @Test
    fun blankInputDoesNothingAtAll() = runTest {
        val (vm, stub) = viewModel()

        vm.addMember("   ")
        advanceUntilIdle()

        assertEquals(AddMemberResult.Idle, vm.state.value.addMemberResult)
        assertTrue(stub.addedConversationMembers.isEmpty())
    }

    @Test
    fun clearingPutsTheDialogBackToRest() = runTest {
        val (vm, _) = viewModel(lookups = mapOf("nosuchname" to 2))

        vm.addMember("nosuchname")
        advanceUntilIdle()
        assertEquals(AddMemberResult.NotFound, vm.state.value.addMemberResult)

        vm.clearAddMemberResult()
        assertEquals(AddMemberResult.Idle, vm.state.value.addMemberResult)
    }
}
