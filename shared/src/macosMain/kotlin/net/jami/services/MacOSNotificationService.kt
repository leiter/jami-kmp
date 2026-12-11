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

import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import net.jami.model.*
import net.jami.repository.SettingsRepository
import net.jami.utils.Log
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSUUID
import platform.UserNotifications.*

// Extension functions for model properties
private fun Call.getDisplayName(): String =
    contact?.displayName ?: peerUri.uri

private fun Call.getDaemonIdString(): String =
    daemonId ?: ""

private fun Conference.getDisplayName(): String =
    firstCall?.getDisplayName() ?: id

// Safe for groups (conversationTitle, shared with iOS). This read Conversation.contact, which
// throws for a swarm of more than two.
private fun Conversation.getDisplayName(): String = conversationTitle(this)

private fun Conversation.getLastMessage(): String? =
    lastEventFlow.value?.body

/**
 * macOS implementation of NotificationService.
 *
 * Message and contact-request notifications follow IOSNotificationService: the same category
 * ids, action ids and userInfo keys, so IOSNotificationDelegate (appleMain, installed by
 * MacOSApp) handles their taps and buttons on both platforms. Permission is requested at launch
 * by MacOSApp. Call notifications are still the original macOS ones (M6 in doc/plan_macos.md).
 */
class MacOSNotificationService(
    private val settingsRepository: SettingsRepository,
    private val notificationGuard: NotificationGuard,
) : NotificationService {

    private val notificationCenter = UNUserNotificationCenter.currentNotificationCenter()

    // Track active notifications
    private val activeNotifications = mutableMapOf<String, String>()
    private var currentCallNotificationId: String? = null
    private var pendingScreenshareCallback: (() -> Unit)? = null
    private var pendingScreenshareConfId: String? = null

    /**
     * Notification work in order, one item at a time on the main thread — as on iOS. Titles come
     * from Compose resources, whose getString suspends; runBlocking on the posting thread is what
     * this replaced there (I11), and a queue keeps a cancel from overtaking its notification.
     */
    private val work = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun post(block: suspend () -> Unit) {
        work.trySend(block)
    }

    init {
        scope.launch {
            for (block in work) {
                try {
                    block()
                } catch (e: Exception) {
                    Log.e(TAG, "Notification work failed: ${e.message}")
                }
            }
        }
        post { setupNotificationCategories() }
    }

    private fun hiddenNames(): Boolean = !notificationGuard.shouldShowNames()

    /** The sound the user asked for, or none (see IOSNotificationService.applySound). */
    private fun applySound(content: UNMutableNotificationContent) {
        when (notificationGuard.notificationSound()) {
            NotificationSound.Silent -> Unit
            NotificationSound.Default,
            is NotificationSound.Custom -> content.setSound(UNNotificationSound.defaultSound())
        }
    }

    /**
     * Labels first, objects afterwards in an ordinary function: UserNotifications objects made
     * between two suspensions of a coroutine crashed iOS at launch (see IOSNotificationService).
     */
    private suspend fun setupNotificationCategories() {
        val labels = listOf(
            Res.string.action_call_accept, Res.string.action_call_decline, Res.string.notif_reply,
            Res.string.notif_send_reply, Res.string.write_a_message, Res.string.notif_mark_as_read,
            Res.string.accept, Res.string.decline,
        ).associateWith { getString(it) }
        registerCategories { labels.getValue(it) }
    }

    private fun registerCategories(label: (StringResource) -> String) {
        // Call category with answer/decline actions
        val answerAction = UNNotificationAction.actionWithIdentifier(
            identifier = ACTION_ANSWER_CALL,
            title = label(Res.string.action_call_accept),
            options = UNNotificationActionOptionForeground
        )
        val declineAction = UNNotificationAction.actionWithIdentifier(
            identifier = ACTION_DECLINE_CALL,
            title = label(Res.string.action_call_decline),
            options = UNNotificationActionOptionDestructive
        )
        val callCategory = UNNotificationCategory.categoryWithIdentifier(
            identifier = CATEGORY_CALL,
            actions = listOf(answerAction, declineAction),
            intentIdentifiers = emptyList<String>(),
            options = UNNotificationCategoryOptionCustomDismissAction
        )

        // Message category with reply and mark-as-read actions
        val replyAction = UNTextInputNotificationAction.actionWithIdentifier(
            identifier = ACTION_REPLY_MESSAGE,
            title = label(Res.string.notif_reply),
            options = UNNotificationActionOptionNone,
            textInputButtonTitle = label(Res.string.notif_send_reply),
            textInputPlaceholder = label(Res.string.write_a_message)
        )
        val markReadAction = UNNotificationAction.actionWithIdentifier(
            identifier = ACTION_MARK_READ,
            title = label(Res.string.notif_mark_as_read),
            options = UNNotificationActionOptionNone
        )
        val messageCategory = UNNotificationCategory.categoryWithIdentifier(
            identifier = CATEGORY_MESSAGE,
            actions = listOf(replyAction, markReadAction),
            intentIdentifiers = emptyList<String>(),
            options = UNNotificationCategoryOptionNone
        )

        // Request category with accept/decline actions
        val acceptAction = UNNotificationAction.actionWithIdentifier(
            identifier = ACTION_ACCEPT,
            title = label(Res.string.accept),
            options = UNNotificationActionOptionNone
        )
        val requestDeclineAction = UNNotificationAction.actionWithIdentifier(
            identifier = ACTION_REQUEST_DECLINE,
            title = label(Res.string.decline),
            options = UNNotificationActionOptionDestructive
        )
        val requestCategory = UNNotificationCategory.categoryWithIdentifier(
            identifier = CATEGORY_REQUEST,
            actions = listOf(acceptAction, requestDeclineAction),
            intentIdentifiers = emptyList<String>(),
            options = UNNotificationCategoryOptionNone
        )

        notificationCenter.setNotificationCategories(
            setOf(callCategory, messageCategory, requestCategory)
        )
    }

    // ==================== Call Notifications ====================

    override fun showCallNotification(notifId: Int): Any? {
        if (!notificationGuard.shouldShowCallNotification()) {
            Log.d(TAG, "showCallNotification: suppressed by notification settings")
            return null
        }
        val identifier = "call_$notifId"
        currentCallNotificationId = identifier

        val content = UNMutableNotificationContent().apply {
            setTitle("Jami Call")
            setBody("Ongoing call")
            setCategoryIdentifier(CATEGORY_CALL)
            setSound(UNNotificationSound.defaultSound())
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show call notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Showing call notification: $identifier")
            }
        }

        return identifier
    }

    override fun cancelCallNotification() {
        currentCallNotificationId?.let { id ->
            notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(id))
            notificationCenter.removePendingNotificationRequestsWithIdentifiers(listOf(id))
            Log.d(TAG, "Cancelled call notification: $id")
        }
        currentCallNotificationId = null
    }

    override fun removeCallNotification() {
        cancelCallNotification()
    }

    override suspend fun handleCallNotification(
        conference: Conference,
        remove: Boolean,
        startScreenshare: Boolean
    ) {
        if (remove) {
            cancelCallNotification()
            return
        }

        if (startScreenshare) {
            startPendingScreenshare(conference.id)
            return
        }

        val identifier = "call_${conference.id}"
        currentCallNotificationId = identifier

        val state = conference.state
        val title = when (state) {
            Call.CallStatus.RINGING -> "Incoming Call"
            Call.CallStatus.CURRENT, Call.CallStatus.HOLD -> "Ongoing Call"
            else -> "Call"
        }

        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            setBody(conference.getDisplayName())
            setCategoryIdentifier(CATEGORY_CALL)
            setSound(UNNotificationSound.defaultSound())
            setUserInfo(mapOf("confId" to conference.id))
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show call notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Showing call notification for conference: ${conference.id}")
            }
        }
    }

    override fun preparePendingScreenshare(conference: Conference, callback: () -> Unit) {
        pendingScreenshareConfId = conference.id
        pendingScreenshareCallback = callback
        Log.d(TAG, "Prepared pending screenshare for conference: ${conference.id}")
    }

    override fun startPendingScreenshare(confId: String) {
        if (pendingScreenshareConfId == confId) {
            pendingScreenshareCallback?.invoke()
            pendingScreenshareCallback = null
            pendingScreenshareConfId = null
            Log.d(TAG, "Started pending screenshare for conference: $confId")
        }
    }

    override fun showMissedCallNotification(call: Call) {
        val identifier = "missed_${call.getDaemonIdString()}"

        val content = UNMutableNotificationContent().apply {
            setTitle("Missed Call")
            setBody("From ${call.getDisplayName()}")
            setSound(UNNotificationSound.defaultSound())
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show missed call notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Showing missed call notification: $identifier")
            }
        }
    }

    override fun showGroupCallNotification(conversation: Conversation, remove: Boolean) {
        val identifier = "group_call_${conversation.uri.uri}"

        if (remove) {
            notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
            Log.d(TAG, "Removed group call notification: $identifier")
            return
        }

        val content = UNMutableNotificationContent().apply {
            setTitle("Group Call")
            setBody("Ongoing group call in ${conversation.getDisplayName()}")
            setCategoryIdentifier(CATEGORY_CALL)
            setSound(UNNotificationSound.defaultSound())
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show group call notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Showing group call notification: $identifier")
            }
        }
    }

    // ==================== Text Notifications ====================

    override fun showTextNotification(conversation: Conversation) {
        post { postTextNotification(conversation) }
    }

    private suspend fun postTextNotification(conversation: Conversation) {
        if (!notificationGuard.shouldShowMessageNotification()) {
            Log.d(TAG, "showTextNotification: suppressed by notification settings")
            return
        }
        val conversationKey = "${conversation.accountId}_${conversation.uri.uri}"
        val identifier = "message_$conversationKey"

        val lastMessage = conversation.getLastMessage() ?: return
        activeNotifications[conversationKey] = identifier
        val senderName = conversation.getDisplayName()
        val hiddenTitle = getString(Res.string.notif_hidden_message_title)

        val content = UNMutableNotificationContent().apply {
            if (hiddenNames()) {
                setTitle(hiddenTitle)
            } else {
                setTitle(senderName)
                setBody(lastMessage)
            }
            setCategoryIdentifier(CATEGORY_MESSAGE)
            applySound(this)
            // The keys IOSNotificationDelegate reads: "conversationUri" here left Reply, Mark as
            // read and the tap without a conversation to act on.
            setUserInfo(mapOf<Any?, Any?>(
                KEY_ACCOUNT_ID to conversation.accountId,
                KEY_CONVERSATION_ID to conversation.uri.uri
            ))
            setThreadIdentifier(conversation.uri.uri)
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show text notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Showing text notification for conversation: $conversationKey")
            }
        }
    }

    override fun cancelTextNotification(accountId: String, contact: Uri) {
        val conversationKey = "${accountId}_${contact.uri}"
        activeNotifications.remove(conversationKey)?.let { identifier ->
            notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
            Log.d(TAG, "Cancelled text notification: $conversationKey")
        }
    }

    override fun cancelAll() {
        notificationCenter.removeAllDeliveredNotifications()
        notificationCenter.removeAllPendingNotificationRequests()
        activeNotifications.clear()
        currentCallNotificationId = null
        Log.d(TAG, "Cancelled all notifications")
    }

    // ==================== Trust Request Notifications ====================

    override fun showIncomingTrustRequestNotification(account: Account) {
        post { postTrustRequestNotification(account) }
    }

    /** As IOSNotificationService.postTrustRequestNotification. */
    private suspend fun postTrustRequestNotification(account: Account) {
        val identifier = "request_${account.accountId}"
        val pending = account.getPending().toList()
        // Before the settings check: once the last request is answered its notification goes,
        // even if the setting was switched off in between.
        if (pending.isEmpty()) {
            notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
            return
        }
        if (!notificationGuard.shouldShowRequestNotification()) {
            Log.d(TAG, "showIncomingTrustRequestNotification: suppressed by notification settings")
            return
        }
        val single = pending.singleOrNull()
        val title = getString(Res.string.new_invitation_request_title)
        // The sender, or a count when there is more than one.
        val body = when {
            hiddenNames() && single != null -> getString(Res.string.notif_hidden_request_title)
            single != null -> single.title.ifEmpty { single.uri.rawRingId }
            else -> getString(Res.string.invitation_message, pending.size)
        }

        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            setBody(body)
            // Buttons only when there is exactly one request for them to act on, as on iOS and
            // Android; the summary carries no conversation, and a tap opens the app.
            if (single != null) setCategoryIdentifier(CATEGORY_REQUEST)
            applySound(this)
            setUserInfo(buildMap<Any?, Any?> {
                put(KEY_ACCOUNT_ID, account.accountId)
                single?.let { put(KEY_CONVERSATION_ID, it.uri.uri) }
            })
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show trust request notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Showing trust request notification for account: ${account.accountId}")
            }
        }
    }

    override fun cancelTrustRequestNotification(accountId: String) {
        val identifier = "request_$accountId"
        notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
        Log.d(TAG, "Cancelled trust request notification for account: $accountId")
    }

    // ==================== File Transfer Notifications ====================

    override fun showFileTransferNotification(conversation: Conversation, info: DataTransfer) {
        val identifier = "transfer_${info.fileId ?: info.id}"

        val progress = if (info.totalSize > 0) {
            ((info.bytesProgress * 100) / info.totalSize).toInt()
        } else {
            0
        }

        val content = UNMutableNotificationContent().apply {
            setTitle(info.displayName)
            setBody("${info.bytesProgress} / ${info.totalSize} bytes ($progress%)")
            setSound(null)
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show file transfer notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Showing file transfer notification: ${info.fileId}, progress: $progress%")
            }
        }
    }

    override fun handleDataTransferNotification(
        transfer: DataTransfer,
        conversation: Conversation,
        remove: Boolean
    ) {
        val fileId = transfer.fileId ?: transfer.id.toString()

        if (remove) {
            removeTransferNotification(conversation.accountId, conversation.uri, fileId)
            return
        }

        showFileTransferNotification(conversation, transfer)
    }

    override fun removeTransferNotification(
        accountId: String,
        conversationUri: Uri,
        fileId: String
    ) {
        val identifier = "transfer_$fileId"
        notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
        Log.d(TAG, "Removed file transfer notification: $fileId")
    }

    override fun getDataTransferNotification(notificationId: Int): Any? {
        return null
    }

    override fun cancelFileNotification(notificationId: Int) {
        val identifier = "transfer_$notificationId"
        notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
        Log.d(TAG, "Cancelled file notification: $notificationId")
    }

    // ==================== Location Notifications ====================

    override fun showLocationNotification(
        account: Account,
        contact: Contact,
        conversation: Conversation
    ) {
        val identifier = "location_${contact.uri.uri}"

        val content = UNMutableNotificationContent().apply {
            setTitle("Location Sharing")
            setBody("Sharing location with ${contact.displayName}")
            setSound(null)
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show location notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Showing location notification for contact: ${contact.uri.uri}")
            }
        }
    }

    override fun cancelLocationNotification(account: Account, contact: Contact) {
        val identifier = "location_${contact.uri.uri}"
        notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
        Log.d(TAG, "Cancelled location notification for contact: ${contact.uri.uri}")
    }

    // ==================== Service Notification ====================

    override val serviceNotification: Any
        get() = Unit // macOS doesn't have foreground service notifications

    override fun onConnectionUpdate(connected: Boolean) {
        // macOS doesn't need a persistent service notification
        // Could update menu bar icon if implemented
        Log.d(TAG, "Connection status updated: connected=$connected")
    }

    // ==================== Push Notifications ====================

    override fun processPush() {
        Log.d(TAG, "Processing push notification")
    }

    override fun testPushNotification(accountId: String) {
        val identifier = "test_push"

        val content = UNMutableNotificationContent().apply {
            setTitle("Push Test")
            setBody("Push notification working for account: $accountId")
            setSound(UNNotificationSound.defaultSound())
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show test push notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Test push notification shown for account: $accountId")
            }
        }
    }

    companion object {
        private const val TAG = "MacOSNotificationService"

        // Categories — shared with iOS (AppleNotifications.kt). Action ids are the top-level
        // ACTION_* constants next to IOSNotificationDelegate; macOS used its own ids before, which
        // no delegate knew.
        const val CATEGORY_CALL = NOTIFICATION_CATEGORY_CALL
        const val CATEGORY_MESSAGE = NOTIFICATION_CATEGORY_MESSAGE
        const val CATEGORY_REQUEST = NOTIFICATION_CATEGORY_REQUEST
    }
}
