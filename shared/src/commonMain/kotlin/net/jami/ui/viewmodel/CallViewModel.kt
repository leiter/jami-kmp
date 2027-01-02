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
package net.jami.ui.viewmodel

import androidx.lifecycle.ViewModel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.jami.model.Call
import net.jami.model.Call.CallStatus
import net.jami.model.Call.HangupReason
import net.jami.model.Conference
import net.jami.model.Conversation
import net.jami.model.Uri
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import net.jami.services.AccountEvent
import net.jami.services.AccountService
import net.jami.repository.SettingsRepository
import net.jami.services.CallService
import net.jami.services.ContactService
import net.jami.services.DeviceRuntimeService
import net.jami.services.AudioOutputs
import net.jami.services.expect.AudioOutput
import net.jami.services.expect.AudioOutputType
import net.jami.services.expect.HardwareService
import net.jami.services.expect.VideoEvent
import net.jami.utils.Log
import net.jami.model.VideoLossState

/**
 * Mode of the current call — drives which CallScreen composable is shown.
 */
sealed class CallMode {
    object Incoming : CallMode()
    object Outgoing : CallMode()
    object OnGoing : CallMode()
    object OnHold : CallMode()
    data class Ended(val reason: HangupReason) : CallMode()
}

/**
 * A call that can be used as the target of an attended transfer.
 */
data class CallPickerItem(val callId: String, val peerName: String)

/**
 * Negotiated media details for the current call, as the daemon reports them.
 *
 * Every field can be absent: the daemon only fills in what has been negotiated, so an audio-only
 * call has no video codec and a call still connecting may have neither.
 */
data class CallStats(
    val audioCodec: String? = null,
    val audioSampleRate: String? = null,
    val videoCodec: String? = null,
    val videoBitrate: String? = null,
    val videoMinBitrate: String? = null,
    val videoMaxBitrate: String? = null,
    val isAudioOnly: Boolean = false,
    val videoSource: String? = null,
) {
    companion object {
        /** Keys from libjami `call_const.h`, namespace libjami::Call::Details. */
        fun fromDetails(details: Map<String, String>): CallStats = CallStats(
            audioCodec = details["AUDIO_CODEC"]?.ifBlank { null },
            audioSampleRate = details["AUDIO_SAMPLE_RATE"]?.ifBlank { null },
            videoCodec = details["VIDEO_CODEC"]?.ifBlank { null },
            videoBitrate = details["VIDEO_BITRATE"]?.ifBlank { null },
            videoMinBitrate = details["VIDEO_MIN_BITRATE"]?.ifBlank { null },
            videoMaxBitrate = details["VIDEO_MAX_BITRATE"]?.ifBlank { null },
            isAudioOnly = details["AUDIO_ONLY"]?.toBoolean() ?: false,
            videoSource = details["VIDEO_SOURCE"]?.ifBlank { null },
        )
    }
}

/**
 * One message in the in-call chat, resolved for display.
 */
data class InCallMessageUi(
    val author: String,
    val body: String,
    val timestamp: Long,
    val isOutgoing: Boolean,
)

/**
 * Conference mixer layouts understood by the daemon (libjami::Layout).
 */
object ConferenceLayout {
    const val GRID = 0
    const val ONE_BIG = 1
    const val ONE_BIG_WITH_SMALL = 2
}

/**
 * Minimal participant info surfaced to the UI.
 */
data class ParticipantUi(
    val callId: String,
    val displayName: String,
    /** Participant account URI (bare ring id) — needed to address moderation calls. */
    val peerUri: String = "",
    /** Participant device ID from the conference info — the daemon resolves mutes by it. */
    val deviceId: String = "",
    val sinkId: String = "",
    val isModerator: Boolean = false,
    val isAudioMuted: Boolean = false,
    val isVideoMuted: Boolean = false,
    val isHandRaised: Boolean = false,
    val isActive: Boolean = false,
    val isLocal: Boolean = false
)

/**
 * Full UI state for the call screen.
 */
/** What a cancelled call lacked; see [CallState.missingInput]. */
enum class MissingInput { Microphone, CameraAndMicrophone }

data class CallState(
    val callMode: CallMode = CallMode.Outgoing,
    val callStatus: String = "",
    val peerName: String = "",
    val peerUri: String = "",
    /** Profile picture of the peer, or null for initials. */
    val peerAvatar: ByteArray? = null,
    /** Registered name shown under [peerName] when the two differ (Android's number line). */
    val peerSubtitle: String = "",
    val duration: Long = 0L,
    val isAudioMuted: Boolean = false,
    val isVideoMuted: Boolean = false,
    val isRecording: Boolean = false,
    val isSpeakerOn: Boolean = false,
    /** The route the call's audio is on. */
    val audioOutput: AudioOutput = AudioOutput(AudioOutputType.INTERNAL),
    /** Routes the user can pick; the audio button is disabled when there is only one. */
    val audioOutputs: List<AudioOutput> = emptyList(),
    /** The route picker, shown when a headset makes a plain speaker toggle ambiguous. */
    val isAudioOutputPickerVisible: Boolean = false,
    val hasMicPermission: Boolean = true,
    val hasCamPermission: Boolean = true,
    /** False on a TV without a microphone / camera: no permission prompt or banner then. */
    val hasMicHardware: Boolean = true,
    val hasCamHardware: Boolean = true,
    val isIncoming: Boolean = false,
    val isOnHold: Boolean = false,
    val isConference: Boolean = false,
    val isModerator: Boolean = false,
    val isConferenceLocked: Boolean = false,
    val isVideo: Boolean = false,
    val participantCount: Int = 1,
    val participants: List<ParticipantUi> = emptyList(),
    val conferenceLayout: Int = 0,
    val isHandRaised: Boolean = false,
    /** The peer put us on hold — media stops while the call stays CURRENT. */
    val isPeerHolding: Boolean = false,
    /** At least one remote participant is recording the call. */
    val isRemoteRecording: Boolean = false,
    /** Chat exchanged inside this call, oldest first. Lives only for the call's duration. */
    val inCallMessages: List<InCallMessageUi> = emptyList(),
    /** In-call messages received since the chat sheet was last open. */
    val unreadInCallMessages: Int = 0,
    /**
     * Negotiated media details from the daemon (codecs, sample rate, bitrate), refreshed while
     * the stats panel is open. Empty when the panel has never been opened.
     */
    val callStats: CallStats? = null,
    /** Display names of the remote participants currently recording, comma separated. */
    val remoteRecordingBy: String = "",
    val hangupReason: HangupReason = HangupReason.NONE,
    /**
     * Set when a call was cancelled before it started because the device has no way to send
     * audio or video (a TV without a microphone or camera): the screen says so instead of a
     * plain "call ended". Reference: Error.NO_MICROPHONE / NO_INPUT.
     */
    val missingInput: MissingInput? = null,
    // Video state
    val hasVideo: Boolean = false,
    val hasLocalVideo: Boolean = false,
    val hasRemoteVideo: Boolean = false,
    val remoteVideoSinkId: String = "",
    val isFrontCamera: Boolean = true,
    val isLocalPreviewVisible: Boolean = true,
    val remoteVideoWidth: Int = 0,
    val remoteVideoHeight: Int = 0,
    val isScreenSharing: Boolean = false,
    // Network resilience
    val videoLoss: VideoLossState = VideoLossState(),
)

/**
 * ViewModel for the active call screen. Mirrors the logic of CallPresenter from
 * jami-android-client libjamiclient (787 LOC), adapted for KMP Kotlin Flows.
 *
 * Entry points:
 *  - [initOutgoing] — user places an outgoing call from a conversation screen.
 *  - [initIncoming] — attaches to an existing incoming call (from notification tap).
 */
class CallViewModel(
    private val callService: CallService,
    private val accountService: AccountService,
    private val contactService: ContactService,
    private val hardwareService: HardwareService,
    private val deviceRuntimeService: DeviceRuntimeService,
    private val settingsRepository: SettingsRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : ViewModel() {
    private val scope = scope

    /** Peers already asked about by [requestPeerNameLookup], so the daemon is asked once each. */
    private val requestedNameLookups = mutableSetOf<String>()

    /**
     * The inputs to [callPeerTitle] that do not come from the name service, kept so a lookup
     * that lands mid-call can rebuild the title without re-reading the contact.
     */
    private var peerProfileName: String? = null
    private var peerContactName: String? = null
    private var peerRawId: String = ""
    /** Best registered name known for the peer; see [rememberPeerUsername]. */
    private var peerUsername: String? = null
    private var peerNameEventsJob: Job? = null
    private var peerNameJob: Job? = null

    private val _cameraPermissionRequest = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val cameraPermissionRequest: SharedFlow<Unit> = _cameraPermissionRequest.asSharedFlow()

    private val _micPermissionRequest = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val micPermissionRequest: SharedFlow<Unit> = _micPermissionRequest.asSharedFlow()

    private val _state = MutableStateFlow(CallState())
    val state: StateFlow<CallState> = _state.asStateFlow()

    /**
     * Microphone RMS level, 0..1, for the level ring on the mute button. Deliberately *not* part
     * of [CallState]: the daemon sends about ten values a second and putting it there would
     * recompose the whole call screen at that rate. Only the mute button collects it.
     */
    val micLevel: StateFlow<Float> = callService.localAudioLevel

    /** Metering runs only while the call screen is on screen; see [onCleared]. */
    fun setMicMeterEnabled(enabled: Boolean) = callService.setMicrophoneMeterEnabled(enabled)

    private var currentCallId: String? = null
    private var currentAccountId: String? = null
    private var currentConference: Conference? = null
    private var durationJob: Job? = null
    private var callStartTime: Long = 0L
    private var confUpdatesJob: Job? = null
    private var callUpdatesJob: Job? = null

    // Video loss tracking
    private var videoLossJob: Job? = null
    private var lastRemoteVideoEventTime: Long = 0L
    private var lastLocalVideoEventTime: Long = 0L
    private var remoteVideoRetries: Int = 0
    private val VIDEO_LOSS_TIMEOUT_MS = 2000L
    private val MAX_VIDEO_LOSS_RETRIES = 5
    private val RETRY_INTERVAL_MS = 2000L
    private val FALLBACK_TIMEOUT_MS = 15000L

    // ==================== Entry points ====================

    /**
     * Initiate a new outgoing call from a conversation.
     * Mirrors CallPresenter.initOutGoing().
     */
    fun initOutgoing(accountId: String = "", contactUri: String, hasVideo: Boolean, conversationUri: String? = null) {
        Log.d(TAG, "initOutgoing: contactUri=$contactUri hasVideo=$hasVideo conversationUri=$conversationUri")
        _state.value = _state.value.copy(
            hasMicPermission = deviceRuntimeService.hasMicrophonePermission(),
            hasCamPermission = deviceRuntimeService.hasCameraPermission(),
            hasMicHardware = hasMicrophone(),
            hasCamHardware = hasCamera(),
        )
        if (!deviceRuntimeService.hasMicrophonePermission() && hasMicrophone()) {
            _micPermissionRequest.tryEmit(Unit)
        }
        scope.launch {
            val resolvedAccountId = accountId.ifEmpty {
                accountService.currentAccount.value?.accountId ?: return@launch
            }
            currentAccountId = resolvedAccountId
            // A group call is hosted on the conversation, not on a peer: the target is
            // `swarm:<conversationId>`, as in ConversationPresenter.goToGroupCall(), which passes
            // conversation.uri as both the number and the conversation. There is no single peer to
            // call, and handing the daemon a bare conversation id makes it look for devices
            // belonging to that id and fail with "No devices found" / code 480.
            val account = accountService.getAccount(resolvedAccountId)
            val conversation = conversationUri
                ?.let { account?.getSwarm(Uri.fromString(it).rawRingId) }
            val isGroupCall = conversation?.isSwarmGroup == true
            // A 1:1 must be called on its peer, never on the conversation: the daemon answers a
            // `swarm:` target with an empty call id (there is no device behind a conversation id)
            // and nothing then reaches the UI. The chat screen falls back to the conversation id
            // when it has no peer uri yet, so re-resolve it from the conversation's own member
            // before trusting it.
            val requestedPeer = Uri.fromString(contactUri)
            val peerUri = when {
                isGroupCall -> conversation!!.uri
                contactUri.isNotEmpty() && !requestedPeer.isSwarm -> requestedPeer
                else -> conversation?.contactOrNull?.uri ?: run {
                    Log.w(TAG, "initOutgoing: no peer to call — contactUri='$contactUri' " +
                        "conversationUri=$conversationUri mode=${conversation?.mode}")
                    _state.value = _state.value.copy(
                        callMode = CallMode.Ended(HangupReason.ERROR),
                        callStatus = CallStatus.FAILURE.name,
                        hangupReason = HangupReason.ERROR,
                    )
                    return@launch
                }
            }

            // Mirror CallPresenter.initOutGoing(): video only if the device has a camera —
            // and only if the user has left "Enable video" on. That setting was offered in
            // app settings and consulted by nothing, so turning it off still placed video
            // calls and still lit the camera.
            val videoAllowed = settingsRepository.callSettings.value.videoEnabled
            val effectiveVideo = hasVideo && videoAllowed && hardwareService.hasCamera()
            // Nothing to send at all (a TV with no microphone, and no camera for this call):
            // cancelled before it is placed, as ConversationPresenter.goToCall does.
            if (!effectiveVideo && !hasMicrophone()) {
                Log.w(TAG, "initOutgoing: no microphone and no video, call cancelled")
                _state.value = _state.value.copy(
                    callMode = CallMode.Ended(HangupReason.ERROR),
                    callStatus = CallStatus.FAILURE.name,
                    hangupReason = HangupReason.ERROR,
                    missingInput = if (hasVideo) MissingInput.CameraAndMicrophone
                        else MissingInput.Microphone,
                )
                return@launch
            }
            Log.d(TAG, "initOutgoing: resolvedAccount=$resolvedAccountId peerUri=${peerUri.uri} scheme=${peerUri.scheme} isGroupCall=$isGroupCall effectiveVideo=$effectiveVideo")
            Log.d(TAG, "initOutgoing: conv=${conversation?.uri?.uri} isSwarm=${conversation?.isSwarm} " +
                "mode=${conversation?.mode} requestMode=${conversation?.requestMode} " +
                "request=${conversation?.request?.mode} contacts=${conversation?.contacts?.map { it.uri.uri }}")

            _state.value = _state.value.copy(
                callMode = CallMode.Outgoing,
                callStatus = CallStatus.SEARCHING.name,
                peerUri = peerUri.uri,
                // A group has no peer to resolve a name for, so name the call by the conversation.
                peerName = if (isGroupCall) conversation!!.title else peerUri.rawRingId,
                isIncoming = false,
                hasVideo = effectiveVideo,
                hasLocalVideo = effectiveVideo,
                isFrontCamera = hardwareService.isPreviewFromFrontCamera
            )
            // The outgoing screen showed the raw jami: URI for the whole call: only the
            // incoming path ever looked the contact up.
            if (!isGroupCall) resolveContactName(resolvedAccountId, peerUri, call = null)
            else followGroupTitle(conversation!!)

            try {
                // The swarm uri, not the raw id the route carries: CallService.placeCall and the
                // Call it builds both test `isSwarm` on it.
                val convUri = conversation?.uri ?: conversationUri?.let { Uri.fromString(it) }
                Log.d(TAG, "initOutgoing: calling placeCall accountId=$resolvedAccountId uri=${peerUri.uri} convUri=${convUri?.uri}")
                val call = callService.placeCall(
                    accountId = resolvedAccountId,
                    contactUri = peerUri,
                    hasVideo = effectiveVideo,
                    conversationUri = convUri
                )
                Log.d(TAG, "initOutgoing: placeCall returned daemonId=${call.daemonId}")
                currentCallId = call.daemonId
                if (!isGroupCall) resolveContactName(resolvedAccountId, peerUri, call)
                val daemonId = call.daemonId
                if (daemonId != null) {
                    subscribeToConferenceUpdates(daemonId)
                    // Joining a group call is quick when it works — about a second from
                    // placeCall to CURRENT — because there is nobody to ring: the daemon
                    // attaches us to a conference that is already running. When it does not
                    // work it can fail *silently*: after a previous conference was torn down,
                    // a join got its call id and then the daemon reported "No channeled socket
                    // with this peer", the host never saw an INVITE, and nothing further was
                    // ever emitted — no connection, no error, no timeout. The screen sat on
                    // "Calling…" indefinitely (two phones, 2026-12-31).
                    //
                    // The hosted path has had a watchdog for this for a while; a join needs the
                    // same, and the same grace period. A 1:1 call keeps waiting, because there
                    // a long wait means the person has not picked up yet, which is not a fault.
                    if (isGroupCall) watchJoinedCallConnects(daemonId)
                } else {
                    // A hosted group call has no call id of its own; it is tracked through the
                    // conference the daemon runs on the conversation.
                    subscribeToHostedConference(call)
                    // ...which also means nothing fails if the daemon never hosts one — a swarm
                    // with no reachable device bootstraps with 0 peers and simply never answers.
                    // Without this the screen waits on "Calling…" with no error, so give up
                    // after the same grace period the video fallback uses.
                    watchHostedConferenceStart()
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    callMode = CallMode.Ended(HangupReason.ERROR),
                    callStatus = CallStatus.FAILURE.name,
                    hangupReason = HangupReason.ERROR
                )
                hardwareService.closeAudioState()
            }
        }
    }

    /**
     * Attach to an existing incoming daemon call (arrived via notification).
     * Mirrors CallPresenter.initIncomingCall() and LetsJam's initializeAcceptedCall().
     *
     * If the call is already CURRENT when this is called (e.g. the user accepted it from
     * the notification action button and the app was then opened, or they are returning to
     * an active call via the ongoing-call notification) we jump straight to OnGoing mode
     * instead of Incoming — this avoids a flash of the ringing UI for a call that is
     * already connected.
     */
    fun initIncoming(callId: String, actionViewOnly: Boolean = false) {
        val call = callService.getCall(callId)
        currentCallId = callId
        currentAccountId = call?.account

        // Detect if video is offered in the incoming call by checking media list
        val hasVideoOffered = call?.mediaList?.any { media ->
            media.mediaType == net.jami.model.Media.MediaType.MEDIA_TYPE_VIDEO
        } ?: false

        // Map current daemon call state to a UI mode. Mirrors LetsJam's
        // initializeAcceptedCall() which queries the daemon for current state so the UI
        // never shows the ringing screen for a call that is already answered.
        val initialMode: CallMode = when (call?.callStatus) {
            Call.CallStatus.CURRENT -> CallMode.OnGoing
            Call.CallStatus.HOLD -> CallMode.OnHold
            Call.CallStatus.OVER,
            Call.CallStatus.HUNGUP,
            Call.CallStatus.FAILURE,
            Call.CallStatus.BUSY -> CallMode.Ended(
                call.hangupReason.takeIf { it != Call.HangupReason.NONE } ?: Call.HangupReason.REMOTE
            )
            // An ended call is removed from CallService, so a screen opened for it afterwards
            // (a late notification tap or navigation) finds nothing. It used to show the
            // ringing screen, which then never went away (iPhone, 2026-11-18).
            null -> {
                Log.w(TAG, "initIncoming: call $callId is gone; closing the screen")
                CallMode.Ended(Call.HangupReason.REMOTE)
            }
            else -> CallMode.Incoming
        }

        if (call != null) {
            currentAccountId = call.account
            _state.value = _state.value.copy(
                callMode = initialMode,
                callStatus = call.callStatus.name,
                peerUri = call.peerUri.uri,
                peerName = call.peerUri.rawRingId,
                isIncoming = call.isIncoming,
                isVideo = hasVideoOffered,
                hasVideo = hasVideoOffered,
                hasLocalVideo = hasVideoOffered,
                isFrontCamera = hardwareService.isPreviewFromFrontCamera
            )
            resolveContactName(call.account, call.peerUri, call)
        } else {
            _state.value = _state.value.copy(
                callMode = initialMode,
                isIncoming = true,
                peerUri = callId,
                isVideo = hasVideoOffered
            )
        }

        subscribeToConferenceUpdates(callId)
    }

    // ==================== Incoming preview ====================

    /**
     * Start the local camera preview while an incoming video call is ringing.
     * Mirrors Android's CallFragment.initIncomingCallDisplay(hasVideo=true):
     * the user sees their own camera feed in the background before deciding to accept.
     * Call this only after camera permission is confirmed and [state.isVideo] is true.
     */
    fun startIncomingPreview() {
        scope.launch {
            hardwareService.initVideo()
            hardwareService.startCameraPreview(true)
        }
        _state.value = _state.value.copy(
            hasLocalVideo = true,
            isFrontCamera = hardwareService.isPreviewFromFrontCamera
        )
    }

    // ==================== Call actions ====================

    fun acceptCurrent(withVideo: Boolean = false) {
        val callId = currentCallId ?: return
        val accountId = currentAccountId ?: return
        callService.accept(accountId, callId, hasVideo = withVideo)
    }

    fun refuseCurrent() {
        val callId = currentCallId ?: return
        val accountId = currentAccountId ?: return
        callService.refuse(accountId, callId)
    }

    /**
     * End the call, including before it has anything to end.
     *
     * A hosted group call has no id of its own — `placeCall` on a swarm returns an empty string
     * and the call is only reachable once the daemon's conference appears. Until then both
     * [currentConference] and [currentCallId] are null, and this used to `return` on that:
     * navigation happens only when `callMode` becomes `Ended`, so the red button gave a haptic
     * and did nothing at all. On a swarm with no reachable device the conference never starts,
     * so that was 15 seconds (`FALLBACK_TIMEOUT_MS`) of a dead hangup button with no way out.
     *
     * So an early tap closes the screen and is *remembered*: [subscribeToHostedConference] hangs
     * the conference up the moment it appears. Without that the host would be left attached to a
     * live conference with no UI — worse than the button doing nothing.
     */
    fun endCall() {
        val conf = currentConference
        val accountId = currentAccountId ?: return
        val callId = currentCallId
        when {
            // Which daemon call ends this is a *different question* from how the screen draws it,
            // and the two shared a flag until 2027-01-01.
            //
            // [Conference.isSimpleCall] answers the drawing question, and its
            // `participantInfo.size <= 1` clause was added on 2026-12-31 so a joiner's screen
            // would show the daemon's roster instead of falling through to plain-call rendering.
            // Deciding the hangup with it broke leaving a group call: a joiner holds exactly one
            // call and our wrapper is keyed by *that call's id*, so `conf.id` is a **call** id,
            // and `hangUpConference` was handed it. The daemon holds no conference under that id
            // and did nothing, while `markEndedHere` had already marked the call ended locally --
            // so the screen closed, the call stayed `CURRENT`, and the host went on counting two
            // people. Reported as "it doesn't hang up, call is still on" and watched on two phones
            // (2027-01-01, queue entry A12).
            //
            // [Conference.isConference] is the question actually being asked here: does the daemon
            // hold a conference under this id? The host's does -- its `conversationId` is set --
            // so the hosting path is unchanged.
            conf != null && conf.isConference -> callService.hangUpConference(accountId, conf.id)
            callId != null -> callService.hangUp(accountId, callId)
            else -> {
                Log.d(TAG, "endCall: no call or conference yet — hanging up the conference " +
                    "as soon as it starts")
                hangupRequestedBeforeStart = true
                hostedConfWatchdogJob?.cancel()
            }
        }
        // End the screen on the user's own action rather than on the daemon's word.
        //
        // Navigation out of the call screen happens only when `callMode` becomes `Ended`, and
        // the daemon does not always say so. When the host of a group call hangs up, the
        // conference is destroyed by the host detaching from it and **no `conferenceRemoved`
        // ever arrives** — the destroy appears in the daemon's own log and nothing reaches
        // `onConfStateChange`. The host was left on a call screen that had no call behind it:
        // nine taps on the red button in one run, none of which could work (two phones,
        // 2026-12-31).
        //
        // The user asked to leave, so the screen leaves. A daemon event that does arrive later
        // only repeats what this already said.
        _state.value = _state.value.copy(
            callMode = CallMode.Ended(HangupReason.LOCAL),
            callStatus = CallStatus.OVER.name,
            hangupReason = HangupReason.LOCAL,
        )
    }

    /** The user hung up before the hosted conference existed; hang it up when it arrives. */
    private var hangupRequestedBeforeStart = false

    fun toggleMute() {
        val callId = currentCallId ?: return
        val accountId = currentAccountId ?: return
        val newMuteState = !_state.value.isAudioMuted
        callService.muteLocalMedia(accountId, callId, CallService.MEDIA_TYPE_AUDIO, newMuteState)
        _state.value = _state.value.copy(isAudioMuted = newMuteState)
    }

    fun toggleRecording() {
        val callId = currentCallId ?: return
        val accountId = currentAccountId ?: return
        callService.toggleRecording(accountId, callId)
        // Optimistic flip for responsiveness; corrected by the daemon's
        // onRecordingStateChanged signal mapped in the call-updates collector.
        _state.value = _state.value.copy(isRecording = !_state.value.isRecording)
    }

    fun hasCameraPermission(): Boolean = deviceRuntimeService.hasCameraPermission()
    fun hasMicrophonePermission(): Boolean = deviceRuntimeService.hasMicrophonePermission()

    /**
     * Whether there is hardware to ask a permission for. A TV usually has neither camera nor
     * microphone, and asking for the permission of a device that is not there ends in a
     * dialog or a trip to Settings that cannot help (doc/plan_tv.md, A1). Checked on a TV
     * only: phones always have both, and on desktop the check probes the real machine.
     */
    fun hasCamera(): Boolean = !deviceRuntimeService.isTv || hardwareService.hasCamera()
    fun hasMicrophone(): Boolean = !deviceRuntimeService.isTv || hardwareService.hasMicrophone()

    fun onMicPermissionResult(granted: Boolean) {
        _state.value = _state.value.copy(hasMicPermission = granted)
        if (granted) {
            callService.restartAudioLayer()
        }
    }

    fun toggleVideo() {
        val callId = currentCallId ?: return
        val accountId = currentAccountId ?: return
        val isCurrentlyActive = !_state.value.isVideoMuted && _state.value.hasLocalVideo
        if (isCurrentlyActive) {
            // Turn off: mute the existing video stream
            callService.muteLocalMedia(accountId, callId, CallService.MEDIA_TYPE_VIDEO, true)
            _state.value = _state.value.copy(isVideoMuted = true, hasLocalVideo = false)
        } else {
            // Turn on: needs camera permission + hardware init + media renegotiation
            if (!hasCamera()) return // a TV without a camera: nothing to turn on
            if (!deviceRuntimeService.hasCameraPermission()) {
                _cameraPermissionRequest.tryEmit(Unit)
                return
            }
            enableVideoStream(accountId, callId)
        }
    }

    fun onCameraPermissionResult(granted: Boolean) {
        _state.value = _state.value.copy(hasCamPermission = granted)
        if (!granted) return
        val callId = currentCallId ?: return
        val accountId = currentAccountId ?: return
        enableVideoStream(accountId, callId)
    }

    fun requestMicPermission() { if (hasMicrophone()) _micPermissionRequest.tryEmit(Unit) }
    fun requestCameraPermission() { if (hasCamera()) _cameraPermissionRequest.tryEmit(Unit) }

    // Mirrors jami-android-client CallPresenter.switchOnOffCamera():
    // initialise hardware, get camera id, then do a media renegotiation via requestMediaChange
    // so the daemon adds/replaces the video stream in the active call.
    private fun enableVideoStream(accountId: String, callId: String) {
        scope.launch {
            hardwareService.initVideo()
            val camId = hardwareService.changeCamera(true) ?: "0"
            callService.replaceVideoMedia(accountId, callId, "camera://$camId")
            _state.value = _state.value.copy(
                isVideoMuted = false,
                hasLocalVideo = true,
                isFrontCamera = hardwareService.isPreviewFromFrontCamera
            )
        }
    }

    fun toggleSpeaker() {
        // Without a conference there is nothing to switch, and updating the state anyway
        // desynced it from the hardware permanently: the next toggle re-read
        // isSpeakerphoneOn() (still false) and set "on" again, so it never flipped back.
        //
        // This used to be reachable on every 1:1 call, because CallService only held a
        // Conference once the daemon announced one and a 1:1 call never is one — the button did
        // nothing and said nothing, which is what made it so slow to find on the device. The
        // conference is now seeded by CallService.getConfUpdates, so the warning below should
        // never appear; it is here so that if it does, the log says so.
        val conf = currentConference
        if (conf == null) {
            Log.w(TAG, "toggleSpeaker: no conference for call $currentCallId — ignoring the tap")
            return
        }
        // The reference's speakerClicked: earpiece ⇄ speaker while those are the only routes,
        // a picker as soon as a headset or Bluetooth device is attached.
        val audio = hardwareService.audioState.value
        val outputs = AudioOutputs.pickable(audio, _state.value.hasVideo)
        if (AudioOutputs.hasExternalDevice(outputs)) {
            Log.d(TAG, "toggleSpeaker: ${outputs.size} routes — showing the picker")
            _state.value = _state.value.copy(audioOutputs = outputs, isAudioOutputPickerVisible = true)
            return
        }
        val next = if (outputs.size > 1) AudioOutputs.nextSimple(audio.output, outputs) else null
        if (next != null) {
            selectAudioOutput(next)
            return
        }
        // A platform that reports no route list (desktop): the plain flag, as before.
        val newState = !hardwareService.isSpeakerphoneOn()
        Log.d(TAG, "toggleSpeaker: $newState (conf=${conf.id})")
        hardwareService.toggleSpeakerphone(conf, newState)
        _state.value = _state.value.copy(isSpeakerOn = newState)
    }

    fun selectAudioOutput(output: AudioOutput) {
        val conf = currentConference
        _state.value = _state.value.copy(isAudioOutputPickerVisible = false)
        if (conf == null) {
            Log.w(TAG, "selectAudioOutput: no conference for call $currentCallId — ignoring")
            return
        }
        Log.d(TAG, "selectAudioOutput: ${output.type} (conf=${conf.id})")
        hardwareService.selectAudioOutput(conf, output)
        _state.value = _state.value.copy(isSpeakerOn = output.type == AudioOutputType.SPEAKERS, audioOutput = output)
    }

    fun dismissAudioOutputPicker() {
        _state.value = _state.value.copy(isAudioOutputPickerVisible = false)
    }

    private var audioStateJob: Job? = null

    /** Keeps the audio button on the real route: a headset plugged in mid-call takes the audio away from the speaker. */
    private fun subscribeToAudioState() {
        audioStateJob?.cancel()
        audioStateJob = scope.launch {
            hardwareService.audioState.collect { audio ->
                val outputs = AudioOutputs.pickable(audio, _state.value.hasVideo)
                _state.value = _state.value.copy(
                    audioOutput = audio.output,
                    audioOutputs = outputs,
                    isSpeakerOn = audio.output.type == AudioOutputType.SPEAKERS,
                    // A headset unplugged under an open picker leaves nothing to choose between.
                    isAudioOutputPickerVisible = _state.value.isAudioOutputPickerVisible &&
                        AudioOutputs.hasExternalDevice(outputs),
                )
            }
        }
    }

    fun toggleHold() {
        val accountId = currentAccountId ?: return
        val conf = currentConference
        if (conf != null) {
            if (_state.value.isOnHold) callService.unholdCallOrConference(conf)
            else callService.holdCallOrConference(conf)
        } else {
            val callId = currentCallId ?: return
            if (_state.value.isOnHold) callService.unhold(accountId, callId)
            else callService.hold(accountId, callId)
        }
    }

    fun sendDtmf(key: Char) {
        callService.playDtmf(key.toString())
    }

    fun transfer(to: String) {
        val accountId = currentAccountId ?: return
        val callId = currentCallId ?: return
        callService.transfer(accountId, callId, to)
    }

    fun attendedTransfer(targetCallId: String) {
        val accountId = currentAccountId ?: return
        val callId = currentCallId ?: return
        callService.attendedTransfer(accountId, callId, targetCallId)
    }

    fun getOtherActiveCalls(): List<CallPickerItem> {
        val myCallId = currentCallId ?: return emptyList()
        return callService.getActiveCalls()
            .filter { it.daemonId != myCallId }
            .mapNotNull { call ->
                val id = call.daemonId ?: return@mapNotNull null
                val name = call.contact?.displayName?.takeIf { it.isNotBlank() }
                    ?: call.contact?.username?.takeIf { it.isNotBlank() }
                    ?: call.peerUri.rawRingId.take(12).ifEmpty { call.peerUri.uri }
                CallPickerItem(callId = id, peerName = name)
            }
    }

    fun setConferenceLayout(layout: Int) {
        val accountId = currentAccountId ?: return
        val confId = currentConference?.id ?: currentCallId ?: return
        callService.setConferenceLayout(accountId, confId, layout)
        _state.value = _state.value.copy(conferenceLayout = layout)
    }

    /**
     * Send a message into the ongoing call.
     *
     * This used to call CallService.sendTextMessage, which routes to the account-level send and
     * addresses a contact URI — handing it a call ID sent the message nowhere. The call-level
     * path also reaches every participant of a conference.
     */
    fun sendCallMessage(text: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        val accountId = currentAccountId ?: return
        val callId = currentConference?.id ?: currentCallId ?: return
        val selfUri = accountService.getAccount(accountId)
            ?.let { Uri.fromString(it.username).rawRingId }
            ?: ""
        callService.sendInCallMessage(accountId, callId, selfUri, body)
    }

    /**
     * Refresh the media stats while the panel is open.
     *
     * Codecs and bitrates change during a call (renegotiation, adaptive bitrate), so this polls
     * rather than reading once. [stopCallStats] cancels it when the panel closes.
     */
    fun startCallStats() {
        if (callStatsJob?.isActive == true) return
        callStatsJob = scope.launch {
            while (true) {
                val accountId = currentAccountId
                val callId = currentCallId ?: currentConference?.firstCall?.daemonId
                if (accountId != null && callId != null) {
                    val details = callService.getCallDetails(accountId, callId)
                    _state.value = _state.value.copy(callStats = CallStats.fromDetails(details))
                }
                kotlinx.coroutines.delay(CALL_STATS_REFRESH_MS)
            }
        }
    }

    /** Stop refreshing media stats; the last values stay in state. */
    fun stopCallStats() {
        callStatsJob?.cancel()
        callStatsJob = null
    }

    /** The user opened the in-call chat, so nothing is unread any more. */
    fun markInCallMessagesRead() {
        if (_state.value.unreadInCallMessages != 0) {
            _state.value = _state.value.copy(unreadInCallMessages = 0)
        }
    }

    // ==================== Video controls ====================

    /**
     * Switch between front and back camera.
     *
     * Changing the camera is only half the job: the peer kept receiving the front camera for as
     * long as this did no more than flip the local preview (reported and reproduced on Android,
     * 2026-12-31). The daemon binds a call's video stream to a *named* input — on Android that
     * name is the camera id — so opening a different camera locally leaves the call pointing at
     * the old one. The source has to be renegotiated, exactly as [enableVideoStream] does when
     * video is first turned on, and as the reference's `CallPresenter.switchVideoInputClick()`
     * does after its own `changeCamera()`.
     *
     * iOS did not show the bug and does not need the renegotiation: `changeCamera` there
     * reconfigures the live `AVCaptureSession` in place and keeps pushing frames into the same
     * input, so the source string never changes. Renegotiating anyway is harmless there — the
     * media list is rebuilt with the same values — and keeping one code path is worth more than
     * an expect/actual split for a difference the daemon already absorbs.
     */
    fun switchCamera() {
        // Nothing to re-point while screen sharing: the call's video source is the screen, and
        // replacing it with a camera here would silently end the share. The camera still
        // switches, so the preview restored by stopScreenShare() is the one the user picked.
        if (_state.value.isScreenSharing) {
            hardwareService.changeCamera(false)?.let {
                _state.value = _state.value.copy(isFrontCamera = hardwareService.isPreviewFromFrontCamera)
            }
            return
        }
        val newCamId = hardwareService.changeCamera(false) ?: return
        _state.value = _state.value.copy(isFrontCamera = hardwareService.isPreviewFromFrontCamera)

        // Only renegotiate when there is a live video stream to re-point. replaceVideoMedia
        // unmutes the video entry it rewrites, so calling it with video off would turn the
        // camera on by a side effect of switching it.
        val hasActiveVideo = !_state.value.isVideoMuted && _state.value.hasLocalVideo
        if (!hasActiveVideo) return
        val accountId = currentAccountId ?: return
        val callId = currentCallId ?: return
        callService.replaceVideoMedia(accountId, callId, "camera://$newCamId")
    }

    /**
     * Toggle local video preview visibility (not the actual video stream).
     */
    fun toggleLocalPreviewVisibility() {
        _state.value = _state.value.copy(
            isLocalPreviewVisible = !_state.value.isLocalPreviewVisible
        )
    }

    private var pendingScreenShareAccountId: String? = null
    private var pendingScreenShareCallId: String? = null
    private var screenShareReadyJob: Job? = null

    /** The video source before screen sharing, restored by [stopScreenShare]. */
    private var sourceBeforeScreenShare: String? = null

    /**
     * Start screen sharing. On Android this requests MediaProjection permission first;
     * the actual switchInput is deferred until the permission is granted and
     * hardwareService.screenShareReady fires.
     *
     * If the platform permission prompt is denied (or otherwise never resolves —
     * e.g. the user backgrounds the picker), [hardwareService.screenShareReady] never
     * emits. Without a bound this would wait forever with isScreenSharing stuck false
     * and no way to retry. [SCREEN_SHARE_PERMISSION_TIMEOUT_MS] bounds the wait so the
     * pending state always clears.
     */
    fun startScreenShare() {
        val accountId = currentAccountId ?: return
        val callId = currentCallId ?: return
        pendingScreenShareAccountId = accountId
        pendingScreenShareCallId = callId

        screenShareReadyJob?.cancel()
        screenShareReadyJob = scope.launch {
            val ready = withTimeoutOrNull(SCREEN_SHARE_PERMISSION_TIMEOUT_MS) {
                hardwareService.screenShareReady.first()
            }
            if (ready == null) {
                Log.w(TAG, "startScreenShare: permission not granted within timeout, giving up")
                pendingScreenShareAccountId = null
                pendingScreenShareCallId = null
                return@launch
            }
            val a = pendingScreenShareAccountId ?: return@launch
            val c = pendingScreenShareCallId ?: return@launch
            pendingScreenShareAccountId = null
            pendingScreenShareCallId = null
            sourceBeforeScreenShare = callService.getCall(c)?.mediaList
                ?.firstOrNull { it.mediaType == net.jami.model.Media.MediaType.MEDIA_TYPE_VIDEO }
                ?.source?.takeIf { it.isNotEmpty() && it != "camera://desktop" }
            callService.replaceVideoMedia(a, c, "camera://desktop")
            // Force startCapture in case the daemon does not call it back after renegotiation
            hardwareService.startCapture("camera://desktop")
            _state.value = _state.value.copy(isScreenSharing = true)
        }
        hardwareService.requestScreenSharePermission()
    }

    /**
     * Stop screen sharing and return to camera.
     */
    fun stopScreenShare() {
        val accountId = currentAccountId ?: return
        val callId = currentCallId ?: return
        // Back to the camera in use before sharing: camera ids are not "0"/"1" everywhere (iOS
        // names its cameras by AVCaptureDevice.uniqueID).
        val cameraUri = sourceBeforeScreenShare
            ?: if (_state.value.isFrontCamera) "camera://0" else "camera://1"
        sourceBeforeScreenShare = null
        callService.replaceVideoMedia(accountId, callId, cameraUri)
        _state.value = _state.value.copy(isScreenSharing = false)
    }

    /**
     * Toggle screen sharing on/off.
     */
    fun toggleScreenShare() {
        if (_state.value.isScreenSharing) {
            stopScreenShare()
        } else {
            startScreenShare()
        }
    }

    // ==================== Conference Moderation ====================

    /**
     * Mute all participants in the conference (moderator only).
     */
    fun muteAllParticipants() {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        callService.muteAllParticipants(accountId, conf.id)
    }

    /**
     * Remove a participant from the conference (moderator only).
     */
    fun removeParticipant(participantId: String) {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        callService.removeParticipant(accountId, conf.id, participantId)
    }

    /**
     * Lock/unlock the conference (moderator only).
     */
    fun toggleConferenceLock(locked: Boolean) {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        callService.setConferenceLocked(accountId, conf.id, locked)
    }

    /**
     * Mute or unmute a specific participant's audio (moderator only).
     */
    fun setParticipantAudioMuted(participantId: String, muted: Boolean) {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        if (muted) {
            callService.muteParticipantAudio(accountId, conf.id, participantId)
        } else {
            callService.unmuteParticipantAudio(accountId, conf.id, participantId)
        }
    }

    /**
     * Enable or disable a specific participant's video (moderator only).
     */
    fun setParticipantVideoEnabled(participantId: String, enabled: Boolean) {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        if (!enabled) {
            callService.disableParticipantVideo(accountId, conf.id, participantId)
        } else {
            callService.enableParticipantVideo(accountId, conf.id, participantId)
        }
    }

    /**
     * Mute or unmute a participant's audio (moderator only).
     *
     * Addresses the participant by (URI, device) the way the daemon expects, unlike the
     * call-ID based [setParticipantAudioMuted].
     */
    fun setParticipantMuted(participant: ParticipantUi, muted: Boolean) {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        callService.muteParticipantStream(
            accountId, conf.id, participant.peerUri, participant.deviceId, muted
        )
    }

    /**
     * Eject a participant from the conference (moderator only).
     * Hangs up their own call leg directly when we host it.
     */
    fun ejectParticipant(participant: ParticipantUi) {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        callService.hangupParticipant(accountId, conf.id, participant.peerUri, participant.deviceId)
    }

    /**
     * Promote or demote a participant to/from moderator (moderator only).
     */
    fun setParticipantModerator(participant: ParticipantUi, moderator: Boolean) {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        callService.setModerator(accountId, conf.id, participant.peerUri, moderator)
    }

    /**
     * Focus a participant's video stream in the conference mixer (modern per-stream API).
     */
    fun setActiveStream(participant: ParticipantUi, active: Boolean) {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        callService.setActiveStream(
            accountId, conf.id, participant.peerUri, participant.deviceId,
            participant.sinkId, active
        )
    }

    /**
     * Raise or lower a participant's hand. Lowering someone else's hand requires moderator
     * rights; with no participant given this acts on the local user.
     */
    fun setHandRaised(raised: Boolean, participant: ParticipantUi? = null) {
        val accountId = currentAccountId ?: return
        val conf = currentConference ?: return
        val account = accountService.getAccount(accountId)
        val peerUri = participant?.peerUri
            ?: Uri.fromString(account?.username ?: "").rawRingId.ifEmpty { return }
        val deviceId = participant?.deviceId ?: account?.deviceId ?: ""
        callService.raiseHand(accountId, conf.id, peerUri, deviceId, raised)
        if (participant == null) {
            _state.value = _state.value.copy(isHandRaised = raised)
        }
    }

    /** Toggle the local user's raised hand. */
    fun toggleRaiseHand() = setHandRaised(!_state.value.isHandRaised)

    // ==================== Video Loss Recovery ====================

    fun retryRemoteVideo() {
        val callId = currentCallId ?: return
        val accountId = currentAccountId ?: return
        remoteVideoRetries++

        if (remoteVideoRetries <= MAX_VIDEO_LOSS_RETRIES) {
            hardwareService.requestKeyFrame("remote")
            _state.value = _state.value.copy(
                videoLoss = _state.value.videoLoss.copy(
                    isRetrying = true,
                    retryAttempt = remoteVideoRetries
                )
            )
        }
    }

    fun fallbackToAudioOnly() {
        _state.value = _state.value.copy(
            videoLoss = _state.value.videoLoss.copy(
                isFallbackToAudioOnly = true,
                isVideoLost = false,
                isRetrying = false
            ),
            hasRemoteVideo = false,
            remoteVideoSinkId = ""
        )
    }

    fun resumeVideoAttempt() {
        remoteVideoRetries = 0
        lastRemoteVideoEventTime = net.jami.utils.currentTimeMillis()
        _state.value = _state.value.copy(
            videoLoss = VideoLossState()
        )
    }

    private fun startVideoLossDetection() {
        // Time-based detection requires frame-level callbacks to keep lastRemoteVideoEventTime
        // fresh. We don't have those — decodingStarted fires once at decoder start and never
        // again while frames flow. Polling would fire a false "video lost" every 2 s into any
        // call. Detection is driven by decodingStopped (via handleVideoEvent) instead.
    }

    // ==================== Internal ====================

    private fun subscribeToConferenceUpdates(callOrConfId: String) {
        confUpdatesJob?.cancel()
        confUpdatesJob = scope.launch {
            callService.getConfUpdates(callOrConfId).collect { conf ->
                handleConferenceUpdate(conf)
            }
        }
        // Also observe raw call updates for simple calls that aren't in a conference yet
        callUpdatesJob?.cancel()
        callUpdatesJob = scope.launch {
            callService.callUpdates.collect { call ->
                if (call.daemonId == currentCallId) {
                    handleCallUpdate(call)
                }
            }
        }
        // Subscribe to video events
        subscribeToVideoEvents()
        subscribeToAudioState()
        subscribeToInCallMessages()
    }

    /**
     * Track the conference the daemon hosts for a group call this device started.
     *
     * [CallService.placeCall] returns no call id for a hosted group call, so there is no call to
     * subscribe to and no raw call updates to follow — everything about the call arrives as
     * conference updates. [currentCallId] becomes the conference id, which is what the daemon
     * takes for the in-call controls, and [handleConferenceUpdate] sets `currentConference`, so
     * [endCall] hangs the conference up instead of silently doing nothing.
     */
    /**
     * Fail an outgoing hosted group call that the daemon never actually starts.
     *
     * [subscribeToHostedConference] waits for a conference that only appears once some device
     * joins; on a swarm with no reachable device it never does, and the call screen would sit
     * on "Calling…" indefinitely.
     */
    private fun watchHostedConferenceStart() {
        hostedConfWatchdogJob?.cancel()
        hostedConfWatchdogJob = scope.launch {
            delay(FALLBACK_TIMEOUT_MS)
            // Still trying to get in. Either the conference never started (hosting) or we were
            // never attached to one (joining); the screen must not wait forever for either.
            if (currentConference != null) return@launch
            if (_state.value.callMode != CallMode.Outgoing) return@launch
            Log.w(TAG, "hosted conference never started after ${FALLBACK_TIMEOUT_MS}ms — failing the call")
            _state.value = _state.value.copy(
                callMode = CallMode.Ended(HangupReason.ERROR),
                callStatus = CallStatus.FAILURE.name,
                hangupReason = HangupReason.ERROR,
            )
        }
    }

    /**
     * Fail a *join* that the daemon accepts and never connects.
     *
     * This is the failure [initOutgoing] describes: the daemon hands out a call id, reports
     * `No channeled socket with this peer. Send request`, the host never sees an INVITE and
     * nothing further is ever emitted. Watched again on two phones on 2027-01-01 by joining a
     * group call, leaving it and rejoining about two minutes later --- the screen sat on
     * "Anruf wird aufgebaut…" for 90 seconds with the host's roster still reading one person
     * (queue entry A12).
     *
     * [watchHostedConferenceStart] could not catch it, and this is why it is a separate watchdog:
     * it gives up only while `currentConference` is null, and a conference wrapper **does** appear
     * for the dead call --- `CallService` synthesises one keyed by the call itself, so
     * `handleConferenceUpdate` ran once, `currentConference` became non-null, and the watchdog
     * returned satisfied that we were in. A conference object existing proves nothing about a
     * connection.
     *
     * The question it asks instead is whether **our own call** reached [CallStatus.CURRENT]. That
     * also keeps the hosting path safe: a host has no call of its own (`placeCall` on a swarm
     * returns an empty string) and legitimately waits indefinitely for somebody to join, which is
     * not a fault and must not be failed --- verified by leaving a hosted call unanswered for 25
     * seconds.
     */
    private fun watchJoinedCallConnects(callId: String) {
        hostedConfWatchdogJob?.cancel()
        hostedConfWatchdogJob = scope.launch {
            delay(FALLBACK_TIMEOUT_MS)
            if (callService.getCall(callId)?.callStatus == CallStatus.CURRENT) return@launch
            // Already ended, or already connected by some other route.
            if (_state.value.callMode != CallMode.Outgoing) return@launch
            Log.w(TAG, "join $callId never connected after ${FALLBACK_TIMEOUT_MS}ms — failing it")
            _state.value = _state.value.copy(
                callMode = CallMode.Ended(HangupReason.ERROR),
                callStatus = CallStatus.FAILURE.name,
                hangupReason = HangupReason.ERROR,
            )
        }
    }

    private var hostedConfWatchdogJob: Job? = null

    private fun subscribeToHostedConference(call: Call) {
        confUpdatesJob?.cancel()
        confUpdatesJob = scope.launch {
            callService.hostedConfUpdates(call).collect { conf ->
                currentCallId = conf.id
                if (hangupRequestedBeforeStart) {
                    // The user already left. Do not drive the UI from a conference they ended.
                    Log.d(TAG, "hosted conference ${conf.id} started after hangup — ending it")
                    currentAccountId?.let { callService.hangUpConference(it, conf.id) }
                    return@collect
                }
                handleConferenceUpdate(conf)
            }
        }
        subscribeToVideoEvents()
        subscribeToAudioState()
        subscribeToInCallMessages()
    }

    private var inCallMessagesJob: Job? = null
    private var callStatsJob: Job? = null

    /**
     * Mirror the call's chat into the UI state, counting anything incoming that arrives while the
     * sheet is closed as unread.
     */
    private fun subscribeToInCallMessages() {
        inCallMessagesJob?.cancel()
        inCallMessagesJob = scope.launch {
            callService.inCallMessages.collect { messages ->
                val callId = currentConference?.id ?: currentCallId
                val mine = messages.filter { callId == null || it.callId == callId }
                val previousIncoming = _state.value.inCallMessages.count { !it.isOutgoing }
                val incoming = mine.count { !it.isOutgoing }
                val newIncoming = (incoming - previousIncoming).coerceAtLeast(0)
                _state.value = _state.value.copy(
                    inCallMessages = mine.map { message ->
                        InCallMessageUi(
                            author = resolveInCallAuthor(message.author, message.isOutgoing),
                            body = message.body,
                            timestamp = message.timestamp,
                            isOutgoing = message.isOutgoing,
                        )
                    },
                    unreadInCallMessages = _state.value.unreadInCallMessages + newIncoming,
                )
            }
        }
    }

    /** Prefer a participant's display name over the raw URI for the chat's author line. */
    private fun resolveInCallAuthor(authorUri: String, isOutgoing: Boolean): String {
        if (isOutgoing) return ""
        val uri = Uri.fromString(authorUri)
        val participant = _state.value.participants
            .firstOrNull { it.peerUri == uri.rawRingId }
        return participant?.displayName
            ?: currentConference?.participants
                ?.firstOrNull { it.peerUri.rawRingId == uri.rawRingId }
                ?.contact?.displayName
            ?: _state.value.peerName.ifEmpty { uri.rawRingId.take(12) }
    }

    private var videoEventsJob: Job? = null

    private fun subscribeToVideoEvents() {
        videoEventsJob?.cancel()
        videoEventsJob = scope.launch {
            hardwareService.videoEvents.collect { event ->
                handleVideoEvent(event)
            }
        }
    }

    private fun handleVideoEvent(event: VideoEvent) {
        val callId = currentCallId ?: return
        Log.d(TAG, "handleVideoEvent: sinkId=${event.sinkId} started=${event.started} ${event.width}x${event.height} callId=$callId")

        // The daemon also announces a sink for our own camera input ("camera://…"). Taking
        // every started sink as the remote picture showed the iPhone its own camera full
        // screen, and turned black when that sink stopped (2026-11-18). The native iOS client
        // matches sinks to the call by id the same way.
        if (!isRemoteVideoSink(event.sinkId, _state.value.remoteVideoSinkId,
                listOfNotNull(currentCallId, currentConference?.id))
        ) {
            Log.d(TAG, "handleVideoEvent: ${event.sinkId} is not this call's remote video; ignored")
            return
        }

        if (event.started && event.width > 0 && event.height > 0) {
            // Remote video started — update last event time for loss detection
            lastRemoteVideoEventTime = net.jami.utils.currentTimeMillis()
            remoteVideoRetries = 0
            _state.value = _state.value.copy(
                hasRemoteVideo = true,
                remoteVideoSinkId = event.sinkId,
                remoteVideoWidth = event.width,
                remoteVideoHeight = event.height,
                videoLoss = VideoLossState()  // Clear loss state on recovery
            )
        } else if (!event.started && event.sinkId == _state.value.remoteVideoSinkId) {
            // Remote video stopped
            _state.value = _state.value.copy(
                hasRemoteVideo = false,
                remoteVideoSinkId = "",
                remoteVideoWidth = 0,
                remoteVideoHeight = 0
            )
        }
    }

    private fun handleCallUpdate(call: Call) {
        val status = call.callStatus
        val isHold = status == CallStatus.HOLD
        val isOnGoing = status.isOnGoing
        val isOver = status.isOver

        val mode = when {
            isOver || status == CallStatus.HUNGUP || status == CallStatus.FAILURE || status == CallStatus.BUSY ->
                CallMode.Ended(call.hangupReason.takeIf { it != HangupReason.NONE } ?: HangupReason.REMOTE)
            isHold -> CallMode.OnHold
            isOnGoing -> CallMode.OnGoing
            call.isIncoming -> CallMode.Incoming
            else -> CallMode.Outgoing
        }

        val hasVideo = call.hasVideo()
        val hasActiveVideo = call.hasActiveVideo()

        _state.value = _state.value.copy(
            callMode = mode,
            callStatus = status.name,
            peerUri = call.peerUri.uri,
            isAudioMuted = call.isAudioMuted,
            isVideoMuted = call.isVideoMuted,
            isRecording = call.isRecording,
            isIncoming = call.isIncoming,
            isOnHold = isHold,
            isPeerHolding = call.isPeerHolding,
            hangupReason = call.hangupReason,
            hasVideo = hasVideo,
            hasLocalVideo = hasActiveVideo && !call.isVideoMuted,
            hasMicPermission = deviceRuntimeService.hasMicrophonePermission(),
            hasCamPermission = deviceRuntimeService.hasCameraPermission(),
            hasMicHardware = hasMicrophone(),
            hasCamHardware = hasCamera()
        )

        if (status == CallStatus.CURRENT && durationJob == null) {
            callStartTime = if (call.timestamp > 0) call.timestamp
                else net.jami.utils.currentTimeMillis()
            lastRemoteVideoEventTime = callStartTime
            startDurationTimer()
            startVideoLossDetection()  // Start detecting video loss during call
            val currentCall = call
            val conf = currentConference
            currentAccountId?.let { accountId ->
                hardwareService.updateAudioState(conf, currentCall, call.isIncoming, false)
            }
        }

        if (isOver) {
            durationJob?.cancel()
            durationJob = null
            hardwareService.closeAudioState()
        }
    }

    /**
     * How many people are in this conference, **including this device**.
     *
     * Not `participants.size + 1`, which is what the screen used and which is only right on the
     * host. `participants` holds Call objects we happen to hold: on the host that is every remote
     * leg, so +1 for ourselves gives the truth; on a JOINER it is the single call to the host, so
     * +1 always yields 2 no matter how many people are really in the room.
     *
     * Watched on three phones 2027-01-02: with three in an audio call the host displayed 3 and
     * both joiners displayed 2, while `participantInfo.size` was 3 on every device. The roster is
     * the answer, and it already counts us.
     *
     * The fallback matters: [Conference.participantInfo] is the daemon's roster and can be empty
     * before the first conference-info arrives, which is when the old arithmetic is all there is.
     * This is the third time this count has been wrong, so the rule is written here rather than
     * at the call site -- see [handleConferenceUpdate], which logs all three collections because
     * previous arguments about it were conducted on guesses.
     */
    private fun conferenceHeadcount(conf: Conference): Int {
        val roster = conf.participantInfo.size
        return if (roster > 0) roster else conf.participants.size + 1
    }

    private fun handleConferenceUpdate(conf: Conference) {
        // The participant count has been wrong twice, in both directions, and each time the
        // argument was conducted on guesses about which of these three collections the screen
        // was counting. They disagree: `participants` are Call objects we happen to hold,
        // `participantInfo` is the daemon's roster filtered by a *video* rectangle, and the
        // daemon's own participant list is neither. Log all three.
        Log.d(TAG, "conference ${conf.id} conv=${conf.conversationId} " +
            "participants=${conf.participants.size} info=${conf.participantInfo.size}")
        currentConference = conf
        if (conf.isSimpleCall) {
            // Single-call conference: delegate to the underlying call state
            conf.participants.firstOrNull()?.let { handleCallUpdate(it) }
            return
        }

        val status = conf.state ?: CallStatus.NONE
        val isHold = status == CallStatus.HOLD
        val isOver = status.isOver

        val mode = when {
            isOver -> CallMode.Ended(HangupReason.REMOTE)
            isHold -> CallMode.OnHold
            conf.isOnGoing -> CallMode.OnGoing
            else -> CallMode.Outgoing
        }

        // Map participant info by call ID or peer URI for active speaker tracking + moderator status
        val participantInfoMap = conf.participantInfo.associateBy { it.tag }

        val participantUis = conf.participants.map { call ->
            val participantInfo = participantInfoMap[call.daemonId ?: ""]
                ?: participantInfoMap[call.peerUri.uri]
            ParticipantUi(
                callId = call.daemonId ?: "",
                displayName = call.contact?.displayName ?: call.peerUri.uri,
                peerUri = call.peerUri.rawRingId,
                deviceId = participantInfo?.device ?: "",
                sinkId = participantInfo?.sinkId ?: "",
                isAudioMuted = participantInfo?.let { it.audioModeratorMuted || it.audioLocalMuted }
                    ?: call.isAudioMuted,
                isVideoMuted = participantInfo?.videoMuted ?: call.isVideoMuted,
                isModerator = participantInfo?.isModerator ?: false,  // Moderator flag from daemon
                isHandRaised = participantInfo?.isHandRaised ?: false,
                isActive = participantInfo?.active ?: false  // Active speaker from daemon
            )
        }

        _state.value = _state.value.copy(
            callMode = mode,
            callStatus = status.name,
            isOnHold = isHold,
            isConference = true,
            isModerator = conf.isModerator,
            isConferenceLocked = conf.isLocked,
            participantCount = conferenceHeadcount(conf),
            participants = participantUis,
            conferenceLayout = _state.value.conferenceLayout,
            isPeerHolding = conf.participants.any { it.isPeerHolding },
            isRemoteRecording = conf.isRemoteRecording,
            remoteRecordingBy = conf.participantRecordingFlow.value
                .joinToString { it.displayName ?: it.uri.rawRingId.take(12) },
        )

        if (isOver) {
            durationJob?.cancel()
            durationJob = null
            hardwareService.closeAudioState()
        }
    }

    /**
     * Name, registered name and picture of the peer, as the Android call screen shows them:
     * profile name, else contact name, else registered username, else the Jami ID.
     *
     * Called more than once per call — `initOutgoing` resolves before placing the call and again
     * once it has a `Call` — so it replaces its own collector rather than stacking another.
     * Two live collectors was how the fixed title got un-fixed: each held its own `Contact` and
     * wrote the title from it, so the one with no username clobbered the one that had it.
     */
    private fun resolveContactName(accountId: String, peerUri: Uri, call: Call?) {
        peerNameJob?.cancel()
        peerNameJob = scope.launch {
            try {
                val contact = contactService.findContact(accountId, peerUri)
                val profile = contactService.loadContactData(contact, accountId)
                call?.contact = contact
                peerProfileName = profile.displayName
                peerContactName = contact.displayName
                peerRawId = peerUri.rawRingId
                observePeerNameLookups()
                _state.value = _state.value.copy(peerAvatar = profile.avatar)
                applyPeerTitle()
                // The registered name is often looked up after the call starts: follow it, so
                // the title moves from the Jami ID to the name once it is known.
                contact.usernameFlow.collect { username ->
                    rememberPeerUsername(username)
                    applyPeerTitle()
                    // Following usernameFlow is not enough on its own: nothing fills it unless
                    // someone asks the name service. ConversationFacade does so on registration
                    // changes and smartlist loads, neither of which a call goes through, so a
                    // peer whose name had not already been resolved in this process showed as
                    // their 40-hex Jami ID for the whole call. Ask once, here, while the best
                    // name we have is still that id.
                    if (peerUsername.isNullOrBlank()) requestPeerNameLookup(accountId, peerUri)
                }
            } catch (e: CancellationException) {
                throw e  // screen closed, or a second resolve replaced this one
            } catch (e: Exception) {
                // Keep the Jami ID as display name on failure. Logged because it used to be
                // swallowed outright, which made "the screen shows a hash" indistinguishable
                // from "the contact lookup threw".
                Log.w(TAG, "resolveContactName failed for ${peerUri.rawRingId}: $e")
            }
        }
    }

    /**
     * Keep a group call's title on the conversation's name as that name arrives.
     *
     * [Conversation.title] is the group's profile name, and failing that the members' names —
     * so before the profile has loaded it is a list of raw 40-hex Jami IDs. Reading it once,
     * when the call is placed, is therefore a race the host loses on a device that has not yet
     * resolved the group: the screen showed `d9f8c7f0bf768178542d402c6ae233072b…` for the whole
     * call while the phone that *had* the profile showed "thanksGroup" (two phones, 2026-12-31).
     *
     * A 1:1 call has had an answer to this for a while — [resolveContactName] follows
     * `usernameFlow` and re-applies the title when the name service answers. A group call had
     * none of it, which is the only reason the two screens disagreed.
     */
    private fun followGroupTitle(conversation: Conversation) {
        peerNameJob?.cancel()
        peerNameJob = scope.launch {
            try {
                var showingGroupName = false
                conversation.profileFlow.collect { profile ->
                    val groupName = profile.displayName?.takeIf { it.isNotBlank() }
                    // Never go back to the member list once the group's own name has been
                    // shown. `profileFlow` re-emits — a membership change reloads it — and
                    // `Conversation.title` falls back to the members' names, which for
                    // unresolved members are raw 40-hex Jami IDs. So a member *joining* the
                    // call replaced "thanksGroup" with hex on the host's screen, mid-call
                    // (two phones, 2026-12-31).
                    //
                    // The 1:1 path learned this first: see [rememberPeerUsername], where the
                    // title flipped to the name and three seconds later flipped back to the
                    // hash. Same bug, same rule — a name once known is never forgotten.
                    if (groupName == null && showingGroupName) return@collect
                    val title = groupName ?: conversation.title
                    if (title.isBlank()) return@collect
                    showingGroupName = groupName != null
                    _state.value = _state.value.copy(peerName = title, peerSubtitle = "")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "followGroupTitle failed for ${conversation.uri.uri}: $e")
            }
        }
    }

    /**
     * Record a registered name for the peer, never forgetting one already known.
     *
     * `Contact.usernameFlow` is a `StateFlow<String?>` whose value is null until someone fills
     * it, and the `Contact` this screen holds is not the one the name service's answer is
     * written to (see [observePeerNameLookups]). So a fresh collector emits null *after* the
     * answer has already arrived by the other route, and taking that at face value put the
     * Jami ID back on screen — which is what a device showed: the title flipped to
     * "unitedhumans" and three seconds later flipped back to the hash.
     */
    private fun rememberPeerUsername(username: String?) {
        if (!username.isNullOrBlank()) peerUsername = username
    }

    /** The single place the peer's title is written, from everything known so far. */
    private fun applyPeerTitle() {
        val (title, subtitle) = callPeerTitle(
            profileName = peerProfileName,
            contactName = peerContactName,
            username = peerUsername,
            rawId = peerRawId,
        )
        if (title.isEmpty()) return
        _state.value = _state.value.copy(peerName = title, peerSubtitle = subtitle)
    }

    /**
     * Retitle the peer when the name service answers, for as long as this screen is open.
     *
     * Written when `ContactService` kept a second contact cache, so the name that
     * `AccountService.onRegisteredNameFound` wrote onto the account's `Contact` never reached the
     * one this screen collected. The caches are merged since 2026-11-25 (one `Contact` per peer),
     * but the event stays: it is also how `ChatViewModel` retitles, and it does not depend on which
     * `Contact` instance a screen happened to resolve.
     */
    private fun observePeerNameLookups() {
        if (peerNameEventsJob != null) return
        peerNameEventsJob = scope.launch {
            accountService.accountEvents.collect { event ->
                if (event !is AccountEvent.RegisteredNameFound) return@collect
                Log.d(TAG, "nameFound: address=${event.address} name='${event.name}' " +
                    "state=${event.state} waitingFor=$peerRawId")
                if (event.state != 0 || event.name.isEmpty()) return@collect
                if (peerRawId.isEmpty()) return@collect
                if (Uri.fromString(event.address).rawRingId != peerRawId) return@collect
                rememberPeerUsername(event.name)
                applyPeerTitle()
            }
        }
    }

    /**
     * Ask the name service what [peerUri] is registered as, at most once per call screen.
     *
     * Mirrors `ChatViewModel.requestNameLookup`. The result arrives asynchronously and reaches
     * the title through [net.jami.model.Contact.usernameFlow], so there is nothing to await
     * here — and nothing to retry, since a peer with no registered name simply has none.
     */
    private fun requestPeerNameLookup(accountId: String, peerUri: Uri) {
        val rawRingId = peerUri.rawRingId
        if (rawRingId.isEmpty()) return
        if (!requestedNameLookups.add(rawRingId)) return
        accountService.lookupAddress(accountId, rawRingId)
    }

    private fun startDurationTimer() {
        durationJob = scope.launch {
            while (isActive) {
                val now = net.jami.utils.currentTimeMillis()
                _state.value = _state.value.copy(duration = (now - callStartTime) / 1000)
                delay(1000)
            }
        }
    }

    public override fun onCleared() {
        callService.setMicrophoneMeterEnabled(false)
        durationJob?.cancel()
        confUpdatesJob?.cancel()
        callUpdatesJob?.cancel()
        videoEventsJob?.cancel()
        audioStateJob?.cancel()
        videoLossJob?.cancel()
        inCallMessagesJob?.cancel()
        callStatsJob?.cancel()
        peerNameJob?.cancel()
        peerNameEventsJob?.cancel()
        hostedConfWatchdogJob?.cancel()
        hardwareService.cameraCleanup()
        scope.cancel()
    }

    companion object {
        private const val TAG = "CallViewModel"

        /** How often the stats panel re-reads the daemon's call details. */
        private const val CALL_STATS_REFRESH_MS = 2000L

        /** Bounds how long startScreenShare() waits for the platform permission prompt. */
        private const val SCREEN_SHARE_PERMISSION_TIMEOUT_MS = 30_000L
    }
}

/**
 * Title and subtitle of the call screen's peer: the first non-blank of profile name, contact
 * name, registered username and Jami ID; the registered username goes underneath when it is
 * not already the title (Android CallFragment's contact_bubble_num_txt).
 */
internal fun callPeerTitle(
    profileName: String?,
    contactName: String?,
    username: String?,
    rawId: String,
): Pair<String, String> {
    val name = username?.takeIf { it.isNotBlank() }
    val title = profileName?.takeIf { it.isNotBlank() }
        ?: contactName?.takeIf { it.isNotBlank() }
        ?: name
        ?: rawId
    val subtitle = if (name != null && name != title) name else ""
    return title to subtitle
}

/**
 * Whether the daemon sink [sinkId] is the remote picture of the call named by [callIds] (its call
 * and conference ids), given the sink shown now ([shownSinkId], empty for none).
 *
 * - A sink fed by one of our own inputs is named by its URI ("camera://…", "file://…"); it is
 *   never remote video.
 * - Remote sinks are named after the call or conference ("<id>" or "<id>_video_0"). Once such a
 *   sink is shown, a sink that is not the call's does not replace it.
 */
internal fun isRemoteVideoSink(sinkId: String, shownSinkId: String, callIds: List<String>): Boolean {
    if (sinkId.isEmpty() || "://" in sinkId) return false
    fun ofCall(id: String) = callIds.any { it.isNotEmpty() && id.startsWith(it) }
    if (shownSinkId.isNotEmpty() && shownSinkId != sinkId && ofCall(shownSinkId) && !ofCall(sinkId)) return false
    return true
}
