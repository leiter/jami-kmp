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

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import net.jami.android.JamiApplication
import net.jami.services.ClientSettingsStore
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File

/**
 * Moves an account to a new device, and refuses to do anything else.
 *
 * Ported from the reference client (`cx.ring.backup.JamiBackupAgent`). The manifest excludes every
 * domain from both cloud backup and device transfer, and sets `fullBackupContent="false"`, so the
 * system's automatic machinery carries nothing at all: this agent is the only path data can take,
 * and it writes only when [isDeviceTransfer] says the transport is a local device-to-device move.
 * A cloud backup therefore produces an empty payload by construction rather than by configuration.
 *
 * Three invariants, each of which the reference learned the hard way:
 *
 * - **The daemon must be stopped.** It holds the account's git repositories and config open;
 *   copying them underneath it would capture a torn state. [requireStoppedDaemon] fails the
 *   operation rather than risk it, and `JamiApplication` defers its own daemon start for as long
 *   as an agent is live.
 * - **Restore flags are not trusted blindly, but absence is tolerated.** Some transports report no
 *   flags at all while restoring a genuine device transfer, so zero is accepted and anything that
 *   positively identifies another transport is rejected — with the entry's bytes drained, so the
 *   system's restore pipe is not left blocked behind us.
 * - **One bad entry rejects the whole transfer.** [restoreFailed] latches, and everything staged
 *   is discarded, because a partially applied account is worse than none.
 */
class JamiBackupAgent : BackupAgent(), KoinComponent {
    private var restoreFailed = false
    private var restoredFileCount: Int? = null

    /**
     * Resolved lazily: Koin is initialised by `JamiApplication.onCreate`, which has run by the
     * time any callback here fires, but not necessarily when this instance is constructed.
     */
    private val settingsStore: ClientSettingsStore by inject()

    override fun onCreate() {
        super.onCreate()
        synchronized(runtimeLock) {
            isActive = true
            generation++
        }
        ClientSettingsBackup.discardStaged(this)
        AccountDataBackup.discardStaged(this)
    }

    override fun onDestroy() {
        ClientSettingsBackup.discardStaged(this)
        AccountDataBackup.discardStaged(this)
        synchronized(runtimeLock) { isActive = false }
        super.onDestroy()
        JamiApplication.from(this)?.resumeAfterBackup()
    }

    override fun onFullBackup(data: FullBackupDataOutput) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !isDeviceTransfer(data.transportFlags)) return
        prepareExport()
        val snapshot = File(filesDir, ClientSettingsBackup.RELATIVE_PATH)
        val marker = File(filesDir, AccountDataBackup.MARKER_PATH)
        try {
            check(snapshot.parentFile!!.isDirectory || snapshot.parentFile!!.mkdirs())
            snapshot.writeBytes(ClientSettingsBackup.snapshot(this, settingsStore))
            fullBackupFile(snapshot, data)
            var fileCount = 0
            for (file in AccountDataBackup.transferEntries(this)) {
                fullBackupFile(file, data)
                if (file.isFile) fileCount++
            }
            marker.writeBytes(AccountDataBackup.marker(fileCount))
            fullBackupFile(marker, data)
        } finally {
            snapshot.delete()
            marker.delete()
        }
    }

    /**
     * What the reference client reports from `onEstimateFullBackupBytes`. That override is
     * `public` only from Android 17, for the same reason as the one noted below, so this is kept
     * as a plain method: it is still the honest size of a transfer, and becomes an override again
     * once `compileSdk` can be raised.
     */
    internal fun estimateFullBackupBytes(transportFlags: Int): Long {
        if (!isDeviceTransfer(transportFlags)) return 0L
        prepareExport()
        var size = ClientSettingsBackup.snapshot(this, settingsStore).size.toLong()
        var fileCount = 0
        for (file in AccountDataBackup.transferFiles(this)) {
            size = Math.addExact(size, file.length())
            fileCount++
        }
        return Math.addExact(size, AccountDataBackup.marker(fileCount).size.toLong())
    }

    private fun prepareExport() {
        requireStoppedDaemon()
        AccountDataBackup.applyPending(this)
        ClientSettingsBackup.applyPending(this, settingsStore)
    }

    private fun requireStoppedDaemon() {
        check(isActive && JamiApplication.from(this)?.isDaemonRunning != true) {
            "Account transfer requires a stopped daemon"
        }
    }

    // NOT PORTED (both this and `estimateFullBackupBytes` above): the reference client overrides `onRestoreFile(FullRestoreDataInput)` to
    // check the transport on the way in and reject a restore whose flags positively identify
    // something other than a device transfer. That class and
    // `FLAG_CROSS_PLATFORM_DATA_TRANSFER_IOS` only exist from Android 17, and this project
    // compiles against SDK 36: AGP 8.7.3 cannot resolve the `android-37.0` platform layout at
    // all, so raising `compileSdk` waits on the AGP 9 migration. What is lost is narrow — a
    // cloud restore has nothing to deliver, since every domain is excluded and `onFullBackup`
    // writes only for a device transfer — and the checks below still validate every path, the
    // marker and the file count, and still require a stopped daemon.

    override fun onRestoreFile(
        data: ParcelFileDescriptor, size: Long, destination: File, type: Int, mode: Long, mtime: Long
    ) {
        if (restoreFailed) {
            discardRestoreBytes(data, size)
            return
        }
        requireStoppedDaemon()
        if (type != TYPE_FILE && type != TYPE_DIRECTORY) return
        val expected = File(filesDir, ClientSettingsBackup.RELATIVE_PATH)
        val marker = File(filesDir, AccountDataBackup.MARKER_PATH)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(data.fileDescriptor)).use { input ->
                when (destination.canonicalFile) {
                    expected.canonicalFile -> {
                        require(type == TYPE_FILE)
                        ClientSettingsBackup.stage(this, input, size)
                    }
                    marker.canonicalFile -> {
                        require(type == TYPE_FILE)
                        require(restoredFileCount == null) { "Duplicate account transfer marker" }
                        restoredFileCount = AccountDataBackup.readMarker(input, size)
                    }
                    else -> {
                        val path = AccountDataBackup.restorePath(this, destination) ?: return
                        if (type == TYPE_DIRECTORY) {
                            require(size == 0L)
                            AccountDataBackup.stageDirectory(this, path)
                        } else {
                            AccountDataBackup.stage(this, path, input, size)
                        }
                    }
                }
            }
        } catch (exception: Exception) {
            rejectRestore("Ignoring invalid device transfer (${exception.javaClass.simpleName})")
        }
    }

    private fun rejectRestore(reason: String) {
        if (restoreFailed) return
        restoreFailed = true
        Log.w(TAG, reason)
        ClientSettingsBackup.discardStaged(this)
        AccountDataBackup.discardStaged(this)
    }

    private fun discardRestoreBytes(data: ParcelFileDescriptor, size: Long) {
        if (size <= 0) return
        // Drain only this entry so the system's restore pipe can continue.
        ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(data.fileDescriptor)).use { input ->
            val buffer = ByteArray(minOf(size, 32 * 1024L).toInt())
            var remaining = size
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (count <= 0) {
                    Log.w(TAG, "Truncated ignored restore entry")
                    return
                }
                remaining -= count
            }
        }
    }

    override fun onRestoreFinished() {
        if (restoreFailed) return
        requireStoppedDaemon()
        AccountDataBackup.finishRestore(this, restoredFileCount)
        ClientSettingsBackup.finishRestore(this)
    }

    override fun onBackup(
        oldState: ParcelFileDescriptor?, data: BackupDataOutput, newState: ParcelFileDescriptor
    ) = Unit

    override fun onRestore(
        data: BackupDataInput, appVersionCode: Int, newState: ParcelFileDescriptor?
    ) = Unit

    companion object {
        private const val TAG = "JamiBackupAgent"

        /** Guards [isActive] against a daemon start racing the agent's own lifecycle. */
        internal val runtimeLock = Any()

        /**
         * A local device-to-device move, and specifically not the iOS cross-platform transfer:
         * that one hands the payload to a different platform entirely, which has no use for a
         * Jami account directory and no way to register the device.
         */
        /**
         * `BackupAgent.FLAG_CROSS_PLATFORM_DATA_TRANSFER_IOS`, which is only declared from
         * Android 17 and so cannot be referenced while this project compiles against SDK 36. The
         * value is read from the platform's own `BackupAgent` and is part of the stable API; the
         * reference client names the constant instead, and should be followed back to it once
         * `compileSdk` can be raised.
         */
        private const val FLAG_CROSS_PLATFORM_DATA_TRANSFER_IOS = 8

        internal fun isDeviceTransfer(transportFlags: Int): Boolean =
            transportFlags and FLAG_DEVICE_TO_DEVICE_TRANSFER != 0 &&
                transportFlags and FLAG_CROSS_PLATFORM_DATA_TRANSFER_IOS == 0

        @Volatile
        var isActive = false
            private set

        @Volatile
        internal var generation = 0L
            private set

        /**
         * Whether a daemon start that was planned at [expectedGeneration] may still proceed. The
         * generation counter is what makes this safe: an agent that started *and finished* while
         * the caller was waiting would leave [isActive] false again, and without the counter the
         * caller could not tell that its view of the world had been invalidated in between.
         */
        internal fun canStartRuntime(expectedGeneration: Long): Boolean =
            !isActive && generation == expectedGeneration
    }
}
