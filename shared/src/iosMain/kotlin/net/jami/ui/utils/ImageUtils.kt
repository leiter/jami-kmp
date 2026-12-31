package net.jami.ui.utils

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlin.math.roundToInt
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.jami.utils.Log
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVAssetImageGenerator
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePNGRepresentation
import platform.posix.memcpy

private const val TAG = "ImageUtils"

/** JPEG quality used when re-encoding a downscaled image. */
private const val SCALE_JPEG_QUALITY = 0.85

// Longest side of a video thumbnail: the widest place one is drawn is a 280 dp chat bubble, 840 px
// at 3x, so this stays sharp there and in a gallery tile while a 4K frame shrinks about 20-fold.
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
 * Downscales [data] so its longest edge is at most [maxSize], re-encoding as JPEG.
 *
 * Returns the input untouched when it already fits, or when decoding fails — callers treat
 * this as best-effort, and sending the original is better than sending nothing.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun scaleImageBytes(data: ByteArray, maxSize: Int): ByteArray {
    if (data.isEmpty() || maxSize <= 0) return data
    return try {
        val image = UIImage.imageWithData(data.toNSData()) ?: return data
        val width = image.size.useContents { width }
        val height = image.size.useContents { height }
        val longest = maxOf(width, height)
        if (longest <= maxSize.toDouble()) return data

        val ratio = maxSize.toDouble() / longest
        val targetWidth = width * ratio
        val targetHeight = height * ratio

        // scale = 1.0 so the output is exactly targetWidth x targetHeight in pixels rather
        // than being multiplied by the screen's scale factor.
        UIGraphicsBeginImageContextWithOptions(CGSizeMake(targetWidth, targetHeight), false, 1.0)
        image.drawInRect(CGRectMake(0.0, 0.0, targetWidth, targetHeight))
        val scaled = UIGraphicsGetImageFromCurrentImageContext()
        UIGraphicsEndImageContext()

        val encoded = scaled?.let { UIImageJPEGRepresentation(it, SCALE_JPEG_QUALITY) } ?: return data
        encoded.toByteArray()
    } catch (e: Exception) {
        Log.e(TAG, "Failed to scale image: ${e.message}")
        data
    }
}

/**
 * Extracts a still frame from a video file for use as a thumbnail.
 *
 * Grabs the frame at 1 second rather than 0, since the first frame of many recordings is
 * black. [AVAssetImageGenerator] clamps to the end of shorter clips.
 */
@OptIn(ExperimentalForeignApi::class)
actual suspend fun extractVideoThumbnail(filePath: String): ImageBitmap? =
    withContext(Dispatchers.Default) {
        try {
            val url = NSURL.fileURLWithPath(filePath)
            val generator = AVAssetImageGenerator(AVAsset.assetWithURL(url)).apply {
                appliesPreferredTrackTransform = true
                // A thumbnail, not the frame: the full-resolution frame of a 4K clip, PNG-encoded,
                // cost tens of MB per tile once the media gallery showed a grid of them.
                maximumSize = CGSizeMake(THUMBNAIL_MAX_PX, THUMBNAIL_MAX_PX)
            }
            val cgImage = generator.copyCGImageAtTime(
                requestedTime = CMTimeMake(value = 1, timescale = 1),
                actualTime = null,
                error = null,
            ) ?: return@withContext null
            // copyCGImageAtTime returns a +1 reference (a "copy" rule function).
            val image = UIImage.imageWithCGImage(cgImage)
            CGImageRelease(cgImage)
            val png = UIImagePNGRepresentation(image)
                ?: return@withContext null
            png.toByteArray().toImageBitmap()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract video thumbnail: ${e.message}")
            null
        }
    }

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toNSData(): NSData = usePinned { pinned ->
    NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val bytes = ByteArray(size)
    if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, size.toULong()) }
    return bytes
}
