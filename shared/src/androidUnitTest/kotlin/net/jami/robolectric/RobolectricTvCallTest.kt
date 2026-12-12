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

import android.app.NotificationManager
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import net.jami.model.Call
import net.jami.model.Conference
import net.jami.model.Uri
import net.jami.ensureComposeResourceContext
import net.jami.robolectricApplication
import net.jami.services.AndroidNotificationService
import net.jami.services.CameraService
import net.jami.services.JamiTelecomManager
import net.jami.services.NotificationGuard
import net.jami.services.NotificationService
import net.jami.services.StubDeviceRuntimeService
import net.jami.services.VCardService
import net.jami.services.StubDaemonBridge
import net.jami.viewmodel.makeAccountService
import net.jami.viewmodel.makeCallService
import net.jami.viewmodel.makeContactService
import net.jami.viewmodel.makeSettingsRepository
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Calls on a TV (doc/plan_tv.md, A1), checked without a TV emulator: no Telecom, and an
 * incoming call opens the call screen instead of posting a notification, once per call, as
 * the reference's `CallServiceImpl` and `NotificationServiceImpl.manageCallNotification`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RobolectricTvCallTest {

    private val context get() = requireNotNull(robolectricApplication())
    private val scope = CoroutineScope(SupervisorJob())

    private fun becomeTv() {
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        shadowOf(uiModeManager).currentModeType = Configuration.UI_MODE_TYPE_TELEVISION
    }

    private fun services(): Pair<JamiTelecomManager, AndroidNotificationService> {
        ensureComposeResourceContext() // the service reads its channel names from Res.string
        val stub = StubDaemonBridge()
        val accounts = makeAccountService(stub, scope)
        val settings = makeSettingsRepository(stub, scope)
        val telecom = JamiTelecomManager(context, makeCallService(stub, accounts, settings, scope))
        val notifications = AndroidNotificationService(
            context = context,
            settingsRepository = settings,
            notificationGuard = NotificationGuard(settings),
            telecomManager = telecom,
            contactService = makeContactService(stub, accounts, scope),
            accountService = accounts,
            vCardService = VCardService(StubDeviceRuntimeService()),
        )
        return telecom to notifications
    }

    private fun incomingCall(): Conference {
        val call = Call("acc", "call1", Uri.fromString("jami:" + "a".repeat(40)), isIncoming = true)
        call.setCallState(Call.CallStatus.RINGING)
        return Conference("acc", "call1").apply { addParticipant(call) }
    }

    private val notificationManager
        get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Test
    fun tvSkipsTelecom() {
        becomeTv()
        val (telecom, _) = services()
        assertTrue(telecom.isTv)
        assertTrue(shadowOf(context.getSystemService(android.telecom.TelecomManager::class.java))
            .allPhoneAccounts.isEmpty())
    }

    @Test
    fun tvOpensTheCallScreenOnceInsteadOfANotification() = runBlocking {
        becomeTv()
        val (_, notifications) = services()
        val conference = incomingCall()

        notifications.handleCallNotification(conference, remove = false, startScreenshare = false)
        notifications.handleCallNotification(conference, remove = false, startScreenshare = false)

        val app = shadowOf(robolectricApplication() as android.app.Application)
        val started = app.nextStartedActivity
        assertEquals(AndroidNotificationService.ACTION_VIEW_CALL, started?.action)
        assertEquals("call1", started?.getStringExtra(NotificationService.KEY_CALL_ID))
        assertNull(app.nextStartedActivity, "a second update must not reopen the screen")
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    /** The phone path itself (notification, foreground service) needs the app's Koin graph. */
    @Test
    fun phoneKeepsTelecom() {
        val (telecom, _) = services()
        assertFalse(telecom.isTv)
        assertTrue(shadowOf(context.getSystemService(android.telecom.TelecomManager::class.java))
            .allPhoneAccounts.isNotEmpty())
    }

    @Test
    fun resolutionSettingPicksTheCaptureSize() {
        assertEquals(480, CameraService.sizeForResolution(480).height)
        assertEquals(720, CameraService.sizeForResolution(720).height)
        assertEquals(1080, CameraService.sizeForResolution(1080).height)
        // Between standard sizes: the next one down, as the reference's parseResolution.
        assertEquals(720, CameraService.sizeForResolution(900).height)
    }
}
