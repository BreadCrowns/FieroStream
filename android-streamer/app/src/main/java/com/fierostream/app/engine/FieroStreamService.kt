package com.fierostream.app.engine

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

class FieroStreamService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): FieroStreamService = this@FieroStreamService
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(Dispatchers.Main + Job())

    private val _state = MutableStateFlow(AppStreamState())
    val state: StateFlow<AppStreamState> = _state.asStateFlow()

    private lateinit var settingsStore: SettingsStore
    private lateinit var compositor: GlCompositor
    private lateinit var phoneCam: PhoneCameraSource
    private lateinit var usbCams: DualUsbCameraManager
    private lateinit var overlayRenderer: HtmlOverlayRenderer
    private lateinit var audioMixer: WalkieAudioMixer
    private lateinit var telemetryManager: TelemetryManager
    private lateinit var rtmpStreamer: RtmpStreamer
    private lateinit var directorClient: DirectorWsClient
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_NOT_STICKY
    }

    private var usb1SurfaceTex: android.graphics.SurfaceTexture? = null
    private var usb2SurfaceTex: android.graphics.SurfaceTexture? = null
    private var usbStarted = false

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lowSpeedSec = 0
    private var highSpeedSec = 0
    private var thermalForcedCurtain = false

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(this)
        val saved = settingsStore.loadState()
        _state.value = saved
        RemoteLogReporter.updateFromDirectorWs(saved.config.directorWsUrl, saved.config.directorRoom)
        RemoteLogReporter.step("FieroStreamService", "1. onCreate started")
        startForegroundNotification()
        RemoteLogReporter.step("FieroStreamService", "2. startForeground ok")
        acquireWakeLock()

        val cfg = _state.value.config
        compositor = GlCompositor(cfg.width, cfg.height, cfg.fps)
        phoneCam = PhoneCameraSource(this) { minZ, maxZ ->
            updateState {
                it.copy(
                    phoneZoomRatio = it.phoneZoomRatio.coerceIn(minZ, maxZ),
                    stats = it.stats.copy(minZoomRatio = minZ, maxZoomRatio = maxZ)
                )
            }
        }
        usbCams = DualUsbCameraManager(this) { u1, u2 ->
            updateState {
                it.copy(stats = it.stats.copy(usbCam1Connected = u1, usbCam2Connected = u2))
            }
        }
        overlayRenderer = HtmlOverlayRenderer(this, cfg.width, cfg.height)
        audioMixer = WalkieAudioMixer(this)
        telemetryManager = TelemetryManager(
            context = this,
            onTelemetryUpdate = { mph, lat, lon, gLat, gLon, mcuOk, mcuJson, sent, telStatus ->
                updateState { st ->
                    st.copy(
                        stats = st.stats.copy(
                            telemetryActive = st.telemetry.enabled,
                            speedMph = mph,
                            lat = lat,
                            lon = lon,
                            gForceLat = gLat,
                            gForceLon = gLon,
                            mcuConnected = mcuOk,
                            mcuLastJson = mcuJson,
                            telemetryPacketsSent = sent,
                            telemetryStatus = telStatus
                        )
                    )
                }
            },
            onOverlayData = { json ->
                overlayRenderer.pushDirectorData(json)
            }
        )
        rtmpStreamer = RtmpStreamer(
            onStatus = { status, bitrate, fps ->
                updateState {
                    it.copy(
                        stats = it.stats.copy(
                            rtmpStatus = status,
                            isStreaming = status == "LIVE",
                            bitrateKbps = bitrate,
                            fps = fps
                        )
                    )
                }
            },
            onRecommendFps = { recFps ->
                if (!thermalForcedCurtain) {
                    compositor.setEncodeFps(recFps)
                }
            }
        ).apply {
            adaptiveBitrateEnabled = _state.value.resilience.adaptiveBitrate
            autoReconnectEnabled = _state.value.resilience.autoReconnect
        }
        directorClient = DirectorWsClient(
            onConnectionChanged = { connected ->
                updateState { it.copy(stats = it.stats.copy(directorConnected = connected)) }
                if (connected) directorClient.sendStateUpdate(_state.value)
            },
            onCommand = { cmd -> handleDirectorCommand(cmd) }
        )

        RemoteLogReporter.step("FieroStreamService", "3. starting encoders")
        val encoderSurface = rtmpStreamer.startEncoders(cfg.width, cfg.height, cfg.fps, cfg.targetBitrateKbps)
        RemoteLogReporter.step("FieroStreamService", "4. encoders started, starting compositor")
        compositor.setEncoderSurface(encoderSurface)
        compositor.start { phoneSt, usb1St, usb2St, overlaySurfaces ->
            RemoteLogReporter.step("FieroStreamService", "5. compositor surfaces ready")
            usb1SurfaceTex = usb1St
            usb2SurfaceTex = usb2St
            runCatching { phoneCam.start(phoneSt, _state.value.stats.phoneLens, _state.value.phoneZoomRatio) }
                .onFailure { RemoteLogReporter.e("FieroStreamService", "PhoneCam failed", it) }
            RemoteLogReporter.step("FieroStreamService", "6. phoneCam started")
            runCatching { overlayRenderer.start(overlaySurfaces) }
                .onFailure { RemoteLogReporter.e("FieroStreamService", "Overlay failed", it) }
            RemoteLogReporter.step("FieroStreamService", "7. overlay started")
        }

        try {
            RemoteLogReporter.step("FieroStreamService", "8. starting audioMixer")
            audioMixer.start { pcm, len ->
                rtmpStreamer.feedAudioPcm(pcm, len)
            }
            RemoteLogReporter.step("FieroStreamService", "9. audioMixer started")
        } catch (t: Throwable) {
            RemoteLogReporter.e("FieroStreamService", "AudioMixer start failed", t)
        }

        startTelemetryLoop()
        registerNetworkWatchdog()
        RemoteLogReporter.step("FieroStreamService", "10. onCreate complete")
    }

    fun enableUsbCameras() {
        if (usbStarted) return
        val u1 = usb1SurfaceTex ?: return
        val u2 = usb2SurfaceTex ?: return
        usbStarted = true
        updateState { it.copy(stats = it.stats.copy(usbEnabled = true)) }
        Handler(Looper.getMainLooper()).post {
            try {
                usbCams.start(u1, u2)
            } catch (t: Throwable) {
                usbStarted = false
                updateState { it.copy(stats = it.stats.copy(usbEnabled = false)) }
                RemoteLogReporter.e("FieroStreamService", "USB camera init failed", t)
            }
        }
    }

    fun setPreviewSurface(surface: Surface?) {
        compositor.setPreviewSurface(surface)
    }

    fun attachOverlayWebView(slot: Int, webView: android.webkit.WebView?) {
        overlayRenderer.attachWebView(slot, webView)
    }

    fun selectScene(sceneId: String, fromAutoDirector: Boolean = false) {
        updateState { st ->
            if (!st.scenes.any { it.id == sceneId }) return@updateState st
            val nextAuto = if (!fromAutoDirector && st.autoDirector.enabled) {
                st.autoDirector.copy(overrideUntilMs = System.currentTimeMillis() + 5 * 60_000L)
            } else st.autoDirector
            st.copy(activeSceneId = sceneId, autoDirector = nextAuto)
        }
        directorClient.sendStateUpdate(_state.value)
    }

    fun updateAutoDirector(cfg: AutoDirectorConfig) {
        updateState { it.copy(autoDirector = cfg) }
        directorClient.sendStateUpdate(_state.value)
    }

    fun resumeAutoDirector() {
        updateState {
            it.copy(autoDirector = it.autoDirector.copy(enabled = true, manualLock = false, overrideUntilMs = 0L))
        }
        directorClient.sendStateUpdate(_state.value)
    }

    fun setCurtainActive(active: Boolean) {
        compositor.setPreviewPaused(active || thermalForcedCurtain)
        updateState { it.copy(stats = it.stats.copy(curtainActive = active)) }
    }

    fun updateScene(updated: StreamScene) {
        updateState { st ->
            val nextScenes = st.scenes.map { if (it.id == updated.id) updated else it }
            st.copy(scenes = nextScenes)
        }
        directorClient.sendStateUpdate(_state.value)
    }

    fun addScene(newScene: StreamScene) {
        updateState { st ->
            st.copy(scenes = st.scenes + newScene, activeSceneId = newScene.id)
        }
        directorClient.sendStateUpdate(_state.value)
    }

    fun deleteScene(sceneId: String) {
        updateState { st ->
            if (st.scenes.size <= 1) return@updateState st
            val remaining = st.scenes.filterNot { it.id == sceneId }
            val nextActive = if (st.activeSceneId == sceneId) remaining.first().id else st.activeSceneId
            st.copy(scenes = remaining, activeSceneId = nextActive)
        }
        directorClient.sendStateUpdate(_state.value)
    }

    fun setOverlaysEnabled(enabled: Boolean) {
        updateState { it.copy(overlaysEnabled = enabled) }
        directorClient.sendStateUpdate(_state.value)
    }

    fun togglePhoneLens() {
        val next = phoneCam.toggleLens()
        updateState { it.copy(stats = it.stats.copy(phoneLens = next)) }
    }

    fun setPhoneZoom(ratio: Float) {
        val applied = phoneCam.setZoomRatio(ratio)
        updateState { it.copy(phoneZoomRatio = applied) }
    }

    fun updateAudioConfig(cfg: AudioMixConfig) {
        audioMixer.updateConfig(cfg)
        updateState { it.copy(audio = cfg) }
    }

    fun updateTelemetryConfig(cfg: TelemetryConfig) {
        telemetryManager.updateConfig(cfg)
        updateState {
            it.copy(
                telemetry = cfg,
                stats = it.stats.copy(telemetryActive = cfg.enabled)
            )
        }
    }

    fun calibrateImu(mountFacing: String = "CAM_FORWARD") {
        telemetryManager.calibrateImu(mountFacing) { cal ->
            val next = _state.value.telemetry.copy(imuCalibration = cal)
            updateTelemetryConfig(next)
            RemoteLogReporter.i("FieroStreamService", "IMU calibrated ($mountFacing): up=(${cal.upX},${cal.upY},${cal.upZ})")
        }
    }

    fun updateStreamConfig(cfg: StreamConfig) {
        RemoteLogReporter.updateFromDirectorWs(cfg.directorWsUrl, cfg.directorRoom)
        updateState { it.copy(config = cfg) }
    }

    fun connectDirector() {
        val cfg = _state.value.config
        directorClient.connect(cfg.directorWsUrl, cfg.directorRoom, cfg.directorToken)
    }

    fun startStreaming() {
        val cfg = _state.value.config
        if (cfg.streamKey.isBlank()) return
        val fullUrl = cfg.rtmpUrl.trimEnd('/') + "/" + cfg.streamKey.trim()
        rtmpStreamer.startRtmp(fullUrl, cfg.width, cfg.height, cfg.fps)
    }

    fun stopStreaming() {
        rtmpStreamer.stopRtmp()
    }

    fun toggleRecording() {
        val currently = _state.value.stats.isRecording
        if (currently) {
            rtmpStreamer.stopRecording()
            updateState { it.copy(stats = it.stats.copy(isRecording = false)) }
        } else {
            val recDir = File(getExternalFilesDir(null), "recordings")
            rtmpStreamer.startRecording(recDir, _state.value.resilience.ringBufferMaxGb)
            updateState { it.copy(stats = it.stats.copy(isRecording = true)) }
        }
    }

    private fun handleDirectorCommand(cmd: JSONObject) {
        when (cmd.optString("type")) {
            "select_scene" -> {
                val id = cmd.optString("sceneId")
                if (id.isNotBlank()) selectScene(id, fromAutoDirector = false)
            }
            "set_auto_director" -> {
                if (cmd.optBoolean("resume", false)) {
                    resumeAutoDirector()
                } else if (cmd.has("manualLock")) {
                    updateAutoDirector(_state.value.autoDirector.copy(manualLock = cmd.optBoolean("manualLock")))
                }
            }
            "set_layout" -> {
                val targetName = when (cmd.optString("layout")) {
                    "FULLSCREEN" -> "Fullscreen Phone"
                    "PIP_1", "PIP_2" -> "Main + PiP"
                    "SPLIT_2" -> "2-Up Split"
                    "GRID_3" -> "3-Up Grid"
                    else -> ""
                }
                _state.value.scenes.firstOrNull { it.name == targetName }?.let { selectScene(it.id) }
            }
            "toggle_phone_lens" -> togglePhoneLens()
            "set_phone_zoom" -> {
                val z = cmd.optDouble("zoom", 1.0).toFloat()
                setPhoneZoom(z)
            }
            "set_camera_transform" -> {
                runCatching { CameraSourceId.valueOf(cmd.getString("cam")) }.onSuccess { cam ->
                    val rot = cmd.optInt("rotation", 0)
                    val fh = cmd.optBoolean("flipH", false)
                    val fv = cmd.optBoolean("flipV", false)
                    val cur = _state.value.activeScene
                    val updated = cur.copy(
                        cameras = cur.cameras.map { layer ->
                            if (layer.source == cam) layer.copy(rotationDeg = rot, flipH = fh, flipV = fv) else layer
                        }
                    )
                    updateScene(updated)
                }
            }
            "set_overlay" -> {
                if (cmd.has("visible")) {
                    setOverlaysEnabled(cmd.optBoolean("visible"))
                }
                val url = if (cmd.has("url")) cmd.optString("url") else null
                val op = if (cmd.has("opacity")) cmd.optDouble("opacity").toFloat() else null
                if (url != null || op != null) {
                    val cur = _state.value.activeScene
                    val nextOverlays = if (cur.overlays.isEmpty() && url != null) {
                        listOf(SceneOverlayLayer(url = url, opacity = op ?: 1f))
                    } else {
                        cur.overlays.mapIndexed { idx, ov ->
                            if (idx == 0) ov.copy(url = url ?: ov.url, opacity = op ?: ov.opacity) else ov
                        }
                    }
                    updateScene(cur.copy(overlays = nextOverlays))
                }
            }
            "reload_overlay" -> overlayRenderer.reloadAll()
            "push_overlay_data" -> overlayRenderer.pushDirectorData(cmd.optString("json"))
            "set_audio" -> {
                val cur = _state.value.audio
                val src = if (cmd.has("radioSource")) {
                    runCatching { RadioInputSource.valueOf(cmd.getString("radioSource")) }.getOrDefault(cur.radioSource)
                } else cur.radioSource
                updateAudioConfig(
                    cur.copy(
                        radioSource = src,
                        radioGain = if (cmd.has("radioGain")) cmd.optDouble("radioGain").toFloat() else cur.radioGain,
                        radioMuted = if (cmd.has("radioMuted")) cmd.optBoolean("radioMuted") else cur.radioMuted,
                        micGain = if (cmd.has("micGain")) cmd.optDouble("micGain").toFloat() else cur.micGain,
                        micMuted = if (cmd.has("micMuted")) cmd.optBoolean("micMuted") else cur.micMuted
                    )
                )
            }
            "set_preview" -> {
                val enabled = cmd.optBoolean("enabled", false)
                compositor.setSnapshotCallback(enabled) { jpeg ->
                    directorClient.sendPreviewFrame(jpeg)
                }
            }
            "set_stream" -> {
                if (cmd.optBoolean("streaming")) startStreaming() else stopStreaming()
            }
            "set_record" -> {
                val want = cmd.optBoolean("recording")
                if (want != _state.value.stats.isRecording) toggleRecording()
            }
            "set_telemetry" -> {
                val cur = _state.value.telemetry
                val mcuSrc = if (cmd.has("mcuSource")) {
                    runCatching { McuInputSource.valueOf(cmd.getString("mcuSource")) }.getOrDefault(cur.mcuSource)
                } else cur.mcuSource
                updateTelemetryConfig(
                    cur.copy(
                        enabled = if (cmd.has("enabled")) cmd.optBoolean("enabled") else cur.enabled,
                        cloudflareWorkerUrl = if (cmd.has("cloudflareWorkerUrl")) cmd.optString("cloudflareWorkerUrl") else cur.cloudflareWorkerUrl,
                        mcuSource = mcuSrc
                    )
                )
            }
        }
    }

    private fun updateState(transform: (AppStreamState) -> AppStreamState) {
        _state.update { current ->
            val next = transform(current)
            compositor.updateState(next)
            if (next.config != current.config ||
                next.scenes != current.scenes ||
                next.activeSceneId != current.activeSceneId ||
                next.overlaysEnabled != current.overlaysEnabled ||
                next.phoneZoomRatio != current.phoneZoomRatio ||
                next.telemetry != current.telemetry ||
                next.audio != current.audio
            ) {
                settingsStore.saveState(next)
            }
            next
        }
    }

    private fun registerNetworkWatchdog() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            connectivityManager = cm
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (_state.value.resilience.autoReconnect && !_state.value.stats.isStreaming) {
                        rtmpStreamer.reconnectNow()
                    }
                }
            }
            networkCallback = cb
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {
        }
    }

    private fun startTelemetryLoop() {
        scope.launch(Dispatchers.Default) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            while (isActive) {
                val batIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
                val tempTenths = batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
                val tempC = tempTenths / 10f
                val plugged = (batIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
                val currentUa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                val currentMa = currentUa / 1000

                val osThermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    pm.currentThermalStatus
                } else 0

                val thermalLvl = when {
                    tempC >= 46f || osThermal >= PowerManager.THERMAL_STATUS_CRITICAL -> {
                        thermalForcedCurtain = true
                        compositor.setPreviewPaused(true)
                        compositor.setEncodeFps(20)
                        overlayRenderer.setPaused(true)
                        rtmpStreamer.setVideoBitrateKbps(2000)
                        "CRIT"
                    }
                    tempC >= 43f || osThermal >= PowerManager.THERMAL_STATUS_SEVERE -> {
                        thermalForcedCurtain = true
                        compositor.setPreviewPaused(true)
                        compositor.setEncodeFps(20)
                        overlayRenderer.setPaused(false)
                        overlayRenderer.setDrawIntervalMs(500L)
                        "HOT"
                    }
                    tempC >= 40f || osThermal >= PowerManager.THERMAL_STATUS_MODERATE -> {
                        thermalForcedCurtain = false
                        compositor.setPreviewPaused(_state.value.stats.curtainActive)
                        overlayRenderer.setPaused(false)
                        overlayRenderer.setDrawIntervalMs(100L)
                        "WARM"
                    }
                    else -> {
                        thermalForcedCurtain = false
                        compositor.setPreviewPaused(_state.value.stats.curtainActive)
                        overlayRenderer.setPaused(false)
                        overlayRenderer.setDrawIntervalMs(33L)
                        "OK"
                    }
                }

                // Auto-Director evaluation with sticky override
                val st = _state.value
                val ad = st.autoDirector
                val now = System.currentTimeMillis()
                val adStatus = when {
                    !ad.enabled -> "OFF"
                    ad.manualLock -> "MANUAL"
                    now < ad.overrideUntilMs -> {
                        val remSec = ((ad.overrideUntilMs - now) / 1000).toInt()
                        "PAUSED (${remSec / 60}:${String.format("%02d", remSec % 60)})"
                    }
                    else -> {
                        val mph = st.stats.speedMph
                        if (mph < ad.pitSpeedMph) {
                            lowSpeedSec++
                            highSpeedSec = 0
                            if (lowSpeedSec >= 6 && st.activeSceneId != ad.pitSceneId) {
                                selectScene(ad.pitSceneId, fromAutoDirector = true)
                            }
                        } else if (mph > ad.trackSpeedMph) {
                            highSpeedSec++
                            lowSpeedSec = 0
                            if (highSpeedSec >= 3 && st.activeSceneId != ad.trackSceneId) {
                                selectScene(ad.trackSceneId, fromAutoDirector = true)
                            }
                        } else {
                            lowSpeedSec = 0
                            highSpeedSec = 0
                        }
                        "AUTO"
                    }
                }

                updateState { cur ->
                    cur.copy(
                        stats = cur.stats.copy(
                            batteryPct = level,
                            tempC = tempC,
                            thermalLevel = thermalLvl,
                            isPlugged = plugged,
                            chargeCurrentMa = currentMa,
                            autoDirectorStatus = adStatus,
                            radioActive = audioMixer.isRadioActive,
                            radioVu = audioMixer.radioVu,
                            micVu = audioMixer.micVu
                        )
                    )
                }
                directorClient.sendStats(_state.value.stats)
                delay(1000)
            }
        }
    }

    private fun startForegroundNotification() {
        val channelId = "fierostream_live"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(channelId, "FieroStream Live", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("FieroStream Active")
            .setContentText("3-Camera Compositor & Director Link Running")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var fgsType = 0
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            ) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            startForeground(101, notification, fgsType)
        } else {
            startForeground(101, notification)
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FieroStream::StreamLock").apply {
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    override fun onDestroy() {
        networkCallback?.let { runCatching { connectivityManager?.unregisterNetworkCallback(it) } }
        directorClient.disconnect()
        telemetryManager.stop()
        rtmpStreamer.release()
        audioMixer.stop()
        overlayRenderer.release()
        usbCams.release()
        phoneCam.release()
        compositor.release()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
