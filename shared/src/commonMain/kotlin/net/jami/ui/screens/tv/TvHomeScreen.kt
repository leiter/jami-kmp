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
package net.jami.ui.screens.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.accept
import jami_kmp.shared.generated.resources.account_edit_profile
import jami_kmp.shared.generated.resources.account_export_title
import jami_kmp.shared.generated.resources.account_tv_add_contact
import jami_kmp.shared.generated.resources.account_tv_settings_header
import jami_kmp.shared.generated.resources.action_settings
import jami_kmp.shared.generated.resources.block
import jami_kmp.shared.generated.resources.decline
import jami_kmp.shared.generated.resources.menu_item_contact_request
import jami_kmp.shared.generated.resources.menu_item_share
import jami_kmp.shared.generated.resources.searchbar_hint
import jami_kmp.shared.generated.resources.tv_contact_row_header
import net.jami.ui.components.actions.JamiButton
import net.jami.ui.components.actions.JamiButtonStyle
import net.jami.ui.components.actions.JamiIconButton
import net.jami.ui.components.container.JamiModalSheet
import net.jami.ui.components.content.AvatarSize
import net.jami.ui.components.content.JamiAvatar
import net.jami.ui.components.notification.ConnectivityBannerStrip
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.rememberTvFocusMemory
import net.jami.ui.theme.tvFocusRestorable
import net.jami.ui.viewmodel.ConversationsState
import net.jami.ui.viewmodel.PendingRequestItem
import org.jetbrains.compose.resources.stringResource

/** Focus key of the "Add contact" card. */
private const val ADD_CONTACT_KEY = "tv.add_contact"

/**
 * The home screen on a TV (doc/plan_tv.md, A3), after the reference's Leanback `MainFragment`:
 * a title bar (account, search, settings) above rows of cards: Contacts (with "Add contact"
 * first), Contact requests when there are any, and Account (edit profile, link a device, share
 * the account). Same state and actions as the phone home; only the layout differs.
 *
 * Not taken from the reference: its blurred camera background (most TVs have no camera; a
 * static gradient instead), and its account switch, which lives in settings there too.
 */
@Composable
internal fun TvHomeScreen(
    state: ConversationsState,
    onConversationClick: (String) -> Unit,
    onSearchClick: () -> Unit,
    onAppSettingsClick: () -> Unit,
    onEditProfile: () -> Unit,
    onLinkDevice: () -> Unit,
    onShareAccount: () -> Unit,
    onAcceptRequest: (PendingRequestItem) -> Unit,
    onDeclineRequest: (PendingRequestItem) -> Unit,
    onBlockRequest: (PendingRequestItem) -> Unit,
) {
    val focusMemory = rememberTvFocusMemory()
    var openRequest by remember { mutableStateOf<PendingRequestItem?>(null) }
    val firstKey = state.conversations.firstOrNull()?.id ?: ADD_CONTACT_KEY

    Column(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(JamiTheme.colors.primary.copy(alpha = 0.25f), JamiTheme.colors.background),
                )
            )
    ) {
        TvHomeTitleBar(state, onSearchClick, onAppSettingsClick)
        state.connectivityBanner?.let { ConnectivityBannerStrip(it) }
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(32.dp),
            modifier = Modifier.fillMaxSize().padding(vertical = 24.dp),
        ) {
            item(key = "contacts") {
                TvCardRow(stringResource(Res.string.tv_contact_row_header)) {
                    item(key = ADD_CONTACT_KEY) {
                        TvIconCard(
                            icon = Icons.Default.PersonAdd,
                            label = stringResource(Res.string.account_tv_add_contact),
                            onClick = onSearchClick,
                            modifier = Modifier.tvFocusRestorable(
                                focusMemory, ADD_CONTACT_KEY, initial = firstKey == ADD_CONTACT_KEY,
                            ),
                        )
                    }
                    items(state.conversations, key = { it.id }) { conversation ->
                        TvContactCard(
                            name = conversation.displayName,
                            avatarBytes = conversation.avatarBytes,
                            subtitle = conversation.lastMessage,
                            unread = conversation.unreadCount,
                            onClick = { onConversationClick(conversation.id) },
                            modifier = Modifier.tvFocusRestorable(
                                focusMemory, conversation.id, initial = conversation.id == firstKey,
                            ),
                        )
                    }
                }
            }
            if (state.pendingRequestItems.isNotEmpty()) {
                item(key = "requests") {
                    TvCardRow(stringResource(Res.string.menu_item_contact_request)) {
                        items(state.pendingRequestItems, key = { "req_" + it.conversationUri.uri }) { request ->
                            TvContactCard(
                                name = request.displayName,
                                avatarBytes = request.avatarBytes,
                                onClick = { openRequest = request },
                                modifier = Modifier.tvFocusRestorable(
                                    focusMemory, "req_" + request.conversationUri.uri,
                                ),
                            )
                        }
                    }
                }
            }
            item(key = "account") {
                TvCardRow(stringResource(Res.string.account_tv_settings_header)) {
                    item(key = "profile") {
                        TvIconCard(
                            Icons.Default.Person, stringResource(Res.string.account_edit_profile), onEditProfile,
                            Modifier.tvFocusRestorable(focusMemory, "tv.profile"),
                        )
                    }
                    item(key = "link") {
                        TvIconCard(
                            Icons.Default.Devices, stringResource(Res.string.account_export_title), onLinkDevice,
                            Modifier.tvFocusRestorable(focusMemory, "tv.link"),
                        )
                    }
                    item(key = "share") {
                        TvIconCard(
                            Icons.Default.QrCode, stringResource(Res.string.menu_item_share), onShareAccount,
                            Modifier.tvFocusRestorable(focusMemory, "tv.share"),
                        )
                    }
                }
            }
        }
    }

    openRequest?.let { request ->
        TvRequestDialog(
            request = request,
            onDismiss = { openRequest = null },
            onAccept = { openRequest = null; onAcceptRequest(request) },
            onDecline = { openRequest = null; onDeclineRequest(request) },
            onBlock = { openRequest = null; onBlockRequest(request) },
        )
    }
}

@Composable
private fun TvHomeTitleBar(
    state: ConversationsState,
    onSearchClick: () -> Unit,
    onAppSettingsClick: () -> Unit,
) {
    val account = state.accounts.firstOrNull { it.isCurrentAccount }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 48.dp, vertical = 24.dp),
    ) {
        JamiAvatar(
            displayName = account?.displayName.orEmpty(),
            avatarBytes = state.currentAccountAvatarBytes,
            size = AvatarSize.Medium,
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = account?.displayName.orEmpty(),
            style = JamiTheme.typography.headlineSmall,
            color = JamiTheme.colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        JamiIconButton(
            icon = Icons.Default.Search,
            contentDescription = stringResource(Res.string.searchbar_hint),
            onClick = onSearchClick,
        )
        Spacer(Modifier.width(8.dp))
        JamiIconButton(
            icon = Icons.Default.Settings,
            contentDescription = stringResource(Res.string.action_settings),
            onClick = onAppSettingsClick,
        )
    }
}

/** Accept, decline or block a contact request: the reference's TV contact screen, as a dialog. */
@Composable
private fun TvRequestDialog(
    request: PendingRequestItem,
    onDismiss: () -> Unit,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onBlock: () -> Unit,
) {
    JamiModalSheet(onDismissRequest = onDismiss) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        ) {
            JamiAvatar(displayName = request.displayName, avatarBytes = request.avatarBytes, size = AvatarSize.Large)
            Text(request.displayName, style = JamiTheme.typography.titleLarge, color = JamiTheme.colors.onSurface)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                JamiButton(stringResource(Res.string.accept), onAccept, style = JamiButtonStyle.Primary)
                JamiButton(stringResource(Res.string.decline), onDecline, style = JamiButtonStyle.Secondary)
                JamiButton(stringResource(Res.string.block), onBlock, style = JamiButtonStyle.Destructive)
            }
        }
    }
}
