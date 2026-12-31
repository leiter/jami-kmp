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

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.*
import androidx.compose.ui.platform.testTag
import net.jami.ui.components.container.JamiModalSheet
import net.jami.ui.TestTags
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import net.jami.di.getViewModel
import net.jami.ui.components.content.AvatarSize
import net.jami.ui.components.content.JamiAvatar
import net.jami.ui.components.content.toAvatarPresence
import net.jami.ui.components.content.JamiBadge
import net.jami.ui.components.content.PresenceStatus
import net.jami.ui.components.notification.ConnectivityBannerStrip
import androidx.compose.foundation.shape.CircleShape
import net.jami.ui.navigation.Screen
import net.jami.ui.screens.tv.TvHomeScreen
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.LocalFormFactor
import net.jami.ui.theme.rememberTvFocusMemory
import net.jami.ui.theme.tvFocusHighlight
import net.jami.ui.theme.tvFocusRestorable
import net.jami.ui.components.actions.JamiFilterChip
import net.jami.ui.components.notification.JamiAlertDialog
import net.jami.ui.viewmodel.AccountItem
import net.jami.ui.viewmodel.ConversationFilter
import net.jami.ui.viewmodel.ConversationItem
import net.jami.ui.viewmodel.ConversationsViewModel
import net.jami.ui.viewmodel.PendingRequestItem
import net.jami.ui.components.content.conversationDisplayName
import net.jami.ui.utils.compactAgeLabel

/**
 * Main home screen displaying the conversation list.
 *
 * Layout:
 * - Top: Search bar row with current user avatar, search placeholder, overflow menu
 * - Content: LazyColumn of conversation items
 * - FAB: "New conversation" button
 *
 * Uses [ConversationsViewModel] for conversation list state.
 *
 * @param onConversationClick Called when a conversation item is tapped.
 * @param onSearchClick Called when the search area is tapped.
 * @param onSettingsClick Called when "Account Settings" is selected from the menu.
 * @param onAppSettingsClick Called when "App Settings" is selected from the menu.
 * @param onAboutClick Called when "About" is selected from the menu.
 * @param onNewConversation Called when the FAB is tapped.
 * @param onRequestsClick Called when the pending requests banner is tapped.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onConversationClick: (String) -> Unit,
    onSearchClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onAppSettingsClick: () -> Unit,
    onAboutClick: () -> Unit,
    onNewConversation: () -> Unit,
    onRequestsClick: () -> Unit = {},
    onAddAccount: () -> Unit = {},
    /** TV account cards: open account settings with this sheet ([Screen.AccountSettings]). */
    onAccountSheet: (String) -> Unit = {},
) {
    val viewModel = getViewModel<ConversationsViewModel>()
    val state by viewModel.state.collectAsState()
    if (LocalFormFactor.current == FormFactor.Tv) {
        TvHomeScreen(
            state = state,
            onConversationClick = onConversationClick,
            onSearchClick = onSearchClick,
            onAppSettingsClick = onAppSettingsClick,
            onEditProfile = onSettingsClick,
            onLinkDevice = { onAccountSheet(Screen.AccountSettings.OPEN_LINK_DEVICE) },
            onShareAccount = { onAccountSheet(Screen.AccountSettings.OPEN_SHARE) },
            onAcceptRequest = { item ->
                viewModel.acceptRequest(item)
                onConversationClick(item.conversationUri.rawRingId)
            },
            onDeclineRequest = viewModel::discardRequest,
            onBlockRequest = viewModel::blockRequest,
        )
        return
    }
    var menuExpanded by remember { mutableStateOf(false) }
    // TV: the conversation a remote user opened gets focus back on return (doc/plan_tv.md, A2).
    val focusMemory = rememberTvFocusMemory()
    val requestFocusMemory = rememberTvFocusMemory()
    var showAccountPicker by remember { mutableStateOf(false) }
    // Destructive row actions (swipe or long-press menu) route through a confirm dialog.
    var pendingDelete by remember { mutableStateOf<ConversationItem?>(null) }
    var pendingBlock by remember { mutableStateOf<ConversationItem?>(null) }
    // "Delete contact" is the only way to make a 1:1 go for good; the Delete above only leaves it
    // and the daemon starts a replacement. Offered for 1:1s only -- a group has no single contact.
    var pendingDeleteContact by remember { mutableStateOf<ConversationItem?>(null) }

    Scaffold(
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onNewConversation,
                icon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Chat,
                        contentDescription = null,
                        tint = JamiTheme.colors.onAccent,
                    )
                },
                text = {
                    Text(
                        text = stringResource(Res.string.action_new_conversation),
                        color = JamiTheme.colors.onAccent,
                    )
                },
                containerColor = JamiTheme.colors.accent,
                contentColor = JamiTheme.colors.onAccent,
            )
        },
        floatingActionButtonPosition = FabPosition.End,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // Above the search bar: why nothing picked from this list will reach anyone.
            state.connectivityBanner?.let { ConnectivityBannerStrip(it) }

            // Search bar row
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = JamiTheme.spacing.l,
                        vertical = JamiTheme.spacing.s,
                    ),
                shape = RoundedCornerShape(JamiTheme.radius.full),
                color = JamiTheme.colors.surfaceVariant,
            ) {
                val searchDesc = stringResource(Res.string.content_desc_search_conversations)
                Row(
                    // Not clickable itself: the search target is the placeholder between the
                    // avatar and the overflow button. A clickable row merged all three into one
                    // node, and on iOS an accessibility element cannot expose children, so
                    // VoiceOver could reach neither the account picker nor the menu
                    // (two-simulator run, 2026-11-26).
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = JamiTheme.spacing.m,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Current user avatar — tapping opens account picker
                    val selectAccountDesc = stringResource(Res.string.searchbar_navigation_account)
                    Box(
                        modifier = Modifier
                            // No ripple on purpose (indication = null), so the app-wide TV
                            // indication never reaches it: highlight it explicitly.
                            .tvFocusHighlight(CircleShape)
                            .clickable(
                                onClick = { showAccountPicker = true },
                                indication = null,
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            )
                            // Merge so the tappable node itself carries the avatar's label and
                            // presence; on its own the clickable Box is an unnamed control.
                            .semantics(mergeDescendants = true) { role = Role.Button }
                    ) {
                        JamiAvatar(
                            // The account's own name (same fallback chain as the account
                            // picker), so a profile without a photo shows its initial. Was
                            // "Me", which gave every account an "M".
                            displayName = state.accounts.firstOrNull { it.isCurrentAccount }?.displayName.orEmpty(),
                            avatarBytes = state.currentAccountAvatarBytes,
                            size = AvatarSize.Small,
                            showPresence = true,
                            presenceStatus = state.accountPresence.toAvatarPresence(),
                            contentDescription = selectAccountDesc,
                        )
                    }

                    Spacer(Modifier.width(JamiTheme.spacing.m))

                    // Search placeholder: the tap target, as tall as the menu button beside it
                    // so the bar keeps its height. Labelled, so a reader hears "Search
                    // conversations" rather than the placeholder text.
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clickable { onSearchClick() }
                            .semantics {
                                role = Role.Button
                                contentDescription = searchDesc
                            }
                            .testTag(TestTags.SEARCH_BAR),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(Res.string.placeholder_search),
                            style = JamiTheme.typography.bodyMedium,
                            color = JamiTheme.colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }

                    // Overflow menu
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = stringResource(Res.string.content_desc_menu),
                                tint = JamiTheme.colors.onSurfaceVariant,
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.screen_title_account_settings)) },
                                onClick = {
                                    menuExpanded = false
                                    onSettingsClick()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.menu_app_settings)) },
                                onClick = {
                                    menuExpanded = false
                                    onAppSettingsClick()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.screen_title_about)) },
                                onClick = {
                                    menuExpanded = false
                                    onAboutClick()
                                },
                            )
                        }
                    }
                }
            }

            // Filter chips.
            //
            // A LazyRow, not a Row, because five of these do not fit across a phone and a
            // fixed Row has nowhere to put the overflow: it squeezes the last chip instead.
            // Measured on 2026-12-28, once the Feeds chip made five of them — "Anfragen"
            // came out 90x79 on the Pixel 7a, wrapped onto two lines, and 29x337 on the
            // Pixel 2, a vertical sliver one character wide, because that device runs at
            // font scale 1.15. Both were unreadable, and neither was visible in a
            // centre-point dump. SearchScreen's chip row is a LazyRow for the same reason.
            //
            // The horizontal inset is contentPadding rather than a Modifier.padding, so it
            // belongs to the scrolled content: with it on the modifier the first and last
            // chips disappear under the inset instead of scrolling clear of it.
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = JamiTheme.spacing.xs),
                contentPadding = PaddingValues(horizontal = JamiTheme.spacing.l),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                item {
                    JamiFilterChip(
                        text = stringResource(Res.string.filter_all),
                        selected = state.activeFilter == ConversationFilter.ALL,
                        onClick = { viewModel.setFilter(ConversationFilter.ALL) },
                    )
                }
                item {
                    JamiFilterChip(
                        text = stringResource(Res.string.filter_unread),
                        selected = state.activeFilter == ConversationFilter.UNREAD,
                        onClick = { viewModel.setFilter(ConversationFilter.UNREAD) },
                    )
                }
                item {
                    JamiFilterChip(
                        text = stringResource(Res.string.filter_groups),
                        selected = state.activeFilter == ConversationFilter.GROUPS,
                        onClick = { viewModel.setFilter(ConversationFilter.GROUPS) },
                    )
                }
                // Only once there is a feed to filter to, or while it is the active filter: an
                // empty chip would be a dead end for everyone who does not use feeds. The
                // Requests chip below follows the same rule.
                if (state.hasFeeds || state.activeFilter == ConversationFilter.FEEDS) {
                    item {
                        JamiFilterChip(
                            text = stringResource(Res.string.conversation_filter_feeds),
                            selected = state.activeFilter == ConversationFilter.FEEDS,
                            onClick = { viewModel.setFilter(ConversationFilter.FEEDS) },
                        )
                    }
                }
                if (state.pendingRequests > 0 || state.activeFilter == ConversationFilter.REQUESTS) {
                    item {
                        val requestsLabel = if (state.pendingRequests > 0)
                            "${stringResource(Res.string.filter_requests)} (${state.pendingRequests})"
                        else
                            stringResource(Res.string.filter_requests)
                        JamiFilterChip(
                            text = requestsLabel,
                            selected = state.activeFilter == ConversationFilter.REQUESTS,
                            onClick = { viewModel.setFilter(ConversationFilter.REQUESTS) },
                        )
                    }
                }
            }

            // Pending requests banner — hidden when the Requests filter chip is active
            if (state.pendingRequests > 0 && state.activeFilter != ConversationFilter.REQUESTS) {
                val invitationsText = pluralStringResource(
                    Res.plurals.content_desc_pending_invitations,
                    state.pendingRequests,
                    state.pendingRequests,
                )
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onRequestsClick() }
                        .semantics(mergeDescendants = true) { role = Role.Button }
                        .testTag(TestTags.PENDING_REQUESTS_BANNER)
                        .padding(
                            horizontal = JamiTheme.spacing.l,
                            vertical = JamiTheme.spacing.xs,
                        ),
                    color = JamiTheme.colors.accent.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(JamiTheme.radius.m),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = JamiTheme.spacing.m,
                                vertical = JamiTheme.spacing.m,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            // Was an English string built with a trailing "s" in source, which
                            // neither translated nor pluralised correctly in any locale.
                            text = invitationsText,
                            style = JamiTheme.typography.titleSmall,
                            color = JamiTheme.colors.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = JamiTheme.colors.primary,
                        )
                    }
                }
            }

            // Conversation list (or inline pending requests when the Requests chip is active)
            if (state.activeFilter == ConversationFilter.REQUESTS) {
                if (state.pendingRequestItems.isEmpty() && !state.isLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(Res.string.home_no_pending_requests),
                            style = JamiTheme.typography.bodyLarge,
                            color = JamiTheme.colors.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(state.pendingRequestItems, key = { it.conversationUri.uri }) { item ->
                            PendingRequestRow(
                                item = item,
                                modifier = Modifier.tvFocusRestorable(
                                    requestFocusMemory,
                                    item.conversationUri.uri,
                                    initial = item == state.pendingRequestItems.firstOrNull(),
                                ),
                                onAccept = {
                                    viewModel.acceptRequest(item)
                                    onConversationClick(item.conversationUri.rawRingId)
                                },
                                onRefuse = { viewModel.discardRequest(item) },
                                onBlock = { viewModel.blockRequest(item) },
                            )
                            HorizontalDivider(color = JamiTheme.colors.outline.copy(alpha = 0.5f))
                        }
                    }
                }
            } else if (state.conversations.isEmpty() && !state.isLoading) {
                // Empty state
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    // Centre the text itself, not only the block: a hint that wraps onto two
                    // lines (German) was left-aligned inside its centred box.
                    Column(
                        modifier = Modifier.padding(horizontal = JamiTheme.spacing.xl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(Res.string.home_no_conversation_title),
                            style = JamiTheme.typography.titleMedium,
                            color = JamiTheme.colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(JamiTheme.spacing.s))
                        Text(
                            text = stringResource(Res.string.home_no_conversation_hint),
                            style = JamiTheme.typography.bodyMedium,
                            color = JamiTheme.colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(
                        items = state.conversations,
                        key = { it.id },
                    ) { conversation ->
                        // Swipe-end-to-start arms a delete confirmation rather than deleting
                        // immediately; confirmValueChange returns false so the row snaps back
                        // and the actual removal happens only after the user confirms.
                        val dismissState = rememberSwipeToDismissBoxState(
                            confirmValueChange = { value ->
                                if (value == SwipeToDismissBoxValue.EndToStart) {
                                    pendingDelete = conversation
                                }
                                false
                            }
                        )
                        // One light tick as the swipe crosses the point where releasing asks to
                        // delete, as the reference ticks for its list swipes (ActionHelper).
                        val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                        LaunchedEffect(dismissState.targetValue) {
                            if (dismissState.targetValue == SwipeToDismissBoxValue.EndToStart) {
                                haptics.performHapticFeedback(
                                    androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate
                                )
                            }
                        }

                        SwipeToDismissBox(
                            // The list re-sorts whenever a message arrives, and a pinned or
                            // muted row jumps too. Without this the row teleports to its new
                            // position between frames; with it, it travels there.
                            modifier = Modifier.animateItem(),
                            state = dismissState,
                            backgroundContent = {
                                val color by animateColorAsState(
                                    when (dismissState.targetValue) {
                                        SwipeToDismissBoxValue.EndToStart -> JamiTheme.colors.error
                                        else -> JamiTheme.colors.surface
                                    }
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(color)
                                        .padding(horizontal = JamiTheme.spacing.l),
                                    contentAlignment = Alignment.CenterEnd,
                                ) {
                                    if (dismissState.targetValue == SwipeToDismissBoxValue.EndToStart) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = stringResource(Res.string.ic_delete_menu),
                                            tint = JamiTheme.colors.onError,
                                        )
                                    }
                                }
                            },
                            enableDismissFromStartToEnd = false,
                        ) {
                            Surface(color = JamiTheme.colors.surface) {
                                ConversationListItem(
                                    conversation = conversation,
                                    modifier = Modifier.tvFocusRestorable(
                                        focusMemory,
                                        conversation.id,
                                        initial = conversation.id == state.conversations.firstOrNull()?.id,
                                    ),
                                    compact = state.isCompactMode,
                                    onClick = { onConversationClick(conversation.id) },
                                    onTogglePin = { viewModel.toggleConversationPin(conversation.id) },
                                    onToggleMute = { viewModel.toggleConversationMute(conversation.id) },
                                    onBlock = { pendingBlock = conversation },
                                    onDelete = { pendingDelete = conversation },
                                    onDeleteContact = { pendingDeleteContact = conversation },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Account picker bottom sheet
    if (showAccountPicker) {
        JamiModalSheet(
            onDismissRequest = { showAccountPicker = false },
            skipPartiallyExpanded = true,
            containerColor = JamiTheme.colors.surface,
        ) {
            AccountPickerSheet(
                accounts = state.accounts,
                onAccountClick = { accountId ->
                    viewModel.switchAccount(accountId)
                    showAccountPicker = false
                },
                onAddAccount = {
                    showAccountPicker = false
                    onAddAccount()
                },
            )
        }
    }

    pendingDelete?.let { target ->
        // Both branches call removeConversation, which leaves the swarm. For a group that is the
        // end of it, so "cannot be undone" is true. For a 1:1 the daemon immediately starts a
        // replacement, so the same wording would be a lie -- it gets the reference's "removes the
        // conversation without removing the contact" instead. doc/decision-1to1-deletion.md.
        JamiAlertDialog(
            title = stringResource(
                if (target.isGroup) Res.string.conversation_action_delete_this_title
                else Res.string.conversation_action_remove_title
            ),
            body = stringResource(
                if (target.isGroup) Res.string.conversation_action_delete_this_message
                else Res.string.conversation_action_remove_message
            ),
            confirmText = stringResource(
                if (target.isGroup) Res.string.ic_delete_menu else Res.string.remove_conversation
            ),
            isDestructive = true,
            onConfirm = {
                viewModel.removeConversation(target.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    pendingDeleteContact?.let { target ->
        JamiAlertDialog(
            title = stringResource(Res.string.conversation_action_remove_this_title),
            body = stringResource(Res.string.conversation_action_remove_this_message),
            confirmText = stringResource(Res.string.delete_contact),
            isDestructive = true,
            onConfirm = {
                target.contactId?.let { viewModel.removeContact(it) }
                pendingDeleteContact = null
            },
            onDismiss = { pendingDeleteContact = null },
        )
    }

    pendingBlock?.let { target ->
        JamiAlertDialog(
            title = stringResource(Res.string.block_contact_dialog_title, target.displayName),
            body = stringResource(Res.string.block_contact_dialog_message, target.displayName),
            confirmText = stringResource(Res.string.block),
            isDestructive = true,
            onConfirm = {
                viewModel.blockConversation(target.id)
                pendingBlock = null
            },
            onDismiss = { pendingBlock = null },
        )
    }
}

@Composable
private fun AccountPickerSheet(
    accounts: List<AccountItem>,
    onAccountClick: (String) -> Unit,
    onAddAccount: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = JamiTheme.spacing.xl),
    ) {
        Text(
            text = stringResource(Res.string.account_selection),
            style = JamiTheme.typography.titleMedium,
            color = JamiTheme.colors.onSurface,
            modifier = Modifier.padding(
                horizontal = JamiTheme.spacing.l,
                vertical = JamiTheme.spacing.m,
            ),
        )

        HorizontalDivider(color = JamiTheme.colors.outline.copy(alpha = 0.3f))

        accounts.forEach { account ->
            AccountPickerRow(
                account = account,
                onClick = { onAccountClick(account.accountId) },
            )
            HorizontalDivider(color = JamiTheme.colors.outline.copy(alpha = 0.15f))
        }

        // Add account row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onAddAccount)
                .padding(
                    horizontal = JamiTheme.spacing.l,
                    vertical = JamiTheme.spacing.m,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = JamiTheme.colors.primary.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(50),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    tint = JamiTheme.colors.primary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(JamiTheme.spacing.m))
            Text(
                text = stringResource(Res.string.account_create_title),
                style = JamiTheme.typography.bodyLarge,
                color = JamiTheme.colors.primary,
            )
        }
    }
}

@Composable
private fun AccountPickerRow(
    account: AccountItem,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                horizontal = JamiTheme.spacing.l,
                vertical = JamiTheme.spacing.m,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        JamiAvatar(
            displayName = account.displayName,
            avatarBytes = account.avatarBytes,
            size = AvatarSize.Small,
            showPresence = true,
            presenceStatus = account.presenceStatus.toAvatarPresence(),
        )

        Spacer(Modifier.width(JamiTheme.spacing.m))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = account.displayName,
                style = JamiTheme.typography.bodyLarge,
                color = JamiTheme.colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (account.subtitle.isNotEmpty()) {
                Text(
                    text = account.subtitle,
                    style = JamiTheme.typography.bodySmall,
                    color = JamiTheme.colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (account.isCurrentAccount) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = JamiTheme.colors.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Single conversation item in the list.
 *
 * Displays avatar with presence indicator, display name, timestamp,
 * last message preview, and unread badge.
 */
@OptIn(ExperimentalFoundationApi::class)
// internal, not private: the accessibility semantics below — merged node, role, state
// description and four custom actions — are what ConversationRowSemanticsTest asserts on, and
// a test cannot compose a private function.
@Composable
internal fun ConversationListItem(
    conversation: ConversationItem,
    /**
     * Compact density, from the `compactMode` UI setting: the row loses most of its vertical
     * padding and the gap between its two text lines, so noticeably more conversations fit on
     * screen. The content itself is unchanged, so nothing becomes unreachable in either mode.
     */
    compact: Boolean = false,
    onClick: () -> Unit,
    onTogglePin: () -> Unit = {},
    onToggleMute: () -> Unit = {},
    onBlock: () -> Unit = {},
    onDelete: () -> Unit = {},
    /** 1:1 only: delete the contact, the one action that does not come back. */
    onDeleteContact: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Long-press opens a per-row action menu (pin / mute / block / delete, plus delete-contact
    // on a 1:1).
    var menuExpanded by remember { mutableStateOf(false) }

    // Accessibility (2026-11-07). The row was a clickable whose children were each announced
    // separately — name, mute icon, pin icon, timestamp, preview and badge all as siblings of
    // the control itself — and its long-press menu was unreachable without a long-press
    // gesture, which a screen reader does not perform. Merging gives one node with one label;
    // the four menu entries are published as custom actions so they can be invoked from the
    // reader's action list. Pin/mute are state, so they go in stateDescription, not the label.
    val rowName = conversationDisplayName(conversation)
    val unreadSpeech = if (conversation.unreadCount > 0)
        pluralStringResource(Res.plurals.content_desc_unread_count, conversation.unreadCount, conversation.unreadCount)
    else null
    val rowDescription = listOfNotNull(
        rowName,
        unreadSpeech,
        // Spoken as well as drawn: this is the only notice of a live call, so leaving it out of
        // the label would hide the call from a screen reader entirely.
        if (conversation.hasActiveCall) stringResource(Res.string.ongoing_call) else null,
        conversation.lastMessage.takeIf { it.isNotBlank() },
        compactAgeLabel(conversation.timestamp).takeIf { it.isNotEmpty() },
    ).joinToString(", ")
    val rowState = when {
        conversation.isPinned && conversation.isMuted ->
            stringResource(Res.string.content_desc_state_pinned_muted)
        conversation.isPinned -> stringResource(Res.string.content_desc_state_pinned)
        conversation.isMuted -> stringResource(Res.string.content_desc_state_muted)
        else -> null
    }
    val actionPin = stringResource(
        if (conversation.isPinned) Res.string.conversation_action_unpin
        else Res.string.conversation_action_pin
    )
    val actionMute = stringResource(
        if (conversation.isMuted) Res.string.content_desc_unmute else Res.string.content_desc_mute
    )
    val actionBlock = stringResource(Res.string.conversation_action_block_this)
    val actionDelete = stringResource(
        if (conversation.isGroup) Res.string.ic_delete_menu else Res.string.remove_conversation
    )
    val actionDeleteContact = stringResource(Res.string.delete_contact)

    Box {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = { menuExpanded = true },
            )
            .testTag(TestTags.CONVERSATION_ROW)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = rowDescription
                rowState?.let { stateDescription = it }
                customActions = listOfNotNull(
                    CustomAccessibilityAction(actionPin) { onTogglePin(); true },
                    CustomAccessibilityAction(actionMute) { onToggleMute(); true },
                    CustomAccessibilityAction(actionBlock) { onBlock(); true },
                    CustomAccessibilityAction(actionDelete) { onDelete(); true },
                    if (conversation.isGroup) null
                    else CustomAccessibilityAction(actionDeleteContact) { onDeleteContact(); true },
                )
            }
            .padding(
                horizontal = JamiTheme.spacing.l,
                vertical = if (compact) JamiTheme.spacing.xs else JamiTheme.spacing.m,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Avatar with presence dot
        val name = rowName
        JamiAvatar(
            displayName = name,
            avatarBytes = conversation.avatarBytes,
            // A row avatar, not the toolbar's: at 32dp the presence dot — which is a fraction of
            // the avatar — came out 4dp of colour, effectively invisible on a phone.
            size = AvatarSize.Row,
            // A group has no single presence; its row always showed "offline" (2026-11-24).
            showPresence = !conversation.isGroup,
            presenceStatus = conversation.presenceStatus.toAvatarPresence(),
        )

        Spacer(Modifier.width(JamiTheme.spacing.m))

        // Name on row 1; timestamp + message on row 2 — mirrors the official Android layout.
        // Bold is driven by isRead (false = unread = bold), matching SmartListViewHolder behaviour.
        val isUnread = !conversation.isRead
        val subtextColor = if (isUnread) JamiTheme.colors.onSurface
                           else JamiTheme.colors.onSurfaceVariant
        val subtextWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal

        Column(
            modifier = Modifier.weight(1f),
        ) {
            // Row 1: contact name, with pin / mute status indicators
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    style = JamiTheme.typography.titleSmall,
                    fontWeight = if (isUnread) FontWeight.Bold else JamiTheme.typography.titleSmall.fontWeight,
                    color = JamiTheme.colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (conversation.isMuted) {
                    Spacer(Modifier.width(JamiTheme.spacing.xs))
                    Icon(
                        imageVector = Icons.Default.NotificationsOff,
                        // The row's stateDescription says "Muted"; labelling the icon with the
                        // *action* ("Mute") made the indicator announce the opposite of the state.
                        contentDescription = null,
                        tint = JamiTheme.colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (conversation.isPinned) {
                    Spacer(Modifier.width(JamiTheme.spacing.xs))
                    Icon(
                        imageVector = Icons.Default.PushPin,
                        contentDescription = null,
                        tint = JamiTheme.colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            if (!compact) {
                Spacer(Modifier.height(JamiTheme.spacing.xxs))
            }

            // Row 2: [timestamp]  [message preview]  [badge]
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val timestamp = compactAgeLabel(conversation.timestamp)
                if (timestamp.isNotEmpty()) {
                    Text(
                        text = timestamp,
                        style = JamiTheme.typography.bodyMedium,
                        fontWeight = subtextWeight,
                        color = subtextColor,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(JamiTheme.spacing.xs))
                }
                if (conversation.hasActiveCall) {
                    // A group call rings nobody, so this line is the only announcement anyone
                    // gets. It takes the subtitle's place, as the reference does
                    // (SmartListViewHolder), because a call happening now matters more than the
                    // last thing said — and it is coloured to be findable while scanning.
                    Icon(
                        imageVector = Icons.Default.Call,
                        contentDescription = null,
                        tint = JamiTheme.colors.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(JamiTheme.spacing.xs))
                    Text(
                        text = stringResource(Res.string.ongoing_call),
                        style = JamiTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = JamiTheme.colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                } else {
                    Text(
                        text = conversation.lastMessage,
                        style = JamiTheme.typography.bodyMedium,
                        fontWeight = subtextWeight,
                        color = subtextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (conversation.unreadCount > 0) {
                    Spacer(Modifier.width(JamiTheme.spacing.s))
                    JamiBadge(count = conversation.unreadCount)
                }
            }
        }
    }

    DropdownMenu(
        expanded = menuExpanded,
        onDismissRequest = { menuExpanded = false },
    ) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (conversation.isPinned) Res.string.conversation_action_unpin
                        else Res.string.conversation_action_pin
                    )
                )
            },
            leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null) },
            onClick = {
                menuExpanded = false
                onTogglePin()
            },
        )
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (conversation.isMuted) Res.string.content_desc_unmute
                        else Res.string.content_desc_mute
                    )
                )
            },
            leadingIcon = {
                Icon(
                    if (conversation.isMuted) Icons.Default.Notifications
                    else Icons.Default.NotificationsOff,
                    contentDescription = null,
                )
            },
            onClick = {
                menuExpanded = false
                onToggleMute()
            },
        )
        DropdownMenuItem(
            text = { Text(stringResource(Res.string.conversation_action_block_this)) },
            leadingIcon = { Icon(Icons.Default.Block, contentDescription = null) },
            onClick = {
                menuExpanded = false
                onBlock()
            },
        )
        // A 1:1 gets the reference's pair of labels: "Remove conversation" leaves it (the daemon
        // hands back a fresh one), "Delete contact" is the one that does not come back. A group
        // keeps the plain "Delete", which there really is final.
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (conversation.isGroup) Res.string.ic_delete_menu
                        else Res.string.remove_conversation
                    )
                )
            },
            leadingIcon = {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = null,
                    tint = JamiTheme.colors.error,
                )
            },
            onClick = {
                menuExpanded = false
                onDelete()
            },
        )
        if (!conversation.isGroup) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.delete_contact)) },
                leadingIcon = {
                    Icon(
                        Icons.Default.PersonRemove,
                        contentDescription = null,
                        tint = JamiTheme.colors.error,
                    )
                },
                onClick = {
                    menuExpanded = false
                    onDeleteContact()
                },
            )
        }
    }
    }
}

