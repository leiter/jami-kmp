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
package net.jami.ui.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * An account archive (`.jac`) opened from outside the app, on its way to the import screen
 * (doc/plan_tv.md, A5; the reference's `ImportArchiveReceiverActivity`, which this app lacked on
 * phones too). The platform layer copies the file somewhere readable and calls [offer]; both
 * navigation graphs open the import screen while [pendingPath] is set, and that screen takes the
 * path with [consume], which also stops the navigation from firing again.
 */
object ImportArchiveState {
    private val _pendingPath = MutableStateFlow<String?>(null)
    val pendingPath: StateFlow<String?> = _pendingPath.asStateFlow()

    fun offer(path: String) {
        _pendingPath.value = path
    }

    fun consume(): String? = _pendingPath.value.also { _pendingPath.value = null }
}
