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

/**
 * Files to send for a paste (⌘V / Ctrl+V) in the message field: files copied in the file
 * manager, or an image on the clipboard saved to a temporary PNG. Empty when the clipboard holds
 * text — that paste is the text field's — or nothing sendable, or when the platform has no such
 * paste (on Android and iOS, images arrive through the keyboard or the system paste menu, which
 * the field does not take yet).
 *
 * Called on the key press, on the main thread.
 */
expect fun clipboardFilesForPaste(): List<String>
