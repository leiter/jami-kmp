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
import net.jami.ui.viewmodel.ContactDetailsViewModel
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a feed's details screen may and may not offer.
 *
 * `Conversation.Mode.isGroup` includes Feed, so `isGroup` cannot tell a feed from a group, and
 * every affordance keyed off it leaked into feeds. On a device on 2026-12-28 a feed offered
 * audio and video call buttons, "Edit group title", and "Block contact"/"Delete contact".
 *
 * The call buttons are the feed-specific one: a group call is real, an announcement space has
 * an audience and nothing to ring. Block and delete are wrong for *any* group — they act on a
 * single peer that a group does not have — so those are gated on isGroup, which covers feeds
 * by the same inclusion that caused the problem.
 */
open class FeedDetailsAffordancesTest {

    private companion object {
        const val ACC = "acc1"
        const val CONV = "conv1"
        const val ME = "me"
        const val BOB = "bob"
        /** Daemon conversation modes: 2 = invites-only group, 5 = feed. */
        const val MODE_GROUP = "2"
        const val MODE_FEED = "5"
    }

    private suspend fun TestScope.detailsFor(mode: String): ContactDetailsViewModel {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf(ACC)
        stub.accountDetails[ACC] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to "RING",
            ConfigKey.ACCOUNT_USERNAME.key to ME,
        )
        stub.conversations[ACC] = listOf(CONV)
        stub.conversationInfo[CONV] = mapOf("mode" to mode)
        stub.conversationMembers[CONV] = listOf(
            mapOf("uri" to ME, "role" to "admin"),
            mapOf("uri" to BOB, "role" to "member"),
        )
        val accountService = makeAccountService(stub, this)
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
        return vm
    }

    @Test
    fun aFeedIsRecognisedAsOne() = runTest {
        val state = detailsFor(MODE_FEED).state.value

        assertTrue(state.isFeed)
        // And it is still a group, which is exactly why isFeed had to be added: the screen
        // could not otherwise tell the two apart.
        assertTrue(state.isGroup, "a feed is a group as far as Conversation.Mode is concerned")
    }

    @Test
    fun anOrdinaryGroupIsNotAFeed() = runTest {
        val state = detailsFor(MODE_GROUP).state.value

        assertTrue(state.isGroup)
        assertFalse(state.isFeed, "a plain invites-only group must not read as a feed")
    }

    /**
     * The screen draws the call buttons behind `!state.isFeed` and the block/delete row behind
     * `!state.isGroup`. These assert the state those tests read, which is what the device
     * showed going wrong; the drawing itself is checked by eye, since a Compose test renders at
     * a window size that hides nothing.
     */
    @Test
    fun aFeedOffersNoCallButtonsAndNoContactActions() = runTest {
        val state = detailsFor(MODE_FEED).state.value

        assertTrue(state.isFeed, "gates the call buttons")
        assertTrue(state.isGroup, "gates block and delete")
    }

    /**
     * The reference has no `leave` permission at all — `ConversationActionsFragment` always
     * shows the control and calls `removeConversation`, which is what we call too. Gating ours
     * on the daemon's `leave` grant made a feed unleavable for everybody, because the daemon
     * reports no such grant on one.
     */
    @Test
    fun aFeedCanBeLeft() = runTest {
        assertTrue(detailsFor(MODE_FEED).state.value.canLeave)
    }

    @Test
    fun aGroupCanBeLeftToo() = runTest {
        assertTrue(detailsFor(MODE_GROUP).state.value.canLeave)
    }

    @Test
    fun aGroupKeepsItsCallButtonsButNotTheContactActions() = runTest {
        val state = detailsFor(MODE_GROUP).state.value

        assertFalse(state.isFeed, "a group call is real, so the buttons stay")
        assertTrue(state.isGroup, "block and delete still go, having no single peer to act on")
    }
}
