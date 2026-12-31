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
package net.jami.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.daemon_failed_body
import jami_kmp.shared.generated.resources.daemon_failed_retry
import jami_kmp.shared.generated.resources.daemon_failed_title
import net.jami.ui.components.actions.JamiButton
import net.jami.ui.theme.JamiTheme
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavType
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import net.jami.ui.components.LocalNavAnimatedVisibilityScope
import net.jami.di.getViewModel
import net.jami.model.Call
import net.jami.model.Uri
import net.jami.services.AccountService
import net.jami.services.CallService
import net.jami.services.NotificationService
import net.jami.ui.screens.*
import net.jami.ui.viewmodel.AppState
import net.jami.ui.viewmodel.AppViewModel
import org.koin.compose.koinInject
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.account_biometric_auth_description
import jami_kmp.shared.generated.resources.biometric_unlock_title
import org.jetbrains.compose.resources.stringResource

/**
 * Extract a navigation argument in a KMP-compatible way.
 */
private fun androidx.navigation.NavBackStackEntry.extractArg(key: String): String {
    return this.savedStateHandle.get<String>(key) ?: ""
}

/**
 * Shows the screen of call [callId]. Another call's screen on top is replaced, not reused: a
 * reused entry keeps its CallViewModel, still bound to the other call. That happens with call
 * waiting (I10), when a second call is answered while the first one's screen is open.
 */
private fun androidx.navigation.NavHostController.showCall(callId: String) {
    val top = currentBackStackEntry
    val onOtherCall = top?.destination?.route == Screen.ViewCall.ROUTE && top.extractArg("callId") != callId
    navigate(Screen.ViewCall.createRoute(callId)) {
        if (onOtherCall) popUpTo(Screen.ViewCall.ROUTE) { inclusive = true }
        launchSingleTop = true
    }
}

/**
 * Main navigation host for the Jami application.
 *
 * Uses a reactive state machine to gate the app on account existence:
 * - Loading: Shows a centered progress indicator during daemon initialization
 * - NoAccounts: Shows the Welcome/onboarding flow
 * - HasAccounts: Shows the main Home flow with all routes
 *
 * Navigation between states is automatic, driven by AccountService.accounts changes.
 */
@Composable
fun JamiNavigation() {
    val appViewModel = getViewModel<AppViewModel>()
    val appState by appViewModel.appState.collectAsState()
    val isLocked by appViewModel.isLocked.collectAsState()

    // appViewModel is scoped to the ViewModelStoreOwner via getViewModel(); onCleared() is
    // invoked automatically when that owner is destroyed, so no manual disposal is needed.

    // Lock when the app goes to background; the composable is recomposed on resume
    // so the lock screen appears before content is visible again.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, appViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                appViewModel.lockIfNeeded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Show the biometric lock screen on top of whatever app state we're in
    if (isLocked && appState is AppState.HasAccounts) {
        val unlockTitle = stringResource(Res.string.biometric_unlock_title)
        val unlockDescription = stringResource(Res.string.account_biometric_auth_description)
        BiometricLockScreen(
            onAuthenticate = { appViewModel.authenticateBiometric(unlockTitle, unlockDescription) },
            onUnlocked = { appViewModel.unlock() },
        )
        return
    }

    when (val state = appState) {
        is AppState.Loading -> LoadingScreen()
        is AppState.DaemonFailed -> DaemonFailedScreen(
            reason = state.reason,
            attempts = state.attempts,
            onRetry = appViewModel::retryDaemonStart,
        )
        is AppState.HasAccounts -> MainNavigation(needsMigration = state.needsMigration)
        else -> OnboardingNavigation(appViewModel)
    }
}

@Composable
private fun LoadingScreen() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator()
    }
}

/**
 * Shown when the daemon gave up starting. Before this the app sat on [LoadingScreen]'s spinner
 * indefinitely and said nothing at all — the failure existed, in `DaemonLifecycleState.Failed`,
 * but only the debug log ever read it.
 *
 * The reason is the daemon's own words and is not translated. It is shown anyway: on the device
 * where this was found it read "dlopen failed: library libaaudio.so not found", which is the
 * whole diagnosis, and withholding it would leave a user with nothing to report.
 */
@Composable
private fun DaemonFailedScreen(reason: String, attempts: Int, onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().padding(JamiTheme.spacing.xl),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(JamiTheme.spacing.m),
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = JamiTheme.colors.error,
                modifier = Modifier.size(48.dp),
            )
            Text(
                text = stringResource(Res.string.daemon_failed_title),
                style = JamiTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(Res.string.daemon_failed_body, attempts),
                style = JamiTheme.typography.bodyMedium,
                color = JamiTheme.colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (reason.isNotBlank()) {
                Text(
                    text = reason,
                    style = JamiTheme.typography.bodySmall,
                    color = JamiTheme.colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            JamiButton(
                text = stringResource(Res.string.daemon_failed_retry),
                onClick = onRetry,
            )
        }
    }
}

@Composable
private fun OnboardingNavigation(appViewModel: AppViewModel) {
    val navController = rememberNavController()
    OpenImportOnArchive(navController)

    NavHost(
        navController = navController,
        startDestination = Screen.Welcome.route,
        enterTransition = { navEnter() },
        exitTransition = { navExit() },
        popEnterTransition = { navPopEnter() },
        popExitTransition = { navPopExit() },
    ) {
        screen(Screen.Welcome.route) {
            WelcomeScreen(
                onCreateAccount = {
                    appViewModel.startOnboarding()
                    navController.navigate(Screen.CreateAccount.route)
                },
                onImportAccount = {
                    appViewModel.startOnboarding()
                    navController.navigate(Screen.ImportAccount.route)
                },
                onLinkDevice = {
                    appViewModel.startOnboarding()
                    navController.navigate(Screen.LinkDeviceImport.route)
                },
            )
        }

        screen(Screen.CreateAccount.route) {
            CreateAccountScreen(
                onBack = {
                    appViewModel.finishOnboarding()
                    navController.popBackStack()
                },
                onAccountCreated = {
                    navController.navigate(Screen.ProfileSetup.route) {
                        popUpTo(Screen.CreateAccount.route) { inclusive = true }
                    }
                },
            )
        }

        screen(Screen.ProfileSetup.route) {
            ProfileSetupScreen(
                onSkip = {
                    navController.navigate(Screen.AccountSummary.route) {
                        popUpTo(Screen.ProfileSetup.route) { inclusive = true }
                    }
                },
                onComplete = {
                    navController.navigate(Screen.AccountSummary.route) {
                        popUpTo(Screen.ProfileSetup.route) { inclusive = true }
                    }
                },
            )
        }

        screen(Screen.AccountSummary.route) {
            AccountSummaryScreen(
                onContinue = {
                    appViewModel.finishOnboarding()
                },
            )
        }

        screen(Screen.ImportAccount.route) {
            ImportAccountScreen(
                onBack = {
                    appViewModel.finishOnboarding()
                    navController.popBackStack()
                },
                onImported = {
                    appViewModel.finishOnboarding()
                },
            )
        }

        screen(Screen.LinkDeviceImport.route) {
            LinkDeviceImportScreen(
                onBack = {
                    appViewModel.finishOnboarding()
                    navController.popBackStack()
                },
                onSuccess = {
                    navController.navigate(Screen.ProfileSetup.route) {
                        popUpTo(Screen.LinkDeviceImport.route) { inclusive = true }
                    }
                },
            )
        }
    }
}

@Composable
private fun MainNavigation(needsMigration: Boolean) {
    val navController = rememberNavController()
    val callService: CallService = koinInject()
    val accountService: AccountService = koinInject()
    val notificationService: NotificationService = koinInject()

    // Track whether the migration dialog has been dismissed this session
    var migrationDismissed by remember { mutableStateOf(false) }

    if (needsMigration && !migrationDismissed) {
        val migrationAccountId = remember {
            accountService.accounts.value.firstOrNull { it.needsMigration }?.accountId
        }
        if (migrationAccountId != null) {
            MigrationDialog(
                accountId = migrationAccountId,
                onMigrated = { migrationDismissed = true },
                onDismiss = { migrationDismissed = true },
            )
        }
    }

    // Navigate to the call screen when a RINGING incoming call arrives.
    //
    // We use callUpdates (SharedFlow) rather than currentCalls (StateFlow) here because
    // StateFlow deduplicates by equality. Call is a plain class with reference equality,
    // so when the daemon fires CONNECTING → RINGING the same Call object is mutated
    // in-place: updateCurrentCalls() produces [sameRef] == [sameRef], the StateFlow
    // never re-emits, and the LaunchedEffect would be silently skipped. callUpdates is
    // a SharedFlow that never deduplicates, so every state change reaches us.
    LaunchedEffect(Unit) {
        callService.callUpdates.collect { call ->
            if (call.isIncoming && call.callStatus == Call.CallStatus.RINGING) {
                val callId = call.daemonId ?: return@collect
                // Not while a call screen is already up — either of them, which is why this
                // tests "call/" and not just the incoming route "call/view/".
                //
                // A member joining a group call reaches the host as an ordinary incoming call,
                // 650ms before the daemon attaches it to the conference, so there is nothing on
                // it yet to recognise a joiner by. The host was sitting on the outgoing call
                // screen ("call/…"), which this guard did not cover, so every join threw the
                // host off its own conference and onto a 1:1 screen for the joiner — showing
                // their raw 40-hex Jami ID in place of the group (two phones, 2026-12-31).
                //
                // Hijacking a call in progress to present another one is wrong even when it is
                // a real second caller. Answering one is still handled, by `showCall` from the
                // incoming screen (call waiting, I10) — that is a user's choice, not this.
                if (navController.currentDestination?.route?.startsWith("call/") != true) {
                    navController.navigate(Screen.ViewCall.createRoute(callId)) {
                        launchSingleTop = true
                    }
                }
            }
        }
    }

    // On the first non-empty emission, navigate to any already-ongoing call — handles the
    // case where the app is reopened while a call is in progress (process kill, swipe away,
    // etc.). After this one-shot check we do not force the user back to the call screen if
    // they intentionally navigated away.
    val currentCalls by callService.currentCalls.collectAsState()
    var initialActiveCallChecked by remember { mutableStateOf(false) }
    LaunchedEffect(currentCalls) {
        if (!initialActiveCallChecked && currentCalls.isNotEmpty()) {
            initialActiveCallChecked = true
            val active = currentCalls.firstOrNull {
                it.callStatus == Call.CallStatus.CURRENT || it.callStatus == Call.CallStatus.HOLD
            }
            if (active != null) {
                val callId = active.daemonId ?: return@LaunchedEffect
                if (navController.currentDestination?.route?.startsWith("call/view/") != true) {
                    navController.navigate(Screen.ViewCall.createRoute(callId)) {
                        launchSingleTop = true
                    }
                }
            }
        }
    }

    OpenImportOnArchive(navController)

    // Navigate when a notification tap (VIEW_CALL / ACCEPT from notification) requests it.
    val pendingCallNavId by callService.pendingCallNavId.collectAsState()
    LaunchedEffect(pendingCallNavId) {
        val callId = pendingCallNavId ?: return@LaunchedEffect
        callService.consumePendingCallNavId()
        navController.showCall(callId)
    }

    // Navigate to SharePicker when an ACTION_SEND / ACTION_SEND_MULTIPLE intent arrives.
    val navigateToSharePicker by ShareState.navigateToSharePicker.collectAsState()
    LaunchedEffect(navigateToSharePicker) {
        if (navigateToSharePicker) {
            ShareState.consumeNavSignal()
            navController.navigate(Screen.SharePicker.route) {
                launchSingleTop = true
            }
        }
    }

    // Navigate to Search, pre-filled, when a deep link (ring:/jami:/sip:/tel:) arrives.
    // A launcher shortcut names a conversation the user is already in, so it opens the chat
    // rather than the search box the untrusted deep-link path below lands on.
    val openConversationId by OpenConversationState.conversationId.collectAsState()
    LaunchedEffect(openConversationId) {
        val id = openConversationId ?: return@LaunchedEffect
        val accountId = OpenConversationState.accountId
        OpenConversationState.consume()
        if (accountId != null) {
            // The chat screen reads the current account, and a notification can be for another.
            if (accountId != accountService.currentAccount.value?.accountId) {
                accountService.setCurrentAccountById(accountId)
            }
            // Opening a chat clears its notification only when something in it was unread.
            notificationService.cancelTextNotification(accountId, Uri(Uri.SWARM_SCHEME, id))
        }
        navController.navigate(Screen.Chat(id).route) {
            launchSingleTop = true
        }
    }

    val navigateToSearch by DeepLinkState.navigateToSearch.collectAsState()
    LaunchedEffect(navigateToSearch) {
        if (navigateToSearch) {
            DeepLinkState.consumeNavSignal()
            navController.navigate(Screen.Search.route) {
                launchSingleTop = true
            }
        }
    }

    // No SharedTransitionLayout around the graph (added in 6db96c30 for the thumbnail -> viewer
    // shared element). Its lookahead pass crashed the app on iOS: open a chat a second time,
    // focus the composer, and Compose threw "Place was called on a node which was placed
    // already" from the message list (two-simulator run, 2026-11-26; gone with the layout
    // removed, reproducible with it). With no LocalSharedTransitionScope, sharedMediaElement is
    // a no-op and the viewer opens with the ordinary route transition.
    NavHost(
        navController = navController,
        startDestination = Screen.Home.route,
        enterTransition = { navEnter() },
        exitTransition = { navExit() },
        popEnterTransition = { navPopEnter() },
        popExitTransition = { navPopExit() },
    ) {
        // ==================== Main Screens ====================

        screen(Screen.Home.route) {
            HomeScreen(
                onConversationClick = { id ->
                    navController.navigate(Screen.Chat.createRoute(id))
                },
                onRequestsClick = {
                    navController.navigate(Screen.PendingRequests.route)
                },
                onSearchClick = {
                    navController.navigate(Screen.Search.route)
                },
                onSettingsClick = {
                    navController.navigate(Screen.AccountSettings.route)
                },
                onAppSettingsClick = {
                    navController.navigate(Screen.AppSettings.route)
                },
                onAboutClick = {
                    navController.navigate(Screen.About.route)
                },
                onNewConversation = {
                    navController.navigate(Screen.NewConversation.route)
                },
                onAddAccount = {
                    navController.navigate(Screen.CreateAccount.route)
                },
                onAccountSheet = { sheet ->
                    navController.navigate(Screen.AccountSettings.createRoute(sheet))
                },
            )
        }

        // ==================== Add Account (from account picker) ====================

        // An archive opened from outside while an account exists adds a second one, as the
        // reference's ImportArchiveReceiverActivity does through its account wizard.
        screen(Screen.ImportAccount.route) {
            ImportAccountScreen(
                onBack = { navController.popBackStack() },
                onImported = {
                    navController.navigate(Screen.Home.route) {
                        popUpTo(Screen.Home.route) { inclusive = true }
                    }
                },
            )
        }

        screen(Screen.CreateAccount.route) {
            CreateAccountScreen(
                onBack = { navController.popBackStack() },
                onAccountCreated = {
                    navController.navigate(Screen.ProfileSetup.route) {
                        popUpTo(Screen.CreateAccount.route) { inclusive = true }
                    }
                },
            )
        }

        screen(Screen.ProfileSetup.route) {
            ProfileSetupScreen(
                onComplete = {
                    navController.navigate(Screen.Home.route) {
                        popUpTo(Screen.Home.route) { inclusive = true }
                    }
                },
                onSkip = {
                    navController.navigate(Screen.Home.route) {
                        popUpTo(Screen.Home.route) { inclusive = true }
                    }
                },
            )
        }

        screen(Screen.Search.route) {
            SearchScreen(
                onBack = { navController.popBackStack() },
                onConversationClick = { id ->
                    navController.navigate(Screen.Chat.createRoute(id))
                },
                onQrScanClick = {
                    navController.navigate(Screen.QrScan.route)
                },
                onNewGroupClick = {
                    navController.navigate(Screen.NewConversation.route)
                },
            )
        }

        screen(Screen.QrScan.route) {
            QrScanScreen(
                onBack = { navController.popBackStack() },
                onConversationClick = { id ->
                    navController.navigate(Screen.Chat.createRoute(id)) {
                        popUpTo(Screen.Home.route)
                    }
                },
            )
        }

        // ==================== Chat & Conversation ====================

        screen(
            route = Screen.Chat.ROUTE,
            arguments = listOf(
                navArgument("conversationId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val conversationId = backStackEntry.extractArg("conversationId")
            if (conversationId.isEmpty()) return@screen
            CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
            ChatScreen(
                conversationId = conversationId,
                onBack = { navController.popBackStack() },
                onCallClick = { contactId, isVideo ->
                    navController.navigate(
                        Screen.Call.createRoute(contactId, isVideo, conversationId)
                    )
                },
                onDetailsClick = {
                    navController.navigate(
                        Screen.ConversationDetails.createRoute(conversationId)
                    )
                },
                onShareLocation = {
                    navController.navigate(
                        Screen.LocationSharing.createRoute(conversationId)
                    )
                },
                onImageClick = { filePath, imagePaths ->
                    MediaNavigationState.filePath = filePath
                    MediaNavigationState.imagePaths = imagePaths
                    MediaNavigationState.fileName = ""
                    navController.navigate(Screen.MediaViewer.route)
                },
                onVideoClick = { filePath, fileName ->
                    MediaNavigationState.filePath = filePath
                    MediaNavigationState.fileName = fileName
                    navController.navigate(Screen.VideoPlayer.route)
                },
                onGalleryClick = {
                    navController.navigate(Screen.MediaGallery.createRoute(conversationId))
                },
                onOpenDocument = { accountId, convId, documentId, name ->
                    Screen.CollabEditor.pendingName = name
                    navController.navigate(Screen.CollabEditor.createRoute(accountId, convId, documentId))
                },
            )
            }
        }

        screen(
            route = Screen.CollabEditor.ROUTE,
            arguments = listOf(
                navArgument("accountId") { type = NavType.StringType },
                navArgument("conversationId") { type = NavType.StringType },
                navArgument("documentId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val accountId = backStackEntry.extractArg("accountId")
            val conversationId = backStackEntry.extractArg("conversationId")
            val documentId = backStackEntry.extractArg("documentId")
            if (accountId.isEmpty() || conversationId.isEmpty() || documentId.isEmpty()) return@screen
            val initialName = androidx.compose.runtime.remember(documentId) {
                Screen.CollabEditor.pendingName.also { Screen.CollabEditor.pendingName = "" }
            }
            CollabEditorScreen(
                accountId = accountId,
                conversationId = conversationId,
                documentId = documentId,
                initialName = initialName,
                onBack = { navController.popBackStack() },
            )
        }

        screen(
            route = Screen.MediaGallery.ROUTE,
            arguments = listOf(
                navArgument("conversationId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val conversationId = backStackEntry.extractArg("conversationId")
            if (conversationId.isEmpty()) return@screen
            CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                MediaGalleryScreen(
                    conversationId = conversationId,
                    onBack = { navController.popBackStack() },
                    onImageClick = { filePath, imagePaths ->
                        MediaNavigationState.filePath = filePath
                        MediaNavigationState.imagePaths = imagePaths
                        MediaNavigationState.fileName = ""
                        navController.navigate(Screen.MediaViewer.route)
                    },
                    onVideoClick = { filePath, fileName ->
                        MediaNavigationState.filePath = filePath
                        MediaNavigationState.fileName = fileName
                        navController.navigate(Screen.VideoPlayer.route)
                    },
                )
            }
        }

        screen(
            route = Screen.ConversationDetails.ROUTE,
            arguments = listOf(
                navArgument("conversationId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val conversationId = backStackEntry.extractArg("conversationId")
            if (conversationId.isEmpty()) return@screen
            ConversationDetailsScreen(
                conversationId = conversationId,
                onBack = { navController.popBackStack() },
                // Without this the audio and video buttons on the details screen kept the
                // no-op default and did nothing at all (seen on a device, 2026-12-31).
                onCallClick = { contactId, isVideo ->
                    navController.navigate(
                        Screen.Call.createRoute(contactId, isVideo, conversationId)
                    )
                },
                onOpenDocument = { accountId, convId, documentId, name ->
                    Screen.CollabEditor.pendingName = name
                    navController.navigate(Screen.CollabEditor.createRoute(accountId, convId, documentId))
                },
            )
        }

        screen(
            route = Screen.LocationSharing.ROUTE,
            arguments = listOf(
                navArgument("conversationId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val conversationId = backStackEntry.extractArg("conversationId")
            if (conversationId.isEmpty()) return@screen
            LocationSharingScreen(
                conversationId = conversationId,
                onBack = { navController.popBackStack() },
            )
        }

        // ==================== Call ====================

        screen(
            route = Screen.Call.ROUTE,
            arguments = listOf(
                navArgument("contactId") { type = NavType.StringType },
                navArgument("isVideo") { type = NavType.BoolType },
                navArgument("conversationId") {
                    type = NavType.StringType
                    defaultValue = ""
                },
            ),
        ) { backStackEntry ->
            val contactId = backStackEntry.extractArg("contactId")
            if (contactId.isEmpty()) return@screen
            val isVideo = backStackEntry.savedStateHandle.get<Boolean>("isVideo") ?: false
            CallScreen(
                contactId = contactId,
                isVideo = isVideo,
                conversationId = backStackEntry.extractArg("conversationId"),
                onEnd = { navController.popBackStack() },
            )
        }

        // View an existing in-progress call by daemon call ID (from notification)
        screen(
            route = Screen.ViewCall.ROUTE,
            arguments = listOf(navArgument("callId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val callId = backStackEntry.extractArg("callId")
            if (callId.isEmpty()) return@screen
            IncomingCallScreen(
                callId = callId,
                onEnd = {
                    navController.popBackStack()
                    // Call waiting (I10): a call put on hold for this one is still there.
                    callService.currentCalls.value
                        .firstOrNull { it.daemonId != callId && (it.callStatus == Call.CallStatus.CURRENT || it.callStatus == Call.CallStatus.HOLD) }
                        ?.daemonId
                        ?.let { navController.showCall(it) }
                },
            )
        }

        // ==================== New Conversation ====================

        screen(Screen.NewConversation.route) {
            NewConversationScreen(
                onBack = { navController.popBackStack() },
                onConversationCreated = { id ->
                    navController.navigate(Screen.Chat.createRoute(id)) {
                        popUpTo(Screen.Home.route)
                    }
                },
            )
        }

        // ==================== Settings ====================

        // The pattern also matches the plain route; `open` is for the TV home cards.
        screen(
            Screen.AccountSettings.PATTERN,
            arguments = listOf(navArgument("open") { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { entry ->
            AccountSettingsScreen(
                initialSheet = entry.extractArg("open").ifEmpty { null },
                onBack = { navController.popBackStack() },
                onBlockedContacts = {
                    navController.navigate(Screen.BlockedContacts.route)
                },
                onAccount = { navController.navigate(Screen.AccountSettingsAccount.route) },
                onMedia = { navController.navigate(Screen.AccountSettingsMedia.route) },
                onMessages = { navController.navigate(Screen.AccountSettingsMessages.route) },
                onAdvanced = { navController.navigate(Screen.AccountSettingsAdvanced.route) },
            )
        }

        screen(Screen.AccountSettingsMedia.route) {
            AccountMediaSettingsScreen(onBack = { navController.popBackStack() })
        }

        screen(Screen.AccountSettingsMessages.route) {
            AccountMessagesSettingsScreen(onBack = { navController.popBackStack() })
        }

        screen(Screen.AccountSettingsAdvanced.route) {
            AccountAdvancedSettingsScreen(
                onBack = { navController.popBackStack() },
                onCertificates = { navController.navigate(Screen.AccountSettingsCertificates.route) },
            )
        }

        screen(Screen.AccountSettingsCertificates.route) {
            CertificatesScreen(onBack = { navController.popBackStack() })
        }

        screen(Screen.AccountSettingsAccount.route) {
            AccountDetailsSettingsScreen(
                onBack = { navController.popBackStack() },
                onBlockedContacts = { navController.navigate(Screen.BlockedContacts.route) },
            )
        }

        screen(Screen.AppSettings.route) {
            AppSettingsScreen(
                onBack = { navController.popBackStack() },
                onNavigateToDebugLogs = { navController.navigate(Screen.DebugLogs.route) },
                onNavigateToRecordings = { navController.navigate(Screen.Recordings.route) },
            )
        }

        screen(Screen.DebugLogs.route) {
            DebugLogsScreen(
                onBack = { navController.popBackStack() },
            )
        }
        screen(Screen.Recordings.route) {
            RecordingsScreen(
                onBack = { navController.popBackStack() },
            )
        }

        screen(Screen.BlockedContacts.route) {
            BlockedContactsScreen(
                onBack = { navController.popBackStack() },
            )
        }

        screen(Screen.PendingRequests.route) {
            PendingRequestsScreen(
                onBack = { navController.popBackStack() },
                onConversationOpened = { conversationId ->
                    navController.navigate(Screen.Chat.createRoute(conversationId)) {
                        popUpTo(Screen.PendingRequests.route) { inclusive = true }
                    }
                },
            )
        }

        // ==================== About ====================

        screen(Screen.About.route) {
            AboutScreen(
                onBack = { navController.popBackStack() },
            )
        }

        // ==================== Media Viewer ====================

        // ==================== Share Picker ====================

        screen(Screen.SharePicker.route) {
            SharePickerScreen(
                onConversationClick = { id ->
                    navController.navigate(Screen.Chat.createRoute(id)) {
                        // Pop SharePicker off the back stack so Back from Chat returns to Home
                        popUpTo(Screen.SharePicker.route) { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }

        // ==================== Media Viewer ====================

        screen(Screen.MediaViewer.route) {
            CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                MediaViewerScreen(
                    filePath = MediaNavigationState.filePath,
                    imagePaths = MediaNavigationState.imagePaths,
                    onBack = { navController.popBackStack() },
                )
            }
        }

        // ==================== Video Player ====================

        screen(Screen.VideoPlayer.route) {
            VideoPlayerScreen(
                filePath = MediaNavigationState.filePath,
                fileName = MediaNavigationState.fileName,
                onBack = { navController.popBackStack() },
            )
        }
    }
}

/** Opens the import screen while an archive from outside is waiting ([ImportArchiveState]). */
@Composable
private fun OpenImportOnArchive(navController: androidx.navigation.NavHostController) {
    val pendingArchive by ImportArchiveState.pendingPath.collectAsState()
    LaunchedEffect(pendingArchive) {
        if (pendingArchive == null) return@LaunchedEffect
        navController.navigate(Screen.ImportAccount.route) { launchSingleTop = true }
    }
}
