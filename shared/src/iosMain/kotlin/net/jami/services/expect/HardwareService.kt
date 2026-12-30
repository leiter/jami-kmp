package net.jami.services.expect

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import net.jami.services.NetworkPathTracker
import net.jami.services.primaryInterfaceName
import net.jami.model.Call
import net.jami.model.Conference
import net.jami.services.CameraState
import net.jami.services.IOSVideoFrameBridge
import net.jami.services.DisplayLayerView
import net.jami.services.DaemonBridgeApi
import net.jami.repository.SettingsRepository
import net.jami.services.IOSCameraService
import net.jami.model.VideoDevices
import net.jami.services.ProximityPolicy
import net.jami.utils.Log
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetooth
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetoothA2DP
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionPortBluetoothA2DP
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortBluetoothLE
import platform.AVFAudio.AVAudioSessionPortBuiltInMic
import platform.AVFAudio.AVAudioSessionPortBuiltInSpeaker
import platform.AVFAudio.AVAudioSessionPortUSBAudio
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionRouteDescription
import platform.AVFAudio.availableInputs
import platform.AVFAudio.currentRoute
import platform.AVFAudio.AVAudioSessionPortHeadphones
import platform.AVFAudio.AVAudioSessionPortHeadsetMic
import platform.AVFAudio.AVAudioSessionModeVideoChat
import platform.AVFAudio.AVAudioSessionModeVoiceChat
import platform.AVFAudio.AVAudioSessionPortOverride
import platform.AVFAudio.AVAudioSessionPortOverrideNone
import platform.AVFAudio.AVAudioSessionPortOverrideSpeaker
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.setActive
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_monitor_t
import platform.Network.nw_path_status_satisfied
import platform.darwin.dispatch_get_main_queue
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIDevice
import platform.UIKit.UIUserInterfaceIdiomPhone
import platform.AVFoundation.AVSampleBufferDisplayLayer
import platform.AVFoundation.flushAndRemoveImage
import platform.UIKit.UIView

private val STATE_INTERNAL = AudioState(AudioOutput(AudioOutputType.INTERNAL))
private val OUTPUT_INTERNAL = AudioOutput(AudioOutputType.INTERNAL)
private val OUTPUT_SPEAKERS = AudioOutput(AudioOutputType.SPEAKERS)

/** AVAudioSession port types that represent a Bluetooth audio route. */
private val BLUETOOTH_PORTS = setOf(
    AVAudioSessionPortBluetoothHFP,
    AVAudioSessionPortBluetoothA2DP,
    AVAudioSessionPortBluetoothLE,
)

/** AVAudioSession port types that represent a wired headset. */
private val WIRED_PORTS = setOf(
    AVAudioSessionPortHeadphones,
    AVAudioSessionPortHeadsetMic,
    AVAudioSessionPortUSBAudio,
)

@OptIn(ExperimentalForeignApi::class)
actual class HardwareService : KoinComponent {

    private val daemonBridge: DaemonBridgeApi by inject()
    private val cameraService: IOSCameraService by inject()
    private val settingsRepository: SettingsRepository by inject()
    private val pipManager: net.jami.services.PictureInPictureManager by inject()

    private val tag = "HardwareService"
    private val userDefaults = NSUserDefaults.standardUserDefaults
    private val scope = CoroutineScope(Dispatchers.Main)

    private val _videoEvents = MutableSharedFlow<VideoEvent>(extraBufferCapacity = 1)
    private val _cameraEvents = MutableSharedFlow<VideoEvent>(extraBufferCapacity = 1)
    private val _bluetoothEvents = MutableSharedFlow<BluetoothEvent>()
    private val _audioState = MutableStateFlow(STATE_INTERNAL)
    private val _connectivityState = MutableStateFlow(true)
    private val _maxResolutions = MutableStateFlow<Pair<Int?, Int?>>(1920 to 1080)

    private val videoSurfaces = mutableMapOf<String, UIView>()
    /** The layer each sink's frames are rendered into, inside its [videoSurfaces] view. */
    private val displayLayers = mutableMapOf<String, AVSampleBufferDisplayLayer>()

    /**
     * The iOS bridge, for the frame paths that have no place in [DaemonBridgeApi]. Null under
     * test doubles, which turns every video call below into a no-op instead of touching libjami.
     * An interface type check, not a cast to DaemonBridge: see [IOSVideoFrameBridge].
     */
    private val videoBridge: IOSVideoFrameBridge? get() = daemonBridge as? IOSVideoFrameBridge

    /** Lays out a remote video layer, rotation included. Main thread only. */
    fun layoutVideoLayer(layer: AVSampleBufferDisplayLayer) {
        videoBridge?.layoutVideoLayer(layer)
    }
    private var previewSurface: UIView? = null
    /** The camera preview drawn into [previewSurface], and what keeps it on the live session. */
    private var previewView: net.jami.services.LocalPreviewView? = null
    private var previewJob: kotlinx.coroutines.Job? = null
    private var speakerphoneOn = false
    private var routeObserver: Any? = null
    private var pathMonitor: nw_path_monitor_t = null
    private val pathTracker = NetworkPathTracker()
    /** Last value reported by the path monitor; see [isMeteredNetwork]. */
    private var isExpensivePath = false
    private var audioSessionActive = false

    /**
     * Whether CallKit holds a call right now, set by CallKitManager. While it does, the call's
     * audio session is CallKit's to activate (I4 / R5): it does so with a call's priority, which
     * an app in the background or behind the lock screen cannot claim for itself.
     */
    var callKitHoldsCall: () -> Boolean = { false }

    /** True while the active session was activated by CallKit rather than by us. */
    private var activatedByCallKit = false
    private var activationFallback: kotlinx.coroutines.Job? = null
    private var videoMode = false
    private var logging = false
    private var screenShareSession: Any? = null
    private var isScreenSharing = false

    /**
     * In-app screen capture for screen sharing (I9). Frames go to the daemon's "desktop" input
     * once the daemon asks for it ([screenInputId], set by its StartCapture).
     */
    private val screenCapture = net.jami.services.IOSScreenCapture { buffer ->
        screenInputId?.let { (daemonBridge as? net.jami.services.IOSVideoFrameBridge)?.writeOutgoingVideoFrame(buffer, 0, it) }
    }

    @kotlin.concurrent.Volatile
    private var screenInputId: String? = null
    private val _screenShareReady = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    actual val videoEvents: Flow<VideoEvent> = _videoEvents.asSharedFlow()
    actual val cameraEvents: Flow<VideoEvent> = _cameraEvents.asSharedFlow()
    actual val bluetoothEvents: Flow<BluetoothEvent> = _bluetoothEvents.asSharedFlow()
    actual val audioState: StateFlow<AudioState> = _audioState.asStateFlow()
    actual val connectivityState: Flow<Boolean> = _connectivityState.asStateFlow()

    /**
     * Metered check for the auto-download settings. `nw_path_is_expensive` is Apple's own
     * cellular/hotspot/tethered signal — the same one URLSession's `allowsExpensiveNetworkAccess`
     * gates on. It is captured in the path-monitor update handler because a path object is only
     * valid inside its callback; without [startConnectivityMonitoring] running this stays false,
     * i.e. the Wi-Fi toggle applies.
     */
    actual fun isMeteredNetwork(): Boolean = isExpensivePath

    init {
        logging = userDefaults.boolForKey(LOGGING_ENABLED_KEY)
        // One route observer for the service's lifetime. There used to be a second one here
        // that published a hardcoded [earpiece, speaker] pair on every route change; whichever
        // of the two ran last won, so a connected headset could vanish from the call screen.
        observeRouteChanges()
    }

    actual fun getAudioState(conf: Conference): Flow<AudioState> = audioState

    actual fun updateAudioState(conference: Conference?, call: Call, incomingCall: Boolean, isOngoingVideo: Boolean) {
        val state = call.callStatus
        val ended = state == Call.CallStatus.HUNGUP || state == Call.CallStatus.FAILURE || state == Call.CallStatus.OVER
        if (ended) { closeAudioState(); return }
        when (state) {
            Call.CallStatus.CURRENT -> {
                speakerphoneOn = isOngoingVideo
                requestAudioSession(isOngoingVideo, connected = true)
                updateAudioOutput()
                updateProximityMonitoring(isAudioOnly = !isOngoingVideo)
            }
            Call.CallStatus.RINGING, Call.CallStatus.CONNECTING -> requestAudioSession(isOngoingVideo, connected = false)
            else -> {}
        }
    }

    /**
     * Configures the session for the call and makes sure it gets activated.
     *
     * Not on CallKit: activated here, as before. On CallKit: only configured, and CallKit
     * activates it once the call is answered or started (`didActivate`, [onCallKitAudioActivated]).
     * Should that never come for a connected call, it is activated here after
     * [CALLKIT_ACTIVATION_GRACE_MS], so a missed callback cannot leave the call without audio.
     */
    private fun requestAudioSession(video: Boolean, connected: Boolean) {
        configureAudioSession(video)
        if (audioSessionActive) return
        if (!callKitHoldsCall()) {
            activateAudioSession()
            return
        }
        if (!connected || activationFallback?.isActive == true) return
        activationFallback = scope.launch {
            kotlinx.coroutines.delay(CALLKIT_ACTIVATION_GRACE_MS)
            if (!audioSessionActive) {
                Log.w(tag, "CallKit did not activate the audio session; activating it ourselves")
                activateAudioSession()
            }
        }
    }

    /**
     * PlayAndRecord with VoiceChat, or VideoChat for a video call, which also starts on the
     * speaker and tunes echo cancellation for a phone held away. Without AllowBluetooth /
     * AllowBluetoothA2DP iOS refuses to route call audio to a Bluetooth headset at all.
     */
    private fun configureAudioSession(video: Boolean) {
        val session = AVAudioSession.sharedInstance()
        if (session.category == AVAudioSessionCategoryPlayAndRecord && videoMode == video &&
            session.mode == (if (video) AVAudioSessionModeVideoChat else AVAudioSessionModeVoiceChat)
        ) return
        try {
            session.setCategory(
                AVAudioSessionCategoryPlayAndRecord,
                mode = if (video) AVAudioSessionModeVideoChat else AVAudioSessionModeVoiceChat,
                options = AVAudioSessionCategoryOptionAllowBluetooth or
                    AVAudioSessionCategoryOptionAllowBluetoothA2DP,
                error = null,
            )
            videoMode = video
        } catch (e: Exception) {
            Log.e(tag, "Failed to configure audio session: ${e.message}")
        }
    }

    /** CallKit's `didActivate`: the session is live, so the route chosen for the call applies now. */
    fun onCallKitAudioActivated() {
        Log.d(tag, "Audio session activated by CallKit")
        activationFallback?.cancel()
        activatedByCallKit = true
        if (!audioSessionActive) {
            audioSessionActive = true
            observeRouteChanges()
        }
        updateAudioOutput()
    }

    /** CallKit's `didDeactivate`: the session is no longer ours to use. */
    fun onCallKitAudioDeactivated() {
        Log.d(tag, "Audio session deactivated by CallKit")
        activationFallback?.cancel()
        activatedByCallKit = false
        audioSessionActive = false
        speakerphoneOn = false
        _audioState.value = STATE_INTERNAL
    }

    /**
     * Blank the screen while the phone is held to the ear, the iOS half of Android's
     * `PROXIMITY_SCREEN_OFF_WAKE_LOCK`. UIKit does the blanking itself once proximity
     * monitoring is on; there is no wake lock to hold.
     *
     * Same gate as Android: audio-only, not on speaker, and only while the user leaves
     * `CallSettings.proximityEnabled` on — it was read on Android and nowhere else, so an iOS
     * user turning the setting off changed nothing.
     *
     * Always turned off again at the end of a call: monitoring left on blanks the screen
     * whenever anything comes near the phone, which looks like a dead device.
     *
     * The UIKit call goes to the main thread. Callers are not on it: CallViewModel reaches
     * [updateAudioState] from a `Dispatchers.Default` coroutine, and UIKit kills the app with
     * EXC_BREAKPOINT in `-[FBSMainRunLoopSerialQueue assertBarrierOnQueue]` when the setting
     * changes anywhere else. That crashed every call the moment it connected (TestFlight
     * builds 36 and 37, crash report "Beim anrufen", 2026-11-11).
     */
    private fun updateProximityMonitoring(isAudioOnly: Boolean) {
        val wanted = ProximityPolicy.shouldBlankScreen(
            isAudioOnly = isAudioOnly,
            onSpeaker = speakerphoneOn,
            settingEnabled = settingsRepository.callSettings.value.proximityEnabled,
        )
        // Always queued, even from the main thread, so on/off requests apply in call order.
        platform.darwin.dispatch_async(dispatch_get_main_queue()) {
            UIDevice.currentDevice.setProximityMonitoringEnabled(wanted)
        }
    }

    private fun activateAudioSession() {
        if (audioSessionActive) return
        try {
            val session = AVAudioSession.sharedInstance()
            session.setActive(true, error = null)
            audioSessionActive = true
            observeRouteChanges()
            publishAudioState()
        } catch (e: Exception) {
            Log.e(tag, "Failed to activate audio session: ${e.message}")
        }
    }

    actual fun closeAudioState() {
        updateProximityMonitoring(isAudioOnly = false)
        abandonAudioFocus()
    }
    actual fun isSpeakerphoneOn(): Boolean = speakerphoneOn
    actual fun toggleSpeakerphone(conf: Conference, enabled: Boolean) {
        speakerphoneOn = enabled
        updateAudioOutput()
        // On speaker the phone is away from the ear: give the screen back, and take it again
        // when the user switches back to the earpiece. Mirrors the Android actual, including
        // its video check — a video call never blanks the screen.
        updateProximityMonitoring(
            isAudioOnly = !enabled && conf.participants.none { it.hasActiveVideo() },
        )
    }

    /**
     * Routes the call to [output]. The speaker is an override on top of the route; every
     * other choice clears the override and picks the route through its microphone, which is
     * how iOS chooses between the receiver, a wired headset and a Bluetooth HFP headset — the
     * output follows the preferred input.
     */
    actual fun selectAudioOutput(conf: Conference, output: AudioOutput) {
        Log.d(tag, "selectAudioOutput: ${output.type} ${output.outputName.orEmpty()}")
        val session = AVAudioSession.sharedInstance()
        speakerphoneOn = output.type == AudioOutputType.SPEAKERS
        try {
            if (!speakerphoneOn) {
                val inputs = session.availableInputs.orEmpty().mapNotNull { it as? AVAudioSessionPortDescription }
                val input = when (output.type) {
                    AudioOutputType.INTERNAL -> inputs.firstOrNull { it.portType == AVAudioSessionPortBuiltInMic }
                    else -> inputs.firstOrNull { it.UID == output.outputId }
                        ?: inputs.firstOrNull { it.portName == output.outputName }
                }
                session.setPreferredInput(input, error = null)
            }
            session.overrideOutputAudioPort(
                if (speakerphoneOn) AVAudioSessionPortOverrideSpeaker else AVAudioSessionPortOverrideNone,
                error = null,
            )
        } catch (e: Exception) {
            Log.e(tag, "selectAudioOutput failed: ${e.message}")
        }
        publishAudioState()
        // Only the earpiece is held to the ear.
        updateProximityMonitoring(
            isAudioOnly = output.type == AudioOutputType.INTERNAL && conf.participants.none { it.hasActiveVideo() },
        )
    }

    private fun updateAudioOutput() {
        try {
            val session = AVAudioSession.sharedInstance()
            // The speaker override only applies when no external route is attached; with a
            // headset connected iOS keeps routing there, which is the expected behaviour.
            val override: AVAudioSessionPortOverride =
                if (speakerphoneOn) AVAudioSessionPortOverrideSpeaker else AVAudioSessionPortOverrideNone
            session.overrideOutputAudioPort(override, error = null)
            publishAudioState()
        } catch (e: Exception) {
            Log.e(tag, "Failed to update audio output: ${e.message}")
        }
    }

    /**
     * Publishes the real route, read back from AVAudioSession, rather than the hardcoded
     * [internal, speaker] pair this used to report. Without this a connected Bluetooth or
     * wired headset never appeared in the UI even when it was carrying the call.
     */
    private fun publishAudioState() {
        // Outside a call the session reports the playback route (the loudspeaker), which would
        // show the next call as starting on speaker.
        if (!audioSessionActive) {
            _audioState.value = STATE_INTERNAL
            return
        }
        val session = AVAudioSession.sharedInstance()
        val current = currentOutput(session)
        // An iPad has no receiver: offering "Earpiece" there would route to the speaker anyway.
        val hasEarpiece = UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPhone
        val available = if (hasEarpiece) mutableListOf(OUTPUT_INTERNAL, OUTPUT_SPEAKERS) else mutableListOf(OUTPUT_SPEAKERS)

        // availableInputs lists attachable routes; the matching output is what we can offer.
        session.availableInputs?.forEach { entry ->
            val port = entry as? AVAudioSessionPortDescription ?: return@forEach
            val type = when (port.portType) {
                in BLUETOOTH_PORTS -> AudioOutputType.BLUETOOTH
                in WIRED_PORTS -> AudioOutputType.WIRED
                else -> null
            } ?: return@forEach
            // The output port of a headset can carry another UID than its microphone; the
            // current route is the one to show so the picker can tick it.
            val output = if (current.type == type && current.outputName == port.portName) current
                else AudioOutput(type, outputName = port.portName, outputId = port.UID)
            if (available.none { it.outputId != null && it.outputId == output.outputId }) available.add(output)
        }
        if (available.none { net.jami.services.AudioOutputs.isSame(current, it) }) available.add(current)

        _audioState.value = AudioState(current, available)
    }

    /** The route audio is actually going out of right now. */
    private fun currentOutput(session: AVAudioSession): AudioOutput {
        val port = session.currentRoute.outputs.firstOrNull() as? AVAudioSessionPortDescription
            ?: return if (speakerphoneOn) OUTPUT_SPEAKERS else OUTPUT_INTERNAL
        val type = when (port.portType) {
            in BLUETOOTH_PORTS -> AudioOutputType.BLUETOOTH
            in WIRED_PORTS -> AudioOutputType.WIRED
            // The built-in ports keep our own labels ("Earpiece", "Speaker") rather than the
            // system's port names.
            AVAudioSessionPortBuiltInSpeaker -> return OUTPUT_SPEAKERS
            else -> return OUTPUT_INTERNAL
        }
        return AudioOutput(type, outputName = port.portName, outputId = port.UID)
    }

    /**
     * Observes route changes so unplugging a headset, or a Bluetooth device connecting
     * mid-call, updates the UI and emits a [BluetoothEvent]. Neither happened before:
     * bluetoothEvents was a SharedFlow nothing ever emitted to.
     */
    private fun observeRouteChanges() {
        // Registered once for the lifetime of the service. activateAudioSession can run
        // again after a deactivate/activate cycle, and re-registering would stack duplicate
        // observers that each emit on every route change.
        if (routeObserver != null) return
        routeObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVAudioSessionRouteChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            val session = AVAudioSession.sharedInstance()
            val wasBluetooth = _audioState.value.output.type == AudioOutputType.BLUETOOTH
            publishAudioState()
            val isBluetooth = _audioState.value.output.type == AudioOutputType.BLUETOOTH
            if (wasBluetooth != isBluetooth) {
                scope.launch { _bluetoothEvents.emit(BluetoothEvent(connected = isBluetooth)) }
            }
        }
    }

    actual fun abandonAudioFocus() {
        activationFallback?.cancel()
        if (!audioSessionActive) return
        try {
            // A session CallKit activated is CallKit's to deactivate, once the call has ended
            // on its side (didDeactivate). Deactivating it here as well raced with that.
            if (!activatedByCallKit) {
                val session = AVAudioSession.sharedInstance()
                session.setActive(false, withOptions = AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, error = null)
            }
            activatedByCallKit = false
            audioSessionActive = false
            speakerphoneOn = false
            _audioState.value = STATE_INTERNAL
        } catch (e: Exception) {
            Log.e(tag, "Failed to deactivate audio session: ${e.message}")
        }
    }

    actual fun hasMicrophone(): Boolean = true
    actual fun shouldPlaySpeaker(): Boolean = speakerphoneOn

    actual suspend fun initVideo() {
        val devices = cameraService.getVideoDevices()
        devices.cameras.forEach { id -> daemonBridge.addVideoDevice(id) }
        // The screen, as Android registers it (VideoDevices.SCREEN_SHARING); frames come from
        // IOSScreenCapture while a call shares it.
        daemonBridge.addVideoDevice(VideoDevices.SCREEN_SHARING)
        if (devices.currentId?.isNotEmpty() == true) daemonBridge.setDefaultDevice(devices.currentId!!)
    }

    actual val isVideoAvailable: Boolean get() = cameraService.getVideoDevices().cameras.isNotEmpty()

    actual fun decodingStarted(id: String, shmPath: String, width: Int, height: Int, isMixer: Boolean) {
        // Ask the daemon for this stream's frames. A surface attached earlier is picked up by
        // the bridge; one attached later goes through addVideoSurface.
        if (!daemonBridge.registerVideoCallback(id, 0L)) {
            Log.w(tag, "decodingStarted: could not register sink $id")
        }
        scope.launch { _videoEvents.emit(VideoEvent(sinkId = id, started = true, width = width, height = height)) }
    }

    actual fun decodingStopped(id: String, shmPath: String, isMixer: Boolean) {
        daemonBridge.unregisterVideoCallback(id, 0L)
        displayLayers[id]?.flushAndRemoveImage()
        scope.launch { _videoEvents.emit(VideoEvent(sinkId = id)) }
    }

    actual fun hasInput(id: String): Boolean = cameraService.currentCameraId.value == id

    actual fun getCameraInfo(camId: String, formats: MutableList<Int>, sizes: MutableList<Int>, rates: MutableList<Int>) {
        formats.add(0)
        if (!cameraService.getCameraCapabilities(camId, sizes, rates)) {
            // Unknown camera (or no formats reported) — fall back to the resolutions every
            // iOS capture device supports rather than reporting none.
            Log.w(tag, "No capture formats for camera $camId; using defaults")
            sizes.addAll(listOf(1920, 1080, 1280, 720, 640, 480))
            rates.addAll(listOf(60, 30, 24))
        }
    }

    actual fun setParameters(camId: String, format: Int, width: Int, height: Int, rate: Int) {}

    actual fun startCameraPreview(videoPreview: Boolean) {
        scope.launch {
            if (cameraService.cameraState.value != CameraState.CAPTURING) {
                cameraService.openCamera()
                cameraService.startCapture()
            }
        }
    }

    actual fun cameraCleanup() { cameraService.closeCamera() }

    actual fun startCapture(camId: String?) {
        if (isScreenDevice(camId)) return // frames come from IOSScreenCapture, not a camera
        scope.launch {
            if (cameraService.openCamera(camId)) {
                cameraService.startCapture()
                _cameraEvents.emit(VideoEvent(sinkId = camId ?: "", start = true))
            }
        }
    }

    actual fun stopCapture(camId: String) {
        if (isScreenDevice(camId)) {
            stopScreenCapture()
            return
        }
        cameraService.stopCapture()
        scope.launch { _cameraEvents.emit(VideoEvent(sinkId = camId)) }
    }

    /**
     * The daemon asks for frames from [device] (`VideoSignal::StartCapture`). Besides
     * starting the camera, this names the daemon input the frames are published under, so
     * they keep reaching the call after a front/back switch changes the physical camera.
     */
    fun onDaemonStartCapture(device: String) {
        Log.d(tag, "Daemon starts capture: $device")
        if (isScreenDevice(device)) {
            screenInputId = SCREEN_INPUT_ID
            return
        }
        // Back to a camera: the screen is no longer what the call sends.
        if (screenCapture.isCapturing) stopScreenCapture()
        cameraService.setDaemonCaptureInput(device)
        startCapture(device)
    }

    /** `VideoSignal::StopCapture`. An empty device is the muted-camera placeholder. */
    fun onDaemonStopCapture(device: String) {
        Log.d(tag, "Daemon stops capture: $device")
        if (device.isEmpty()) return
        if (isScreenDevice(device)) {
            stopScreenCapture()
            return
        }
        cameraService.setDaemonCaptureInput(null)
        stopCapture(device)
    }

    actual fun requestKeyFrame(camId: String) {}
    actual fun setBitrate(camId: String, bitrate: Int) {}

    /**
     * Renders sink [id] into [holder]. The view may already carry an
     * [AVSampleBufferDisplayLayer] (VideoSurface builds one); otherwise one is added in a
     * child view that keeps it sized. Either way the layer is handed to the bridge, which
     * enqueues the sink's decoded frames on it.
     */
    actual fun addVideoSurface(id: String, holder: Any) {
        val view = holder as? UIView ?: return
        videoSurfaces[id] = view
        val layer = existingDisplayLayer(view) ?: DisplayLayerView.install(view, ::layoutVideoLayer)
        displayLayers[id] = layer
        videoBridge?.attachVideoLayer(id, layer)
        // The newest remote video is what picture-in-picture shows (I6).
        (pipManager as? net.jami.services.IOSPictureInPictureManager)?.bindDisplayLayer(layer)
    }

    private fun existingDisplayLayer(view: UIView): AVSampleBufferDisplayLayer? =
        view.layer.sublayers?.firstNotNullOfOrNull { it as? AVSampleBufferDisplayLayer }

    actual fun updateVideoSurfaceId(currentId: String, newId: String) {
        videoSurfaces.remove(currentId)?.let { videoSurfaces[newId] = it }
        displayLayers.remove(currentId)?.let { layer ->
            displayLayers[newId] = layer
            videoBridge?.attachVideoLayer(currentId, null)
            videoBridge?.attachVideoLayer(newId, layer)
        }
    }

    actual fun removeVideoSurface(id: String) {
        videoSurfaces.remove(id)
        displayLayers.remove(id)?.let { layer ->
            videoBridge?.attachVideoLayer(id, null)
            (pipManager as? net.jami.services.IOSPictureInPictureManager)?.let { pip ->
                pip.bindDisplayLayer(displayLayers.values.lastOrNull())
            }
            layer.flushAndRemoveImage()
            DisplayLayerView.uninstall(layer)
        }
    }

    /**
     * Draws the local camera into [holder]: the ringing screen's full-screen preview and the
     * small in-call one. Only one is shown at a time, so a new surface replaces the old.
     */
    actual fun addPreviewVideoSurface(holder: Any, conference: Conference?) {
        val view = holder as? UIView ?: return
        removePreviewVideoSurface()
        previewSurface = view
        val preview = net.jami.services.LocalPreviewView { cameraService.previewLayerForCurrentSession() }
        preview.setFrame(view.bounds)
        view.addSubview(preview)
        previewView = preview
        preview.refresh()
        // The camera opens after the screen is composed and reopens on a switch; follow it.
        previewJob = scope.launch { cameraService.cameraState.collect { previewView?.refresh() } }
        Log.d(tag, "Local preview attached")
    }

    /** Removes the preview only if [holder] is still the surface showing it. */
    fun removePreviewVideoSurface(holder: Any) {
        if (previewSurface === holder) removePreviewVideoSurface()
    }

    actual fun updatePreviewVideoSurface(conference: Conference) {}
    actual fun removePreviewVideoSurface() {
        previewJob?.cancel()
        previewJob = null
        previewView?.removeFromSuperview()
        previewView = null
        previewSurface = null
    }
    actual fun addFullScreenPreviewSurface(holder: Any) { addPreviewVideoSurface(holder, null) }
    actual fun removeFullScreenPreviewSurface() { removePreviewVideoSurface() }

    /**
     * Returns the camera being switched to.
     *
     * [IOSCameraService.switchCamera] is suspend (it reconfigures the AVCaptureSession off the
     * main thread), but this expect is not, so the target id is derived synchronously from the
     * device list and the hardware switch is launched behind it. The previous implementation
     * read a `var` assigned inside `scope.launch` and so always returned null before the
     * coroutine had run.
     */
    actual fun changeCamera(setDefaultCamera: Boolean): String? {
        val devices = cameraService.getVideoDevices()
        val front = devices.cameraFront
        val back = devices.cameraBack
        val target = if (setDefaultCamera) {
            front ?: back
        } else {
            // Toggle to the other camera, falling back to whatever exists.
            if (devices.currentId == front) back ?: front else front ?: back
        } ?: return null

        if (target == devices.currentId) return target
        scope.launch { cameraService.switchCamera() }
        return target
    }

    actual fun setPreviewSettings() {}
    actual fun hasCamera(): Boolean = cameraService.getVideoDevices().cameras.isNotEmpty()
    actual fun cameraCount(): Int = cameraService.getVideoDevices().cameras.size
    actual val maxResolutions: Flow<Pair<Int?, Int?>> = _maxResolutions.asStateFlow()
    actual val isPreviewFromFrontCamera: Boolean get() = cameraService.isFrontCamera
    actual fun unregisterCameraDetectionCallback() {}

    /**
     * The sink's frame size as the daemon reports it: the last decoded size if frames are
     * already arriving, then every size a `DecodingStarted` announces for it. This used to
     * be a hardcoded 1280x720.
     */
    actual fun connectSink(id: String, windowId: Long): Flow<Pair<Int, Int>> =
        _videoEvents
            .filter { it.sinkId == id && it.started && it.width > 0 && it.height > 0 }
            .map { it.width to it.height }
            .onStart { videoBridge?.videoSinkSize(id)?.let { emit(it) } }

    actual suspend fun getSinkSize(id: String): Pair<Int, Int> =
        videoBridge?.videoSinkSize(id)
            ?: cameraService.currentVideoParams?.let { it.width to it.height }
            ?: (1280 to 720)

    actual fun setDeviceOrientation(rotation: Int) { cameraService.setDeviceOrientation(rotation) }

    actual fun startVideo(inputId: String, surface: Any, width: Int, height: Int): Long =
        daemonBridge.acquireNativeWindow(inputId)

    actual fun stopVideo(inputId: String, inputWindow: Long) {
        daemonBridge.releaseNativeWindow(inputWindow)
    }

    actual fun switchInput(accountId: String, callId: String, uri: String) {
        when {
            uri == "camera://desktop" -> {
                if (!isScreenSharing && screenShareSession != null) {
                    isScreenSharing = true
                    daemonBridge.switchVideoInput(accountId, callId, uri)
                }
            }
            uri.startsWith("camera://") -> {
                if (isScreenSharing) stopScreenCapture()
                daemonBridge.switchVideoInput(accountId, callId, uri)
            }
            else -> daemonBridge.switchVideoInput(accountId, callId, uri)
        }
    }

    actual fun setPreviewSettings(cameraMaps: Map<String, Map<String, String>>) {}
    actual fun startMediaHandler(mediaHandlerId: String?) {}
    actual fun stopMediaHandler() {}

    actual fun setPendingScreenShareProjection(screenCaptureSession: Any?) {
        screenShareSession = screenCaptureSession
        if (screenCaptureSession == null) isScreenSharing = false
    }

    actual fun connectivityChanged(isConnected: Boolean) {
        _connectivityState.value = isConnected
        // Forward to the daemon so it re-evaluates transports.
        daemonBridge.connectivityChanged()
    }

    /**
     * Starts watching for network changes and feeds them into [connectivityChanged].
     *
     * Nothing called connectivityChanged on any platform before this, so _connectivityState
     * was permanently true and the daemon was never told the network had dropped or come
     * back — despite AccountService and ConversationFacade both collecting that flow to
     * drive setAccountsActive().
     *
     * Idempotent: safe to call more than once.
     */
    fun startConnectivityMonitoring() {
        if (pathMonitor != null) return
        val monitor = nw_path_monitor_create() ?: run {
            Log.e(tag, "Failed to create network path monitor")
            return
        }
        pathMonitor = monitor
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_set_update_handler(monitor) { path ->
            val connected = path != null && nw_path_get_status(path) == nw_path_status_satisfied
            isExpensivePath = path != null && nw_path_is_expensive(path)
            val interfaceName = primaryInterfaceName(path)
            if (pathTracker.update(connected, interfaceName)) {
                Log.d(tag, "Connectivity changed: connected=$connected interface=$interfaceName")
                connectivityChanged(connected)
            }
        }
        nw_path_monitor_start(monitor)
        Log.d(tag, "Network path monitoring started")
    }

    actual val isLogging: Boolean get() = logging

    actual fun startLogs(): Flow<List<String>> {
        logging = true
        return MutableSharedFlow()
    }

    actual fun stopLogs() { logging = false }
    actual fun logMessage(message: String) { Log.d(tag, message) }

    actual fun saveLoggingState(enabled: Boolean) {
        logging = enabled
        userDefaults.setBool(enabled, LOGGING_ENABLED_KEY)
    }

    actual val screenShareRequest: SharedFlow<Unit> = MutableSharedFlow()
    actual val screenShareReady: SharedFlow<Unit> = _screenShareReady.asSharedFlow()

    /**
     * Starts in-app screen capture; iOS asks the user first. Ready once frames flow, and the
     * call then switches its video to "camera://desktop" (CallViewModel.startScreenShare). A
     * refusal emits nothing, and the view model's timeout clears the pending request.
     */
    actual fun requestScreenSharePermission() {
        if (!screenCapture.isAvailable) {
            Log.w(tag, "Screen capture is not available")
            return
        }
        screenCapture.start { started ->
            if (!started) return@start
            screenShareSession = screenCapture
            _screenShareReady.tryEmit(Unit)
        }
    }

    private fun stopScreenCapture() {
        screenInputId = null
        isScreenSharing = false
        screenShareSession = null
        screenCapture.stop()
    }

    private fun isScreenDevice(device: String?): Boolean =
        device?.removePrefix("camera://") == VideoDevices.SCREEN_SHARING

    companion object {
        private const val LOGGING_ENABLED_KEY = "hardware_logging_enabled"
    }
}

/** How long a connected CallKit call waits for `didActivate` before activating the session itself. */
private const val CALLKIT_ACTIVATION_GRACE_MS = 1_500L

/** The daemon input screen frames are published under, as IOSCameraService names its inputs. */
private const val SCREEN_INPUT_ID = "camera://" + VideoDevices.SCREEN_SHARING
