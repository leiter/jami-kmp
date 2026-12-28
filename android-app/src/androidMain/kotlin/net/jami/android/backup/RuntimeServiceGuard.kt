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
package net.jami.android.backup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import net.jami.android.JamiApplication
import net.jami.android.R

/**
 * Lets a service find out whether it may run, and bow out properly when it may not.
 *
 * Ported from the reference client (`cx.ring.backup.RuntimeServiceGuard`). A backup or restore
 * needs the daemon stopped, but the system is free to start any of this app's services while one
 * is in progress — a push arrives, a boot completes, a call comes in. Such a start cannot simply
 * be ignored: a service asked to go foreground must *become* foreground or Android kills the
 * process with `ForegroundServiceDidNotStartInTimeException`, which during a restore would leave
 * the staged data half-applied.
 *
 * So [rejectStart] does the paradoxical thing deliberately: it posts a silent notification, enters
 * the foreground with it, and immediately leaves again. That satisfies the platform contract
 * without showing the user anything, and then stops the service.
 */
internal object RuntimeServiceGuard {
    /**
     * Whether the daemon may be started for this service. False while an agent is live, in which
     * case the caller must [rejectStart] rather than carry on.
     */
    fun canInitialize(context: Context): Boolean =
        JamiApplication.from(context)?.bootstrapDaemon(deferUntilAfterBackup = false) == true

    fun rejectStart(service: Service, startId: Int): Int {
        val notificationManager = service.getSystemService(NotificationManager::class.java)
        val channelId = "backup_restore"
        notificationManager.createNotificationChannel(
            NotificationChannel(
                channelId,
                service.getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW,
            )
        )
        val notification = NotificationCompat.Builder(service, channelId)
            .setSmallIcon(R.drawable.ic_jami_24)
            .setContentTitle(service.getString(R.string.app_name))
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        try {
            val notificationId = service.javaClass.name.hashCode() and Int.MAX_VALUE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                service.startForeground(
                    notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                service.startForeground(notificationId, notification, 0)
            } else {
                service.startForeground(notificationId, notification)
            }
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } catch (exception: RuntimeException) {
            Log.w("RuntimeServiceGuard", "Unable to finish deferred foreground start", exception)
        }
        service.stopSelf(startId)
        return Service.START_NOT_STICKY
    }
}
