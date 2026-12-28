package net.jami.model


import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which message belongs under which post.
 *
 * This is where a feed is either right or wrong — the transport carries ordinary messages and
 * ordinary replies, so everything feed-shaped about a feed happens in this projection.
 */
class FeedTimelineTest {

    private fun post(id: String, body: String = id) =
        TextMessage(null, "acc", null, null, body).apply { setSwarmInfo("conv1", id, null) }

    private fun membershipEvent(id: String) =
        ContactEvent("acc", Contact(Uri.fromString("jami:peer"))).apply {
            setSwarmInfo("conv1", id, null)
        }

    private fun comment(id: String, on: String, body: String = id) =
        TextMessage(null, "acc", null, null, body).apply {
            setSwarmInfo("conv1", id, null)
            replyToId = on
        }

    @Test
    fun postsWithNoRepliesCarryNoComments() {
        val projected = FeedTimeline.project(listOf(post("p1"), post("p2")))

        assertEquals(listOf("p1", "p2"), projected.map { it.post.messageId })
        assertTrue(projected.all { it.comments.isEmpty() })
    }

    @Test
    fun repliesBecomeCommentsOnTheirPost() {
        val projected = FeedTimeline.project(
            listOf(post("p1"), comment("c1", on = "p1"), post("p2"), comment("c2", on = "p1"))
        )

        assertEquals(listOf("p1", "p2"), projected.map { it.post.messageId })
        assertEquals(listOf("c1", "c2"), projected[0].comments.map { it.messageId })
        assertEquals(2, projected[0].commentCount)
        assertEquals(0, projected[1].commentCount)
    }

    @Test
    fun commentsKeepTheOrderTheyArrivedIn() {
        val projected = FeedTimeline.project(
            listOf(post("p1"), comment("c2", on = "p1"), comment("c1", on = "p1"))
        )
        // Not sorted: the caller already holds history in the order it means to render.
        assertEquals(listOf("c2", "c1"), projected[0].comments.map { it.messageId })
    }

    @Test
    fun aReplyToACommentIsFlattenedOntoThePost() {
        // A feed shows one level of comments, so a nested reply belongs to the card its ancestor
        // is on. The alternative is losing it.
        val projected = FeedTimeline.project(
            listOf(post("p1"), comment("c1", on = "p1"), comment("c2", on = "c1"))
        )

        assertEquals(1, projected.size)
        assertEquals(listOf("c1", "c2"), projected[0].comments.map { it.messageId })
    }

    @Test
    fun aDeeplyNestedReplyStillLandsOnThePost() {
        val projected = FeedTimeline.project(
            listOf(
                post("p1"),
                comment("c1", on = "p1"),
                comment("c2", on = "c1"),
                comment("c3", on = "c2"),
            )
        )
        assertEquals(listOf("c1", "c2", "c3"), projected[0].comments.map { it.messageId })
    }

    @Test
    fun anOrphanedCommentIsShownAsAPostRatherThanDropped() {
        // The paging case: a comment can load before its post. Rendering it as a card is wrong but
        // visible; dropping it would silently lose a message, and holding it would make the feed's
        // content depend on how far the user had scrolled.
        val projected = FeedTimeline.project(listOf(comment("c1", on = "not-loaded-yet")))

        assertEquals(listOf("c1"), projected.map { it.post.messageId })
    }

    @Test
    fun membershipAndCreationEventsAreNotRows() {
        val membership = membershipEvent("e1")
        assertTrue(membership.type == Interaction.InteractionType.CONTACT)

        val projected = FeedTimeline.project(listOf(membership, post("p1")))

        // Hidden from the cards, though it stays in the conversation's history.
        assertEquals(listOf("p1"), projected.map { it.post.messageId })
    }

    @Test
    fun aPageOfOnlyHiddenEventsProjectsToNothing() {
        // Not an error, and specifically not "the feed has ended" — the caller has to keep paging.
        val membership = membershipEvent("e1")
        assertEquals(emptyList(), FeedTimeline.project(listOf(membership)))
    }

    @Test
    fun aReplyToAHiddenEventIsShownAsAPost() {
        val membership = membershipEvent("e1")
        val projected = FeedTimeline.project(listOf(membership, comment("c1", on = "e1")))

        // Its root will never be a card, so the comment has nowhere to attach.
        assertEquals(listOf("c1"), projected.map { it.post.messageId })
    }

    @Test
    fun aReplyCycleDoesNotHang() {
        // Cannot arise from a well-behaved daemon, but this input crosses a process boundary.
        val a = comment("a", on = "b")
        val b = comment("b", on = "a")

        val projected = FeedTimeline.project(listOf(a, b))

        assertEquals(2, projected.size)
    }

    @Test
    fun anEmptyFeedProjectsToNothing() {
        assertEquals(emptyList(), FeedTimeline.project(emptyList()))
    }
}
