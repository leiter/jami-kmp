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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.module.Module
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module
import net.jami.repository.DraftRepository
import net.jami.repository.SettingsRepository
import net.jami.services.*
import net.jami.ui.viewmodel.*

/**
 * Common Koin module providing shared services.
 *
 * This module defines bindings for all cross-platform services.
 * Platform-specific services are provided by [platformModule].
 *
 * ## Usage
 *
 * ```kotlin
 * // In your application entry point
 * startKoin {
 *     modules(jamiModule, platformModule)
 * }
 *
 * // Then inject services
 * val accountService: AccountService by inject()
 * ```
 */
val jamiModule = module {
    // ==================== Coroutine Scope ====================

    /**
     * Application-wide coroutine scope for service operations.
     * Uses SupervisorJob so child coroutine failures don't cancel siblings.
     */
    single<CoroutineScope> {
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    // ==================== Core Services ====================

    /**
     * Account management service.
     */
    single {
        AccountService(
            daemonBridge = get(),
            hardwareService = get(),
            deviceRuntimeService = get(),
            scope = get()
        )
    }

    /**
     * Call handling service.
     * Enforces call settings (video enabled, auto-answer).
     */
    single {
        CallService(
            daemonBridge = get(),
            accountService = get(),
            settingsRepository = get(),
            scope = get()
        )
    }

    /**
     * vCard avatar scaling and disk-cache service.
     * Scales peer/local profile photos to ≤512 px JPEG and caches them under
     * cacheDir so the conversation list never decodes full-resolution images.
     */
    single {
        VCardService(
            deviceRuntimeService = get()
        )
    }

    /**
     * Contact management service.
     */
    single {
        ContactService(
            scope = get(),
            accountService = get(),
            daemonBridge = get(),
            vCardService = get()
        )
    }

    /**
     * Enriches Jami contacts with system address-book data (opt-in "sync system contacts").
     */
    single {
        SystemContactsSyncService(
            contactService = get(),
            systemContactsService = get()
        )
    }

    /**
     * Conversation and messaging service.
     */
    single {
        ConversationFacade(
            historyService = get(),
            callService = get(),
            accountService = get(),
            contactService = get(),
            notificationService = get(),
            hardwareService = get(),
            deviceRuntimeService = get(),
            preferencesService = get(),
            daemonBridge = get(),
            settingsRepository = get(),
            scope = get()
        )
    }

    /**
     * Keeps the daemon running and surfaces it when it is not (start retries, recovery on
     * connectivity, state for the debug screen).
     */
    single {
        DaemonLifecycleService(
            daemonBridge = get(),
            daemonCallbacks = get(),
            scope = get()
        )
    }

    /**
     * Browses the call recordings the daemon writes to its record directory.
     */
    single {
        CallRecordingsService(
            daemonBridge = get()
        )
    }

    /**
     * Peer service discovery and tunnelling (daemon NetworkService API). Android only for now —
     * the Apple bridge has no networkservice interface.
     */
    single {
        PeerServicesService(
            daemonBridge = get()
        )
    }

    /**
     * Certificate pinning and trust (daemon security API), plus the four certificate signals.
     */
    single {
        CertificateService(
            daemonBridge = get()
        )
    }

    /**
     * Collaborative documents (daemon collab API): byte-faithful Y-CRDT transport plus document
     * metadata, and the seven collab signals.
     */
    single {
        CollaborationService(
            daemonBridge = get(),
            accountService = get()
        )
    }

    /**
     * Durable outbox for messages sent before a conversation can deliver them (Phase 4 / F4).
     * Started explicitly at app start (JamiApplication / IOSApplicationHelper).
     */
    single {
        SendQueueService(
            store = get(),
            accountService = get(),
            conversationFacade = get(),
            daemonBridge = get(),
            scope = get()
        )
    }

    // ==================== Daemon Callbacks ====================

    /**
     * Callback orchestrator that routes daemon events to services.
     * Registered under both the concrete type and the DaemonCallbacks interface
     * so JamiApplication can inject it as DaemonCallbacks.
     */
    single {
        DaemonCallbacksImpl(
            accountService = get(),
            callService = get(),
            contactService = get(),
            conversationFacade = get(),
            peerServicesService = get(),
            certificateService = get(),
            collaborationService = get(),
            scope = get()
        )
    }
    single<DaemonCallbacks> { get<DaemonCallbacksImpl>() }

    // ==================== Repositories ====================

    /**
     * Settings repository for daemon-backed settings storage.
     * Settings are stored as JSON in account details and sync via DHT.
     */
    single {
        SettingsRepository(
            daemonBridge = get(),
            store = get(),
            scope = get()
        ).apply {
            // Nothing else calls observeAccount(), and without it the repository has no account
            // to read from or write to: settings would stay in memory for the session only.
            follow(get<AccountService>().currentAccount)
        }
    }

    /**
     * Draft repository for message drafts.
     * Drafts are stored in account details and sync across devices.
     */
    single {
        DraftRepository(
            store = get(),
            scope = get()
        )
    }

    // ==================== Notification Guard ====================

    /**
     * Notification settings enforcement guard.
     * Checks NotificationSettings before showing notifications to enforce:
     * - Global enabled flag
     * - Per-notification-type flags (call, message, request)
     * - Quiet hours
     * - Sound/vibration preferences
     */
    single {
        NotificationGuard(
            settingsRepository = get()
        )
    }

    /**
     * Keeps the launcher's recent-conversation shortcuts in step with the smartlist. Started
     * explicitly at app start, like the send queue; a no-op wherever the platform has no
     * launcher shortcuts.
     */
    single {
        ConversationShortcutPublisher(
            conversationFacade = get(),
            service = get(),
            scope = get()
        )
    }

    /**
     * Extensions (the daemon's plugins): settings and the chat handler list. Only the bridges
     * that override DaemonBridgeApi.supportsExtensions have any; iOS also binds
     * [net.jami.services.BundledExtensions] for the ones shipped inside the app.
     */
    single {
        net.jami.services.ExtensionsService(
            bridge = get(),
            bundled = getOrNull<net.jami.services.BundledExtensions>() ?: net.jami.services.NoBundledExtensions,
        )
    }

    /**
     * Picture-in-Picture manager for video call PiP support.
     */
    single {
        createPictureInPictureManager()
    }

    // ==================== ViewModels ====================

    viewModelFactory { ConversationsViewModel(get(), get(), get(), get(), get(), get(), hardwareService = get()) }
    viewModelFactory { ChatViewModel(get(), get(), get(), get(), get(), get(), vCardService = get(), hardwareService = get(), collaborationService = get()) }
    viewModelFactory { AccountCreationViewModel(get()) }
    viewModelFactory { ImportAccountViewModel(get()) }
    viewModelFactory { LinkDeviceImportViewModel(get()) }
    viewModelFactory { AccountSettingsViewModel(get(), get(), get(), get()) }
    viewModelFactory { AccountSubSettingsViewModel(get(), get()) }
    viewModelFactory { AppSettingsViewModel(get(), get(), get(), get(), isTv = get<DeviceRuntimeService>().isTv) }
    viewModelFactory { PendingRequestsViewModel(get(), get()) }
    viewModelFactory { CallViewModel(get(), get(), get(), get(), get(), get()) }
    viewModelFactory { ContactsViewModel(get(), get()) }
    viewModelFactory { ContactDetailsViewModel(get(), get(), get(), get(), vCardService = get()) }
    viewModelFactory { NewConversationViewModel(get(), get(), get(), get(), get(), vCardService = get()) }
    viewModelFactory { AboutViewModel() }
    viewModelFactory { DebugLogsViewModel(get(), get(), get(), get(), get()) }
    viewModelFactory { RecordingsViewModel(get()) }
    viewModelFactory { ExtensionsViewModel(get(), get()) }
    viewModelFactory { CertificatesViewModel(get(), get()) }
    viewModelFactory { AppViewModel(get(), get()) }
    viewModelFactory { ProfileSetupViewModel(get()) }
    viewModelFactory { LocationSharingViewModel(get(), get()) }
    viewModelFactory { CollabDocumentsViewModel(get(), get(), get()) }
    viewModelFactory { CollabEditorViewModel(get(), get(), deviceRuntimeService = get()) }
}

/**
 * Platform-specific module providing services that vary by platform.
 *
 * Each platform (Android, iOS, macOS, Desktop, Web) provides its own
 * implementation of this module with appropriate service implementations.
 *
 * Services provided:
 * - [DeviceRuntimeService] - File paths, permissions
 * - [HardwareService] - Camera, audio hardware
 * - [NotificationService] - System notifications
 * - [HistoryService] - Database operations
 * - [Settings] - Preferences storage
 */
expect val platformModule: Module
