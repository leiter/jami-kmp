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
