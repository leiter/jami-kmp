package net.jami.model

import kotlin.test.Test
import kotlin.test.assertEquals

class ContactEventTest {

    @Test
    fun testContactEventFromInteraction() {
        val interaction = Interaction("account1").apply {
            id = 42
            author = "jami:peer123"
            timestamp = 1000L
            status = Interaction.InteractionStatus.SUCCESS
        }

        val event = ContactEvent(interaction)

        assertEquals(42, event.id)
        assertEquals("jami:peer123", event.author)
        assertEquals(1000L, event.timestamp)
        assertEquals(Interaction.InteractionType.CONTACT, event.type)
        assertEquals(ContactEvent.Event.ADDED, event.event)
        assertEquals(1, event.mIsRead)
    }

    @Test
    fun testContactEventIncomingRequest() {
        val interaction = Interaction("account1").apply {
            status = Interaction.InteractionStatus.UNKNOWN
        }

        val event = ContactEvent(interaction)
        assertEquals(ContactEvent.Event.INCOMING_REQUEST, event.event)
    }

    @Test
    fun testContactEventFromTime() {
        val time = 1234567890000L
        val event = ContactEvent(time)

        assertEquals(time, event.timestamp)
        assertEquals(ContactEvent.Event.ADDED, event.event)
        assertEquals(Interaction.InteractionType.CONTACT, event.type)
        assertEquals(Interaction.InteractionStatus.SUCCESS, event.status)
    }

    @Test
    fun commitTimestampWinsOverTheContactsOwnDate() {
        // A swarm member event is dated by its commit, not by when this device happened to learn
        // about the contact. Without this the event claimed to have happened now, and the chat's
        // day separators -- drawn before the first message of each day -- put "Today" at the very
        // top of a conversation, above its own invitation and join events.
        val contact = Contact(Uri.fromString("jami:peer123"))
        contact.addedDate = 1000L

        val event = ContactEvent("account1", contact, 55_000L)

        assertEquals(55_000L, event.timestamp, "the commit's time, not the contact's")
        assertEquals("account1", event.account)
        assertEquals(contact, event.contact)
        assertEquals(Interaction.InteractionType.CONTACT, event.type)
    }

    @Test
    fun aContactWithNoAddedDateStillTakesTheCommitTime() {
        // The case that actually bit: a contact read from the cache has no addedDate at all, so
        // the two-argument constructor fell back to the current time.
        val event = ContactEvent("account1", Contact(Uri.fromString("jami:peer123")), 42L)
        assertEquals(42L, event.timestamp)
    }

    @Test
    fun testContactEventFromContact() {
        val contact = Contact(Uri.fromString("jami:peer123"))
        contact.addedDate = 1000L

        val event = ContactEvent("account1", contact)

        assertEquals("account1", event.account)
        assertEquals(contact, event.contact)
        assertEquals("jami:peer123", event.author)
        assertEquals(1000L, event.timestamp)
        assertEquals(ContactEvent.Event.ADDED, event.event)
    }

    @Test
    fun testContactEventFromTrustRequest() {
        val contact = Contact(Uri.fromString("jami:peer123"))
        val request = TrustRequest(
            accountId = "account1",
            from = Uri.fromString("jami:peer123"),
            timestamp = 2000L,
            conversationUri = Uri(Uri.SWARM_SCHEME, "conv123"),
            profile = null,
            mode = Conversation.Mode.OneToOne
        )

        val event = ContactEvent("account1", contact, request)

        assertEquals("account1", event.account)
        assertEquals(request, event.request)
        assertEquals(contact, event.contact)
        assertEquals(2000L, event.timestamp)
        assertEquals(ContactEvent.Event.INCOMING_REQUEST, event.event)
        assertEquals(Interaction.InteractionStatus.UNKNOWN, event.status)
    }

    @Test
    fun testSetEvent() {
        val event = ContactEvent(1000L)

        assertEquals(ContactEvent.Event.ADDED, event.event)

        event.setEvent(ContactEvent.Event.BLOCKED)
        assertEquals(ContactEvent.Event.BLOCKED, event.event)
    }

    @Test
    fun testEventFromConversationAction() {
        assertEquals(ContactEvent.Event.INVITED, ContactEvent.Event.fromConversationAction("add"))
        assertEquals(ContactEvent.Event.ADDED, ContactEvent.Event.fromConversationAction("join"))
        assertEquals(ContactEvent.Event.REMOVED, ContactEvent.Event.fromConversationAction("remove"))
        assertEquals(ContactEvent.Event.BLOCKED, ContactEvent.Event.fromConversationAction("ban"))
        assertEquals(ContactEvent.Event.UNBLOCKED, ContactEvent.Event.fromConversationAction("unban"))
        assertEquals(ContactEvent.Event.UNKNOWN, ContactEvent.Event.fromConversationAction("invalid"))
    }
}
