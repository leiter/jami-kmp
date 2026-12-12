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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The hand-over of an archive opened from outside to the import screen (plan_tv A5). */
class ImportArchiveStateTest {

    @Test
    fun anOfferedArchiveIsTakenOnce() {
        ImportArchiveState.offer("/cache/import_1.jac")
        assertEquals("/cache/import_1.jac", ImportArchiveState.pendingPath.value)
        assertEquals("/cache/import_1.jac", ImportArchiveState.consume())
        // Taken: the navigation stops firing and a second consume finds nothing.
        assertNull(ImportArchiveState.pendingPath.value)
        assertNull(ImportArchiveState.consume())
    }

    @Test
    fun aNewerArchiveReplacesAnUntakenOne() {
        ImportArchiveState.offer("/cache/a.jac")
        ImportArchiveState.offer("/cache/b.jac")
        assertEquals("/cache/b.jac", ImportArchiveState.consume())
    }
}
