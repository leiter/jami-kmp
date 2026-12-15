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
package net.jami.di

import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.android.ext.koin.androidContext
import net.jami.database.DatabaseDriverFactory
import net.jami.database.JamiDatabase
import net.jami.services.*
import net.jami.services.AndroidPictureInPictureManager
import net.jami.services.CameraService
import net.jami.services.AndroidRingtoneInstaller
import net.jami.services.DaemonBridgeApi
import net.jami.services.JamiTelecomManager
import net.jami.services.PictureInPictureManager
import net.jami.services.expect.AudioRecorderService
import net.jami.services.expect.HardwareService
import net.jami.services.expect.SystemContactsService

/**
 * Android platform module providing Android-specific service implementations.
 *
 * Requires Android Context to be set via `androidContext(context)` in Koin setup.
 *
 * ## Usage
 *
 * ```kotlin
 * // In Application.onCreate()
 * startKoin {
 *     androidContext(this@MyApplication)
 *     modules(jamiModule, platformModule)
 * }
 * ```
 */
actual val platformModule: Module = module {

    // ==================== Daemon Bridge ====================
    // Registered under both types: DaemonBridgeApi (used by services) and
    // DaemonBridge (used by JamiApplication for lifecycle management)

    single { DaemonBridge(androidContext()) }
    single<DaemonBridgeApi> { get<DaemonBridge>() }

    /**
     * Installs the bundled ringtones and points accounts at them. Without it the daemon uses
     * a path compiled into libjami for the official client, which does not exist here, so no
     * ringtone ever plays. See [net.jami.services.AndroidRingtoneInstaller].
     */
    single { AndroidRingtoneInstaller(androidContext(), get()) }

    // ==================== Database ====================

    /**
     * SQLDelight database driver for Android (uses Android SQLite).
     */
    single {
        DatabaseDriverFactory(androidContext()).createDriver()
    }

    /**
     * SQLDelight database instance.
     */
    single {
        JamiDatabase(get())
    }

    // ==================== Platform Services ====================

    /**
     * Android device runtime service.
     * Provides file paths, permissions, and device info using Android Context.
     */
    single<DeviceRuntimeService> {
        AndroidDeviceRuntimeService(androidContext())
    }

    /**
     * Android camera service.
     * Provides Camera2 capture, hardware encoding, and screen sharing via MediaProjection.
     */
    single { CameraService(androidContext()) }

    /**
     * Android hardware service.
     * Provides audio management via AudioManager and delegates video capture to CameraService.
     */
    single { HardwareService(androidContext()) }
    single { AudioRecorderService(androidContext()) }

    /**
     * Exposes the same PictureInPictureManager instance under its concrete Android type
     * so that MainActivity can inject AndroidPictureInPictureManager directly for
     * Activity-lifecycle methods (attachActivity, detachActivity, onPipModeChanged).
     */
    single { get<PictureInPictureManager>() as AndroidPictureInPictureManager }

    /**
     * Telecom API integration — registers Jami as a self-managed PhoneAccount so that
     * calls appear in the system call log and audio routing is handled by the platform.
     */
    single {
        JamiTelecomManager(
            context = androidContext(),
            callService = get()
        )
    }

    /**
     * Android notification service.
     * Uses NotificationManager and NotificationCompat for system notifications.
     * Enforces NotificationSettings via NotificationGuard.
     */
    /**
     * Launcher shortcuts for recent conversations: the long-press menu on the app icon and
     * the direct-share row. Android is the only platform that has them, so it is the only
     * one that binds anything but [net.jami.services.NoConversationShortcuts].
     */
    single<net.jami.services.ConversationShortcutService> {
        val context = androidContext()
        net.jami.services.AndroidConversationShortcuts(
            context,
            tvChannel = if (net.jami.services.isAndroidTv(context)) net.jami.services.AndroidTvHomeChannel(context) else null,
        )
    }

    single<NotificationService> {
        AndroidNotificationService(
            context = androidContext(),
            settingsRepository = get(),
            notificationGuard = get(),
            telecomManager = get(),
            contactService = get(),
            accountService = get(),
            vCardService = get()
        )
    }

    /**
     * History service using SQLDelight.
     */
    single<HistoryService> {
        SqlDelightHistoryService(get())
    }

    /** Client-side settings and drafts; see ClientSettingsStore for why they are not in
     *  daemon account details. */
    single<net.jami.services.ClientSettingsStore> {
        net.jami.services.SqlDelightClientSettingsStore(get())
    }

    /** Durable outbox backing SendQueueService. */
    single<net.jami.services.OutboxStore> {
        net.jami.services.SqlDelightOutboxStore(get())
    }

    /**
     * Preferences service for conversation/app preferences.
     * Persisted via the Settings wrapper.
     */
    single<PreferencesService> {
        SettingsPreferencesService(get())
    }

    /**
     * Android settings using SharedPreferences.
     */
    single {
        Settings(androidContext())
    }

    /**
     * Biometric authentication service.
     * Uses AndroidKeyStore and BiometricPrompt for secure biometric authentication.
     */
    single<BiometricService> {
        BiometricService(androidContext())
    }

    /**
     * System (platform address book) contacts lookup, used to enrich Jami contacts with
     * a display name/photo/phone numbers the user already has stored for them.
     */
    single<SystemContactsService> {
        SystemContactsService(androidContext())
    }

    /**
     * Background sync manager.
     * Manages JamiSyncService foreground service for background conversation sync.
     */
    single {
        SyncManager(androidContext())
    }
}
