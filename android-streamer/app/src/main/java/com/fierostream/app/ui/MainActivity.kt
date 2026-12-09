package com.fierostream.app.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import com.fierostream.app.engine.AppStreamState
import com.fierostream.app.engine.FieroStreamService
import com.fierostream.app.engine.RemoteLogReporter
import java.io.File

class MainActivity : ComponentActivity() {

    private var streamService by mutableStateOf<FieroStreamService?>(null)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as FieroStreamService.LocalBinder
            streamService = binder.getService()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            streamService = null
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.CAMERA] == true &&
            granted[Manifest.permission.RECORD_AUDIO] == true
        ) {
            startAndBindService()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val crashFile = File(filesDir, "last_crash.txt")
        val previousCrash = if (crashFile.exists()) crashFile.readText() else null
        if (previousCrash != null) {
            RemoteLogReporter.sendCrash(previousCrash)
        }
        RemoteLogReporter.i("MainActivity", "App launched (v0.1.2)")
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val trace = throwable.stackTraceToString()
            runCatching { crashFile.writeText(trace) }
            runCatching { RemoteLogReporter.sendCrash(trace) }
            prevHandler?.uncaughtException(thread, throwable)
        }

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

        if (previousCrash == null) {
            permissionLauncher.launch(perms)
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var crashText by androidx.compose.runtime.remember { mutableStateOf(previousCrash) }
                val svc = streamService
                val state by (svc?.state?.collectAsState() ?: rememberDefaultState())
                FieroStreamScreen(
                    state = state,
                    onSurfaceAvailable = { svc?.setPreviewSurface(it) },
                    onLayoutSelected = { svc?.setLayout(it) },
                    onTogglePhoneLens = { svc?.togglePhoneLens() },
                    onRadioSourceSelected = { src ->
                        svc?.updateAudioConfig(state.audio.copy(radioSource = src))
                    },
                    onToggleStream = {
                        if (state.stats.isStreaming) svc?.stopStreaming() else svc?.startStreaming()
                    },
                    onToggleRecord = { svc?.toggleRecording() },
                    onUpdateTelemetry = { telCfg -> svc?.updateTelemetryConfig(telCfg) },
                    onSaveConfig = { cfg, overlayUrl, telCfg ->
                        svc?.updateStreamConfig(cfg)
                        svc?.updateOverlay(url = overlayUrl)
                        svc?.updateTelemetryConfig(telCfg)
                    },
                    onConnectDirector = { svc?.connectDirector() }
                )

                if (crashText != null) {
                    AlertDialog(
                        onDismissRequest = {
                            crashFile.delete()
                            crashText = null
                            permissionLauncher.launch(perms)
                        },
                        title = { Text("Previous Crash Log") },
                        text = {
                            Text(
                                text = crashText ?: "",
                                fontSize = 11.sp,
                                modifier = Modifier.verticalScroll(rememberScrollState())
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                crashFile.delete()
                                crashText = null
                                permissionLauncher.launch(perms)
                            }) { Text("Continue") }
                        }
                    )
                }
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
