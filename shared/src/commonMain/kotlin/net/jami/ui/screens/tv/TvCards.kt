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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.jami.ui.components.content.AvatarSize
import net.jami.ui.components.content.JamiAvatar
import net.jami.ui.theme.JamiTheme

/**
 * Cards for the TV screens (doc/plan_tv.md, A3), after the reference's Leanback cards
 * (`tv/cards`): a contact card (avatar, name) and an icon card (icon, label), in a titled
 * horizontal row. Focus feedback comes from the app-wide TV indication ([Surface] onClick uses
 * `LocalIndication`), so the cards draw none of their own.
 */

/** Card width; five fit across a 1080p TV with room to show there are more. */
internal val TV_CARD_WIDTH = 168.dp
private val CARD_HEIGHT = 176.dp
private val CARD_SHAPE = RoundedCornerShape(12.dp)

/** A titled horizontal row of cards. */
@Composable
internal fun TvCardRow(
    title: String,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = JamiTheme.typography.titleMedium,
            color = JamiTheme.colors.onSurface,
            modifier = Modifier.padding(start = 48.dp, bottom = 12.dp),
        )
        LazyRow(
            // Room left and right so a focused card's 6 % growth is not clipped.
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

/** A contact or conversation: avatar, name and an unread badge. */
@Composable
internal fun TvContactCard(
    name: String,
    avatarBytes: ByteArray?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    unread: Int = 0,
) {
    TvCardSurface(onClick, modifier) {
        Box {
            JamiAvatar(displayName = name, avatarBytes = avatarBytes, size = AvatarSize.Large)
            if (unread > 0) {
                Badge(Modifier.align(Alignment.TopEnd)) { Text(unread.coerceAtMost(99).toString()) }
            }
        }
        CardLabel(name, subtitle)
    }
}

/** An action: an icon and its label ("Add contact", "Edit profile", …). */
@Composable
internal fun TvIconCard(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvCardSurface(onClick, modifier) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(56.dp), tint = JamiTheme.colors.primary)
        CardLabel(label, null)
    }
}

@Composable
private fun TvCardSurface(
    onClick: () -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CARD_SHAPE,
        color = JamiTheme.colors.surfaceVariant,
        modifier = modifier
            .width(TV_CARD_WIDTH)
            .height(CARD_HEIGHT)
            .semantics { role = Role.Button },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            modifier = Modifier.padding(12.dp),
        ) { content() }
    }
}

@Composable
private fun CardLabel(title: String, subtitle: String?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = title,
            style = JamiTheme.typography.bodyLarge,
            color = JamiTheme.colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (!subtitle.isNullOrEmpty()) {
            Text(
                text = subtitle,
                style = JamiTheme.typography.bodySmall,
                color = JamiTheme.colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}
