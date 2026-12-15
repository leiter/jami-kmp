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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.ProvideFormFactor
import net.jami.ui.theme.TvScreenFocus
import net.jami.ui.theme.rememberTvFocusMemory
import net.jami.ui.theme.tvFocusRestorable
import kotlin.test.Test

/** [TvScreenFocus]: a TV screen never starts without a selection; explicit choices win. */
@OptIn(ExperimentalTestApi::class)
class TvScreenFocusTest {

    private fun screen(formFactor: FormFactor, explicitInitial: Boolean, test: ComposeUiTest.() -> Unit) =
        runComposeUiTest {
            setContent {
                JamiTheme(darkTheme = false) {
                    ProvideFormFactor(formFactor) {
                        TvScreenFocus {
                            val memory = rememberTvFocusMemory()
                            Column {
                                TextButton({}, Modifier.testTag("back")) { Text("back") }
                                TextButton(
                                    {},
                                    Modifier
                                        .tvFocusRestorable(memory, "item", initial = explicitInitial)
                                        .testTag("item"),
                                ) { Text("item") }
                            }
                        }
                    }
                }
            }
            waitForIdle()
            test()
        }

    @Test
    fun tvFallsBackToTheFirstFocusable() = screen(FormFactor.Tv, explicitInitial = false) {
        onNodeWithTag("back").assertIsFocused()
    }

    @Test
    fun anExplicitInitialItemWins() = screen(FormFactor.Tv, explicitInitial = true) {
        onNodeWithTag("item").assertIsFocused()
        onNodeWithTag("back").assertIsNotFocused()
    }

    @Test
    fun phoneFocusesNothing() = screen(FormFactor.Phone, explicitInitial = true) {
        onNodeWithTag("back").assertIsNotFocused()
        onNodeWithTag("item").assertIsNotFocused()
    }
}
