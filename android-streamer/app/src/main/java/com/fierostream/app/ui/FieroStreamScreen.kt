package com.fierostream.app.ui

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.fierostream.app.engine.*

@Composable
fun FieroStreamScreen(
    state: AppStreamState,
    engineRunning: Boolean = false,
    onStartEngine: () -> Unit = {},
    onEnableUsbCams: () -> Unit = {},
    onTestLogServer: () -> Unit = {},
    onSurfaceAvailable: (Surface?) -> Unit,
    onOverlayWebViewReady: (android.webkit.WebView?) -> Unit = {},
    onLayoutSelected: (LayoutPreset) -> Unit,
    onToggleScaleMode: () -> Unit = {},
    onTogglePhoneLens: () -> Unit,
    onRotatePhoneCam: () -> Unit = {},
    onRadioSourceSelected: (RadioInputSource) -> Unit,
    onToggleStream: () -> Unit,
    onToggleRecord: () -> Unit,
    onUpdateTelemetry: (TelemetryConfig) -> Unit,
    onToggleOverlay: () -> Unit = {},
    onSaveConfig: (StreamConfig, String, TelemetryConfig) -> Unit,
    onConnectDirector: () -> Unit
) {
    var showSettings by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1117))
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Left: Live Composited Preview + Status Bar
        Column(
            modifier = Modifier
                .weight(1.65f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusBadge(
                    text = if (state.stats.isStreaming) "LIVE ${state.stats.bitrateKbps}k" else state.stats.rtmpStatus,
                    active = state.stats.isStreaming,
                    activeColor = Color(0xFFF85149)
                )
                StatusBadge("USB1", state.stats.usbCam1Connected)
                StatusBadge("USB2", state.stats.usbCam2Connected)
                StatusBadge("DIR", state.stats.directorConnected)
                StatusBadge("RADIO", state.stats.radioActive)
                StatusBadge("TEL", state.stats.telemetryActive)
                StatusBadge("MCU", state.stats.mcuConnected)
                Spacer(Modifier.weight(1f))
                Text(
                    "${state.stats.speedMph.toInt()} mph | ${state.stats.fps} fps | ${state.stats.tempC.toInt()}°C | ${state.stats.batteryPct}%",
                    color = Color(0xFF8B949E),
                    fontSize = 12.sp
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        android.view.TextureView(ctx).apply {
                            isOpaque = true
                            surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                                private var currentSurface: Surface? = null

                                override fun onSurfaceTextureAvailable(
                                    st: android.graphics.SurfaceTexture,
                                    width: Int,
                                    height: Int
                                ) {
                                    currentSurface?.release()
                                    currentSurface = Surface(st)
                                    onSurfaceAvailable(currentSurface)
                                }

                                override fun onSurfaceTextureSizeChanged(
                                    st: android.graphics.SurfaceTexture,
                                    width: Int,
                                    height: Int
                                ) {
                                }

                                override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                                    onSurfaceAvailable(null)
                                    currentSurface?.release()
                                    currentSurface = null
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
                            }
                        }
                    }
                )

                // Transparent Window-hosted WebView for live HTML overlays (rendered in preview + RTMP)
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        android.webkit.WebView(ctx).apply {
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            settings.mediaPlaybackRequiresUserGesture = false
                            webViewClient = object : android.webkit.WebViewClient() {
                                override fun onPageFinished(view: android.webkit.WebView?, url: String?) {
                                    com.fierostream.app.engine.RemoteLogReporter.i("OverlayWebView", "Loaded: $url")
                                }
                                override fun onReceivedError(
                                    view: android.webkit.WebView?,
                                    request: android.webkit.WebResourceRequest?,
                                    error: android.webkit.WebResourceError?
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        com.fierostream.app.engine.RemoteLogReporter.w(
                                            "OverlayWebView",
                                            "Load error ${error?.errorCode}: ${error?.description} (${request.url})"
                                        )
                                    }
                                }
                            }
                            if (state.overlay.url.isNotBlank()) {
                                tag = state.overlay.url
                                loadUrl(state.overlay.url)
                            }
                            onOverlayWebViewReady(this)
                        }
                    },
                    update = { wv ->
                        val url = state.overlay.url.trim()
                        if (url.isNotBlank() && wv.tag != url) {
                            wv.tag = url
                            com.fierostream.app.engine.RemoteLogReporter.i("OverlayWebView", "Updating URL: $url")
                            wv.loadUrl(url)
                        }
                        wv.visibility = if (state.overlay.visible && url.isNotBlank()) {
                            android.view.View.VISIBLE
                        } else {
                            android.view.View.INVISIBLE
                        }
                        wv.alpha = state.overlay.opacity
                    }
                )
            }
        }

        // Right: Cockpit Controls
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(Color(0xFF161B22), RoundedCornerShape(8.dp))
                .padding(12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("FieroStream", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color.White)

            if (!engineRunning) {
                Button(
                    onClick = onStartEngine,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F6FEB)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Start Camera & Audio Engine")
                }
            } else {
                Button(
                    onClick = onEnableUsbCams,
                    enabled = !state.stats.usbEnabled,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.stats.usbEnabled) Color(0xFF238636) else Color(0xFF21262D),
                        disabledContainerColor = Color(0xFF238636).copy(alpha = 0.25f),
                        disabledContentColor = Color(0xFF3FB950)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (state.stats.usbEnabled) "USB Cameras Enabled ✓" else "Enable USB Cameras (UVC)"
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onToggleStream,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.stats.isStreaming) Color(0xFFF85149) else Color(0xFF238636)
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (state.stats.isStreaming) "STOP" else "GO LIVE")
                }
                OutlinedButton(
                    onClick = onToggleRecord,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (state.stats.isRecording) "REC ON" else "REC OFF")
                }
            }

            Text("Layout", color = Color(0xFF8B949E), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    LayoutPreset.FULLSCREEN to "1x",
                    LayoutPreset.PIP_1 to "PiP1",
                    LayoutPreset.PIP_2 to "PiP2",
                    LayoutPreset.SPLIT_2 to "Split",
                    LayoutPreset.GRID_3 to "3-Up"
                ).forEach { (preset, label) ->
                    FilterChip(
                        selected = state.layout == preset,
                        onClick = { onLayoutSelected(preset) },
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = onTogglePhoneLens, modifier = Modifier.weight(1f)) {
                    Text("Cam: ${state.stats.phoneLens.name}", fontSize = 11.sp)
                }
                OutlinedButton(onClick = onRotatePhoneCam, modifier = Modifier.weight(1f)) {
                    val deg = state.transforms[CameraSourceId.PHONE]?.rotationDeg ?: 0
                    Text("Rot: ${deg}°", fontSize = 11.sp)
                }
                OutlinedButton(onClick = onToggleScaleMode, modifier = Modifier.weight(1f)) {
                    Text(state.scaleMode.name, fontSize = 11.sp)
                }
            }

            Text("Walkie Radio Audio", color = Color(0xFF8B949E), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    RadioInputSource.NONE to "Off",
                    RadioInputSource.BLUETOOTH_SCO to "BT SCO",
                    RadioInputSource.USB_AUDIO to "USB Audio"
                ).forEach { (src, label) ->
                    FilterChip(
                        selected = state.audio.radioSource == src,
                        onClick = { onRadioSourceSelected(src) },
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }

            Text("Sensor Telemetry & Instrument MCU", color = Color(0xFF8B949E), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = state.telemetry.enabled,
                    onClick = { onUpdateTelemetry(state.telemetry.copy(enabled = !state.telemetry.enabled)) },
                    label = {
                        Text(
                            if (state.telemetry.enabled) "Telemetry ON (${state.stats.telemetryStatus})" else "Telemetry OFF",
                            fontSize = 11.sp
                        )
                    }
                )
                FilterChip(
                    selected = state.overlay.visible,
                    onClick = onToggleOverlay,
                    label = {
                        Text(
                            if (state.overlay.visible) "Overlay ON" else "Overlay OFF",
                            fontSize = 11.sp
                        )
                    }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    McuInputSource.NONE to "No MCU",
                    McuInputSource.USB_SERIAL to "USB Serial",
                    McuInputSource.BLUETOOTH_SPP to "BT SPP"
                ).forEach { (src, label) ->
                    FilterChip(
                        selected = state.telemetry.mcuSource == src,
                        onClick = { onUpdateTelemetry(state.telemetry.copy(mcuSource = src)) },
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }

            Button(onClick = { showSettings = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Stream Key, Overlay & Telemetry")
            }

            OutlinedButton(onClick = onTestLogServer, modifier = Modifier.fillMaxWidth()) {
                Text("Send Test Log to Laptop")
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            config = state.config,
            overlayUrl = state.overlay.url,
            telemetry = state.telemetry,
            onDismiss = { showSettings = false },
            onSave = { cfg, url, telCfg ->
                onSaveConfig(cfg, url, telCfg)
                onConnectDirector()
                showSettings = false
            }
        )
    }
}

@Composable
private fun StatusBadge(
    text: String,
    active: Boolean,
    activeColor: Color = Color(0xFF3FB950)
) {
    Surface(
        color = if (active) activeColor.copy(alpha = 0.2f) else Color(0xFF21262D),
        shape = RoundedCornerShape(999.dp)
    ) {
        Text(
            text = text,
            color = if (active) activeColor else Color(0xFF8B949E),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun SettingsDialog(
    config: StreamConfig,
    overlayUrl: String,
    telemetry: TelemetryConfig,
    onDismiss: () -> Unit,
    onSave: (StreamConfig, String, TelemetryConfig) -> Unit
) {
    var streamKey by remember { mutableStateOf(config.streamKey) }
    var rtmpUrl by remember { mutableStateOf(config.rtmpUrl) }
    var directorUrl by remember { mutableStateOf(config.directorWsUrl) }
    var room by remember { mutableStateOf(config.directorRoom) }
    var htmlUrl by remember { mutableStateOf(overlayUrl) }
    var workerUrl by remember { mutableStateOf(telemetry.cloudflareWorkerUrl) }
    var deviceId by remember { mutableStateOf(telemetry.deviceId) }
    var btMcuName by remember { mutableStateOf(telemetry.mcuBtDeviceName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("FieroStream Settings") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = rtmpUrl,
                    onValueChange = { rtmpUrl = it },
                    label = { Text("YouTube RTMP URL") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = streamKey,
                    onValueChange = { streamKey = it },
                    label = { Text("YouTube Stream Key") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = htmlUrl,
                    onValueChange = { htmlUrl = it },
                    label = { Text("HTML Overlay URL") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = directorUrl,
                    onValueChange = { directorUrl = it },
                    label = { Text("Director WebSocket URL") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = room,
                    onValueChange = { room = it },
                    label = { Text("Director Room ID") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = workerUrl,
                    onValueChange = { workerUrl = it },
                    label = { Text("Cloudflare Worker Telemetry URL") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = deviceId,
                    onValueChange = { deviceId = it },
                    label = { Text("Telemetry Device ID") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = btMcuName,
                    onValueChange = { btMcuName = it },
                    label = { Text("MCU Bluetooth Device Name") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    config.copy(
                        rtmpUrl = rtmpUrl,
                        streamKey = streamKey,
                        directorWsUrl = directorUrl,
                        directorRoom = room
                    ),
                    htmlUrl,
                    telemetry.copy(
                        cloudflareWorkerUrl = workerUrl,
                        deviceId = deviceId,
                        mcuBtDeviceName = btMcuName
                    )
                )
            }) {
                Text("Save & Connect")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
