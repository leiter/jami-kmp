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

/**
 * A post and the comments under it.
 *
 * [comments] keeps the order it had in the source list; [post] is the message the card is built
 * from.
 */
data class FeedPost(
    val post: Interaction,
    val comments: List<Interaction> = emptyList(),
) {
    val commentCount: Int get() = comments.size
}

/**
 * Turns a feed's message list into posts with comments.
 *
 * A feed carries nothing special on the wire: a post is an ordinary swarm message and a comment is
 * an ordinary reply, so this is a projection and not a parser. Keeping it a pure function of the
 * list — no daemon, no Compose, no view model — is deliberate: the correctness of a feed is almost
 * entirely *which message belongs under which post*, and that is the part worth testing directly.
 *
 * Input order is preserved rather than imposed. The caller already holds the conversation's
 * history in the order it means to render, and re-sorting here would silently disagree with it.
 */
object FeedTimeline {

    /**
     * Whether a message is a feed row at all.
     *
     * Creation and membership events stay in the conversation's history — they are real messages
     * and paging counts them — but a feed does not render them as cards. Mirrors the reference
     * client's `isFeedMessage`.
     */
    fun isFeedRow(interaction: Interaction): Boolean =
        interaction.type != Interaction.InteractionType.CONTACT &&
            interaction.type != Interaction.InteractionType.INVALID

    /**
     * Group [messages] into posts and their comments.
     *
     * The rules, and why each is what it is:
     *
     * - Hidden rows ([isFeedRow]) are dropped from the projection. They are not posts and they
     *   are not comments; a membership notice replying to nothing has no place to go.
     * - A message replying to a post becomes a comment on it.
     * - **A reply to a comment is flattened onto the post**, by walking the reply chain to its
     *   root. A feed shows one level of comments, so a nested reply belongs to the card its
     *   ancestor is on; the alternative is losing it.
     * - **A reply whose target is not in [messages] becomes a post.** This is the paging case: a
     *   comment can load before its post does. Rendering it as a card is wrong but visible, which
     *   is the better failure — dropping it would silently lose a message, and holding it would
     *   make the feed's content depend on how far the user had scrolled.
     * - A reply chain that resolves to a *hidden* message also becomes a post, for the same
     *   reason: its root will never be a card.
     */
    fun project(messages: List<Interaction>): List<FeedPost> {
        val rows = messages.filter { isFeedRow(it) }
        val byId = rows.mapNotNull { message -> message.messageId?.let { it to message } }.toMap()

        val commentsByRoot = LinkedHashMap<String, MutableList<Interaction>>()
        val posts = ArrayList<Interaction>()

        for (message in rows) {
            val root = rootOf(message, byId)
            if (root == null) {
                posts.add(message)
            } else {
                commentsByRoot.getOrPut(root) { mutableListOf() }.add(message)
            }
        }

        return posts.map { post ->
            FeedPost(post, post.messageId?.let { commentsByRoot[it] }.orEmpty())
        }
    }

    /**
     * The id of the post [message] ultimately comments on, or null if it is itself a post.
     *
     * Walks the reply chain rather than trusting one hop, and counts its steps: a cycle in the
     * chain would otherwise spin forever. A cycle cannot arise from a well-behaved daemon, but
     * this input crosses a process boundary and the cost of being sure is a counter.
     */
    private fun rootOf(message: Interaction, byId: Map<String, Interaction>): String? {
        var current = message.replyToId ?: return null
        var steps = 0
        while (steps++ <= byId.size) {
            val parent = byId[current] ?: return null
            val next = parent.replyToId ?: return current
            current = next
        }
        return null
    }
}
