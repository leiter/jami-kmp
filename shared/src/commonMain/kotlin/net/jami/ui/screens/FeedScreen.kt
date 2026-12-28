package net.jami.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Comment
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.conversation_thread_replies
import jami_kmp.shared.generated.resources.feed_comment
import jami_kmp.shared.generated.resources.feed_hide_comments
import jami_kmp.shared.generated.resources.feed_no_comments
import net.jami.model.FeedPost
import net.jami.ui.theme.JamiTheme
import net.jami.ui.viewmodel.MessageItem
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The feed timeline: each post as a card, its comments collapsed underneath.
 *
 * A `LazyListScope` extension rather than a screen of its own, so it lays out inside the chat
 * screen's existing list. That is deliberate: the list already carries the scroll position, the
 * reverse layout, the history-paging indicator and the screen-level machinery around it (file
 * saving, snackbars, dictation, search, mentions). A feed differs from a conversation in how
 * messages are *arranged*, not in any of that.
 *
 * [messageContent] draws one message. The caller passes the same lambda the ordinary bubble list
 * uses, which is what keeps attachments, reactions, edits and the long-press menu identical in a
 * post, in a comment and in a chat bubble — by construction, with no second implementation to
 * keep in step.
 */
internal fun LazyListScope.feedPosts(
    posts: List<FeedPost<MessageItem>>,
    isExpanded: (String) -> Boolean,
    canComment: (String) -> Boolean,
    onToggleComments: (String) -> Unit,
    onComment: (String) -> Unit,
    messageContent: @Composable (MessageItem) -> Unit,
) {
    items(items = posts, key = { "feed_${it.post.id}" }) { entry ->
        FeedPostCard(
            entry = entry,
            expanded = isExpanded(entry.post.id),
            canComment = canComment(entry.post.id),
            onToggleComments = { onToggleComments(entry.post.id) },
            onComment = { onComment(entry.post.id) },
            messageContent = messageContent,
            modifier = Modifier.animateItem(),
        )
    }
}

/**
 * One post, its comment bar, and — when open — its comments.
 *
 * Comments expand in place rather than opening anything, so several posts can be open at once.
 */
@Composable
private fun FeedPostCard(
    entry: FeedPost<MessageItem>,
    expanded: Boolean,
    canComment: Boolean,
    onToggleComments: () -> Unit,
    onComment: () -> Unit,
    messageContent: @Composable (MessageItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = JamiTheme.spacing.xs),
        colors = CardDefaults.cardColors(containerColor = JamiTheme.colors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(JamiTheme.spacing.s)) {
            messageContent(entry.post)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // The count is the affordance: with no comments there is nothing to open, so it
                // reads as a label rather than offering an empty expansion.
                if (entry.commentCount == 0) {
                    Text(
                        text = stringResource(Res.string.feed_no_comments),
                        style = JamiTheme.typography.labelMedium,
                        color = JamiTheme.colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = JamiTheme.spacing.s),
                    )
                } else {
                    TextButton(onClick = onToggleComments) {
                        Text(
                            text = if (expanded) {
                                stringResource(Res.string.feed_hide_comments)
                            } else {
                                pluralStringResource(
                                    Res.plurals.conversation_thread_replies,
                                    entry.commentCount,
                                    entry.commentCount,
                                )
                            },
                            style = JamiTheme.typography.labelMedium,
                        )
                    }
                }

                if (canComment) {
                    TextButton(onClick = onComment) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Comment,
                            contentDescription = null,
                            modifier = Modifier.padding(end = JamiTheme.spacing.xs),
                        )
                        Text(
                            text = stringResource(Res.string.feed_comment),
                            style = JamiTheme.typography.labelMedium,
                        )
                    }
                }
            }

            if (expanded && entry.comments.isNotEmpty()) {
                HorizontalDivider(color = JamiTheme.colors.outline)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = JamiTheme.spacing.m, top = JamiTheme.spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(JamiTheme.spacing.xs),
                ) {
                    entry.comments.forEach { comment ->
                        // Keyed by nothing here on purpose: comments are inside one list item, so
                        // they are not separately recycled and need no key.
                        messageContent(comment)
                    }
                }
            }
        }
    }
}
