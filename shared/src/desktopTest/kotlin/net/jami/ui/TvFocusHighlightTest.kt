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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import net.jami.ui.components.actions.JamiButton
import net.jami.ui.components.actions.JamiIconButton
import net.jami.ui.components.content.JamiToggle
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.JamiLightColors
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.ProvideFormFactor
import net.jami.ui.theme.TvFocusHighlighted
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * TV focus feedback (doc/plan_tv.md, A2): the highlight on the shared Jami controls, and the
 * app-wide feedback for plain `clickable` rows and Material buttons that `ProvideFormFactor`
 * installs on a TV. Never on a phone. The remote's OK button activates what is focused.
 */
@OptIn(ExperimentalTestApi::class)
class TvFocusHighlightTest {

    private val highlighted = SemanticsMatcher.expectValue(TvFocusHighlighted, true)
    private val notHighlighted = SemanticsMatcher.expectValue(TvFocusHighlighted, false)
    private val noHighlight = SemanticsMatcher.keyNotDefined(TvFocusHighlighted)

    private val primary = JamiLightColors.primary
    private val white = Color.White

    private fun screen(formFactor: FormFactor, test: ComposeUiTest.(clicks: () -> Map<String, Int>) -> Unit) =
        runComposeUiTest {
            val clicks = mutableMapOf<String, Int>()
            fun count(tag: String) { clicks[tag] = (clicks[tag] ?: 0) + 1 }
            setContent {
                JamiTheme(darkTheme = false) {
                    ProvideFormFactor(formFactor) {
                        var on by remember { mutableStateOf(false) }
                        Column(Modifier.background(white)) {
                            JamiIconButton(Icons.Default.Add, { count("icon") }, "add", Modifier.testTag("icon"))
                            JamiButton("Call", { count("button") }, Modifier.testTag("button"), icon = Icons.Default.Call)
                            JamiToggle("Auto-answer", on, { on = it; count("toggle") }, Modifier.testTag("toggle"))
                            // What most screens use: a plain clickable row and a Material IconButton.
                            Box(
                                Modifier.testTag("row").size(200.dp, 48.dp).background(white)
                                    .clickable { count("row") }
                            )
                            IconButton({ count("m3icon") }, Modifier.testTag("m3icon").background(white)) {
                                Icon(Icons.Default.Add, "add")
                            }
                        }
                    }
                }
            }
            test { clicks }
        }

    private fun ComposeUiTest.pixel(tag: String, x: (Int) -> Int, y: (Int) -> Int): Color {
        val map = onNodeWithTag(tag).captureToImage().toPixelMap()
        return map[x(map.width), y(map.height)]
    }

    private fun near(a: Color, b: Color) =
        abs(a.red - b.red) < 0.08f && abs(a.green - b.green) < 0.08f && abs(a.blue - b.blue) < 0.08f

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
    fun toggleIsOneStopThatTogglesWithOk() = screen(FormFactor.Tv) { clicks ->
        onNodeWithTag("toggle").requestFocus()
        onNodeWithTag("toggle").assertIsFocused().assert(highlighted).assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Switch))

        onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        onNodeWithTag("toggle").assertIsOn()
        assertEquals(1, clicks()["toggle"])

        // The Switch inside is not a second stop: Tab leaves the toggle for the next element.
        onRoot().performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("row").assertIsFocused()
    }

    @Test
    fun tvOutlinesAFocusedClickableRow() = screen(FormFactor.Tv) { clicks ->
        assertTrue(near(pixel("row", { 1 }, { it / 2 }), white), "unfocused row is plain")
        onNodeWithTag("row").requestFocus()
        waitForIdle()
        val edge = pixel("row", { 1 }, { it / 2 })
        assertTrue(near(edge, primary), "focused row edge should be the primary colour, was $edge")
        onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(1, clicks()["row"])
    }

    /**
     * Material components draw their focus layer from [LocalRippleConfiguration]. What is
     * checked is our side of that contract: a strong primary focus layer on a TV, Material's
     * default (no configuration) on a phone. Reading the pixels of Material's layer was tried
     * and dropped: it fades in, and on a cold JVM it was sometimes not drawn at capture time.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun tvConfiguresMaterialFocusLayer() {
        fun configFor(formFactor: FormFactor): RippleConfiguration? {
            var config: RippleConfiguration? = null
            runComposeUiTest {
                setContent {
                    JamiTheme(darkTheme = false) {
                        ProvideFormFactor(formFactor) { config = LocalRippleConfiguration.current }
                    }
                }
                waitForIdle()
            }
            return config
        }
        val default = RippleConfiguration()
        assertEquals(default, configFor(FormFactor.Phone), "a phone keeps Material's ripple")
        val tv = assertNotNull(configFor(FormFactor.Tv))
        assertEquals(primary, tv.color)
        assertTrue(assertNotNull(tv.rippleAlpha).focusedAlpha >= 0.3f, "TV focus layer is strong")
    }

    @Test
    fun phoneDrawsNoTvFeedback() = screen(FormFactor.Phone) {
        onNodeWithTag("icon").requestFocus()
        onNodeWithTag("icon").assertIsFocused().assert(noHighlight)
        onNodeWithTag("button").assert(noHighlight)
        onNodeWithTag("toggle").assert(noHighlight)
        onNodeWithTag("row").requestFocus()
        waitForIdle()
        assertTrue(!near(pixel("row", { 1 }, { it / 2 }), primary), "a phone row gets no TV border")
    }
}
