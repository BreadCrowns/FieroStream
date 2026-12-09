package com.fierostream.app.engine

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileWriter
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Built-in Sensor Logger & Telemetry Broadcaster:
 * - Captures high-rate GPS (LocationManager) + Accelerometer + Gyroscope
 * - Ingests DIY microcontroller instrument-panel data (USB Serial or Bluetooth SPP)
 * - Logs Sensor Logger-formatted JSONL locally
 * - Broadcasts batched Sensor Logger JSON payloads to the Cloudflare Worker
 */
class TelemetryManager(
    private val context: Context,
    private val onTelemetryUpdate: (
        speedMph: Float,
        lat: Double,
        lon: Double,
        gLat: Float,
        gLon: Float,
        mcuConnected: Boolean,
        mcuLastJson: String,
        packetsSent: Int,
        status: String
    ) -> Unit,
    private val onOverlayData: (String) -> Unit
) : SensorEventListener, LocationListener {

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val configRef = AtomicReference(TelemetryConfig())
    private val running = AtomicBoolean(false)
    private val eventQueue = ConcurrentLinkedQueue<JSONObject>()

    private var flushThread: Thread? = null
    private var logWriter: FileWriter? = null
    private val mcuIngestor = McuSensorIngestor(
        context = context,
        onConnectionChanged = { connected ->
            mcuConnected = connected
            emitUpdate()
        },
        onPacket = { mcuJson ->
            handleMcuPacket(mcuJson)
        }
    )

    private var lastAccelNs = 0L
    private var lastGyroNs = 0L

    @Volatile private var speedMph = 0f
    @Volatile private var lat = 0.0
    @Volatile private var lon = 0.0
    @Volatile private var gLat = 0f
    @Volatile private var gLon = 0f
    @Volatile private var mcuConnected = false
    @Volatile private var mcuLastJson = ""
    @Volatile private var latestMcuObj: JSONObject? = null
    @Volatile private var packetsSent = 0
    @Volatile private var status = "OFF"

    fun updateConfig(cfg: TelemetryConfig) {
        val prev = configRef.getAndSet(cfg)
        if (cfg.enabled && !running.get()) {
            start()
        } else if (!cfg.enabled && running.get()) {
            stop()
        } else if (running.get() &&
            (prev.mcuSource != cfg.mcuSource ||
                prev.mcuBtDeviceName != cfg.mcuBtDeviceName ||
                prev.mcuBaudRate != cfg.mcuBaudRate)
        ) {
            mcuIngestor.start(cfg.mcuSource, cfg.mcuBtDeviceName, cfg.mcuBaudRate)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (running.getAndSet(true)) return
        val cfg = configRef.get()
        status = "ACTIVE"

        if (cfg.logToFile) {
            openLogFile()
        }

        try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    100L,
                    0f,
                    this,
                    Looper.getMainLooper()
                )
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    1000L,
                    0f,
                    this,
                    Looper.getMainLooper()
                )
            }
        } catch (e: Exception) {
            Log.w("TelemetryManager", "Location permission/provider error", e)
        }

        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }

        mcuIngestor.start(cfg.mcuSource, cfg.mcuBtDeviceName, cfg.mcuBaudRate)

        flushThread = Thread({
            while (running.get()) {
                val interval = configRef.get().broadcastIntervalMs.coerceIn(250L, 5000L)
                runCatching { Thread.sleep(interval) }
                if (!running.get()) break
                flushBatch()
            }
        }, "FieroTelemetryFlush").apply { start() }

        emitUpdate()
    }

    override fun onLocationChanged(location: Location) {
        if (!running.get()) return
        lat = location.latitude
        lon = location.longitude
        speedMph = location.speed * 2.23694f
        val timeNs = System.currentTimeMillis() * 1_000_000L

        val evt = JSONObject().apply {
            put("name", "location")
            put("time", timeNs)
            put("values", JSONObject().apply {
                put("latitude", location.latitude)
                put("longitude", location.longitude)
                put("speed", location.speed.toDouble()) // m/s (Sensor Logger standard)
                put("bearing", location.bearing.toDouble())
                put("altitude", location.altitude)
                put("accuracy", location.accuracy.toDouble())
            })
        }
        enqueueEvent(evt)
        emitUpdate()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!running.get()) return
        val nowNs = System.currentTimeMillis() * 1_000_000L

        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                if (nowNs - lastAccelNs < 50_000_000L) return // ~20 Hz cap
                lastAccelNs = nowNs
                gLat = event.values[0] / 9.80665f
                gLon = event.values[1] / 9.80665f
                val evt = JSONObject().apply {
                    put("name", "accelerometer")
                    put("time", nowNs)
                    put("values", JSONObject().apply {
                        put("x", event.values[0].toDouble())
                        put("y", event.values[1].toDouble())
                        put("z", event.values[2].toDouble())
                    })
                }
                enqueueEvent(evt)
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (nowNs - lastGyroNs < 50_000_000L) return
                lastGyroNs = nowNs
                val evt = JSONObject().apply {
                    put("name", "gyroscope")
                    put("time", nowNs)
                    put("values", JSONObject().apply {
                        put("x", event.values[0].toDouble())
                        put("y", event.values[1].toDouble())
                        put("z", event.values[2].toDouble())
                    })
                }
                enqueueEvent(evt)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun handleMcuPacket(mcuJson: JSONObject) {
        latestMcuObj = mcuJson
        mcuLastJson = mcuJson.toString()
        val nowNs = System.currentTimeMillis() * 1_000_000L
        val evt = JSONObject().apply {
            put("name", "instrument_panel")
            put("time", nowNs)
            put("values", mcuJson)
        }
        enqueueEvent(evt)
        emitUpdate()
    }

    private fun enqueueEvent(evt: JSONObject) {
        if (eventQueue.size > 1000) {
            eventQueue.poll()
        }
        eventQueue.offer(evt)
    }

    private fun flushBatch() {
        val cfg = configRef.get()
        val arr = JSONArray()
        while (true) {
            val item = eventQueue.poll() ?: break
            arr.put(item)
            if (arr.length() >= 200) break
        }
        if (arr.length() == 0) return

        val envelope = JSONObject().apply {
            put("deviceId", cfg.deviceId.ifBlank { "fiero-pixel10" })
            put("payload", arr)
        }
        val bodyStr = envelope.toString()

        if (cfg.logToFile) {
            try {
                logWriter?.write(bodyStr)
                logWriter?.write("\n")
                logWriter?.flush()
            } catch (e: Exception) {
                Log.w("TelemetryManager", "Log write failed", e)
            }
        }

        if (cfg.forwardToOverlay) {
            val overlayJson = JSONObject().apply {
                put("type", "telemetry")
                put("speedMph", speedMph.toDouble())
                put("lat", lat)
                put("lon", lon)
                put("gLat", gLat.toDouble())
                put("gLon", gLon.toDouble())
                latestMcuObj?.let { put("mcu", it) }
            }
            onOverlayData(overlayJson.toString())
        }

        val workerUrl = cfg.cloudflareWorkerUrl.trim()
        if (workerUrl.isNotBlank()) {
            try {
                val req = Request.Builder()
                    .url(workerUrl)
                    .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val respText = runCatching { resp.body?.string()?.take(120) }.getOrNull() ?: ""
                    if (resp.isSuccessful) {
                        packetsSent++
                        status = "OK (${resp.code})"
                        if (packetsSent == 1 || packetsSent % 10 == 0) {
                            RemoteLogReporter.i("TelemetryManager", "CF Worker OK (${resp.code}) sent=$packetsSent events=${arr.length()} $respText")
                        }
                    } else {
                        status = "ERR ${resp.code}"
                        RemoteLogReporter.w("TelemetryManager", "CF Worker ERR ${resp.code}: $respText")
                    }
                }
            } catch (e: Exception) {
                status = "NET ERR"
                RemoteLogReporter.w("TelemetryManager", "Worker POST failed: ${e.message}")
            }
            emitUpdate()
        }
    }

    private fun openLogFile() {
        try {
            val dir = File(context.getExternalFilesDir(null), "telemetry_logs").apply { mkdirs() }
            val file = File(dir, "fiero_sensor_${System.currentTimeMillis()}.jsonl")
            logWriter = FileWriter(file, true)
        } catch (e: Exception) {
            Log.w("TelemetryManager", "Failed to open log file", e)
        }
    }

    private fun emitUpdate() {
        onTelemetryUpdate(
            speedMph,
            lat,
            lon,
            gLat,
            gLon,
            mcuConnected,
            mcuLastJson,
            packetsSent,
            status
        )
    }

    fun stop() {
        running.set(false)
        mcuIngestor.stop()
        try {
            locationManager.removeUpdates(this)
        } catch (_: Exception) {
        }
        try {
            sensorManager.unregisterListener(this)
        } catch (_: Exception) {
        }
        flushThread?.interrupt()
        flushThread?.join(500)
        flushThread = null
        try {
            logWriter?.close()
        } catch (_: Exception) {
        }
        logWriter = null
        status = "OFF"
        emitUpdate()
    }
}
