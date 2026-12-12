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

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration

/**
 * Whether this device is a TV (doc/plan_tv.md, A1), as the reference's `DeviceUtils.isTv`: the
 * UI mode, not the leanback feature, so a TV box that also advertises a touchscreen still
 * counts and a phone with leanback installed does not. For the Android services that have a
 * [Context] but no [DeviceRuntimeService]; the UI reads `LocalFormFactor` instead.
 */
internal fun isAndroidTv(context: Context): Boolean =
    (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)
        ?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
