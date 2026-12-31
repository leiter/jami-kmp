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
package net.jami.model

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Where a swarm message goes when its parent commit is not in the loaded window.
 *
 * The DAG gives no position for such a message, and it used to be put at index 0. A message that
 * arrived today then sat above all older history, and the chat screen drew a "Today" separator as
 * its very first row — older messages beneath it, today's real messages still at the bottom.
 * Swarm history is never re-sorted (`sortHistory` excludes swarms on purpose), so one such insert
 * survived every redraw until the conversation was rebuilt from scratch.
 */
class ConversationOrphanMessageTest {

    private val peer = Contact(Uri.fromString("peer000000000000000000000000000000000001"))

    private fun conversation(): Conversation =
        Conversation("acc", Uri(Uri.SWARM_SCHEME, "conv1"), Conversation.Mode.OneToOne).apply {
            addContact(peer, MemberRole.MEMBER)
        }

    private fun Interaction.swarm(id: String, parent: String?) =
        apply { setSwarmInfo("conv1", id, parent) }

    private fun message(body: String, at: Long) =
        TextMessage(peer.uri.uri, "acc", null, null, body).apply { timestamp = at }

    private fun bodies(conv: Conversation) =
        conv.getSortedHistory().filterIsInstance<TextMessage>().map { it.body }

    /** A chain that attaches normally, as the baseline the orphan cases are measured against. */
    private suspend fun conversationWithHistory(): Conversation = conversation().apply {
        addSwarmElement(message("monday", 1_000L).swarm("a", null), true)
        addSwarmElement(message("tuesday", 2_000L).swarm("b", "a"), true)
        addSwarmElement(message("wednesday", 3_000L).swarm("c", "b"), true)
    }

    @Test
    fun anOrphanFromTodayGoesToTheEndNotTheTop() = runTest {
        val conv = conversationWithHistory()

        // Parent "zz" was never loaded, so there is nothing to attach to.
        conv.addSwarmElement(message("today", 9_000L).swarm("d", "zz"), true)

        assertEquals(
            listOf("monday", "tuesday", "wednesday", "today"),
            bodies(conv),
            "the newest orphan belongs at the bottom; at the top it dragged a 'Today' separator " +
                "to the first row of the whole conversation",
        )
    }

    @Test
    fun anOrphanFromTheMiddleLandsBetweenItsNeighboursInTime() = runTest {
        val conv = conversationWithHistory()

        conv.addSwarmElement(message("tuesday afternoon", 2_500L).swarm("d", "zz"), true)

        assertEquals(listOf("monday", "tuesday", "tuesday afternoon", "wednesday"), bodies(conv))
    }

    @Test
    fun anOrphanOlderThanEverythingIsStillAllowedAtTheTop() = runTest {
        val conv = conversationWithHistory()

        conv.addSwarmElement(message("last week", 10L).swarm("d", "zz"), true)

        assertEquals(
            listOf("last week", "monday", "tuesday", "wednesday"),
            bodies(conv),
            "index 0 is right when the timestamp says so — the old code was wrong to always use it",
        )
    }

    @Test
    fun anOrphanIsKeptRatherThanDropped() = runTest {
        val conv = conversationWithHistory()

        conv.addSwarmElement(message("today", 9_000L).swarm("d", "zz"), true)

        assertTrue(
            bodies(conv).contains("today"),
            "the reference drops an unattachable message from the list; we would rather show it " +
                "in a defensible place than lose it",
        )
    }

    @Test
    fun anOrphanIntoAnEmptyConversationIsSimplyTheFirstMessage() = runTest {
        val conv = conversation()

        conv.addSwarmElement(message("hello", 5_000L).swarm("d", "zz"), true)

        assertEquals(listOf("hello"), bodies(conv))
    }

    @Test
    fun theSameOrphanTwiceIsStillOneRow() = runTest {
        val conv = conversationWithHistory()
        val orphan = message("today", 9_000L).swarm("d", "zz")

        conv.addSwarmElement(orphan, true)
        conv.addSwarmElement(orphan, true)

        assertEquals(listOf("monday", "tuesday", "wednesday", "today"), bodies(conv))
    }
}
