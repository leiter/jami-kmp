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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.ProvideFormFactor
import net.jami.ui.theme.rememberTvFocusMemory
import net.jami.ui.theme.tvFocusRestorable
import kotlin.test.Test

/**
 * Focus across navigation on a TV (doc/plan_tv.md, A2 step 4): a list screen starts with its
 * first row focused, and after opening a row and coming back the same row has focus again.
 * Navigation is modelled as NavHost does it: a SaveableStateHolder, and the list's composition
 * disposed while the other screen shows.
 */
@OptIn(ExperimentalTestApi::class)
class TvFocusMemoryTest {

    private val rows = listOf("a", "b", "c")

    private fun app(formFactor: FormFactor, test: ComposeUiTest.(navigate: (String) -> Unit) -> Unit) =
        runComposeUiTest {
            var screen by mutableStateOf("list")
            setContent {
                JamiTheme(darkTheme = false) {
                    ProvideFormFactor(formFactor) {
                        val holder = rememberSaveableStateHolder()
                        holder.SaveableStateProvider(screen) {
                            if (screen == "list") {
                                val memory = rememberTvFocusMemory()
                                LazyColumn {
                                    items(rows, key = { it }) { row ->
                                        Text(
                                            row,
                                            Modifier
                                                .tvFocusRestorable(memory, row, initial = row == rows.first())
                                                .testTag(row)
                                                .fillMaxWidth()
                                                .height(48.dp)
                                                .clickable { screen = "detail:$row" },
                                        )
                                    }
                                }
                            } else {
                                Text(screen, Modifier.testTag("detail"))
                            }
                        }
                    }
                }
            }
            waitForIdle()
            test { screen = it }
        }

    @Test
    fun tvStartsOnTheFirstRowAndReturnsToTheOpenedOne() = app(FormFactor.Tv) { navigate ->
        onNodeWithTag("a").assertIsFocused()

        onRoot().performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("b").assertIsFocused()
        onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        onNodeWithTag("detail").assertExists()

        navigate("list") // Back
        waitForIdle()
        onNodeWithTag("b").assertIsFocused()
        onNodeWithTag("a").assertIsNotFocused()
    }

    /** A row that is not focusable itself (a contact request: Accept, Decline, Block). */
    @Test
    fun aRowOfButtonsStartsOnItsFirstButton() = runComposeUiTest {
        setContent {
            JamiTheme(darkTheme = false) {
                ProvideFormFactor(FormFactor.Tv) {
                    val memory = rememberTvFocusMemory()
                    Row(Modifier.tvFocusRestorable(memory, "request", initial = true)) {
                        TextButton({}, Modifier.testTag("accept")) { Text("accept") }
                        TextButton({}, Modifier.testTag("decline")) { Text("decline") }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("accept").assertIsFocused()
    }

    @Test
    fun phoneFocusesNothing() = app(FormFactor.Phone) {
        rows.forEach { onNodeWithTag(it).assertIsNotFocused() }
    }
}
