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

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import net.jami.ui.components.container.JAMI_MODAL_SHEET_TV_TAG
import net.jami.ui.components.container.JamiModalSheet
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.ProvideFormFactor
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Remote-control interactions (doc/plan_tv.md, A2 steps 2 and 3): holding OK is a long-press,
 * and modal sheets become dialogs on a TV.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalFoundationApi::class)
class TvRemoteInteractionTest {

    /**
     * Every long-press menu in the app is a `combinedClickable` (conversation rows, message
     * bubbles). Holding the remote's OK button past the long-press timeout triggers onLongClick,
     * as for Android Views on a TV, so those menus need no separate remote route. This pins it.
     */
    @Test
    fun holdingOkIsALongPress() = runComposeUiTest {
        var clicks = 0
        var longClicks = 0
        setContent {
            Box(
                Modifier.testTag("item").size(80.dp)
                    .combinedClickable(onLongClick = { longClicks++ }) { clicks++ }
            )
        }
        onNodeWithTag("item").requestFocus()

        onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(1 to 0, clicks to longClicks, "a short OK press is a click")

        onRoot().performKeyInput {
            keyDown(Key.DirectionCenter)
            advanceEventTime(1_500)
            keyUp(Key.DirectionCenter)
        }
        assertEquals(1 to 1, clicks to longClicks, "holding OK is a long-press, not a click")
    }

    private fun sheet(formFactor: FormFactor, onDismiss: () -> Unit = {}) = runComposeUiTest {
        setContent {
            JamiTheme(darkTheme = false) {
                ProvideFormFactor(formFactor) {
                    JamiModalSheet(onDismissRequest = onDismiss, skipPartiallyExpanded = true) {
                        Text("sheet content")
                    }
                }
            }
        }
        onNodeWithText("sheet content").assertIsDisplayed()
        if (formFactor == FormFactor.Tv) {
            onNodeWithTag(JAMI_MODAL_SHEET_TV_TAG).assertIsDisplayed()
            onNode(isDialog()).assertExists()
            // Back on the remote; Escape is its desktop counterpart.
            onNodeWithText("sheet content").performKeyInput { pressKey(Key.Escape) }
        } else {
            onNodeWithTag(JAMI_MODAL_SHEET_TV_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun tvShowsASheetAsADialogThatBackCloses() {
        var dismissed = 0
        sheet(FormFactor.Tv) { dismissed++ }
        assertEquals(1, dismissed)
    }

    @Test
    fun phoneKeepsTheBottomSheet() = sheet(FormFactor.Phone)
}
