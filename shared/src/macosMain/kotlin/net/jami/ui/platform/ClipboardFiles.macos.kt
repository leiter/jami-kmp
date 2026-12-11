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

import kotlinx.cinterop.ExperimentalForeignApi
import net.jami.utils.Log
import platform.AppKit.NSBitmapImageFileType
import platform.AppKit.NSBitmapImageRep
import platform.AppKit.NSPasteboard
import platform.AppKit.NSPasteboardTypePNG
import platform.AppKit.NSPasteboardTypeString
import platform.AppKit.NSPasteboardTypeTIFF
import platform.AppKit.NSPasteboardURLReadingFileURLsOnlyKey
import platform.AppKit.representationUsingType
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.writeToFile
import platform.Foundation.NSURL

/**
 * Files copied in Finder first (pasteboard file URLs; reading them is what gives the sandboxed
 * app access), then a copied image — a screenshot with ⌃⇧⌘4, an image copied in Preview or a
 * browser — saved as PNG under a unique temporary folder. Text on the clipboard wins over an
 * image, so pasting rich text from another app pastes its words, not a picture of them.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun clipboardFilesForPaste(): List<String> {
    val pasteboard = NSPasteboard.generalPasteboard
    val files = pasteboard.readObjectsForClasses(
        listOf(NSURL.`class`()),
        mapOf<Any?, Any?>(NSPasteboardURLReadingFileURLsOnlyKey to true),
    )?.mapNotNull { (it as? NSURL)?.path }.orEmpty()
    if (files.isNotEmpty()) return files

    val types = pasteboard.types.orEmpty()
    if (NSPasteboardTypeString in types) return emptyList()
    val png = pasteboard.dataForType(NSPasteboardTypePNG)
        ?: pasteboard.dataForType(NSPasteboardTypeTIFF)?.let { tiff ->
            NSBitmapImageRep(data = tiff).representationUsingType(
                NSBitmapImageFileType.NSBitmapImageFileTypePNG, emptyMap<Any?, Any?>()
            )
        }
        ?: return emptyList()

    val stamp = NSDateFormatter().apply { dateFormat = "yyyyMMdd_HHmmss_SSS" }.stringFromDate(NSDate())
    val dir = NSTemporaryDirectory() + "jami_pasted_$stamp"
    if (!NSFileManager.defaultManager.createDirectoryAtPath(dir, true, null, null)) {
        Log.e(TAG, "Could not create $dir")
        return emptyList()
    }
    val path = "$dir/image_${stamp.substring(0, 15)}.png"
    if (!png.writeToFile(path, atomically = true)) {
        Log.e(TAG, "Could not write the pasted image to $path")
        return emptyList()
    }
    return listOf(path)
}

private const val TAG = "ClipboardFiles"
