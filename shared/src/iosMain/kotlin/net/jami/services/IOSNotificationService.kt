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
import org.jetbrains.compose.resources.getString
import net.jami.repository.SettingsRepository
import net.jami.utils.Log
import platform.Foundation.NSUUID
import platform.UserNotifications.*
import net.jami.services.IOSNotificationDelegate

// Extension functions for model properties
private fun Call.getDaemonIdString(): String =
    daemonId ?: ""

// Safe for groups; see conversationTitle(). This used to read Conversation.contact, which
// throws for a swarm of more than two, so every group message notification threw.
private fun Conversation.getDisplayName(): String = conversationTitle(this)

private fun Conversation.getLastMessage(): String? =
    lastEventFlow.value?.body

/**
 * iOS implementation of NotificationService.
 *
 * Uses UserNotifications framework (UNUserNotificationCenter) for local notifications.
 * Call notifications should ideally integrate with CallKit for the best user experience.
 * Enforces NotificationSettings via NotificationGuard.
 *
 * ## Note
 * This implementation requires notification permission to be requested at app launch:
 * ```swift
 * UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])
 * ```
 *
 * ## Categories
 * - `JAMI_CALL` - Call notifications with answer/decline actions
 * - `JAMI_MESSAGE` - Message notifications with reply action
 * - `JAMI_REQUEST` - Contact request notifications with accept/decline actions
 */
class IOSNotificationService(
    private val settingsRepository: SettingsRepository,
    private val notificationGuard: NotificationGuard,
    private val callKitManager: CallKitManagerApi,
    private val accountService: AccountService,
    private val contactService: ContactService,
    vCardService: VCardService,
) : NotificationService {

    private val communication = CommunicationNotifications(vCardService)

    /**
     * The caller's name, resolved the way CallKit does (T2, [resolveCallerName]) rather than
     * from `call.contact`, a nameless placeholder for an incoming call — the missed-call text
     * used to be the whole `jami:` URI.
     */
    private fun Call.getDisplayName(): String =
        resolveCallerName(accountService.getAccount(account), contactService, this)
            ?: peerUri.rawRingId.ifEmpty { peerUri.uri }

    private fun Conference.getDisplayName(): String =
        firstCall?.getDisplayName() ?: id

    private val notificationCenter = UNUserNotificationCenter.currentNotificationCenter()

    // Track active notifications
    private val activeNotifications = mutableMapOf<String, String>() // key -> notification id
    private var currentCallNotificationId: String? = null
    private var pendingScreenshareCallback: (() -> Unit)? = null
    private var pendingScreenshareConfId: String? = null

    /**
     * Notification work in the order it was asked for, one item at a time on the main thread.
     *
     * Titles come from Compose resources, whose getString suspends. Each call used to wrap it in
     * runBlocking, which held whichever thread posted the notification — the main thread
     * included — while the resource was read (I11). A queue rather than a launch per call keeps
     * a cancel from overtaking the notification it cancels.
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

    /**
     * The labels are loaded first and the categories built afterwards, in an ordinary
     * function: UserNotifications objects made between two suspensions of a coroutine crashed
     * the app at launch (EXC_BAD_ACCESS in +[UNNotificationAction actionWithIdentifier:...]).
     * The same split is used by every notification below.
     */
    private suspend fun setupNotificationCategories() {
        val labels = listOf(
            Res.string.action_call_accept, Res.string.action_call_decline, Res.string.notif_reply,
            Res.string.notif_send_reply, Res.string.write_a_message, Res.string.notif_mark_as_read,
            Res.string.accept, Res.string.decline,
        ).associateWith { getString(it) }
        registerCategories { labels.getValue(it) }
    }

    private fun registerCategories(label: (org.jetbrains.compose.resources.StringResource) -> String) {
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

        // Message category with reply and mark as read actions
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
            options = 0u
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

    /**
     * The text a notification may carry, given the "show names in notifications" setting.
     *
     * Off, every notification says only that something arrived: no contact name, no message
     * body. Unlike iOS's own lock-screen previews setting, this applies wherever the
     * notification is seen.
     */
    private fun hiddenNames(): Boolean = !notificationGuard.shouldShowNames()

    /**
     * Gives [content] the sound the user asked for, or no sound at all when they turned it off.
     *
     * Reading `shouldVibrate()` here, as every call site used to, meant the sound toggle did
     * nothing on iOS while the vibration toggle silenced notifications — vibration is not a
     * notification's to control on this platform. A custom sound URI is an Android
     * `content://` ringtone and means nothing to `UNNotificationSound`, so a user who picked
     * one gets the default rather than silence.
     */
    private fun applySound(content: UNMutableNotificationContent) {
        when (notificationGuard.notificationSound()) {
            NotificationSound.Silent -> Unit
            NotificationSound.Default,
            is NotificationSound.Custom -> content.setSound(UNNotificationSound.defaultSound())
        }
    }

    override fun showCallNotification(notifId: Int): Any? {
        // Check settings before showing
        if (!notificationGuard.shouldShowCallNotification()) {
            Log.d(TAG, "Call notifications disabled in settings")
            return null
        }

        val identifier = "call_$notifId"
        post { postCallNotification(identifier) }
        return identifier
    }

    private suspend fun postCallNotification(identifier: String) {
        currentCallNotificationId = identifier
        // Loaded before any UserNotifications object exists; see setupNotificationCategories.
        val title = getString(Res.string.notif_current_call)

        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            setCategoryIdentifier(CATEGORY_CALL)
            // Apply sound based on settings. Silent during quiet hours — the notification
            // is still delivered, so the call can be seen and answered. The sound setting
            // decides this, not the vibration one: on iOS vibration follows the ring/silent
            // switch and the system's haptic settings, and a notification cannot ask for it.
            if (!notificationGuard.shouldSilenceCallNotification()) {
                applySound(this)
            }
        }

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = content,
            trigger = null // Deliver immediately
        )

        notificationCenter.addNotificationRequest(request) { error ->
            if (error != null) {
                Log.e(TAG, "Failed to show call notification: ${error.localizedDescription}")
            } else {
                Log.d(TAG, "Showing call notification: $identifier")
            }
        }
    }

    override fun cancelCallNotification() {
        post { dropCallNotification() }
    }

    private fun dropCallNotification() {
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
        post { updateCallNotification(conference, remove, startScreenshare) }
    }

    private suspend fun updateCallNotification(conference: Conference, remove: Boolean, startScreenshare: Boolean) {
        if (remove) {
            dropCallNotification()
            return
        }

        // Check settings before showing
        if (!notificationGuard.shouldShowCallNotification()) {
            Log.d(TAG, "Call notifications disabled in settings")
            return
        }

        if (startScreenshare) {
            startPendingScreenshare(conference.id)
            return
        }

        val identifier = "call_${conference.id}"
        currentCallNotificationId = identifier

        val state = conference.state
        // For RINGING calls, CallKit already shows the native incoming-call UI.
        // Skip the UNNotification to avoid a duplicate banner.
        if (state == Call.CallStatus.RINGING) return
        val title = run {
            when (state) {
                Call.CallStatus.CURRENT, Call.CallStatus.HOLD ->
                    getString(Res.string.notif_current_call_title, conference.getDisplayName())
                else -> getString(Res.string.notif_current_call)
            }
        }
        val hiddenTitle = getString(Res.string.notif_incoming_call)

        val content = UNMutableNotificationContent().apply {
            setTitle(if (hiddenNames()) hiddenTitle else title)
            if (!hiddenNames()) setBody(conference.getDisplayName())
            setCategoryIdentifier(CATEGORY_CALL)
            // Apply sound based on settings. Silent during quiet hours — the notification
            // is still delivered, so the call can be seen and answered. The sound setting
            // decides this, not the vibration one: on iOS vibration follows the ring/silent
            // switch and the system's haptic settings, and a notification cannot ask for it.
            if (!notificationGuard.shouldSilenceCallNotification()) {
                applySound(this)
            }
            setUserInfo(buildMap<Any?, Any?> {
                put(KEY_ACCOUNT_ID, conference.accountId)
                put(KEY_CONFERENCE_ID, conference.id)
                conference.firstCall?.daemonId?.let { put(KEY_CALL_ID, it) }
            })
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
        post { postMissedCallNotification(call) }
    }

    private suspend fun postMissedCallNotification(call: Call) {
        val identifier = "missed_${call.getDaemonIdString()}"
        val title = getString(Res.string.notif_missed_incoming_call)

        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            if (!hiddenNames()) setBody(call.getDisplayName())
            applySound(this)
        }
        // The caller's photo in place of the app icon. Not with names hidden: the photo says
        // who it was as plainly as the name does.
        val shown = if (hiddenNames()) content else communication.forMissedCall(
            content = content,
            accountId = call.account,
            contact = call.contact,
            peerUri = call.peerUri,
            callerName = call.getDisplayName(),
            hadVideo = call.hasVideo(),
        )

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = shown,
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
        post { postGroupCallNotification(conversation, remove) }
    }

    private suspend fun postGroupCallNotification(conversation: Conversation, remove: Boolean) {
        val identifier = "group_call_${conversation.uri.uri}"

        if (remove) {
            notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
            Log.d(TAG, "Removed group call notification: $identifier")
            return
        }

        val title = getString(Res.string.notif_inprogress_group_call)
        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            setBody(conversation.getDisplayName())
            setCategoryIdentifier(CATEGORY_CALL)
            applySound(this)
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
        // Check settings before showing
        if (!notificationGuard.shouldShowMessageNotification()) {
            Log.d(TAG, "Message notifications disabled in settings")
            return
        }

        val conversationKey = "${conversation.accountId}_${conversation.uri.uri}"
        val identifier = "message_$conversationKey"
        activeNotifications[conversationKey] = identifier

        val lastMessage = conversation.getLastMessage() ?: return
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
            // Apply sound based on settings — the sound setting, not the vibration one; see
            // applySound().
            applySound(this)
            // The number of conversations with an unread message notification. It used to be a
            // constant 1 that nothing ever cleared, so the icon kept a badge after reading.
            setBadge(platform.Foundation.NSNumber(int = activeNotifications.size))
            setUserInfo(mapOf<Any?, Any?>(
                KEY_ACCOUNT_ID to conversation.accountId,
                KEY_CONVERSATION_ID to conversation.uri.uri
            ))
            setThreadIdentifier(conversation.uri.uri) // For grouping notifications
        }
        // The sender's photo and name as a Communication Notification. Not with names hidden:
        // the photo identifies the sender as plainly as the name, and a donation would put the
        // name into Siri and share-sheet suggestions too.
        val shown = if (hiddenNames()) content
            else communication.forMessage(content, conversation, lastMessage)

        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = identifier,
            content = shown,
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
        post { dropTextNotification(accountId, contact) }
    }

    private fun dropTextNotification(accountId: String, contact: Uri) {
        val conversationKey = "${accountId}_${contact.uri}"
        activeNotifications.remove(conversationKey)?.let { identifier ->
            notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
            Log.d(TAG, "Cancelled text notification: $conversationKey")
        }
        updateAppBadge()
    }

    private fun updateAppBadge() {
        notificationCenter.setBadgeCount(activeNotifications.size.toLong()) { error ->
            if (error != null) Log.w(TAG, "setBadgeCount failed: ${error.localizedDescription}")
        }
    }

    override fun cancelAll() {
        post { dropAll() }
    }

    private fun dropAll() {
        notificationCenter.removeAllDeliveredNotifications()
        notificationCenter.removeAllPendingNotificationRequests()
        activeNotifications.clear()
        currentCallNotificationId = null
        updateAppBadge()
        Log.d(TAG, "Cancelled all notifications")
    }

    // ==================== Trust Request Notifications ====================

    override fun showIncomingTrustRequestNotification(account: Account) {
        post { postTrustRequestNotification(account) }
    }

    private suspend fun postTrustRequestNotification(account: Account) {
        val identifier = "request_${account.accountId}"
        val pending = account.getPending().toList()
        // Before the settings check: a notification posted while requests were still notified
        // must go once the last request is answered, even if the setting has been switched off
        // since.
        if (pending.isEmpty()) {
            dropTrustRequestNotification(account.accountId)
            Log.d(TAG, "No pending requests left; cancelled notification for ${account.accountId}")
            return
        }

        if (!notificationGuard.shouldShowRequestNotification()) {
            Log.d(TAG, "Contact request notifications disabled in settings")
            return
        }
        val single = pending.singleOrNull()
        val title = getString(Res.string.new_invitation_request_title)
        // The sender, or a count when there is more than one. This was
        // account.displayUsername — the *local* account's own name, which told the user
        // nothing about who was asking.
        val body = when {
            // Names hidden: the count is not a name, so it still goes out.
            hiddenNames() && single != null -> getString(Res.string.notif_hidden_request_title)
            single != null -> single.title.ifEmpty { single.uri.rawRingId }
            else -> getString(Res.string.invitation_message, pending.size)
        }

        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            setBody(body)
            // Accept and Decline only when there is exactly one request for them to act on, as
            // on Android. The "N contact requests" summary carries no conversation, so its
            // buttons did nothing — and as background actions they did not even open the app.
            // Without a category it has no buttons, and a tap opens the app.
            if (single != null) setCategoryIdentifier(CATEGORY_REQUEST)
            // Apply sound based on settings — the sound setting, not the vibration one; see
            // applySound().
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
        post { dropTrustRequestNotification(accountId) }
    }

    private fun dropTrustRequestNotification(accountId: String) {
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
            setSound(null) // No sound for progress updates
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
        post { postLocationNotification(account, contact, conversation) }
    }

    private suspend fun postLocationNotification(account: Account, contact: Contact, conversation: Conversation) {
        val identifier = "location_${contact.uri.uri}"

        val title = getString(Res.string.notif_location_title, contact.displayName.orEmpty())
        val content = UNMutableNotificationContent().apply {
            setTitle(title)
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
        post { dropLocationNotification(account, contact) }
    }

    private fun dropLocationNotification(account: Account, contact: Contact) {
        val identifier = "location_${contact.uri.uri}"
        notificationCenter.removeDeliveredNotificationsWithIdentifiers(listOf(identifier))
        Log.d(TAG, "Cancelled location notification for contact: ${contact.uri.uri}")
    }

    // ==================== Service Notification ====================

    override val serviceNotification: Any
        get() = Unit // iOS doesn't have foreground service notifications

    override fun onConnectionUpdate(connected: Boolean) {
        // iOS doesn't need a persistent service notification
        Log.d(TAG, "Connection status updated: connected=$connected")
    }

    // ==================== Push Notifications ====================

    override fun processPush() {
        Log.d(TAG, "Processing push notification")
        // Push notifications are handled by AppDelegate/NotificationService extension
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
        private const val TAG = "IOSNotificationService"

        // Categories
        const val CATEGORY_CALL = NOTIFICATION_CATEGORY_CALL
        const val CATEGORY_MESSAGE = NOTIFICATION_CATEGORY_MESSAGE
        const val CATEGORY_REQUEST = NOTIFICATION_CATEGORY_REQUEST

    }
}
