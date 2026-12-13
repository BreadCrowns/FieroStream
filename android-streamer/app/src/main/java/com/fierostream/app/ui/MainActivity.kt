package com.fierostream.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fierostream.app.engine.AppStreamState
import com.fierostream.app.engine.FieroStreamService
import com.fierostream.app.engine.RemoteLogReporter
import java.io.File

class MainActivity : ComponentActivity() {

    private var streamService by mutableStateOf<FieroStreamService?>(null)
    private var lastPreviewSurface: android.view.Surface? = null
    private val lastOverlayWebViews = arrayOfNulls<android.webkit.WebView>(com.fierostream.app.engine.GlCompositor.MAX_OVERLAYS)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as FieroStreamService.LocalBinder
            val svc = binder.getService()
            streamService = svc
            lastPreviewSurface?.let { svc.setPreviewSurface(it) }
            lastOverlayWebViews.forEachIndexed { idx, wv ->
                if (wv != null) svc.attachOverlayWebView(idx, wv)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            streamService = null
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        RemoteLogReporter.i(
            "MainActivity",
            "Permissions result: cam=${granted[Manifest.permission.CAMERA]} mic=${granted[Manifest.permission.RECORD_AUDIO]}"
        )
        applyImmersiveFullscreen()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveFullscreen()

        val crashFile = File(filesDir, "last_crash.txt")
        val previousCrash = if (crashFile.exists()) crashFile.readText() else null
        if (previousCrash != null) {
            RemoteLogReporter.sendCrash(previousCrash)
            showCrashScreen(crashFile, previousCrash)
            return
        }

        RemoteLogReporter.i("MainActivity", "App launched (v0.1.4)")
        launchNormalUi()
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        window.decorView.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.let { ic ->
                    ic.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    ic.hide(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
                }
            } else {
                val controller = WindowInsetsControllerCompat(window, window.decorView)
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    private fun setScreenDim(dim: Boolean) {
        val lp = window.attributes
        lp.screenBrightness = if (dim) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun showCrashScreen(crashFile: File, trace: String) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D1117"))
            setPadding(36, 36, 36, 36)
        }
        val title = TextView(this).apply {
            text = "FieroStream Crash Log"
            setTextColor(Color.parseColor("#F85149"))
            textSize = 18f
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 16, 0, 16)
        }
        val copyBtn = Button(this).apply {
            text = "Copy Log"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("FieroStream Crash", trace))
                Toast.makeText(this@MainActivity, "Copied crash log", Toast.LENGTH_SHORT).show()
            }
        }
        val retryBtn = Button(this).apply {
            text = "Clear & Retry"
            setOnClickListener {
                crashFile.delete()
                launchNormalUi()
            }
        }
        btnRow.addView(copyBtn)
        btnRow.addView(retryBtn)

        val scroll = ScrollView(this)
        val body = TextView(this).apply {
            text = trace
            setTextColor(Color.parseColor("#E6EDF3"))
            textSize = 12f
        }
        scroll.addView(body)

        root.addView(title)
        root.addView(btnRow)
        root.addView(scroll)
        setContentView(root)
    }

    private fun launchNormalUi() {
        val perms = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()

        permissionLauncher.launch(perms)
        // Re-bind if FieroStreamService is already running in the background
        bindService(Intent(this, FieroStreamService::class.java), serviceConnection, 0)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val svc = streamService
                val state by (svc?.state?.collectAsState() ?: rememberDefaultState())
                FieroStreamScreen(
                    state = state,
                    engineRunning = svc != null,
                    onStartEngine = { startAndBindService() },
                    onEnableUsbCams = { svc?.enableUsbCameras() },
                    onTestLogServer = {
                        RemoteLogReporter.i("MainActivity", "Manual test ping from Pixel 10 Pro XL")
                        Thread { RemoteLogReporter.flush() }.start()
                    },
                    onSurfaceAvailable = { surf ->
                        lastPreviewSurface = surf
                        svc?.setPreviewSurface(surf)
                    },
                    onOverlayWebViewReady = { slot, wv ->
                        if (slot in lastOverlayWebViews.indices) lastOverlayWebViews[slot] = wv
                        svc?.attachOverlayWebView(slot, wv)
                    },
                    onSelectScene = { svc?.selectScene(it) },
                    onUpdateScene = { svc?.updateScene(it) },
                    onAddScene = { svc?.addScene(it) },
                    onDeleteScene = { svc?.deleteScene(it) },
                    onTogglePhoneLens = { svc?.togglePhoneLens() },
                    onSetPhoneZoom = { svc?.setPhoneZoom(it) },
                    onRadioSourceSelected = { src ->
                        svc?.updateAudioConfig(state.audio.copy(radioSource = src))
                    },
                    onToggleStream = {
                        if (state.stats.isStreaming) svc?.stopStreaming() else svc?.startStreaming()
                    },
                    onToggleRecord = { svc?.toggleRecording() },
                    onUpdateTelemetry = { telCfg -> svc?.updateTelemetryConfig(telCfg) },
                    onToggleOverlays = {
                        svc?.setOverlaysEnabled(!state.overlaysEnabled)
                    },
                    onUpdateAutoDirector = { ad -> svc?.updateAutoDirector(ad) },
                    onResumeAutoDirector = { svc?.resumeAutoDirector() },
                    onSetCurtain = { active ->
                        setScreenDim(active)
                        svc?.setCurtainActive(active)
                    },
                    onCalibrateImu = { facing -> svc?.calibrateImu(facing) },
                    onSaveConfig = { cfg, overlayUrl, telCfg, adCfg, resCfg ->
                        svc?.updateStreamConfig(cfg)
                        val cur = state.activeScene
                        val nextOverlays = if (cur.overlays.isEmpty() && overlayUrl.isNotBlank()) {
                            listOf(com.fierostream.app.engine.SceneOverlayLayer(url = overlayUrl))
                        } else {
                            cur.overlays.mapIndexed { idx, ov ->
                                if (idx == 0) ov.copy(url = overlayUrl) else ov
                            }
                        }
                        svc?.updateScene(cur.copy(overlays = nextOverlays))
                        svc?.updateTelemetryConfig(telCfg)
                        svc?.updateAutoDirector(adCfg)
                    },
                    onConnectDirector = { svc?.connectDirector() }
                )
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun rememberDefaultState() =
        androidx.compose.runtime.remember { mutableStateOf(AppStreamState()) }

    private fun startAndBindService() {
        val intent = Intent(this, FieroStreamService::class.java)
        startForegroundService(intent)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onDestroy() {
        if (streamService != null) {
            unbindService(serviceConnection)
        }
        super.onDestroy()
    }
}
