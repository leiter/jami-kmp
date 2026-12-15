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

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import net.jami.model.Conversation
import net.jami.model.Profile
import net.jami.model.TextMessage
import net.jami.robolectricApplication
import net.jami.services.AndroidConversationShortcuts
import net.jami.services.AndroidNotificationService
import net.jami.services.JamiTelecomManager
import net.jami.services.NotificationGuard
import net.jami.services.StubDeviceRuntimeService
import net.jami.services.VCardService
import net.jami.viewmodel.disposableScope
import net.jami.viewmodel.groupConversation
import net.jami.viewmodel.makeAccountService
import net.jami.viewmodel.makeCallService
import net.jami.viewmodel.makeContactService
import net.jami.viewmodel.makeSettingsRepository
import net.jami.viewmodel.oneToOneConversation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Message notifications as Android really posts them. `Conversation.contact` throws for a group,
 * and the service read it, so no group message ever raised a notification while 1:1 chats worked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GroupMessageNotificationTest {
    @get:Rule
    val androidRuntime = AndroidRuntimeRule()

    private val context: Context get() = checkNotNull(robolectricApplication())

    private fun service(): AndroidNotificationService {
        val scope = disposableScope()
        val settings = makeSettingsRepository(scope = scope)
        val accounts = makeAccountService(scope = scope)
        return AndroidNotificationService(
            context = context,
            settingsRepository = settings,
            notificationGuard = NotificationGuard(settings),
            telecomManager = JamiTelecomManager(context, makeCallService(accountService = accounts, scope = scope)),
            contactService = makeContactService(accountService = accounts, scope = scope),
            accountService = accounts,
            vCardService = VCardService(StubDeviceRuntimeService()),
        )
    }

    /** The message itself, not the summary Android groups it under. */
    private fun posted(): Notification? =
        shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .allNotifications.firstOrNull { it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    private fun style(conversation: Conversation): NotificationCompat.MessagingStyle {
        service().showTextNotification(conversation)
        val notification = assertNotNull(posted(), "no notification was posted")
        return assertNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification))
    }

    @Test
    fun aGroupMessageIsNotifiedWithTheGroupNameAndItsSender() {
        val group = groupConversation(memberCount = 4)
        group.setProfile(Profile("Climbing", null))
        group.lastEvent = TextMessage("peer2", group.accountId, "m1", null, "hi all")

        val style = style(group)

        assertEquals("Climbing", style.conversationTitle.toString())
        assertTrue(style.isGroupConversation)
        val message = style.messages.single()
        assertEquals("hi all", message.text.toString())
        assertEquals("peer2", message.person?.key)
    }

    @Test
    fun anUnnamedGroupIsTitledLikeInTheConversationList() {
        val group = groupConversation(memberCount = 4)
        group.lastEvent = TextMessage("peer1", group.accountId, "m1", null, "hi")

        assertEquals(group.title, style(group).conversationTitle.toString())
    }

    /** The notification had no tap action at all, so tapping it did nothing. */
    @Test
    fun tappingOpensTheConversationInItsAccount() {
        val group = groupConversation(memberCount = 4)
        group.lastEvent = TextMessage("peer1", group.accountId, "m1", null, "hi")
        service().showTextNotification(group)

        val tap = assertNotNull(posted()?.contentIntent, "the notification has no tap action")
        val intent = shadowOf(tap).savedIntent
        assertEquals("net.jami.android.MainActivity", intent.component?.className)
        assertEquals(group.uri.rawRingId, intent.getStringExtra(AndroidConversationShortcuts.EXTRA_CONVERSATION_ID))
        assertEquals(group.accountId, intent.getStringExtra(AndroidConversationShortcuts.EXTRA_ACCOUNT_ID))
    }

    @Test
    fun aOneToOneMessageIsStillFromThePeer() {
        val chat = oneToOneConversation(peerId = "bbbb")
        chat.lastEvent = TextMessage("bbbb", chat.accountId, "m1", null, "hi")

        assertEquals("bbbb", style(chat).messages.single().person?.key)
    }
}
