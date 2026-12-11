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

import net.jami.model.ConfigKey
import net.jami.utils.Log
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager

/**
 * Points accounts without a usable ringtone at the one in the app bundle — Android's
 * AndroidRingtoneInstaller.repairAccounts, minus the copying: the bundle is already on disk and
 * readable inside the sandbox. The daemon's built-in default on macOS is
 * /usr/local/share/jami/ringtones/default.opus ("is not a valid file" at every account load), so
 * an incoming call rang silently.
 *
 * A ringtone the user chose is left alone, because its file exists ([RingtonePolicy]).
 */
internal object MacOSRingtones {
    private const val TAG = "MacOSRingtones"

    private val defaultRingtone: String?
        get() = NSBundle.mainBundle.resourcePath
            ?.let { "$it/${RingtonePolicy.RINGTONE_DIR}/${RingtonePolicy.DEFAULT_RINGTONE_FILE}" }

    fun repairAccounts(daemonBridge: DaemonBridgeApi) {
        val fileManager = NSFileManager.defaultManager
        val default = defaultRingtone?.takeIf { fileManager.fileExistsAtPath(it) } ?: run {
            Log.w(TAG, "No ringtone in the app bundle; not repairing accounts")
            return
        }
        for (accountId in daemonBridge.getAccountList()) {
            try {
                val details = daemonBridge.getAccountDetails(accountId)
                val configured = details[ConfigKey.RINGTONE_PATH.key]
                if (!RingtonePolicy.needsDefaultRingtone(configured) { fileManager.fileExistsAtPath(it) }) continue
                daemonBridge.setAccountDetails(
                    accountId,
                    details + mapOf(
                        ConfigKey.RINGTONE_PATH.key to default,
                        ConfigKey.RINGTONE_ENABLED.key to "true",
                    ),
                )
                Log.i(TAG, "Account $accountId ringtone was '$configured', set to $default")
            } catch (e: Exception) {
                Log.w(TAG, "Unable to set the ringtone for account $accountId: $e")
            }
        }
    }
}
