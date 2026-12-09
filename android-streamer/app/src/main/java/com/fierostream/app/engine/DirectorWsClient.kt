package com.fierostream.app.engine

import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class DirectorWsClient(
    private val onConnectionChanged: (Boolean) -> Unit,
    private val onCommand: (JSONObject) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var currentUrl: String = ""

    fun connect(wsBaseUrl: String, room: String, token: String = "") {
        disconnect()
        val sep = if (wsBaseUrl.contains("?")) "&" else "?"
        val encRoom = URLEncoder.encode(room, "UTF-8")
        val encToken = URLEncoder.encode(token, "UTF-8")
        currentUrl = "$wsBaseUrl${sep}role=streamer&room=$encRoom&token=$encToken"

        val req = Request.Builder().url(currentUrl).build()
        webSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i("DirectorWsClient", "Connected to $currentUrl")
                onConnectionChanged(true)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    onCommand(json)
                } catch (e: Exception) {
                    Log.w("DirectorWsClient", "Bad JSON command: $text", e)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onConnectionChanged(false)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w("DirectorWsClient", "WebSocket failure: ${t.message}")
                onConnectionChanged(false)
            }
        })
    }

    fun sendStats(stats: StreamStats) {
        val obj = JSONObject().apply {
            put("type", "stats")
            put("data", JSONObject().apply {
                put("isStreaming", stats.isStreaming)
                put("isRecording", stats.isRecording)
                put("bitrateKbps", stats.bitrateKbps)
                put("fps", stats.fps)
                put("batteryPct", stats.batteryPct)
                put("tempC", stats.tempC.toDouble())
                put("usbCam1Connected", stats.usbCam1Connected)
                put("usbCam2Connected", stats.usbCam2Connected)
                put("radioActive", stats.radioActive)
                put("rtmpStatus", stats.rtmpStatus)
                put("telemetryActive", stats.telemetryActive)
                put("speedMph", stats.speedMph.toDouble())
                put("mcuConnected", stats.mcuConnected)
                put("telemetryStatus", stats.telemetryStatus)
                put("telemetryPacketsSent", stats.telemetryPacketsSent)
                put("thermalLevel", stats.thermalLevel)
                put("isPlugged", stats.isPlugged)
                put("chargeCurrentMa", stats.chargeCurrentMa)
                put("autoDirectorStatus", stats.autoDirectorStatus)
            })
        }
        webSocket?.send(obj.toString())
    }

    fun sendStateUpdate(state: AppStreamState) {
        val firstOv = state.activeScene.overlays.firstOrNull()
        val scenesArr = org.json.JSONArray()
        state.scenes.forEach { sc ->
            scenesArr.put(JSONObject().apply {
                put("id", sc.id)
                put("name", sc.name)
            })
        }
        val obj = JSONObject().apply {
            put("type", "state_update")
            put("data", JSONObject().apply {
                put("layout", state.activeScene.name)
                put("activeSceneId", state.activeSceneId)
                put("scenes", scenesArr)
                put("autoDirectorStatus", state.stats.autoDirectorStatus)
                put("overlayUrl", firstOv?.url ?: "")
                put("overlayVisible", state.overlaysEnabled && (firstOv?.visible ?: false))
            })
        }
        webSocket?.send(obj.toString())
    }

    fun sendPreviewFrame(jpegBytes: ByteArray) {
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val obj = JSONObject().apply {
            put("type", "preview_frame")
            put("jpegBase64", b64)
        }
        webSocket?.send(obj.toString())
    }

    fun disconnect() {
        webSocket?.close(1000, "Closing")
        webSocket = null
        onConnectionChanged(false)
    }
}
