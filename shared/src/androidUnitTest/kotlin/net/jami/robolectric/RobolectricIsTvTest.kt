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
package net.jami.robolectric

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import net.jami.robolectricApplication
import net.jami.services.AndroidDeviceRuntimeService
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [AndroidDeviceRuntimeService.isTv] reads `UiModeManager.currentModeType`, as the reference's
 * `DeviceUtils.isTv`, checked here without a TV emulator (doc/plan_tv.md, "Where the work runs").
 * The `television` resource qualifier is not enough: it changes Robolectric's Configuration but
 * not its UiModeManager shadow, so the shadow's mode is set directly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RobolectricIsTvTest {

    private val context get() = requireNotNull(robolectricApplication())

    @Test
    fun televisionUiModeIsATv() {
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        shadowOf(uiModeManager).currentModeType = Configuration.UI_MODE_TYPE_TELEVISION
        assertTrue(AndroidDeviceRuntimeService(context).isTv)
    }

    @Test
    fun phoneIsNotATv() = assertFalse(AndroidDeviceRuntimeService(context).isTv)
}
