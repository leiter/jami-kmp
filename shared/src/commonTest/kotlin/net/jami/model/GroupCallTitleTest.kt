/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */
package net.jami.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A group call is named by its conversation, and that name arrives late.
 *
 * [Conversation.title] falls back to the members when the group has no profile name yet, so on
 * a device that has not resolved the group it is a list of raw 40-hex Jami IDs. The call screen
 * used to read it once, when placing the call, and never again — so the host's screen showed
 * `d9f8c7f0bf768178542d402c6ae233072b…` for a whole call while the other phone, which already
 * had the profile, showed "thanksGroup" (two phones, 2026-12-31).
 *
 * These pin the fallback's shape and, most of all, that the title *changes* when the profile
 * lands — which is the thing the screen has to follow.
 */
class GroupCallTitleTest {

    private fun group(): Conversation = Conversation(
        "acc1",
        Uri.fromString("swarm:a505c42cb947432377a2da4089a6ce98c6736847"),
        mode = Conversation.Mode.AdminInvitesOnly,
    )

    @Test
    fun anUnresolvedGroupIsNamedByItsSwarmId() {
        val conversation = group()

        // No profile, no members: nothing to name it by.
        assertEquals(conversation.uri.rawRingId, conversation.title)
        assertTrue(
            conversation.title.length == 40,
            "this is the 40-hex id a user should never be shown for a named group",
        )
    }

    @Test
    fun theProfileNameWinsOnceItArrives() {
        val conversation = group()
        val before = conversation.title

        conversation.setProfile(Profile(displayName = "thanksGroup", avatar = null))

        assertEquals("thanksGroup", conversation.title)
        assertTrue(
            before != conversation.title,
            "the title changes after the call is already placed, which is exactly why " +
                "reading it once is not enough",
        )
    }
}
