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
package net.jami.services

import net.jami.model.Call
import net.jami.model.Conversation
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType

// What the iOS and macOS notification services share with IOSNotificationDelegate, which handles
// taps and action buttons on both. The category ids, the userInfo keys (next to the delegate)
// and the action ids must match between the service that posts and the delegate that reads, or
// the buttons silently do nothing.

const val NOTIFICATION_CATEGORY_CALL = "JAMI_CALL"
const val NOTIFICATION_CATEGORY_MESSAGE = "JAMI_MESSAGE"
const val NOTIFICATION_CATEGORY_REQUEST = "JAMI_REQUEST"

/**
 * The title a conversation's notification carries. Safe for groups: `Conversation.contact`
 * throws for a swarm of more than two, which used to make every group message notification
 * throw on iOS.
 */
internal fun conversationTitle(conversation: Conversation): String =
    conversation.profileFlow.value.displayName?.takeIf { it.isNotBlank() }
        ?: conversation.contactOrNull?.let { it.displayName?.takeIf(String::isNotBlank) ?: it.username?.takeIf(String::isNotBlank) }
        ?: conversation.uri.uri

/**
 * Whether an answer given through the system UI (CallKit's answer, the lock-screen banner, the
 * notification action, or a deferred answer to a push placeholder) should send our video.
 *
 * These paths have no "accept video / audio only" choice, and they answered with video off
 * every time: a video call answered from the lock screen went out with our camera muted
 * (R1, 2026-11-18). The native client answers `withVideo: true`, and Android's
 * `JamiConnection.onAnswer` follows the call's video state. So: video when the call offers
 * video, provided the camera is authorised — without that the capture can only fail.
 */
internal fun systemAnswerHasVideo(call: Call?, cameraAuthorized: Boolean): Boolean =
    cameraAuthorized && call?.hasVideo() == true

/** [systemAnswerHasVideo] for [callId], with the camera permission as it stands now. */
internal fun systemAnswerHasVideo(callService: CallService, callId: String): Boolean =
    systemAnswerHasVideo(
        callService.getCall(callId),
        AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo) == AVAuthorizationStatusAuthorized,
    )
