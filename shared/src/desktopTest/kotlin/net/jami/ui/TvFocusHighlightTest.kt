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

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import net.jami.ui.components.actions.JamiButton
import net.jami.ui.components.actions.JamiIconButton
import net.jami.ui.components.content.JamiToggle
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.LocalFormFactor
import net.jami.ui.theme.TvFocusHighlighted
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The TV focus highlight (doc/plan_tv.md, A2): drawn on the focused component on a TV, never on a
 * phone, and the remote's OK button activates what is highlighted.
 */
@OptIn(ExperimentalTestApi::class)
class TvFocusHighlightTest {

    private val highlighted = SemanticsMatcher.expectValue(TvFocusHighlighted, true)
    private val notHighlighted = SemanticsMatcher.expectValue(TvFocusHighlighted, false)
    private val noHighlight = SemanticsMatcher.keyNotDefined(TvFocusHighlighted)

    private fun screen(formFactor: FormFactor, test: ComposeUiTest.(clicks: () -> Map<String, Int>) -> Unit) =
        runComposeUiTest {
            val clicks = mutableMapOf<String, Int>()
            fun count(tag: String) { clicks[tag] = (clicks[tag] ?: 0) + 1 }
            setContent {
                CompositionLocalProvider(LocalFormFactor provides formFactor) {
                    Column {
                        JamiIconButton(Icons.Default.Add, { count("icon") }, "add", Modifier.testTag("icon"))
                        JamiButton("Call", { count("button") }, Modifier.testTag("button"), icon = Icons.Default.Call)
                        JamiToggle("Auto-answer", false, { count("toggle") }, Modifier.testTag("toggle"))
                    }
                }
            }
            test { clicks }
        }

    @Test
    fun tvHighlightsOnlyTheFocusedComponent() = screen(FormFactor.Tv) {
        onNodeWithTag("icon").requestFocus()
        onNodeWithTag("icon").assertIsFocused().assert(highlighted)
        onNodeWithTag("button").assert(notHighlighted)

        onRoot().performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("button").assertIsFocused().assert(highlighted)
        onNodeWithTag("icon").assert(notHighlighted)
    }

    @Test
    fun remoteOkActivatesTheFocusedComponent() = screen(FormFactor.Tv) { clicks ->
        onNodeWithTag("button").requestFocus()
        onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        onRoot().performKeyInput { pressKey(Key.Enter) }
        assertEquals(2, clicks()["button"])
    }

    @Test
    fun toggleRowIsHighlightedWhenFocused() = screen(FormFactor.Tv) {
        onNodeWithTag("toggle").requestFocus()
        onNodeWithTag("toggle").assert(highlighted)
    }

    @Test
    fun phoneNeverDrawsTheHighlight() = screen(FormFactor.Phone) {
        onNodeWithTag("icon").requestFocus()
        onNodeWithTag("icon").assertIsFocused().assert(noHighlight)
        onNodeWithTag("button").assert(noHighlight)
        onNodeWithTag("toggle").assert(noHighlight)
    }
}
