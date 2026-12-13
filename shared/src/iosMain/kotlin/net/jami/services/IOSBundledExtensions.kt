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
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package net.jami.services

import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager

/**
 * The extensions shipped inside the app: each `App.app/JamiExtensions/<id>` folder with a
 * `manifest.json`, whose code is `App.app/Frameworks/<id>.framework` (the daemon finds it there,
 * doc/patches/daemon-ios-bundled-extensions.patch). iOS runs only code signed with the app, so
 * these are the only extensions it can have; there is no install from a file.
 */
object IOSBundledExtensions : BundledExtensions {
    override fun roots(): List<String> {
        val resources = NSBundle.mainBundle.resourcePath ?: return emptyList()
        val folder = "$resources/JamiExtensions"
        val fm = NSFileManager.defaultManager
        @Suppress("UNCHECKED_CAST")
        val names = fm.contentsOfDirectoryAtPath(folder, null) as? List<String> ?: return emptyList()
        return names.sorted()
            .map { "$folder/$it" }
            .filter { fm.fileExistsAtPath("$it/manifest.json") }
    }
}
