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
    private var lastOverlayWebView: android.webkit.WebView? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as FieroStreamService.LocalBinder
            val svc = binder.getService()
            streamService = svc
            lastPreviewSurface?.let { svc.setPreviewSurface(it) }
            lastOverlayWebView?.let { svc.attachOverlayWebView(it) }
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
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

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
                    onOverlayWebViewReady = { wv ->
                        lastOverlayWebView = wv
                        svc?.attachOverlayWebView(wv)
                    },
                    onLayoutSelected = { svc?.setLayout(it) },
                    onToggleScaleMode = {
                        val next = if (state.scaleMode == com.fierostream.app.engine.ScaleMode.FILL) {
                            com.fierostream.app.engine.ScaleMode.FIT
                        } else {
                            com.fierostream.app.engine.ScaleMode.FILL
                        }
                        svc?.setScaleMode(next)
                    },
                    onTogglePhoneLens = { svc?.togglePhoneLens() },
                    onRotatePhoneCam = {
                        val cur = state.transforms[com.fierostream.app.engine.CameraSourceId.PHONE]
                            ?: com.fierostream.app.engine.CameraTransform()
                        svc?.setCameraTransform(
                            com.fierostream.app.engine.CameraSourceId.PHONE,
                            cur.copy(rotationDeg = (cur.rotationDeg + 90) % 360)
                        )
                    },
                    onRadioSourceSelected = { src ->
                        svc?.updateAudioConfig(state.audio.copy(radioSource = src))
                    },
                    onToggleStream = {
                        if (state.stats.isStreaming) svc?.stopStreaming() else svc?.startStreaming()
                    },
                    onToggleRecord = { svc?.toggleRecording() },
                    onUpdateTelemetry = { telCfg -> svc?.updateTelemetryConfig(telCfg) },
                    onToggleOverlay = {
                        svc?.updateOverlay(visible = !state.overlay.visible)
                    },
                    onSaveConfig = { cfg, overlayUrl, telCfg ->
                        svc?.updateStreamConfig(cfg)
                        svc?.updateOverlay(url = overlayUrl)
                        svc?.updateTelemetryConfig(telCfg)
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
