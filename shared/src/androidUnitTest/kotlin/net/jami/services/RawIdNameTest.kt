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
package net.jami.services

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A call notification must never announce a caller as a hex string.
 *
 * Reported on 2027-01-01, after answering a group call: the notification showed a raw id.
 * `Conference.getBestName()` walks `firstCall` -> the peer's `rawRingId.take(12)` -> the
 * conference id, and for a hosted group call the peer uri *is* the swarm id, so it resolves to
 * no contact and every branch yields hex.
 */
class RawIdNameTest {

    @Test
    fun aJamiFingerprintIsARawId() {
        assertTrue("a505c42cb947432377a2da4089a6ce98c6736847".looksLikeARawId())
        assertTrue("66d57f55227639b58fdcc6d74ec090446ffa9bc3".looksLikeARawId())
    }

    @Test
    fun aTruncatedFingerprintIsStillARawId() {
        // The exact shape the notification was showing: rawRingId.take(12).
        assertTrue("a505c42cb947".looksLikeARawId())
        assertTrue("d9f8c7f0bf76".looksLikeARawId())
    }

    @Test
    fun aConferenceIdIsARawId() {
        // The last fallback in Conference.getBestName(), observed live as 2886636996109439.
        assertTrue("2886636996109439".looksLikeARawId())
    }

    @Test
    fun anOrdinaryNameIsNot() {
        assertFalse("unitedhumans".looksLikeARawId())
        assertFalse("peace4us".looksLikeARawId())
        assertFalse("thanksGroup".looksLikeARawId())
        assertFalse("scenario-stranger".looksLikeARawId())
        assertFalse("Jami 2".looksLikeARawId())
        assertFalse("e2e-olive-salmon".looksLikeARawId())
    }

    @Test
    fun ashortNameIsNeverTreatedAsARawId() {
        // "Bob", "Ada" and "Abe" are all hex by spelling. The length floor is what keeps a
        // short real name from being hidden behind "Ongoing call".
        assertFalse("Bob".looksLikeARawId())
        assertFalse("Ada".looksLikeARawId())
        assertFalse("decaf".looksLikeARawId())
        assertFalse("".looksLikeARawId())
    }

    /**
     * The known false positive, stated rather than hidden: a display name of eight or more
     * characters drawn only from a-f and digits reads as an id. "deadbeef" and a group called
     * "12345678" lose their name and show the call-type label instead. Judged the better error
     * -- a wrong-looking generic label beats presenting somebody with a fingerprint.
     */
    @Test
    fun aHexLookingRealNameIsAKnownFalsePositive() {
        assertTrue("deadbeef".looksLikeARawId())
        assertTrue("12345678".looksLikeARawId())
    }
}
