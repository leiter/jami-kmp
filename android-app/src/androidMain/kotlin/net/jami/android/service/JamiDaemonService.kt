package net.jami.android.service

import net.jami.android.backup.RuntimeServiceGuard
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import net.jami.android.MainActivity
import net.jami.android.R
import net.jami.ui.platform.AppLanguage
import net.jami.ui.platform.LocalPrefKeys
import net.jami.utils.Log

/**
 * Persistent foreground service that keeps the Jami daemon process alive.
 *
 * Started by [BootReceiver] after device reboot and restarted automatically
 * if the OS kills it (START_STICKY). The daemon itself is initialised by
 * [net.jami.android.JamiApplication.onCreate], which runs whenever the
 * process is created — this service's sole job is to prevent the process
 * from being reaped when the UI is not visible.
 *
 * Uses foreground service type SPECIAL_USE on Android 14+ (falling back to DATA_SYNC
 * on older releases). DATA_SYNC is disallowed from a BOOT_COMPLETED receiver on Android 15+,
 * and SPECIAL_USE is the type that honestly describes this service: keeping the P2P daemon
 * reachable when there is no push infrastructure. See
 * `doc/play-console-special-use-justification.md`.
 *
 * Like jami-android-client's DRingService, it is only a *foreground* service (with the persistent
 * notification) while App Settings → "Run in the background" ([LocalPrefKeys.RUN_IN_BACKGROUND])
 * is on; otherwise it runs as a plain started service. The setting is watched, so toggling it
 * shows or removes the notification immediately.
 */
class JamiDaemonService : Service() {

    private val prefs: SharedPreferences by lazy { getSharedPreferences(PREFS_NAME, MODE_PRIVATE) }

    // Held in a field: SharedPreferences keeps listeners weakly.
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == LocalPrefKeys.RUN_IN_BACKGROUND) applyForegroundState(mustStartForeground = false)
    }

    override fun onCreate() {
        super.onCreate()
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand")
        // A backup or restore needs the daemon down, and the system may still start this
        // service meanwhile. Bowing out has to be done properly — see RuntimeServiceGuard.
        if (!RuntimeServiceGuard.canInitialize(this)) return RuntimeServiceGuard.rejectStart(this, startId)
        // A startForegroundService() start obliges startForeground() even if the setting was
        // turned off in between; a sticky restart (null intent) carries no such obligation.
        applyForegroundState(mustStartForeground = intent?.getBooleanExtra(EXTRA_FOREGROUND, false) == true)
        return START_STICKY
    }

    private fun applyForegroundState(mustStartForeground: Boolean) {
        val enabled = isRunInBackgroundEnabled(this)
        try {
            if (enabled || mustStartForeground) startForegroundWithNotification()
            if (!enabled) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            // e.g. ForegroundServiceStartNotAllowedException when re-applied from the background.
            Log.e(TAG, "Unable to update foreground state (runInBackground=$enabled)", e)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Below API 33 the language picked in the app has to be applied to each context. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrapContext(newBase))
    }

    private fun startForegroundWithNotification() {
        createChannel()

        val tapIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_jami_24)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_background_service))
            .setContentIntent(tapIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            // setOngoing is the documented way to ask that this not be swiped away, and it is
            // what the reference's own service notification sets — nothing more. Since Android
            // 13 the platform lets the user dismiss a foreground-service notification anyway;
            // dismissing it does not stop this service, which keeps running until the daemon is
            // shut down. There is no additional flag the reference uses that we do not.
            .setOngoing(true)
            // "Jami is running" on a lock screen tells a passer-by which app is installed, and
            // the reference hides it for that reason (VISIBILITY_SECRET on both the
            // notification and its channel).
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSilent(true)
            .build()

        // Android 15+ blocks dataSync (among others) from a BOOT_COMPLETED receiver, so the
        // pre-34 constant cannot be used on the boot path of a modern release. remoteMessaging
        // is *not* blocked and is the documented fallback if Play review rejects specialUse.
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0

        ServiceCompat.startForeground(this, NOTIF_ID, notification, serviceType)
    }

    private fun createChannel() = ensureChannel(this)

    companion object {
        private const val TAG = "JamiDaemonService"
        private const val EXTRA_FOREGROUND = "net.jami.android.extra.FOREGROUND"

        /** SharedPreferences file behind LocalPrefs on Android (net.jami.services.Settings). */
        private const val PREFS_NAME = "jami_settings"

        fun isRunInBackgroundEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(LocalPrefKeys.RUN_IN_BACKGROUND, LocalPrefKeys.RUN_IN_BACKGROUND_DEFAULT)

        /**
         * Start (or re-evaluate) the service: as a foreground service when "Run in the background"
         * is on, as a plain service otherwise (only allowed while the app is in the foreground).
         */
        fun start(context: Context) {
            val foreground = isRunInBackgroundEnabled(context)
            val intent = Intent(context, JamiDaemonService::class.java)
                .putExtra(EXTRA_FOREGROUND, foreground)
            try {
                if (foreground) ContextCompat.startForegroundService(context, intent)
                else context.startService(intent)
            } catch (e: IllegalStateException) {
                Log.e(TAG, "Unable to start daemon service (foreground=$foreground)", e)
            }
        }

        /**
         * Create the background-service channel, or rename it in the current language: for an
         * existing channel the system takes over only the new name and description.
         *
         * Shared with [PushForegroundService], which posts on the same channel and can start
         * before this service ever has — a push can arrive at a cold process.
         */
        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_background_service),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notif_channel_background_service_descr)
                setShowBadge(false)
                // As the reference's service channel does: the running-in-background notice is
                // not something to show above the lock screen.
                //
                // New installs only. A channel's settings belong to the user once it exists, so
                // this cannot be applied to one already created — the CHANNEL_ID would have to be
                // bumped to v3, which is what the v2 bump did for IMPORTANCE_LOW. Not done here:
                // recreating the channel discards whatever the user has since chosen for it, and
                // that is too much to spend on a lock-screen nicety. `setVisibility` on the
                // notification itself (above) does take effect everywhere.
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
            nm.createNotificationChannel(channel)
        }

        // v2: forces channel recreation at IMPORTANCE_LOW (old channel was created at IMPORTANCE_MIN)
        const val CHANNEL_ID = "jami_daemon_service_v2"
        const val NOTIF_ID = 1
    }
}
