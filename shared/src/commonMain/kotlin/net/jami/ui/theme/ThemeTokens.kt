/*
 *  Copyright (C) 2004-2025 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */
package net.jami.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

data class JamiThemeColors(
    val primary: Color,
    val onPrimary: Color,
    val accent: Color,
    val onAccent: Color,
    val background: Color,
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val outline: Color,
    val error: Color,
    val onError: Color,
    val positive: Color,
    val onPositive: Color,
    val warning: Color,
    val onWarning: Color,
    val messageSent: Color,
    val onMessageSent: Color,
    val messageReceived: Color,
    val onMessageReceived: Color,
    val disabled: Color,
    val onDisabled: Color,
)

data class JamiSpacing(
    val none: Dp = 0.dp,
    val xxs: Dp = 2.dp,
    val xs: Dp = 4.dp,
    val s: Dp = 8.dp,
    val m: Dp = 12.dp,
    val l: Dp = 16.dp,
    val xl: Dp = 24.dp,
    val xxl: Dp = 32.dp,
    val xxxl: Dp = 48.dp,
)

data class JamiRadius(
    val none: Dp = 0.dp,
    val xs: Dp = 4.dp,
    val s: Dp = 8.dp,
    val m: Dp = 12.dp,
    val l: Dp = 16.dp,
    val xl: Dp = 24.dp,
    val full: Dp = 1000.dp,
)

data class JamiSizes(
    val iconSmall: Dp = 16.dp,
    val iconMedium: Dp = 24.dp,
    val iconLarge: Dp = 32.dp,
    val iconButton: Dp = 18.dp,
    /** Read markers in a chat bubble: a row of peer avatars, so they must stay glyph-sized. */
    val avatarTiny: Dp = 14.dp,
    val avatarSmall: Dp = 32.dp,
    /**
     * A list row's leading avatar: the conversation list, where it is the row's anchor.
     *
     * 40dp is Material 3's list-item avatar; the reference's own smartlist row uses 56dp
     * (`item_smartlist.xml`). 32dp, which this used to be, was below both and left the presence
     * dot — proportional to the avatar — too small to see at all.
     */
    val avatarRow: Dp = 40.dp,
    val avatarMedium: Dp = 48.dp,
    val avatarLarge: Dp = 64.dp,
    val avatarXLarge: Dp = 96.dp,
    /**
     * The presence dot's diameter as a fraction of the avatar's, border included.
     *
     * 1 - sqrt(2)/2, which is the reference's own constant (`AvatarDrawable`'s
     * `0.29289321881`): it is the radius that places a dot in the bottom-right corner of the
     * avatar's bounding box exactly tangent to the avatar circle at 45 degrees. A ratio rather
     * than a per-size constant so every avatar size is right by construction — the four hand-set
     * sizes below had drifted to between 12% and 57% of their avatar.
     */
    val presenceDotRatio: Float = 0.29289322f,
    /**
     * Kept because [JamiComponentTokens.PresenceIndicator] still exposes them. [JamiAvatar] no
     * longer reads them; it derives the dot from [presenceDotRatio].
     */
    val presenceDotSmall: Dp = 8.dp,
    val presenceDotMedium: Dp = 12.dp,
    val presenceDotLarge: Dp = 14.dp,
    val presenceDotXLarge: Dp = 18.dp,
    val badgeMinSize: Dp = 20.dp,
    val badgeDot: Dp = 10.dp,
    val badgePaddingHorizontal: Dp = 6.dp,
    val buttonBorderWidth: Dp = 1.dp,
    val progressIndicator: Dp = 20.dp,
    val progressStrokeWidth: Dp = 2.dp,
    val messageInputMinHeight: Dp = 40.dp,
    val messageInputMaxHeight: Dp = 120.dp,
    val topBarHeight: Dp = 56.dp,
    val fabSize: Dp = 56.dp,
    val minTouchTarget: Dp = 48.dp,
)
