package com.fierostream.app.engine

enum class CameraSourceId {
    PHONE,
    USB_1,
    USB_2
}

enum class PhoneLens {
    BACK,
    FRONT
}

enum class LayoutPreset {
    FULLSCREEN,
    PIP_1,
    PIP_2,
    SPLIT_2,
    GRID_3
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

data class TelemetryConfig(
    val enabled: Boolean = false,
    val cloudflareWorkerUrl: String = "https://race-telemetry-worker.bazarkoj.workers.dev/",
    val deviceId: String = "fiero-pixel10",
    val broadcastIntervalMs: Long = 1000L,
    val logToFile: Boolean = true,
    val forwardToOverlay: Boolean = true,
    val mcuSource: McuInputSource = McuInputSource.NONE,
    val mcuBtDeviceName: String = "ESP32-Fiero",
    val mcuBaudRate: Int = 115200
)

data class CameraTransform(
    val rotationDeg: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false
)

data class SlotAssignment(
    val main: CameraSourceId = CameraSourceId.PHONE,
    val pip1: CameraSourceId = CameraSourceId.USB_1,
    val pip2: CameraSourceId = CameraSourceId.USB_2
)

data class OverlayConfig(
    val url: String = "",
    val visible: Boolean = true,
    val opacity: Float = 1.0f
)

data class AudioMixConfig(
    val radioSource: RadioInputSource = RadioInputSource.NONE,
    val radioGain: Float = 1.0f,
    val radioMuted: Boolean = false,
    val micGain: Float = 0.7f,
    val micMuted: Boolean = false,
    val radioSquelchThreshold: Float = 0.015f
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
    val telemetryStatus: String = "OFF"
)

data class AppStreamState(
    val layout: LayoutPreset = LayoutPreset.PIP_1,
    val scaleMode: ScaleMode = ScaleMode.FILL,
    val slots: SlotAssignment = SlotAssignment(),
    val transforms: Map<CameraSourceId, CameraTransform> = mapOf(
        CameraSourceId.PHONE to CameraTransform(rotationDeg = 90),
        CameraSourceId.USB_1 to CameraTransform(),
        CameraSourceId.USB_2 to CameraTransform()
    ),
    val overlay: OverlayConfig = OverlayConfig(),
    val audio: AudioMixConfig = AudioMixConfig(),
    val telemetry: TelemetryConfig = TelemetryConfig(),
    val config: StreamConfig = StreamConfig(),
    val stats: StreamStats = StreamStats()
)
