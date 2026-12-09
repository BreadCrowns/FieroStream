package com.fierostream.app.ui

import android.view.Surface
import android.view.TextureView
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.fierostream.app.engine.*
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FieroStreamScreen(
    state: AppStreamState,
    engineRunning: Boolean = false,
    onStartEngine: () -> Unit = {},
    onEnableUsbCams: () -> Unit = {},
    onTestLogServer: () -> Unit = {},
    onSurfaceAvailable: (Surface?) -> Unit,
    onOverlayWebViewReady: (Int, WebView?) -> Unit = { _, _ -> },
    onSelectScene: (String) -> Unit = {},
    onUpdateScene: (StreamScene) -> Unit = {},
    onAddScene: (StreamScene) -> Unit = {},
    onDeleteScene: (String) -> Unit = {},
    onTogglePhoneLens: () -> Unit,
    onRadioSourceSelected: (RadioInputSource) -> Unit,
    onToggleStream: () -> Unit,
    onToggleRecord: () -> Unit,
    onUpdateTelemetry: (TelemetryConfig) -> Unit,
    onToggleOverlays: () -> Unit = {},
    onSaveConfig: (StreamConfig, String, TelemetryConfig) -> Unit,
    onConnectDirector: () -> Unit
) {
    var showSettings by remember { mutableStateOf(false) }
    var editingScene by remember { mutableStateOf(false) }
    var selectedLayerId by remember { mutableStateOf<String?>(null) }
    var sceneMenuExpanded by remember { mutableStateOf(false) }

    val activeScene = state.activeScene

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1117))
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Left: Live 16:9 Composited Preview + Topmost HTML Overlays + Scene Editor Overlay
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

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.TopStart
            ) {
                val density = LocalDensity.current
                val boxW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                val boxH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

                // Camera Composite Surface (TextureView so WebViews render strictly on top)
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            isOpaque = true
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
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

                // Topmost HTML Overlay WebViews (up to MAX_OVERLAYS slots, positioned & scaled per layer)
                for (slotIdx in 0 until GlCompositor.MAX_OVERLAYS) {
                    val ov = activeScene.overlays.getOrNull(slotIdx)
                    val isVis = state.overlaysEnabled && ov != null && ov.visible && ov.url.isNotBlank()
                    val ovX = ((ov?.x ?: 0f) * boxW).roundToInt()
                    val ovY = ((ov?.y ?: 0f) * boxH).roundToInt()
                    val ovW = with(density) { ((ov?.w ?: 1f) * boxW).toDp() }
                    val ovH = with(density) { ((ov?.h ?: 1f) * boxH).toDp() }

                    AndroidView(
                        modifier = Modifier
                            .offset { IntOffset(ovX, ovY) }
                            .size(ovW, ovH),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                settings.mediaPlaybackRequiresUserGesture = false
                                webChromeClient = object : WebChromeClient() {
                                    override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                                        if (cm?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                            RemoteLogReporter.w("OverlayJS[$slotIdx]", "${cm.message()} (L${cm.lineNumber()})")
                                        }
                                        return true
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        RemoteLogReporter.i("OverlayWebView[$slotIdx]", "Loaded: $url")
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            RemoteLogReporter.w(
                                                "OverlayWebView[$slotIdx]",
                                                "Load err ${error?.errorCode}: ${error?.description}"
                                            )
                                        }
                                    }
                                }
                                onOverlayWebViewReady(slotIdx, this)
                            }
                        },
                        update = { wv ->
                            val url = ov?.url?.trim() ?: ""
                            if (url.isNotBlank() && wv.tag != url) {
                                wv.tag = url
                                RemoteLogReporter.i("OverlayWebView[$slotIdx]", "Loading: $url")
                                wv.loadUrl(url)
                            }
                            wv.visibility = if (isVis) View.VISIBLE else View.INVISIBLE
                            wv.alpha = ov?.opacity ?: 1f
                        }
                    )
                }

                // Interactive Scene Editor Drag & Resize Overlay
                if (editingScene) {
                    SceneCanvasEditorOverlay(
                        scene = activeScene,
                        selectedLayerId = selectedLayerId,
                        onSelectLayer = { selectedLayerId = it },
                        onUpdateScene = onUpdateScene
                    )
                }
            }
        }

        // Right: Either Scene Editor Inspector OR Main Cockpit Controls
        if (editingScene) {
            SceneEditorInspector(
                state = state,
                selectedLayerId = selectedLayerId,
                onSelectLayer = { selectedLayerId = it },
                onUpdateScene = onUpdateScene,
                onAddScene = onAddScene,
                onDeleteScene = onDeleteScene,
                onDone = { editingScene = false },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        } else {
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

                // Real-time Scene Dropdown + Edit Scene button
                Text("Active Scene", color = Color(0xFF8B949E), fontSize = 12.sp)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ExposedDropdownMenuBox(
                        expanded = sceneMenuExpanded,
                        onExpandedChange = { sceneMenuExpanded = !sceneMenuExpanded },
                        modifier = Modifier.weight(1.4f)
                    ) {
                        OutlinedTextField(
                            value = activeScene.name,
                            onValueChange = {},
                            readOnly = true,
                            singleLine = true,
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = sceneMenuExpanded) },
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = sceneMenuExpanded,
                            onDismissRequest = { sceneMenuExpanded = false }
                        ) {
                            state.scenes.forEach { sc ->
                                DropdownMenuItem(
                                    text = { Text(sc.name) },
                                    onClick = {
                                        onSelectScene(sc.id)
                                        sceneMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    Button(
                        onClick = { editingScene = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Edit Scene", fontSize = 12.sp)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = onTogglePhoneLens, modifier = Modifier.weight(1f)) {
                        Text("Cam: ${state.stats.phoneLens.name}", fontSize = 11.sp)
                    }
                    FilterChip(
                        selected = state.overlaysEnabled,
                        onClick = onToggleOverlays,
                        label = {
                            Text(
                                if (state.overlaysEnabled) "Overlay ON" else "Overlay OFF",
                                fontSize = 11.sp
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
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
    }

    if (showSettings) {
        val currentOvUrl = activeScene.overlays.firstOrNull()?.url ?: ""
        SettingsDialog(
            config = state.config,
            overlayUrl = currentOvUrl,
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
                    label = { Text("Primary HTML Overlay URL") },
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
