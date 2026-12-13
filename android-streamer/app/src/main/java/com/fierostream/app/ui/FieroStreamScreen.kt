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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
    onSetPhoneZoom: (Float) -> Unit = {},
    onRadioSourceSelected: (RadioInputSource) -> Unit,
    onToggleStream: () -> Unit,
    onToggleRecord: () -> Unit,
    onUpdateTelemetry: (TelemetryConfig) -> Unit,
    onToggleOverlays: () -> Unit = {},
    onUpdateAutoDirector: (AutoDirectorConfig) -> Unit = {},
    onResumeAutoDirector: () -> Unit = {},
    onSetCurtain: (Boolean) -> Unit = {},
    onCalibrateImu: (String) -> Unit = {},
    onSaveConfig: (StreamConfig, String, TelemetryConfig, AutoDirectorConfig, ResilienceConfig) -> Unit,
    onConnectDirector: () -> Unit
) {
    var showSettings by remember { mutableStateOf(false) }
    var showChecklist by remember { mutableStateOf(false) }
    var showImuCalib by remember { mutableStateOf(false) }
    var localCurtainActive by remember { mutableStateOf(false) }
    var editingScene by remember { mutableStateOf(false) }
    var selectedLayerId by remember { mutableStateOf<String?>(null) }
    var sceneMenuExpanded by remember { mutableStateOf(false) }
    var lastTouchMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val activeScene = state.activeScene
    val isCurtainShown = localCurtainActive || state.stats.curtainActive

    // Auto-activate Track Curtain 15s after GO LIVE when enabled
    LaunchedEffect(state.stats.isStreaming, state.resilience.trackCurtainEnabled, lastTouchMs) {
        if (state.stats.isStreaming && state.resilience.trackCurtainEnabled && !editingScene) {
            kotlinx.coroutines.delay(15_000L)
            localCurtainActive = true
            onSetCurtain(true)
        } else if (!state.stats.isStreaming && isCurtainShown) {
            localCurtainActive = false
            onSetCurtain(false)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0D1117))) {

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1117))
            .displayCutoutPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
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
                StatusBadge(
                    text = state.stats.thermalLevel,
                    active = state.stats.thermalLevel != "OK",
                    activeColor = if (state.stats.thermalLevel == "CRIT") Color(0xFFF85149) else Color(0xFFD29922)
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "${state.stats.speedMph.toInt()} mph | ${state.stats.fps} fps | ${state.stats.tempC.toInt()}°C | ${state.stats.batteryPct}% (${state.stats.chargeCurrentMa}mA)",
                    color = Color(0xFF8B949E),
                    fontSize = 11.sp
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
                            containerColor = if (state.stats.usbEnabled) Color(0xFF238636) else Color(0xFF30363D),
                            contentColor = Color.White,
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

                // Phone Camera Lens / Zoom Presets (0.5x Ultrawide, 1x Main, 2x, 5x Telephoto) + Granular <1x Slider
                val zoomLabel = if (state.phoneZoomRatio < 1.0f) {
                    String.format("%.2f×", state.phoneZoomRatio)
                } else {
                    String.format("%.1f×", state.phoneZoomRatio)
                }
                Text("Phone Zoom ($zoomLabel)", color = Color(0xFF8B949E), fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0.5f, 1.0f, 2.0f, 5.0f).forEach { z ->
                        val enabled = z >= state.stats.minZoomRatio - 0.05f && z <= state.stats.maxZoomRatio + 0.05f
                        FilterChip(
                            selected = kotlin.math.abs(state.phoneZoomRatio - z) < 0.08f,
                            enabled = enabled,
                            onClick = { onSetPhoneZoom(z) },
                            label = {
                                Text(if (z < 1f) "${z}×" else "${z.toInt()}×", fontSize = 10.sp)
                            }
                        )
                    }
                }
                val minZ = state.stats.minZoomRatio.coerceAtLeast(0.1f)
                val maxZ = state.stats.maxZoomRatio.coerceAtLeast(1.1f)
                val splitPos = if (minZ < 1.0f) 0.35f else 0.0f
                val sliderPos = if (state.phoneZoomRatio < 1.0f && minZ < 1.0f) {
                    ((state.phoneZoomRatio - minZ) / (1.0f - minZ)).coerceIn(0f, 1f) * splitPos
                } else {
                    val norm = (kotlin.math.ln(state.phoneZoomRatio.coerceAtLeast(1.0f)) / kotlin.math.ln(maxZ)).coerceIn(0f, 1f)
                    splitPos + norm * (1f - splitPos)
                }
                Slider(
                    value = sliderPos,
                    onValueChange = { p ->
                        val targetZ = if (p < splitPos && minZ < 1.0f) {
                            minZ + (p / splitPos) * (1.0f - minZ)
                        } else {
                            val norm = ((p - splitPos) / (1f - splitPos)).coerceIn(0f, 1f)
                            kotlin.math.exp(norm * kotlin.math.ln(maxZ))
                        }
                        onSetPhoneZoom(targetZ)
                    },
                    valueRange = 0f..1f
                )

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
                    OutlinedButton(onClick = { showImuCalib = true }) {
                        Text(
                            if (state.telemetry.imuCalibration.calibrated) "IMU Cal ✓" else "Calibrate IMU",
                            fontSize = 11.sp
                        )
                    }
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

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = state.autoDirector.enabled,
                        onClick = {
                            onUpdateAutoDirector(state.autoDirector.copy(enabled = !state.autoDirector.enabled, manualLock = false, overrideUntilMs = 0L))
                        },
                        label = { Text("Auto-Dir: ${state.stats.autoDirectorStatus}", fontSize = 10.sp) },
                        modifier = Modifier.weight(1f)
                    )
                    if (state.stats.autoDirectorStatus.startsWith("PAUSED") || state.stats.autoDirectorStatus == "MANUAL") {
                        OutlinedButton(onClick = onResumeAutoDirector) {
                            Text("Resume", fontSize = 10.sp)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { showChecklist = true }, modifier = Modifier.weight(1f)) {
                        Text("Pre-Flight", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            lastTouchMs = System.currentTimeMillis()
                            localCurtainActive = true
                            onSetCurtain(true)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Dim Curtain", fontSize = 11.sp)
                    }
                }

                OutlinedButton(onClick = onTestLogServer, modifier = Modifier.fillMaxWidth()) {
                    Text("Send Test Log to Laptop")
                }
            }
        }
    }

    // OLED-black Track Curtain (pauses preview GPU + dims screen; tap anywhere to wake)
    if (isCurtainShown) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    lastTouchMs = System.currentTimeMillis()
                    localCurtainActive = false
                    onSetCurtain(false)
                },
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (state.stats.isStreaming) "LIVE • ${state.stats.bitrateKbps} kbps • ${state.stats.fps} fps" else "TRACK ECO MODE",
                    color = if (state.stats.isStreaming) Color(0xFFF85149).copy(alpha = 0.7f) else Color(0xFF8B949E),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${state.stats.tempC.toInt()}°C (${state.stats.thermalLevel})  |  ${state.stats.batteryPct}% (${state.stats.chargeCurrentMa}mA)  |  Auto-Dir: ${state.stats.autoDirectorStatus}",
                    color = Color(0xFF484F58),
                    fontSize = 12.sp
                )
                Text("Tap anywhere to wake controls", color = Color(0xFF30363D), fontSize = 11.sp)
            }
        }
    }
    } // outer Box

    if (showImuCalib) {
        var facing by remember { mutableStateOf("CAM_FORWARD") }
        AlertDialog(
            onDismissRequest = { showImuCalib = false },
            title = { Text("Calibrate Car IMU") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Park on level ground, choose which way the phone faces, then tap Zero Level.",
                        fontSize = 12.sp
                    )
                    Text(
                        "Live Car G: Lat ${String.format("%.2f", state.stats.gForceLat)}G | Lon ${String.format("%.2f", state.stats.gForceLon)}G",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF58A6FF)
                    )
                    listOf(
                        "CAM_FORWARD" to "Back Camera Faces Track",
                        "SCREEN_FORWARD" to "Screen Faces Track (Rear-view)",
                        "LEFT_SIDE" to "Left Edge Faces Track",
                        "RIGHT_SIDE" to "Right Edge Faces Track"
                    ).forEach { (key, label) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = facing == key, onClick = { facing = key })
                            Text(label, fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onCalibrateImu(facing)
                    showImuCalib = false
                }) { Text("Zero Level") }
            },
            dismissButton = {
                TextButton(onClick = { showImuCalib = false }) { Text("Close") }
            }
        )
    }

    if (showChecklist) {
        PreFlightChecklistDialog(
            state = state,
            onDismiss = { showChecklist = false }
        )
    }

    if (showSettings) {
        val currentOvUrl = activeScene.overlays.firstOrNull()?.url ?: ""
        SettingsDialog(
            config = state.config,
            overlayUrl = currentOvUrl,
            telemetry = state.telemetry,
            autoDirector = state.autoDirector,
            resilience = state.resilience,
            scenes = state.scenes,
            onDismiss = { showSettings = false },
            onSave = { cfg, url, telCfg, adCfg, resCfg ->
                onSaveConfig(cfg, url, telCfg, adCfg, resCfg)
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
private fun PreFlightChecklistDialog(
    state: AppStreamState,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pit-Out Pre-Flight Checklist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ChecklistRow("YouTube Stream Key Set", state.config.streamKey.isNotBlank())
                ChecklistRow("USB-C PD Hub Plugged (${state.stats.chargeCurrentMa} mA)", state.stats.isPlugged)
                ChecklistRow("USB Cam 1 Connected", state.stats.usbCam1Connected)
                ChecklistRow("USB Cam 2 Connected", state.stats.usbCam2Connected)
                ChecklistRow("Walkie Radio Input Active", state.stats.radioActive)
                ChecklistRow("Cloudflare Telemetry (${state.stats.telemetryStatus})", state.stats.telemetryActive)
                ChecklistRow("Pit-Wall Director Linked", state.stats.directorConnected)
                Text(
                    "Tip: Enable Pixel 'Limit to 80%' in Android Battery Settings for cooler bypass charging, and enable Do Not Disturb before rolling out.",
                    color = Color(0xFF8B949E),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Ready") }
        }
    )
}

@Composable
private fun ChecklistRow(label: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 12.sp)
        Text(
            if (ok) "OK" else "CHECK",
            color = if (ok) Color(0xFF3FB950) else Color(0xFFD29922),
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp
        )
    }
}

@Composable
private fun SettingsDialog(
    config: StreamConfig,
    overlayUrl: String,
    telemetry: TelemetryConfig,
    autoDirector: AutoDirectorConfig,
    resilience: ResilienceConfig,
    scenes: List<StreamScene>,
    onDismiss: () -> Unit,
    onSave: (StreamConfig, String, TelemetryConfig, AutoDirectorConfig, ResilienceConfig) -> Unit
) {
    var streamKey by remember { mutableStateOf(config.streamKey) }
    var rtmpUrl by remember { mutableStateOf(config.rtmpUrl) }
    var directorUrl by remember { mutableStateOf(config.directorWsUrl) }
    var room by remember { mutableStateOf(config.directorRoom) }
    var htmlUrl by remember { mutableStateOf(overlayUrl) }
    var workerUrl by remember { mutableStateOf(telemetry.cloudflareWorkerUrl) }
    var deviceId by remember { mutableStateOf(telemetry.deviceId) }
    var btMcuName by remember { mutableStateOf(telemetry.mcuBtDeviceName) }
    var curtainOn by remember { mutableStateOf(resilience.trackCurtainEnabled) }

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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = curtainOn, onCheckedChange = { curtainOn = it })
                    Text("Auto-Dim Track Curtain (15s after GO LIVE)", fontSize = 12.sp)
                }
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
                    ),
                    autoDirector,
                    resilience.copy(trackCurtainEnabled = curtainOn)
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
