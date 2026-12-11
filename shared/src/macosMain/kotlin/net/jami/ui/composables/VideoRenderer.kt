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
package net.jami.ui.composables

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlinx.coroutines.isActive
import net.jami.services.DaemonBridgeApi
import net.jami.services.IOSVideoFrameBridge
import net.jami.services.expect.HardwareService
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.koin.compose.koinInject
import kotlin.math.min

/**
 * macOS implementation of [VideoRenderer]: the daemon's frames drawn by Compose itself.
 *
 * Compose for macOS has no AppKit interop composable, and a native view laid over the window
 * would cover the call controls Compose draws on top of the video. So the wrapper keeps each
 * sink's newest frame as BGRA, and this pulls it once per display frame, makes a Skia image of
 * it and draws it aspect-fit, turned by the frame's rotation. A frame is copied twice (pixel
 * buffer → array → Skia); at 720p30 that is well within an Apple-silicon Mac's means.
 *
 * Remote video is the sink named after [callId] (as on iOS); the local preview is the daemon's
 * camera sink ([HardwareService.localVideoSinkId]), mirrored like a mirror.
 */
@Composable
actual fun VideoRenderer(
    modifier: Modifier,
    callId: String,
    isLocalVideo: Boolean
) {
    val hardwareService: HardwareService = koinInject()
    val daemonBridge: DaemonBridgeApi = koinInject()
    val frames = daemonBridge as? IOSVideoFrameBridge
    val localSinkId by hardwareService.localVideoSinkId.collectAsState()
    val sinkId = if (isLocalVideo) localSinkId else callId

    var current by remember { mutableStateOf<ShownFrame?>(null) }

    LaunchedEffect(sinkId, frames) {
        current?.image?.close()
        current = null
        if (sinkId == null || frames == null) return@LaunchedEffect
        var sequence = 0L
        var buffer: ByteArray? = null
        while (isActive) {
            withFrameNanos { }
            val copy = frames.copyVideoFrame(sinkId, sequence, buffer) ?: continue
            sequence = copy.sequence
            buffer = copy.pixels
            val image = Image.makeRaster(
                ImageInfo(copy.width, copy.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE),
                copy.pixels,
                copy.rowBytes,
            )
            val previous = current
            current = ShownFrame(image, copy.rotation)
            previous?.image?.close()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            current?.image?.close()
            current = null
        }
    }

    Canvas(modifier = modifier.background(Color.Black)) {
        val frame = current ?: return@Canvas
        val image = frame.image
        val quarterTurn = ((frame.rotation % 180) + 180) % 180 == 90
        val imageWidth = if (quarterTurn) image.height.toFloat() else image.width.toFloat()
        val imageHeight = if (quarterTurn) image.width.toFloat() else image.height.toFloat()
        val scale = min(size.width / imageWidth, size.height / imageHeight)
        drawIntoCanvas { canvas ->
            val skia = canvas.nativeCanvas
            skia.save()
            skia.translate(size.width / 2f, size.height / 2f)
            skia.rotate(frame.rotation.toFloat())
            if (isLocalVideo) skia.scale(-1f, 1f)
            val w = image.width * scale
            val h = image.height * scale
            skia.drawImageRect(
                image,
                Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
                Rect.makeXYWH(-w / 2f, -h / 2f, w, h),
                FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE),
                null,
                true,
            )
            skia.restore()
        }
    }
}

private class ShownFrame(val image: Image, val rotation: Int)
