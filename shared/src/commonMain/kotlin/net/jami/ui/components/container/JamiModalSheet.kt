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
package net.jami.ui.components.container

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.LocalFormFactor
import net.jami.ui.theme.TvScreenFocus

/** Test tag of the TV variant's dialog surface. */
const val JAMI_MODAL_SHEET_TV_TAG = "JamiModalSheet.tv"

/**
 * A modal sheet: Material's [ModalBottomSheet] on a phone, unchanged, and a centred dialog on a
 * TV (doc/plan_tv.md, A2 step 3). A bottom sheet suits a remote badly: it can open half
 * expanded with its lower part off screen, D-pad focus cannot drag it up, and its content runs
 * the full width of a television. The dialog shows the same content, at most 640 dp wide and
 * 85 % of the screen high, and Back closes it like the sheet.
 *
 * The content is not wrapped in a scroll container, because several sheets hold a `LazyColumn`.
 * Content longer than the dialog must scroll itself, as it already must in a sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JamiModalSheet(
    onDismissRequest: () -> Unit,
    skipPartiallyExpanded: Boolean = false,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalFormFactor.current != FormFactor.Tv) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded),
            containerColor = containerColor,
            content = content,
        )
        return
    }
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Surface(
                modifier = Modifier
                    .testTag(JAMI_MODAL_SHEET_TV_TAG)
                    .widthIn(max = 640.dp)
                    .heightIn(max = maxHeight * 0.85f),
                shape = RoundedCornerShape(28.dp),
                color = containerColor,
            ) {
                // A dialog window starts with nothing focused, which leaves a remote user nowhere;
                // its first control gets focus, as a screen's does (A3).
                TvScreenFocus { Column(Modifier.padding(vertical = 24.dp), content = content) }
            }
        }
    }
}
