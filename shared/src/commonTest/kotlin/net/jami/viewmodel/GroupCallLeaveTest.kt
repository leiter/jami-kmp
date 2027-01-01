/*
 *  Copyright (C) 2004-2027 Savoir-faire Linux Inc.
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
package net.jami.viewmodel

import net.jami.model.Call
import net.jami.model.Conference
import net.jami.model.Contact
import net.jami.model.Uri
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Leaving a group call has to end **our own call**, not the conference.
 *
 * Reported from the device as "it doesn't hang up, call is still on" (2027-01-01, queue entry
 * A12): the joiner's screen closed while the daemon kept the call `CURRENT` and the host went on
 * counting two people.
 *
 * A joiner holds exactly one [Call] — the one it placed — and the [Conference] wrapper is keyed by
 * *that call's id*. So `conf.id` is a **call** id, and handing it to `hangUpConference` asks the
 * daemon to tear down a conference that does not exist under that id. Nothing happens, while the
 * client has already marked the call ended locally.
 *
 * The regression came in with the participant-count fix of 2026-12-31, which added
 * `participantInfo.size <= 1` to [Conference.isSimpleCall] so a joiner's screen would render the
 * daemon's roster. `endCall` was deciding *which daemon API to call* from that same flag, and the
 * two are different questions. These tests pin the distinction so the rendering rule cannot quietly
 * move the hangup again.
 */
class GroupCallLeaveTest {

    private companion object {
        const val OWN_CALL_ID = "5855385030463075"
        const val CONV_ID = "a505c42cb947432377a2da4089a6ce98c6736847"
    }

    /** The joiner's shape, exactly as the phones reported it: `conv=null participants=1 info=2`. */
    private fun joinerConference(): Conference {
        val own = Call(
            account = "acc1",
            daemonId = OWN_CALL_ID,
            peerUri = Uri(Uri.SWARM_SCHEME, CONV_ID),
            isIncoming = false,
        )
        return Conference(own).apply {
            // Two people in the daemon's roster: the host and us.
            setInfo(listOf(
                Conference.ParticipantInfo(
                    null, Contact(Uri.fromString("66d57f55227639b58fdcc6d74ec090446ffa9bc3")),
                    emptyMap(),
                ),
                Conference.ParticipantInfo(
                    own, Contact(Uri.fromString("d9f8c7f0bf7662e6b0ba0f1ff0c5a9e2a9e5f4b1")),
                    emptyMap(),
                ),
            ))
        }
    }

    @Test
    fun aJoinersWrapperIsKeyedByItsOwnCallSoItIsNotADaemonConference() {
        val conf = joinerConference()

        assertEquals(OWN_CALL_ID, conf.id, "the wrapper is keyed by the joiner's own call")
        assertTrue(
            !conf.isConference,
            "the daemon holds no conference under a joiner's own call id, so this must not " +
                "report itself as one — it is what decides hangUpConference vs hangUp",
        )
    }

    /**
     * The trap, stated outright: the joiner's conference is **not** a simple call either, because
     * the daemon's roster has two people in it. Anything deciding "conference or not" from
     * `!isSimpleCall` gets the wrong answer here, and that is precisely the bug.
     */
    @Test
    fun theJoinerIsNeitherASimpleCallNorAConference() {
        val conf = joinerConference()

        assertTrue(!conf.isSimpleCall, "two people in the roster — the screen must draw a roster")
        assertTrue(!conf.isConference, "but the daemon has no conference under this id")
    }

    /**
     * The host's, by contrast, really is a conference: the daemon names the conversation it runs
     * on, which is what `isConference` keys off. The hosting path must keep using
     * `hangUpConference`.
     */
    @Test
    fun aHostedConferenceStillReportsItselfAsOne() {
        val hosted = Conference("acc1", "8684919264790134").apply { conversationId = CONV_ID }

        assertTrue(
            hosted.isConference,
            "a hosted conference names its conversation, and hangUpConference is right for it",
        )
    }
}
