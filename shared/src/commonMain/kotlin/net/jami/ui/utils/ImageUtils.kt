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

/**
 * Decodes raw image bytes (JPEG/PNG) into a Compose ImageBitmap.
 * Returns null if decoding fails or is not supported on this platform.
 */
expect fun ByteArray.toImageBitmap(): ImageBitmap?

/**
 * Decode image bytes for **display only**, at no more than [maxSize] pixels on the longest edge.
 *
 * [toImageBitmap] decodes at full resolution, which is what a picture is *stored* at, not what a
 * screen ever draws. A 12-megapixel phone photo is about 48 MB of bitmap (4032 x 3024 x 4 bytes)
 * whether it is shown full-screen or in a 120 dp grid tile, so a chat holding a handful of them
 * exhausts the heap. That is not hypothetical: on 2026-12-31 a Pixel 7a with many images in one
 * conversation was killed by the low-memory killer, which took Play Services and the Bluetooth
 * stack down with it. Use this at every site that draws more than one picture at a time.
 *
 * **This never touches the stored file.** It only limits how many pixels are decoded into memory
 * to draw; the bytes on disk are untouched, so opening, sharing, forwarding or exporting the
 * picture still gives the original at full quality. Contrast [scaleImageBytes], which re-encodes
 * and is for the *sending* path.
 *
 * Android: bounds-only pass, then a power-of-two `inSampleSize`, so the full image is never
 * allocated at all.
 * Skia platforms (iOS, macOS, desktop): Skia has no sub-sampled decode, so the image is decoded
 * and then scaled down, and only the small copy is retained. Peak use is still one full-size
 * decode, but the steady state — which is what a list of many pictures costs — is the small one.
 *
 * Returns null if decoding fails. A picture already within [maxSize] is returned as-is.
 */
expect fun ByteArray.toPreviewImageBitmap(maxSize: Int): ImageBitmap?

/**
 * Scale image bytes so the longest side is ≤ [maxSize] pixels, then re-encode
 * as JPEG at quality 88. Returns the original bytes unchanged if already within
 * bounds or if decoding fails.
 *
 * Android: full scaling via BitmapFactory + inSampleSize + createScaledBitmap.
 * Other platforms: stub — returns [data] unchanged until platform support is added.
 */
expect fun scaleImageBytes(data: ByteArray, maxSize: Int = 512): ByteArray

/**
 * Extract the first frame of a video file as an [ImageBitmap].
 * Returns null if extraction fails or is not supported on this platform.
 *
 * Android: uses [android.media.MediaMetadataRetriever].
 * Other platforms: stub — returns null.
 */
expect suspend fun extractVideoThumbnail(filePath: String): ImageBitmap?
