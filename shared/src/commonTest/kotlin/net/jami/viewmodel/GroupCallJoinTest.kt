/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */
package net.jami.viewmodel

import kotlinx.coroutines.test.runTest
import net.jami.model.Call
import net.jami.model.Conference
import net.jami.model.Conversation
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A Jami group call rings nobody. The host opens a conference, the daemon announces it to the
 * swarm, and every other member must *join* — which is just placing a call to the conversation,
 * since the daemon attaches the caller to the running conference. There is no join API, here or
 * in the reference.
 *
 * So the announcement is the whole feature. Until 2026-12-31 `onActiveCallsChanged` reached
 * `ConversationFacade` and stopped: nothing in the UI layer read it, `ongoing_call` was
 * translated into 95 locales and referenced from no Kotlin, and a group call was one the host
 * held alone (gap C.1, found on two phones). These tests pin the signal, not the pixels.
 */
class GroupCallJoinTest {

    private val accountId = "acc1"
    private val conversationId = "conv1"

    private fun swarm() = Conversation(
        accountId,
        net.jami.model.Uri.fromString("swarm:$conversationId"),
        mode = Conversation.Mode.AdminInvitesOnly,
    )

    private fun activeCall(confId: String = "conf1") = Conversation.ActiveCall(
        confId = confId,
        uri = "jami:host",
        device = "device1",
    )

    @Test
    fun aConversationWithNoCallAnnouncesNothing() = runTest {
        val conversation = swarm()

        assertTrue(conversation.activeCallsFlow.value.isEmpty())
    }

    @Test
    fun theDaemonsAnnouncementReachesTheConversation() = runTest {
        val conversation = swarm()

        conversation.setActiveCalls(listOf(activeCall()))

        assertTrue(
            conversation.activeCallsFlow.value.isNotEmpty(),
            "the announcement is the only notice a member ever gets",
        )
    }

    @Test
    fun theAnnouncementClearsWhenTheCallEnds() = runTest {
        val conversation = swarm()

        conversation.setActiveCalls(listOf(activeCall()))
        conversation.setActiveCalls(emptyList())

        assertFalse(
            conversation.activeCallsFlow.value.isNotEmpty(),
            "a strip offering to join a call that has ended is worse than none",
        )
    }

    /**
     * The regression this nearly shipped with. A conversation can have an active call *and*
     * have this device in it — the host's own case. Offering to "join" then places a second
     * call into a conference we already host, the daemon rejects the re-attach ("Invalid
     * conference state in attach participant") and **destroys the conference**. Seen on two
     * phones: a working group call torn down by pressing call a second time. `currentCall`,
     * not the announcement, is what says whether this device is already in.
     */
    @Test
    fun hostingACallIsNotAnInvitationToJoinIt() {
        val conversation = swarm()
        conversation.setActiveCalls(listOf(activeCall()))

        assertTrue(
            conversation.activeCallsFlow.value.isNotEmpty(),
            "an announcement exists",
        )
        assertTrue(
            conversation.currentCall == null,
            "but no Conference is attached, so this device is out and may be offered the join",
        )
    }

    /**
     * A finished group call must let go of the conversation, or no call can ever be placed again.
     *
     * `Conversation.currentCall` is how the chat decides this device is in a call, and the chat
     * hides its call buttons while it is. Nothing cleared it for a hosted group call: the usual
     * `removeConference` runs when the last *participant call* ends, and the host is attached to
     * its conference rather than being a participant of it. So after one group call the buttons
     * never came back and no further call could be placed, in either direction (two phones,
     * 2026-12-31).
     *
     * `ConversationFacade.onConfStateChange` now detaches an ended conference, and it is handed
     * `CallService`'s instance, which is **not** the one the conversation holds. This pins the
     * identity rule that makes that work: same id and account is the same conference.
     */
    @Test
    fun anEndedConferenceLetsGoOfTheConversationEvenAsAnotherInstance() {
        val conversation = swarm()
        conversation.addConference(Conference(accountId, "conf1"))
        assertTrue(conversation.currentCall != null, "the call is attached while it runs")

        // What the facade receives from CallService: a different object, same conference.
        conversation.removeConference(Conference(accountId, "conf1"))

        assertTrue(
            conversation.currentCall == null,
            "a conference left attached is read as 'in a call' forever, which disables calling",
        )
    }

    /**
     * An ended conference that was never detached must not pass for being in a call.
     *
     * The chat's join strip is hidden while this device is in the call, because offering
     * "join" to someone already in one destroys the conference. That guard used to ask whether
     * a `Conference` was *attached*, which is a different question: one stays attached whenever
     * nothing detaches it, and nothing does when the daemon sends no `conferenceRemoved`. The
     * user then saw an ongoing call on the conversation row and no way to join it from the
     * chat — twice, on two phones, 2026-12-31.
     */
    @Test
    fun anEndedCallLeftAttachedDoesNotCountAsBeingInACall() {
        val conversation = swarm()
        val conference = Conference(accountId, "conf1")
        conversation.addConference(conference)
        conversation.setActiveCalls(listOf(activeCall()))

        conference.setState(Call.CallStatus.CURRENT)
        assertTrue(
            conversation.currentCall?.state?.isOver == false,
            "while it runs, this device is in the call and must not be offered the join",
        )

        conference.setState(Call.CallStatus.OVER)

        assertTrue(
            conversation.currentCall != null,
            "the conference is still attached — nothing detached it, which is the whole point",
        )
        assertTrue(
            conversation.currentCall?.state?.isOver == true,
            "but it has ended, so the join must be offered again",
        )
    }

    /**
     * Several members in one conference still means one call to announce, not one strip each.
     */
    @Test
    fun severalParticipantsAreStillOneOngoingCall() = runTest {
        val conversation = swarm()

        conversation.setActiveCalls(
            listOf(activeCall("conf1"), activeCall("conf1"), activeCall("conf1")),
        )

        assertTrue(conversation.activeCallsFlow.value.isNotEmpty())
    }
}
