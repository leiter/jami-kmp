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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * What kind of screen the app is shown on. Set once in `JamiApp` from
 * [net.jami.services.DeviceRuntimeService.isTv]; screens read [LocalFormFactor] and never the
 * service, so previews and tests can provide either value.
 */
enum class FormFactor { Phone, Tv }

val LocalFormFactor = staticCompositionLocalOf { FormFactor.Phone }

/** True while [tvFocusHighlight] draws its highlight: lets tests see what the remote user sees. */
val TvFocusHighlighted = SemanticsPropertyKey<Boolean>("TvFocusHighlighted")
private var SemanticsPropertyReceiver.tvFocusHighlighted by TvFocusHighlighted

/**
 * A focus highlight readable from across a room: a border in the primary colour and a slight
 * scale-up while this element, or something inside it, has focus. Drawn on a TV only: on a
 * phone focus appears only with a hardware keyboard, and Material's own focus state layer is
 * enough there; on the Mac every mouse click moves focus, so a border would follow the mouse.
 *
 * Put it first in the modifier chain, outside the clickable it highlights: it watches
 * [androidx.compose.ui.focus.FocusState.hasFocus], which covers focus targets further in.
 */
fun Modifier.tvFocusHighlight(shape: Shape = RoundedCornerShape(8.dp)): Modifier = composed {
    if (LocalFormFactor.current != FormFactor.Tv) return@composed Modifier
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) TV_FOCUS_SCALE else 1f, label = "tvFocusScale")
    val color = JamiTheme.colors.primary
    Modifier
        .onFocusChanged { focused = it.hasFocus }
        .semantics { tvFocusHighlighted = focused }
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .then(if (focused) Modifier.border(TV_FOCUS_BORDER, color, shape) else Modifier)
}

private const val TV_FOCUS_SCALE = 1.06f
private val TV_FOCUS_BORDER = 3.dp
