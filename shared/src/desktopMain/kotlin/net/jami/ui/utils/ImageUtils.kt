/*
 *  Copyright (C) 2004-2025 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */
package net.jami.ui.utils

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlin.math.roundToInt
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

actual fun ByteArray.toImageBitmap(): ImageBitmap? = try {
    Image.makeFromEncoded(this).toComposeImageBitmap()
} catch (e: Exception) {
    null
}

actual fun ByteArray.toPreviewImageBitmap(maxSize: Int): ImageBitmap? = try {
    val image = Image.makeFromEncoded(this)
    val longest = maxOf(image.width, image.height)
    if (longest <= maxSize || maxSize <= 0) {
        image.toComposeImageBitmap()
    } else {
        // Skia decodes whole or not at all, so unlike Android the full image does exist for a
        // moment. What matters for a list of pictures is the steady state: only this small copy
        // is retained, and the full one is collected.
        val ratio = maxSize.toFloat() / longest
        val width = (image.width * ratio).roundToInt().coerceAtLeast(1)
        val height = (image.height * ratio).roundToInt().coerceAtLeast(1)
        val surface = Surface.makeRasterN32Premul(width, height)
        surface.canvas.drawImageRect(
            image,
            Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
            Rect.makeWH(width.toFloat(), height.toFloat()),
            FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR),
            null,
            true,
        )
        surface.makeImageSnapshot().toComposeImageBitmap()
    }
} catch (e: Exception) {
    null
}

// Android-first stub: scaling not yet implemented on Desktop.
actual fun scaleImageBytes(data: ByteArray, maxSize: Int): ByteArray = data

actual suspend fun extractVideoThumbnail(filePath: String): ImageBitmap? = null
