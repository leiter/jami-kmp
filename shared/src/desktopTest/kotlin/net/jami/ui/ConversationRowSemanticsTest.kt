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
package net.jami.ui

import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import net.jami.ui.screens.ConversationListItem
import net.jami.ui.theme.JamiTheme
import net.jami.ui.viewmodel.ConversationItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import net.jami.model.Contact

/**
 * The first Compose UI test in the repository.
 *
 * The accessibility pass of 2026-11-07 gave the conversation row merged semantics, a button
 * role, a state description and four custom actions, and added `TestTags` so a test could
 * find it — but `compose-ui-test-junit4` was wired for instrumented tests only, so none of it
 * had a guard that runs without a device. These assertions run on the JVM.
 *
 * What they protect is the thing a screen reader actually consumes: one node per row rather
 * than five, a description that names the conversation, pinned/muted spoken as state, and
 * long-press actions reachable without a long press.
 */
@OptIn(ExperimentalTestApi::class)
class ConversationRowSemanticsTest {

    private fun conversation(
        pinned: Boolean = false,
        muted: Boolean = false,
        group: Boolean = false,
    ) = ConversationItem(
        id = "conv1",
        contactId = "peer1",
        displayName = "Anna",
        lastMessage = "see you then",
        timestamp = 0L,
        unreadCount = 0,
        avatarBytes = null,
        presenceStatus = Contact.PresenceStatus.OFFLINE,
        isRead = true,
        isPinned = pinned,
        isMuted = muted,
        isGroup = group,
    )

    @Test
    fun theRowIsOneNodeThatNamesTheConversation() = runComposeUiTest {
        setContent {
            JamiTheme { ConversationListItem(conversation = conversation(), onClick = {}) }
        }

        val node = onNodeWithTag(TestTags.CONVERSATION_ROW).fetchSemanticsNode()
        val description = node.config.getOrNull(SemanticsProperties.ContentDescription)
        assertNotNull(description, "the row has no merged description for a screen reader")
        assertTrue(
            description.any { it.contains("Anna") },
            "the description must name the conversation: $description"
        )
    }

    /** Pinned and muted are state, not part of the name: a reader says them separately. */
    @Test
    fun pinnedAndMutedAreSpokenAsState() = runComposeUiTest {
        setContent {
            JamiTheme {
                ConversationListItem(
                    conversation = conversation(pinned = true, muted = true),
                    onClick = {},
                )
            }
        }

        val node = onNodeWithTag(TestTags.CONVERSATION_ROW).fetchSemanticsNode()
        assertNotNull(
            node.config.getOrNull(SemanticsProperties.StateDescription),
            "pinned/muted must be a state description, not appended to the name"
        )
    }

    /**
     * The long-press entries are also custom actions, which is how they are reachable
     * at all with a screen reader on: a long press is not something it can perform.
     *
     * A group row carries pin, mute, block and delete. A 1:1 row carries those four plus
     * "delete contact" — the reference client's two-action pair, restored on 2026-12-08 with
     * the 1:1-deletion decision (`doc/decision-1to1-deletion.md`). This test asserted a flat
     * four until 2026-12-28 and so went red the moment the fifth action landed; it now states
     * the rule that actually holds, which is that the pair exists on a 1:1 and not on a group.
     *
     * Deliberately counted and compared rather than matched against literal labels: the labels
     * come from `stringResource`, so they are whatever the JVM's default locale resolves to.
     */
    @Test
    fun aGroupRowOffersTheFourSharedCustomActions() = runComposeUiTest {
        setContent {
            JamiTheme {
                ConversationListItem(conversation = conversation(group = true), onClick = {})
            }
        }

        val actions = customActionsOnRow()
        assertEquals(
            4,
            actions.size,
            "a group expects pin, mute, block and delete: ${actions.map { it.label }}",
        )
    }

    @Test
    fun aOneToOneRowAlsoOffersDeleteContact() = runComposeUiTest {
        setContent {
            JamiTheme {
                ConversationListItem(conversation = conversation(group = false), onClick = {})
            }
        }

        val actions = customActionsOnRow()
        assertEquals(
            5,
            actions.size,
            "a 1:1 expects pin, mute, block, delete conversation and delete contact: " +
                "${actions.map { it.label }}",
        )
        // The fifth is the extra one, not a relabelled duplicate of the four a group gets.
        assertEquals(
            5,
            actions.map { it.label }.toSet().size,
            "the five actions must be distinct: ${actions.map { it.label }}",
        )
    }

    private fun ComposeUiTest.customActionsOnRow(): List<CustomAccessibilityAction> {
        val node = onNodeWithTag(TestTags.CONVERSATION_ROW).fetchSemanticsNode()
        val actions = node.config.getOrNull(SemanticsActions.CustomActions)
        assertNotNull(actions, "no custom actions on the row")
        return actions
    }
}
