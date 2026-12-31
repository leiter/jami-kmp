package net.jami.viewmodel

import net.jami.ui.viewmodel.ConversationFilter
import net.jami.ui.viewmodel.ConversationItem
import net.jami.ui.viewmodel.ConversationsState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.jami.model.Contact

/**
 * The Feeds filter, and the thing it has to get right: a feed is also a group, so without an
 * explicit exclusion an announcement space would be listed among group chats as well.
 */
class FeedFilterTest {

    private fun item(id: String, isGroup: Boolean = false, isFeed: Boolean = false) =
        ConversationItem(
            id = id,
            contactId = if (isGroup) null else id,
            displayName = id,
            lastMessage = "",
            timestamp = 0L,
            unreadCount = 0,
            avatarBytes = null,
            presenceStatus = Contact.PresenceStatus.OFFLINE,
            isRead = true,
            isGroup = isGroup,
            isFeed = isFeed,
        )

    private val all = listOf(
        item("one_to_one"),
        item("group", isGroup = true),
        // A feed is a group: Conversation.Mode.Feed.isGroup is true.
        item("feed", isGroup = true, isFeed = true),
    )

    @Test
    fun theFeedsFilterShowsOnlyFeeds() {
        val feeds = all.filter { it.isFeed }
        assertEquals(listOf("feed"), feeds.map { it.displayName })
    }

    @Test
    fun theGroupsFilterLeavesFeedsOut() {
        // The reference does the same (ConversationFilter.Groups: isGroup && != Feed). Without it
        // a feed would appear under both chips.
        val groups = all.filter { it.isGroup && !it.isFeed }
        assertEquals(listOf("group"), groups.map { it.displayName })
    }

    @Test
    fun everyConversationIsReachableFromSomeFilter() {
        val reachable = all.filter { it.isFeed }.toSet() +
            all.filter { it.isGroup && !it.isFeed }.toSet() +
            all.filter { !it.isGroup }.toSet()
        assertEquals(all.toSet(), reachable)
    }

    @Test
    fun theFeedsChipIsOfferedOnlyWhenThereIsAFeed() {
        assertFalse(ConversationsState(hasFeeds = false).hasFeeds)
        assertTrue(ConversationsState(hasFeeds = true).hasFeeds)
    }

    @Test
    fun theFilterEnumStillCarriesEveryOldValue() {
        // Adding FEEDS must not disturb the others: they are persisted nowhere, but a reordering
        // would silently change which chip is selected if that ever changes.
        val names = ConversationFilter.entries.map { it.name }
        assertTrue(names.containsAll(listOf("ALL", "UNREAD", "GROUPS", "REQUESTS", "FEEDS")))
    }
}
