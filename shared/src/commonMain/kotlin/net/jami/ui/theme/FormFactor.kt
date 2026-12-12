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
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.launch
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

/**
 * Provides [formFactor] and, on a TV, focus feedback for everything that does not go through
 * [tvFocusHighlight]: most screens use Material's `IconButton`, `TextButton`, `DropdownMenuItem`
 * and plain `Modifier.clickable` rows directly (about 250 call sites, counted 2026-12-12), and
 * editing each one would be endless. Two composition locals reach them all:
 * - [LocalIndication], which `clickable`/`combinedClickable`/`toggleable`/`selectable` use when no
 *   indication is passed: on a TV, [TvFocusIndication] tints and outlines the focused element;
 * - [LocalRippleConfiguration], which Material 3 components read for their state layers: on a
 *   TV, a primary-coloured, much stronger focused layer than Material's 10 %.
 * On a phone nothing is provided, so Material's defaults stay exactly as they were.
 * Must sit inside `MaterialTheme`, which sets [LocalIndication] itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProvideFormFactor(formFactor: FormFactor, content: @Composable () -> Unit) {
    if (formFactor != FormFactor.Tv) {
        CompositionLocalProvider(LocalFormFactor provides formFactor, content = content)
        return
    }
    val primary = JamiTheme.colors.primary
    val indication = remember(primary) { TvFocusIndication(primary) }
    CompositionLocalProvider(
        LocalFormFactor provides formFactor,
        LocalIndication provides indication,
        LocalRippleConfiguration provides RippleConfiguration(
            color = primary,
            rippleAlpha = RippleAlpha(
                draggedAlpha = 0.16f,
                focusedAlpha = TV_FOCUS_TINT_ALPHA * 2,
                hoveredAlpha = 0.08f,
                pressedAlpha = 0.24f,
            ),
        ),
        content = content,
    )
}

/**
 * The TV's default indication: a tint plus a border while focused, a stronger tint while pressed
 * (the remote's OK button presses too). No scale: rows are full width and would overflow.
 */
internal class TvFocusIndication(private val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        TvFocusIndicationNode(interactionSource, color)

    override fun equals(other: Any?) = other is TvFocusIndication && other.color == color
    override fun hashCode() = color.hashCode()
}

private class TvFocusIndicationNode(
    private val interactionSource: InteractionSource,
    private val color: Color,
) : Modifier.Node(), DrawModifierNode {
    private var focused = false
    private var pressed = false

    override fun onAttach() {
        coroutineScope.launch {
            val focuses = mutableListOf<FocusInteraction.Focus>()
            val presses = mutableListOf<PressInteraction.Press>()
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is FocusInteraction.Focus -> focuses += interaction
                    is FocusInteraction.Unfocus -> focuses -= interaction.focus
                    is PressInteraction.Press -> presses += interaction
                    is PressInteraction.Release -> presses -= interaction.press
                    is PressInteraction.Cancel -> presses -= interaction.press
                }
                val f = focuses.isNotEmpty()
                val p = presses.isNotEmpty()
                if (f != focused || p != pressed) {
                    focused = f
                    pressed = p
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!focused && !pressed) return
        val radius = CornerRadius(TV_FOCUS_CORNER.toPx())
        val tint = (if (focused) TV_FOCUS_TINT_ALPHA else 0f) + (if (pressed) TV_FOCUS_TINT_ALPHA else 0f)
        drawRoundRect(color.copy(alpha = tint), cornerRadius = radius)
        if (focused) {
            val stroke = TV_FOCUS_BORDER.toPx()
            drawRoundRect(
                color = color,
                topLeft = Offset(stroke / 2, stroke / 2),
                size = Size(size.width - stroke, size.height - stroke),
                cornerRadius = radius,
                style = Stroke(stroke),
            )
        }
    }
}

private const val TV_FOCUS_TINT_ALPHA = 0.16f
private val TV_FOCUS_CORNER = 8.dp
