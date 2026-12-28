package net.jami.ui

import net.jami.model.ContactEvent
import net.jami.ui.viewmodel.ChatPermissions
import net.jami.ui.viewmodel.ChatState
import net.jami.ui.viewmodel.MessageItem
import net.jami.ui.viewmodel.MessageType
import net.jami.ui.viewmodel.ReplyPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The feed view of the chat state.
 *
 * `feedPosts` is derived rather than stored, so these also pin down that an ordinary conversation
 * can never be rendered as cards by accident.
 */
class FeedStateTest {

    private fun message(id: String, replyTo: String? = null, text: String = id) = MessageItem(
        id = id,
        text = text,
        author = "someone",
        timestamp = 0L,
        isOutgoing = false,
        replyTo = replyTo?.let { ReplyPreview(messageId = it, author = null, text = "quoted") },
    )

    private fun membership(id: String) = MessageItem(
        id = id,
        text = "joined",
        author = "someone",
        timestamp = 0L,
        isOutgoing = false,
        type = MessageType.System,
        contactEventType = ContactEvent.Event.ADDED,
    )

    @Test
    fun anOrdinaryConversationHasNoFeedPosts() {
        val state = ChatState(isFeed = false, messages = listOf(message("m1"), message("m2")))
        assertEquals(emptyList(), state.feedPosts)
    }

    @Test
    fun aFeedGroupsRepliesUnderTheirPost() {
        val state = ChatState(
            isFeed = true,
            messages = listOf(message("p1"), message("c1", replyTo = "p1"), message("p2")),
        )

        assertEquals(listOf("p1", "p2"), state.feedPosts.map { it.post.id })
        assertEquals(listOf("c1"), state.feedPosts[0].comments.map { it.id })
        assertEquals(1, state.feedPosts[0].commentCount)
    }

    @Test
    fun membershipNoticesAreNotCards() {
        val state = ChatState(isFeed = true, messages = listOf(membership("e1"), message("p1")))
        assertEquals(listOf("p1"), state.feedPosts.map { it.post.id })
    }

    @Test
    fun dateSeparatorsAreNotCards() {
        val separator = MessageItem(
            id = "sep", text = "", author = "", timestamp = 0L, isOutgoing = false,
            type = MessageType.DateSeparator,
        )
        val state = ChatState(isFeed = true, messages = listOf(separator, message("p1")))
        assertEquals(listOf("p1"), state.feedPosts.map { it.post.id })
    }

    @Test
    fun postsStartCollapsed() {
        val state = ChatState(isFeed = true, messages = listOf(message("p1")))
        assertFalse(state.isPostExpanded("p1"))
    }

    @Test
    fun anExpandedPostIsReported() {
        val state = ChatState(isFeed = true, expandedPosts = setOf("p1"))
        assertTrue(state.isPostExpanded("p1"))
        assertFalse(state.isPostExpanded("p2"))
    }

    @Test
    fun theComposerKnowsWhetherItIsWritingAPostOrAComment() {
        val writingPost = ChatState(isFeed = true, replyingTo = null)
        assertFalse(writingPost.composerIsForComment)

        val writingComment = ChatState(
            isFeed = true,
            replyingTo = ReplyPreview(messageId = "p1", author = null, text = "a post"),
        )
        assertTrue(writingComment.composerIsForComment)

        // Replying in an ordinary conversation is a reply, not a comment.
        val ordinaryReply = ChatState(
            isFeed = false,
            replyingTo = ReplyPreview(messageId = "m1", author = null, text = "a message"),
        )
        assertFalse(ordinaryReply.composerIsForComment)
    }

    @Test
    fun aFeedOfOnlyMembershipNoticesDrawsNothing() {
        val state = ChatState(
            isFeed = true,
            messages = listOf(membership("e1"), membership("e2")),
        )
        assertEquals(0, state.renderedRowCount)
    }

    @Test
    fun aFeedThatDrawsNothingKeepsAskingForHistory() {
        // The bug this prevents: with no rows there is nothing to scroll, so the near-the-top
        // trigger can never fire and the feed stays blank with its posts unread on disk.
        val state = ChatState(
            isFeed = true,
            messages = listOf(membership("e1")),
            hasMoreHistory = true,
            isLoadingMore = false,
        )
        assertTrue(state.shouldPageWithoutScrolling)
    }

    @Test
    fun pagingWithoutScrollingStopsOnceAPostIsDrawn() {
        val state = ChatState(
            isFeed = true,
            messages = listOf(membership("e1"), message("p1")),
            hasMoreHistory = true,
        )
        assertEquals(1, state.renderedRowCount)
        assertFalse(state.shouldPageWithoutScrolling)
    }

    @Test
    fun pagingWithoutScrollingStopsWhenHistoryIsExhausted() {
        // Otherwise an empty feed with nothing left to load would ask forever.
        val state = ChatState(
            isFeed = true,
            messages = listOf(membership("e1")),
            hasMoreHistory = false,
        )
        assertFalse(state.shouldPageWithoutScrolling)
    }

    @Test
    fun pagingWithoutScrollingWaitsForTheLoadInFlight() {
        val state = ChatState(
            isFeed = true,
            messages = listOf(membership("e1")),
            hasMoreHistory = true,
            isLoadingMore = true,
        )
        assertFalse(state.shouldPageWithoutScrolling)
    }

    @Test
    fun anEmptyOrdinaryConversationAlsoAsksForHistory() {
        // Not feed-specific: an empty list cannot be scrolled whatever the conversation is.
        val state = ChatState(isFeed = false, messages = emptyList(), hasMoreHistory = true)
        assertEquals(0, state.renderedRowCount)
        assertTrue(state.shouldPageWithoutScrolling)
    }

    @Test
    fun anOrdinaryConversationCountsEveryMessageAsARow() {
        // Membership notices are hidden only in a feed; a conversation shows them.
        val state = ChatState(isFeed = false, messages = listOf(membership("e1"), message("m1")))
        assertEquals(2, state.renderedRowCount)
    }

    @Test
    fun followersWhoMayOnlyCommentAreExpressibleWithExistingPermissions() {
        // This is what makes a feed an announcement space, and it needed no new concept: the
        // permission model already separates a top-level message from a reply.
        val followerOfAnAnnouncementFeed = ChatPermissions(
            sendText = false, sendTextReply = true,
        )
        assertFalse(followerOfAnAnnouncementFeed.canSendText(null))
        assertTrue(followerOfAnAnnouncementFeed.canSendText("p1"))
    }
}
