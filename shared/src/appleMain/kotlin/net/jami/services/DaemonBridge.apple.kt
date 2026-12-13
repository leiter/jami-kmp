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
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package net.jami.services

import kotlinx.cinterop.*
import net.jami.bridge.*
import net.jami.model.ConfigKey
import net.jami.model.MediaAttribute
import net.jami.model.SwarmMessage
import net.jami.utils.Log
import platform.Foundation.*
import net.jami.services.expect.HardwareService
import org.koin.mp.KoinPlatformTools
import platform.darwin.NSObject
import platform.AVFoundation.AVSampleBufferDisplayLayer
import platform.CoreVideo.CVImageBufferRef

/**
 * iOS implementation of DaemonBridge using JamiBridge Objective-C++ wrapper via cinterop.
 */
actual class DaemonBridge() : DaemonBridgeApi, IOSVideoFrameBridge {
    private var isInitialized = false
    private var callbacks: DaemonCallbacks? = null
    private val bridge: JamiBridgeWrapper = JamiBridgeWrapper.shared()
    private var delegateImpl: JamiBridgeDelegateImpl? = null

    companion object {
        private const val TAG = "DaemonBridge.iOS"

        /** Capture preset IOSCameraService opens every camera with (AVCaptureSessionPreset1280x720). */
        internal const val CAPTURE_WIDTH = 1280
        internal const val CAPTURE_HEIGHT = 720
        internal const val CAPTURE_RATE = 30

        /** See [acquireNativeWindow]. */
        private const val IOS_WINDOW_HANDLE = 1L
    }

    // ==================== Lifecycle ====================

    override fun init(callbacks: DaemonCallbacks): Boolean {
        this.callbacks = callbacks

        // Create and set delegate
        delegateImpl = JamiBridgeDelegateImpl(callbacks)
        bridge.delegate = delegateImpl

        // Get data path from app support directory
        val paths = NSSearchPathForDirectoriesInDomains(
            NSApplicationSupportDirectory,
            NSUserDomainMask,
            true
        )
        @Suppress("UNCHECKED_CAST")
        val pathsList = paths as? List<String> ?: return false
        val appSupportPath = pathsList.firstOrNull() ?: return false
        val dataPath = "$appSupportPath/jami"

        // Create directory if needed
        val fileManager = NSFileManager.defaultManager
        if (!fileManager.fileExistsAtPath(dataPath)) {
            fileManager.createDirectoryAtPath(
                dataPath,
                withIntermediateDirectories = true,
                attributes = null,
                error = null
            )
        }

        bridge.initDaemonWithDataPath(dataPath)
        isInitialized = true
        Log.i(TAG, "DaemonBridge initialized with path: $dataPath")
        return true
    }

    override fun start(): Boolean {
        if (!isInitialized) return false
        bridge.startDaemon()
        Log.i(TAG, "Daemon started")
        return true
    }

    override fun stop() {
        bridge.stopDaemon()
        isInitialized = false
        Log.i(TAG, "Daemon stopped")
    }

    override fun isRunning(): Boolean = bridge.isDaemonRunning()

    override fun connectivityChanged() {
        if (!isInitialized) return
        Log.d(TAG, "connectivityChanged() -> daemon")
        bridge.connectivityChanged()
    }

    // ==================== Account Operations ====================

    override fun addAccount(details: Map<String, String>): String {
        // The caller's details reach the daemon unchanged, as on Android. The old path rebuilt a
        // fresh RING map from the display name and password alone, dropping Account.archivePath
        // (archive import) and Account.archiveURL = "jami-auth" (device linking) — each such
        // import silently created a brand-new identity instead.
        // UPnP stays off on iOS, as the old wrapper path always set it and as jami-client-ios
        // defaults it: on the simulator every IGD search restarted the DHT, and the account
        // flapped REGISTERED/UNREGISTERED often enough that an invitation never arrived
        // (two-simulator run, 2026-11-18). The shared default (on) suits Android.
        val iosDetails = if (details.containsKey(ConfigKey.ACCOUNT_UPNP_ENABLE.key)) {
            details + (ConfigKey.ACCOUNT_UPNP_ENABLE.key to "false")
        } else details
        return bridge.addAccount(iosDetails.toNSDictionary()) ?: ""
    }

    override fun removeAccount(accountId: String) {
        bridge.deleteAccount(accountId)
    }

    override fun getAccountDetails(accountId: String): Map<String, String> {
        return bridge.getAccountDetails(accountId)?.toKotlinMap() ?: emptyMap()
    }

    override fun setAccountDetails(accountId: String, details: Map<String, String>) {
        bridge.setAccountDetails(accountId, details = details.toNSDictionary())
    }

    override fun getAccountList(): List<String> {
        return bridge.getAccountIds()?.toKotlinList() ?: emptyList()
    }

    override fun setAccountActive(accountId: String, active: Boolean) {
        bridge.setAccountActive(accountId, active = active)
    }

    /**
     * iOS only: (de)activates an account and, with [shutdownConnections], closes every peer
     * connection too — what jami-client-ios does when the app leaves the foreground, since a
     * suspended app's sockets die anyway and the daemon repairs its conversations only on
     * reactivation (`conversation.cpp`, "A mobile client reaches that state…").
     */
    fun setAccountActive(accountId: String, active: Boolean, shutdownConnections: Boolean) {
        bridge.setAccountActive(accountId, active = active, shutdownConnections = shutdownConnections)
    }

    override fun getAccountTemplate(accountType: String): Map<String, String> =
        bridge.getAccountTemplate(accountType)?.toKotlinMap() ?: emptyMap()

    override fun getVolatileAccountDetails(accountId: String): Map<String, String> {
        return bridge.getVolatileAccountDetails(accountId)?.toKotlinMap() ?: emptyMap()
    }

    override fun sendRegister(accountId: String, enable: Boolean) {
        // libjami::sendRegister persists Account.enable; setAccountActive does not.
        bridge.sendRegister(accountId, enable = enable)
    }

    override fun setAccountsOrder(order: String) {
        bridge.setAccountsOrder(order)
    }

    override fun changeAccountPassword(accountId: String, oldPassword: String, newPassword: String): Boolean =
        bridge.changeAccountPassword(accountId, oldPassword = oldPassword, newPassword = newPassword)

    override fun exportToFile(accountId: String, path: String, scheme: String, password: String): Boolean {
        // The scheme ("password") must reach the daemon: without it a password-protected archive
        // is never decrypted and the export fails.
        return bridge.exportAccount(accountId, toDestinationPath = path, scheme = scheme, withPassword = password)
    }

    // ==================== Credentials ====================

    override fun getCredentials(accountId: String): List<Map<String, String>> =
        bridge.getCredentials(accountId)?.toKotlinListOfMaps() ?: emptyList()

    override fun setCredentials(accountId: String, credentials: List<Map<String, String>>) {
        bridge.setCredentials(accountId, credentials = credentials.toNSArrayOfDictionaries())
    }

    // ==================== Device Management ====================

    override fun getKnownRingDevices(accountId: String): Map<String, String> =
        bridge.getKnownRingDevices(accountId)?.toKotlinMap() ?: emptyMap()

    override fun revokeDevice(accountId: String, deviceId: String, scheme: String, password: String) {
        bridge.revokeDevice(accountId, deviceId = deviceId, scheme = scheme, password = password)
    }

    override fun addDevice(accountId: String, uri: String): Long =
        bridge.addDevice(accountId, uri = uri).toLong()

    override fun confirmAddDevice(accountId: String, opId: Long): Boolean =
        bridge.confirmAddDevice(accountId, opId = opId.toUInt())

    override fun cancelAddDevice(accountId: String, opId: Long): Boolean =
        bridge.cancelAddDevice(accountId, opId = opId.toUInt())

    override fun provideAccountAuthentication(accountId: String, password: String, scheme: String): Boolean =
        bridge.provideAccountAuthentication(accountId, password = password, scheme = scheme)

    override fun setDeviceName(accountId: String, deviceName: String) {
        // setDeviceName is not a direct libjami API; it's updated via setAccountDetails
        val details = bridge.getAccountDetails(accountId)?.toKotlinMap()?.toMutableMap() ?: return
        details["Account.deviceName"] = deviceName
        bridge.setAccountDetails(accountId, details = details.toNSDictionary())
    }

    // ==================== Profile ====================

    override fun updateProfile(accountId: String, displayName: String, avatar: String, fileType: String, botOwner: String, flag: Int) {
        // The path-only wrapper method forced flag 0, so base64 avatars (flag 1) were treated as a
        // missing file and the daemon *removed* the photo, and clears (flag 2) were ignored. Use
        // the full passthrough when the linked libJamiBridge has it; the committed prebuilt .a
        // may predate it (rebuild with build-jamibridge.sh), hence the runtime check instead of
        // crashing with an unrecognized selector.
        if (bridge.respondsToSelector(NSSelectorFromString("updateProfile:displayName:avatar:fileType:flag:"))) {
            bridge.updateProfile(accountId, displayName = displayName, avatar = avatar, fileType = fileType, flag = flag)
        } else {
            Log.w(TAG, "updateProfile: libJamiBridge predates the flag passthrough — avatar changes " +
                "may not reach contacts until it is rebuilt")
            bridge.updateProfile(accountId, displayName = displayName, avatarPath = avatar.takeIf { it.isNotEmpty() })
        }
    }

    // ==================== Call Operations ====================

    override fun placeCall(accountId: String, uri: String, mediaList: List<MediaAttribute>): String {
        val hasVideo = mediaList.any { it.mediaType.name == "VIDEO" && it.enabled }
        return bridge.placeCall(accountId, uri = uri, withVideo = hasVideo) ?: ""
    }

    override fun accept(accountId: String, callId: String, mediaList: List<MediaAttribute>) {
        val hasVideo = mediaList.any { it.mediaType.name == "VIDEO" && it.enabled }
        bridge.acceptCall(accountId, callId = callId, withVideo = hasVideo)
    }

    override fun refuse(accountId: String, callId: String) {
        bridge.refuseCall(accountId, callId = callId)
    }

    override fun hangUp(accountId: String, callId: String) {
        bridge.hangUp(accountId, callId = callId)
    }

    override fun hold(accountId: String, callId: String) {
        bridge.holdCall(accountId, callId = callId)
    }

    override fun unhold(accountId: String, callId: String) {
        bridge.unholdCall(accountId, callId = callId)
    }

    override fun resume(accountId: String, callId: String): Boolean {
        bridge.unholdCall(accountId, callId = callId)
        return true
    }

    override fun muteLocalMedia(accountId: String, callId: String, mediaType: String, mute: Boolean) {
        if (mediaType == "MEDIA_TYPE_AUDIO") {
            bridge.muteAudio(accountId, callId = callId, muted = mute)
        } else if (mediaType == "MEDIA_TYPE_VIDEO") {
            bridge.muteVideo(accountId, callId = callId, muted = mute)
        }
    }

    override fun playDtmf(key: String) { bridge.playDtmf(key) }
    override fun muteRingtone(mute: Boolean) { bridge.muteRingtone(mute) }
    override fun setAudioMeterState(id: String, enabled: Boolean) {
        if (!isInitialized) return
        bridge.setAudioMeterState(id, state = enabled)
    }

    override fun muteCapture(mute: Boolean) { bridge.muteCapture(mute) }
    override fun isCaptureMuted(): Boolean = bridge.isCaptureMuted()
    override fun restartAudioLayer() { Log.d(TAG, "restartAudioLayer") }
    override fun setNoiseSuppression(enabled: Boolean) { bridge.setNoiseSuppression(enabled) }
    override fun setEchoCancellation(enabled: Boolean) { bridge.setEchoCancellation(enabled) }
    override fun sendCallTextMessage(
        accountId: String,
        callId: String,
        messages: Map<String, String>,
        from: String,
        isMixed: Boolean
    ) {
        bridge.sendTextMessage(
            accountId,
            callId = callId,
            messages = messages.toNSDictionary(),
            from = from,
            isMixed = isMixed
        )
    }

    override fun getNoiseSuppressState(): String = bridge.noiseSuppressState() ?: ""
    override fun setAgcState(enabled: Boolean) { bridge.setAgcState(enabled) }

    // Peer services and tunnels are not reachable from the Apple targets: the cinterop header
    // set has no networkservice_interface.h, so JamiBridgeWrapper cannot call libjami's
    // addExposedService/queryPeerServices/openServiceTunnel family. Adding that header (and
    // wrapper methods for it) is the prerequisite — see the Phase 2 note in
    // doc/mini-plans/daemon-api-surface-audit.md.
    override fun addExposedService(accountId: String, details: Map<String, String>): String {
        Log.w(TAG, "addExposedService: no networkservice interface in the Apple bridge")
        return ""
    }
    override fun updateExposedService(accountId: String, details: Map<String, String>): Boolean = false
    override fun removeExposedService(accountId: String, serviceId: String): Boolean = false
    override fun getExposedServices(accountId: String): List<Map<String, String>> = emptyList()
    override fun queryPeerServices(accountId: String, peerUri: String): Long {
        Log.w(TAG, "queryPeerServices: no networkservice interface in the Apple bridge")
        return 0L
    }
    override fun openServiceTunnel(
        accountId: String,
        peerUri: String,
        deviceId: String,
        serviceId: String,
        serviceName: String,
        localPort: Int
    ): String {
        Log.w(TAG, "openServiceTunnel: no networkservice interface in the Apple bridge")
        return ""
    }
    override fun closeServiceTunnel(accountId: String, tunnelId: String): Boolean = false
    override fun getActiveTunnels(accountId: String): List<Map<String, String>> = emptyList()
    override fun transfer(accountId: String, callId: String, to: String): Boolean =
        bridge.transfer(accountId, callId = callId, to = to)
    override fun attendedTransfer(accountId: String, transferId: String, targetId: String): Boolean =
        bridge.attendedTransfer(accountId, callId = transferId, targetId = targetId)
    override fun getCallDetails(accountId: String, callId: String): Map<String, String> =
        bridge.getCallDetails(accountId, callId = callId)?.toKotlinMap() ?: emptyMap()
    override fun toggleRecording(accountId: String, callId: String): Boolean =
        bridge.toggleRecording(accountId, callId = callId)
    override fun getIsRecording(accountId: String, callId: String): Boolean =
        bridge.isRecording(accountId, callId = callId)

    // ==================== Conference Operations ====================
    override fun holdConference(accountId: String, confId: String): Boolean {
        return bridge.holdConference(accountId, conferenceId = confId)
    }

    override fun unholdConference(accountId: String, confId: String): Boolean {
        return bridge.unholdConference(accountId, conferenceId = confId)
    }

    override fun resumeConference(accountId: String, confId: String): Boolean {
        return bridge.resumeConference(accountId, conferenceId = confId)
    }

    override fun getRecordPath(): String = bridge.recordPath() ?: ""

    override fun setRecordPath(path: String) {
        bridge.setRecordPathValue(path)
    }

    override fun getHistoryLimit(): Int = bridge.historyLimit()

    override fun setHistoryLimit(days: Int) {
        bridge.setHistoryLimitDays(days)
    }

    override fun getRingingTimeout(): Int = bridge.ringingTimeout()

    override fun setRingingTimeout(seconds: Int) {
        bridge.setRingingTimeoutSeconds(seconds)
    }

    override fun monitor(continuous: Boolean) {
        bridge.monitorDaemon(continuous)
    }

    override fun getConnectionList(accountId: String, conversationId: String): List<Map<String, String>> =
        bridge.connectionList(accountId, conversationId = conversationId)?.toKotlinMapList() ?: emptyList()

    override fun setActiveParticipant(accountId: String, confId: String, callId: String) {
        bridge.setActiveParticipant(accountId, conferenceId = confId, callId = callId)
    }

    // libjami exposes no per-participant video mute to clients (Conference::muteStream is
    // audio-only), so these stay no-ops on every platform.
    override fun disableParticipantVideo(accountId: String, confId: String, participantId: String) {}
    override fun enableParticipantVideo(accountId: String, confId: String, participantId: String) {}

    override fun setConferenceLayout(accountId: String, confId: String, layout: Int) {
        val jbLayout = when (layout) {
            1    -> JBConferenceLayout.JBConferenceLayoutOneBig
            2    -> JBConferenceLayout.JBConferenceLayoutOneBigSmall
            else -> JBConferenceLayout.JBConferenceLayoutGrid
        }
        bridge.setConferenceLayout(accountId, conferenceId = confId, layout = jbLayout)
    }

    override fun hangUpConference(accountId: String, confId: String): Boolean {
        bridge.hangUpConference(accountId, conferenceId = confId)
        return true
    }
    override fun joinParticipant(accountId: String, selCallId: String, account2Id: String, dragCallId: String): Boolean {
        bridge.joinParticipant(accountId, callId = selCallId, accountId2 = account2Id, callId2 = dragCallId)
        return true
    }
    override fun createConfFromParticipantList(accountId: String, participants: List<String>) {
        if (!isInitialized) return
        bridge.createConfFromParticipantList(accountId, participants = participants)
    }

    override fun addParticipant(accountId: String, callId: String, account2Id: String, confId: String): Boolean {
        bridge.addParticipantToConference(accountId, callId = callId, conferenceAccountId = account2Id, conferenceId = confId)
        return true
    }
    override fun addMainParticipant(accountId: String, confId: String): Boolean =
        bridge.addMainParticipant(accountId, conferenceId = confId)
    override fun detachParticipant(accountId: String, callId: String): Boolean =
        bridge.detachParticipant(accountId, callId = callId)
    override fun getParticipantList(accountId: String, confId: String): List<String> =
        bridge.getConferenceParticipants(accountId, conferenceId = confId)?.toKotlinList() ?: emptyList()
    override fun getConferenceDetails(accountId: String, confId: String): Map<String, String> =
        bridge.getConferenceDetails(accountId, conferenceId = confId)?.toKotlinMap() ?: emptyMap()

    override fun muteParticipantAudio(accountId: String, confId: String, participantId: String) {
        bridge.muteConferenceParticipant(accountId, conferenceId = confId, participantUri = participantId, muted = true)
    }

    override fun unmuteParticipantAudio(accountId: String, confId: String, participantId: String) {
        bridge.muteConferenceParticipant(accountId, conferenceId = confId, participantUri = participantId, muted = false)
    }

    override fun muteAllParticipants(accountId: String, confId: String) {
        bridge.setConferenceLayout(accountId, conferenceId = confId, layout = JBConferenceLayout.JBConferenceLayoutGrid)
    }

    override fun setConferenceLocked(accountId: String, confId: String, locked: Boolean) {
        bridge.setConferenceLayout(accountId, conferenceId = confId, layout = if (locked) JBConferenceLayout.JBConferenceLayoutOneBigSmall else JBConferenceLayout.JBConferenceLayoutGrid)
    }

    override fun muteStream(accountId: String, confId: String, peerUri: String, deviceId: String, streamId: String, state: Boolean) {
        bridge.muteParticipantStream(accountId, conferenceId = confId, participantUri = peerUri, deviceId = deviceId, streamId = streamId, muted = state)
    }

    override fun setActiveStream(accountId: String, confId: String, peerUri: String, deviceId: String, streamId: String, state: Boolean) {
        bridge.setActiveParticipantStream(accountId, conferenceId = confId, participantUri = peerUri, deviceId = deviceId, streamId = streamId, active = state)
    }

    override fun hangupParticipant(accountId: String, confId: String, peerUri: String, deviceId: String) {
        bridge.hangUpConferenceParticipant(accountId, conferenceId = confId, participantUri = peerUri, deviceId = deviceId)
    }

    override fun raiseHand(accountId: String, confId: String, peerUri: String, deviceId: String, state: Boolean) {
        bridge.raiseParticipantHand(accountId, conferenceId = confId, participantUri = peerUri, deviceId = deviceId, raised = state)
    }

    override fun setModerator(accountId: String, confId: String, peerUri: String, state: Boolean) {
        bridge.setParticipantModerator(accountId, conferenceId = confId, participantUri = peerUri, moderator = state)
    }

    // ==================== Extensions ====================
    // iOS only: its daemon is built with plugin support and the app bundles the extensions
    // (doc/plan_plugin_system.md, "iOS"). The macOS daemon has none, and an older wrapper
    // archive lacks these methods, so both are checked rather than assumed.

    @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
    override val supportsExtensions: Boolean by lazy {
        kotlin.native.Platform.osFamily == kotlin.native.OsFamily.IOS &&
            bridge.respondsToSelector(platform.objc.sel_registerName("getPluginsEnabled"))
    }

    override fun getPluginsEnabled(): Boolean = supportsExtensions && bridge.getPluginsEnabled()
    override fun setPluginsEnabled(enabled: Boolean) {
        if (supportsExtensions) bridge.setPluginsEnabled(enabled)
    }
    override fun getInstalledPlugins(): List<String> =
        if (supportsExtensions) bridge.getInstalledPlugins().toKotlinList() else emptyList()
    override fun getLoadedPlugins(): List<String> =
        if (supportsExtensions) bridge.getLoadedPlugins().toKotlinList() else emptyList()
    override fun loadPlugin(path: String): Boolean = supportsExtensions && bridge.loadPlugin(path)
    override fun unloadPlugin(path: String): Boolean = supportsExtensions && bridge.unloadPlugin(path)
    override fun getPluginDetails(path: String): Map<String, String> =
        if (supportsExtensions) bridge.getPluginDetails(path).toKotlinMap() else emptyMap()
    override fun getPluginPreferences(path: String, accountId: String): List<Map<String, String>> =
        if (supportsExtensions) bridge.getPluginPreferences(path, accountId = accountId).toKotlinMapList() else emptyList()
    override fun getPluginPreferencesValues(path: String, accountId: String): Map<String, String> =
        if (supportsExtensions) bridge.getPluginPreferencesValues(path, accountId = accountId).toKotlinMap() else emptyMap()
    override fun setPluginPreference(path: String, accountId: String, key: String, value: String): Boolean =
        supportsExtensions && bridge.setPluginPreference(path, accountId = accountId, key = key, value = value)
    override fun resetPluginPreferencesValues(path: String, accountId: String): Boolean =
        supportsExtensions && bridge.resetPluginPreferencesValues(path, accountId = accountId)
    override fun installPlugin(jplPath: String, force: Boolean): Int =
        if (supportsExtensions) bridge.installPlugin(jplPath, force = force) else -1
    override fun uninstallPlugin(path: String): Int =
        if (supportsExtensions) bridge.uninstallPlugin(path) else -1
    override fun getChatHandlers(): List<String> =
        if (supportsExtensions) bridge.getChatHandlers().toKotlinList() else emptyList()
    override fun getChatHandlerDetails(handlerId: String): Map<String, String> =
        if (supportsExtensions) bridge.getChatHandlerDetails(handlerId).toKotlinMap() else emptyMap()
    override fun getChatHandlerStatus(accountId: String, peerId: String): List<String> =
        if (supportsExtensions) bridge.getChatHandlerStatus(accountId, peerId = peerId).toKotlinList() else emptyList()
    override fun toggleChatHandler(handlerId: String, accountId: String, peerId: String, enabled: Boolean) {
        if (supportsExtensions) bridge.toggleChatHandler(handlerId, accountId = accountId, peerId = peerId, enabled = enabled)
    }

    // ==================== Conversation Operations ====================

    override fun getConversations(accountId: String): List<String> {
        return bridge.getConversations(accountId)?.toKotlinList() ?: emptyList()
    }

    override fun startConversation(accountId: String): String {
        return bridge.startConversation(accountId) ?: ""
    }

    override fun sendMessage(
        accountId: String,
        conversationId: String,
        message: String,
        replyTo: String,
        flag: Int
    ) {
        // flag must reach the daemon: 1 = edit and 2 = reaction of `replyTo`. Dropped, an edit
        // or a reaction went out as a plain reply quoting the original.
        bridge.sendMessage(accountId, conversationId = conversationId, message = message, replyTo = replyTo.takeIf { it.isNotEmpty() }, flag = flag)
    }

    override fun loadConversation(
        accountId: String,
        conversationId: String,
        fromMessage: String,
        size: Int
    ) {
        bridge.loadConversationMessages(accountId, conversationId = conversationId, fromMessage = fromMessage, count = size)
    }

    override fun getConversationMembers(accountId: String, conversationId: String): List<Map<String, String>> {
        // The daemon's maps unchanged, as on Android: role as "admin"/"member"/"invited"/
        // "banned"/"left" (MemberRole.fromString), plus "lastDisplayed". The JBConversationMember
        // path turned the role into an enum name that matched nothing, so every role was UNKNOWN.
        return bridge.getConversationMemberMaps(accountId, conversationId = conversationId).toKotlinMapList()
    }

    override fun getConversationInfo(accountId: String, conversationId: String): Map<String, String> {
        return bridge.getConversationInfo(accountId, conversationId = conversationId)?.toKotlinMap() ?: emptyMap()
    }

    override fun removeConversation(accountId: String, conversationId: String) {
        bridge.removeConversation(accountId, conversationId = conversationId)
    }

    override fun addConversationMember(accountId: String, conversationId: String, uri: String) {
        bridge.addConversationMember(accountId, conversationId = conversationId, contactUri = uri)
    }

    override fun removeConversationMember(accountId: String, conversationId: String, uri: String) {
        bridge.removeConversationMember(accountId, conversationId = conversationId, contactUri = uri)
    }

    override fun updateConversationInfo(accountId: String, conversationId: String, info: Map<String, String>) {
        bridge.updateConversationInfo(accountId, conversationId = conversationId, info = info.toNSDictionary())
    }

    override fun getConversationPermissions(accountId: String, conversationId: String): List<String>? =
        bridge.getConversationPermissions(accountId, conversationId = conversationId).filterIsInstance<String>()

    // ---- Collaborative documents ----

    override fun createCollaborativeDocument(accountId: String, conversationId: String, name: String, mimeType: String): String =
        bridge.createCollaborativeDocument(accountId, conversationId = conversationId, name = name, mimeType = mimeType)

    override fun openCollaborativeDocument(accountId: String, conversationId: String, documentId: String): ByteArray =
        bridge.openCollaborativeDocument(accountId, conversationId = conversationId, documentId = documentId).toByteArray()

    override fun closeCollaborativeDocument(accountId: String, conversationId: String, documentId: String) {
        bridge.closeCollaborativeDocument(accountId, conversationId = conversationId, documentId = documentId)
    }

    override fun removeCollaborativeDocument(accountId: String, conversationId: String, documentId: String): Boolean =
        bridge.removeCollaborativeDocument(accountId, conversationId = conversationId, documentId = documentId)

    override fun removeCollaborativeDocumentLocally(accountId: String, conversationId: String, documentId: String): Boolean =
        bridge.removeCollaborativeDocumentLocally(accountId, conversationId = conversationId, documentId = documentId)

    override fun applyCollaborativeUpdate(accountId: String, conversationId: String, documentId: String, update: ByteArray) {
        bridge.applyCollaborativeUpdate(accountId, conversationId = conversationId, documentId = documentId, update = update.toNSData())
    }

    override fun collaborativeDocumentState(accountId: String, conversationId: String, documentId: String): ByteArray =
        bridge.collaborativeDocumentState(accountId, conversationId = conversationId, documentId = documentId).toByteArray()

    override fun setCollaborativeAwareness(accountId: String, conversationId: String, documentId: String, state: String) {
        bridge.setCollaborativeAwareness(accountId, conversationId = conversationId, documentId = documentId, state = state)
    }

    override fun setCollaborativeDocumentName(accountId: String, conversationId: String, documentId: String, name: String) {
        bridge.setCollaborativeDocumentName(accountId, conversationId = conversationId, documentId = documentId, name = name)
    }

    override fun collaborativeDocumentName(accountId: String, conversationId: String, documentId: String): String =
        bridge.collaborativeDocumentName(accountId, conversationId = conversationId, documentId = documentId)

    override fun getCollaborativeDocuments(accountId: String, conversationId: String): List<Map<String, String>> =
        bridge.getCollaborativeDocuments(accountId, conversationId = conversationId).toKotlinMapList()

    override fun getCollaborativeDocumentHistory(accountId: String, conversationId: String, documentId: String, max: Int): List<Map<String, String>> =
        bridge.getCollaborativeDocumentHistory(accountId, conversationId = conversationId, documentId = documentId, max = max.coerceAtLeast(0).toUInt())
            .toKotlinMapList()

    override fun collaborativeDocumentStateAt(accountId: String, conversationId: String, documentId: String, commitId: String): ByteArray =
        bridge.collaborativeDocumentStateAt(accountId, conversationId = conversationId, documentId = documentId, commitId = commitId).toByteArray()

    override fun addCollaborativeAttachment(accountId: String, conversationId: String, documentId: String, data: ByteArray): String =
        bridge.addCollaborativeAttachment(accountId, conversationId = conversationId, documentId = documentId, data = data.toNSData())

    override fun collaborativeAttachment(accountId: String, conversationId: String, documentId: String, attachmentId: String): ByteArray =
        bridge.collaborativeAttachment(accountId, conversationId = conversationId, documentId = documentId, attachmentId = attachmentId).toByteArray()

    override fun getConversationPreferences(accountId: String, conversationId: String): Map<String, String> =
        bridge.getConversationPreferences(accountId, conversationId = conversationId)?.toKotlinMap() ?: emptyMap()

    override fun setConversationPreferences(accountId: String, conversationId: String, prefs: Map<String, String>) {
        bridge.setConversationPreferences(accountId, conversationId = conversationId, prefs = prefs.toNSDictionary())
    }

    override fun setMessageDisplayed(accountId: String, conversationUri: String, messageId: String, status: Int) {
        bridge.setMessageDisplayed(accountId, conversationId = conversationUri, messageId = messageId)
    }

    override fun getActiveCalls(accountId: String, conversationId: String): List<Map<String, String>> =
        // Not the wrapper's getActiveCalls:, which is libjami::getCallList under another name.
        bridge.getConversationActiveCalls(accountId, conversationId = conversationId).toKotlinListOfMaps()

    // The wrapper's getActiveCalls: *is* libjami::getCallList (see the header).
    override fun getCallList(accountId: String): List<String> =
        bridge.getActiveCalls(accountId)?.toKotlinList() ?: emptyList()

    // The wrapper does not export libjami::getConferenceList, and adding it means rebuilding the
    // committed .a for a diagnostic. Each call's details name its conference (CONF_ID), which
    // gives the same list for every conference that still has a call in it.
    override fun getConferenceList(accountId: String): List<String> =
        getCallList(accountId)
            .mapNotNull { getCallDetails(accountId, it)[net.jami.model.Call.KEY_CONF_ID]?.takeIf { id -> id.isNotEmpty() } }
            .distinct()

    override fun getConferenceInfos(accountId: String, confId: String): List<Map<String, String>> =
        bridge.getConferenceInfos(accountId, conferenceId = confId).toKotlinListOfMaps()

    // ==================== Conversation Requests ====================

    override fun getConversationRequests(accountId: String): List<Map<String, String>> {
        val requests = bridge.getConversationRequests(accountId) ?: return emptyList()
        @Suppress("UNCHECKED_CAST")
        val requestList = requests as? List<Any> ?: return emptyList()
        return requestList.mapNotNull { request ->
            val jbRequest = request as? JBConversationRequest ?: return@mapNotNull null
            mapOf(
                "conversationId" to (jbRequest.conversationId ?: ""),
                "from" to (jbRequest.from ?: ""),
                "received" to jbRequest.received.toString()
            )
        }
    }

    override fun acceptConversationRequest(accountId: String, conversationId: String) {
        bridge.acceptConversationRequest(accountId, conversationId = conversationId)
    }

    override fun declineConversationRequest(accountId: String, conversationId: String) {
        bridge.declineConversationRequest(accountId, conversationId = conversationId)
    }

    // ==================== Trust Requests ====================

    override fun getTrustRequests(accountId: String): List<Map<String, String>> {
        val requests = bridge.getTrustRequests(accountId) ?: return emptyList()
        @Suppress("UNCHECKED_CAST")
        val requestList = requests as? List<Any> ?: return emptyList()
        return requestList.mapNotNull { request ->
            val jbRequest = request as? JBTrustRequest ?: return@mapNotNull null
            mapOf(
                "from" to (jbRequest.from ?: ""),
                "conversationId" to (jbRequest.conversationId ?: ""),
                "received" to jbRequest.received.toString()
            )
        }
    }

    override fun acceptTrustRequest(accountId: String, uri: String) {
        bridge.acceptTrustRequest(accountId, uri = uri)
    }

    override fun discardTrustRequest(accountId: String, uri: String) {
        bridge.discardTrustRequest(accountId, uri = uri)
    }

    override fun sendTrustRequest(accountId: String, uri: String, payload: ByteArray) {
        // This used to call addContact, which only records the peer locally: no invitation
        // ever left the phone.
        val data = if (payload.isEmpty()) NSData() else payload.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = payload.size.toULong())
        }
        bridge.sendTrustRequest(accountId, uri = uri, payload = data)
    }

    // ==================== Contact Operations ====================

    override fun addContact(accountId: String, uri: String) {
        bridge.addContact(accountId, uri = uri)
    }

    override fun removeContact(accountId: String, uri: String, ban: Boolean) {
        bridge.removeContact(accountId, uri = uri, ban = ban)
    }

    override fun getContacts(accountId: String): List<Map<String, String>> {
        val contacts = bridge.getContacts(accountId) ?: return emptyList()
        @Suppress("UNCHECKED_CAST")
        val contactList = contacts as? List<Any> ?: return emptyList()
        return contactList.mapNotNull { contact ->
            val jbContact = contact as? JBContact ?: return@mapNotNull null
            mapOf(
                "uri" to (jbContact.uri ?: ""),
                "displayName" to (jbContact.displayName ?: ""),
                "confirmed" to jbContact.isConfirmed.toString(),
                "banned" to jbContact.isBanned.toString()
            )
        }
    }

    override fun getContactDetails(accountId: String, uri: String): Map<String, String> {
        return bridge.getContactDetails(accountId, uri = uri)?.toKotlinMap() ?: emptyMap()
    }

    override fun subscribeBuddy(accountId: String, uri: String, subscribe: Boolean) {
        bridge.subscribeBuddy(accountId, uri = uri, flag = subscribe)
    }

    override fun publishPresence(accountId: String, status: Boolean, note: String) {
        if (!isInitialized) return
        Log.d(TAG, "publishPresence: accountId='$accountId' status=$status note='$note'")
        bridge.publishPresence(accountId, status = status, note = note)
    }

    override fun countInteractions(
        accountId: String,
        conversationId: String,
        toId: String,
        fromId: String,
        authorUri: String,
    ): Int = bridge.countInteractions(
        accountId,
        conversationId = conversationId,
        toId = toId,
        fromId = fromId,
        authorUri = authorUri,
    ).toInt()

    override fun clearCache(accountId: String, conversationId: String) {
        bridge.clearCache(accountId, conversationId = conversationId)
    }

    // ==================== Certificate Management ====================

    override fun getPinnedCertificates(accountId: String): List<String> =
        bridge.getPinnedCertificates(accountId).toKotlinList()

    override fun getCertificatesByStatus(accountId: String, status: String): List<String> =
        bridge.getCertificatesByStatus(accountId, status = status).toKotlinList()

    override fun getCertificateDetails(accountId: String, certId: String): Map<String, String> =
        bridge.getCertificateDetails(accountId, certId = certId).toKotlinMap()

    override fun validateCertificate(accountId: String, certId: String): Map<String, String> =
        bridge.validateCertificate(accountId, certId = certId).toKotlinMap()

    override fun pinCertificate(accountId: String, certificate: ByteArray, local: Boolean): List<String> {
        val data = certificate.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = certificate.size.toULong())
        }
        return bridge.pinCertificate(accountId, certificate = data, local = local).toKotlinList()
    }

    override fun pinCertificatePath(accountId: String, path: String) {
        bridge.pinCertificatePath(accountId, path = path)
    }

    override fun unpinCertificate(accountId: String, certId: String): Boolean =
        bridge.unpinCertificate(accountId, certId = certId)

    override fun unpinCertificatePath(accountId: String, path: String): Int =
        bridge.unpinCertificatePath(accountId, path = path).toInt()

    override fun setCertificateStatus(accountId: String, certId: String, status: String): Boolean =
        bridge.setCertificateStatus(accountId, certId = certId, status = status)

    // ==================== Name Lookup ====================

    override fun lookupName(accountId: String, nameServiceUrl: String, name: String): Boolean {
        // The wrapper returns nil and the answer comes through RegisteredNameFound; report the
        // request as issued, as Android's libjami bool does, rather than as a failure.
        bridge.lookupName(accountId, name = name)
        return true
    }

    override fun lookupAddress(accountId: String, nameServiceUrl: String, address: String): Boolean {
        bridge.lookupAddress(accountId, address = address)
        return true
    }

    override fun registerName(accountId: String, name: String, scheme: String, password: String): Boolean {
        return bridge.registerName(accountId, name = name, scheme = scheme, password = password)
    }

    override fun searchUser(accountId: String, query: String): Boolean =
        bridge.searchUser(accountId, query = query)

    // ==================== Messaging ====================

    override fun sendTextMessage(accountId: String, callIdOrUri: String, message: String) {
        bridge.sendTextMessage(accountId, callId = callIdOrUri,
            messages = mapOf("text/plain" to message).toNSDictionary(),
            from = "", isMixed = false)
    }

    override fun setIsComposing(accountId: String, uri: String, isComposing: Boolean) {
        bridge.setIsComposing(accountId, conversationId = uri, isComposing = isComposing)
    }

    override fun sendAccountTextMessage(accountId: String, conversationId: String, messages: Map<String, String>, flag: Int) {
        bridge.sendAccountTextMessage(accountId, conversationId = conversationId, messages = messages.toNSDictionary(), flag = flag)
    }

    // ==================== File Transfer ====================

    override fun sendFile(
        accountId: String,
        conversationId: String,
        filePath: String,
        displayName: String,
        parent: String
    ) {
        bridge.sendFile(
            accountId,
            conversationId = conversationId,
            filePath = filePath,
            displayName = displayName,
            parent = parent
        )
    }

    override fun downloadFile(
        accountId: String,
        conversationId: String,
        interactionId: String,
        fileId: String,
        path: String
    ) {
        bridge.acceptFileTransfer(accountId, conversationId = conversationId, interactionId = interactionId, fileId = fileId, destinationPath = path)
    }

    override fun cancelDataTransfer(accountId: String, conversationId: String, fileId: String) {
        bridge.cancelFileTransfer(accountId, conversationId = conversationId, fileId = fileId)
    }

    override fun fileTransferInfo(accountId: String, conversationId: String, fileId: String): FileTransferInfo? {
        val info = bridge.getFileTransferInfo(accountId, conversationId = conversationId, fileId = fileId) ?: return null
        return FileTransferInfo(
            path = info.path ?: "",
            totalSize = info.totalSize,
            bytesProgress = info.progress
        )
    }

    // ==================== Search & History ====================

    override fun searchConversation(accountId: String, conversationId: String, author: String, lastId: String, query: String, type: String, after: Long, before: Long, maxResult: Long, flag: Int): Long =
        bridge.searchConversation(accountId, conversationId = conversationId, author = author,
            lastId = lastId, regexSearch = query, type = type, after = after, before = before,
            maxResult = maxResult.toUInt(), flag = flag).toLong()

    override fun loadSwarmUntil(accountId: String, conversationId: String, fromMessage: String, toMessage: String): Long =
        bridge.loadSwarmUntil(accountId, conversationId = conversationId,
            fromMessage = fromMessage, toMessage = toMessage).toLong()

    // ==================== Codec Operations ====================

    override fun getCodecList(): List<Long> =
        bridge.getCodecList()?.toKotlinLongList() ?: emptyList()

    override fun getActiveCodecList(accountId: String): List<Long> =
        bridge.getActiveCodecList(accountId)?.toKotlinLongList() ?: emptyList()

    override fun setActiveCodecList(accountId: String, codecList: List<Long>) {
        bridge.setActiveCodecList(accountId, codecList = codecList.toNSNumberList())
    }

    override fun getCodecDetails(accountId: String, codecId: Long): Map<String, String> =
        bridge.getCodecDetails(accountId, codecId = codecId.toUInt())?.toKotlinMap() ?: emptyMap()

    // ==================== Push Notifications ====================

    // These hand the token/payload to the daemon. End-to-end push additionally needs
    // PushKit registration in the app and a push proxy server, neither of which exists yet.
    override fun setPushNotificationToken(token: String) {
        bridge.setPushNotificationToken(token)
    }

    override fun setPushNotificationConfig(config: Map<String, String>) {
        bridge.setPushNotificationConfig(config.toNSDictionary())
    }

    override fun pushNotificationReceived(from: String, data: Map<String, String>) {
        bridge.pushNotificationReceived(from, data.toNSDictionary())
    }

    // ==================== Video Device Management ====================

    override fun addVideoDevice(deviceId: String) {
        // The daemon drops a device registered without capabilities, so the plain
        // `addVideoDevice:` never made a camera usable. 1280x720@30 is the capture
        // preset IOSCameraService opens every camera with.
        bridge.addVideoDevice(deviceId, width = CAPTURE_WIDTH, height = CAPTURE_HEIGHT, rate = CAPTURE_RATE)
    }

    override fun removeVideoDevice(deviceId: String) {
        bridge.removeVideoDevice(deviceId)
    }

    override fun setDefaultDevice(deviceId: String) {
        bridge.setDefaultVideoDevice(deviceId)
    }

    override fun setDeviceOrientation(deviceId: String, rotation: Int) {
        bridge.setDeviceOrientation(deviceId, angle = rotation)
    }

    override fun applySettings(deviceId: String, settings: Map<String, String>) {
        bridge.applyVideoSettings(deviceId, settings = settings.toNSDictionary())
    }

    // ==================== Video Frame Capture ====================

    override fun captureVideoFrame(uri: String, data: ByteArray, rotation: Int) {
        // Not used on iOS: frames go in without a copy through [writeOutgoingVideoFrame].
        // This ByteArray overload is the Android JNI shape.
    }

    override fun writeOutgoingVideoFrame(pixelBuffer: CVImageBufferRef, angle: Int, videoInputId: String) {
        bridge.writeOutgoingFrame(pixelBuffer, angle = angle, videoInputId = videoInputId)
    }

    override fun attachVideoLayer(sinkId: String, layer: AVSampleBufferDisplayLayer?) {
        bridge.attachDisplayLayer(layer, toSink = sinkId)
    }

    override fun videoSinkSize(sinkId: String): Pair<Int, Int>? =
        bridge.renderSizeForSink(sinkId).useContents {
            if (width > 0 && height > 0) width.toInt() to height.toInt() else null
        }

    override fun layoutVideoLayer(layer: AVSampleBufferDisplayLayer) {
        JamiBridgeWrapper.layoutDisplayLayer(layer)
    }

    override fun copyVideoFrame(sinkId: String, newerThan: Long, into: ByteArray?): VideoFrameCopy? = memScoped {
        val sequence = alloc<LongVar>()
        val rotation = alloc<IntVar>()
        val buffer = bridge.copyFrameForSink(
            sinkId, newerThan = newerThan, sequence = sequence.ptr, rotation = rotation.ptr,
        ) ?: return null
        try {
            if (platform.CoreVideo.CVPixelBufferLockBaseAddress(buffer, platform.CoreVideo.kCVPixelBufferLock_ReadOnly) != 0) {
                return null
            }
            try {
                val width = platform.CoreVideo.CVPixelBufferGetWidth(buffer).toInt()
                val height = platform.CoreVideo.CVPixelBufferGetHeight(buffer).toInt()
                val rowBytes = platform.CoreVideo.CVPixelBufferGetBytesPerRow(buffer).toInt()
                val base = platform.CoreVideo.CVPixelBufferGetBaseAddress(buffer) ?: return null
                val size = rowBytes * height
                val pixels = if (into != null && into.size >= size) into else ByteArray(size)
                pixels.usePinned { platform.posix.memcpy(it.addressOf(0), base, size.toULong()) }
                VideoFrameCopy(pixels, width, height, rowBytes, rotation.value, sequence.value)
            } finally {
                platform.CoreVideo.CVPixelBufferUnlockBaseAddress(buffer, platform.CoreVideo.kCVPixelBufferLock_ReadOnly)
            }
        } finally {
            platform.CoreVideo.CVPixelBufferRelease(buffer)
        }
    }

    override fun captureVideoPacket(
        uri: String,
        data: Any,
        size: Int,
        offset: Int,
        isKeyFrame: Boolean,
        timestamp: Long,
        rotation: Int
    ) {
        // TODO: Implement via JamiBridge cinterop
    }

    // ==================== Native Window Management ====================

    override fun acquireNativeWindow(surface: Any): Long {
        // ANativeWindow is an Android concept. On iOS a sink is tied to its display layer
        // by sink id ([attachVideoLayer]), so callers only need a non-zero "live" handle.
        return IOS_WINDOW_HANDLE
    }

    override fun releaseNativeWindow(windowId: Long) {
        // Nothing to release: see acquireNativeWindow.
    }

    override fun setNativeWindowGeometry(windowId: Long, width: Int, height: Int) {
        // Layer geometry follows its view's layout pass on iOS.
    }

    // ==================== Video Callback Registration ====================

    override fun registerVideoCallback(id: String, windowId: Long): Boolean =
        bridge.registerSinkTarget(id, width = 0, height = 0)

    override fun unregisterVideoCallback(id: String, windowId: Long) {
        bridge.removeSinkTarget(id)
    }

    // ==================== Video Input Switching ====================

    override fun switchVideoInput(accountId: String, callId: String, uri: String) {
        bridge.switchVideoInput(accountId, callId = callId, uri = uri)
    }

    override fun requestMediaChange(accountId: String, callId: String, mediaList: List<Map<String, String>>) {
        bridge.requestMediaChange(accountId, callId = callId, mediaList = mediaList.toNSArrayOfDictionaries())
    }

    override fun answerMediaChangeRequest(accountId: String, callId: String, mediaList: List<Map<String, String>>) {
        bridge.answerMediaChangeRequest(accountId, callId = callId, mediaList = mediaList.toNSArrayOfDictionaries())
    }
}

// ==================== Extension Functions ====================

@Suppress("UNCHECKED_CAST")
private fun Any?.toKotlinMap(): Map<String, String> {
    val dict = this as? Map<*, *> ?: return emptyMap()
    val result = mutableMapOf<String, String>()
    for ((key, value) in dict) {
        val keyStr = key as? String ?: continue
        val valueStr = value as? String ?: continue
        result[keyStr] = valueStr
    }
    return result
}

/** Copy an NSData's bytes out; null and empty both give an empty array. */
private fun NSData?.toByteArray(): ByteArray {
    val data = this ?: return ByteArray(0)
    val length = data.length.toInt()
    if (length == 0) return ByteArray(0)
    return ByteArray(length).also { arr ->
        arr.usePinned { pinned -> platform.posix.memcpy(pinned.addressOf(0), data.bytes, length.toULong()) }
    }
}

private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
    }

@Suppress("UNCHECKED_CAST")
private fun Any?.toKotlinMapList(): List<Map<String, String>> {
    val array = this as? List<*> ?: return emptyList()
    return array.map { it.toKotlinMap() }
}

@Suppress("UNCHECKED_CAST")
private fun Any?.toKotlinList(): List<String> {
    val array = this as? List<*> ?: return emptyList()
    return array.mapNotNull { it as? String }
}

@Suppress("UNCHECKED_CAST")
private fun Map<String, String>.toNSDictionary(): Map<Any?, *> {
    return this as Map<Any?, *>
}

@Suppress("UNCHECKED_CAST")
private fun Any?.toKotlinListOfMaps(): List<Map<String, String>> {
    val array = this as? List<*> ?: return emptyList()
    return array.mapNotNull { item ->
        val map = item as? Map<*, *> ?: return@mapNotNull null
        map.entries.mapNotNull { (k, v) ->
            val key = k as? String ?: return@mapNotNull null
            val value = v as? String ?: return@mapNotNull null
            key to value
        }.toMap()
    }
}

@Suppress("UNCHECKED_CAST")
private fun List<Map<String, String>>.toNSArrayOfDictionaries(): List<Map<Any?, *>> {
    return this.map { it as Map<Any?, *> }
}

@Suppress("UNCHECKED_CAST")
private fun Any?.toKotlinLongList(): List<Long> {
    val array = this as? List<*> ?: return emptyList()
    return array.mapNotNull { (it as? Number)?.toLong() }
}

private fun List<Long>.toNSNumberList(): List<*> = this

// ==================== Delegate Implementation ====================

/**
 * Implementation of JamiBridgeDelegate using NSObject.
 */
private class JamiBridgeDelegateImpl(
    private val callbacks: DaemonCallbacks
) : NSObject(), JamiBridgeDelegateProtocol {

    /**
     * Resolved lazily rather than injected, because DaemonCallbacks has no decoding
     * callbacks — Android routes VideoSignal through SWIG's VideoCallback instead, so
     * there is no common seam to use. Resolving at first signal (not at construction)
     * keeps this clear of Koin start-up ordering.
     */
    private val hardwareService: HardwareService by lazy {
        KoinPlatformTools.defaultContext().get().get()
    }

    // Account Events
    override fun onAccountsChanged() {
        callbacks.onAccountsChanged()
    }

    override fun onRegistrationStateChanged(
        accountId: String,
        state: String,
        code: Int,
        detail: String
    ) {
        // The daemon's string as is, like Android's SWIG callback.
        callbacks.onRegistrationStateChanged(accountId, state, code, detail)
    }

    override fun onAccountDetailsChanged(accountId: String, details: Map<Any?, *>) {
        @Suppress("UNCHECKED_CAST")
        val detailsMap = (details as? Map<String, String>) ?: emptyMap()
        callbacks.onAccountDetailsChanged(accountId, detailsMap)
    }

    override fun onProfileReceived(
        accountId: String,
        from: String,
        displayName: String,
        avatarPath: String?
    ) {
        // DaemonCallbacks expects: onProfileReceived(accountId, peerId, vcardPath)
        callbacks.onProfileReceived(accountId, from, avatarPath ?: displayName)
    }

    override fun onNameRegistrationEnded(accountId: String, state: Int, name: String) {
        callbacks.onNameRegistrationEnded(accountId, state, name)
    }

    override fun onRegisteredNameFound(
        accountId: String,
        requestName: String,
        state: JBLookupState,
        address: String,
        name: String
    ) {
        val stateInt = when (state) {
            JBLookupState.JBLookupStateSuccess -> 0
            JBLookupState.JBLookupStateNotFound -> 1
            JBLookupState.JBLookupStateInvalid -> 2
            JBLookupState.JBLookupStateError -> 3
            else -> 3
        }
        // requestName is the queried name — forward it as the correlation query so
        // findRegistrationByName can match the response (esp. NotFound, where the
        // daemon's `name` field does not echo the query). See Android parity.
        callbacks.onRegisteredNameFound(accountId, stateInt, address, name, query = requestName)
    }

    override fun onKnownDevicesChanged(accountId: String, devices: Map<Any?, *>) {
        @Suppress("UNCHECKED_CAST")
        val devicesMap = (devices as? Map<String, String>) ?: emptyMap()
        callbacks.onKnownDevicesChanged(accountId, devicesMap)
    }

    override fun onAddDeviceStateChanged(
        accountId: String,
        opId: UInt,
        state: Int,
        details: Map<Any?, *>,
    ) {
        callbacks.onAddDeviceStateChanged(accountId, opId.toLong(), state, details.toKotlinMap())
    }

    override fun onDeviceAuthStateChanged(accountId: String, state: Int, details: Map<Any?, *>) {
        callbacks.onDeviceAuthStateChanged(accountId, state, details.toKotlinMap())
    }

    override fun onVolatileAccountDetailsChanged(accountId: String, details: Map<Any?, *>) {
        callbacks.onVolatileAccountDetailsChanged(accountId, details.toKotlinMap())
    }

    override fun onAccountProfileReceived(accountId: String, displayName: String, userPhoto: String) {
        callbacks.onAccountProfileReceived(accountId, displayName, userPhoto)
    }

    override fun onDeviceRevocationEnded(accountId: String, deviceId: String, state: Int) {
        callbacks.onDeviceRevocationEnded(accountId, deviceId, state)
    }

    override fun onMigrationEnded(accountId: String, state: String) {
        callbacks.onMigrationEnded(accountId, state)
    }

    override fun onIncomingAccountMessage(
        accountId: String,
        from: String,
        messageId: String,
        payloads: Map<Any?, *>,
    ) {
        // DaemonCallbacks takes callId for the SIP case, which this signal does not carry.
        callbacks.onIncomingAccountMessage(
            accountId = accountId,
            messageId = messageId.ifEmpty { null },
            callId = null,
            from = from,
            messages = payloads.toKotlinMap(),
        )
    }

    override fun onAccountMessageStatusChanged(
        accountId: String,
        conversationId: String,
        peer: String,
        messageId: String,
        state: Int,
    ) {
        // Note the argument order: the daemon emits (conversationId, peer, messageId) while
        // DaemonCallbacks declares (conversationId, messageId, contactId).
        callbacks.onAccountMessageStatusChanged(
            accountId = accountId,
            conversationId = conversationId,
            messageId = messageId,
            contactId = peer,
            status = state,
        )
    }

    override fun onDataTransferEvent(
        accountId: String,
        conversationId: String,
        interactionId: String,
        fileId: String,
        eventCode: Int,
    ) {
        callbacks.onDataTransferEvent(accountId, conversationId, interactionId, fileId, eventCode)
    }

    override fun onUserSearchEnded(
        accountId: String,
        state: Int,
        query: String,
        results: List<*>,
    ) {
        callbacks.onUserSearchEnded(accountId, state, query, results.toKotlinMapList())
    }

    override fun onMessagesFound(
        requestId: UInt,
        accountId: String,
        conversationId: String,
        messages: List<*>,
    ) {
        callbacks.onMessagesFound(
            messageId = requestId.toInt(),
            accountId = accountId,
            conversationId = conversationId,
            messages = messages.toKotlinMapList(),
        )
    }

    override fun onConversationPreferencesUpdated(
        accountId: String,
        conversationId: String,
        preferences: Map<Any?, *>,
    ) {
        callbacks.onConversationPreferencesUpdated(accountId, conversationId, preferences.toKotlinMap())
    }

    // ---- Collaborative documents ----

    override fun onCollaborativeDocumentUpdate(accountId: String, conversationId: String, documentId: String, update: NSData) {
        callbacks.onCollaborativeDocumentUpdate(accountId, conversationId, documentId, update.toByteArray())
    }

    override fun onCollaborativeAwarenessChanged(accountId: String, conversationId: String, documentId: String, peerId: String, clientId: ULong, state: String) {
        callbacks.onCollaborativeAwarenessChanged(accountId, conversationId, documentId, peerId, clientId.toLong(), state)
    }

    override fun onCollaborativeParticipantLeft(accountId: String, conversationId: String, documentId: String, peerId: String, clientId: ULong) {
        callbacks.onCollaborativeParticipantLeft(accountId, conversationId, documentId, peerId, clientId.toLong())
    }

    override fun onCollaborativeDocumentRenamed(accountId: String, conversationId: String, documentId: String, name: String) {
        callbacks.onCollaborativeDocumentRenamed(accountId, conversationId, documentId, name)
    }

    override fun onCollaborativeDocumentRemoved(accountId: String, conversationId: String, documentId: String, everywhere: Boolean) {
        callbacks.onCollaborativeDocumentRemoved(accountId, conversationId, documentId, everywhere)
    }

    override fun onCollaborativeAttachmentAdded(accountId: String, conversationId: String, documentId: String, attachmentId: String) {
        callbacks.onCollaborativeAttachmentAdded(accountId, conversationId, documentId, attachmentId)
    }

    override fun onCollaborativeDocumentReplicated(accountId: String, conversationId: String, documentId: String, stored: Boolean) {
        callbacks.onCollaborativeDocumentReplicated(accountId, conversationId, documentId, stored)
    }

    override fun onConversationRequestDeclined(accountId: String, conversationId: String) {
        callbacks.onConversationRequestDeclined(accountId, conversationId)
    }

    override fun onActiveCallsChanged(
        accountId: String,
        conversationId: String,
        activeCalls: List<*>,
    ) {
        callbacks.onActiveCallsChanged(accountId, conversationId, activeCalls.toKotlinMapList())
    }

    override fun onDecodingStarted(
        sinkId: String,
        shmPath: String,
        width: Int,
        height: Int,
        isMixer: Boolean,
    ) {
        hardwareService.decodingStarted(sinkId, shmPath, width, height, isMixer)
    }

    override fun onDecodingStopped(sinkId: String, shmPath: String, isMixer: Boolean) {
        hardwareService.decodingStopped(sinkId, shmPath, isMixer)
    }

    override fun onStartCapture(device: String) {
        hardwareService.daemonStartedCapture(device)
    }

    override fun onStopCapture(device: String) {
        hardwareService.daemonStoppedCapture(device)
    }

    // Call Events
    override fun onIncomingCall(
        accountId: String,
        callId: String,
        peerId: String,
        peerDisplayName: String,
        mediaList: List<*>
    ) {
        // The daemon's own list, labels and MUTED included (I2): a caller with the camera off
        // offers video muted, which hasActiveVideo() then reads as an audio call.
        @Suppress("UNCHECKED_CAST")
        val media = (mediaList as? List<Map<String, String>>).orEmpty()
        callbacks.onIncomingCallWithMedia(accountId, callId, peerId, media.ifEmpty { listOf(FALLBACK_INCOMING_AUDIO) })
    }

    override fun onCallStateChanged(
        accountId: String,
        callId: String,
        state: JBCallState,
        code: Int
    ) {
        val stateStr = when (state) {
            JBCallState.JBCallStateInactive -> "INACTIVE"
            JBCallState.JBCallStateIncoming -> "INCOMING"
            JBCallState.JBCallStateConnecting -> "CONNECTING"
            JBCallState.JBCallStateRinging -> "RINGING"
            JBCallState.JBCallStateCurrent -> "CURRENT"
            JBCallState.JBCallStateHungup -> "HUNGUP"
            JBCallState.JBCallStateBusy -> "BUSY"
            JBCallState.JBCallStateFailure -> "FAILURE"
            JBCallState.JBCallStateHold -> "HOLD"
            JBCallState.JBCallStateUnhold -> "UNHOLD"
            JBCallState.JBCallStateOver -> "OVER"
            else -> "UNKNOWN"
        }
        callbacks.onCallStateChanged(accountId, callId, stateStr, code)
    }

    override fun onMediaChangeRequested(
        accountId: String,
        callId: String,
        mediaList: List<*>
    ) {
        @Suppress("UNCHECKED_CAST")
        val media = (mediaList as? List<Map<String, String>>) ?: emptyList()
        callbacks.onMediaChangeRequested(accountId, callId, media)
    }

    override fun onAudioMuted(callId: String, muted: Boolean) {
        callbacks.onAudioMuted(callId, muted)
    }

    override fun onVideoMuted(callId: String, muted: Boolean) {
        callbacks.onVideoMuted(callId, muted)
    }

    override fun onPeerHold(callId: String, holding: Boolean) {
        callbacks.onPeerHold(callId, holding)
    }

    override fun onInCallMessage(
        accountId: String,
        callId: String,
        from: String,
        messages: Map<Any?, *>
    ) {
        @Suppress("UNCHECKED_CAST")
        val native = (messages as? Map<String, String>) ?: emptyMap()
        if (native.isEmpty()) return
        callbacks.onInCallMessage(accountId, callId, from, native)
    }

    override fun onConnectionUpdate(callId: String, state: Int) {
        callbacks.onConnectionUpdate(callId, state)
    }

    override fun onRemoteRecordingChanged(callId: String, peerUri: String, recording: Boolean) {
        callbacks.onRemoteRecordingChanged(callId, peerUri, recording)
    }

    override fun onRecordingStateChanged(callId: String, state: Int) {
        // state: 0 = stopped, non-zero = recording (as on Android)
        callbacks.onRecordingStateChanged(callId, state != 0)
    }

    override fun onAudioMeter(audioId: String, level: Float) {
        callbacks.onAudioMeter(audioId, level)
    }

    override fun onVolumeChanged(device: String, value: Double) {
        callbacks.onVolumeChanged(device, value.toInt())
    }

    override fun onErrorAlert(alert: Int) {
        callbacks.onErrorAlert(alert)
    }

    override fun onStunStatusFailed(accountId: String) {
        callbacks.onStunStatusFailure(accountId)
    }

    override fun onHardwareDecodingChanged(enabled: Boolean) {
        callbacks.onHardwareDecodingChanged(enabled)
    }

    override fun onHardwareEncodingChanged(enabled: Boolean) {
        callbacks.onHardwareEncodingChanged(enabled)
    }

    override fun onDaemonMessageSend(message: String) {
        callbacks.onDaemonLogMessage(message)
    }

    override fun onConversationError(accountId: String, conversationId: String, code: Int, message: String) {
        callbacks.onConversationError(accountId, conversationId, code.toLong(), message)
    }

    override fun onNewServerSubscriptionRequest(remoteUri: String) {
        callbacks.onNewServerSubscriptionRequest(remoteUri)
    }

    override fun onPresenceServerError(accountId: String, error: String, message: String) {
        callbacks.onPresenceServerError(accountId, error, message)
    }

    override fun onPresenceSubscriptionStateChanged(accountId: String, buddyUri: String, state: Int) {
        callbacks.onPresenceSubscriptionStateChanged(accountId, buddyUri, state)
    }

    override fun onNearbyPeerNotification(accountId: String, peerId: String, state: Int, displayName: String) {
        callbacks.onNearbyPeerNotification(accountId, peerId, state, displayName)
    }

    override fun onConferenceCreated(
        accountId: String,
        conversationId: String,
        conferenceId: String
    ) {
        callbacks.onConferenceCreated(accountId, conversationId, conferenceId)
    }

    override fun onConferenceChanged(accountId: String, conferenceId: String, state: String) {
        callbacks.onConferenceChanged(accountId, conferenceId, state)
    }

    override fun onConferenceRemoved(accountId: String, conferenceId: String) {
        callbacks.onConferenceRemoved(accountId, conferenceId)
    }

    override fun onConferenceInfoUpdated(conferenceId: String, participantInfos: List<*>) {
        // This signal was already being received here and then dropped, which is why the
        // conference participant grid and active-speaker indicator never updated.
        callbacks.onConferenceInfoUpdated(conferenceId, participantInfos.toKotlinMapList())
    }

    // Conversation Events
    override fun onConversationReady(accountId: String, conversationId: String) {
        callbacks.onConversationReady(accountId, conversationId)
    }

    override fun onConversationRemoved(accountId: String, conversationId: String) {
        callbacks.onConversationRemoved(accountId, conversationId)
    }

    override fun onConversationRequestReceived(
        accountId: String,
        conversationId: String,
        metadata: Map<Any?, *>
    ) {
        @Suppress("UNCHECKED_CAST")
        val metadataMap = (metadata as? Map<String, String>) ?: emptyMap()
        callbacks.onConversationRequestReceived(accountId, conversationId, metadataMap)
    }

    override fun onMessageReceived(accountId: String, conversationId: String, message: JBSwarmMessage) {
        val swarmMessage = message.toKotlinSwarmMessage()
        callbacks.onMessageReceived(accountId, conversationId, swarmMessage)
    }

    override fun onMessageUpdated(accountId: String, conversationId: String, message: JBSwarmMessage) {
        val swarmMessage = message.toKotlinSwarmMessage()
        callbacks.onMessageUpdated(accountId, conversationId, swarmMessage)
    }

    override fun onMessagesLoaded(
        requestId: Int,
        accountId: String,
        conversationId: String,
        messages: List<*>,
        permissions: List<*>
    ) {
        val swarmMessages = messages.mapNotNull {
            (it as? JBSwarmMessage)?.toKotlinSwarmMessage()
        }
        callbacks.onSwarmLoaded(
            requestId.toLong(),
            accountId,
            conversationId,
            swarmMessages,
            permissions.filterIsInstance<String>(),
        )
    }

    override fun onConversationMemberEvent(
        accountId: String,
        conversationId: String,
        memberUri: String,
        event: Int
    ) {
        // Raw daemon code (0 add, 1 join, 2 remove, 3 ban, 4 unban), the values
        // ConversationFacade expects. The old enum round trip turned a leave into a join.
        callbacks.onConversationMemberEvent(accountId, conversationId, memberUri, event)
    }

    override fun onComposingStatusChanged(
        accountId: String,
        conversationId: String,
        from: String,
        isComposing: Boolean
    ) {
        callbacks.onComposingStatusChanged(accountId, conversationId, from, if (isComposing) 1 else 0)
    }

    override fun onConversationProfileUpdated(
        accountId: String,
        conversationId: String,
        profile: Map<Any?, *>
    ) {
        @Suppress("UNCHECKED_CAST")
        val profileMap = (profile as? Map<String, String>) ?: emptyMap()
        callbacks.onConversationProfileUpdated(accountId, conversationId, profileMap)
    }

    override fun onReactionAdded(
        accountId: String,
        conversationId: String,
        messageId: String,
        reaction: Map<Any?, *>
    ) {
        @Suppress("UNCHECKED_CAST")
        val reactionMap = (reaction as? Map<String, String>) ?: emptyMap()
        callbacks.onReactionAdded(accountId, conversationId, messageId, reactionMap)
    }

    override fun onReactionRemoved(
        accountId: String,
        conversationId: String,
        messageId: String,
        reactionId: String
    ) {
        callbacks.onReactionRemoved(accountId, conversationId, messageId, reactionId)
    }

    // Contact Events
    override fun onContactAdded(accountId: String, uri: String, confirmed: Boolean) {
        callbacks.onContactAdded(accountId, uri, confirmed)
    }

    override fun onContactRemoved(accountId: String, uri: String, banned: Boolean) {
        callbacks.onContactRemoved(accountId, uri, banned)
    }

    override fun onIncomingTrustRequest(
        accountId: String,
        conversationId: String,
        from: String,
        payload: NSData,
        received: Long
    ) {
        // Convert NSData to ByteArray
        val length = payload.length.toInt()
        val bytes = if (length > 0) {
            ByteArray(length).also { arr ->
                arr.usePinned { pinned ->
                    platform.posix.memcpy(pinned.addressOf(0), payload.bytes, length.toULong())
                }
            }
        } else {
            ByteArray(0)
        }
        callbacks.onIncomingTrustRequest(accountId, conversationId, from, bytes, received)
    }

    override fun onNewBuddyNotification(accountId: String, buddyUri: String, status: Int, lineStatus: String) {
        callbacks.onNewBuddyNotification(accountId, buddyUri, status, lineStatus)
    }

    // Certificate Events
    override fun onCertificatePinned(certId: String) {
        callbacks.onCertificatePinned(certId)
    }

    override fun onCertificatePathPinned(path: String, certIds: List<*>) {
        callbacks.onCertificatePathPinned(path, certIds.filterIsInstance<String>())
    }

    override fun onCertificateExpired(certId: String) {
        callbacks.onCertificateExpired(certId)
    }

    override fun onCertificateStateChanged(accountId: String, certId: String, state: String) {
        callbacks.onCertificateStateChanged(accountId, certId, state)
    }
}

private fun JBSwarmMessage.toKotlinSwarmMessage(): SwarmMessage {
    // Convert body NSDictionary to Map<String, String>
    @Suppress("UNCHECKED_CAST")
    val bodyMap = mutableMapOf<String, String>()
    val nsBody = this.body as? Map<*, *>
    nsBody?.forEach { (key, value) ->
        val keyStr = key as? String ?: return@forEach
        val valueStr = value as? String ?: return@forEach
        bodyMap[keyStr] = valueStr
    }

    // Convert status map
    val statusMap = mutableMapOf<String, Int>()
    @Suppress("UNCHECKED_CAST")
    val nsStatus = this.status as? Map<*, *>
    nsStatus?.forEach { (key, value) ->
        val keyStr = key as? String ?: return@forEach
        if (value is Number) {
            statusMap[keyStr] = value.toInt()
        }
    }

    // Reactions arrive as an array of daemon reaction maps, each carrying at least
    // "body" (the emoji) and "author" (the reacting peer's URI). ConversationFacade
    // consumes this as emoji -> list of author URIs (see the flatMap over
    // `message.reactions` in ConversationFacade.addReactions), so group it that way.
    //
    // NOTE: SwigTypeConverters.toKotlinSwarmMessage on Android builds this map as
    // reactionId -> list of emoji instead, which does not match that consumer — history
    // reactions there resolve a contact from the emoji string. That looks like a real
    // Android bug; it is deliberately not copied here.
    val reactionsMap = mutableMapOf<String, MutableList<String>>()
    val reactionEntries = mutableListOf<Map<String, String>>()
    (this.reactions as? List<*>)?.forEach { entry ->
        val reaction = entry as? Map<*, *> ?: return@forEach
        reactionEntries.add(
            reaction.entries.mapNotNull { (k, v) -> (k as? String)?.let { key -> (v as? String)?.let { key to it } } }.toMap()
        )
        val emoji = reaction["body"] as? String ?: return@forEach
        val author = reaction["author"] as? String ?: return@forEach
        reactionsMap.getOrPut(emoji) { mutableListOf() }.add(author)
    }

    return SwarmMessage(
        id = this.messageId ?: "",
        type = this.type ?: "",
        // The previous message in the history, not the reply target: Conversation.addSwarmElement
        // chains messages by it, and a reply id here mis-ordered history and read state.
        linearizedParent = this.linearizedParent ?: "",
        body = bodyMap,
        reactions = reactionsMap,
        reactionEntries = reactionEntries,
        editions = this.editions.toKotlinMapList(),
        status = statusMap
    )
}

/**
 * The one stream every call has, used should the daemon ever announce an incoming call with no
 * media list. Labelled as the daemon labels an offer's first audio stream (audio_0): an
 * unlabelled entry made the daemon add a second audio stream when video was turned on later,
 * and abort on the misaligned SDP slot (TestFlight build 38, 2026-11-11).
 */
private val FALLBACK_INCOMING_AUDIO =
    mapOf("MEDIA_TYPE" to "MEDIA_TYPE_AUDIO", "LABEL" to "audio_0", "ENABLED" to "true", "MUTED" to "false")
