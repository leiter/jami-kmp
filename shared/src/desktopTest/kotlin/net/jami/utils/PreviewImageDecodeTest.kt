/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */
package net.jami.utils

import net.jami.ui.utils.toImageBitmap
import net.jami.ui.utils.toPreviewImageBitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Decoding a picture for display at the size it is *stored* rather than the size it is *drawn*
 * is what let a chat full of photos exhaust the heap: a 12-megapixel image is ~48 MB of bitmap
 * in a 120 dp tile just as much as full-screen. These run on the Skia actual, which desktop,
 * iOS and macOS share.
 */
class PreviewImageDecodeTest {

    /** A real encoded PNG, so this exercises an actual decode rather than a stub. */
    private fun encodedImage(width: Int, height: Int): ByteArray {
        val surface = Surface.makeRasterN32Premul(width, height)
        surface.canvas.drawRect(
            Rect.makeWH(width.toFloat(), height.toFloat()),
            Paint().apply { color = 0xFF3366CC.toInt() },
        )
        return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    @Test
    fun anOversizedPictureIsDecodedDownToTheCap() {
        val bitmap = assertNotNull(encodedImage(2000, 1000).toPreviewImageBitmap(256))
        assertTrue(
            maxOf(bitmap.width, bitmap.height) <= 256,
            "longest edge was ${bitmap.width}x${bitmap.height}, over the 256 cap",
        )
    }

    @Test
    fun theAspectRatioSurvivesTheDownscale() {
        val bitmap = assertNotNull(encodedImage(2000, 1000).toPreviewImageBitmap(256))
        assertEquals(
            2.0,
            bitmap.width.toDouble() / bitmap.height,
            0.05,
            "a 2:1 picture must not be squashed by the preview decode",
        )
    }

    @Test
    fun aPictureAlreadyWithinTheCapIsLeftAlone() {
        val bitmap = assertNotNull(encodedImage(100, 80).toPreviewImageBitmap(512))
        assertEquals(100, bitmap.width, "a small picture must not be upscaled into blur")
        assertEquals(80, bitmap.height)
    }

    /**
     * The guarantee that matters to anyone who sends a photo: this is a *display* path. The
     * stored bytes are the original, so opening, sharing or exporting still yields full quality.
     */
    @Test
    fun decodingForPreviewDoesNotTouchTheSourceBytes() {
        val original = encodedImage(1600, 1200)
        val copy = original.copyOf()

        original.toPreviewImageBitmap(128)

        assertContentEquals(copy, original, "the preview decode rewrote the caller's bytes")
    }

    /** And the same bytes still decode at full size, which is what the viewer and export use. */
    @Test
    fun theSameBytesStillDecodeAtFullResolution() {
        val bytes = encodedImage(1600, 1200)
        bytes.toPreviewImageBitmap(128)

        val full = assertNotNull(bytes.toImageBitmap())
        assertEquals(1600, full.width, "the original is still available at full size")
        assertEquals(1200, full.height)
    }

    @Test
    fun rubbishBytesDecodeToNullRatherThanThrowing() {
        assertEquals(null, byteArrayOf(1, 2, 3, 4).toPreviewImageBitmap(256))
    }
}
