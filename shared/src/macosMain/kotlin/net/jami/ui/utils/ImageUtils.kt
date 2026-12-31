package net.jami.ui.utils

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.jami.utils.Log
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVAssetImageGenerator
import platform.AppKit.NSBitmapImageFileType
import platform.AppKit.NSBitmapImageRep
import platform.AppKit.representationUsingType
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.posix.memcpy
import kotlin.math.roundToInt

private const val TAG = "ImageUtils"

/** JPEG quality used when re-encoding a downscaled image (as on iOS, 0.85). */
private const val SCALE_JPEG_QUALITY = 85

// As on iOS: the widest place a video thumbnail is drawn is a 280 dp chat bubble.
private const val THUMBNAIL_MAX_PX = 840.0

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

/**
 * Downscales [data] so its longest edge is at most [maxSize], re-encoding as JPEG — the iOS
 * actual's contract, done with Skia instead of UIKit. This returned its input unchanged, so a
 * profile photo picked on the Mac went into the vCard at full camera resolution.
 *
 * Returns the input untouched when it already fits or cannot be decoded.
 */
actual fun scaleImageBytes(data: ByteArray, maxSize: Int): ByteArray {
    if (data.isEmpty() || maxSize <= 0) return data
    return try {
        val image = Image.makeFromEncoded(data)
        val longest = maxOf(image.width, image.height)
        if (longest <= maxSize) return data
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
        surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG, SCALE_JPEG_QUALITY)?.bytes
            ?: data
    } catch (e: Exception) {
        Log.e(TAG, "Failed to scale image: ${e.message}")
        data
    }
}

/**
 * A still frame of a video, for its thumbnail — as on iOS (the frame at 1 s; many recordings
 * start black). This returned null, so videos showed no preview on the Mac.
 */
@OptIn(ExperimentalForeignApi::class)
actual suspend fun extractVideoThumbnail(filePath: String): ImageBitmap? =
    withContext(Dispatchers.Default) {
        try {
            val generator = AVAssetImageGenerator(AVAsset.assetWithURL(NSURL.fileURLWithPath(filePath))).apply {
                appliesPreferredTrackTransform = true
                maximumSize = CGSizeMake(THUMBNAIL_MAX_PX, THUMBNAIL_MAX_PX)
            }
            val cgImage = generator.copyCGImageAtTime(
                requestedTime = CMTimeMake(value = 1, timescale = 1),
                actualTime = null,
                error = null,
            ) ?: return@withContext null
            // copyCGImageAtTime returns a +1 reference; the bitmap rep retains its own.
            val rep = NSBitmapImageRep(cGImage = cgImage)
            CGImageRelease(cgImage)
            val png = rep.representationUsingType(NSBitmapImageFileType.NSBitmapImageFileTypePNG, emptyMap<Any?, Any?>())
                ?: return@withContext null
            png.toByteArray().toImageBitmap()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract video thumbnail: ${e.message}")
            null
        }
    }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val bytes = ByteArray(size)
    if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, size.toULong()) }
    return bytes
}
