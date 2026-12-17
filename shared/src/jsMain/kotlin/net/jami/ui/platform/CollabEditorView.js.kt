/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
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
package net.jami.ui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * No editor host on this platform. Its daemon bridge has no collaborative documents either, so
 * nothing navigates here; the empty box only keeps the common code compiling.
 */
@Composable
actual fun CollabEditorView(
    assets: CollabEditorAssets,
    host: CollabEditorHost,
    onPage: (CollabEditorPage?) -> Unit,
    modifier: Modifier,
    obscured: Boolean,
) {
    Box(modifier)
}
