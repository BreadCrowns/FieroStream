package com.fierostream.app.engine

import java.util.UUID

enum class CameraSourceId {
    PHONE,
    USB_1,
    USB_2
}

enum class PhoneLens {
    BACK,
    FRONT
}

enum class ScaleMode {
    FILL,
    FIT
}

enum class RadioInputSource {
    NONE,
    BLUETOOTH_SCO,
    USB_AUDIO
}

enum class McuInputSource {
    NONE,
    USB_SERIAL,
    BLUETOOTH_SPP
}

data class SceneCameraLayer(
    val id: String = UUID.randomUUID().toString().take(8),
    val source: CameraSourceId = CameraSourceId.PHONE,
    val x: Float = 0f,
    val y: Float = 0f,
    val w: Float = 1f,
    val h: Float = 1f,
    val scaleMode: ScaleMode = ScaleMode.FILL,
    val rotationDeg: Int = if (source == CameraSourceId.PHONE) 90 else 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val visible: Boolean = true
)

data class SceneOverlayLayer(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String = "HTML Overlay",
    val url: String = "",
    val x: Float = 0f,
    val y: Float = 0f,
    val w: Float = 1f,
    val h: Float = 1f,
    val opacity: Float = 1.0f,
    val visible: Boolean = true
)

data class StreamScene(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String = "Scene 1",
    val cameras: List<SceneCameraLayer> = listOf(
        SceneCameraLayer(id = "cam_main", source = CameraSourceId.PHONE, x = 0f, y = 0f, w = 1f, h = 1f, rotationDeg = 90)
    ),
    val overlays: List<SceneOverlayLayer> = emptyList()
)

fun defaultScenes(): List<StreamScene> = listOf(
    StreamScene(
        id = "scene_pip",
        name = "Main + PiP",
        cameras = listOf(
            SceneCameraLayer(id = "c1", source = CameraSourceId.PHONE, x = 0f, y = 0f, w = 1f, h = 1f, rotationDeg = 90),
            SceneCameraLayer(id = "c2", source = CameraSourceId.USB_1, x = 0.68f, y = 0.66f, w = 0.29f, h = 0.29f, rotationDeg = 0)
        ),
        overlays = listOf(
            SceneOverlayLayer(id = "ov1", name = "HUD Overlay", url = "", x = 0f, y = 0f, w = 1f, h = 1f)
        )
    ),
    StreamScene(
        id = "scene_full",
        name = "Fullscreen Phone",
        cameras = listOf(
            SceneCameraLayer(id = "c1", source = CameraSourceId.PHONE, x = 0f, y = 0f, w = 1f, h = 1f, rotationDeg = 90)
        ),
        overlays = listOf(
            SceneOverlayLayer(id = "ov1", name = "HUD Overlay", url = "", x = 0f, y = 0f, w = 1f, h = 1f)
        )
    ),
    StreamScene(
        id = "scene_split",
        name = "2-Up Split",
        cameras = listOf(
            SceneCameraLayer(id = "c1", source = CameraSourceId.PHONE, x = 0f, y = 0f, w = 0.5f, h = 1f, rotationDeg = 90),
            SceneCameraLayer(id = "c2", source = CameraSourceId.USB_1, x = 0.5f, y = 0f, w = 0.5f, h = 1f, rotationDeg = 0)
        ),
        overlays = listOf(
            SceneOverlayLayer(id = "ov1", name = "HUD Overlay", url = "", x = 0f, y = 0f, w = 1f, h = 1f)
        )
    ),
    StreamScene(
        id = "scene_grid3",
        name = "3-Up Grid",
        cameras = listOf(
            SceneCameraLayer(id = "c1", source = CameraSourceId.PHONE, x = 0f, y = 0f, w = 0.67f, h = 1f, rotationDeg = 90),
            SceneCameraLayer(id = "c2", source = CameraSourceId.USB_1, x = 0.67f, y = 0f, w = 0.33f, h = 0.5f, rotationDeg = 0),
            SceneCameraLayer(id = "c3", source = CameraSourceId.USB_2, x = 0.67f, y = 0.5f, w = 0.33f, h = 0.5f, rotationDeg = 0)
        ),
        overlays = listOf(
            SceneOverlayLayer(id = "ov1", name = "HUD Overlay", url = "", x = 0f, y = 0f, w = 1f, h = 1f)
        )
    )
)

data class ImuCalibration(
    val calibrated: Boolean = false,
    val upX: Float = 0f,
    val upY: Float = 1f,
    val upZ: Float = 0f,
    val fwdX: Float = 0f,
    val fwdY: Float = 0f,
    val fwdZ: Float = -1f
)

data class TelemetryConfig(
    val enabled: Boolean = false,
    val cloudflareWorkerUrl: String = "https://race-telemetry-worker.bazarkoj.workers.dev/",
    val deviceId: String = "fiero-pixel10",
    val broadcastIntervalMs: Long = 1000L,
    val logToFile: Boolean = true,
    val forwardToOverlay: Boolean = true,
    val mcuSource: McuInputSource = McuInputSource.NONE,
    val mcuBtDeviceName: String = "ESP32-Fiero",
    val mcuBaudRate: Int = 115200,
    val imuCalibration: ImuCalibration = ImuCalibration()
)

data class AudioMixConfig(
    val radioSource: RadioInputSource = RadioInputSource.NONE,
    val radioGain: Float = 1.0f,
    val radioMuted: Boolean = false,
    val micGain: Float = 0.7f,
    val micMuted: Boolean = false,
    val radioSquelchThreshold: Float = 0.015f,
    val autoDucking: Boolean = true
)

data class AutoDirectorConfig(
    val enabled: Boolean = false,
    val pitSceneId: String = "scene_full",
    val trackSceneId: String = "scene_pip",
    val pitSpeedMph: Float = 5f,
    val trackSpeedMph: Float = 15f,
    val manualLock: Boolean = false,
    val overrideUntilMs: Long = 0L
)

data class ResilienceConfig(
    val adaptiveBitrate: Boolean = true,
    val autoReconnect: Boolean = true,
    val trackCurtainEnabled: Boolean = true,
    val ringBufferMaxGb: Int = 4
)

data class StreamConfig(
    val rtmpUrl: String = "rtmps://a.rtmps.youtube.com/live2/",
    val streamKey: String = "",
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 30,
    val targetBitrateKbps: Int = 4500,
    val directorWsUrl: String = "ws://192.168.1.191:8080/ws",
    val directorRoom: String = "fiero-1",
    val directorToken: String = ""
)

data class StreamStats(
    val isStreaming: Boolean = false,
    val isRecording: Boolean = false,
    val bitrateKbps: Int = 0,
    val fps: Int = 0,
    val droppedFrames: Int = 0,
    val batteryPct: Int = 100,
    val tempC: Float = 30.0f,
    val phoneLens: PhoneLens = PhoneLens.BACK,
    val usbEnabled: Boolean = false,
    val usbCam1Connected: Boolean = false,
    val usbCam2Connected: Boolean = false,
    val radioActive: Boolean = false,
    val radioVu: Float = 0f,
    val micVu: Float = 0f,
    val directorConnected: Boolean = false,
    val rtmpStatus: String = "IDLE",
    val telemetryActive: Boolean = false,
    val speedMph: Float = 0f,
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val gForceLat: Float = 0f,
    val gForceLon: Float = 0f,
    val mcuConnected: Boolean = false,
    val mcuLastJson: String = "",
    val telemetryPacketsSent: Int = 0,
    val telemetryStatus: String = "OFF",
    val thermalLevel: String = "OK",
    val isPlugged: Boolean = false,
    val chargeCurrentMa: Int = 0,
    val autoDirectorStatus: String = "OFF",
    val curtainActive: Boolean = false,
    val minZoomRatio: Float = 0.5f,
    val maxZoomRatio: Float = 10.0f
)

data class AppStreamState(
    val scenes: List<StreamScene> = defaultScenes(),
    val activeSceneId: String = "scene_pip",
    val overlaysEnabled: Boolean = true,
    val phoneZoomRatio: Float = 1.0f,
    val audio: AudioMixConfig = AudioMixConfig(),
    val telemetry: TelemetryConfig = TelemetryConfig(),
    val autoDirector: AutoDirectorConfig = AutoDirectorConfig(),
    val resilience: ResilienceConfig = ResilienceConfig(),
    val config: StreamConfig = StreamConfig(),
    val stats: StreamStats = StreamStats()
) {
    val activeScene: StreamScene
        get() = scenes.firstOrNull { it.id == activeSceneId } ?: scenes.first()
}
