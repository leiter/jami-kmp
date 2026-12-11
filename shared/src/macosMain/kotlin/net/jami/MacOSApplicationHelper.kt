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
package net.jami

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.jami.model.Call
import net.jami.services.AccountService
import net.jami.services.CallService
import net.jami.services.MacOSRingtones
import net.jami.services.ConversationShortcutPublisher
import net.jami.services.DaemonBridgeApi
import net.jami.services.DaemonCallbacks
import net.jami.services.SendQueueService
import net.jami.services.expect.HardwareService
import net.jami.utils.Log
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import platform.AppKit.NSApplication
import platform.AppKit.NSCriticalRequest

/**
 * macOS equivalent of JamiApplication.onCreate() / onTerminate() on Android, and of the iOS
 * JamiLifecycle in IOSApplicationHelper.kt, minus what macOS does not have: CallKit ringing
 * (the daemon rings itself here), push, and background suspension (a Mac app keeps running).
 *
 * Called from the macos-app entry point after initKoin().
 */
private object MacOSLifecycle : KoinComponent {
    private val daemonBridge: DaemonBridgeApi by inject()
    private val daemonCallbacks: DaemonCallbacks by inject()
    private val accountService: AccountService by inject()
    private val hardwareService: HardwareService by inject()
    private val sendQueue: SendQueueService by inject()
    private val shortcutPublisher: ConversationShortcutPublisher by inject()
    private val callService: CallService by inject()

    fun start() {
        try {
            if (!daemonBridge.init(daemonCallbacks)) {
                Log.e(TAG, "Failed to initialize Jami daemon")
                return
            }
            if (!daemonBridge.start()) {
                Log.e(TAG, "Failed to start Jami daemon")
                return
            }
            // Same order as iOS: the outbox listens before accounts load.
            sendQueue.start()
            shortcutPublisher.start()
            accountService.loadAccountsFromDaemon(isConnected = true)
            // After the load, as on Android: the daemon lists an account only once it has one.
            MacOSRingtones.repairAccounts(daemonBridge)
            watchIncomingCalls()
            hardwareService.startConnectivityMonitoring()
            CoroutineScope(Dispatchers.Default).launch {
                hardwareService.initVideo()
            }
            Log.i(TAG, "Jami daemon started")
        } catch (e: Exception) {
            Log.e(TAG, "Exception during daemon initialization: $e")
        }
    }

    /**
     * The Dock icon bounces until Jami is brought forward when a call rings while another app
     * is in front. The call screen itself opens in the window (JamiNavigation); stealing focus
     * from what the user is typing elsewhere would be rude, and macOS discourages it.
     */
    private fun watchIncomingCalls() {
        CoroutineScope(Dispatchers.Main).launch {
            callService.callUpdates.collect { call ->
                if (call.isIncoming && call.callStatus == Call.CallStatus.RINGING) {
                    val app = NSApplication.sharedApplication
                    if (!app.active) app.requestUserAttention(NSCriticalRequest)
                }
            }
        }
    }

    fun stop() {
        try {
            daemonBridge.stop()
        } catch (e: Exception) {
            Log.e(TAG, "Exception during daemon shutdown: $e")
        }
    }

    private const val TAG = "MacOSApplicationHelper"
}

fun startJami() = MacOSLifecycle.start()
fun stopJami() = MacOSLifecycle.stop()
