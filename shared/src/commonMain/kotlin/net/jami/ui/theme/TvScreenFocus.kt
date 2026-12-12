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
package net.jami.ui.theme

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

/**
 * One navigation destination on a TV (doc/plan_tv.md, A2 step 4): when the screen is shown and
 * nothing inside it has focus, focus its first focusable element, so a remote user never lands
 * on a screen with no selection. Screens that place focus themselves ([tvFocusRestorable] or a
 * `FocusRequester`) go first: this waits until they have had their tries, then only fills the
 * gap. On a phone it is a no-op wrapper.
 *
 * "First" is Compose's focus-enter order, usually the top bar's back arrow. That is a
 * fallback, not a design: screens whose content should start focused set it explicitly.
 */
@Composable
fun TvScreenFocus(content: @Composable () -> Unit) {
    if (LocalFormFactor.current != FormFactor.Tv) {
        content()
        return
    }
    val requester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    Box(
        Modifier
            .focusRequester(requester)
            .onFocusChanged { hasFocus = it.hasFocus }
            .focusGroup()
    ) {
        content()
    }
    LaunchedEffect(Unit) {
        repeat(TV_FOCUS_ATTEMPTS + 2) { withFrameNanos { } }
        if (!hasFocus) runCatching { requester.requestFocus() }
    }
}
