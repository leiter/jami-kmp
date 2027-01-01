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

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri as AndroidUri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import android.graphics.BitmapFactory
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.jami.model.*
import net.jami.repository.SettingsRepository
import net.jami.ui.platform.LocalPrefKeys
import net.jami.ui.platform.LocalPrefs
import net.jami.model.settings.NotificationVisibility
import net.jami.utils.Log
import org.jetbrains.compose.resources.getString

// Returns the best available human-readable name for a call peer.
// Priority: contact displayName → registered username → first 12 chars of Jami hash.
private fun Call.getBestName(): String {
    val c = contact
    if (c != null) {
        return c.displayName?.takeIf { it.isNotBlank() }
            ?: c.username?.takeIf { it.isNotBlank() }
            ?: peerUri.rawRingId.take(12).ifEmpty { peerUri.uri }
    }
    return peerUri.rawRingId.take(12).ifEmpty { peerUri.uri }
}

private fun Conference.getBestName(): String = firstCall?.getBestName() ?: id

/**
 * Whether a name is really a raw identifier: a Jami fingerprint, a truncated one, or a
 * conference id. These reach the UI through the `rawRingId` fallbacks above, and showing one to
 * a person is worse than showing nothing.
 */
internal fun String.looksLikeARawId(): Boolean {
    val t = trim()
    if (t.length < 8) return false
    return t.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
}

private fun Call.getDaemonIdString(): String =
    daemonId ?: ""

// contactOrNull, not contact: that one throws for a group, so no group message was ever notified.
private fun Conversation.getBestName(): String =
    if (isGroup) title.ifBlank { uri.rawRingId.take(12) }
    else contactOrNull?.let { c ->
        c.displayName?.takeIf { it.isNotBlank() }
            ?: c.username?.takeIf { it.isNotBlank() }
    } ?: profileFlow.value.displayName?.takeIf { it.isNotEmpty() }
    ?: uri.rawRingId.take(12).ifEmpty { uri.uri }

private fun Conversation.getLastMessage(): String? =
    lastEventFlow.value?.body

/**
 * Android implementation of NotificationService.
 *
 * Uses Android NotificationManager and NotificationCompat for system notifications.
 * Supports notification channels (Android 8.0+), actions, and progress updates.
 * Enforces NotificationSettings via NotificationGuard.
 *
 * ## Notification Channels
 * - `jami_calls` - Call notifications (high importance)
 * - `jami_messages` - Message notifications (default importance)
 * - `jami_file_transfer` - File transfer notifications (low importance)
 * - `jami_service` - Foreground service notification (min importance)
 *
 * ## Usage
 * This service is typically injected via Koin and used by ConversationFacade and CallService.
 */
class AndroidNotificationService(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val notificationGuard: NotificationGuard,
    private val telecomManager: JamiTelecomManager,
    private val contactService: ContactService,
    private val accountService: AccountService,
    private val vCardService: VCardService,
) : NotificationService {

    /**
     * Post a notification, and never take the app down if the platform refuses it.
     *
     * `NotificationManager.notify` throws [IllegalArgumentException] for a notification the
     * platform considers malformed, and on Android 14+ that includes a perfectly ordinary
     * CallStyle one that is not backed by a foreground service. We hit it for real: when a
     * second member joined a hosted group call, the host tried to post a CallStyle notification
     * for the joining call, the platform rejected it with
     *
     *     CallStyle notifications must be for a foreground service or user initated job
     *     or use a fullScreenIntent
     *
     * and because the throw happened on a coroutine dispatcher with no handler, it killed the
     * process — so from the user's side the host "hung up" the moment anyone joined
     * (two phones, 2026-12-31).
     *
     * A notification that cannot be shown is a cosmetic loss. Losing the call, the daemon and
     * every conversation with it is not, so this never rethrows.
     */
    private fun notifySafely(notifId: Int, notification: Notification) {
        try {
            notificationManager.notify(notifId, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Notification $notifId refused by the platform: ${e.message}")
        }
    }

    /**
     * The name to put on a call notification.
     *
     * [Conference.getBestName] walks `firstCall` -> the peer's `rawRingId.take(12)` -> the
     * conference id, and for a group call every one of those is a **hex string**: a hosted
     * conference's peer uri is the swarm id, which resolves to no contact. A notification
     * reading `a505c42cb947` tells the user nothing about who is calling. Reported after
     * answering a group call, 2027-01-01.
     *
     * A conference that belongs to a conversation has a better name available -- the
     * conversation's own, which covers a named group, an unnamed one (its members' names) and
     * a 1:1 alike. That is preferred, and a hex-looking answer is refused at the end rather
     * than shown: "Ongoing call" says less but lies less.
     */
    private suspend fun Conference.notificationName(): String {
        val account = runCatching { accountService.getAccount(accountId) }.getOrNull()
        val fromConversation = account?.let { acc ->
            // A conference the daemon *hosts* names its conversation...
            conversationId?.let { runCatching { acc.getSwarm(it) }.getOrNull() }
            // ...and one that was *joined* does not. The daemon hands a joiner an ordinary call
            // id and no conversation at all, which is why the joiner was the direction showing a
            // raw id (two phones, 2027-01-01). Its peer uri is the swarm uri, and that resolves
            // to the same conversation.
                ?: firstCall?.peerUri?.let { uri -> runCatching { acc.getByUri(uri) }.getOrNull() }
        }?.getBestName()
        val candidate = fromConversation?.takeIf { it.isNotBlank() } ?: getBestName()
        return if (candidate.looksLikeARawId()) getString(Res.string.notif_current_call)
        else candidate
    }

    /** The last fully-built call notification, reused by the call foreground service. */
    private var lastCallNotification: android.app.Notification? = null

    /** TV: calls go to the call screen, not to notifications (doc/plan_tv.md, A1). */
    private val isTv: Boolean by lazy { isAndroidTv(context) }

    /** TV: conferences whose call screen was already opened, so each opens it once. */
    private val tvCallScreensOpened = mutableSetOf<String>()

    private val notificationManager: NotificationManager by lazy {
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    // Resolve the app's own notification icon by name so shared module doesn't need
    // a compile-time dependency on android-app's R class.
    private val smallIcon: Int by lazy {
        context.resources.getIdentifier("ic_jami_24", "drawable", context.packageName)
            .takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
    }

    // Track active notifications
    private val activeCallNotifications = mutableSetOf<Int>()
    private val selfUser: Person by lazy {
        Person.Builder().setName(runBlocking { getString(Res.string.conversation_info_contact_you) }).build()
    }
    private val activeTextNotifications = mutableMapOf<String, Int>() // conversationId -> notifId
    private val activeTransferNotifications = mutableMapOf<String, Int>() // fileId -> notifId
    private var currentCallNotificationId: Int? = null

    /**
     * The variant channel id currently live for each base channel id, so the common case —
     * settings unchanged since the last notification — costs nothing. Process-local: an empty
     * map only means the next notification re-checks against the system, which is cheap and
     * idempotent.
     */
    private val liveChannelVariants = mutableMapOf<String, String>()

    private var pendingScreenshareCallback: (() -> Unit)? = null
    private var pendingScreenshareConfId: String? = null

    init {
        createNotificationChannels()
    }

    // ==================== Notification Channels ====================

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channels = listOf(
                // CHANNEL_CALLS itself is not here: its sound is the user's chosen ringtone,
                // so it is built on demand by callsChannel() under an id that encodes the
                // ringtone. See ensureChannelVariant().
                // The same channel without sound or vibration, used for calls that arrive
                // during the user's quiet hours. A separate channel is the only way to do
                // this: from API 26 the channel owns the sound, so no builder call can mute
                // a notification posted to CHANNEL_CALLS. Importance stays HIGH so the call
                // still gets its heads-up banner and full-screen intent — quiet hours are
                // about silence, not about hiding the call. Does not bypass DND: a user who
                // has both set has asked for quiet twice.
                NotificationChannel(
                    CHANNEL_CALLS_SILENT,
                    runBlocking { getString(Res.string.notif_channel_incoming_calls_silent) },
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    setShowBadge(true)
                    enableVibration(false)
                    setSound(null, null)
                },
                NotificationChannel(
                    CHANNEL_FILE_TRANSFER,
                    runBlocking { getString(Res.string.notif_channel_file_transfer) },
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                    enableVibration(false)
                },
                // v2: recreated at IMPORTANCE_LOW (was IMPORTANCE_MIN — no status bar icon)
                NotificationChannel(
                    CHANNEL_SERVICE,
                    runBlocking { getString(Res.string.notif_channel_background_service) },
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = runBlocking { getString(Res.string.notif_channel_background_service_descr) }
                    setShowBadge(false)
                    enableVibration(false)
                }
            )
            notificationManager.createNotificationChannels(channels)
        }
    }

    /**
     * The id of the channel to post to for [base], creating it first if the user's current
     * sound and vibration settings call for a channel this device has not seen.
     *
     * Android fixes a channel's sound and vibration when the channel is created and ignores
     * every later change — the `Notification.Builder` calls have been inert since API 26, and
     * deleting the channel does not help either: recreated under an id it has held before, it
     * comes back with its old settings. That is why [CHANNEL_MESSAGES] and [CHANNEL_REQUESTS]
     * are no longer in [createNotificationChannels] and are built here instead, under an id
     * that encodes the settings ([NotificationChannelIds]).
     *
     * Stale siblings — including the plain, un-suffixed channel earlier versions created — are
     * deleted, so the system settings screen shows one entry per base channel, not a pile. The
     * user's own edits to a channel survive, because the same settings always map back to the
     * same id.
     */
    private fun ensureChannelVariant(
        base: String,
        name: String,
        importance: Int,
        sound: NotificationSound,
        vibrate: Boolean,
        showBadge: Boolean,
        soundUsage: Int,
        bypassDnd: Boolean = false,
        vibrationPattern: LongArray? = null,
    ): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return base
        val id = NotificationChannelIds.variant(base, sound, vibrate)
        if (liveChannelVariants[base] == id) return id

        notificationManager.notificationChannels
            .filter { it.id != id && NotificationChannelIds.isVariantOf(base, it.id) }
            .forEach { notificationManager.deleteNotificationChannel(it.id) }

        val channel = NotificationChannel(id, name, importance).apply {
            setShowBadge(showBadge)
            enableVibration(vibrate)
            // Only meaningful with vibration on; a null pattern leaves the platform default.
            if (vibrate && vibrationPattern != null) this.vibrationPattern = vibrationPattern
            if (bypassDnd) setBypassDnd(true)
            when (sound) {
                // Silent is the whole point of the fix: a null sound means *default* to the
                // platform, so "sound off" has to be said with setSound(null, null).
                NotificationSound.Silent -> setSound(null, null)
                // Left alone: a channel's own default is the platform default sound.
                NotificationSound.Default -> Unit
                is NotificationSound.Custom -> setSound(
                    AndroidUri.parse(sound.uri),
                    AudioAttributes.Builder()
                        .setUsage(soundUsage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
            }
        }
        notificationManager.createNotificationChannel(channel)
        liveChannelVariants[base] = id
        Log.d(TAG, "Notification channel $base now posting to $id")
        return id
    }

    // ==================== Caller identity ====================

    /**
     * The contact's avatar as a notification icon, or null when there is none to show.
     *
     * Decodes on the calling thread, which is acceptable here because the bytes are the
     * already-downscaled profile picture held in memory (ContactService caps it at 512 px) —
     * not a file read. Adaptive, so the platform masks it to a circle in the notification.
     */
    private fun avatarIcon(bytes: ByteArray?): IconCompat? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?.let { IconCompat.createWithAdaptiveBitmap(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to decode an avatar for a notification", e)
            null
        }
    }

    /**
     * The peer as a [Person]: their name and picture.
     *
     * Resolved through [ContactService] rather than from the [Call]'s own contact. A call from
     * someone not yet in the cache gets a bare placeholder Contact created for it, carrying
     * neither display name nor username, so the notification showed a truncated hash — a real
     * call from "peace4us" announced itself as "d9f8c7f0bf76". The cached contact knows both,
     * and knows the avatar too.
     *
     * [fallbackName] is used when the contact has no name at all, so the caller decides
     * whether that is a hash or a privacy placeholder.
     */
    private fun callerPerson(accountId: String, uri: Uri, fallbackName: String): Person {
        // The account's contact store. ContactService used to keep a second cache of bare
        // placeholders, and asking it made a call from "peace4us" announce itself as
        // "d9f8c7f0bf76"; since 2026-11-25 it hands out the account's objects, so the fallback
        // below finds the same contact.
        val contact = runCatching { accountService.getAccount(accountId)?.getContactFromCache(uri) }
            .getOrNull()
            ?: runCatching { contactService.findContactInCache(accountId, uri) }.getOrNull()
        val name = contact?.displayName?.takeIf { it.isNotBlank() }
            ?: contact?.username?.takeIf { it.isNotBlank() }
            ?: fallbackName
        // The contact's in-memory profile only carries a picture if a vCard happened to
        // arrive this session; the conversation list reads the peer's vcf from disk instead,
        // which is why every other screen had the avatar and the notification did not.
        // VCardService caches in memory after the first read, so this is not a disk hit per
        // notification.
        val avatar = contact?.let { it.customProfile.avatar ?: it.loadedProfile.avatar }
            ?: runCatching { vCardService.loadPeerAvatar(accountId, uri.rawRingId) }.getOrNull()
        return Person.Builder()
            .setName(name)
            .setKey(uri.rawRingId)
            .apply { avatarIcon(avatar)?.let { setIcon(it) } }
            .setImportant(true)
            .build()
    }

    /** The channel messages are posted to under the user's current sound/vibration settings. */
    private fun messagesChannel(): String = ensureChannelVariant(
        base = CHANNEL_MESSAGES,
        name = runBlocking { getString(Res.string.notif_channel_messages) },
        importance = NotificationManager.IMPORTANCE_HIGH,
        sound = notificationGuard.notificationSound(),
        vibrate = notificationGuard.shouldVibrate(),
        showBadge = true,
        soundUsage = AudioAttributes.USAGE_NOTIFICATION,
    )

    /** The channel contact requests are posted to, under the same settings. */
    private fun requestsChannel(): String = ensureChannelVariant(
        base = CHANNEL_REQUESTS,
        name = runBlocking { getString(Res.string.notif_channel_requests) },
        importance = NotificationManager.IMPORTANCE_DEFAULT,
        sound = notificationGuard.notificationSound(),
        vibrate = notificationGuard.shouldVibrate(),
        showBadge = true,
        soundUsage = AudioAttributes.USAGE_NOTIFICATION,
    )

    // ==================== Call Notifications ====================

    /**
     * The channel every call notification is posted to: one that vibrates, or during quiet
     * hours one that does not. Read per notification rather than cached, so a call arriving
     * either side of the quiet-hours boundary gets the right treatment.
     *
     * **Neither makes a sound.** The daemon rings, playing `Account.ringtonePath`, and the
     * channel only vibrates — the same split as jami-client-android, whose `incoming_call2`
     * channel is likewise `setSound(null, null)` with a vibration pattern. An earlier version
     * put the user's ringtone in the channel instead, which was the only thing ringing while
     * the daemon's ringtone path was broken; once that was fixed every call rang twice.
     *
     * Still routed through [ensureChannelVariant] rather than created once up front, and that
     * matters for the upgrade: a device that already has the sounded `jami_calls__sdef_v1`
     * gets a new id for the silent configuration, so the old one is deleted rather than
     * reused. Recreating a channel under an id it has held before brings its old sound back,
     * which is the whole reason this indirection exists.
     *
     * Quiet hours silence the daemon too — see `HardwareService.muteRingtoneIfSilenced()`.
     * Without that, a silent channel would leave a quiet-hours call ringing at full volume.
     */
    private fun callsChannel(): String {
        if (notificationGuard.shouldSilenceCallNotification()) return CHANNEL_CALLS_SILENT
        return ensureChannelVariant(
            base = CHANNEL_CALLS,
            name = runBlocking { getString(Res.string.notif_channel_incoming_calls) },
            importance = NotificationManager.IMPORTANCE_HIGH,
            // Silent on purpose. The *daemon* rings, playing Account.ringtonePath, exactly as
            // jami-client-android does (its incoming_call2 channel is setSound(null, null) too).
            // Carrying a sound here as well made every call ring twice: the daemon's tune
            // looping under the notification's blip.
            sound = NotificationSound.Silent,
            vibrate = true,
            vibrationPattern = CALL_VIBRATION_PATTERN,
            showBadge = true,
            soundUsage = AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
            bypassDnd = true,
        )
    }

    override fun showCallNotification(notifId: Int): Any? {
        // Check settings before showing
        if (!notificationGuard.shouldShowCallNotification()) {
            Log.d(TAG, "Call notifications disabled in settings")
            return null
        }

        currentCallNotificationId = notifId
        activeCallNotifications.add(notifId)

        // Prefer the real call notification when one has been built — it carries CallStyle,
        // the caller's name and avatar, and the Answer/Decline actions. The builder below is
        // only a placeholder for the window before the first call state arrives, since
        // startForeground() needs *some* notification immediately.
        lastCallNotification?.let {
            notifySafely(notifId, it)
            Log.d(TAG, "Showing call notification: $notifId (reusing the call notification)")
            return it
        }

        val builder = NotificationCompat.Builder(context, callsChannel())
            .setSmallIcon(smallIcon)
            .applyUserVisibility()
            .setContentTitle(runBlocking { getString(Res.string.notif_current_call) })
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setAutoCancel(false)

        // Apply sound/vibration settings
        applySoundAndVibration(builder)

        val notification = builder.build()
        notifySafely(notifId, notification)
        Log.d(TAG, "Showing call notification: $notifId")
        return notification
    }

    override fun cancelCallNotification() {
        // Cancel every notification ID that was ever shown for a call.
        // Two paths write to activeCallNotifications:
        //   1. handleCallNotification → conference.id.hashCode()
        //   2. showCallNotification (CallNotificationService) → NOTIF_CALL_BASE (1000)
        // currentCallNotificationId only holds the *last* one written, so cancelling
        // only that ID leaves the other notification visible.
        activeCallNotifications.forEach { notifId ->
            notificationManager.cancel(notifId)
            Log.d(TAG, "Cancelled call notification: $notifId")
        }
        activeCallNotifications.clear()
        currentCallNotificationId = null
        lastCallNotification = null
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
            tvCallScreensOpened.remove(conference.id)
            cancelCallNotification()
            return
        }

        // TV (doc/plan_tv.md, A1), as the reference's manageCallNotification: no call
        // notification and no call foreground service, the call screen itself instead. A TV
        // shows no heads-up with Answer/Decline, and a remote cannot reach the shade. Before
        // the notification setting on purpose: that setting hides notifications, not calls.
        // Incoming calls only, once per call: an outgoing call is placed from the app, which
        // already shows its screen, and the reference reopens on every update.
        if (isTv) {
            val ringingIn = conference.state == Call.CallStatus.RINGING &&
                conference.firstCall?.isIncoming == true
            if (ringingIn && tvCallScreensOpened.add(conference.id)) openCallScreen(conference)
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

        // One id for the call, shared with the foreground service, and that is load-bearing
        // rather than tidiness: from API 34 the platform only honours CallStyle on a
        // foreground service's *own* notification. Posted under its own id it was stripped
        // back to a plain notification with no Answer or Decline, while the service's stub
        // sat beside it — the two notifications users saw for one call.
        val notifId = NOTIF_CALL_BASE
        currentCallNotificationId = notifId
        activeCallNotifications.add(notifId)

        val state = conference.state
        val callId = conference.firstCall?.daemonId ?: conference.id
        val accountId = conference.accountId
        val isIncoming = conference.firstCall?.isIncoming ?: false
        val peerName = conference.notificationName()

        // Title carries the peer name; content text is the call type label.
        // Mirrors NotificationServiceImpl: notif_*_call_title (%s) + notif_*_call.
        val showNames = notificationGuard.shouldShowNames()
        val title = when {
            // Names hidden: the title falls back to the call-type label the content text
            // already carries, so the notification says a call is happening and not with whom.
            !showNames -> when {
                state == Call.CallStatus.RINGING && isIncoming ->
                    getString(Res.string.notif_incoming_call)
                state == Call.CallStatus.RINGING -> getString(Res.string.notif_outgoing_call)
                else -> getString(Res.string.notif_current_call)
            }
            state == Call.CallStatus.RINGING && isIncoming ->
                getString(Res.string.notif_incoming_call_title, peerName)
            state == Call.CallStatus.RINGING ->
                getString(Res.string.notif_outgoing_call_title, peerName)
            state == Call.CallStatus.CURRENT || state == Call.CallStatus.HOLD ->
                getString(Res.string.notif_current_call_title, peerName)
            else -> peerName
        }
        val text = when {
            state == Call.CallStatus.RINGING && isIncoming ->
                getString(Res.string.notif_incoming_call)
            state == Call.CallStatus.RINGING ->
                getString(Res.string.notif_outgoing_call)
            state == Call.CallStatus.CURRENT || state == Call.CallStatus.HOLD ->
                getString(Res.string.notif_current_call)
            else -> ""
        }

        val builder = NotificationCompat.Builder(context, callsChannel())
            .setSmallIcon(smallIcon)
            .applyUserVisibility()
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setAutoCancel(false)

        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0

        // Keep the foreground service alive for every active call state.
        try {
            val serviceIntent = Intent(context, Class.forName("net.jami.android.service.CallNotificationService"))
            androidx.core.content.ContextCompat.startForegroundService(context, serviceIntent)
        } catch (e: Exception) {
            Log.w(TAG, "Could not start CallNotificationService: ${e.message}")
        }

        val answerLabel  = getString(Res.string.action_call_accept)
        val declineLabel = getString(Res.string.action_call_decline)
        val hangUpLabel  = getString(Res.string.action_call_hangup)

        // The peer as a Person, for CallStyle. Falls back to the title when names are hidden,
        // so the privacy setting is not leaked by the style's own caller label.
        val callerUri = conference.firstCall?.peerUri
        val caller = if (showNames && callerUri != null) {
            callerPerson(accountId, callerUri, peerName)
        } else {
            Person.Builder().setName(title).build()
        }

        when {
            state == Call.CallStatus.RINGING && isIncoming -> {
                val fullScreenIntent = Intent(context, Class.forName("net.jami.android.MainActivity")).apply {
                    action = ACTION_VIEW_CALL
                    putExtra(KEY_CALL_ID, callId)
                    putExtra(KEY_ACCOUNT_ID, accountId)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                builder.setFullScreenIntent(
                    PendingIntent.getActivity(context, 100, fullScreenIntent, piFlags), true
                )
                // CallStyle, as jami-client-android uses. Without it the Answer and Decline
                // actions are ordinary notification actions, which Android hides until the
                // user expands the notification — so an incoming call offered no way to
                // answer it from the shade. CallStyle also gives the caller's name and
                // avatar their proper treatment and ranks the notification as a call.
                val declinePi = createCallActionPendingIntent(callId, accountId, ACTION_DECLINE, 102)
                val answerPi = createCallActionPendingIntent(callId, accountId, ACTION_ANSWER, 101)
                if (declinePi != null && answerPi != null) {
                    builder.setStyle(
                        NotificationCompat.CallStyle.forIncomingCall(caller, declinePi, answerPi)
                    )
                } else {
                    // No CallActionReceiver on the classpath (the shared module without the
                    // Android host). Keep the plain actions rather than a style with no way
                    // to act on it.
                    answerPi?.let { builder.addAction(smallIcon, answerLabel, it) }
                    declinePi?.let { builder.addAction(smallIcon, declineLabel, it) }
                }
            }

            state == Call.CallStatus.RINGING -> {
                val tapIntent = Intent(context, Class.forName("net.jami.android.MainActivity")).apply {
                    action = ACTION_VIEW_CALL
                    putExtra(KEY_CALL_ID, callId)
                    putExtra(KEY_ACCOUNT_ID, accountId)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                builder.setContentIntent(PendingIntent.getActivity(context, 104, tapIntent, piFlags))
                val hangUpPi = createCallActionPendingIntent(callId, accountId, ACTION_HANGUP, 103)
                if (hangUpPi != null) {
                    builder.setStyle(NotificationCompat.CallStyle.forOngoingCall(caller, hangUpPi))
                } else {
                    builder.addAction(smallIcon, hangUpLabel, null)
                }
            }

            state == Call.CallStatus.CURRENT || state == Call.CallStatus.HOLD -> {
                val tapIntent = Intent(context, Class.forName("net.jami.android.MainActivity")).apply {
                    action = ACTION_VIEW_CALL
                    putExtra(KEY_CALL_ID, callId)
                    putExtra(KEY_ACCOUNT_ID, accountId)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                builder.setContentIntent(PendingIntent.getActivity(context, 104, tapIntent, piFlags))
                val hangUpPi = createCallActionPendingIntent(callId, accountId, ACTION_HANGUP, 103)
                if (hangUpPi != null) {
                    builder.setStyle(NotificationCompat.CallStyle.forOngoingCall(caller, hangUpPi))
                } else {
                    builder.addAction(smallIcon, hangUpLabel, null)
                }
            }
        }

        // Apply sound/vibration settings
        applySoundAndVibration(builder)

        val built = builder.build()
        // Kept so CallNotificationService can start itself in the foreground with *this*
        // notification instead of its placeholder. Either order is possible — the service
        // may start before or after this runs — and whichever is second must not replace a
        // rich notification with a bare one.
        lastCallNotification = built
        notifySafely(notifId, built)
        Log.d(TAG, "Showing call notification for conference: ${conference.id} (id=$notifId)")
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
        val notifId = NOTIF_MISSED_CALL_BASE + call.getDaemonIdString().hashCode()
        val title = runBlocking { getString(Res.string.notif_missed_incoming_call) }
        val peerName = call.getBestName()

        val notification = NotificationCompat.Builder(context, callsChannel())
            .setSmallIcon(smallIcon)
            .applyUserVisibility()
            .setContentTitle(title)
            .setContentText(peerName)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setAutoCancel(true)
            .build()

        notifySafely(notifId, notification)
        Log.d(TAG, "Showing missed call notification: $notifId")
    }

    override fun showGroupCallNotification(conversation: Conversation, remove: Boolean) {
        val notifId = NOTIF_GROUP_CALL_BASE + conversation.uri.uri.hashCode()

        if (remove) {
            notificationManager.cancel(notifId)
            Log.d(TAG, "Removed group call notification: $notifId")
            return
        }

        val contentText = runBlocking { getString(Res.string.notif_inprogress_group_call) }

        // A group with no resolved members is named by its raw id (Conversation.title), and the
        // hidden-names setting must hold here as it does for every other call notification. In
        // either case the call-type label stands in: it says a group call is happening without
        // naming a group as a fingerprint. See RawIdNameTest.
        val name = conversation.getBestName()
        val title = when {
            !notificationGuard.shouldShowNames() -> contentText
            name.isBlank() || name.looksLikeARawId() -> contentText
            else -> name
        }

        // The point of this notification is to let somebody *join*, so it has to be actionable:
        // tapping opens the conversation, where the running-call banner is. Same intent shape the
        // message notification uses -- the data URI is what keeps two conversations' intents
        // apart, extras alone would not.
        val openIntent = Intent(Intent.ACTION_VIEW).apply {
            setClassName(context.packageName, "net.jami.android.MainActivity")
            data = android.net.Uri.parse("jami:${conversation.uri.rawRingId}")
            putExtra(AndroidConversationShortcuts.EXTRA_CONVERSATION_ID, conversation.uri.rawRingId)
            putExtra(AndroidConversationShortcuts.EXTRA_ACCOUNT_ID, conversation.accountId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPendingIntent = PendingIntent.getActivity(
            context, notifId, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, callsChannel())
            .setSmallIcon(smallIcon)
            .applyUserVisibility()
            .setContentTitle(title)
            .setContentText(contentText)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setContentIntent(openPendingIntent)
            .build()

        notifySafely(notifId, notification)
        Log.d(TAG, "Showing group call notification: $notifId")
    }

    // ==================== Text Notifications ====================

    override fun showTextNotification(conversation: Conversation) {
        // Check settings before showing
        if (!notificationGuard.shouldShowMessageNotification()) {
            Log.d(TAG, "Message notifications disabled in settings")
            return
        }

        val conversationKey = "${conversation.accountId}:${conversation.uri.uri}"
        val notifId = activeTextNotifications.getOrPut(conversationKey) {
            NOTIF_MESSAGE_BASE + conversationKey.hashCode()
        }

        val lastMessage = conversation.getLastMessage() ?: return
        val senderName = conversation.getBestName()
        val groupKey = "jami_messages_$conversationKey"

        val notificationActionReceiverClass = try {
            Class.forName("net.jami.android.service.NotificationActionReceiver")
        } catch (e: ClassNotFoundException) { null }

        // Create pending intents for actions
        val replyIntent = if (notificationActionReceiverClass != null) {
            Intent(context, notificationActionReceiverClass)
        } else {
            Intent(ACTION_REPLY_MESSAGE).also { it.setPackage(context.packageName) }
        }.apply {
            action = ACTION_REPLY_MESSAGE
            putExtra(KEY_ACCOUNT_ID, conversation.accountId)
            putExtra(KEY_CONVERSATION_ID, conversation.uri.rawRingId)
            putExtra(KEY_NOTIFICATION_ID, notifId)
            setPackage(context.packageName)
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            context, notifId, replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )

        val markReadIntent = if (notificationActionReceiverClass != null) {
            Intent(context, notificationActionReceiverClass)
        } else {
            Intent(ACTION_MARK_READ).also { it.setPackage(context.packageName) }
        }.apply {
            action = ACTION_MARK_READ
            putExtra(KEY_ACCOUNT_ID, conversation.accountId)
            putExtra(KEY_CONVERSATION_ID, conversation.uri.rawRingId)
            putExtra(KEY_NOTIFICATION_ID, notifId)
            setPackage(context.packageName)
        }
        val markReadPendingIntent = PendingIntent.getBroadcast(
            context, notifId + 1, markReadIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Add RemoteInput for quick reply
        val replyLabel    = runBlocking { getString(Res.string.notif_reply) }
        val markReadLabel = runBlocking { getString(Res.string.notif_mark_as_read) }

        val remoteInput = androidx.core.app.RemoteInput.Builder(KEY_REPLY_TEXT)
            .setLabel(replyLabel)
            .build()

        val replyAction = NotificationCompat.Action.Builder(
            smallIcon, replyLabel, replyPendingIntent
        ).addRemoteInput(remoteInput).build()

        val markReadAction = NotificationCompat.Action.Builder(
            smallIcon, markReadLabel, markReadPendingIntent
        ).build()

        // Tapping opens the conversation, through the intent the launcher shortcuts use. The
        // data URI keeps two conversations' intents apart; extras alone would not.
        val openIntent = Intent(Intent.ACTION_VIEW).apply {
            setClassName(context.packageName, "net.jami.android.MainActivity")
            data = android.net.Uri.parse("jami:${conversation.uri.rawRingId}")
            putExtra(AndroidConversationShortcuts.EXTRA_CONVERSATION_ID, conversation.uri.rawRingId)
            putExtra(AndroidConversationShortcuts.EXTRA_ACCOUNT_ID, conversation.accountId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPendingIntent = PendingIntent.getActivity(
            context, notifId, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Build the individual message notification
        val builder = NotificationCompat.Builder(context, messagesChannel())
            .setSmallIcon(smallIcon)
            .applyUserVisibility()
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openPendingIntent)
            .setGroup(groupKey) // Assign to conversation group
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN) // Children notifications can alert
            .addAction(replyAction)
            .addAction(markReadAction)

        if (notificationGuard.shouldShowNames()) {
            // The sender carries their avatar, so the shade shows the contact's picture
            // instead of the generic placeholder. Same resolution path as a call's caller.
            // In a group that is the member who wrote, not the group; a member without a name
            // falls back to the short id, as the group's name would misattribute the message.
            val sender = messageSender(conversation)
                ?.let {
                    val fallback = if (conversation.isGroup) it.uri.rawRingId.take(12) else senderName
                    callerPerson(conversation.accountId, it.uri, fallback)
                }
                ?: Person.Builder().setName(senderName).build()
            builder.setStyle(
                NotificationCompat.MessagingStyle(selfUser)
                    .setConversationTitle(senderName)
                    .setGroupConversation(conversation.isGroup)
                    .addMessage(
                        lastMessage,
                        System.currentTimeMillis(),
                        sender,
                    )
            )
        } else {
            // Names hidden: say that something arrived and nothing else. No MessagingStyle at
            // all — it exists to show who said what. The actions stay: quick reply reveals
            // nothing, and marking read without opening the app is exactly what a user who
            // hides names wants.
            builder.setContentTitle(runBlocking { getString(Res.string.notif_hidden_message_title) })
        }

        // Apply sound/vibration settings
        applySoundAndVibration(builder)

        notifySafely(notifId, builder.build())
        Log.d(TAG, "Showing individual text notification for conversation: $conversationKey")

        // Create and update the group summary notification
        val summaryNotificationId = NOTIF_MESSAGE_GROUP_SUMMARY_BASE + conversationKey.hashCode()
        val summaryBuilder = NotificationCompat.Builder(context, messagesChannel())
            .setSmallIcon(smallIcon)
            .applyUserVisibility()
            .setContentText(
                if (notificationGuard.shouldShowNames()) senderName
                else runBlocking { getString(Res.string.notif_hidden_message_title) }
            )
            .setContentIntent(openPendingIntent)
            .setGroup(groupKey)
            .setGroupSummary(true) // This is the group summary
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setOnlyAlertOnce(true) // Only alert for the first message in the group

        notifySafely(summaryNotificationId, summaryBuilder.build())
        Log.d(TAG, "Showing group summary notification for conversation: $conversationKey")
    }

    override fun cancelTextNotification(accountId: String, contact: Uri) {
        val conversationKey = "$accountId:${contact.uri}"
        activeTextNotifications.remove(conversationKey)?.let { notifId ->
            notificationManager.cancel(notifId)
            Log.d(TAG, "Cancelled text notification: $conversationKey")
        }
        // The conversation's group summary too, or it stays in the shade on its own.
        notificationManager.cancel(NOTIF_MESSAGE_GROUP_SUMMARY_BASE + conversationKey.hashCode())
    }

    override fun cancelAll() {
        notificationManager.cancelAll()
        activeCallNotifications.clear()
        activeTextNotifications.clear()
        activeTransferNotifications.clear()
        currentCallNotificationId = null
        Log.d(TAG, "Cancelled all notifications")
    }

    // ==================== Trust Request Notifications ====================

    /**
     * Mirrors the reference client: one pending request names the sender and offers Accept and
     * Decline inline, several collapse into a count, and an empty pending set cancels the
     * notification. Deduplication lives in [ConversationFacade], which only calls this when a
     * request has not been notified before.
     *
     * Not yet ported from the reference: the Block action and the sender's avatar as the large
     * icon (the avatar needs a bitmap decode off the main thread).
     */
    override fun showIncomingTrustRequestNotification(account: Account) {
        // Check settings before showing
        if (!notificationGuard.shouldShowRequestNotification()) {
            Log.d(TAG, "Contact request notifications disabled in settings")
            return
        }

        val notifId = NOTIF_TRUST_REQUEST_BASE + account.accountId.hashCode()
        val pending = account.getPending().toList()
        if (pending.isEmpty()) {
            notificationManager.cancel(notifId)
            Log.d(TAG, "No pending requests left; cancelled notification for ${account.accountId}")
            return
        }

        val builder = NotificationCompat.Builder(context, requestsChannel())
            .setSmallIcon(smallIcon)
            .applyUserVisibility()
            .setContentTitle(runBlocking { getString(Res.string.new_invitation_request_title) })
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)

        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val tapIntent = Intent(context, Class.forName("net.jami.android.MainActivity")).apply {
            putExtra(KEY_ACCOUNT_ID, account.accountId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        builder.setContentIntent(PendingIntent.getActivity(context, notifId, tapIntent, piFlags))

        val single = pending.singleOrNull()
        if (single != null) {
            val conversationId = single.uri.rawRingId
            builder.setContentText(
                if (notificationGuard.shouldShowNames())
                    single.title.ifEmpty { single.uri.rawRingId }
                else runBlocking { getString(Res.string.notif_hidden_request_title) }
            )
            createRequestActionPendingIntent(
                account.accountId, conversationId, ACTION_ACCEPT_REQUEST, notifId + 1
            )?.let {
                builder.addAction(smallIcon, runBlocking { getString(Res.string.accept) }, it)
            }
            createRequestActionPendingIntent(
                account.accountId, conversationId, ACTION_DECLINE_REQUEST, notifId + 2
            )?.let {
                builder.addAction(smallIcon, runBlocking { getString(Res.string.decline) }, it)
            }
        } else {
            builder.setContentText(
                runBlocking { getString(Res.string.invitation_message, pending.size) }
            )
        }

        // Apply sound/vibration settings
        applySoundAndVibration(builder)

        notifySafely(notifId, builder.build())
        Log.d(TAG, "Showing trust request notification for account: ${account.accountId}, ${pending.size} pending")
    }

    /**
     * Accept / decline for a single pending request, delivered to `NotificationActionReceiver`.
     * The notification id travels with it so the receiver can clear the notification once the
     * daemon has the answer.
     */
    private fun createRequestActionPendingIntent(
        accountId: String,
        conversationId: String,
        action: String,
        requestCode: Int
    ): PendingIntent? {
        val receiverClass = try {
            Class.forName("net.jami.android.service.NotificationActionReceiver")
        } catch (e: Exception) {
            null
        } ?: return null

        val intent = Intent(context, receiverClass).apply {
            this.action = action
            putExtra(KEY_ACCOUNT_ID, accountId)
            putExtra(KEY_CONVERSATION_ID, conversationId)
            putExtra(KEY_NOTIFICATION_ID, NOTIF_TRUST_REQUEST_BASE + accountId.hashCode())
            setPackage(context.packageName)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    override fun cancelTrustRequestNotification(accountId: String) {
        val notifId = NOTIF_TRUST_REQUEST_BASE + accountId.hashCode()
        notificationManager.cancel(notifId)
        Log.d(TAG, "Cancelled trust request notification for account: $accountId")
    }

    // ==================== File Transfer Notifications ====================

    override fun showFileTransferNotification(conversation: Conversation, info: DataTransfer) {
        val notifId = activeTransferNotifications.getOrPut(info.fileId ?: info.id.toString()) {
            NOTIF_FILE_TRANSFER_BASE + (info.fileId?.hashCode() ?: info.id.toInt())
        }

        val progress = if (info.totalSize > 0) {
            ((info.bytesProgress * 100) / info.totalSize).toInt()
        } else {
            0
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_FILE_TRANSFER)
            .setSmallIcon(smallIcon)
            .applyUserVisibility()
            .setContentTitle(info.displayName)
            .setContentText(runBlocking { getString(Res.string.notif_file_transfer_progress_bytes, info.bytesProgress, info.totalSize) })
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, progress, progress == 0)
            .setOngoing(info.transferStatus == Interaction.TransferStatus.TRANSFER_ONGOING)
            .setAutoCancel(true)
            .build()

        notifySafely(notifId, notification)
        Log.d(TAG, "Showing file transfer notification: ${info.fileId}, progress: $progress%")
    }

    override fun handleDataTransferNotification(
        transfer: DataTransfer,
        conversation: Conversation,
        remove: Boolean
    ) {
        // TV: no transfer progress notifications, as the reference (doc/plan_tv.md, A1).
        if (isTv) return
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
        activeTransferNotifications.remove(fileId)?.let { notifId ->
            notificationManager.cancel(notifId)
            Log.d(TAG, "Removed file transfer notification: $fileId")
        }
    }

    override fun getDataTransferNotification(notificationId: Int): Any? {
        // Return the notification if it exists
        return null // Would need to track notifications by ID
    }

    override fun cancelFileNotification(notificationId: Int) {
        notificationManager.cancel(notificationId)
        // Remove from tracking map
        activeTransferNotifications.entries.removeIf { it.value == notificationId }
        Log.d(TAG, "Cancelled file notification: $notificationId")
    }

    // ==================== Location Notifications ====================

    override fun showLocationNotification(
        account: Account,
        contact: Contact,
        conversation: Conversation
    ) {
        val notifId = NOTIF_LOCATION_BASE + contact.uri.uri.hashCode()

        val notification = NotificationCompat.Builder(context, messagesChannel())
            .setSmallIcon(smallIcon)
            .applyUserVisibility()
            .setContentTitle(runBlocking { getString(Res.string.notif_location_title, contact.displayName ?: contact.uri.uri) })
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()

        notifySafely(notifId, notification)
        Log.d(TAG, "Showing location notification for contact: ${contact.uri.uri}")
    }

    override fun cancelLocationNotification(account: Account, contact: Contact) {
        val notifId = NOTIF_LOCATION_BASE + contact.uri.uri.hashCode()
        notificationManager.cancel(notifId)
        Log.d(TAG, "Cancelled location notification for contact: ${contact.uri.uri}")
    }

    // ==================== Service Notification ====================

    override val serviceNotification: Any
        get() = createServiceNotification()

    private fun createServiceNotification(): Notification {
        return NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(smallIcon)
            .setContentText(runBlocking { getString(Res.string.notif_background_service) })
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()
    }

    override fun onConnectionUpdate(connected: Boolean) {
        val notification = NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(smallIcon)
            .setContentText(runBlocking { getString(Res.string.notif_background_service) })
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()

        notifySafely(NOTIF_SERVICE, notification)
        Log.d(TAG, "Connection status updated: connected=$connected")
    }

    // ==================== Push Notifications ====================

    override fun processPush() {
        Log.d(TAG, "Processing push notification")
        // Push notifications are typically processed by FirebaseMessagingService
        // This method can be used to trigger refresh or sync
    }

    override fun testPushNotification(accountId: String) {
        val notifId = NOTIF_TEST_PUSH

        val notification = NotificationCompat.Builder(context, messagesChannel())
            .setSmallIcon(smallIcon)
            .setContentTitle("Push Test")
            .setContentText("Push notification working for account: $accountId")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        notifySafely(notifId, notification)
        Log.d(TAG, "Test push notification shown for account: $accountId")
    }

    // ==================== Private Helpers ====================

    /**
     * Apply the user's lock-screen visibility choice (App settings → Notifications).
     *
     * The preference was stored and shown in the settings UI but never reached a notification:
     * every one of them was posted at the platform default, so "Hide content on the lock screen"
     * did nothing. Applied to the notifications that carry contact content — calls, messages,
     * requests, transfers, location — and not to the foreground-service ones, which carry none
     * and are pinned to [NotificationCompat.VISIBILITY_PRIVATE] already.
     *
     * [NotificationVisibility]'s own constants are not the platform's (SECRET is 2 here, -1
     * there), so the mapping is explicit.
     */
    private fun NotificationCompat.Builder.applyUserVisibility(): NotificationCompat.Builder =
        setVisibility(
            when (LocalPrefs.getInt(LocalPrefKeys.NOTIFICATION_VISIBILITY, NotificationVisibility.PRIVATE)) {
                NotificationVisibility.PUBLIC -> NotificationCompat.VISIBILITY_PUBLIC
                NotificationVisibility.SECRET -> NotificationCompat.VISIBILITY_SECRET
                else -> NotificationCompat.VISIBILITY_PRIVATE
            }
        )

    /**
     * Apply sound and vibration settings to notification builder.
     * Respects user preferences from NotificationSettings.
     */
    private fun applySoundAndVibration(builder: NotificationCompat.Builder) {
        // Quiet hours: the notification is posted to CHANNEL_CALLS_SILENT, and these
        // builder calls would be the one thing still able to make noise on pre-O devices,
        // where there are no channels at all.
        if (notificationGuard.shouldSilenceCallNotification()) {
            builder.setSilent(true)
            return
        }

        // From API 26 the channel owns both, and every call below is ignored — the settings
        // reach those devices through the channel id instead (ensureChannelVariant). This is
        // the pre-O path, where the builder is the only place the settings can be applied.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) return

        when (val sound = notificationGuard.notificationSound()) {
            // A null sound means *default* here too, so silence has to be explicit.
            NotificationSound.Silent -> builder.setSound(null)
            NotificationSound.Default -> Unit
            is NotificationSound.Custom -> builder.setSound(AndroidUri.parse(sound.uri))
        }

        builder.setVibrate(
            if (notificationGuard.shouldVibrate()) longArrayOf(0, 250, 250, 250)
            else longArrayOf(0)
        )

        // LED color is handled differently - it's set on notification directly, not builder
        // Android handles LED through notification channels for API 26+
    }

    /**
     * TV: brings the call screen up directly, with the same intent the full-screen
     * notification carries on a phone. Starting an activity from the background needs the
     * app to be allowed to; that has to be watched on a TV (doc/verification-queue.md).
     */
    private fun openCallScreen(conference: Conference) {
        try {
            val intent = Intent(context, Class.forName("net.jami.android.MainActivity")).apply {
                action = ACTION_VIEW_CALL
                putExtra(KEY_CALL_ID, conference.firstCall?.daemonId ?: conference.id)
                putExtra(KEY_ACCOUNT_ID, conference.accountId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.startActivity(intent)
            Log.d(TAG, "TV: opened the call screen for conference ${conference.id}")
        } catch (e: Exception) {
            Log.e(TAG, "TV: could not open the call screen: ${e.message}")
        }
    }

    private fun createCallActionPendingIntent(
        callId: String,
        accountId: String,
        action: String,
        requestCode: Int
    ): PendingIntent? {
        val receiverClass = try {
            Class.forName("net.jami.android.service.CallActionReceiver")
        } catch (e: Exception) {
            null
        } ?: return null

        val intent = Intent(context, receiverClass).apply {
            this.action = action
            putExtra(NotificationService.KEY_CALL_ID, callId)
            putExtra(NotificationService.KEY_ACCOUNT_ID, accountId)
            setPackage(context.packageName)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    companion object {
        private const val TAG = "AndroidNotificationService"

        // Notification channels
        // _v2 suffix forces channel recreation when importance level changed
        /**
         * Wait, buzz, pause — repeated by the platform while the call rings. Taken from
         * jami-client-android, where the incoming-call channel carries the same pattern; a
         * call should feel different from a message, which uses the default short buzz.
         */
        val CALL_VIBRATION_PATTERN = longArrayOf(0, 1000, 1000)
        const val CHANNEL_CALLS = "jami_calls"
        /** [CHANNEL_CALLS] without sound or vibration, for calls during quiet hours. */
        const val CHANNEL_CALLS_SILENT = "jami_calls_silent"
        const val CHANNEL_MESSAGES = "jami_messages_v2"   // was DEFAULT, now HIGH
        const val CHANNEL_FILE_TRANSFER = "jami_file_transfer"
        const val CHANNEL_SERVICE = "jami_service_v2"     // was MIN, now LOW
        const val CHANNEL_REQUESTS = "jami_requests"

        // Notification ID bases
        const val NOTIF_SERVICE = 1
        const val NOTIF_CALL_BASE = 1000
        const val NOTIF_MISSED_CALL_BASE = 2000
        const val NOTIF_GROUP_CALL_BASE = 3000
        const val NOTIF_MESSAGE_BASE = 4000
        const val NOTIF_MESSAGE_GROUP_SUMMARY_BASE = 4001
        const val NOTIF_TRUST_REQUEST_BASE = 5000
        const val NOTIF_FILE_TRANSFER_BASE = 6000
        const val NOTIF_LOCATION_BASE = 7000
        const val NOTIF_TEST_PUSH = 9999

        // Intent actions
        const val ACTION_ANSWER = "net.jami.action.ANSWER_CALL"
        const val ACTION_DECLINE = "net.jami.action.DECLINE_CALL"
        const val ACTION_HANGUP = "net.jami.action.HANGUP_CALL"
        const val ACTION_VIEW_CALL = "net.jami.action.VIEW_CALL"
        const val ACTION_REPLY_MESSAGE = "net.jami.action.REPLY_MESSAGE"
        const val ACTION_MARK_READ = "net.jami.action.MARK_READ"
        const val ACTION_ACCEPT_REQUEST = "net.jami.action.ACCEPT_REQUEST"
        const val ACTION_DECLINE_REQUEST = "net.jami.action.DECLINE_REQUEST"

        // Intent extras
        const val KEY_CALL_ID = NotificationService.KEY_CALL_ID
        const val KEY_ACCOUNT_ID = "accountId"
        const val KEY_CONVERSATION_ID = "conversationId"
        const val KEY_REPLY_TEXT = "reply_text"
        const val KEY_NOTIFICATION_ID = "notifId"
    }
}
