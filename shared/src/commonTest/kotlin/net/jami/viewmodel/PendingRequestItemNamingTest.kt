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

import net.jami.model.Account
import net.jami.model.Conversation
import net.jami.model.Profile
import net.jami.model.Uri
import net.jami.ui.viewmodel.PendingRequestItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What an invitation is called, and that both paths agree.
 *
 * A feed invitation is to the feed, not to whoever sent it — which is how the reference names
 * one: `ActionHelper.launchAcceptInvitation` takes the conversation's title for a feed and the
 * contact's username for anything else. Ours showed the inviter for both; on a Pixel 2 an
 * invitation to the feed "Chips Test" read "unitedhumans" and their fingerprint (2026-12-29).
 *
 * The item was built in two places that had drifted: the home screen's copy in
 * `ConversationsViewModel` never set `isFeed` at all, so on that list — the one actually on
 * screen — nothing could be recognised as a feed. Both now go through one builder, and these
 * tests exercise that builder rather than either caller.
 */
class PendingRequestItemNamingTest {

    private companion object {
        const val ACC = "acc1"
        const val CONV = "1f7810e489abfc640d6dd9670f60e8086ade70fc"
        const val INVITER = "d9f8c7f0bf768178542d402c6ae233072bfff6df"
        const val INVITER_NAME = "peace4us"
        const val FEED_TITLE = "Chips Test"
        /** Daemon conversation modes: 2 = invites-only group, 5 = feed. */
        const val MODE_GROUP = "2"
        const val MODE_FEED = "5"
    }

    private fun daemonRequest(mode: String, title: String? = null): Map<String, String> =
        buildMap {
            put("id", CONV)
            put("from", INVITER)
            put("mode", mode)
            if (title != null) put("title", title)
        }

    private fun account(): Account = Account(ACC).also { account ->
        account.getContactFromCache(Uri.fromId(INVITER)).username = INVITER_NAME
    }

    // ---- the daemon-poll path -------------------------------------------------------------

    @Test
    fun aFeedInvitationIsNamedByItsFeed() {
        val item = PendingRequestItem
            .fromDaemonRequest(ACC, account(), daemonRequest(MODE_FEED, FEED_TITLE))

        assertEquals(FEED_TITLE, item?.displayName)
        assertTrue(item!!.isFeed)
        // The inviter is still carried, so accepting and blocking still act on a person.
        assertEquals(INVITER, item.ringId)
    }

    @Test
    fun anOrdinaryInvitationIsNamedByWhoSentIt() {
        val item = PendingRequestItem
            .fromDaemonRequest(ACC, account(), daemonRequest(MODE_GROUP, "ignored"))

        assertEquals(INVITER_NAME, item?.displayName)
        assertFalse(item!!.isFeed)
    }

    /**
     * Whether the daemon sends a `title` for a feed request was never established — the one
     * live invitation on the devices came through the in-memory path, so this branch was never
     * exercised there. Untitled must fall back to the inviter, not to a bare swarm id.
     */
    @Test
    fun anUntitledFeedInvitationFallsBackToTheInviterRatherThanASwarmId() {
        val item = PendingRequestItem
            .fromDaemonRequest(ACC, account(), daemonRequest(MODE_FEED))

        assertEquals(INVITER_NAME, item?.displayName)
        assertTrue(item!!.isFeed)
    }

    @Test
    fun anEntryWithNoSenderIsNotAnInvitation() {
        assertNull(
            PendingRequestItem.fromDaemonRequest(ACC, account(), mapOf("id" to CONV))
        )
        assertNull(
            PendingRequestItem.fromDaemonRequest(ACC, account(), mapOf("from" to INVITER))
        )
    }

    // ---- the in-memory path ---------------------------------------------------------------

    private fun pendingConversation(mode: Conversation.Mode, title: String?): Conversation {
        val account = account()
        val conv = account.newSwarm(CONV, Conversation.Mode.Request)
        conv.requestMode = mode
        if (title != null) conv.setProfile(Profile(title, null))
        conv.addContact(account.getContactFromCache(Uri.fromId(INVITER)))
        return conv
    }

    @Test
    fun aPendingFeedIsNamedByItsTitleToo() {
        val conv = pendingConversation(Conversation.Mode.Feed, FEED_TITLE)

        val item = PendingRequestItem.fromPending(ACC, conv)

        assertEquals(FEED_TITLE, item?.displayName)
        assertTrue(item!!.isFeed)
    }

    /**
     * `Conversation.title` already falls back to the single other member, so an untitled feed
     * reads as its inviter without the builder doing anything special — pinned because that
     * fallback is what makes the feed branch safe to take unconditionally.
     */
    @Test
    fun aPendingUntitledFeedReadsAsItsInviter() {
        val conv = pendingConversation(Conversation.Mode.Feed, title = null)

        assertEquals(INVITER_NAME, PendingRequestItem.fromPending(ACC, conv)?.displayName)
    }

    @Test
    fun aPendingGroupIsNamedByWhoSentIt() {
        val conv = pendingConversation(Conversation.Mode.InvitesOnly, FEED_TITLE)

        val item = PendingRequestItem.fromPending(ACC, conv)

        assertEquals(INVITER_NAME, item?.displayName)
        assertFalse(item!!.isFeed)
    }

    @Test
    fun aPendingConversationWithNoContactIsNotAnInvitation() {
        val conv = account().newSwarm(CONV, Conversation.Mode.Request)

        assertNull(PendingRequestItem.fromPending(ACC, conv))
    }
}
