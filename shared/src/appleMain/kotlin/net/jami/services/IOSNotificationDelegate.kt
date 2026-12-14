package net.jami.services

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.jami.model.Uri
import net.jami.utils.Log
import org.koin.mp.KoinPlatformTools
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationDefaultActionIdentifier
import platform.UserNotifications.UNNotificationDismissActionIdentifier
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionBadge
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNTextInputNotificationResponse
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

/**
 * Taps and action buttons on Jami's notifications, and banners while the app is in front.
 *
 * Despite the name it serves macOS too (appleMain, since 2026-12-11): UserNotifications is the
 * same framework there, and MacOSNotificationService posts with the same category ids, action ids
 * and userInfo keys (AppleNotifications.kt). Installed from IOSApplicationHelper on iOS and from
 * MacOSApp on macOS.
 */
class IOSNotificationDelegate : NSObject(), UNUserNotificationCenterDelegateProtocol {

    private val callService: CallService by lazy {
        KoinPlatformTools.defaultContext().get().get()
    }
    private val conversationFacade: ConversationFacade by lazy {
        KoinPlatformTools.defaultContext().get().get()
    }
    private val accountService: AccountService by lazy {
        KoinPlatformTools.defaultContext().get().get()
    }
    private val scope = CoroutineScope(Dispatchers.Default)

    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        willPresentNotification: UNNotification,
        withCompletionHandler: (ULong) -> Unit
    ) {
        // Banner + List replace the deprecated Alert (iOS 14+). Sound plays only if the
        // notification carries one (applySound) and iOS allows it: the ring/silent switch, a
        // Focus, or Settings → Notifications → Jami → Sounds can each mute it.
        withCompletionHandler(
            UNNotificationPresentationOptionBanner or
                UNNotificationPresentationOptionList or
                UNNotificationPresentationOptionSound or
                UNNotificationPresentationOptionBadge
        )
        logSoundSettingsOnce(center)
    }

    private var soundSettingsLogged = false

    /** Logs whether iOS itself allows Jami's sounds, to tell "no sound" causes apart. */
    private fun logSoundSettingsOnce(center: UNUserNotificationCenter) {
        if (soundSettingsLogged) return
        soundSettingsLogged = true
        center.getNotificationSettingsWithCompletionHandler { settings ->
            if (settings == null) return@getNotificationSettingsWithCompletionHandler
            // UNNotificationSetting: 0 not supported, 1 disabled, 2 enabled.
            Log.i(TAG, "Notification settings: sound=${settings.soundSetting} " +
                "alert=${settings.alertSetting} authorization=${settings.authorizationStatus}")
        }
    }

    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        didReceiveNotificationResponse: UNNotificationResponse,
        withCompletionHandler: () -> Unit
    ) {
        val request = didReceiveNotificationResponse.notification.request
        val userInfo = request.content.userInfo
        val actionIdentifier = didReceiveNotificationResponse.actionIdentifier
        val replyText = (didReceiveNotificationResponse as? UNTextInputNotificationResponse)?.userText

        // Only the extraction from Objective-C happens here; the action mapping lives in
        // dispatchNotificationAction so it can be tested without a UNNotificationResponse.
        scope.launch {
            try {
                val dismiss = dispatchNotificationAction(
                    actionIdentifier = actionIdentifier,
                    accountId = userInfo[KEY_ACCOUNT_ID] as? String,
                    callId = userInfo[KEY_CALL_ID] as? String,
                    conversationId = userInfo[KEY_CONVERSATION_ID] as? String,
                    replyText = replyText,
                    actions = serviceActions,
                    categoryIdentifier = request.content.categoryIdentifier,
                )
                if (dismiss) {
                    center.removeDeliveredNotificationsWithIdentifiers(listOf(request.identifier))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Uncaught, this ends the app (it has no parent to absorb it): a failed accept
                // or reply must not take the whole app down with it.
                Log.e(TAG, "Notification action $actionIdentifier failed", e)
            } finally {
                // Only once the action has been handed to the daemon. A button pressed on the
                // lock screen launches or wakes the app in the background, and iOS may suspend it
                // as soon as this is called — calling it up front, as before, raced the work it
                // was meant to cover.
                platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) {
                    withCompletionHandler()
                }
            }
        }
    }

    /** Binds the dispatch to the real services. */
    private val serviceActions = object : NotificationActions {
        override suspend fun answerCall(accountId: String, callId: String) {
            Log.d(TAG, "Answering call: $callId")
            callService.accept(accountId, callId, hasVideo = systemAnswerHasVideo(callService, callId))
        }

        override suspend fun declineCall(accountId: String, callId: String) {
            Log.d(TAG, "Declining call: $callId")
            callService.refuse(accountId, callId)
        }

        override suspend fun reply(accountId: String, conversationId: String, text: String) {
            val uri = Uri.fromString(conversationId)
            val conversation = accountService.getAccount(accountId)?.getByUri(uri)
            if (conversation == null) {
                Log.w(TAG, "Reply could not resolve conversation $conversationId")
                return
            }
            Log.d(TAG, "Reply to $conversationId")
            conversationFacade.sendTextMessage(conversation, uri, text)
        }

        override suspend fun markRead(accountId: String, conversationId: String) {
            Log.d(TAG, "Mark read: $conversationId")
            // Waits for the account to load: a lock-screen action relaunches the app first.
            conversationFacade.markConversationRead(accountId, conversationId)
        }

        override suspend fun acceptRequest(accountId: String, conversationId: String) {
            val conversation = accountService.getAccount(accountId)
                ?.getByUri(Uri.fromString(conversationId))
            if (conversation == null) {
                // Typically a button pressed after the app was killed: iOS relaunches it in the
                // background and the account's pending set has not loaded yet. The daemon knows
                // the request regardless, so accept it by id, as Android does, rather than drop
                // it — the notification is dismissed either way.
                Log.d(TAG, "Accepting trust request by id (not loaded yet): $conversationId")
                conversationFacade.acceptRequest(accountId, Uri.fromString(conversationId))
                return
            }
            Log.d(TAG, "Accepting trust request: $conversationId")
            conversationFacade.acceptRequest(conversation)
        }

        override fun openConversation(accountId: String, conversationId: String) {
            Log.d(TAG, "Notification opened conversation $conversationId")
            net.jami.ui.navigation.OpenConversationState.request(
                net.jami.model.Uri.fromString(conversationId).rawRingId,
                accountId,
            )
        }

        override suspend fun declineRequest(accountId: String, conversationId: String) {
            Log.d(TAG, "Declining trust request: $conversationId")
            conversationFacade.discardRequest(accountId, Uri.fromString(conversationId))
        }
    }

}

/**
 * The side effects a notification action can perform.
 *
 * Extracted so [dispatchNotificationAction] can be exercised without constructing a
 * UNNotificationResponse, which has no public initialiser and cannot be built in a test.
 * The action/key mapping is the part worth testing — a mismatch between the keys written
 * into a notification's userInfo and the keys read back here silently disabled every
 * action button once before.
 */
internal interface NotificationActions {
    suspend fun answerCall(accountId: String, callId: String)
    suspend fun declineCall(accountId: String, callId: String)
    suspend fun reply(accountId: String, conversationId: String, text: String)
    suspend fun markRead(accountId: String, conversationId: String)
    suspend fun acceptRequest(accountId: String, conversationId: String)
    suspend fun declineRequest(accountId: String, conversationId: String)
    /** Opens the chat; tapping a message notification. */
    fun openConversation(accountId: String, conversationId: String)
}

/**
 * Maps a notification action to its effect.
 *
 * @return true when the notification should be dismissed afterwards.
 */
internal suspend fun dispatchNotificationAction(
    actionIdentifier: String,
    accountId: String?,
    callId: String?,
    conversationId: String?,
    replyText: String?,
    actions: NotificationActions,
    categoryIdentifier: String? = null,
): Boolean {
    // Every action is account-scoped; without an accountId there is nothing to act on.
    if (accountId == null) {
        Log.w(TAG, "Notification action $actionIdentifier without an accountId — ignoring")
        return false
    }
    return when (actionIdentifier) {
        ACTION_ANSWER_CALL -> {
            if (callId == null) return false
            actions.answerCall(accountId, callId)
            false // the call UI takes over; leave the notification to the system
        }
        ACTION_DECLINE_CALL -> {
            if (callId == null) return false
            actions.declineCall(accountId, callId)
            true
        }
        ACTION_REPLY_MESSAGE -> {
            val text = replyText?.takeIf { it.isNotBlank() } ?: return false
            if (conversationId == null) return false
            actions.reply(accountId, conversationId, text)
            true
        }
        ACTION_MARK_READ -> {
            if (conversationId == null) return false
            actions.markRead(accountId, conversationId)
            true
        }
        ACTION_ACCEPT -> {
            if (conversationId == null) {
                // The trust-request notification only carries a conversation when the account
                // has exactly one pending request; otherwise the tap should just open the app.
                Log.w(TAG, "Accept without a resolvable conversation — opening app")
                return false
            }
            actions.acceptRequest(accountId, conversationId)
            true
        }
        ACTION_REQUEST_DECLINE -> {
            if (conversationId == null) return false
            actions.declineRequest(accountId, conversationId)
            true
        }
        UNNotificationDefaultActionIdentifier -> {
            // Tapping a message notification opens its conversation, as on Android, rather than
            // just the app. Only messages: a call is CallKit's to present, and a request's
            // conversation does not exist until it is accepted.
            if (categoryIdentifier == NOTIFICATION_CATEGORY_MESSAGE && conversationId != null) {
                actions.openConversation(accountId, conversationId)
            }
            false // the system removes a tapped notification itself
        }
        UNNotificationDismissActionIdentifier -> false
        else -> {
            Log.w(TAG, "Unhandled action: $actionIdentifier")
            false
        }
    }
}

private const val TAG = "IOSNotificationDelegate"
const val ACTION_ANSWER_CALL = "ANSWER_CALL"
const val ACTION_DECLINE_CALL = "DECLINE_CALL"
const val ACTION_REPLY_MESSAGE = "REPLY_MESSAGE"
const val ACTION_MARK_READ = "MARK_READ"
const val ACTION_ACCEPT = "ACCEPT_ACTION"
const val ACTION_REQUEST_DECLINE = "REQUEST_DECLINE_ACTION"
const val KEY_ACCOUNT_ID = "accountId"
const val KEY_CONVERSATION_ID = "conversationId"
const val KEY_CALL_ID = "callId"
const val KEY_CONFERENCE_ID = "conferenceId"
