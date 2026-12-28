package net.jami.model

import net.jami.ui.viewmodel.PendingRequestItem
import net.jami.ui.viewmodel.PendingRequestsState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Invitations to feeds.
 *
 * A pending request is held as [Conversation.Mode.Request], which is this client's own state and
 * not a daemon mode, so the daemon's mode has to be kept beside it or the kind of invitation is
 * only learned by accepting it.
 */
class FeedRequestTest {

    private fun request(mode: Conversation.Mode?): Conversation =
        Conversation("acc", Uri(Uri.SWARM_SCHEME, "conv1"), Conversation.Mode.Request)
            .apply { requestMode = mode }

    @Test
    fun aPendingFeedInvitationIsRecognised() {
        assertTrue(request(Conversation.Mode.Feed).isFeedRequest)
    }

    @Test
    fun aPendingGroupInvitationIsNotAFeedInvitation() {
        assertFalse(request(Conversation.Mode.InvitesOnly).isFeedRequest)
        assertFalse(request(Conversation.Mode.OneToOne).isFeedRequest)
    }

    @Test
    fun anInvitationOfUnknownKindIsNotAssumedToBeAFeed() {
        // An older daemon, or metadata with no mode. Guessing "feed" here would put a stranger's
        // conversation request under "Joinable feeds".
        assertFalse(request(null).isFeedRequest)
    }

    @Test
    fun aJoinedFeedIsNotARequest() {
        // Mode.Feed means joined; only Mode.Request is pending. Without the mode check a live
        // feed would keep appearing in the invitations list.
        val joined = Conversation("acc", Uri(Uri.SWARM_SCHEME, "conv1"), Conversation.Mode.Feed)
            .apply { requestMode = Conversation.Mode.Feed }
        assertFalse(joined.isFeedRequest)
        assertTrue(joined.isFeed)
    }

    private fun item(id: String, isFeed: Boolean) = PendingRequestItem(
        accountId = "acc",
        conversationUri = Uri(Uri.SWARM_SCHEME, id),
        displayName = id,
        ringId = id,
        isFeed = isFeed,
    )

    @Test
    fun theListSeparatesFeedsFromConversationRequests() {
        val state = PendingRequestsState(
            requests = listOf(
                item("feed1", isFeed = true),
                item("conv1", isFeed = false),
                item("feed2", isFeed = true),
            )
        )
        assertEquals(listOf("feed1", "feed2"), state.joinableFeeds.map { it.displayName })
        assertEquals(listOf("conv1"), state.conversationRequests.map { it.displayName })
    }

    @Test
    fun aListOfOnlyFeedsLeavesTheOtherGroupEmpty() {
        val state = PendingRequestsState(requests = listOf(item("feed1", isFeed = true)))
        assertEquals(1, state.joinableFeeds.size)
        assertTrue(state.conversationRequests.isEmpty())
    }

    @Test
    fun everyRequestAppearsInExactlyOneGroup() {
        // The two groups are the whole list: a request that fell between them would silently
        // vanish from the screen.
        val state = PendingRequestsState(
            requests = (1..5).map { item("r$it", isFeed = it % 2 == 0) }
        )
        assertEquals(
            state.requests.size,
            state.joinableFeeds.size + state.conversationRequests.size,
        )
    }
}
