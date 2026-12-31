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
package net.jami.model

import net.jami.utils.currentTimeMillis

/**
 * Represents a contact-related event in a conversation.
 *
 * Events include: contact added, removed, blocked, invited, etc.
 *
 * Ported from: jami-client-android libjamiclient
 */
class ContactEvent : Interaction {

    var request: TrustRequest? = null
    var event: Event

    constructor(interaction: Interaction) : super() {
        id = interaction.id
        conversation = interaction.conversation
        author = interaction.author
        type = InteractionType.CONTACT
        timestamp = interaction.timestamp
        status = interaction.status
        mIsRead = 1
        contact = interaction.contact
        event = getEventFromStatus(interaction.status)
    }

    constructor(time: Long) : super() {
        author = null
        event = Event.ADDED
        type = InteractionType.CONTACT
        timestamp = time
        status = InteractionStatus.SUCCESS
        mIsRead = 1
    }

    constructor(accountId: String, contact: Contact) : super() {
        this.contact = contact
        account = accountId
        author = contact.uri.uri
        type = InteractionType.CONTACT
        event = Event.ADDED
        status = InteractionStatus.SUCCESS
        timestamp = contact.addedDate ?: currentTimeMillis()
        mIsRead = 1
    }

    /**
     * A contact event that happened at a known time — a swarm commit's own timestamp.
     *
     * The two-argument constructor dates the event from the *contact* instead, falling back to
     * now, which is wrong for anything read out of a swarm: the commit says when somebody was
     * invited or joined, and a cached contact has no `addedDate` at all. Every such event then
     * claimed to have happened today, and because the chat draws a day separator before the first
     * message of each day, a conversation opened at its start showed "Heute" as its very first
     * row, above its invitation and join events, with the real "28. Dezember 2026" separator
     * below them (measured on a Pixel 7a, 2026-12-31). The reference client passes the commit
     * timestamp here and has done all along; this is the argument we were missing, not a
     * different design.
     */
    constructor(accountId: String, contact: Contact, eventTimestamp: Long) : super() {
        this.contact = contact
        account = accountId
        author = contact.uri.uri
        type = InteractionType.CONTACT
        event = Event.ADDED
        status = InteractionStatus.SUCCESS
        timestamp = eventTimestamp
        mIsRead = 1
    }

    constructor(accountId: String, contact: Contact, request: TrustRequest) : super() {
        account = accountId
        this.request = request
        this.contact = contact
        author = contact.uri.uri
        timestamp = request.timestamp
        type = InteractionType.CONTACT
        event = Event.INCOMING_REQUEST
        status = InteractionStatus.UNKNOWN
        mIsRead = 1
    }

    fun setEvent(event: Event): ContactEvent {
        this.event = event
        return this
    }

    private fun getEventFromStatus(status: InteractionStatus): Event {
        return when (status) {
            InteractionStatus.SUCCESS -> Event.ADDED
            InteractionStatus.UNKNOWN -> Event.INCOMING_REQUEST
            else -> Event.UNKNOWN
        }
    }

    /**
     * Types of contact events.
     */
    enum class Event {
        UNKNOWN,
        INCOMING_REQUEST,
        INVITED,
        ADDED,
        REMOVED,
        BLOCKED,
        UNBLOCKED;

        companion object {
            fun fromConversationAction(action: String): Event = when (action) {
                "add" -> INVITED
                "join" -> ADDED
                "remove" -> REMOVED
                "ban" -> BLOCKED
                "unban" -> UNBLOCKED
                else -> UNKNOWN
            }
        }
    }
}
