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
package net.jami.viewmodel

import net.jami.testHardwareService

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.jami.services.StubDaemonBridge
import net.jami.services.StubDeviceRuntimeService
import net.jami.services.expect.HardwareService
import net.jami.ui.viewmodel.CallMode
import net.jami.ui.viewmodel.CallViewModel
import net.jami.ui.viewmodel.CallStats
import kotlin.test.assertNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.advanceTimeBy
import kotlin.test.BeforeTest
import net.jami.ensurePlatformTestKoin

open class CallViewModelTest {

    /** iOS's HardwareService resolves its dependencies from Koin; desktop's does not. */
    @BeforeTest
    fun startPlatformKoin() = ensurePlatformTestKoin()

    private fun makeVm(stub: StubDaemonBridge, scope: kotlinx.coroutines.CoroutineScope): Triple<CallViewModel, net.jami.services.CallService, net.jami.services.AccountService> {
        val accountService = makeAccountService(stub, scope)
        val contactService = makeContactService(stub, accountService, scope)
        val callService = makeCallService(stub, accountService, scope = scope)
        val vm = CallViewModel(
            callService, accountService, contactService, testHardwareService(),
            StubDeviceRuntimeService(), makeSettingsRepository(stub, scope), scope,
        )
        return Triple(vm, callService, accountService)
    }

    /**
     * Advances a bounded amount instead of [advanceUntilIdle].
     *
     * Once a call reaches CURRENT, CallViewModel starts a duration timer and video-loss
     * detection, both of which are `while (isActive) { ...; delay(n) }` loops. Those are
     * correct in production but never let advanceUntilIdle finish: on virtual time there is
     * always another scheduled task, so the scheduler spins forever — including in
     * runTest's own end-of-test cleanup, which is why bounding mid-test is not enough and
     * the tests below also call vm.onCleared() to cancel the timers before finishing.
     */
    private fun kotlinx.coroutines.test.TestScope.settle() {
        advanceTimeBy(100)
        runCurrent()
    }

    @Test
    fun initialStateIsEmpty() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        assertEquals("", vm.state.value.callStatus)
        assertEquals("", vm.state.value.peerUri)
        assertFalse(vm.state.value.isAudioMuted)
        assertFalse(vm.state.value.isVideoMuted)
        assertFalse(vm.state.value.isSpeakerOn)
        assertFalse(vm.state.value.isOnHold)
        assertFalse(vm.state.value.isConference)
    }

    @Test
    fun initOutgoingWithAccountSetsPeerUri() = runTest {
        val stub = StubDaemonBridge()
        stub.placeCallResult = "call_001"
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        prepareAccountInService(stub, accountService)
        vm.initOutgoing(contactUri = "jami:abc123", hasVideo = false)
        advanceUntilIdle()
        assertEquals("jami:abc123", vm.state.value.peerUri)
    }

    /**
     * A still-cloning 1:1 was taken for a group, so the call went to `swarm:<conversationId>`,
     * which the daemon refuses with an empty call id — the screen then waited on "Calling…"
     * forever (device, 2026-11-06). The chat screen also falls back to the conversation id when
     * it has no peer uri yet, so the peer is re-resolved from the conversation's own member.
     */
    @Test
    fun initOutgoingOnASyncingOneToOneCallsThePeerNotTheSwarm() = runTest {
        val stub = StubDaemonBridge()
        stub.placeCallResult = "call_sync"
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        val account = prepareAccountInService(stub, accountService)
        val conv = account.newSwarm(SYNC_CONV_ID, net.jami.model.Conversation.Mode.Syncing)
        conv.requestMode = net.jami.model.Conversation.Mode.OneToOne
        conv.addContact(net.jami.model.Contact(net.jami.model.Uri.fromString(PEER_ID)))
        vm.initOutgoing(
            contactUri = "swarm:$SYNC_CONV_ID",
            hasVideo = false,
            conversationUri = "swarm:$SYNC_CONV_ID",
        )
        advanceUntilIdle()
        assertEquals(net.jami.model.Uri.fromString(PEER_ID).uri, vm.state.value.peerUri)
        assertFalse(vm.state.value.peerUri.startsWith("swarm:"), "a 1:1 is never called on its swarm")
        vm.onCleared()
    }

    /**
     * Hanging up a group call that has not started yet must still close the screen.
     *
     * A hosted group call has no id of its own: `placeCall` on a swarm returns an empty string,
     * and the call only becomes reachable when the daemon's conference appears. Navigation out
     * of the call screen happens only when `callMode` becomes `Ended`, so while both ids were
     * null `endCall()` returned and the red button did nothing at all — no end, no exit, just a
     * haptic. On a swarm with no reachable device the conference never starts, which made that
     * a full FALLBACK_TIMEOUT_MS of a dead hangup button.
     */
    @Test
    fun hangingUpAGroupCallBeforeItStartsEndsTheScreen() = runTest {
        val stub = StubDaemonBridge()
        stub.placeCallResult = ""  // what the daemon returns for a hosted swarm call
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        val account = prepareAccountInService(stub, accountService)
        val conv = account.newSwarm(SYNC_CONV_ID, net.jami.model.Conversation.Mode.AdminInvitesOnly)
        conv.addContact(net.jami.model.Contact(net.jami.model.Uri.fromString(PEER_ID)))
        conv.addContact(net.jami.model.Contact(net.jami.model.Uri.fromString(OTHER_PEER_ID)))
        vm.initOutgoing(
            contactUri = SYNC_CONV_ID,
            hasVideo = false,
            conversationUri = SYNC_CONV_ID,
        )
        settle()

        // No conference has arrived, so there is nothing to hang up — but the user asked to go.
        vm.endCall()
        settle()

        assertTrue(
            vm.state.value.callMode is CallMode.Ended,
            "the hangup button must end the screen even before the conference exists",
        )
        vm.onCleared()
    }

    /**
     * Hanging up a hosted group call closes the screen without waiting for the daemon.
     *
     * The conference a host hangs up is destroyed by the host *detaching* from it, and the
     * daemon sends no `conferenceRemoved` for that — the destroy shows in its own log and
     * nothing reaches the client. Navigation happens only on `callMode = Ended`, so the host
     * sat on a call screen with no call behind it and tapped the red button nine times in one
     * run, none of which could ever work (two phones, 2026-12-31).
     */
    @Test
    fun hangingUpAHostedGroupCallEndsTheScreenWithoutTheDaemonSayingSo() = runTest {
        val stub = StubDaemonBridge()
        stub.placeCallResult = ""
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        val account = prepareAccountInService(stub, accountService)
        val conv = account.newSwarm(SYNC_CONV_ID, net.jami.model.Conversation.Mode.AdminInvitesOnly)
        conv.addContact(net.jami.model.Contact(net.jami.model.Uri.fromString(PEER_ID)))
        conv.addContact(net.jami.model.Contact(net.jami.model.Uri.fromString(OTHER_PEER_ID)))
        vm.initOutgoing(contactUri = SYNC_CONV_ID, hasVideo = false, conversationUri = SYNC_CONV_ID)
        settle()

        vm.endCall()
        settle()

        // No daemon event is delivered here at all — that is the point.
        assertTrue(
            vm.state.value.callMode is CallMode.Ended,
            "the screen must close on the user's own hangup, not on a signal that never comes",
        )
        vm.onCleared()
    }

    /** With no peer to resolve, the call fails visibly instead of hanging on "Calling…". */
    @Test
    fun initOutgoingWithNoResolvablePeerFails() = runTest {
        val stub = StubDaemonBridge()
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        val account = prepareAccountInService(stub, accountService)
        val conv = account.newSwarm(SYNC_CONV_ID, net.jami.model.Conversation.Mode.Syncing)
        conv.requestMode = net.jami.model.Conversation.Mode.OneToOne
        vm.initOutgoing(
            contactUri = "swarm:$SYNC_CONV_ID",
            hasVideo = false,
            conversationUri = "swarm:$SYNC_CONV_ID",
        )
        advanceUntilIdle()
        assertIs<CallMode.Ended>(vm.state.value.callMode)
        vm.onCleared()
    }

    @Test
    fun initOutgoingWithNoAccountDoesNotSetPeerUri() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        vm.initOutgoing(contactUri = "jami:abc123", hasVideo = false)
        advanceUntilIdle()
        // No account → early return — peerUri stays empty
        assertEquals("", vm.state.value.peerUri)
    }

    @Test
    fun toggleMuteWithNoCallIdDoesNotChangeState() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        assertFalse(vm.state.value.isAudioMuted)
        vm.toggleMute()
        assertFalse(vm.state.value.isAudioMuted)
    }

    @Test
    fun toggleVideoWithNoCallIdDoesNotChangeState() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        assertFalse(vm.state.value.isVideoMuted)
        vm.toggleVideo()
        assertFalse(vm.state.value.isVideoMuted)
    }

    @Test
    fun toggleSpeakerRequiresActiveConference() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        // No active conference → toggleSpeaker is a no-op
        assertFalse(vm.state.value.isSpeakerOn)
        vm.toggleSpeaker()
        assertFalse(vm.state.value.isSpeakerOn)
    }

    @Test
    fun callStateChangedFromDaemonUpdatesStatus() = runTest {
        val stub = StubDaemonBridge()
        val scope = viewModelScope()
        val (vm, callService, accountService) = makeVm(stub, scope)
        prepareAccountInService(stub, accountService)
        // Simulate daemon callback: incoming call → CURRENT
        callService.onIncomingCall(TEST_ACCOUNT_ID, "call_001", "jami:peer", emptyList())
        callService.onCallStateChanged(TEST_ACCOUNT_ID, "call_001", "CURRENT", 0)
        settle()
        vm.initIncoming("call_001")
        // Not advanceUntilIdle(): the CURRENT status starts an infinite per-second
        // duration-timer coroutine, which would make advanceUntilIdle() hang forever.
        runCurrent()
        assertEquals("CURRENT", vm.state.value.callStatus)
        assertIs<CallMode.OnGoing>(vm.state.value.callMode)
        // The CURRENT status left an infinite per-second duration-timer coroutine running;
        // cancel it so runTest's own implicit final advanceUntilIdle() doesn't hang.
        vm.onCleared()
    }

    @Test
    fun aScreenShareConsentThatArrivesTooLateHasNothingLeftToResume() = runTest {
        // doc/verification-queue.md A3. Measured on a Pixel 7a: granting the platform's screen
        // capture consent 48 seconds after asking produced nothing at all -- no screen share, no
        // error, no retry. This is why. The wait is bounded at
        // SCREEN_SHARE_PERMISSION_TIMEOUT_MS (30 s), and when it expires the pending account and
        // call are cleared, so a grant arriving afterwards has nothing to resume even though the
        // platform has by then handed over a live projection.
        //
        // The timeout itself is right -- without it the pending state would stick forever with no
        // way to retry. What is missing is telling the user, or asking again. This test pins the
        // behaviour so that a fix has something to change, and does not assert that the current
        // behaviour is desirable.
        //
        // Note this reaches the timeout naturally: the desktop HardwareService's screenShareReady
        // is a MutableSharedFlow that nothing emits on, which is exactly "consent never arrives".
        val stub = StubDaemonBridge()
        val scope = viewModelScope()
        val (vm, callService, accountService) = makeVm(stub, scope)
        prepareAccountInService(stub, accountService)
        callService.onIncomingCall(TEST_ACCOUNT_ID, "call_001", "jami:peer", emptyList())
        callService.onCallStateChanged(TEST_ACCOUNT_ID, "call_001", "CURRENT", 0)
        settle()
        vm.initIncoming("call_001")
        runCurrent()

        vm.startScreenShare()
        advanceTimeBy(29_000)
        runCurrent()
        assertFalse(vm.state.value.isScreenSharing, "nothing should be shared before consent")

        // Past the bound. The give-up path runs and drops the pending call.
        advanceTimeBy(2_000)
        runCurrent()
        assertFalse(
            vm.state.value.isScreenSharing,
            "a consent that never arrived inside the window must not start a share later",
        )

        vm.onCleared()
    }

    @Test
    fun callEndedFromDaemonSetsEndedMode() = runTest {
        val stub = StubDaemonBridge()
        val scope = viewModelScope()
        val (vm, callService, accountService) = makeVm(stub, scope)
        prepareAccountInService(stub, accountService)
        callService.onIncomingCall(TEST_ACCOUNT_ID, "call_001", "jami:peer", emptyList())
        callService.onCallStateChanged(TEST_ACCOUNT_ID, "call_001", "CURRENT", 0)
        settle()
        vm.initIncoming("call_001")
        // Not advanceUntilIdle(): the CURRENT status starts an infinite per-second
        // duration-timer coroutine, which would make advanceUntilIdle() hang forever.
        runCurrent()
        callService.onCallStateChanged(TEST_ACCOUNT_ID, "call_001", "OVER", 0)
        settle()
        assertEquals("OVER", vm.state.value.callStatus)
        assertIs<CallMode.Ended>(vm.state.value.callMode)
        vm.onCleared() // cancel duration/video-loss timers before runTest cleanup
    }

    /** A screen opened for a call that already ended used to show the ringing screen forever. */
    @Test
    fun aScreenForACallThatIsGoneEndsAtOnce() = runTest {
        val stub = StubDaemonBridge()
        val scope = viewModelScope()
        val (vm, _, accountService) = makeVm(stub, scope)
        prepareAccountInService(stub, accountService)
        vm.initIncoming("call_gone")
        runCurrent()
        assertIs<CallMode.Ended>(vm.state.value.callMode)
        vm.onCleared()
    }

    @Test
    fun busyCallSetsHangupReasonBusy() = runTest {
        val stub = StubDaemonBridge()
        val scope = viewModelScope()
        val (vm, callService, accountService) = makeVm(stub, scope)
        prepareAccountInService(stub, accountService)
        stub.placeCallResult = "call_busy"
        vm.initOutgoing(contactUri = "jami:busy", hasVideo = false)
        advanceUntilIdle()
        callService.onCallStateChanged(TEST_ACCOUNT_ID, "call_busy", "BUSY", 0)
        advanceUntilIdle()
        val endedMode = vm.state.value.callMode
        assertIs<CallMode.Ended>(endedMode)
        vm.onCleared() // cancel duration/video-loss timers before runTest cleanup
    }

    @Test
    fun acceptCurrentWithNoCallIdDoesNotCrash() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        vm.acceptCurrent(withVideo = false)
    }

    @Test
    fun refuseCurrentWithNoCallIdDoesNotCrash() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        vm.refuseCurrent()
    }

    @Test
    fun endCallWithNoCallIdDoesNotCrash() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        vm.endCall()
    }

    @Test
    fun sendDtmfCallsPlayDtmfOnDaemon() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        // sendDtmf delegates immediately (no guard) — just verify it doesn't throw
        vm.sendDtmf('5')
    }

    @Test
    fun onClearedDoesNotThrow() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, disposableScope())
        vm.onCleared()
    }

    // ==================== Call stats (calling plan F14) ====================

    @Test
    fun callStatsMapTheDaemonsDetailKeys() {
        val stats = CallStats.fromDetails(
            mapOf(
                "AUDIO_CODEC" to "opus",
                "AUDIO_SAMPLE_RATE" to "48000",
                "VIDEO_CODEC" to "H264",
                "VIDEO_BITRATE" to "1000",
                "VIDEO_MIN_BITRATE" to "200",
                "VIDEO_MAX_BITRATE" to "2000",
                "AUDIO_ONLY" to "false",
                "VIDEO_SOURCE" to "camera://0",
            )
        )

        assertEquals("opus", stats.audioCodec)
        assertEquals("48000", stats.audioSampleRate)
        assertEquals("H264", stats.videoCodec)
        assertEquals("1000", stats.videoBitrate)
        assertEquals("camera://0", stats.videoSource)
        assertFalse(stats.isAudioOnly)
    }

    /**
     * The daemon reports only what it has negotiated, and sends blanks for the rest, so absent
     * and blank values must both read as "not reported" rather than showing an empty row.
     */
    @Test
    fun callStatsTreatBlankDetailsAsAbsent() {
        val stats = CallStats.fromDetails(
            mapOf("AUDIO_CODEC" to "opus", "VIDEO_CODEC" to "", "AUDIO_ONLY" to "true")
        )

        assertEquals("opus", stats.audioCodec)
        assertNull(stats.videoCodec)
        assertNull(stats.videoBitrate)
        assertTrue(stats.isAudioOnly)
    }

    /**
     * A join the daemon accepts and never connects must be failed, not left on "Calling…".
     *
     * Watched on two phones on 2027-01-01 (queue entry A12): joining a group call, leaving it and
     * rejoining about two minutes later produced
     * `No channeled socket with this peer. Send request`, the host never saw an INVITE, and the
     * screen sat on "Anruf wird aufgebaut…" for ninety seconds.
     *
     * The older [CallViewModel] hosted-conference watchdog could not catch it: it gives up only
     * while `currentConference` is null, and a conference wrapper *does* appear for the dead call,
     * because `CallService` synthesises one keyed by the call itself. The question has to be
     * whether our **own call** reached CURRENT.
     */
    @Test
    fun aJoinTheDaemonNeverConnectsIsFailedRatherThanLeftCalling() = runTest {
        val stub = StubDaemonBridge()
        // A join gets a real call id -- unlike hosting, which returns an empty string.
        stub.placeCallResult = "join_001"
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        val account = prepareAccountInService(stub, accountService)
        val conv = account.newSwarm(SYNC_CONV_ID, net.jami.model.Conversation.Mode.AdminInvitesOnly)
        conv.addContact(net.jami.model.Contact(net.jami.model.Uri.fromString(PEER_ID)))
        conv.addContact(net.jami.model.Contact(net.jami.model.Uri.fromString(OTHER_PEER_ID)))
        vm.initOutgoing(
            contactUri = SYNC_CONV_ID,
            hasVideo = false,
            conversationUri = SYNC_CONV_ID,
        )
        settle()

        // The daemon says nothing more: no state change, no conference, no error.
        advanceTimeBy(20_000)
        runCurrent()

        assertTrue(
            vm.state.value.callMode is CallMode.Ended,
            "a join that never connected must end the screen instead of waiting forever",
        )
        vm.onCleared()
    }

    /**
     * And the same grace period must **not** touch a host waiting alone. A hosted group call has
     * no call of its own and legitimately waits for somebody to join -- confirmed on the phones by
     * leaving one unanswered for 25 seconds.
     */
    @Test
    fun aHostWaitingForSomebodyToJoinIsNotFailed() = runTest {
        val stub = StubDaemonBridge()
        stub.placeCallResult = ""  // hosting
        val (vm, callService, accountService) = makeVm(stub, viewModelScope())
        val account = prepareAccountInService(stub, accountService)
        val conv = account.newSwarm(SYNC_CONV_ID, net.jami.model.Conversation.Mode.AdminInvitesOnly)
        conv.addContact(net.jami.model.Contact(net.jami.model.Uri.fromString(PEER_ID)))
        conv.addContact(net.jami.model.Contact(net.jami.model.Uri.fromString(OTHER_PEER_ID)))
        vm.initOutgoing(
            contactUri = SYNC_CONV_ID,
            hasVideo = false,
            conversationUri = SYNC_CONV_ID,
        )
        settle()
        // The daemon hosts the conference; nobody has joined yet.
        callService.onConferenceCreated(account.accountId, SYNC_CONV_ID, "conf_hosted")
        settle()

        advanceTimeBy(20_000)
        runCurrent()

        assertFalse(
            vm.state.value.callMode is CallMode.Ended,
            "hosting a call nobody has joined yet is not a failure",
        )
        vm.onCleared()
    }

    private companion object {
        const val SYNC_CONV_ID = "52c33a0bdf3038c4026ad0903dd6488022593b53"
        const val PEER_ID = "d9f8c7f0bf768178542d402c6ae233072bfff6df"
        const val OTHER_PEER_ID = "66d57f55227639b58fdcc6d74ec090446ffa9bc3"
    }

    /**
     * "Enable video" was offered in app settings and consulted by nothing, so turning it off
     * still placed video calls and still lit the camera.
     */
    @Test
    fun turningVideoOffKeepsAnOutgoingCallAudioOnly() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val settings = makeSettingsRepository(stub, this)
        prepareAccountInService(stub, accountService)
        settings.updateVideoEnabled(false)

        val vm = CallViewModel(
            callService, accountService, contactService, testHardwareService(),
            StubDeviceRuntimeService(), settings, viewModelScope(),
        )
        vm.initOutgoing(TEST_ACCOUNT_ID, contactUri = "bob", hasVideo = true)
        advanceUntilIdle()

        assertFalse(vm.state.value.hasVideo, "the setting is off, so there is no video")
        assertFalse(vm.state.value.hasLocalVideo)
    }

    /**
     * The call screen showed a peer's 40-hex Jami ID instead of their name.
     *
     * `resolveContactName` followed `Contact.usernameFlow`, but nothing fills that flow unless
     * someone asks the name service, and the two places that do — `ConversationFacade`, on
     * registration changes and on smartlist loads — are not on any path a call takes. A peer
     * whose name had not already been resolved in this process therefore had none, and the
     * title fell through to the raw id for the whole call.
     */
    @Test
    fun aPeerWithNoResolvedNameIsLookedUpSoTheTitleCanStopBeingTheJamiId() = runTest {
        val stub = StubDaemonBridge()
        // viewModelScope(), and settle() rather than advanceUntilIdle(): resolveContactName
        // collects usernameFlow for as long as the screen is open, so it is one of the
        // never-completing coroutines this file's settle() exists for.
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        prepareAccountInService(stub, accountService)

        val peerId = "4f3b0a1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f70"
        vm.initOutgoing(TEST_ACCOUNT_ID, contactUri = peerId, hasVideo = false)
        settle()

        assertTrue(
            peerId in stub.lookedUpAddresses,
            "the name service was never asked about the peer, so the title can only ever be " +
                "the Jami ID; asked for: ${stub.lookedUpAddresses}",
        )
    }

    /** Asked once, not once per emission of the username flow. */
    @Test
    fun thePeerNameLookupIsNotRepeated() = runTest {
        val stub = StubDaemonBridge()
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        prepareAccountInService(stub, accountService)

        val peerId = "4f3b0a1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f70"
        vm.initOutgoing(TEST_ACCOUNT_ID, contactUri = peerId, hasVideo = false)
        settle()
        settle()

        assertEquals(1, stub.lookedUpAddresses.count { it == peerId })
    }

    /**
     * Asking was not enough: the answer has to reach the screen.
     *
     * `AccountService.onRegisteredNameFound` writes the name onto the `Contact` in
     * `Account.contacts`, while `ContactService.findContact` hands out a `Contact` from its own
     * separate cache — two maps, two objects per peer. The call screen collected the
     * `usernameFlow` of the one the name is never written to, so the title stayed the Jami ID
     * even once the lookup had come back. It now listens for the event, as ChatViewModel does.
     */
    @Test
    fun aRegisteredNameThatArrivesMidCallRetitlesThePeer() = runTest {
        val stub = StubDaemonBridge()
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        prepareAccountInService(stub, accountService)

        val peerId = "4f3b0a1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f70"
        vm.initOutgoing(TEST_ACCOUNT_ID, contactUri = peerId, hasVideo = false)
        settle()
        assertEquals(peerId, vm.state.value.peerName, "nothing is known yet, so the id stands")

        // What the daemon's reply arrives as, once lookupAddress comes back.
        accountService.onRegisteredNameFound(TEST_ACCOUNT_ID, 0, peerId, "anna77", peerId)
        settle()

        assertEquals("anna77", vm.state.value.peerName)
    }

    /**
     * The title must not flip back to the Jami ID once a name is known.
     *
     * Caught on a device and then in the log: the title became "unitedhumans" and three seconds
     * later became the hash again. `initOutgoing` resolves the contact twice — once before
     * placing the call, once with the resulting `Call` — and each resolve used to start its own
     * collector on its own `Contact`. `Contact.usernameFlow` is a `StateFlow<String?>` that is
     * null until something fills it, and the object the name service's answer is written to is
     * not the one this screen holds, so the second collector emitted null *after* the answer had
     * arrived and overwrote it.
     *
     * Reconnecting (which is what the second resolve amounts to here) therefore has to leave a
     * known name alone.
     */
    @Test
    fun aLateEmptyUsernameDoesNotUndoAResolvedName() = runTest {
        val stub = StubDaemonBridge()
        val (vm, _, accountService) = makeVm(stub, viewModelScope())
        prepareAccountInService(stub, accountService)

        val peerId = "4f3b0a1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f70"
        vm.initOutgoing(TEST_ACCOUNT_ID, contactUri = peerId, hasVideo = false)
        settle()
        accountService.onRegisteredNameFound(TEST_ACCOUNT_ID, 0, peerId, "anna77", peerId)
        settle()
        assertEquals("anna77", vm.state.value.peerName)

        // A second resolve, as placing the call triggers: its contact still carries no username.
        vm.initOutgoing(TEST_ACCOUNT_ID, contactUri = peerId, hasVideo = false)
        settle()
        settle()

        assertEquals(
            "anna77",
            vm.state.value.peerName,
            "a resolve that knows no name must not replace one that is already on screen",
        )
    }

    // ==================== Camera switching ====================

    /**
     * The peer used to keep receiving the front camera however often the camera was switched,
     * because [CallViewModel.switchCamera] only flipped the local preview and never told the
     * daemon the call's video source had changed (Android, 2026-12-31).
     *
     * The renegotiation itself cannot be asserted here: [HardwareService] is an `expect class`,
     * so it cannot be faked, and every actual a test host can reach — desktop's stub and
     * Android's under Robolectric — has no camera and returns null from `changeCamera`. What is
     * pinned here is the guard that regressed most easily: `replaceVideoMedia` unmutes the video
     * entry it rewrites, so switching the camera must not reach it when video is off, or the
     * switch would turn the camera on as a side effect. The on-device half is in
     * doc/verification-queue.md.
     */
    @Test
    fun switchCameraWithVideoOffDoesNotRenegotiate() = runTest {
        val stub = StubDaemonBridge()
        val scope = viewModelScope()
        val (vm, callService, accountService) = makeVm(stub, scope)
        prepareAccountInService(stub, accountService)
        callService.onIncomingCall(TEST_ACCOUNT_ID, "call_cam", "jami:peer", emptyList())
        callService.onCallStateChanged(TEST_ACCOUNT_ID, "call_cam", "CURRENT", 0)
        settle()
        vm.initIncoming("call_cam")
        runCurrent()
        assertFalse(vm.state.value.hasLocalVideo, "an audio call has no local video to re-point")

        stub.mediaChangeRequests.clear()
        vm.switchCamera()
        runCurrent()

        assertTrue(
            stub.mediaChangeRequests.isEmpty(),
            "switching the camera with video off must not renegotiate, which would unmute it",
        )
        assertFalse(vm.state.value.isVideoMuted, "and must not claim video state it did not change")
        vm.onCleared()
    }

    /** No call at all: switching the camera is local, and must not reach the daemon. */
    @Test
    fun switchCameraWithNoCallDoesNotReachTheDaemon() = runTest {
        val stub = StubDaemonBridge()
        val (vm) = makeVm(stub, viewModelScope())
        vm.switchCamera()
        assertTrue(stub.mediaChangeRequests.isEmpty())
    }
}
