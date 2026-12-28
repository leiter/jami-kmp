package net.jami.android

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.jami.android.backup.AccountDataBackup
import net.jami.android.backup.ClientSettingsBackup
import net.jami.android.backup.JamiBackupAgent
import net.jami.android.push.PushServiceManager
import net.jami.di.initKoin
import net.jami.services.AccountService
import net.jami.services.DaemonBridge
import net.jami.services.DaemonCallbacks
import net.jami.services.DaemonLifecycleState
import net.jami.services.ClientSettingsStore
import net.jami.services.expect.HardwareService
import org.koin.android.ext.koin.androidContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class JamiApplication : Application(), KoinComponent {

    private val daemonBridge: DaemonBridge by inject()
    private val daemonCallbacks: DaemonCallbacks by inject()
    private val accountService: AccountService by inject()
    private val hardwareService: HardwareService by inject()
    private val sendQueue: net.jami.services.SendQueueService by inject()
    private val daemonLifecycle: net.jami.services.DaemonLifecycleService by inject()
    private val contactService: net.jami.services.ContactService by inject()
    private val shortcutPublisher: net.jami.services.ConversationShortcutPublisher by inject()
    private val ringtoneInstaller: net.jami.services.AndroidRingtoneInstaller by inject()

    override fun onCreate() {
        super.onCreate()

        // The app-language object needs a Context to reach LocaleManager, and this is the
        // first moment one exists. Before Koin, because AppLanguage is not injected: the
        // activity's attachBaseContext asks it for the stored language before Koin is up.
        net.jami.ui.platform.AppLanguage.applicationContext = applicationContext

        // Initialize Koin
        initKoin {
            androidContext(this@JamiApplication)
        }

        // Fetch the FCM token early — it arrives asynchronously and is applied to the daemon by
        // PushServiceManager once both a token and loaded accounts are available.
        PushServiceManager.initialize(this)

        // Initialize Jami daemon
        // Note: JamiDaemonService is started from MainActivity (foreground-safe) and from
        // BootReceiver. Starting a foreground service from Application.onCreate() is
        // disallowed on Android 12+ when the app is launched in a background/restricted state.
        // The daemon start and everything that depends on it run through DaemonLifecycleService,
        // so a failed start is retried and a later recovery re-runs this same sequence instead of
        // leaving the app wired to a daemon that never came up.
        daemonLifecycle.setStartupSequence {
            Log.i(TAG, "Jami daemon started — wiring up")
            // Listen before accounts load, so messages held in the durable outbox are sent
            // once the first smartlist load finds their conversation live.
            sendQueue.start()
            // Launcher shortcuts follow the smartlist, so this only has to be subscribed
            // once the facade exists; it publishes nothing until conversations load.
            shortcutPublisher.start()
            // Explicitly load accounts now — accountsChanged may not fire on a fresh
            // install (no accounts) or may fire asynchronously after JamiService.init()
            // returns. This guarantees daemonAccountsReady is set so AppViewModel can
            // exit Loading state regardless.
            accountService.loadAccountsFromDaemon(isConnected = true)
            // Accounts exist now, so their ringtone path can be repaired. Must follow the
            // load: the daemon only lists an account once it has one. See
            // AndroidRingtoneInstaller — libjami's built-in default points into the official
            // client's data directory, so without this no ringtone can play.
            ringtoneInstaller.repairAccounts()
            // Accounts exist now, so a push token can actually be applied to them.
            // Safe when Firebase is unconfigured — this just clears the daemon token.
            PushServiceManager.applyCurrentMode()
            // Enumerate cameras and register them (+ screen-sharing device) with the
            // daemon so video negotiation can proceed.
            hardwareService.initVideo()
        }
        // Before the daemon starts, so the files are already there when it loads accounts and
        // resolves their ringtone paths. Cheap after the first run: it only stats the files.
        ringtoneInstaller.install()

        // A daemon that could not start while the device was offline gets another chance as soon
        // as there is a network.
        daemonLifecycle.observeConnectivity(hardwareService.connectivityState)
        bootstrapDaemon()

        // Presence costs DHT traffic for as long as the daemon lives, and on Android that is the
        // whole time JamiDaemonService runs — proxy-enabled accounts stay registered even when
        // setAccountsActive(false) deactivates the rest. Nothing can display presence while the
        // app is backgrounded, so the subscriptions are released there and restored on return.
        // ProcessLifecycleOwner is used rather than per-Activity callbacks so a rotation or a
        // move between activities is not mistaken for a background transition.
        ProcessLifecycleOwner.get().lifecycle.addObserver(presenceLifecycleObserver)
    }

    /**
     * Whether the daemon is up. Read by [net.jami.android.backup.JamiBackupAgent], which refuses
     * to copy the account directories while it is, since the daemon holds their git repositories
     * and config open.
     */
    internal val isDaemonRunning: Boolean
        get() = daemonLifecycle.state.value is DaemonLifecycleState.Running

    /** Set once a start has been asked for, so [resumeAfterBackup] knows to try again. */
    @Volatile
    private var runtimeRequested = false

    /**
     * Start the daemon, unless a backup or restore is in progress.
     *
     * Returns whether the daemon may run — not whether it is up yet: unlike the reference client's
     * synchronous bootstrap, jami-kmp starts the daemon through `DaemonLifecycleService`, which is
     * a suspending call with its own retry. Callers here only ever need the permission, because
     * everything downstream already copes with a daemon that is still coming up.
     *
     * [deferUntilAfterBackup] distinguishes the two callers. The app's own startup passes true: if
     * an agent is live, the start is abandoned and [resumeAfterBackup] will redo it. A service
     * guard passes false, meaning "tell me now whether I may run", because it has to answer the
     * system immediately.
     *
     * The generation check is the part that is easy to get wrong. This method can be called before
     * an agent's `onCreate` has run — the system creates the Application first — so testing
     * `isActive` alone would let a start slip through and then race the agent. Capturing
     * [JamiBackupAgent.generation] first and re-checking it under the lock at the moment of
     * starting closes that window, and also catches an agent that began *and finished* in between,
     * which would otherwise look indistinguishable from no agent at all.
     */
    fun bootstrapDaemon(deferUntilAfterBackup: Boolean = true): Boolean {
        runtimeRequested = true
        val backupGeneration = JamiBackupAgent.generation
        if (JamiBackupAgent.isActive) {
            Log.i(TAG, "bootstrapDaemon: deferred, a backup or restore is in progress")
            return false
        }
        CoroutineScope(Dispatchers.Default).launch {
            val mayStart = synchronized(JamiBackupAgent.runtimeLock) {
                JamiBackupAgent.canStartRuntime(backupGeneration)
            }
            if (!mayStart) {
                Log.i(TAG, "bootstrapDaemon: abandoned, an agent claimed the runtime")
                return@launch
            }
            // A transfer that arrived while the app was not running is applied here, before the
            // daemon opens anything: the staged copy is only published into place with the daemon
            // down, and this is the one moment that is guaranteed.
            applyPendingRestore()
            Log.d(TAG, "Initializing Jami daemon...")
            daemonLifecycle.ensureRunning()
        }
        return true
    }

    /** Pick the daemon back up once an agent is done with the process. */
    internal fun resumeAfterBackup() {
        if (runtimeRequested) bootstrapDaemon()
    }

    private fun applyPendingRestore() {
        try {
            if (AccountDataBackup.hasPending(this)) {
                check(!isDaemonRunning) { "Account restore requires a stopped daemon" }
                AccountDataBackup.applyPending(this)
                Log.i(TAG, "Applied a restored account transfer")
            }
            if (ClientSettingsBackup.hasPending(this)) {
                val store: ClientSettingsStore = getKoin().get()
                if (ClientSettingsBackup.applyPending(this, store)) {
                    Log.i(TAG, "Applied restored client settings")
                }
            }
        } catch (e: Exception) {
            // A restore that cannot be applied must not stop the app from starting: the account
            // that is already on the device is still good.
            Log.e(TAG, "Unable to apply a pending restore", e)
        }
    }

    private val presenceLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            contactService.resumePresence()
        }

        override fun onStop(owner: LifecycleOwner) {
            contactService.suspendPresence()
        }
    }

    override fun onTerminate() {
        super.onTerminate()
        try {
            Log.d(TAG, "Stopping Jami daemon...")
            daemonLifecycle.stop()
        } catch (e: Exception) {
            Log.e(TAG, "Exception during daemon shutdown", e)
        }
    }

    companion object {
        private const val TAG = "JamiApplication"

        /**
         * The application instance, or null when the process is running something that is not this
         * app — which a `BackupAgent` must tolerate rather than assume.
         */
        fun from(context: Context): JamiApplication? =
            context.applicationContext as? JamiApplication
    }
}
