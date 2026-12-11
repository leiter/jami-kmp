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
package net.jami.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.action_cancel
import jami_kmp.shared.generated.resources.take_a_photo
import org.jetbrains.compose.resources.stringResource

/**
 * Take a photo with the Mac's camera, in [CameraCaptureWindow]. This reported null at once, so
 * "Take photo" in the chat did nothing on the Mac. Camera permission is asked before this by the
 * screen (PermissionRequesterEffect).
 */
@Composable
actual fun ImageCaptureEffect(
    show: Boolean,
    onImageCaptured: (path: String?) -> Unit,
) {
    val takeLabel = stringResource(Res.string.take_a_photo)
    val cancelLabel = stringResource(Res.string.action_cancel)
    val callback by rememberUpdatedState(onImageCaptured)
    DisposableEffect(show) {
        if (!show) return@DisposableEffect onDispose {}
        val window = CameraCaptureWindow(takeLabel, cancelLabel) { path -> callback(path) }
        if (!window.open()) callback(null)
        // Leaving the screen with the window open closes it (and reports null, once).
        onDispose { window.finish(null) }
    }
}

@Composable
actual fun VideoCaptureEffect(
    show: Boolean,
    onVideoCaptured: (path: String?) -> Unit,
    onUnavailable: () -> Unit,
) {
    // No camera recording on this platform yet.
    if (show) onUnavailable()
}
