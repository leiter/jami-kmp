package net.jami.services.expect

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioManager.OnAudioFocusChangeListener
import android.media.projection.MediaProjection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.view.Surface
import android.view.SurfaceHolder
import android.view.TextureView
import android.view.WindowManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import net.jami.model.Call
import net.jami.model.Call.CallStatus
import net.jami.model.Conference
import net.jami.model.VideoDevices
import net.jami.repository.SettingsRepository
import net.jami.services.NotificationGuard
import net.jami.services.CameraService
import net.jami.services.DaemonBridgeApi
import net.jami.services.isAndroidTv
import net.jami.ui.platform.LocalPrefKeys
import net.jami.ui.platform.LocalPrefs
import net.jami.utils.Log
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

actual class HardwareService(private val context: Context) : KoinComponent, OnAudioFocusChangeListener {

    private val _videoEvents = MutableSharedFlow<VideoEvent>(extraBufferCapacity = 1)
    private val _cameraEvents = MutableSharedFlow<VideoEvent>()
    private val _bluetoothEvents = MutableSharedFlow<BluetoothEvent>()
    private val _audioState = MutableStateFlow(AudioState(AudioOutput(AudioOutputType.INTERNAL)))
    private val _connectivityState = MutableStateFlow(true)
    private val _maxResolutions = MutableStateFlow<Pair<Int?, Int?>>(null to null)

    // Lazy: nothing touches the Context at construction (lets JVM unit tests build one).
    private val audioManager: AudioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    /**
     * The interface, not the JNI `DaemonBridge` class this used to ask for.
     *
     * Every other service already injects [DaemonBridgeApi]; this was the one place naming the
     * concrete class, and it is what kept [net.jami.services.HardwareServiceTest] off the
     * Android unit-test target — binding the real bridge in a JVM test means loading
     * libjami-core-jni.so. `platformModule` registers both types, so production resolves the
     * same object as before, while a test can bind `StubDaemonBridge` instead.
     */
    private val daemonBridge: DaemonBridgeApi by inject()
    private val cameraService: CameraService by inject()
    private val settingsRepository: SettingsRepository by inject()
    private val notificationGuard: NotificationGuard by inject()
    private var currentFocusRequest: AudioFocusRequest? = null
    private var mShouldSpeakerphone = false
    private val powerManager: PowerManager by lazy {
        context.getSystemService(Context.POWER_SERVICE) as PowerManager
    }
    /** Held while an audio-only call is current and the proximity setting is on. */
    private var proximityWakeLock: PowerManager.WakeLock? = null
    private val mHasSpeakerPhone: Boolean by lazy { hasSpeakerphone() }
    private var logging = false

    private var pendingScreenShareProjection: MediaProjection? = null
    private val _screenShareRequest = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val _screenShareReady = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    // Camera preview state
    private var mCameraPreviewSurface = WeakReference<TextureView>(null)
    private var mFullScreenPreviewSurface = WeakReference<TextureView>(null)
    private var mCameraPreviewCall = WeakReference<Conference>(null)
    private var mPreviewCamId: String? = null
    private val shouldCapture = mutableSetOf<String>()
    private val pendingStartCodec = mutableSetOf<String>()

    // Decode-side state: tracks native windows for sinks registered before decodingStarted
    private val videoWindows = mutableMapOf<String, Long>()
    // Dimensions reported by decodingStarted, needed when the surface arrives after the daemon event
    private val videoSizes = mutableMapOf<String, Pair<Int, Int>>()

    // Handler for posting camera operations to the camera thread
    private val uiHandler: Handler by lazy {
        Handler(context.mainLooper)
    }

    private fun buildFocusRequest(usage: Int, contentType: Int, gain: Int): AudioFocusRequest =
        AudioFocusRequest.Builder(gain)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(contentType)
                    .build()
            )
            .setOnAudioFocusChangeListener(this)
            .build()

    private val RINGTONE_REQUEST: AudioFocusRequest by lazy {
        buildFocusRequest(
            AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
            AudioAttributes.CONTENT_TYPE_SONIFICATION,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        )
    }

    private val CALL_REQUEST: AudioFocusRequest by lazy {
        buildFocusRequest(
            AudioAttributes.USAGE_VOICE_COMMUNICATION,
            AudioAttributes.CONTENT_TYPE_SPEECH,
            AudioManager.AUDIOFOCUS_GAIN
        )
    }

    private fun getFocus(request: AudioFocusRequest) {
        if (currentFocusRequest === request) return
        currentFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        currentFocusRequest = null
        if (audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            currentFocusRequest = request
        }
    }

    private fun hasSpeakerphone(): Boolean {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    // isSpeakerphoneOn is deprecated from API 31, where setCommunicationDevice replaces it; the
    // legacy branch has to stay for minSdk 24.
    @Suppress("DEPRECATION")
    private fun routeToSpeaker() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { audioManager.setCommunicationDevice(it) }
        } else {
            stopBluetoothSco()
            audioManager.isSpeakerphoneOn = true
        }
        publishAudioState()
    }

    /** Back to the system's own choice: a headset when one is attached, else the earpiece. */
    @Suppress("DEPRECATION")  // isSpeakerphoneOn: pre-31 fallback, see routeToSpeaker
    private fun resetAudio() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        } else {
            audioManager.isSpeakerphoneOn = false
        }
        publishAudioState()
    }

    @Suppress("DEPRECATION")
    private fun stopBluetoothSco() {
        if (audioManager.isBluetoothScoOn) {
            audioManager.isBluetoothScoOn = false
            audioManager.stopBluetoothSco()
        }
    }

    private fun outputType(device: AudioDeviceInfo): AudioOutputType? = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioOutputType.INTERNAL
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioOutputType.SPEAKERS
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET -> AudioOutputType.WIRED
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET -> AudioOutputType.BLUETOOTH
        else -> null
    }

    /** Built-in routes keep the app's own labels; a headset is shown by its product name. */
    private fun toOutput(device: AudioDeviceInfo): AudioOutput? {
        val type = outputType(device) ?: return null
        val external = type == AudioOutputType.WIRED || type == AudioOutputType.BLUETOOTH
        return AudioOutput(
            type,
            outputName = if (external) device.productName?.toString() else null,
            outputId = device.id.toString(),
        )
    }

    /**
     * Publishes the route the call is really on and the ones it could move to, so the call
     * screen can offer a headset. It used to publish only "speaker" or "internal", with no
     * list at all.
     */
    @Suppress("DEPRECATION")
    private fun publishAudioState() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val available = audioManager.availableCommunicationDevices.mapNotNull(::toOutput)
                    .distinctBy { it.outputId }
                val current = audioManager.communicationDevice?.let(::toOutput)
                    ?: available.firstOrNull { it.type == AudioOutputType.INTERNAL }
                    ?: AudioOutput(AudioOutputType.INTERNAL)
                _audioState.value = AudioState(current, available)
            } else {
                // Before API 31 there is no way to pick one headset among several: one entry per type.
                val available = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .mapNotNull(::toOutput).distinctBy { it.type }
                val currentType = when {
                    audioManager.isBluetoothScoOn -> AudioOutputType.BLUETOOTH
                    audioManager.isSpeakerphoneOn -> AudioOutputType.SPEAKERS
                    audioManager.isWiredHeadsetOn -> AudioOutputType.WIRED
                    else -> AudioOutputType.INTERNAL
                }
                val current = available.firstOrNull { it.type == currentType } ?: AudioOutput(currentType)
                _audioState.value = AudioState(current, available)
            }
        } catch (e: Exception) {
            Log.e(TAG, "publishAudioState failed", e)
        }
    }

    private var routeCallbacksRegistered = false

    /** Republishes when a headset comes or goes, or the system moves the call itself. */
    private fun registerRouteCallbacks() {
        if (routeCallbacksRegistered) return
        routeCallbacksRegistered = true
        audioManager.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = publishAudioState()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = publishAudioState()
        }, uiHandler)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.addOnCommunicationDeviceChangedListener(context.mainExecutor) { publishAudioState() }
        }
    }

    /**
     * A wired headset or headphones plugged in, through the device list — the same two device
     * types AudioManager.isWiredHeadsetOn reports, which is deprecated.
     */
    private fun isWiredHeadsetConnected(): Boolean =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        }

    private fun setAudioRouting(requestSpeakerOn: Boolean) {
        if (mHasSpeakerPhone && requestSpeakerOn && !isWiredHeadsetConnected()) {
            routeToSpeaker()
        } else {
            resetAudio()
        }
    }

    /**
     * Mutes the daemon's ringtone when the device or the user's settings say the call must
     * arrive quietly.
     *
     * Quiet hours are checked here, not only on the notification, because the daemon is what
     * actually rings: the incoming-call channel is deliberately silent (see
     * `AndroidNotificationService.callsChannel`), so a quiet-hours call would otherwise ring
     * at full volume with only its *notification* silenced — the opposite of the setting. It
     * is deliberately a mute and not a suppression: the call is still shown and answerable,
     * which is the behaviour [net.jami.services.NotificationGuard] documents.
     */
    private fun muteRingtoneIfSilenced() {
        val ringerSilent = audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL
        val quietHours = notificationGuard.shouldSilenceCallNotification()
        val shouldMute = ringerSilent || quietHours
        Log.d(
            TAG,
            "muteRingtoneIfSilenced: ringerMode=${audioManager.ringerMode} " +
                "quietHours=$quietHours mute=$shouldMute"
        )
        daemonBridge.muteRingtone(shouldMute)
    }

    actual val videoEvents: Flow<VideoEvent> = _videoEvents.asSharedFlow()
    actual val cameraEvents: Flow<VideoEvent> = _cameraEvents.asSharedFlow()
    actual val bluetoothEvents: Flow<BluetoothEvent> = _bluetoothEvents.asSharedFlow()
    actual val audioState: StateFlow<AudioState> = _audioState.asStateFlow()
    actual val connectivityState: Flow<Boolean> = _connectivityState.asStateFlow()

    /**
     * Metered check for the auto-download settings. `NET_CAPABILITY_NOT_METERED` is the right
     * signal rather than `TRANSPORT_CELLULAR`: it also catches a Wi-Fi link the user has marked
     * metered, and a phone hotspot, which is what the "mobile data" toggle is really about.
     */
    actual fun isMeteredNetwork(): Boolean {
        val cm = connectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    actual fun getAudioState(conf: Conference): Flow<AudioState> = audioState

    @Synchronized
    actual fun updateAudioState(conference: Conference?, call: Call, incomingCall: Boolean, isOngoingVideo: Boolean) {
        Log.d(TAG, "updateAudioState: status=${call.callStatus} incoming=$incomingCall video=$isOngoingVideo")
        try {
            val state = call.callStatus
            val callEnded = state == CallStatus.HUNGUP || state == CallStatus.FAILURE || state == CallStatus.OVER
            when {
                callEnded -> closeAudioState()
                state == CallStatus.RINGING -> {
                    getFocus(RINGTONE_REQUEST)
                    if (incomingCall) {
                        audioManager.mode = AudioManager.MODE_RINGTONE
                        muteRingtoneIfSilenced()
                        setAudioRouting(true)
                    } else {
                        setAudioRouting(isOngoingVideo)
                    }
                }
                state == CallStatus.CURRENT -> {
                    registerRouteCallbacks()
                    daemonBridge.muteRingtone(true)
                    getFocus(CALL_REQUEST)
                    audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                    mShouldSpeakerphone = isOngoingVideo || isSpeakerphoneOn()
                    setAudioRouting(mShouldSpeakerphone)
                    updateProximityLock(isAudioOnly = !isOngoingVideo && !mShouldSpeakerphone)
                }
                state == CallStatus.HOLD || state == CallStatus.INACTIVE -> { /* no-op */ }
                else -> {}
            }
        } catch (e: Exception) {
            Log.e(TAG, "updateAudioState error", e)
        }
    }

    actual fun closeAudioState() {
        daemonBridge.muteRingtone(true)
        abandonAudioFocus()
        updateProximityLock(isAudioOnly = false)
    }

    /**
     * Blank the screen while the phone is held to the ear, as the reference client does
     * (`CallFragment.handleCallWakelock`) — but only when the user has left the proximity
     * setting on. `CallSettings.proximityEnabled` existed and was persisted; nothing ever read
     * it, so the screen stayed lit against the user's cheek for the whole call.
     *
     * Acquired only for an audio-only call that is not on speaker: with video or speakerphone
     * the user is looking at the screen or holding the phone away, and blanking it would be
     * wrong. Reference-counting is off so a second acquire cannot leave the lock held.
     */
    @Synchronized
    private fun updateProximityLock(isAudioOnly: Boolean) {
        // isAudioOnly already carries the speaker check at both call sites; the policy takes
        // it separately so the two platforms cannot drift apart on the rule itself.
        val wanted = net.jami.services.ProximityPolicy.shouldBlankScreen(
            isAudioOnly = isAudioOnly,
            onSpeaker = false,
            settingEnabled = settingsRepository.callSettings.value.proximityEnabled,
        )
        try {
            if (!wanted) {
                proximityWakeLock?.let {
                    if (it.isHeld) {
                        it.release()
                        Log.d(TAG, "updateProximityLock: released")
                    }
                }
                proximityWakeLock = null
                return
            }
            if (!powerManager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                Log.d(TAG, "updateProximityLock: no proximity wake lock on this device")
                return
            }
            @Suppress("DEPRECATION")  // ACQUIRE_CAUSES_WAKEUP: no replacement for a proximity lock
            val lock = proximityWakeLock ?: powerManager.newWakeLock(
                PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                PROXIMITY_LOCK_TAG,
            ).also {
                it.setReferenceCounted(false)
                proximityWakeLock = it
            }
            if (!lock.isHeld) {
                lock.acquire(PROXIMITY_LOCK_TIMEOUT_MS)
                // Logged because the acquire is otherwise invisible: only the failure paths
                // said anything, so a working proximity blank and a silently skipped one
                // looked identical in a bug report.
                Log.d(TAG, "updateProximityLock: acquired (screen blanks near the ear)")
            }
        } catch (e: Exception) {
            Log.e(TAG, "updateProximityLock failed", e)
        }
    }

    @Suppress("DEPRECATION")  // isSpeakerphoneOn: pre-31 fallback, see routeToSpeaker
    actual fun isSpeakerphoneOn(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        else audioManager.isSpeakerphoneOn

    @Synchronized
    actual fun toggleSpeakerphone(conf: Conference, enabled: Boolean) {
        Log.d(TAG, "toggleSpeakerphone: $enabled")
        // Through the bridge, which wraps exactly this JamiService pair. Calling the SWIG class
        // here reached the JNI directly, so the method could not run without libjami-core-jni.so
        // loaded — the last thing keeping HardwareServiceTest off the Android unit-test target.
        daemonBridge.restartAudioLayer()
        mShouldSpeakerphone = enabled
        if (mHasSpeakerPhone && enabled) routeToSpeaker() else resetAudio()
        // On speaker the phone is away from the ear: give the screen back (and take it again
        // when the user switches back to the earpiece).
        updateProximityLock(
            isAudioOnly = !enabled && conf.participants.none { it.hasActiveVideo() },
        )
    }

    /**
     * Routes the call to [output]. jami-client-android does this through the Telecom
     * connection's call endpoints; this client routes through [AudioManager], which is what
     * the speaker toggle already uses (verified on a device, see doc/TODO.md).
     */
    @Synchronized
    @Suppress("DEPRECATION")
    actual fun selectAudioOutput(conf: Conference, output: AudioOutput) {
        Log.d(TAG, "selectAudioOutput: ${output.type} ${output.outputName.orEmpty()}")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = audioManager.availableCommunicationDevices
                val device = devices.firstOrNull { it.id.toString() == output.outputId }
                    ?: devices.firstOrNull { outputType(it) == output.type }
                if (device != null) audioManager.setCommunicationDevice(device)
                else Log.w(TAG, "selectAudioOutput: ${output.type} is no longer available")
            } else {
                when (output.type) {
                    AudioOutputType.SPEAKERS -> {
                        stopBluetoothSco()
                        audioManager.isSpeakerphoneOn = true
                    }
                    AudioOutputType.BLUETOOTH -> {
                        audioManager.isSpeakerphoneOn = false
                        audioManager.startBluetoothSco()
                        audioManager.isBluetoothScoOn = true
                    }
                    else -> {
                        stopBluetoothSco()
                        audioManager.isSpeakerphoneOn = false
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "selectAudioOutput failed", e)
        }
        mShouldSpeakerphone = output.type == AudioOutputType.SPEAKERS
        publishAudioState()
        // Only the earpiece is held to the ear.
        updateProximityLock(
            isAudioOnly = output.type == AudioOutputType.INTERNAL && conf.participants.none { it.hasActiveVideo() },
        )
    }

    @Synchronized
    @Suppress("DEPRECATION")  // isSpeakerphoneOn: pre-31 fallback, see routeToSpeaker
    actual fun abandonAudioFocus() {
        currentFocusRequest?.let {
            audioManager.abandonAudioFocusRequest(it)
            currentFocusRequest = null
        }
        if (audioManager.isSpeakerphoneOn) audioManager.isSpeakerphoneOn = false
        stopBluetoothSco()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audioManager.clearCommunicationDevice()
        audioManager.mode = AudioManager.MODE_NORMAL
        _audioState.value = AudioState(AudioOutput(AudioOutputType.INTERNAL))
    }

    /**
     * Whether any microphone is there (doc/plan_tv.md, A1): a TV usually has none built in, but
     * may have a USB webcam or a headset. The reference tries a test recording when the
     * feature flag is missing; the input device list answers the same question without the
     * RECORD_AUDIO permission and without touching the audio stack. TV tuner, HDMI and line
     * inputs are audio inputs too, but not microphones, hence the explicit list of types.
     */
    actual fun hasMicrophone(): Boolean {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.type in MICROPHONE_TYPES }
    }

    actual fun shouldPlaySpeaker(): Boolean = mShouldSpeakerphone

    override fun onAudioFocusChange(focusChange: Int) {
        Log.d(TAG, "onAudioFocusChange: $focusChange")
    }

    actual suspend fun initVideo() {
        cameraService.init()
    }

    actual val isVideoAvailable: Boolean get() = cameraService.getCameraCount() > 0

    actual fun decodingStarted(id: String, shmPath: String, width: Int, height: Int, isMixer: Boolean) {
        Log.i(TAG, "decodingStarted() $id ${width}x$height")
        videoSizes[id] = width to height
        val window = videoWindows[id]
        if (window != null && window != 0L) {
            daemonBridge.setNativeWindowGeometry(window, width, height)
        }
        _videoEvents.tryEmit(VideoEvent(sinkId = id, started = true, width = width, height = height))
    }

    actual fun decodingStopped(id: String, shmPath: String, isMixer: Boolean) {
        Log.i(TAG, "decodingStopped() $id")
        videoSizes.remove(id)
        _videoEvents.tryEmit(VideoEvent(sinkId = id))
    }

    actual fun hasInput(id: String): Boolean = false

    actual fun getCameraInfo(camId: String, formats: MutableList<Int>, sizes: MutableList<Int>, rates: MutableList<Int>) {
        Log.d(TAG, "getCameraInfo: $camId")
        // The resolution setting, as the reference's HardwareServiceImpl.getCameraInfo. It used
        // to be ignored (always 720×480). The daemon asks when a camera is registered, so a
        // change applies from the next registration (app start), not to a running call.
        val resolution = LocalPrefs.getInt(
            LocalPrefKeys.VIDEO_RESOLUTION,
            LocalPrefKeys.videoResolutionDefault(isAndroidTv(context)),
        )
        cameraService.getCameraInfo(camId, formats, sizes, rates, CameraService.sizeForResolution(resolution))
    }

    actual fun setParameters(camId: String, format: Int, width: Int, height: Int, rate: Int) {
        Log.d(TAG, "setParameters: $camId $format ${width}x$height @$rate")
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        val rotation = wm.defaultDisplay.rotation
        cameraService.setParameters(camId, format, width, height, rate, rotation)
    }

    actual fun startCameraPreview(videoPreview: Boolean) {
        val surface = (if (videoPreview) mFullScreenPreviewSurface else mCameraPreviewSurface).get()
        if (surface == null || !surface.isAvailable || surface.surfaceTexture == null) {
            Log.e(TAG, "startCameraPreview: surface not ready")
            return
        }
        val camId = cameraService.switchInput(true) ?: return
        mPreviewCamId = camId
        val params = cameraService.getParams(camId) ?: return
        openCameraPreview(params, surface, codecStart = false, videoPreview = videoPreview)
    }

    actual fun cameraCleanup() {
        val camId = mPreviewCamId ?: return
        val params = cameraService.getParams(camId) ?: return
        if (params.camera == null && params.cameraSession == null) return
        pendingStartCodec.remove(camId)
        cameraService.closeCamera(camId)
    }

    private fun openCameraPreview(
        videoParams: net.jami.services.AndroidVideoParams,
        previewSurface: TextureView?,
        codecStart: Boolean,
        videoPreview: Boolean,
        onOpened: (() -> Unit)? = null
    ) {
        videoParams.isCapturing = true
        val safeSurface = previewSurface ?: return
        // Conferences and extension-provided media are always software-encoded by the daemon
        // (matches jami-android's HardwareServiceImpl.startCapture/startCameraPreview), on top
        // of the user's own hardware-acceleration preference.
        val conf = mCameraPreviewCall.get()
        val hwAccel = settingsRepository.callSettings.value.hardwareAcceleration &&
            (conf == null || !conf.isConference)
        uiHandler.post {
            cameraService.openCamera(
                videoParams,
                safeSurface,
                object : CameraService.CameraListener {
                    override fun onOpened() {
                        onOpened?.invoke()
                    }
                    override fun onError() {
                        pendingStartCodec.remove(videoParams.id)
                        stopCapture(videoParams.id)
                    }
                },
                hwAccel = hwAccel,
                resolution = 0,
                bitrate = 0,
                codecStart = codecStart,
                videoPreview = videoPreview
            )
        }
        _cameraEvents.tryEmit(VideoEvent(
            sinkId = videoParams.id,
            started = true,
            width = videoParams.size.width,
            height = videoParams.size.height
        ))
    }

    actual val screenShareRequest: SharedFlow<Unit> = _screenShareRequest.asSharedFlow()
    actual val screenShareReady: SharedFlow<Unit> = _screenShareReady.asSharedFlow()

    actual fun requestScreenSharePermission() {
        _screenShareRequest.tryEmit(Unit)
    }

    actual fun startCapture(camId: String?) {
        val rawId = camId?.substringAfter("camera://", missingDelimiterValue = camId ?: "")
        val cam = rawId?.takeIf { it.isNotEmpty() } ?: cameraService.switchInput(true) ?: return
        Log.d(TAG, "startCapture: $cam (original: $camId)")

        if (cam == VideoDevices.SCREEN_SHARING) {
            val projection = pendingScreenShareProjection ?: run {
                Log.w(TAG, "startCapture(SCREEN_SHARING): no pending projection")
                return
            }
            pendingScreenShareProjection = null
            val params = cameraService.getParams(cam) ?: run {
                Log.w(TAG, "startCapture(SCREEN_SHARING): no params for $cam")
                return
            }
            val surface = mCameraPreviewSurface.get() ?: run {
                Log.w(TAG, "startCapture(SCREEN_SHARING): no preview surface registered")
                projection.stop()
                return
            }
            if (!cameraService.startScreenSharing(params, projection, surface, context.resources.displayMetrics)) {
                projection.stop()
            }
            return
        }

        // Regular camera
        shouldCapture.add(cam)
        val videoParams = cameraService.getParams(cam) ?: return
        val surface = mCameraPreviewSurface.get()
        if (surface == null) {
            Log.w(TAG, "startCapture $cam: no preview surface yet, will retry when surface registers")
            _cameraEvents.tryEmit(VideoEvent(sinkId = cam, started = true))
            return
        }

        if (cam != mPreviewCamId || !videoParams.isCapturing) {
            mPreviewCamId = cam
            openCameraPreview(videoParams, surface, codecStart = true, videoPreview = false)
        } else {
            val sessionReady = videoParams.camera != null && videoParams.cameraSession != null
            if (sessionReady) {
                cameraService.startCodec(videoParams)
            } else {
                pendingStartCodec.add(cam)
            }
        }
    }

    actual fun stopCapture(camId: String) {
        Log.d(TAG, "stopCapture: $camId")
        val cam = camId.substringAfter("camera://", missingDelimiterValue = camId)
        shouldCapture.remove(cam)
        cameraService.closeCamera(cam)
        _cameraEvents.tryEmit(VideoEvent(sinkId = cam))
    }

    actual fun requestKeyFrame(camId: String) {
        cameraService.requestKeyFrame(camId)
    }

    actual fun setBitrate(camId: String, bitrate: Int) {
        cameraService.setBitrate(camId, bitrate)
    }

    actual fun addVideoSurface(id: String, holder: Any) {
        val surface: android.view.Surface? = when (holder) {
            is SurfaceHolder -> holder.surface
            is android.view.Surface -> holder
            else -> null
        }
        if (surface == null) {
            Log.e(TAG, "addVideoSurface: unsupported holder type ${holder::class.simpleName} for id=$id")
            return
        }
        val window = daemonBridge.acquireNativeWindow(surface)
        Log.i(TAG, "addVideoSurface id=$id window=$window storedSize=${videoSizes[id]}")
        if (window == 0L) {
            Log.e(TAG, "addVideoSurface: acquireNativeWindow returned 0 for id=$id")
            return
        }
        videoWindows[id] = window
        // Apply geometry before registering so the daemon knows output dimensions.
        // decodingStarted normally fires before the surface is ready; if it already did,
        // the stored size is available here.
        videoSizes[id]?.let { (w, h) -> daemonBridge.setNativeWindowGeometry(window, w, h) }
        daemonBridge.registerVideoCallback(id, window)
    }

    actual fun updateVideoSurfaceId(currentId: String, newId: String) {
        videoWindows.remove(currentId)?.let { window -> videoWindows[newId] = window }
    }

    actual fun removeVideoSurface(id: String) {
        videoSizes.remove(id)
        videoWindows.remove(id)?.let { window ->
            if (window != 0L) {
                daemonBridge.unregisterVideoCallback(id, window)
                daemonBridge.releaseNativeWindow(window)
            }
        }
    }

    actual fun addPreviewVideoSurface(holder: Any, conference: Conference?) {
        if (holder !is TextureView) return
        if (mCameraPreviewSurface.get() === holder) return
        Log.d(TAG, "addPreviewVideoSurface")
        mCameraPreviewSurface = WeakReference(holder)
        mCameraPreviewCall = WeakReference(conference)
        for (cam in shouldCapture.toList()) {
            uiHandler.post { startCapture(cam) }
        }
    }

    actual fun removePreviewVideoSurface() {
        mCameraPreviewSurface.clear()
    }

    actual fun addFullScreenPreviewSurface(holder: Any) {
        if (holder !is TextureView) return
        if (mFullScreenPreviewSurface.get() === holder) return
        mFullScreenPreviewSurface = WeakReference(holder)
    }

    actual fun removeFullScreenPreviewSurface() {
        mFullScreenPreviewSurface.clear()
    }

    actual fun updatePreviewVideoSurface(conference: Conference) {
        val old = mCameraPreviewCall.get()
        mCameraPreviewCall = WeakReference(conference)
        if (old !== conference) {
            for (camId in shouldCapture.toList()) {
                cameraService.closeCamera(camId)
                startCapture(camId)
            }
        }
    }

    actual fun changeCamera(setDefaultCamera: Boolean): String? {
        val newCamId = cameraService.switchInput(setDefaultCamera) ?: return null
        mPreviewCamId = newCamId
        for (cam in shouldCapture.toList()) {
            cameraService.closeCamera(cam)
            startCapture(newCamId)
        }
        return newCamId
    }

    actual fun setPreviewSettings() {}

    actual fun hasCamera(): Boolean = cameraService.hasCamera()

    actual fun cameraCount(): Int = cameraService.getCameraCount()

    actual val maxResolutions: Flow<Pair<Int?, Int?>> = _maxResolutions.asStateFlow()

    actual val isPreviewFromFrontCamera: Boolean get() = cameraService.isPreviewFromFrontCamera

    actual fun unregisterCameraDetectionCallback() {
        cameraService.unregisterCameraDetectionCallback()
    }

    actual fun connectSink(id: String, windowId: Long): Flow<Pair<Int, Int>> = MutableStateFlow(0 to 0)

    actual suspend fun getSinkSize(id: String): Pair<Int, Int> = 0 to 0

    actual fun setDeviceOrientation(rotation: Int) {
        cameraService.setOrientation(rotation)
    }

    actual fun startVideo(inputId: String, surface: Any, width: Int, height: Int): Long {
        Log.i(TAG, "startVideo $inputId ${width}x$height")
        val window = daemonBridge.acquireNativeWindow(surface)
        if (window != 0L) {
            daemonBridge.setNativeWindowGeometry(window, width, height)
            daemonBridge.registerVideoCallback(inputId, window)
        }
        return window
    }

    actual fun stopVideo(inputId: String, inputWindow: Long) {
        Log.i(TAG, "stopVideo $inputId $inputWindow")
        if (inputWindow != 0L) {
            daemonBridge.unregisterVideoCallback(inputId, inputWindow)
            daemonBridge.releaseNativeWindow(inputWindow)
        }
    }

    actual fun switchInput(accountId: String, callId: String, uri: String) {
        Log.d(TAG, "switchInput: $accountId $callId $uri")
        daemonBridge.switchVideoInput(accountId, callId, uri)
    }

    actual fun setPreviewSettings(cameraMaps: Map<String, Map<String, String>>) {}

    actual fun startMediaHandler(mediaHandlerId: String?) {}
    actual fun stopMediaHandler() {}

    actual fun setPendingScreenShareProjection(screenCaptureSession: Any?) {
        // `as?`, not `as`: the shared signature is `Any?` because no other platform has a
        // MediaProjection, so a hard cast turned a wrong-typed argument into a crash inside the
        // service rather than a rejected call. Real callers pass the projection Android handed
        // them; anything else is logged and treated as "no projection".
        if (screenCaptureSession != null && screenCaptureSession !is MediaProjection) {
            Log.w(TAG, "setPendingScreenShareProjection: not a MediaProjection, ignoring")
        }
        pendingScreenShareProjection = screenCaptureSession as? MediaProjection
        Log.d(TAG, "setPendingScreenShareProjection: ${if (pendingScreenShareProjection != null) "set" else "cleared"}")
        if (pendingScreenShareProjection != null) {
            _screenShareReady.tryEmit(Unit)
        }
    }

    /**
     * True while a granted projection is waiting for [startCapture] to pick it up. Android-only,
     * read by [net.jami.services.ScreenShareService] to tell a share that never started from one
     * that is running, since only the former should take its foreground service down.
     */
    fun isScreenShareProjectionPending(): Boolean = pendingScreenShareProjection != null

    // ==================== Network connectivity ====================

    // Serialises the JNI connectivityChanged() call off the main thread, mirroring the
    // reference client's dedicated daemon executor (libjamiclient HardwareService.kt:122).
    private val connectivityExecutor = Executors.newSingleThreadExecutor()

    private val connectivityManager: ConnectivityManager? by lazy {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    /**
     * Tracks the **default** network, mirroring the reference's `DaemonNetworkMonitor.monitor`.
     *
     * The callback is registered with `registerDefaultNetworkCallback`, so every event concerns
     * the default network — but `onLost` can arrive for a network that has already been replaced,
     * and the one that matters is the one we last saw as default.
     *
     * This deliberately does **not** re-query `connectivityManager.activeNetwork` on loss, which
     * is what it used to do. `activeNetwork` is not cleared synchronously with `onLost`, and it
     * also reports a network that is neither the default nor necessarily carrying internet — so
     * turning Wi-Fi off on a device with an idle SIM logged `onLost … (stillConnected=true)` and
     * reported the device as *online* (Pixel 7a, 2026-11-20). Killing every transport at once
     * (airplane mode) happened to clear it in time, which is why this looked like it worked.
     * The callback is the authority: losing the default network means offline until an
     * `onAvailable` says otherwise.
     */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        private var defaultNetwork: Network? = null

        override fun onAvailable(network: Network) {
            Log.i(TAG, "Network onAvailable: $network")
            defaultNetwork = network
            connectivityChanged(true)
        }

        override fun onLost(network: Network) {
            // An event for a network we no longer consider default says nothing about reachability.
            if (network != defaultNetwork) {
                Log.i(TAG, "Network onLost: $network (not the default, ignored)")
                return
            }
            Log.i(TAG, "Network onLost: $network (was default -> offline)")
            defaultNetwork = null
            connectivityChanged(false)
        }

        override fun onUnavailable() {
            Log.i(TAG, "Network onUnavailable")
            defaultNetwork = null
            connectivityChanged(false)
        }
    }

    /**
     * Whether the default network can currently carry traffic, read as a snapshot.
     *
     * Needed because `registerDefaultNetworkCallback` reports *changes*: with no network at all,
     * nothing is delivered — `onUnavailable` is for a `requestNetwork` that timed out, not for
     * the default callback — so a device that was already offline when the app started would
     * keep [_connectivityState]'s optimistic initial value and show nothing.
     *
     * `VALIDATED` as well as `INTERNET` on purpose: a captive portal or a SIM with no working
     * data has the capability without the connectivity, and reporting that as online is how the
     * banner failed to appear in the first place.
     */
    private fun readConnectivitySnapshot(): Boolean = try {
        val cm = connectivityManager
        val network = cm?.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        caps != null &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (e: Exception) {
        Log.w(TAG, "Can't read connectivity snapshot; assuming online", e)
        // Assume online rather than offline: claiming "no network" on a failed read would put a
        // false banner in front of a working app.
        true
    }

    init {
        // Seed before registering, so the callback's first event (if any) wins over the snapshot.
        val initial = readConnectivitySnapshot()
        Log.i(TAG, "Initial connectivity snapshot: $initial")
        connectivityChanged(initial)
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: Exception) {
            Log.e(TAG, "Can't register default network callback", e)
        }
    }

    actual fun connectivityChanged(isConnected: Boolean) {
        Log.i(TAG, "connectivityChanged($isConnected)")
        _connectivityState.value = isConnected
        // Always signal the daemon so it re-evaluates transports on interface switches too,
        // not only on connected<->disconnected transitions.
        connectivityExecutor.execute {
            try {
                daemonBridge.connectivityChanged()
            } catch (e: Throwable) {
                Log.e(TAG, "daemonBridge.connectivityChanged() failed", e)
            }
        }
    }

    actual val isLogging: Boolean get() = logging

    actual fun startLogs(): Flow<List<String>> {
        logging = true
        return MutableSharedFlow()
    }

    actual fun stopLogs() { logging = false }

    actual fun logMessage(message: String) {}

    actual fun saveLoggingState(enabled: Boolean) { logging = enabled }

    companion object {
        /** Audio input types that are microphones; see [hasMicrophone]. */
        private val MICROPHONE_TYPES = setOf(
            AudioDeviceInfo.TYPE_BUILTIN_MIC,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
        )
        private const val TAG = "HardwareService"
        private const val PROXIMITY_LOCK_TAG = "jami:callProximity"

        /**
         * A safety net, not a policy: the lock is released when the call ends. Without a
         * timeout a missed release would blank the screen until the process dies. Four hours
         * is longer than any plausible call.
         */
        private const val PROXIMITY_LOCK_TIMEOUT_MS = 4L * 60 * 60 * 1000
    }
}
