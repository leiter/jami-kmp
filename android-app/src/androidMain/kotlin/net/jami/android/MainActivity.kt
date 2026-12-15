package net.jami.android

import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.jami.android.service.CallActionReceiver
import net.jami.android.service.JamiDaemonService
import net.jami.services.AccountService
import net.jami.services.AndroidPictureInPictureManager
import net.jami.services.BiometricService
import net.jami.services.CallService
import net.jami.services.NotificationService
import net.jami.services.ScreenShareService
import net.jami.services.expect.HardwareService
import net.jami.ui.JamiApp
import net.jami.services.AndroidConversationShortcuts
import net.jami.ui.navigation.OpenConversationState
import net.jami.ui.platform.AppLanguage
import net.jami.ui.navigation.DeepLinkState
import net.jami.ui.navigation.ImportArchiveState
import net.jami.ui.navigation.ShareState
import net.jami.utils.Log
import org.koin.android.ext.android.inject
import java.io.File

// FragmentActivity (not just ComponentActivity) because BiometricPrompt only accepts a
// FragmentActivity or Fragment host; see BiometricService.android.kt's attachActivity().
class MainActivity : FragmentActivity() {

    private val accountService: AccountService by inject()
    private val callService: CallService by inject()
    private val hardwareService: HardwareService by inject()
    private val pipManager: AndroidPictureInPictureManager by inject()
    private val biometricService: BiometricService by inject()

    /**
     * Applies the user's chosen app language on API < 33, before anything reads a resource.
     *
     * From API 33 the platform has already applied the per-app locale by this point and
     * [AppLanguage.wrapContext] returns the context untouched.
     */
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pipManager.attachActivity(this)
        biometricService.attachActivity(this)
        setContent {
            JamiApp()
        }
        handleCallIntent(intent)
        handleShareIntent(intent)
        if (!handleArchiveIntent(intent)) handleDeepLinkIntent(intent)
        lifecycleScope.launch {
            hardwareService.screenShareRequest.collect {
                requestScreenSharePermission()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleCallIntent(intent)
        handleShareIntent(intent)
        if (!handleArchiveIntent(intent)) handleDeepLinkIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        pipManager.detachActivity()
        biometricService.detachActivity()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Enter PiP mode when user navigates away during an active call
        pipManager.enterPipMode()
    }

    // The two-argument form: the single-argument one is deprecated. The platform calls this
    // from API 26 on, which is also the first release with picture-in-picture at all.
    override fun onPictureInPictureModeChanged(
        isInPipMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPipMode, newConfig)
        pipManager.onPipModeChanged(isInPipMode)
    }

    override fun onStart() {
        super.onStart()
        // (Re)start the daemon service on every foregrounding, not only onCreate: in plain
        // (non-foreground) mode Android stops it shortly after the app is backgrounded. It shows
        // the persistent notification only while "Run in the background" is on.
        // No separate background-sync service is started on onStop anymore: it duplicated this
        // one's job and notification ("Jami Sync"), which jami-android-client doesn't do either.
        JamiDaemonService.start(this)
    }

    /**
     * The screen-capture consent result, through the Activity Result API —
     * `startActivityForResult`/`onActivityResult` are deprecated. Registered at construction, as
     * the contract requires, so it is in place before the activity reaches STARTED.
     */
    private val screenShareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            // The consent token is NOT redeemed here. From API 34 getMediaProjection()
            // requires a foreground service of type mediaProjection to be running
            // already, and startForegroundService() is asynchronous — so the service
            // takes the result and redeems it itself, after it is in the foreground.
            ScreenShareService.start(this, result.resultCode, data)
            Log.d(TAG, "Screen share permission granted, handed to ScreenShareService")
        } else {
            Log.w(TAG, "Screen share permission denied")
        }
    }

    /**
     * Routes incoming call intents to [CallService] and enables lock-screen display.
     * Mirrors CallActivity.handleNewIntent() from jami-android-client.
     *
     * Currently: accepts or views the call via CallService directly.
     * The navigation graph picks up the active call via CallService.currentCalls.
     */
    private fun handleCallIntent(intent: Intent?) {
        val callId = intent?.getStringExtra(NotificationService.KEY_CALL_ID) ?: return
        enableLockScreenDisplay()

        val accountId = intent.getStringExtra(NotificationService.KEY_ACCOUNT_ID)

        when (intent.action) {
            CallActionReceiver.ACTION_VIEW_CALL -> {
                Log.d(TAG, "VIEW_CALL: callId=$callId")
                callService.setPendingCallNavId(callId)
            }

            ACTION_ACCEPT_CALL -> {
                Log.d(TAG, "ACCEPT_CALL: callId=$callId")
                val call = callService.getCall(callId)
                val resolvedAccount = accountId ?: call?.account ?: return
                // Honour the offered video flag from the call's media list, matching the
                // in-app IncomingCallScreen behaviour (CallViewModel.initIncoming).
                val hasVideo = call?.mediaList?.any {
                    it.mediaType == net.jami.model.Media.MediaType.MEDIA_TYPE_VIDEO
                } ?: false
                callService.accept(resolvedAccount, callId, hasVideo = hasVideo)
                callService.setPendingCallNavId(callId)
            }
        }
    }

    /**
     * Handles ACTION_SEND / ACTION_SEND_MULTIPLE from the Android share sheet.
     * Copies content URIs to cache so the daemon can read them by file path,
     * stores the payload in [ShareState], then signals navigation to SharePickerScreen.
     */
    private fun handleShareIntent(intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return

        val mimeType = intent.type ?: "*/*"
        ShareState.mimeType = mimeType

        when {
            action == Intent.ACTION_SEND && mimeType == "text/plain" -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                ShareState.pendingText = text
            }
            action == Intent.ACTION_SEND -> {
                val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                val path = uri?.let { copyUriToCache(it, mimeType) } ?: return
                ShareState.pendingFilePaths = listOf(path)
            }
            action == Intent.ACTION_SEND_MULTIPLE -> {
                val uris: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                val paths = uris?.mapNotNull { copyUriToCache(it, mimeType) } ?: return
                if (paths.isEmpty()) return
                ShareState.pendingFilePaths = paths
            }
            else -> return
        }

        ShareState.signalSharePicker()
    }

    /**
     * Handles ACTION_VIEW / ACTION_DIAL for the ring:, jami:, sip:, tel: URI schemes
     * (see AndroidManifest.xml intent-filter). Mirrors jami-android-client's
     * HomeFragment.handleIntent(): pre-fills the search box with the bare identifier
     * rather than placing a call directly, since the target of an externally-supplied
     * link is not trusted enough to auto-dial.
     */
    private fun handleDeepLinkIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW && intent?.action != Intent.ACTION_DIAL) return
        // A launcher shortcut or message notification carries the conversation id as an extra. Unlike an external
        // link, it names a conversation the user is already in, so it opens the chat instead
        // of pre-filling the search box.
        val shortcutConversation =
            intent.getStringExtra(AndroidConversationShortcuts.EXTRA_CONVERSATION_ID)
        if (!shortcutConversation.isNullOrBlank()) {
            Log.d(TAG, "Shortcut or notification opened conversation $shortcutConversation")
            OpenConversationState.request(
                shortcutConversation,
                intent.getStringExtra(AndroidConversationShortcuts.EXTRA_ACCOUNT_ID),
            )
            return
        }
        val data = intent.data ?: return
        // Strip the URI scheme (e.g. "jami:1234abcd" -> "1234abcd", "ring://1234abcd" ->
        // "1234abcd", "sip:alice@example.com" -> "alice@example.com") down to the bare
        // identifier that NewConversationViewModel.search() expects.
        val query = data.schemeSpecificPart?.removePrefix("//")?.takeIf { it.isNotBlank() } ?: return
        Log.d(TAG, "Deep link received: scheme=${data.scheme} query=$query")
        DeepLinkState.request(query)
    }

    /**
     * An account archive opened from outside (a VIEW of a `.jac` content URI): copied into the
     * cache, then the import screen opens with it ([ImportArchiveState]). Mirrors the reference's
     * ImportArchiveReceiverActivity, which also checks the display name because the MIME type
     * (application/octet-stream) says nothing. Returns true when the intent was such a VIEW, so
     * the deep-link handler does not take the content URI for a contact to search.
     */
    private fun handleArchiveIntent(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_VIEW) return false
        val uri = intent.data ?: return false
        if (uri.scheme != "content" && uri.scheme != "file") return false
        lifecycleScope.launch(Dispatchers.IO) {
            val name = displayName(uri)
            if (name?.endsWith(".jac", ignoreCase = true) != true) {
                Log.w(TAG, "Not an account archive, ignored: $name")
                return@launch
            }
            try {
                val target = File(cacheDir, "import_${System.currentTimeMillis()}.jac")
                contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                } ?: return@launch
                ImportArchiveState.offer(target.absolutePath)
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the account archive: $e")
            }
        }
        return true
    }

    private fun displayName(uri: Uri): String? = runCatching {
        if (uri.scheme == "file") return@runCatching uri.lastPathSegment
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            val index = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && c.moveToFirst()) c.getString(index) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    private fun copyUriToCache(uri: Uri, mimeType: String): String? {
        return try {
            val ext = mimeType.substringAfter("/")
                .takeIf { it.isNotEmpty() && it != "*" && !it.contains("/") }
                ?.let { ".$it" } ?: ""
            val cacheFile = File(cacheDir, "share_${System.currentTimeMillis()}$ext")
            contentResolver.openInputStream(uri)?.use { input ->
                cacheFile.outputStream().use { output -> input.copyTo(output) }
            }
            cacheFile.absolutePath
        } catch (e: Exception) {
            Log.w(TAG, "Failed to copy share URI to cache: $e")
            null
        }
    }

    private fun enableLockScreenDisplay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun requestScreenSharePermission() {
        val mediaProjectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mediaProjectionManager != null) {
            screenShareLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
            Log.d(TAG, "Screen share permission request started")
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        const val ACTION_ACCEPT_CALL = "net.jami.action.ACCEPT_CALL"
        const val REQUEST_SCREEN_SHARE = 1001
    }
}
