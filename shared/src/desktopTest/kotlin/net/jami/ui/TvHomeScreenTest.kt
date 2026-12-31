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

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import net.jami.model.Uri
import net.jami.ui.screens.tv.TvHomeScreen
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.ProvideFormFactor
import net.jami.ui.viewmodel.ConversationItem
import net.jami.ui.viewmodel.ConversationsState
import net.jami.ui.viewmodel.PendingRequestItem
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.accept
import jami_kmp.shared.generated.resources.account_tv_add_contact
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals
import net.jami.model.Contact

/**
 * The TV home (doc/plan_tv.md, A3) driven by a remote: it starts on the newest conversation,
 * "Add contact" is to its left, Down reaches the next row, and a request card opens a dialog
 * whose Accept reaches the view model's action.
 */
@OptIn(ExperimentalTestApi::class)
class TvHomeScreenTest {

    private fun conversation(id: String, name: String) = ConversationItem(
        id = id, contactId = null, displayName = name, lastMessage = "", timestamp = 0,
        unreadCount = 0, avatarBytes = null,
        presenceStatus = Contact.PresenceStatus.OFFLINE, isRead = true,
    )

    private val bob = PendingRequestItem(
        accountId = "acc",
        conversationUri = Uri.fromString("swarm:" + "b".repeat(40)),
        displayName = "Bob",
        ringId = "b".repeat(40),
    )

    private lateinit var focusManager: FocusManager

    private fun ComposeUiTest.home(
        state: ConversationsState,
        accepted: MutableList<PendingRequestItem> = mutableListOf(),
        opened: MutableList<String> = mutableListOf(),
    ) {
        setContent {
            JamiTheme(darkTheme = false) {
                ProvideFormFactor(FormFactor.Tv) {
                    focusManager = LocalFocusManager.current
                    TvHomeScreen(
                        state = state,
                        onConversationClick = { opened += it },
                        onSearchClick = {},
                        onAppSettingsClick = {},
                        onEditProfile = {},
                        onLinkDevice = {},
                        onShareAccount = {},
                        onAcceptRequest = { accepted += it },
                        onDeclineRequest = {},
                        onBlockRequest = {},
                    )
                }
            }
        }
        waitForIdle()
    }

    /** As the screen resolves it: the test machine's locale decides the language. */
    private fun text(res: StringResource) = runBlocking { getString(res) }

    /**
     * A D-pad direction. Android turns DPAD_* into `moveFocus(direction)`; desktop Compose does
     * not map the arrow keys to focus at all (only Tab), so the test makes the same call.
     */
    private fun ComposeUiTest.move(direction: FocusDirection) {
        runOnIdle { focusManager.moveFocus(direction) }
        waitForIdle()
    }

    /** OK on the remote: DPAD_CENTER / Enter, which desktop does deliver as a key. To the topmost
     *  window: with a dialog open there are two roots. */
    private fun ComposeUiTest.ok() {
        onAllNodes(isRoot()).onLast().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    @Test
    fun startsOnTheNewestConversationWithAddContactToItsLeft() = runComposeUiTest {
        val opened = mutableListOf<String>()
        home(
            ConversationsState(conversations = listOf(conversation("c1", "Alice"), conversation("c2", "Carol"))),
            opened = opened,
        )
        onNodeWithText("Alice").assertIsFocused()
        move(FocusDirection.Right)
        onNodeWithText("Carol").assertIsFocused()
        ok()
        assertEquals(listOf("c2"), opened)
        move(FocusDirection.Left)
        move(FocusDirection.Left)
        onNodeWithText(text(Res.string.account_tv_add_contact)).assertIsFocused()
    }

    @Test
    fun withoutConversationsItStartsOnAddContact() = runComposeUiTest {
        home(ConversationsState())
        onNodeWithText(text(Res.string.account_tv_add_contact)).assertIsFocused()
    }

    @Test
    fun downReachesARequestWhoseDialogAccepts() = runComposeUiTest {
        val accepted = mutableListOf<PendingRequestItem>()
        home(
            ConversationsState(
                conversations = listOf(conversation("c1", "Alice")),
                pendingRequestItems = listOf(bob),
            ),
            accepted = accepted,
        )
        move(FocusDirection.Down)
        onNodeWithText("Bob").assertIsFocused()
        ok()
        onNodeWithText(text(Res.string.accept)).assertIsFocused() // the dialog starts on its first button
        ok()
        assertEquals(listOf(bob), accepted)
    }
}
