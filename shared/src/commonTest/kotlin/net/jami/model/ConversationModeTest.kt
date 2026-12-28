package net.jami.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The daemon's conversation-mode numbering, which is not what it looks like.
 *
 * Before `Feed` existed here, all three parsing sites in `ConversationFacade` mapped only 0..3 and
 * fell back to `OneToOne`, so a feed arriving from the daemon — mode 5 — was presented as a
 * one-to-one conversation. These tests exist so that cannot happen quietly again.
 */
class ConversationModeTest {

    @Test
    fun theDaemonsModesMapToTheRightValues() {
        assertEquals(Conversation.Mode.OneToOne, Conversation.Mode.fromDaemon("0"))
        assertEquals(Conversation.Mode.AdminInvitesOnly, Conversation.Mode.fromDaemon("1"))
        assertEquals(Conversation.Mode.InvitesOnly, Conversation.Mode.fromDaemon("2"))
        assertEquals(Conversation.Mode.Public, Conversation.Mode.fromDaemon("3"))
        assertEquals(Conversation.Mode.Feed, Conversation.Mode.fromDaemon("5"))
    }

    @Test
    fun fourIsNotAMode() {
        // The daemon does not number its modes contiguously: there is no 4. Mapping it to
        // anything would be inventing a meaning.
        assertNull(Conversation.Mode.fromDaemonOrNull(4))
    }

    @Test
    fun theLocalStatesAreNotDaemonModes() {
        // Syncing, Legacy and Request are assigned by this client and never reported by the
        // daemon, so no daemon value may resolve to one of them.
        val fromDaemon = (-1..10).mapNotNull { Conversation.Mode.fromDaemonOrNull(it) }.toSet()
        for (local in listOf(
            Conversation.Mode.Syncing, Conversation.Mode.Legacy, Conversation.Mode.Request
        )) {
            assertFalse(local in fromDaemon, "$local must not be parseable from a daemon value")
        }
    }

    @Test
    fun anUnknownModeFallsBackRatherThanThrowing() {
        // A future daemon mode must not crash the conversation list; it is logged and treated as
        // a one-to-one, which is the behaviour every call site already had.
        assertEquals(Conversation.Mode.OneToOne, Conversation.Mode.fromDaemon("99"))
        assertEquals(Conversation.Mode.OneToOne, Conversation.Mode.fromDaemon("not a number"))
        assertEquals(Conversation.Mode.OneToOne, Conversation.Mode.fromDaemon(null))
    }

    @Test
    fun aFeedIsASwarmAndAGroup() {
        assertTrue(Conversation.Mode.Feed.isSwarm)
        assertTrue(Conversation.Mode.Feed.isGroup)
        assertTrue(Conversation.Mode.Feed.isFeed)
        assertFalse(Conversation.Mode.Public.isFeed)
    }

    @Test
    fun aFeedConversationReportsItself() {
        val feed = Conversation(
            "account1", Uri.fromString("swarm:abc"), mode = Conversation.Mode.Feed
        )
        assertTrue(feed.isFeed)
        assertTrue(feed.isSwarm)

        val group = Conversation(
            "account1", Uri.fromString("swarm:def"), mode = Conversation.Mode.InvitesOnly
        )
        assertFalse(group.isFeed)
    }

    @Test
    fun aFeedIsAGroupEvenBeforeAnyoneJoins() {
        // isGroup normally also accepts "more than two members"; a freshly created feed has one,
        // and must still not be mistaken for a one-to-one.
        val feed = Conversation(
            "account1", Uri.fromString("swarm:abc"), mode = Conversation.Mode.Feed
        )
        assertTrue(feed.isGroup, "a feed with no members yet is still a group")
    }
}
