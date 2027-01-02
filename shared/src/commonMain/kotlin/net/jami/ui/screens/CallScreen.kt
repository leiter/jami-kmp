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
package net.jami.ui.screens

import androidx.compose.foundation.focusGroup
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.BackHand
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import net.jami.ui.components.container.JamiModalSheet
import net.jami.ui.components.content.AvatarSize
import net.jami.ui.components.content.JamiAvatar
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PhoneDisabled
import androidx.compose.material.icons.automirrored.filled.PhoneForwarded
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.StopScreenShare
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import net.jami.services.AudioOutputs
import net.jami.services.expect.AudioOutput
import net.jami.services.expect.AudioOutputType
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Badge
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import net.jami.ui.TestTags
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.*
import net.jami.di.getViewModel
import net.jami.ui.platform.AppPermission
import net.jami.ui.platform.PermissionRequesterEffect

import net.jami.ui.components.video.GridLayoutMode
import net.jami.ui.components.video.ParticipantGrid
import net.jami.ui.components.video.DraggablePreview
import net.jami.ui.components.video.VideoParticipant

import net.jami.ui.composables.VideoRenderer
import net.jami.ui.theme.JamiColors
import net.jami.utils.Log
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.TV_FOCUS_ATTEMPTS
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.LocalFormFactor
import net.jami.ui.viewmodel.CallMode
import net.jami.ui.viewmodel.CallPickerItem
import net.jami.ui.viewmodel.CallState
import net.jami.ui.viewmodel.CallViewModel
import net.jami.ui.viewmodel.MissingInput
import net.jami.ui.viewmodel.ParticipantUi
import net.jami.ui.viewmodel.InCallMessageUi
import net.jami.ui.viewmodel.CallStats
import androidx.compose.ui.text.font.FontFamily
import net.jami.ui.components.ConferenceParticipantsSheet
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// ==================== Public entry points ====================

/**
 * Outgoing call screen: places a new call to [contactId].
 */
@Composable
fun CallScreen(
    contactId: String,
    isVideo: Boolean,
    conversationId: String = "",
    onEnd: () -> Unit,
) {
    val viewModel = getViewModel<CallViewModel>()
    val state by viewModel.state.collectAsState()

    LaunchedEffect(contactId, isVideo, conversationId) {
        viewModel.initOutgoing(
            contactUri = contactId,
            hasVideo = isVideo,
            conversationUri = conversationId.ifEmpty { null }
        )
    }

    // The daemon computes RMS on every captured frame while metering is on, so it runs only
    // while this screen is composed. micLevel is held as a State and read inside a lambda in the
    // draw phase, so these ~10 values a second never recompose anything.
    val micLevelState = viewModel.micLevel.collectAsState()
    DisposableEffect(Unit) {
        viewModel.setMicMeterEnabled(true)
        onDispose { viewModel.setMicMeterEnabled(false) }
    }


    var requestCameraPermission by remember { mutableStateOf(false) }
    var requestMicPermission by remember { mutableStateOf(false) }

    // Request camera permission if this is a video call and permission is not yet granted
    LaunchedEffect(isVideo) {
        if (isVideo && !viewModel.hasCameraPermission() && viewModel.hasCamera()) requestCameraPermission = true
    }
    // Also handle ViewModel-driven requests (e.g., toggling video mid-call without permission)
    LaunchedEffect(Unit) {
        viewModel.cameraPermissionRequest.collect { requestCameraPermission = true }
    }
    PermissionRequesterEffect(
        permission = AppPermission.Camera,
        request = requestCameraPermission,
        onResult = { granted ->
            requestCameraPermission = false
            viewModel.onCameraPermissionResult(granted)
        }
    )

    // Mic permission — requested at call start; also surfaced mid-call via ViewModel
    LaunchedEffect(Unit) {
        viewModel.micPermissionRequest.collect { requestMicPermission = true }
    }
    PermissionRequesterEffect(
        permission = AppPermission.Microphone,
        request = requestMicPermission,
        onResult = { granted ->
            requestMicPermission = false
            viewModel.onMicPermissionResult(granted)
        }
    )

    // Answering and declining are the two taps in this app that commit to something hard to
    // undo while the user is often not looking — a ringing phone is held, not read. Compose's
    // own haptics rather than a Vibrator: no permission, the system's haptic setting is obeyed
    // for free, and Confirm and Reject are distinguishable by feel, which is the whole point.
    val haptics = LocalHapticFeedback.current

    CallScreenContent(
        state = state,
        micLevel = { micLevelState.value },
        onAcceptAudio = {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            Log.d("CallScreen", "haptic: Confirm")
            viewModel.acceptCurrent(withVideo = false)
        },
        onAcceptVideo = {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            Log.d("CallScreen", "haptic: Confirm")
            viewModel.acceptCurrent(withVideo = true)
        },
        onDecline = {
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
            Log.d("CallScreen", "haptic: Reject")
            viewModel.refuseCurrent()
        },
        // Only tell the ViewModel to end the call; navigation is driven exclusively by
        // onEnded (fired by LaunchedEffect when callMode = Ended). Calling popBackStack()
        // here AND in onEnded causes a double-pop that removes the Home screen too.
        onEnd = {
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
            Log.d("CallScreen", "haptic: Reject")
            viewModel.endCall()
        },
        onToggleMute = { viewModel.toggleMute() },
        onToggleSpeaker = { viewModel.toggleSpeaker() },
        onSelectAudioOutput = { viewModel.selectAudioOutput(it) },
        onDismissAudioOutputPicker = { viewModel.dismissAudioOutputPicker() },
        onToggleVideo = { viewModel.toggleVideo() },
        onToggleHold = { viewModel.toggleHold() },
        onSwitchCamera = { viewModel.switchCamera() },
        onToggleLocalPreview = { viewModel.toggleLocalPreviewVisibility() },
        onToggleScreenShare = { viewModel.toggleScreenShare() },
        onMuteAll = { viewModel.muteAllParticipants() },
        onToggleConferenceLock = { locked -> viewModel.toggleConferenceLock(locked) },
        onSetParticipantMuted = { p, muted -> viewModel.setParticipantMuted(p, muted) },
        onSetParticipantModerator = { p, moderator -> viewModel.setParticipantModerator(p, moderator) },
        onLowerHand = { p -> viewModel.setHandRaised(false, p) },
        onEjectParticipant = { p -> viewModel.ejectParticipant(p) },
        onSetActiveStream = { p, active -> viewModel.setActiveStream(p, active) },
        onToggleRaiseHand = { viewModel.toggleRaiseHand() },
        onSetLayout = { layout -> viewModel.setConferenceLayout(layout) },
        onSendCallMessage = { text -> viewModel.sendCallMessage(text) },
        onMarkCallMessagesRead = { viewModel.markInCallMessagesRead() },
        onStartCallStats = { viewModel.startCallStats() },
        onStopCallStats = { viewModel.stopCallStats() },
        onSendDtmf = { key -> viewModel.sendDtmf(key) },
        onTransfer = { to -> viewModel.transfer(to) },
        onAttendedTransfer = { callId -> viewModel.attendedTransfer(callId) },
        onGetOtherActiveCalls = { viewModel.getOtherActiveCalls() },
        onEnded = onEnd,
        onRetryVideo = { viewModel.retryRemoteVideo() },
        onFallbackAudio = { viewModel.fallbackToAudioOnly() },
        onRequestMicPermission = { viewModel.requestMicPermission() },
        onRequestCameraPermission = { viewModel.requestCameraPermission() },
        onToggleRecording = { viewModel.toggleRecording() },
    )
}

/**
 * Attach to an existing in-progress call by daemon [callId] (from notification tap).
 */
@Composable
fun IncomingCallScreen(
    callId: String,
    onEnd: () -> Unit,
) {
    val viewModel = getViewModel<CallViewModel>()

    // Initialise synchronously before the first state read so the UI never flashes the
    // default Outgoing mode. remember(callId) ensures this runs once per callId, not on
    // every recomposition. initIncoming() only sets state + starts ViewModel coroutines
    // so calling it from composition is safe.
    remember(callId) { viewModel.initIncoming(callId, actionViewOnly = false) }

    val state by viewModel.state.collectAsState()

    // The daemon computes RMS on every captured frame while metering is on, so it runs only
    // while this screen is composed. micLevel is held as a State and read inside a lambda in the
    // draw phase, so these ~10 values a second never recompose anything.
    val micLevelState = viewModel.micLevel.collectAsState()
    DisposableEffect(Unit) {
        viewModel.setMicMeterEnabled(true)
        onDispose { viewModel.setMicMeterEnabled(false) }
    }


    var requestCameraPermission by remember { mutableStateOf(false) }
    var requestMicPermission by remember { mutableStateOf(false) }

    // When video is offered, request camera permission immediately so the ringing preview
    // can start — mirroring Android's CallFragment.initIncomingCallDisplay(hasVideo=true).
    LaunchedEffect(state.isVideo) {
        if (state.isVideo) {
            if (viewModel.hasCameraPermission()) viewModel.startIncomingPreview()
            else requestCameraPermission = true
        }
    }
    LaunchedEffect(Unit) {
        viewModel.cameraPermissionRequest.collect { requestCameraPermission = true }
    }
    PermissionRequesterEffect(
        permission = AppPermission.Camera,
        request = requestCameraPermission,
        onResult = { granted ->
            requestCameraPermission = false
            if (granted && state.isVideo) viewModel.startIncomingPreview()
            viewModel.onCameraPermissionResult(granted)
        }
    )

    // Request mic permission when the ringing screen appears; if denied the user is shown
    // a warning and can still answer (to hear the caller) but their audio won't be sent.
    LaunchedEffect(Unit) {
        if (!viewModel.hasMicrophonePermission() && viewModel.hasMicrophone()) requestMicPermission = true
        viewModel.micPermissionRequest.collect { requestMicPermission = true }
    }
    PermissionRequesterEffect(
        permission = AppPermission.Microphone,
        request = requestMicPermission,
        onResult = { granted ->
            requestMicPermission = false
            viewModel.onMicPermissionResult(granted)
        }
    )

    // Answering and declining are the two taps in this app that commit to something hard to
    // undo while the user is often not looking — a ringing phone is held, not read. Compose's
    // own haptics rather than a Vibrator: no permission, the system's haptic setting is obeyed
    // for free, and Confirm and Reject are distinguishable by feel, which is the whole point.
    val haptics = LocalHapticFeedback.current

    CallScreenContent(
        state = state,
        micLevel = { micLevelState.value },
        onAcceptAudio = {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            Log.d("CallScreen", "haptic: Confirm")
            viewModel.acceptCurrent(withVideo = false)
        },
        onAcceptVideo = {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            Log.d("CallScreen", "haptic: Confirm")
            viewModel.acceptCurrent(withVideo = true)
        },
        onDecline = {
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
            Log.d("CallScreen", "haptic: Reject")
            viewModel.refuseCurrent()
        },
        onEnd = {
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
            Log.d("CallScreen", "haptic: Reject")
            viewModel.endCall()
        },
        onToggleMute = { viewModel.toggleMute() },
        onToggleSpeaker = { viewModel.toggleSpeaker() },
        onSelectAudioOutput = { viewModel.selectAudioOutput(it) },
        onDismissAudioOutputPicker = { viewModel.dismissAudioOutputPicker() },
        onToggleVideo = { viewModel.toggleVideo() },
        onToggleHold = { viewModel.toggleHold() },
        onSwitchCamera = { viewModel.switchCamera() },
        onToggleLocalPreview = { viewModel.toggleLocalPreviewVisibility() },
        onToggleScreenShare = { viewModel.toggleScreenShare() },
        onMuteAll = { viewModel.muteAllParticipants() },
        onToggleConferenceLock = { locked -> viewModel.toggleConferenceLock(locked) },
        onSetParticipantMuted = { p, muted -> viewModel.setParticipantMuted(p, muted) },
        onSetParticipantModerator = { p, moderator -> viewModel.setParticipantModerator(p, moderator) },
        onLowerHand = { p -> viewModel.setHandRaised(false, p) },
        onEjectParticipant = { p -> viewModel.ejectParticipant(p) },
        onSetActiveStream = { p, active -> viewModel.setActiveStream(p, active) },
        onToggleRaiseHand = { viewModel.toggleRaiseHand() },
        onSetLayout = { layout -> viewModel.setConferenceLayout(layout) },
        onSendCallMessage = { text -> viewModel.sendCallMessage(text) },
        onMarkCallMessagesRead = { viewModel.markInCallMessagesRead() },
        onStartCallStats = { viewModel.startCallStats() },
        onStopCallStats = { viewModel.stopCallStats() },
        onSendDtmf = { key -> viewModel.sendDtmf(key) },
        onTransfer = { to -> viewModel.transfer(to) },
        onAttendedTransfer = { callId -> viewModel.attendedTransfer(callId) },
        onGetOtherActiveCalls = { viewModel.getOtherActiveCalls() },
        onEnded = onEnd,
        onRetryVideo = { viewModel.retryRemoteVideo() },
        onFallbackAudio = { viewModel.fallbackToAudioOnly() },
        onRequestMicPermission = { viewModel.requestMicPermission() },
        onRequestCameraPermission = { viewModel.requestCameraPermission() },
        onToggleRecording = { viewModel.toggleRecording() },
    )
}

// ==================== Core state-driven composable ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CallScreenContent(
    state: CallState,
    micLevel: (() -> Float)? = null,
    onAcceptAudio: () -> Unit,
    onAcceptVideo: () -> Unit,
    onDecline: () -> Unit,
    onEnd: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onSelectAudioOutput: (AudioOutput) -> Unit = {},
    onDismissAudioOutputPicker: () -> Unit = {},
    onToggleVideo: () -> Unit,
    onToggleHold: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleLocalPreview: () -> Unit,
    onToggleScreenShare: () -> Unit,
    onMuteAll: () -> Unit = {},
    onToggleConferenceLock: (Boolean) -> Unit = {},
    onSetParticipantMuted: (ParticipantUi, Boolean) -> Unit = { _, _ -> },
    onSetParticipantModerator: (ParticipantUi, Boolean) -> Unit = { _, _ -> },
    onLowerHand: (ParticipantUi) -> Unit = {},
    onEjectParticipant: (ParticipantUi) -> Unit = {},
    onSetActiveStream: (ParticipantUi, Boolean) -> Unit = { _, _ -> },
    onToggleRaiseHand: () -> Unit = {},
    onSetLayout: (Int) -> Unit = {},
    onSendCallMessage: (String) -> Unit = {},
    onMarkCallMessagesRead: () -> Unit = {},
    onStartCallStats: () -> Unit = {},
    onStopCallStats: () -> Unit = {},
    onSendDtmf: (Char) -> Unit,
    onTransfer: (String) -> Unit,
    onAttendedTransfer: (String) -> Unit,
    onGetOtherActiveCalls: () -> List<CallPickerItem>,
    onEnded: () -> Unit,
    onRetryVideo: () -> Unit,
    onFallbackAudio: () -> Unit,
    onRequestMicPermission: () -> Unit = {},
    onRequestCameraPermission: () -> Unit = {},
    onToggleRecording: () -> Unit = {},
) {
    // Navigate back on terminal state
    LaunchedEffect(state.callMode) {
        if (state.callMode is CallMode.Ended) {
            onEnded()
        }
    }

    // Wire call state into PiP manager — re-attach on every callMode change so
    // enterPipMode() sees OnGoing rather than the initial Connecting state.
    DisposableEffect(state.callMode) {
        try {
            val pipManager = org.koin.mp.KoinPlatformTools.defaultContext().get().get<net.jami.services.PictureInPictureManager>()
            pipManager.attachCallState(state)
            onDispose {
                pipManager.detachCallState()
            }
        } catch (e: Exception) {
            // PiP manager not available on this platform
            onDispose { }
        }
    }

    var showDtmfSheet by remember { mutableStateOf(false) }
    var showTransferSheet by remember { mutableStateOf(false) }
    var showParticipantsSheet by remember { mutableStateOf(false) }
    var showCallChatSheet by remember { mutableStateOf(false) }
    var showCallStats by remember { mutableStateOf(false) }

    // Only poll the daemon for media details while the panel is actually visible.
    DisposableEffect(showCallStats) {
        if (showCallStats) onStartCallStats() else onStopCallStats()
        onDispose { onStopCallStats() }
    }
    var showControls by remember { mutableStateOf(true) }

    // TV (plan_tv A4, reference `handleVisibilityTimer`): a remote has no tap, so any key brings
    // the controls back, and every key press restarts the hide timer below.
    val isTv = LocalFormFactor.current == FormFactor.Tv
    var keyPresses by remember { mutableIntStateOf(0) }
    var swallowKeyUp by remember { mutableStateOf(false) }
    val screenFocus = remember { FocusRequester() }
    val controlsFocus = remember { FocusRequester() }
    var controlsHaveFocus by remember { mutableStateOf(false) }
    LaunchedEffect(isTv, showControls) {
        if (!isTv) return@LaunchedEffect
        // Hidden controls take their focus with them; the screen itself holds it then, so the
        // next key still arrives. Shown again, focus goes into them.
        // Retried per frame: right after the controls appear a request can fail silently (the
        // same as tvFocusRestorable).
        repeat(TV_FOCUS_ATTEMPTS + 2) {
            withFrameNanos { }
            if (showControls && controlsHaveFocus) return@LaunchedEffect
            runCatching { if (showControls) controlsFocus.requestFocus() else screenFocus.requestFocus() }
            if (!showControls) return@LaunchedEffect
        }
    }

    // Controls get out of the way only while there is a remote picture worth seeing.
    LaunchedEffect(showControls, state.hasRemoteVideo, keyPresses) {
        if (showControls && state.hasRemoteVideo && state.callMode is CallMode.OnGoing) {
            kotlinx.coroutines.delay(5000)
            showControls = false
        }
    }

    // ...and come back the moment it goes away. Without this, a peer turning their camera off
    // left the controls hidden with no way to recall them: the tap below used to be gated on
    // hasRemoteVideo, so the one gesture that could show them again did nothing precisely when
    // it was needed. Reported from a device, 2026-11-19.
    LaunchedEffect(state.hasRemoteVideo) {
        if (!state.hasRemoteVideo) showControls = true
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .then(
                if (!isTv) Modifier
                else Modifier
                    .focusRequester(screenFocus)
                    .onPreviewKeyEvent { event ->
                        when {
                            event.type == KeyEventType.KeyUp && swallowKeyUp -> {
                                swallowKeyUp = false
                                true
                            }
                            event.type != KeyEventType.KeyDown -> false
                            // The first key only wakes the controls: it must not also press
                            // whatever it lands on. Back keeps its meaning.
                            !showControls && event.key != Key.Back && !state.videoLoss.isVideoLost -> {
                                showControls = true
                                swallowKeyUp = true
                                true
                            }
                            else -> {
                                keyPresses++
                                false
                            }
                        }
                    }
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                // Not gated on hasRemoteVideo: with no remote picture the controls are the only
                // thing on screen to interact with. The loss overlay carries its own buttons,
                // so leave it alone.
                if (!state.videoLoss.isVideoLost) {
                    showControls = !showControls
                }
            },
    ) {
        // Video rendering — skip entirely once the call has ended so we never show a
        // black surface during the brief window between endCall() and navigation.
        val callEnded = state.callMode is CallMode.Ended
        // Remote video or conference grid
        if (state.hasRemoteVideo && !state.videoLoss.isFallbackToAudioOnly && !callEnded) {
            if (state.isConference && state.participants.isNotEmpty()) {
                ConferenceVideoLayout(
                    participants = state.participants,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (state.remoteVideoSinkId.isNotEmpty()) {
                VideoRenderer(
                    modifier = Modifier.fillMaxSize(),
                    callId = state.remoteVideoSinkId,
                    isLocalVideo = false
                )
            }
        }

        // Whatever stands in for a picture when there is none: the peer's avatar and name.
        //
        // This is drawn *before* the local previews rather than after, which is the whole point.
        // It used to come last, so to keep it from painting over the draggable self-view it was
        // suppressed whenever local video was active — and a peer switching their camera off
        // mid-call then left nothing at all behind the small preview: a pitch-black screen,
        // reported from a device 2026-11-19. Ordering it as a background instead means it can be
        // shown whenever there is no remote picture, without hiding anything.
        //
        // The ringing self-view is the one case that really is full-screen, so it still wins.
        val hasIncomingVideoPreview =
            state.callMode is CallMode.Incoming && state.isVideo && state.hasLocalVideo
        if (!callEnded &&
            (!state.hasRemoteVideo || state.videoLoss.isFallbackToAudioOnly) &&
            !hasIncomingVideoPreview) {
            AudioCallBackground(
                state = state,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Local camera preview while an incoming video call is ringing (full-screen, not draggable).
        // Mirrors Android's CallFragment.initIncomingCallDisplay(hasVideo=true).
        if (!callEnded && state.callMode is CallMode.Incoming && state.isVideo && state.hasLocalVideo) {
            VideoRenderer(
                modifier = Modifier.fillMaxSize(),
                callId = "local_preview",
                isLocalVideo = true
            )
        }

        // Local video preview during an active call (draggable pip)
        if (!callEnded && state.hasLocalVideo && !state.isVideoMuted && state.callMode is CallMode.OnGoing && !state.videoLoss.isFallbackToAudioOnly) {
            DraggablePreview(
                modifier = Modifier.fillMaxSize(),
                isVisible = state.isLocalPreviewVisible,
                onVisibilityToggle = onToggleLocalPreview
            ) {
                VideoRenderer(
                    modifier = Modifier.fillMaxSize(),
                    callId = "local_preview",
                    isLocalVideo = true
                )
            }
        }

        // Hold overlay (semi-transparent dimmer)
        if (state.callMode is CallMode.OnHold) {
            HoldOverlay()
        }

        // Video loss overlay (network resilience)
        VideoLossOverlay(
            videoLoss = state.videoLoss,
            onRetry = onRetryVideo,
            onAudioOnly = onFallbackAudio,
            modifier = Modifier.fillMaxSize()
        )

        // Controls overlay with animation
        AnimatedVisibility(
            visible = showControls || state.callMode !is CallMode.OnGoing,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top info bar (only for audio calls or when controls visible)
                if (!state.hasRemoteVideo || showControls) {
                    CallInfoOverlay(
                        state = state,
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                        onRequestMicPermission = onRequestMicPermission,
                        onRequestCameraPermission = onRequestCameraPermission,
                        showStats = showCallStats,
                        onToggleStats = { showCallStats = !showCallStats },
                    )
                }

                // Bottom controls
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(bottom = JamiTheme.spacing.xxxl)
                        // TV: where focus goes when the controls show (see screenFocus).
                        .focusRequester(controlsFocus)
                        .onFocusChanged { controlsHaveFocus = it.hasFocus }
                        .focusGroup(),
                ) {
                    when (state.callMode) {
                        is CallMode.Incoming -> IncomingControls(
                            isVideo = state.isVideo,
                            onAcceptAudio = onAcceptAudio,
                            onAcceptVideo = onAcceptVideo,
                            onDecline = onDecline
                        )
                        is CallMode.Outgoing -> OutgoingControls(onHangup = onEnd)
                        is CallMode.OnGoing, is CallMode.OnHold -> OnGoingControls(
                            state = state,
                            onEnd = onEnd,
                            onToggleMute = onToggleMute,
                            micLevel = micLevel,
                            onToggleSpeaker = onToggleSpeaker,
                            onToggleVideo = onToggleVideo,
                            onToggleHold = onToggleHold,
                            onSwitchCamera = onSwitchCamera,
                            onToggleScreenShare = onToggleScreenShare,
                            onMuteAll = onMuteAll,
                            onToggleConferenceLock = onToggleConferenceLock,
                            onToggleRaiseHand = onToggleRaiseHand,
                            onOpenParticipants = { showParticipantsSheet = true },
                            onOpenCallChat = {
                                showCallChatSheet = true
                                onMarkCallMessagesRead()
                            },
                            onOpenDtmf = { showDtmfSheet = true },
                            onOpenTransfer = { showTransferSheet = true },
                            onToggleRecording = onToggleRecording,
                        )
                        is CallMode.Ended -> Unit
                    }
                }
            }
        }

    }

    // Audio route picker — only offered once a headset makes a plain toggle ambiguous.
    if (state.isAudioOutputPickerVisible) {
        JamiModalSheet(
            onDismissRequest = onDismissAudioOutputPicker,
        ) {
            AudioOutputPicker(
                outputs = state.audioOutputs,
                current = state.audioOutput,
                onSelect = onSelectAudioOutput,
            )
            Spacer(Modifier.height(JamiTheme.spacing.xl))
        }
    }

    // DTMF dialpad bottom sheet
    if (showDtmfSheet) {
        JamiModalSheet(
            onDismissRequest = { showDtmfSheet = false },
        ) {
            DtmfDialpad(onKey = onSendDtmf)
            Spacer(Modifier.height(JamiTheme.spacing.xl))
        }
    }

    // In-call chat bottom sheet
    if (showCallChatSheet) {
        JamiModalSheet(
            onDismissRequest = { showCallChatSheet = false },
        ) {
            InCallChatSheet(
                messages = state.inCallMessages,
                onSend = onSendCallMessage,
            )
            Spacer(Modifier.height(JamiTheme.spacing.xl))
        }
    }

    // Conference participants bottom sheet
    if (showParticipantsSheet) {
        JamiModalSheet(
            onDismissRequest = { showParticipantsSheet = false },
        ) {
            ConferenceParticipantsSheet(
                participants = state.participants,
                isModerator = state.isModerator,
                conferenceLayout = state.conferenceLayout,
                onSetParticipantMuted = onSetParticipantMuted,
                onSetParticipantModerator = onSetParticipantModerator,
                onLowerHand = onLowerHand,
                onEjectParticipant = onEjectParticipant,
                onSetActiveStream = onSetActiveStream,
                onMuteAll = onMuteAll,
                onSetLayout = onSetLayout,
            )
            Spacer(Modifier.height(JamiTheme.spacing.xl))
        }
    }

    // Transfer bottom sheet
    if (showTransferSheet) {
        val otherActiveCalls = remember { onGetOtherActiveCalls() }
        JamiModalSheet(
            onDismissRequest = { showTransferSheet = false },
        ) {
            TransferSheet(
                onTransfer = { destination ->
                    showTransferSheet = false
                    onTransfer(destination)
                },
                onAttendedTransfer = { callId ->
                    showTransferSheet = false
                    onAttendedTransfer(callId)
                },
                activeCalls = otherActiveCalls,
                onDismiss = { showTransferSheet = false },
            )
            Spacer(Modifier.height(JamiTheme.spacing.xl))
        }
    }
}

// ==================== Video layouts ====================

@Composable
private fun ConferenceVideoLayout(
    participants: List<ParticipantUi>,
    modifier: Modifier = Modifier
) {
    val videoParticipants = participants.map { p ->
        VideoParticipant(
            id = p.callId,
            sinkId = p.sinkId,
            displayName = p.displayName,
            isMuted = p.isAudioMuted,
            isVideoEnabled = !p.isVideoMuted,
            isActiveSpeaker = p.isActive,
            isLocal = p.isLocal
        )
    }

    ParticipantGrid(
        participants = videoParticipants,
        modifier = modifier,
        layoutMode = GridLayoutMode.AUTO,
        showNames = true,
        showStatusIcons = true
    )
}

@Composable
private fun AudioCallBackground(
    state: CallState,
    modifier: Modifier = Modifier
) {
    val callerAvatarDesc = stringResource(Res.string.content_desc_peer_avatar)
    Box(
        modifier = modifier.background(JamiColors.DarkBackground),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Avatar: the peer's picture, or initials (Android CallFragment's contact_bubble).
            // It used to be a generic person icon for every call.
            JamiAvatar(
                displayName = state.peerName.ifEmpty { state.peerUri },
                avatarBytes = state.peerAvatar,
                size = AvatarSize.XLarge,
                contentDescription = callerAvatarDesc,
            )

            Spacer(Modifier.height(JamiTheme.spacing.l))

            // Peer name
            Text(
                text = state.peerName.ifEmpty { state.peerUri },
                style = JamiTheme.typography.headlineMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = JamiTheme.spacing.l),
            )
            // Registered name, when the title is a different (profile) name.
            if (state.peerSubtitle.isNotEmpty()) {
                Text(
                    text = state.peerSubtitle,
                    style = JamiTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(JamiTheme.spacing.s))

            // Status
            val statusText = when (state.callMode) {
                is CallMode.Incoming -> stringResource(
                    if (state.isVideo) Res.string.call_incoming_video else Res.string.call_incoming_audio
                )
                is CallMode.Outgoing -> stringResource(Res.string.call_outgoing)
                is CallMode.OnHold -> stringResource(Res.string.call_on_hold)
                is CallMode.OnGoing -> if (state.isConference)
                    // participantCount now means everyone in the call, this device included --
                    // see CallViewModel.conferenceHeadcount. It used to be the daemon's list of
                    // remote participants with a `+ 1` added here for ourselves, which read
                    // correctly on the host and wrongly on every joiner: a joiner holds one call,
                    // so it always said 2. Three phones, 2027-01-02: host 3, both joiners 2.
                    // The string was also once hardcoded English with no plural form, and stayed
                    // English on a German phone while every label around it was translated.
                    pluralStringResource(
                        Res.plurals.call_participant_count,
                        state.participantCount,
                        state.participantCount,
                    )
                else stringResource(Res.string.call_human_state_current)
                is CallMode.Ended -> stringResource(
                    when (state.missingInput) {
                        MissingInput.Microphone -> Res.string.call_error_no_microphone
                        MissingInput.CameraAndMicrophone -> Res.string.call_error_no_camera_no_microphone
                        null -> Res.string.call_human_state_over
                    }
                )
            }
            // For incoming video calls, show text + videocam icon side by side
            if (state.callMode is CallMode.Incoming && state.isVideo) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.xs),
                ) {
                    Text(
                        text = statusText,
                        style = JamiTheme.typography.bodyLarge,
                        color = Color.White.copy(alpha = 0.75f),
                        // Ringing -> connected -> on hold changed silently before this.
                        modifier = Modifier
                            .testTag(TestTags.CALL_STATUS)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Icon(
                        imageVector = Icons.Default.Videocam,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Text(
                    text = statusText,
                    style = JamiTheme.typography.bodyLarge,
                    color = if (state.callMode is CallMode.OnHold) Color.Yellow.copy(alpha = 0.9f)
                    else Color.White.copy(alpha = 0.75f),
                    modifier = Modifier
                        .testTag(TestTags.CALL_STATUS)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            // Duration
            if (state.duration > 0 && state.callMode is CallMode.OnGoing) {
                Spacer(Modifier.height(JamiTheme.spacing.xs))
                Text(
                    text = formatDuration(state.duration),
                    style = JamiTheme.typography.titleLarge,
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun CallInfoOverlay(
    state: CallState,
    modifier: Modifier = Modifier,
    onRequestMicPermission: () -> Unit = {},
    onRequestCameraPermission: () -> Unit = {},
    showStats: Boolean = false,
    onToggleStats: () -> Unit = {},
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.5f))
                .padding(JamiTheme.spacing.m),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                JamiAvatar(
                    displayName = state.peerName.ifEmpty { state.peerUri },
                    avatarBytes = state.peerAvatar,
                    size = AvatarSize.Small,
                )
                Text(
                    text = state.peerName.ifEmpty { state.peerUri },
                    style = JamiTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (state.duration > 0 && state.callMode is CallMode.OnGoing) {
                Spacer(Modifier.height(JamiTheme.spacing.xs))
                Text(
                    text = formatDuration(state.duration),
                    style = JamiTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.8f),
                )
            }

            // The peer put us on hold: the call stays CURRENT but media stops, so without this
            // the UI looks like a live call with silence.
            if (state.isPeerHolding) {
                Spacer(Modifier.height(JamiTheme.spacing.xs))
                Text(
                    text = stringResource(Res.string.call_on_hold),
                    style = JamiTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.8f),
                )
            }

            // Someone on the other side is recording this call.
            if (state.isRemoteRecording) {
                Spacer(Modifier.height(JamiTheme.spacing.xs))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    // Assertive, not polite: being recorded is the one thing on this screen a
                    // user may want to act on immediately, and it appeared silently before.
                    // Merged, so the red dot and the sentence are announced as one.
                    modifier = Modifier
                        .testTag(TestTags.RECORDING_BANNER)
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Assertive
                        },
                ) {
                    Icon(
                        imageVector = Icons.Default.FiberManualRecord,
                        contentDescription = null,
                        tint = JamiColors.Red500,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.size(JamiTheme.spacing.xs))
                    Text(
                        text = stringResource(
                            Res.string.remote_recording,
                            state.remoteRecordingBy.ifEmpty { state.peerName }
                        ),
                        style = JamiTheme.typography.labelMedium,
                        color = Color.White,
                    )
                }
            }
        }

        if (state.callMode is CallMode.OnGoing) {
            // Media details, off by default: useful when diagnosing a bad-sounding call.
            TextButton(onClick = onToggleStats) {
                Text(
                    text = stringResource(
                        if (showStats) Res.string.call_stats_hide else Res.string.call_stats_show
                    ),
                    color = Color.White,
                )
            }
            if (showStats) {
                CallStatsPanel(
                    stats = state.callStats,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.6f))
                        .padding(JamiTheme.spacing.m),
                )
            }

            // No banner for hardware that is not there (a TV): granting could not help.
            if (!state.hasMicPermission && state.hasMicHardware)
                MicPermissionBanner(onClick = onRequestMicPermission)
            if (!state.hasCamPermission && state.hasVideo && state.hasCamHardware)
                CamPermissionBanner(onClick = onRequestCameraPermission)
        }
    }
}

/**
 * Negotiated media details for the ongoing call. Rows are omitted when the daemon has not
 * reported that value, which is normal for an audio-only or still-connecting call.
 */
@Composable
private fun CallStatsPanel(
    stats: CallStats?,
    modifier: Modifier = Modifier,
) {
    val mono = JamiTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    Column(modifier = modifier) {
        if (stats == null) {
            Text(
                text = stringResource(Res.string.call_stats_unavailable),
                style = mono,
                color = Color.White.copy(alpha = 0.8f),
            )
            return@Column
        }
        val rows = buildList {
            stats.audioCodec?.let { add("audio" to it) }
            stats.audioSampleRate?.let { add("rate" to "$it Hz") }
            if (!stats.isAudioOnly) {
                stats.videoCodec?.let { add("video" to it) }
                stats.videoBitrate?.let { bitrate ->
                    val range = listOfNotNull(stats.videoMinBitrate, stats.videoMaxBitrate)
                    add("bitrate" to if (range.size == 2) "$bitrate (${range[0]}–${range[1]})" else bitrate)
                }
                stats.videoSource?.let { add("source" to it) }
            }
        }
        if (rows.isEmpty()) {
            Text(
                text = stringResource(Res.string.call_stats_unavailable),
                style = mono,
                color = Color.White.copy(alpha = 0.8f),
            )
        } else {
            rows.forEach { (label, value) ->
                Text(
                    text = "$label: $value",
                    style = mono,
                    color = Color.White.copy(alpha = 0.9f),
                )
            }
        }
    }
}

// ==================== Control sub-composables ====================

/**
 * Accept/decline controls for an incoming call.
 *
 * Audio-only call: Decline + single Accept (phone icon).
 * Video call: Decline + Accept-audio (phone icon) + Accept-video (videocam icon).
 * Mirrors Android's CallFragment.initIncomingCallDisplay(hasVideo).
 */
@Composable
private fun IncomingControls(
    isVideo: Boolean,
    onAcceptAudio: () -> Unit,
    onAcceptVideo: () -> Unit,
    onDecline: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Decline (red)
        val declineDesc = stringResource(Res.string.content_desc_decline_call)
        IconButton(
            onClick = onDecline,
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(JamiColors.Red500)
                .semantics { contentDescription = declineDesc },
            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
        ) {
            Icon(Icons.Default.PhoneDisabled, contentDescription = null, modifier = Modifier.size(36.dp))
        }

        // Accept audio-only (phone icon, always present)
        val answerAudioDesc = stringResource(
            if (isVideo) Res.string.content_desc_answer_audio_call else Res.string.content_desc_answer_call
        )
        IconButton(
            onClick = onAcceptAudio,
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(JamiColors.Green500)
                .semantics { contentDescription = answerAudioDesc },
            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
        ) {
            Icon(Icons.Default.Phone, contentDescription = null, modifier = Modifier.size(36.dp))
        }

        // Accept with video (videocam icon, only shown for video calls)
        if (isVideo) {
            val answerVideoDesc = stringResource(Res.string.content_desc_answer_video_call)
            IconButton(
                onClick = onAcceptVideo,
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(JamiColors.Blue500)
                    .semantics { contentDescription = answerVideoDesc },
                colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
            ) {
                Icon(Icons.Default.Videocam, contentDescription = null, modifier = Modifier.size(36.dp))
            }
        }
    }
}

@Composable
private fun OutgoingControls(onHangup: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        val desc = stringResource(Res.string.content_desc_end_call)
        IconButton(
            onClick = onHangup,
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(JamiColors.Red500)
                .semantics { contentDescription = desc },
            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
        ) {
            Icon(Icons.Default.CallEnd, contentDescription = null, modifier = Modifier.size(36.dp))
        }
    }
}

@Composable
private fun OnGoingControls(
    state: CallState,
    onEnd: () -> Unit,
    onToggleMute: () -> Unit,
    /** Microphone level for the ring on the mute button; see [CallControlButton]. */
    micLevel: (() -> Float)? = null,
    onToggleSpeaker: () -> Unit,
    onToggleVideo: () -> Unit,
    onToggleHold: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleScreenShare: () -> Unit,
    onMuteAll: () -> Unit = {},
    onToggleConferenceLock: (Boolean) -> Unit = {},
    onToggleRaiseHand: () -> Unit = {},
    onOpenParticipants: () -> Unit = {},
    onOpenCallChat: () -> Unit = {},
    onOpenDtmf: () -> Unit,
    onOpenTransfer: () -> Unit,
    onToggleRecording: () -> Unit,
) {
    val isTv = LocalFormFactor.current == FormFactor.Tv
    // Eight buttons used to sit in one row (about 47 pt each on a 375 pt iPhone, under the
    // 44 pt touch target once spaced) with a hold row and a conference row stacked on top.
    // Now: the five things used during most calls, labelled, as on Android's call screen,
    // and everything else one tap away under "More", in the same five-column grid.
    var showMore by rememberSaveable { mutableStateOf(false) }
    val videoActive = state.hasLocalVideo && !state.isVideoMuted
    val canFlipCamera = videoActive && !state.isScreenSharing

    val holdAction = CallAction(
        icon = if (state.isOnHold) Icons.Default.PlayArrow else Icons.Default.Pause,
        label = stringResource(if (state.isOnHold) Res.string.action_call_resume else Res.string.call_human_state_hold),
        contentDescription = stringResource(
            if (state.isOnHold) Res.string.content_desc_resume else Res.string.content_desc_hold
        ),
        isActive = state.isOnHold,
        onClick = onToggleHold,
    )

    val moreActions = buildList {
        // Hold sits in the main row while the camera is off; here once flip takes its place.
        if (canFlipCamera) add(holdAction)
        add(
            CallAction(
                icon = if (state.isScreenSharing) Icons.AutoMirrored.Filled.StopScreenShare else Icons.AutoMirrored.Filled.ScreenShare,
                label = stringResource(Res.string.bottomSheet_share_btn),
                contentDescription = stringResource(
                    if (state.isScreenSharing) Res.string.content_desc_stop_screen_share
                    else Res.string.content_desc_start_screen_share
                ),
                isActive = state.isScreenSharing,
                onClick = onToggleScreenShare,
            )
        )
        // No dial pad on a TV (plan_tv A4): DTMF serves SIP menus, and the reference's TV call
        // screen has none.
        if (!isTv) add(
            CallAction(
                icon = Icons.Default.Dialpad,
                label = stringResource(Res.string.bottomSheet_dialpad_btn),
                contentDescription = stringResource(Res.string.content_desc_dialpad),
                onClick = onOpenDtmf,
            )
        )
        add(
            CallAction(
                icon = Icons.Default.ChatBubble,
                label = stringResource(Res.string.call_chat_title),
                contentDescription = stringResource(Res.string.content_desc_call_chat),
                badge = state.unreadInCallMessages,
                onClick = onOpenCallChat,
            )
        )
        add(
            CallAction(
                icon = Icons.AutoMirrored.Filled.PhoneForwarded,
                label = stringResource(Res.string.call_transfer_action),
                contentDescription = stringResource(Res.string.content_desc_transfer),
                onClick = onOpenTransfer,
            )
        )
        add(
            CallAction(
                icon = Icons.Default.FiberManualRecord,
                label = stringResource(
                    if (state.isRecording) Res.string.content_desc_stop_recording
                    else Res.string.content_desc_start_recording
                ),
                contentDescription = stringResource(
                    if (state.isRecording) Res.string.content_desc_stop_recording
                    else Res.string.content_desc_start_recording
                ),
                isActive = state.isRecording,
                onClick = onToggleRecording,
            )
        )
        // Conference controls: the roster and hand raising for everyone; mute-all and
        // locking for moderators.
        if (state.isConference) {
            add(
                CallAction(
                    icon = Icons.Default.Groups,
                    label = stringResource(Res.string.call_participants_title),
                    contentDescription = stringResource(Res.string.content_desc_participants),
                    onClick = onOpenParticipants,
                )
            )
            add(
                CallAction(
                    icon = Icons.Default.BackHand,
                    label = stringResource(
                        if (state.isHandRaised) Res.string.call_lower_hand else Res.string.bottomSheet_raiseHand_btn
                    ),
                    contentDescription = stringResource(
                        if (state.isHandRaised) Res.string.content_desc_lower_hand
                        else Res.string.content_desc_raise_hand
                    ),
                    isActive = state.isHandRaised,
                    onClick = onToggleRaiseHand,
                )
            )
            if (state.isModerator && state.participants.size > 1) {
                add(
                    CallAction(
                        icon = Icons.Default.MicOff,
                        label = stringResource(Res.string.call_mute_all),
                        contentDescription = stringResource(Res.string.content_desc_mute_all),
                        onClick = onMuteAll,
                    )
                )
                add(
                    CallAction(
                        icon = if (state.isConferenceLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                        label = stringResource(
                            if (state.isConferenceLocked) Res.string.content_desc_unlock_conference
                            else Res.string.content_desc_lock_conference
                        ),
                        contentDescription = stringResource(
                            if (state.isConferenceLocked) Res.string.content_desc_unlock_conference
                            else Res.string.content_desc_lock_conference
                        ),
                        isActive = state.isConferenceLocked,
                        onClick = { onToggleConferenceLock(!state.isConferenceLocked) },
                    )
                )
            }
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = JamiTheme.spacing.s),
    ) {
        AnimatedVisibility(visible = showMore) {
            Column(
                verticalArrangement = Arrangement.spacedBy(JamiTheme.spacing.m),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = JamiTheme.spacing.m)
                    .clip(RoundedCornerShape(24.dp))
                    // Opaque, a shade lighter than the screen: the grid opens over the peer's
                    // name and the call timer, which showed through a translucent scrim.
                    .background(JamiColors.DarkBackground)
                    .background(Color.White.copy(alpha = 0.07f))
                    .padding(vertical = JamiTheme.spacing.m),
            ) {
                moreActions.chunked(CALL_ACTION_COLUMNS).forEach { rowActions ->
                    CallActionRow(rowActions)
                }
            }
        }

        val main = listOfNotNull(
            CallAction(
                icon = if (state.isAudioMuted) Icons.Default.MicOff else Icons.Default.Mic,
                label = stringResource(if (state.isAudioMuted) Res.string.action_call_unmute else Res.string.action_call_mute),
                contentDescription = stringResource(
                    if (state.isAudioMuted) Res.string.content_desc_unmute else Res.string.content_desc_mute
                ),
                isActive = state.isAudioMuted,
                onClick = onToggleMute,
                // Nothing is being captured while muted, so the ring would sit at zero and read
                // as "you are not being heard" twice over.
                level = micLevel.takeUnless { state.isAudioMuted },
            ),
            // No audio route on a TV (plan_tv A4): the sound goes where the TV sends it.
            if (isTv) null else CallAction(
                icon = audioOutputIcon(state.audioOutput),
                label = audioOutputLabel(state.audioOutput),
                contentDescription = stringResource(
                    Res.string.audio_output_content_description,
                    audioOutputLabel(state.audioOutput),
                ),
                isActive = state.isSpeakerOn,
                onClick = onToggleSpeaker,
            ),
            CallAction(
                icon = if (videoActive) Icons.Default.Videocam else Icons.Default.VideocamOff,
                label = stringResource(Res.string.bottomSheet_camera_onoff_switch_btn),
                contentDescription = stringResource(
                    if (videoActive) Res.string.content_desc_disable_video else Res.string.content_desc_enable_video
                ),
                isActive = videoActive,
                onClick = onToggleVideo,
                enabled = state.hasCamHardware,
            ),
            if (canFlipCamera) {
                CallAction(
                    icon = Icons.Default.Cameraswitch,
                    label = stringResource(Res.string.bottomSheet_change_camera_btn),
                    contentDescription = stringResource(Res.string.view_switch_camera),
                    onClick = onSwitchCamera,
                )
            } else {
                holdAction
            },
            CallAction(
                icon = if (showMore) Icons.Default.ExpandMore else Icons.Default.MoreHoriz,
                label = stringResource(Res.string.tv_action_more),
                contentDescription = stringResource(Res.string.menu_overflow),
                isActive = showMore,
                // Chat messages that arrive while the grid is closed must still be noticed.
                badge = if (showMore) 0 else state.unreadInCallMessages,
                onClick = { showMore = !showMore },
            ),
        )
        CallActionRow(main)

        Spacer(Modifier.height(JamiTheme.spacing.l))

        // End call button
        val endDesc = stringResource(Res.string.content_desc_end_call)
        IconButton(
            onClick = onEnd,
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(JamiColors.Red500)
                .semantics { contentDescription = endDesc },
            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
        ) {
            Icon(Icons.Default.CallEnd, contentDescription = null, modifier = Modifier.size(32.dp))
        }
    }
}

/** Columns of the call controls, as Android's call_parameters_grid. */
private const val CALL_ACTION_COLUMNS = 5

/** One labelled call control. */
/** A headset is shown by its own name; the built-in routes by ours. */
@Composable
private fun audioOutputLabel(output: AudioOutput): String =
    output.outputName?.takeIf { it.isNotBlank() } ?: stringResource(
        when (output.type) {
            AudioOutputType.INTERNAL -> Res.string.audio_output_earpiece
            AudioOutputType.SPEAKERS -> Res.string.audio_output_speaker
            AudioOutputType.WIRED -> Res.string.audio_output_headset
            AudioOutputType.BLUETOOTH -> Res.string.audio_output_bluetooth
        }
    )

private fun audioOutputIcon(output: AudioOutput): ImageVector = when (output.type) {
    AudioOutputType.INTERNAL -> Icons.Default.PhoneInTalk
    AudioOutputType.SPEAKERS -> Icons.AutoMirrored.Filled.VolumeUp
    AudioOutputType.WIRED -> Icons.Default.Headset
    AudioOutputType.BLUETOOTH -> Icons.Default.BluetoothAudio
}

/** jami-client-android's `bottom_sheet_audio_output`: a title, one row per route, a tick on the current one. */
@Composable
private fun AudioOutputPicker(
    outputs: List<AudioOutput>,
    current: AudioOutput,
    onSelect: (AudioOutput) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(Res.string.audio_output_dialog_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).semantics { heading() },
        )
        outputs.forEach { output ->
            val selected = AudioOutputs.isSame(current, output)
            ListItem(
                headlineContent = { Text(audioOutputLabel(output)) },
                leadingContent = { Icon(audioOutputIcon(output), contentDescription = null) },
                trailingContent = if (selected) {
                    { Icon(Icons.Default.Done, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                } else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(output) }),
            )
        }
    }
}

private class CallAction(
    val icon: ImageVector,
    val label: String,
    val contentDescription: String,
    val onClick: () -> Unit,
    val isActive: Boolean = false,
    val badge: Int = 0,
    val level: (() -> Float)? = null,
    /** False when the hardware is missing (a TV without a camera): shown, but not usable. */
    val enabled: Boolean = true,
)

/**
 * Up to [CALL_ACTION_COLUMNS] controls, each in an equal-width cell so a short last row stays
 * aligned with the rows above it.
 */
@Composable
private fun CallActionRow(actions: List<CallAction>) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        actions.forEach { action ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f),
            ) {
                Box {
                    CallControlButton(
                        icon = action.icon,
                        contentDescription = action.contentDescription,
                        isActive = action.isActive,
                        onClick = action.onClick,
                        level = action.level,
                        enabled = action.enabled,
                    )
                    if (action.badge > 0) {
                        Badge(modifier = Modifier.align(Alignment.TopEnd)) {
                            Text(action.badge.coerceAtMost(99).toString())
                        }
                    }
                }
                Spacer(Modifier.height(JamiTheme.spacing.xs))
                // The button carries the spoken description; the label is for the eye only.
                Text(
                    text = action.label,
                    style = JamiTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.9f),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(horizontal = 2.dp)
                        .clearAndSetSemantics { },
                )
            }
        }
        repeat(CALL_ACTION_COLUMNS - actions.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun PermissionWarningBanner(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(Color.Black.copy(alpha = 0.75f))
            .clickable(onClick = onClick)
            .padding(horizontal = JamiTheme.spacing.m, vertical = JamiTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.Yellow,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = text,
            style = JamiTheme.typography.bodySmall,
            color = Color.Yellow,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun MicPermissionBanner(onClick: () -> Unit) {
    PermissionWarningBanner(
        icon = Icons.Default.MicOff,
        text = stringResource(Res.string.call_mic_permission_denied),
        onClick = onClick,
    )
}

@Composable
private fun CamPermissionBanner(onClick: () -> Unit) {
    PermissionWarningBanner(
        icon = Icons.Default.VideocamOff,
        text = stringResource(Res.string.call_cam_permission_denied),
        onClick = onClick,
    )
}

@Composable
private fun HoldOverlay() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(Res.string.call_on_hold),
            style = JamiTheme.typography.headlineMedium,
            color = Color.Yellow.copy(alpha = 0.9f),
        )
    }
}

@Composable
private fun DtmfDialpad(onKey: (Char) -> Unit) {
    val keys = listOf(
        listOf('1', '2', '3'),
        listOf('4', '5', '6'),
        listOf('7', '8', '9'),
        listOf('*', '0', '#'),
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = JamiTheme.spacing.xxl, vertical = JamiTheme.spacing.m),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(Res.string.call_dtmf_dialpad),
            style = JamiTheme.typography.titleMedium,
            color = JamiTheme.colors.onSurface,
        )
        Spacer(Modifier.height(JamiTheme.spacing.m))
        keys.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                row.forEach { key ->
                    IconButton(
                        onClick = { onKey(key) },
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(JamiTheme.colors.surfaceVariant),
                    ) {
                        Text(
                            text = key.toString(),
                            style = JamiTheme.typography.headlineSmall,
                            color = JamiTheme.colors.onSurface,
                        )
                    }
                }
            }
            Spacer(Modifier.height(JamiTheme.spacing.s))
        }
    }
}

/**
 * Chat for the duration of a call: the daemon carries these on the call's own channel, so there
 * is no conversation history to load and nothing persists once the call ends.
 */
@Composable
private fun InCallChatSheet(
    messages: List<InCallMessageUi>,
    onSend: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    // Keep the newest message in view as the conversation grows.
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.m),
    ) {
        Text(
            text = stringResource(Res.string.call_chat_title),
            style = JamiTheme.typography.titleMedium,
            color = JamiTheme.colors.onSurface,
        )
        Spacer(Modifier.height(JamiTheme.spacing.s))

        if (messages.isEmpty()) {
            Text(
                text = stringResource(Res.string.call_chat_empty),
                style = JamiTheme.typography.bodyMedium,
                color = JamiTheme.colors.onSurfaceVariant,
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.heightIn(max = 260.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(JamiTheme.spacing.xs),
            ) {
                items(messages.size) { index ->
                    val message = messages[index]
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (message.isOutgoing) Alignment.End else Alignment.Start,
                    ) {
                        if (!message.isOutgoing && message.author.isNotEmpty()) {
                            Text(
                                text = message.author,
                                style = JamiTheme.typography.labelSmall,
                                color = JamiTheme.colors.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = message.body,
                            style = JamiTheme.typography.bodyMedium,
                            color = JamiTheme.colors.onSurface,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(JamiTheme.spacing.s))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text(stringResource(Res.string.call_chat_hint)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            val sendDesc = stringResource(Res.string.content_desc_send_call_message)
            IconButton(
                onClick = {
                    onSend(draft)
                    draft = ""
                },
                enabled = draft.isNotBlank(),
                modifier = Modifier.semantics { contentDescription = sendDesc },
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
            }
        }
    }
}

@Composable
private fun TransferSheet(
    onTransfer: (String) -> Unit,
    onAttendedTransfer: (String) -> Unit,
    activeCalls: List<CallPickerItem>,
    onDismiss: () -> Unit,
) {
    var destination by remember { mutableStateOf("") }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.m),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(Res.string.call_transfer_title),
            style = JamiTheme.typography.titleMedium,
            color = JamiTheme.colors.onSurface,
        )
        Spacer(Modifier.height(JamiTheme.spacing.m))
        OutlinedTextField(
            value = destination,
            onValueChange = { destination = it },
            label = { Text(stringResource(Res.string.call_transfer_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(JamiTheme.spacing.m))
        Button(
            onClick = { if (destination.isNotBlank()) onTransfer(destination.trim()) },
            enabled = destination.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(Res.string.call_transfer_action))
        }
        if (activeCalls.isNotEmpty()) {
            Spacer(Modifier.height(JamiTheme.spacing.m))
            HorizontalDivider()
            Spacer(Modifier.height(JamiTheme.spacing.s))
            Text(
                text = stringResource(Res.string.call_attended_transfer_header),
                style = JamiTheme.typography.labelMedium,
                color = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            activeCalls.forEach { call ->
                TextButton(
                    onClick = { onAttendedTransfer(call.callId) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = call.peerName,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

// ==================== Reusable components ====================

@Composable
private fun CallControlButton(
    icon: ImageVector,
    contentDescription: String,
    isActive: Boolean,
    onClick: () -> Unit,
    /**
     * 0..1, drawn as a ring around the button. A lambda, not a value: the microphone level
     * arrives about ten times a second, and reading it here means only the draw phase re-runs —
     * taking it as a parameter would recompose this button (and its caller) at that rate.
     */
    level: (() -> Float)? = null,
    enabled: Boolean = true,
) {
    val bg = if (isActive) Color.White.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.12f)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(56.dp)
            .then(
                if (level == null) Modifier else Modifier.drawBehind {
                    // A quiet room still reads a little above zero, so the ring only starts to
                    // show once there is something to show.
                    val l = ((level() - 0.02f) / 0.28f).coerceIn(0f, 1f)
                    if (l > 0f) {
                        val width = 3.dp.toPx()
                        drawCircle(
                            color = Color.White.copy(alpha = 0.25f + 0.55f * l),
                            radius = size.minDimension / 2 - width / 2,
                            style = Stroke(width = width),
                        )
                    }
                }
            )
            .clip(CircleShape)
            .background(bg)
            .semantics { this.contentDescription = contentDescription },
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = Color.White,
            disabledContentColor = Color.White.copy(alpha = 0.38f),
        ),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
    }
}

private fun formatDuration(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hours > 0) {
        "${hours.toString().padStart(2, '0')}:" +
            "${minutes.toString().padStart(2, '0')}:" +
            secs.toString().padStart(2, '0')
    } else {
        "${minutes.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
    }
}
