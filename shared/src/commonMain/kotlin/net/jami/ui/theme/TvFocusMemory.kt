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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

/**
 * Which item of a screen had focus, kept across navigation (doc/plan_tv.md, A2 step 4).
 *
 * Navigation Compose disposes a screen's content when another screen is pushed and recomposes
 * it on Back, so Compose's own focus restoration (which works inside one composition) cannot
 * bring a remote user back to the row they opened. This holder is saved with the screen's
 * other `rememberSaveable` state; [tvFocusRestorable] items read and write it.
 */
@Stable
class TvFocusMemory internal constructor(internal var lastKey: String?) {
    /** Set once focus was placed in this composition, so items scrolling into view never steal it. */
    internal var placed = false
}

@Composable
fun rememberTvFocusMemory(): TvFocusMemory =
    rememberSaveable(saver = Saver<TvFocusMemory, String>(
        save = { it.lastKey ?: "" },
        restore = { TvFocusMemory(it.ifEmpty { null }) },
    )) { TvFocusMemory(null) }

/**
 * On a TV: remembers this item in [memory] when it gains focus, and puts focus back on it when
 * the screen is composed again with this item as the remembered one. With nothing remembered,
 * the item marked [initial] (usually the first of the screen's main list) takes focus, so a
 * remote user does not start on an unfocused screen. Does nothing on a phone.
 *
 * Put it before the item's clickable. It wraps the item in a focus group, so it also works on a
 * container that is not focusable itself (a row of buttons): focus then enters the first one.
 */
fun Modifier.tvFocusRestorable(
    memory: TvFocusMemory,
    key: String,
    initial: Boolean = false,
): Modifier = composed {
    if (LocalFormFactor.current != FormFactor.Tv) return@composed Modifier
    val requester = remember { FocusRequester() }
    LaunchedEffect(memory, key) {
        val wanted = memory.lastKey?.let { it == key } ?: initial
        if (!wanted) return@LaunchedEffect
        // Right after an item appears, a request on its focus group can fail without an error
        // (seen for a row of buttons: nothing focused after one frame, focused after two). So
        // try once per frame until focus has arrived. `placed` is set only by onFocusChanged
        // below, when focus really arrived on this item or any other, which also stops the
        // loop when the user moved first. TvScreenFocus waits longer than this loop.
        repeat(TV_FOCUS_ATTEMPTS) {
            withFrameNanos { }
            if (memory.placed) return@LaunchedEffect
            runCatching { requester.requestFocus() }
        }
    }
    Modifier
        .focusRequester(requester)
        .onFocusChanged { state ->
            if (state.hasFocus) {
                memory.lastKey = key
                memory.placed = true
            }
        }
        .focusGroup()
}

/** Frames an explicit item keeps trying for focus; [TvScreenFocus] waits longer than this. */
internal const val TV_FOCUS_ATTEMPTS = 3
