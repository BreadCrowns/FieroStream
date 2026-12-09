package com.fierostream.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fierostream.app.engine.*
import kotlin.math.roundToInt

/**
 * Interactive drag-and-resize overlay rendered directly on top of the 16:9 live preview
 * when Scene Editor mode is active.
 */
@Composable
fun SceneCanvasEditorOverlay(
    scene: StreamScene,
    selectedLayerId: String?,
    onSelectLayer: (String) -> Unit,
    onUpdateScene: (StreamScene) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val canvasW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val canvasH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

        // Camera layers
        scene.cameras.forEach { cam ->
            if (!cam.visible) return@forEach
            val isSelected = cam.id == selectedLayerId
            EditableLayerBox(
                layerId = cam.id,
                label = "CAM: ${cam.source.name} (${cam.rotationDeg}°)",
                x = cam.x,
                y = cam.y,
                w = cam.w,
                h = cam.h,
                canvasW = canvasW,
                canvasH = canvasH,
                isSelected = isSelected,
                accentColor = Color(0xFF58A6FF),
                onSelect = { onSelectLayer(cam.id) },
                onDragDelta = { dxNorm, dyNorm ->
                    val nx = (cam.x + dxNorm).coerceIn(0f, (1f - cam.w).coerceAtLeast(0f))
                    val ny = (cam.y + dyNorm).coerceIn(0f, (1f - cam.h).coerceAtLeast(0f))
                    onUpdateScene(scene.copy(cameras = scene.cameras.map {
                        if (it.id == cam.id) it.copy(x = nx, y = ny) else it
                    }))
                },
                onResizeDelta = { dwNorm, dhNorm ->
                    val nw = (cam.w + dwNorm).coerceIn(0.12f, 1f - cam.x)
                    val nh = (cam.h + dhNorm).coerceIn(0.12f, 1f - cam.y)
                    onUpdateScene(scene.copy(cameras = scene.cameras.map {
                        if (it.id == cam.id) it.copy(w = nw, h = nh) else it
                    }))
                }
            )
        }

        // HTML Overlay layers (topmost)
        scene.overlays.forEach { ov ->
            if (!ov.visible) return@forEach
            val isSelected = ov.id == selectedLayerId
            EditableLayerBox(
                layerId = ov.id,
                label = "HTML: ${ov.name}",
                x = ov.x,
                y = ov.y,
                w = ov.w,
                h = ov.h,
                canvasW = canvasW,
                canvasH = canvasH,
                isSelected = isSelected,
                accentColor = Color(0xFF3FB950),
                onSelect = { onSelectLayer(ov.id) },
                onDragDelta = { dxNorm, dyNorm ->
                    val nx = (ov.x + dxNorm).coerceIn(0f, (1f - ov.w).coerceAtLeast(0f))
                    val ny = (ov.y + dyNorm).coerceIn(0f, (1f - ov.h).coerceAtLeast(0f))
                    onUpdateScene(scene.copy(overlays = scene.overlays.map {
                        if (it.id == ov.id) it.copy(x = nx, y = ny) else it
                    }))
                },
                onResizeDelta = { dwNorm, dhNorm ->
                    val nw = (ov.w + dwNorm).coerceIn(0.12f, 1f - ov.x)
                    val nh = (ov.h + dhNorm).coerceIn(0.12f, 1f - ov.y)
                    onUpdateScene(scene.copy(overlays = scene.overlays.map {
                        if (it.id == ov.id) it.copy(w = nw, h = nh) else it
                    }))
                }
            )
        }
    }
}

@Composable
private fun EditableLayerBox(
    layerId: String,
    label: String,
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    canvasW: Float,
    canvasH: Float,
    isSelected: Boolean,
    accentColor: Color,
    onSelect: () -> Unit,
    onDragDelta: (Float, Float) -> Unit,
    onResizeDelta: (Float, Float) -> Unit
) {
    val pxX = (x * canvasW).roundToInt()
    val pxY = (y * canvasH).roundToInt()
    val dpW = with(LocalDensity.current) { (w * canvasW).toDp() }
    val dpH = with(LocalDensity.current) { (h * canvasH).toDp() }

    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentOnDragDelta by rememberUpdatedState(onDragDelta)
    val currentOnResizeDelta by rememberUpdatedState(onResizeDelta)
    val currentCanvasW by rememberUpdatedState(canvasW)
    val currentCanvasH by rememberUpdatedState(canvasH)

    Box(
        modifier = Modifier
            .offset { IntOffset(pxX, pxY) }
            .size(dpW, dpH)
            .border(
                width = if (isSelected) 2.5.dp else 1.dp,
                color = if (isSelected) accentColor else accentColor.copy(alpha = 0.5f)
            )
            .background(if (isSelected) accentColor.copy(alpha = 0.08f) else Color.Transparent)
            .pointerInput(layerId) {
                detectTapGestures { currentOnSelect() }
            }
            .pointerInput(layerId) {
                detectDragGestures(
                    onDragStart = { currentOnSelect() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        currentOnDragDelta(dragAmount.x / currentCanvasW, dragAmount.y / currentCanvasH)
                    }
                )
            }
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .background(accentColor.copy(alpha = 0.85f))
                .padding(horizontal = 4.dp, vertical = 1.dp)
        )

        // Bottom-right resize handle
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(34.dp)
                .background(accentColor, RoundedCornerShape(topStart = 8.dp))
                .pointerInput(layerId) {
                    detectDragGestures(
                        onDragStart = { currentOnSelect() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            currentOnResizeDelta(dragAmount.x / currentCanvasW, dragAmount.y / currentCanvasH)
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Text("↘", color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * Right-side inspector panel for the Scene Editor.
 */
@Composable
fun SceneEditorInspector(
    state: AppStreamState,
    selectedLayerId: String?,
    onSelectLayer: (String?) -> Unit,
    onUpdateScene: (StreamScene) -> Unit,
    onAddScene: (StreamScene) -> Unit,
    onDeleteScene: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scene = state.activeScene
    var sceneName by remember(scene.id) { mutableStateOf(scene.name) }

    Column(
        modifier = modifier
            .background(Color(0xFF161B22), RoundedCornerShape(8.dp))
            .padding(10.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Scene Editor", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White)
            Button(onClick = onDone, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF238636))) {
                Text("Done", fontSize = 12.sp)
            }
        }

        // Scene name + New / Delete
        OutlinedTextField(
            value = sceneName,
            onValueChange = {
                sceneName = it
                onUpdateScene(scene.copy(name = it))
            },
            label = { Text("Scene Name", fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = {
                    val next = scene.copy(
                        id = "sc_${System.currentTimeMillis() % 100000}",
                        name = "Scene ${state.scenes.size + 1}"
                    )
                    onAddScene(next)
                },
                modifier = Modifier.weight(1f)
            ) { Text("+ New", fontSize = 11.sp) }

            OutlinedButton(
                onClick = { onDeleteScene(scene.id) },
                enabled = state.scenes.size > 1,
                modifier = Modifier.weight(1f)
            ) { Text("Delete", fontSize = 11.sp) }
        }

        HorizontalDivider(color = Color(0xFF30363D))

        // Add Layer Buttons
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                onClick = {
                    val cam = SceneCameraLayer(
                        source = CameraSourceId.USB_1,
                        x = 0.05f,
                        y = 0.05f,
                        w = 0.35f,
                        h = 0.35f
                    )
                    onUpdateScene(scene.copy(cameras = scene.cameras + cam))
                    onSelectLayer(cam.id)
                },
                modifier = Modifier.weight(1f)
            ) { Text("+ Camera", fontSize = 11.sp) }

            Button(
                onClick = {
                    if (scene.overlays.size < GlCompositor.MAX_OVERLAYS) {
                        val ov = SceneOverlayLayer(
                            name = "HTML ${scene.overlays.size + 1}",
                            url = "",
                            x = 0.05f,
                            y = 0.05f,
                            w = 0.4f,
                            h = 0.4f
                        )
                        onUpdateScene(scene.copy(overlays = scene.overlays + ov))
                        onSelectLayer(ov.id)
                    }
                },
                enabled = scene.overlays.size < GlCompositor.MAX_OVERLAYS,
                modifier = Modifier.weight(1f)
            ) { Text("+ HTML", fontSize = 11.sp) }
        }

        // Layer List
        Text("Layers (tap to select, drag on preview)", color = Color(0xFF8B949E), fontSize = 11.sp)
        scene.cameras.forEachIndexed { idx, cam ->
            LayerRow(
                title = "CAM ${cam.source.name}",
                selected = cam.id == selectedLayerId,
                visible = cam.visible,
                onSelect = { onSelectLayer(cam.id) },
                onToggleVisible = {
                    onUpdateScene(scene.copy(cameras = scene.cameras.map {
                        if (it.id == cam.id) it.copy(visible = !it.visible) else it
                    }))
                },
                onMoveUp = {
                    if (idx < scene.cameras.lastIndex) {
                        val list = scene.cameras.toMutableList()
                        val item = list.removeAt(idx)
                        list.add(idx + 1, item)
                        onUpdateScene(scene.copy(cameras = list))
                    }
                },
                onDelete = {
                    onUpdateScene(scene.copy(cameras = scene.cameras.filterNot { it.id == cam.id }))
                    if (selectedLayerId == cam.id) onSelectLayer(null)
                }
            )
        }
        scene.overlays.forEachIndexed { idx, ov ->
            LayerRow(
                title = "HTML: ${ov.name}",
                selected = ov.id == selectedLayerId,
                visible = ov.visible,
                onSelect = { onSelectLayer(ov.id) },
                onToggleVisible = {
                    onUpdateScene(scene.copy(overlays = scene.overlays.map {
                        if (it.id == ov.id) it.copy(visible = !it.visible) else it
                    }))
                },
                onMoveUp = {
                    if (idx < scene.overlays.lastIndex) {
                        val list = scene.overlays.toMutableList()
                        val item = list.removeAt(idx)
                        list.add(idx + 1, item)
                        onUpdateScene(scene.copy(overlays = list))
                    }
                },
                onDelete = {
                    onUpdateScene(scene.copy(overlays = scene.overlays.filterNot { it.id == ov.id }))
                    if (selectedLayerId == ov.id) onSelectLayer(null)
                }
            )
        }

        // Selected Layer Properties
        val selCam = scene.cameras.firstOrNull { it.id == selectedLayerId }
        val selOv = scene.overlays.firstOrNull { it.id == selectedLayerId }

        if (selCam != null) {
            HorizontalDivider(color = Color(0xFF30363D))
            Text("Camera Properties", color = Color(0xFF58A6FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                CameraSourceId.entries.forEach { src ->
                    FilterChip(
                        selected = selCam.source == src,
                        onClick = {
                            onUpdateScene(scene.copy(cameras = scene.cameras.map {
                                if (it.id == selCam.id) it.copy(source = src) else it
                            }))
                        },
                        label = { Text(src.name, fontSize = 10.sp) }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ScaleMode.entries.forEach { mode ->
                    FilterChip(
                        selected = selCam.scaleMode == mode,
                        onClick = {
                            onUpdateScene(scene.copy(cameras = scene.cameras.map {
                                if (it.id == selCam.id) it.copy(scaleMode = mode) else it
                            }))
                        },
                        label = { Text(mode.name, fontSize = 10.sp) }
                    )
                }
                OutlinedButton(onClick = {
                    onUpdateScene(scene.copy(cameras = scene.cameras.map {
                        if (it.id == selCam.id) it.copy(rotationDeg = (it.rotationDeg + 90) % 360) else it
                    }))
                }) { Text("Rot ${selCam.rotationDeg}°", fontSize = 10.sp) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = selCam.flipH,
                    onClick = {
                        onUpdateScene(scene.copy(cameras = scene.cameras.map {
                            if (it.id == selCam.id) it.copy(flipH = !it.flipH) else it
                        }))
                    },
                    label = { Text("Mirror H", fontSize = 10.sp) }
                )
                FilterChip(
                    selected = selCam.flipV,
                    onClick = {
                        onUpdateScene(scene.copy(cameras = scene.cameras.map {
                            if (it.id == selCam.id) it.copy(flipV = !it.flipV) else it
                        }))
                    },
                    label = { Text("Flip V", fontSize = 10.sp) }
                )
            }
        }

        if (selOv != null) {
            HorizontalDivider(color = Color(0xFF30363D))
            Text("HTML Overlay Properties", color = Color(0xFF3FB950), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            var ovName by remember(selOv.id) { mutableStateOf(selOv.name) }
            var ovUrl by remember(selOv.id) { mutableStateOf(selOv.url) }
            OutlinedTextField(
                value = ovName,
                onValueChange = {
                    ovName = it
                    onUpdateScene(scene.copy(overlays = scene.overlays.map { o ->
                        if (o.id == selOv.id) o.copy(name = it) else o
                    }))
                },
                label = { Text("Label", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = ovUrl,
                onValueChange = {
                    ovUrl = it
                    onUpdateScene(scene.copy(overlays = scene.overlays.map { o ->
                        if (o.id == selOv.id) o.copy(url = it) else o
                    }))
                },
                label = { Text("HTML URL", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text("Opacity: ${(selOv.opacity * 100).toInt()}%", color = Color(0xFF8B949E), fontSize = 11.sp)
            Slider(
                value = selOv.opacity,
                onValueChange = { op ->
                    onUpdateScene(scene.copy(overlays = scene.overlays.map { o ->
                        if (o.id == selOv.id) o.copy(opacity = op) else o
                    }))
                }
            )
        }
    }
}

@Composable
private fun LayerRow(
    title: String,
    selected: Boolean,
    visible: Boolean,
    onSelect: () -> Unit,
    onToggleVisible: () -> Unit,
    onMoveUp: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        color = if (selected) Color(0xFF1F6FEB).copy(alpha = 0.25f) else Color(0xFF0D1117),
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TextButton(onClick = onSelect, modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                Text(title, color = Color.White, fontSize = 11.sp)
            }
            TextButton(onClick = onToggleVisible, contentPadding = PaddingValues(2.dp)) {
                Text(if (visible) "ON" else "OFF", fontSize = 10.sp)
            }
            TextButton(onClick = onMoveUp, contentPadding = PaddingValues(2.dp)) {
                Text("▲", fontSize = 10.sp)
            }
            TextButton(onClick = onDelete, contentPadding = PaddingValues(2.dp)) {
                Text("✕", color = Color(0xFFF85149), fontSize = 10.sp)
            }
        }
    }
}
