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
package net.jami.utils

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreImage.CIDetector
import platform.CoreImage.CIDetectorTypeQRCode
import platform.CoreImage.CIImage
import platform.CoreImage.CIQRCodeFeature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Reads the generated code back with the system's own QR detector, as a scanning phone would. */
@OptIn(ExperimentalForeignApi::class)
class QRCodeDecodeTest {

    /**
     * The defect behind the missing iOS QR code, and it needs no GPU: the scale was read from a
     * struct that had already been freed, so the image was not the requested size and could not be drawn.
     */
    @Test
    fun theCodeIsScaledToTheRequestedSize() {
        for (size in listOf(128, 256)) {
            val image = assertNotNull(QRCodeUtils.scaledCode("jami:abc123", size))
            image.extent.useContents {
                assertEquals(size.toDouble(), this.size.width, 0.01)
                assertEquals(size.toDouble(), this.size.height, 0.01)
            }
        }
    }

    @Test
    fun generatedCodesDecodeToTheirInput() {
        if (!canRenderQrCodes()) return
        val id = "a1b2c3d4e5f60718293a4b5c6d7e8f9001122334"
        for (input in listOf(id, "jami-auth://$id/123456")) {
            val code = assertNotNull(QRCodeUtils.encodeStringAsQRCodeData(input), "no code for $input")
            assertEquals(listOf<String?>(input), decode(code))
        }
    }

    private fun decode(code: QRCodeData): List<String?> {
        val rgba = ByteArray(code.data.size * 4)
        code.data.forEachIndexed { i, argb ->
            rgba[i * 4] = (argb shr 16).toByte()
            rgba[i * 4 + 1] = (argb shr 8).toByte()
            rgba[i * 4 + 2] = argb.toByte()
            rgba[i * 4 + 3] = (argb shr 24).toByte()
        }
        return rgba.usePinned { pinned ->
            val colorSpace = CGColorSpaceCreateDeviceRGB()
            val context = CGBitmapContextCreate(
                pinned.addressOf(0), code.width.convert(), code.height.convert(), 8u,
                (code.width * 4).convert(), colorSpace,
                CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
            )
            val image = CGBitmapContextCreateImage(context)
            try {
                val detector = assertNotNull(CIDetector.detectorOfType(CIDetectorTypeQRCode, null, null))
                detector.featuresInImage(CIImage.imageWithCGImage(image))
                    .map { (it as CIQRCodeFeature).messageString }
            } finally {
                CGImageRelease(image)
                CGContextRelease(context)
                CGColorSpaceRelease(colorSpace)
            }
        }
    }
}
