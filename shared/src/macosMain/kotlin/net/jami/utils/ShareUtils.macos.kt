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
import platform.AppKit.NSApp
import kotlinx.cinterop.useContents
import platform.Foundation.NSMinYEdge
import platform.AppKit.NSSharingServicePicker
import platform.AppKit.NSWorkspace
import platform.Foundation.NSMakeRect
import platform.Foundation.NSURL

/**
 * The system share menu (Mail, Messages, AirDrop, Notes, …), as on iOS's activity sheet. This
 * used to perform the *first* service the system listed, without asking — usually Mail or
 * AirDrop, whichever came first. Anchored at the middle of the front window: the share actions
 * are in menus and dialogs that are gone by the time this runs, so there is no button to point at.
 */
@OptIn(ExperimentalForeignApi::class)
private fun showSharePicker(items: List<Any>) {
    val view = (NSApp?.keyWindow ?: NSApp?.mainWindow)?.contentView ?: return
    val anchor = view.bounds.let { b ->
        b.useContents { NSMakeRect(size.width / 2, size.height / 2, 1.0, 1.0) }
    }
    NSSharingServicePicker(items = items).showRelativeToRect(anchor, ofView = view, preferredEdge = NSMinYEdge)
}

actual fun shareText(subject: String, body: String) = showSharePicker(listOf(body))

actual fun shareFile(path: String) = showSharePicker(listOf(NSURL.fileURLWithPath(path)))

actual fun openFile(path: String): Boolean =
    NSWorkspace.sharedWorkspace.openURL(NSURL.fileURLWithPath(path))

/**
 * Privacy & Security in System Settings, where the camera, microphone and contacts switches
 * are. macOS has no per-app page; the pane lists Jami under each permission it asked for.
 */
actual fun openAppSettings(): Boolean {
    val url = NSURL.URLWithString("x-apple.systempreferences:com.apple.preference.security?Privacy") ?: return false
    return NSWorkspace.sharedWorkspace.openURL(url)
}
