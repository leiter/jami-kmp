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
package net.jami.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import net.jami.ui.platform.AppLanguage
import net.jami.ui.platform.ShippedLocales
import net.jami.ui.platform.AppPermission
import net.jami.ui.platform.PermissionRequesterEffect
import net.jami.ui.platform.rememberBatteryOptimizationState
import net.jami.ui.platform.RingtoneLauncherEffect
import net.jami.ui.platform.appliesLockScreenVisibility
import net.jami.ui.platform.hasRingtonePicker
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.*
import net.jami.di.getViewModel
import net.jami.model.settings.ConnectivityMode
import net.jami.model.settings.ConversationSort
import net.jami.model.settings.NotificationVisibility
import net.jami.ui.components.actions.JamiFilterChip
import net.jami.ui.components.content.JamiSectionTitle
import net.jami.ui.components.content.JamiToggle
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.TvFocusMemory
import net.jami.ui.theme.rememberTvFocusMemory
import net.jami.ui.theme.tvFocusRestorable
import net.jami.ui.viewmodel.AppSettingsViewModel
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/**
 * Application settings screen.
 *
 * Sections:
 * - Appearance: Dark mode, Compact mode, Conversation sort
 * - Privacy: Read receipts, Typing indicators, Block unknown, Block screenshots, Link previews
 * - Notifications: Push, Call, Message, Sound, Vibration, Quiet hours
 * - Calls: Video, Hardware acceleration, Noise suppression, Echo cancellation, Auto-answer
 * - File Transfers: Max auto-accept size (slider), Auto-download WiFi/mobile
 * - System: Start on boot, Run in background
 *
 * @param onBack Called when the user navigates back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSettingsScreen(
    onBack: () -> Unit,
    onNavigateToDebugLogs: () -> Unit = {},
    onNavigateToRecordings: () -> Unit = {},
    onNavigateToExtensions: () -> Unit = {},
) {
    val viewModel = getViewModel<AppSettingsViewModel>()
    val state by viewModel.state.collectAsState()
    val extensionsViewModel = getViewModel<net.jami.ui.viewmodel.ExtensionsViewModel>()
    val extensionsState by extensionsViewModel.state.collectAsState()
    val settingsFocusMemory = rememberTvFocusMemory()

    var showRingtonePicker by remember { mutableStateOf(false) }
    RingtoneLauncherEffect(
        show = showRingtonePicker,
        currentUri = state.ringtone,
        onResult = { uri ->
            showRingtonePicker = false
            if (uri != null) viewModel.updateRingtone(uri)
        },
    )

    // Enabling "Sync system contacts" needs READ_CONTACTS; it may not have been granted
    // during onboarding (e.g. account created via link/import, not the fresh-account wizard).
    // Request it here instead of assuming it was already handled, so the toggle doesn't
    // silently no-op — see doc/TODO.md "Sync system contacts" bug writeup.
    // Android's Doze freezes and eventually kills the daemon process unless the app is exempt
    // from battery optimisation, which no foreground service can substitute for. Reports false
    // on every other platform, where the rows below are simply not shown.
    val battery = rememberBatteryOptimizationState()

    var showLanguagePicker by remember { mutableStateOf(false) }

    var requestContactsPermission by remember { mutableStateOf(false) }
    PermissionRequesterEffect(AppPermission.Contacts, requestContactsPermission) { granted ->
        requestContactsPermission = false
        if (granted) viewModel.toggleSystemContactsSync()
    }

    if (showLanguagePicker) {
        LanguagePickerDialog(
            selected = state.language,
            onSelect = { tag ->
                showLanguagePicker = false
                viewModel.setLanguage(tag)
            },
            onDismiss = { showLanguagePicker = false },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(Res.string.screen_title_app_settings),
                        style = JamiTheme.typography.titleMedium,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(Res.string.content_desc_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = JamiTheme.colors.surface,
                    titleContentColor = JamiTheme.colors.onSurface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            // ==================== Appearance ====================
            JamiSectionTitle(title = stringResource(Res.string.pref_category_appearance))

            JamiToggle(
                label = stringResource(Res.string.pref_darkTheme_title),
                description = stringResource(Res.string.pref_darkTheme_summary),
                checked = state.isDarkTheme,
                onCheckedChange = { viewModel.toggleDarkTheme() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_compactMode_title),
                description = stringResource(Res.string.pref_compactMode_summary),
                checked = state.isCompactMode,
                onCheckedChange = { viewModel.toggleCompactMode() },
            )

            SettingLabelRow(label = stringResource(Res.string.pref_conversationSort_title))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = JamiTheme.spacing.l,
                        vertical = JamiTheme.spacing.xs,
                    ),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                JamiFilterChip(
                    text = stringResource(Res.string.pref_sortLastActivity),
                    selected = state.conversationSort == ConversationSort.LAST_ACTIVITY,
                    onClick = { viewModel.setConversationSort(ConversationSort.LAST_ACTIVITY) },
                )
                JamiFilterChip(
                    text = stringResource(Res.string.pref_sortAlphabetical),
                    selected = state.conversationSort == ConversationSort.ALPHABETICAL,
                    onClick = { viewModel.setConversationSort(ConversationSort.ALPHABETICAL) },
                )
                JamiFilterChip(
                    text = stringResource(Res.string.pref_sortUnreadFirst),
                    selected = state.conversationSort == ConversationSort.UNREAD_FIRST,
                    onClick = { viewModel.setConversationSort(ConversationSort.UNREAD_FIRST) },
                )
            }

            NavigationRow(
                focusMemory = settingsFocusMemory,
                label = stringResource(Res.string.pref_language_title),
                description = if (state.language.isEmpty())
                    stringResource(Res.string.pref_language_system_default)
                else AppLanguage.displayName(state.language),
                onClick = { showLanguagePicker = true },
            )

            HorizontalDivider()

            // ==================== Privacy ====================
            JamiSectionTitle(title = stringResource(Res.string.pref_category_privacy))

            // No app-wide read-receipts toggle: like jami-android-client, receipts are controlled
            // per account by the daemon's Account.sendReadReceipt (Account → Messages).
            JamiToggle(
                label = stringResource(Res.string.pref_typing_title),
                description = stringResource(Res.string.pref_typing_summary),
                checked = state.isTypingIndicators,
                onCheckedChange = { viewModel.toggleTypingIndicators() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_block_unknown),
                description = stringResource(Res.string.pref_block_unknown_description),
                checked = state.isBlockUnknown,
                onCheckedChange = { viewModel.toggleBlockUnknown() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_block_record_title),
                description = stringResource(Res.string.pref_block_record_summary),
                checked = state.isScreenshotBlocking,
                onCheckedChange = { viewModel.toggleScreenshotBlocking() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_link_preview_title),
                description = stringResource(Res.string.pref_link_preview_summary),
                checked = state.isLinkPreview,
                onCheckedChange = { viewModel.toggleLinkPreview() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_namesInNotifications_title),
                description = stringResource(Res.string.pref_namesInNotifications_summary),
                checked = state.isNamesInNotifications,
                onCheckedChange = { viewModel.toggleNamesInNotifications() },
            )

            HorizontalDivider()

            // ==================== Notifications ====================
            JamiSectionTitle(title = stringResource(Res.string.pref_category_notifications))

            JamiToggle(
                label = stringResource(Res.string.pref_pushNotifications_title),
                description = stringResource(Res.string.pref_pushNotifications_summary),
                checked = state.isPushNotifications,
                onCheckedChange = { viewModel.togglePushNotifications() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_call_notifications),
                description = stringResource(Res.string.pref_call_notifications_description),
                checked = state.isCallNotifications,
                onCheckedChange = { viewModel.toggleCallNotifications() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_message_notifications),
                description = stringResource(Res.string.pref_message_notifications_description),
                checked = state.isMessageNotifications,
                onCheckedChange = { viewModel.toggleMessageNotifications() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_notification_sound),
                description = stringResource(Res.string.pref_notification_sound_description),
                checked = state.isNotificationSound,
                onCheckedChange = { viewModel.toggleNotificationSound() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_vibration),
                description = stringResource(Res.string.pref_vibration_description),
                checked = state.isVibration,
                onCheckedChange = { viewModel.toggleVibration() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_quiet_hours),
                description = stringResource(Res.string.pref_quiet_hours_description),
                checked = state.isQuietHours,
                onCheckedChange = { viewModel.toggleQuietHours() },
            )
            // Hidden where there is no picker to open, rather than offered and doing nothing.
            if (hasRingtonePicker) {
                RingtoneRow(
                    label = stringResource(Res.string.pref_ringtone_title),
                    ringtoneUri = state.ringtone,
                    defaultLabel = stringResource(Res.string.pref_ringtone_default),
                    onClick = { showRingtonePicker = true },
                )
            }

            // Only where the platform applies it; see appliesLockScreenVisibility. On iOS the
            // system's own "Show Previews" decides, and this row changed nothing.
            if (appliesLockScreenVisibility) {
                SettingLabelRow(label = stringResource(Res.string.pref_notification_title))
                Text(
                    text = stringResource(Res.string.pref_notification_summary),
                    style = JamiTheme.typography.bodySmall,
                    color = JamiTheme.colors.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
                ) {
                    JamiFilterChip(
                        text = stringResource(Res.string.notification_visibility_private),
                        selected = state.notificationVisibility == NotificationVisibility.PRIVATE,
                        onClick = { viewModel.setNotificationVisibility(NotificationVisibility.PRIVATE) },
                    )
                    JamiFilterChip(
                        text = stringResource(Res.string.notification_visibility_public),
                        selected = state.notificationVisibility == NotificationVisibility.PUBLIC,
                        onClick = { viewModel.setNotificationVisibility(NotificationVisibility.PUBLIC) },
                    )
                    JamiFilterChip(
                        text = stringResource(Res.string.notification_visibility_secret),
                        selected = state.notificationVisibility == NotificationVisibility.SECRET,
                        onClick = { viewModel.setNotificationVisibility(NotificationVisibility.SECRET) },
                    )
                }
            }

            HorizontalDivider()

            // ==================== Connectivity ====================
            JamiSectionTitle(title = stringResource(Res.string.pref_connectivity_title))

            Text(
                text = stringResource(Res.string.pref_connectivity_summary),
                style = JamiTheme.typography.bodySmall,
                color = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                JamiFilterChip(
                    text = stringResource(Res.string.connectivity_local_node_title),
                    selected = state.connectivityMode == ConnectivityMode.LOCAL_NODE,
                    onClick = { viewModel.setConnectivityMode(ConnectivityMode.LOCAL_NODE) },
                )
                JamiFilterChip(
                    text = stringResource(Res.string.connectivity_google_services_title),
                    selected = state.connectivityMode == ConnectivityMode.GOOGLE_SERVICES,
                    onClick = { viewModel.setConnectivityMode(ConnectivityMode.GOOGLE_SERVICES) },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                JamiFilterChip(
                    text = stringResource(Res.string.connectivity_unified_push_title),
                    selected = state.connectivityMode == ConnectivityMode.UNIFIED_PUSH,
                    onClick = { viewModel.setConnectivityMode(ConnectivityMode.UNIFIED_PUSH) },
                )
                JamiFilterChip(
                    text = stringResource(Res.string.connectivity_custom_title),
                    selected = state.connectivityMode == ConnectivityMode.CUSTOM,
                    onClick = { viewModel.setConnectivityMode(ConnectivityMode.CUSTOM) },
                )
            }

            HorizontalDivider()

            // ==================== Calls ====================
            JamiSectionTitle(title = stringResource(Res.string.pref_category_calls))

            JamiToggle(
                label = stringResource(Res.string.pref_video_enabled),
                description = stringResource(Res.string.pref_video_enabled_description),
                checked = state.isVideoEnabled,
                onCheckedChange = { viewModel.toggleVideoEnabled() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_hardware_acceleration),
                description = stringResource(Res.string.pref_hardware_acceleration_description),
                checked = state.isHardwareAcceleration,
                onCheckedChange = { viewModel.toggleHardwareAcceleration() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_noise_suppression),
                description = stringResource(Res.string.pref_noise_suppression_description),
                checked = state.isNoiseSuppression,
                onCheckedChange = { viewModel.toggleNoiseSuppression() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_echo_cancellation),
                description = stringResource(Res.string.pref_echo_cancellation_description),
                checked = state.isEchoCancellation,
                onCheckedChange = { viewModel.toggleEchoCancellation() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_agc_title),
                description = stringResource(Res.string.pref_agc_summary),
                checked = state.isAutomaticGainControl,
                onCheckedChange = { viewModel.toggleAutomaticGainControl() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_proximity_title),
                description = stringResource(Res.string.pref_proximity_summary),
                checked = state.isProximityEnabled,
                onCheckedChange = { viewModel.toggleProximity() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_auto_answer),
                description = stringResource(Res.string.pref_auto_answer_description),
                checked = state.isAutoAnswer,
                onCheckedChange = { viewModel.toggleAutoAnswer() },
            )

            JamiSectionTitle(title = stringResource(Res.string.pref_category_video_settings))

            SettingLabelRow(label = stringResource(Res.string.pref_videoBitrate_title))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                for (value in listOf(0, 64, 128, 256, 512, 1024)) {
                    JamiFilterChip(
                        text = if (value == 0) stringResource(Res.string.pref_option_auto) else "$value kb/s",
                        selected = state.videoBitrate == value,
                        onClick = { viewModel.setVideoBitrate(value) },
                    )
                }
            }

            SettingLabelRow(label = stringResource(Res.string.pref_videoResolution_title))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                for ((label, value) in listOf("480p" to 480, "720p" to 720, "1080p" to 1080)) {
                    JamiFilterChip(
                        text = label,
                        selected = state.videoResolution == value,
                        onClick = { viewModel.setVideoResolution(value) },
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                for ((label, value) in listOf("1440p" to 1440, "4K" to 2160)) {
                    JamiFilterChip(
                        text = label,
                        selected = state.videoResolution == value,
                        onClick = { viewModel.setVideoResolution(value) },
                    )
                }
            }

            HorizontalDivider()

            // ==================== File Transfers ====================
            JamiSectionTitle(title = stringResource(Res.string.pref_category_file_transfers))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(Res.string.pref_max_file_size),
                        style = JamiTheme.typography.bodyMedium,
                        color = JamiTheme.colors.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.pref_max_file_size_value, state.maxAutoAcceptMb),
                        style = JamiTheme.typography.bodySmall,
                        color = JamiTheme.colors.onSurfaceVariant,
                    )
                }
                Slider(
                    value = state.maxAutoAcceptMb.toFloat(),
                    onValueChange = { viewModel.setMaxAutoAcceptMb(it.roundToInt()) },
                    valueRange = 0f..100f,
                    steps = 19, // 5 MB increments: 0, 5, 10, … 100
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            JamiToggle(
                label = stringResource(Res.string.pref_auto_download_wifi),
                description = stringResource(Res.string.pref_auto_download_wifi_description),
                checked = state.isAutoDownloadWifi,
                onCheckedChange = { viewModel.toggleAutoDownloadWifi() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_auto_download_mobile),
                description = stringResource(Res.string.pref_auto_download_mobile_description),
                checked = state.isAutoDownloadMobile,
                onCheckedChange = { viewModel.toggleAutoDownloadMobile() },
            )

            HorizontalDivider()

            // ==================== System ====================
            JamiSectionTitle(title = stringResource(Res.string.pref_category_system))

            JamiToggle(
                label = stringResource(Res.string.pref_startOnBoot_title),
                description = stringResource(Res.string.pref_startOnBoot_summary),
                checked = state.isStartOnBoot,
                onCheckedChange = { viewModel.toggleStartOnBoot() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_persistNotification_title),
                description = stringResource(Res.string.pref_persistNotification_summary),
                checked = state.isRunInBackground,
                onCheckedChange = { checked ->
                    viewModel.toggleRunInBackground()
                    // Turning this on is the moment the exemption starts to matter, and the one
                    // moment the user has said they want Jami alive in the background — so ask
                    // then, instead of hoping they find the row below.
                    if (checked && !battery.isExempt) battery.request()
                },
            )
            if (battery.isSupported) {
                NavigationRow(
                    focusMemory = settingsFocusMemory,
                    label = stringResource(Res.string.pref_batteryOptimization_title),
                    description = stringResource(
                        if (battery.isExempt) Res.string.pref_batteryOptimization_summary_granted
                        else Res.string.pref_batteryOptimization_summary_denied
                    ),
                    onClick = { battery.request() },
                )
            }
            JamiToggle(
                label = stringResource(Res.string.pref_systemDialer_title),
                description = stringResource(Res.string.pref_systemDialer_summary),
                checked = state.isPlaceSystemCalls,
                onCheckedChange = { viewModel.togglePlaceSystemCalls() },
            )
            JamiToggle(
                label = stringResource(Res.string.pref_syncContacts_title),
                description = stringResource(Res.string.pref_syncContacts_summary),
                checked = state.isSystemContactsSync,
                onCheckedChange = { checked ->
                    if (checked) {
                        // Turning on: request permission first, toggle only once granted.
                        requestContactsPermission = true
                    } else {
                        // Turning off never needs the permission.
                        viewModel.toggleSystemContactsSync()
                    }
                },
            )

            HorizontalDivider()

            // ==================== Advanced ====================
            JamiSectionTitle(title = stringResource(Res.string.pref_category_advanced))

            SettingLabelRow(label = stringResource(Res.string.pref_history_limit_title))
            Text(
                text = stringResource(Res.string.pref_history_limit_summary),
                style = JamiTheme.typography.bodySmall,
                color = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = JamiTheme.spacing.l),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                for (value in listOf(0, 30, 90, 365)) {
                    JamiFilterChip(
                        text = if (value == 0) stringResource(Res.string.pref_history_forever)
                        else stringResource(Res.string.pref_days_short, value),
                        selected = state.historyLimitDays == value,
                        onClick = { viewModel.setHistoryLimit(value) },
                    )
                }
            }

            SettingLabelRow(label = stringResource(Res.string.pref_ringing_timeout_title))
            Text(
                text = stringResource(Res.string.pref_ringing_timeout_summary),
                style = JamiTheme.typography.bodySmall,
                color = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = JamiTheme.spacing.l),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                for (seconds in listOf(15, 30, 45, 60)) {
                    JamiFilterChip(
                        text = stringResource(Res.string.pref_seconds_short, seconds),
                        selected = state.ringingTimeoutSeconds == seconds,
                        onClick = { viewModel.setRingingTimeout(seconds) },
                    )
                }
            }

            // ==================== Extensions ====================
            // Only where the daemon runs extensions (Android; iOS with the bundled ones), as the
            // reference's "Extensions" block in its settings: the switch, then the list once on.
            if (extensionsState.supported) {
                HorizontalDivider()
                JamiSectionTitle(title = stringResource(Res.string.pref_category_extensions))
                JamiToggle(
                    label = stringResource(Res.string.pref_enable_extensions_title),
                    description = stringResource(Res.string.pref_enable_extensions_summary),
                    checked = extensionsState.enabled,
                    onCheckedChange = { extensionsViewModel.setEnabled(it) },
                )
                if (extensionsState.enabled) {
                    NavigationRow(
                        focusMemory = settingsFocusMemory,
                        label = stringResource(Res.string.pref_available_extensions_title),
                        description = stringResource(Res.string.pref_available_extensions_summary),
                        onClick = onNavigateToExtensions,
                    )
                }
                HorizontalDivider()
            }

            NavigationRow(
                focusMemory = settingsFocusMemory,
                label = stringResource(Res.string.pref_recordings_title),
                description = stringResource(Res.string.pref_recordings_summary),
                onClick = onNavigateToRecordings,
            )

            NavigationRow(
                focusMemory = settingsFocusMemory,
                label = stringResource(Res.string.pref_debugLogs_title),
                description = stringResource(Res.string.pref_debugLogs_summary),
                onClick = onNavigateToDebugLogs,
            )

            Spacer(Modifier.height(JamiTheme.spacing.xxl))
        }
    }
}

/**
 * A simple label row used above chip groups or sliders that don't fit into [JamiToggle].
 */
@Composable
private fun SettingLabelRow(label: String) {
    Text(
        text = label,
        style = JamiTheme.typography.bodyMedium,
        color = JamiTheme.colors.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = JamiTheme.spacing.l,
                vertical = JamiTheme.spacing.xs,
            ),
    )
}

@Composable
private fun NavigationRow(
    label: String,
    description: String,
    onClick: () -> Unit,
    /** TV: this screen's focus memory, so focus returns to the row after Back (plan_tv A2). */
    focusMemory: TvFocusMemory? = null,
) {
    Row(
        modifier = Modifier
            .then(if (focusMemory != null) Modifier.tvFocusRestorable(focusMemory, label) else Modifier)
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = JamiTheme.typography.bodyLarge,
                color = JamiTheme.colors.onSurface,
            )
            Text(
                text = description,
                style = JamiTheme.typography.bodySmall,
                color = JamiTheme.colors.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = null,
            tint = JamiTheme.colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun RingtoneRow(
    label: String,
    ringtoneUri: String,
    defaultLabel: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = JamiTheme.typography.bodyLarge,
                color = JamiTheme.colors.onSurface,
            )
            Text(
                text = if (ringtoneUri.isEmpty()) defaultLabel
                       else ringtoneUri.substringAfterLast('/'),
                style = JamiTheme.typography.bodySmall,
                color = JamiTheme.colors.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = null,
            tint = JamiTheme.colors.onSurfaceVariant,
        )
    }
}

/**
 * Picks the app's display language from the translations this build actually ships.
 *
 * The list is [ShippedLocales], generated from the resource folders, so it cannot drift from
 * what exists; each language is named in itself ("polski", not "Polish"), which is what
 * someone looking for their own language scans for. "System default" is first and is how the
 * choice is cleared.
 *
 * Where the platform cannot change the language of a running app — everywhere except
 * Android 13+ — the dialog says so rather than leaving the user tapping a setting that
 * appears to do nothing.
 */
@Composable
private fun LanguagePickerDialog(
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = remember { listOf("") + ShippedLocales.tags }
    val systemDefault = stringResource(Res.string.pref_language_system_default)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.pref_language_title)) },
        text = {
            Column {
                if (!AppLanguage.appliesImmediately) {
                    Text(
                        text = stringResource(Res.string.pref_language_restart_required),
                        style = JamiTheme.typography.bodySmall,
                        color = JamiTheme.colors.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = JamiTheme.spacing.s),
                    )
                }
                LazyColumn {
                    items(options, key = { it }) { tag ->
                        val label = if (tag.isEmpty()) systemDefault
                                    else AppLanguage.displayName(tag)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = tag == selected,
                                    role = Role.RadioButton,
                                    onClick = { onSelect(tag) },
                                )
                                .padding(vertical = JamiTheme.spacing.s),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = tag == selected, onClick = null)
                            Spacer(Modifier.width(JamiTheme.spacing.s))
                            Text(text = label, style = JamiTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
        },
    )
}
