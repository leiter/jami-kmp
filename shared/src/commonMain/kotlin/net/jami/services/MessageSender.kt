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
package net.jami.services

import net.jami.model.Contact
import net.jami.model.Conversation
import net.jami.model.Uri

/**
 * Who sent [conversation]'s last message: the interaction's own contact, else the member
 * matching its author, else — in a 1:1 — the peer. Never `Conversation.contact`, which throws
 * for a group by design.
 */
internal fun messageSender(conversation: Conversation): Contact? {
    val last = conversation.lastEventFlow.value
    last?.contact?.let { return it }
    last?.author?.takeIf { it.isNotBlank() }?.let { author ->
        conversation.contacts.firstOrNull { it.uri.rawRingId == Uri.fromString(author).rawRingId }
            ?.let { return it }
    }
    return conversation.contactOrNull
}
