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

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.content_desc_dialpad
import jami_kmp.shared.generated.resources.content_desc_mute
import kotlinx.coroutines.runBlocking
import net.jami.ui.screens.CallScreenContent
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.ProvideFormFactor
import net.jami.ui.viewmodel.CallMode
import net.jami.ui.viewmodel.CallState
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The call screen on a TV (doc/plan_tv.md, A4): its controls start focused, hide after the
 * timeout while there is a remote picture, and the first key brings them back without also
 * pressing the button it lands on.
 */
@OptIn(ExperimentalTestApi::class)
class TvCallScreenTest {

    private fun text(res: StringResource) = runBlocking { getString(res) }

    private fun ComposeUiTest.call(formFactor: FormFactor, state: CallState, onMute: () -> Unit = {}) {
        setContent {
            JamiTheme(darkTheme = true) {
                ProvideFormFactor(formFactor) {
                    CallScreenContent(
                        state = state,
                        onAcceptAudio = {}, onAcceptVideo = {}, onDecline = {}, onEnd = {},
                        onToggleMute = onMute, onToggleSpeaker = {}, onToggleVideo = {},
                        onToggleHold = {}, onSwitchCamera = {}, onToggleLocalPreview = {},
                        onToggleScreenShare = {}, onSendDtmf = {}, onTransfer = {},
                        onAttendedTransfer = {}, onGetOtherActiveCalls = { emptyList() },
                        onEnded = {}, onRetryVideo = {}, onFallbackAudio = {},
                    )
                }
            }
        }
        waitForIdle()
    }

    private val ongoingVideo = CallState(callMode = CallMode.OnGoing, peerName = "Alice", hasRemoteVideo = true)

    private fun ComposeUiTest.anythingFocused() = onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun controlsStartFocusedHideAndTheFirstKeyOnlyWakesThem() = runComposeUiTest {
        var mutes = 0
        call(FormFactor.Tv, ongoingVideo, onMute = { mutes++ })
        val mute = text(Res.string.content_desc_mute)
        onNodeWithContentDescription(mute).assertExists()
        assertTrue(anythingFocused(), "a remote user must land on a control")

        mainClock.advanceTimeBy(6_000)
        waitForIdle()
        onNodeWithContentDescription(mute).assertDoesNotExist()

        // OK while hidden: shows the controls, and presses nothing.
        onAllNodes(isRoot()).onLast().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithContentDescription(mute).assertExists()
        assertEquals(0, mutes)
        assertTrue(anythingFocused())
    }

    @Test
    fun tvHasNoDialPad() = runComposeUiTest {
        call(FormFactor.Tv, ongoingVideo.copy(hasRemoteVideo = false))
        onNodeWithContentDescription(text(Res.string.content_desc_dialpad), useUnmergedTree = true)
            .assertDoesNotExist()
    }
}
