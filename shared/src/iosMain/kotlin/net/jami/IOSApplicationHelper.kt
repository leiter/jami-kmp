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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.jami.services.AccountService
import net.jami.services.ContactService
import net.jami.services.DaemonBridgeApi
import net.jami.services.DaemonCallbacks
import net.jami.services.IOSNotificationDelegate
import net.jami.services.SyncManager
import net.jami.services.expect.HardwareService
import net.jami.utils.Log
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import platform.UserNotifications.UNUserNotificationCenter

// iOS equivalent of JamiApplication.onCreate() / onTerminate() on Android.
// Called from Swift AppDelegate after initKoin().
private object JamiLifecycle : KoinComponent {
    private val daemonBridge: DaemonBridgeApi by inject()
    private val daemonCallbacks: DaemonCallbacks by inject()
    private val accountService: AccountService by inject()
    private val hardwareService: HardwareService by inject()
    private val syncManager: SyncManager by inject()
    private val contactService: ContactService by inject()
    private val sendQueue: net.jami.services.SendQueueService by inject()
    private val callRinging: net.jami.services.IOSCallRinging by inject()
    private val shortcutPublisher: net.jami.services.ConversationShortcutPublisher by inject()
    private val callService: net.jami.services.CallService by inject()
    private val conversationFacade: net.jami.services.ConversationFacade by inject()
    private val extensions: net.jami.services.ExtensionsService by inject()

    fun start() {
        try {
            if (daemonBridge.init(daemonCallbacks)) {
                if (daemonBridge.start()) {
                    // Listen before accounts load, so held messages are sent after the first
                    // smartlist load (durable outbox, SendQueueService).
                    sendQueue.start()
                    // Before accounts load, so the first account list already gets the daemon
                    // ringtone switched off (CallKit rings on iOS).
                    callRinging.start()
                    // Recent conversations as home-screen quick actions, as Android publishes
                    // launcher shortcuts from JamiApplication.
                    shortcutPublisher.start()
                    accountService.loadAccountsFromDaemon(isConnected = true)
                    // Feeds real network state into connectivityChanged, which
                    // AccountService collects to drive setAccountsActive().
                    hardwareService.startConnectivityMonitoring()
                    CoroutineScope(Dispatchers.Default).launch {
                        hardwareService.initVideo()
                    }
                    // The bundled extensions move with every install; carry the daemon's
                    // remembered state over to this install's paths (ExtensionsService.start).
                    CoroutineScope(Dispatchers.Default).launch {
                        extensions.start()
                    }
                } else {
                    Log.e(TAG, "Failed to start Jami daemon")
                }
            } else {
                Log.e(TAG, "Failed to initialize Jami daemon")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception during daemon initialization: $e")
        }
    }

    /**
     * Strong reference to the notification delegate.
     *
     * `UNUserNotificationCenter.delegate` is a weak property, so without holding it here the
     * delegate would be collected immediately and every notification action would silently
     * stop working.
     */
    private var notificationDelegate: IOSNotificationDelegate? = null

    fun setupNotificationDelegate() {
        val delegate = notificationDelegate ?: IOSNotificationDelegate().also { notificationDelegate = it }
        UNUserNotificationCenter.currentNotificationCenter().setDelegate(delegate)
        Log.d(TAG, "Notification delegate installed")
    }

    /**
     * Called when the app leaves the foreground.
     *
     * Requests the extra execution window iOS allows (~30s) so the daemon can finish
     * in-flight work rather than being suspended mid-operation. This is as far as the
     * platform permits without a registered BGTask. Also releases presence subscriptions,
     * which [enterForeground] restores.
     */
    fun enterBackground() {
        Log.i(TAG, "enterBackground")
        try {
            syncManager.startBackgroundSync()
            // Nothing can display presence once the app is suspended, and each subscription
            // costs DHT traffic until it is released. Matches jami-client-ios, which calls
            // subscribeBuddies(..., subscribe: false) in sceneDidEnterBackground.
            contactService.suspendPresence()
            scheduleAccountRelease()
        } catch (e: Exception) {
            Log.e(TAG, "Exception entering background: $e")
        }
    }

    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var releaseJob: Job? = null
    private var accountsReleased = false

    /**
     * Once the app is suspended its sockets die, but the daemon still believes the account is
     * connected; nothing repairs the dead DHT and swarm links until the account is reactivated
     * (`conversation.cpp`: "the conversation stays silent until the process is restarted").
     * So, as jami-client-ios does (`ConversationsManager.updateBackgroundState`), the accounts
     * are released while backgrounded and reactivated on return. The release waits out a grace
     * period first, inside the background task, so a message sent just before leaving still
     * goes out; it is skipped while a call is running.
     */
    private fun scheduleAccountRelease() {
        releaseJob?.cancel()
        releaseJob = lifecycleScope.launch {
            delay(BACKGROUND_GRACE_MS)
            if (callService.currentCalls.value.isNotEmpty()) {
                Log.i(TAG, "background: a call is running — accounts stay active")
            } else {
                val bridge = daemonBridge as? net.jami.services.DaemonBridge
                for (accountId in daemonBridge.getAccountList()) {
                    bridge?.setAccountActive(accountId, active = false, shutdownConnections = true)
                        ?: daemonBridge.setAccountActive(accountId, false)
                }
                accountsReleased = true
                Log.i(TAG, "background: accounts released (connections shut down)")
            }
            syncManager.stopBackgroundSync()
        }
    }

    /**
     * Called when the app returns to the foreground: ends the background window and restores
     * the presence subscriptions released by [enterBackground].
     *
     * Deliberately does **not** call `connectivityChanged`. It used to, "so accounts re-register
     * promptly", but the daemon treats that call as a network change: it re-registers the
     * account and drops every DHT operation in flight, and if the re-registration fails the
     * account stays offline until the next 60 s retry. Seen 2026-11-14 in the two-simulator
     * test: an invitation accepted just after a foreground transition never cloned. Real network
     * changes — including ones that happened while suspended — reach the daemon through the
     * NWPathMonitor ([net.jami.services.expect.HardwareService.startConnectivityMonitoring]). Matches
     * jami-client-ios, whose scene-foreground handlers only resubscribe presence.
     */
    fun enterForeground() {
        Log.i(TAG, "enterForeground (accounts released: $accountsReleased)")
        try {
            releaseJob?.cancel()
            releaseJob = null
            syncManager.stopBackgroundSync()
            if (accountsReleased) {
                accountsReleased = false
                // Reactivation is what makes the daemon reconnect and repair its swarms; then
                // reload the list, as jami-client-ios does in updateForegroundState.
                accountService.setAccountsActive(true)
                conversationFacade.refreshAllConversations()
            }
            contactService.resumePresence()
        } catch (e: Exception) {
            Log.e(TAG, "Exception entering foreground: $e")
        }
    }

    fun stop() {
        try {
            daemonBridge.stop()
        } catch (e: Exception) {
            Log.e(TAG, "Exception during daemon shutdown: $e")
        }
    }

    /** Time a just-backgrounded app keeps its accounts, inside the ~30 s background task. */
    private const val BACKGROUND_GRACE_MS = 15_000L

    private const val TAG = "IOSApplicationHelper"
}

fun startJami() = JamiLifecycle.start()

/**
 * Installs the Kotlin [IOSNotificationDelegate] as the UNUserNotificationCenter delegate.
 *
 * Must be called from the Swift AppDelegate after `doInitKoin()`, since the delegate
 * resolves CallService / ConversationFacade / AccountService from Koin on first use.
 */
fun setupNotificationDelegate() = JamiLifecycle.setupNotificationDelegate()
fun stopJami() = JamiLifecycle.stop()

/** Called from the Swift AppDelegate when the app backgrounds. */
fun jamiDidEnterBackground() = JamiLifecycle.enterBackground()

/** Called from the Swift AppDelegate when the app returns to the foreground. */
fun jamiWillEnterForeground() = JamiLifecycle.enterForeground()
