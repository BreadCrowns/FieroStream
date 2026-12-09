package com.fierostream.app.engine

import android.content.Context
import org.json.JSONObject

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("fierostream_prefs", Context.MODE_PRIVATE)

    fun loadState(): AppStreamState {
        val raw = prefs.getString("state_json", null) ?: return AppStreamState()
        return try {
            val j = JSONObject(raw)
            val cfgJ = j.optJSONObject("config") ?: JSONObject()
            val ovJ = j.optJSONObject("overlay") ?: JSONObject()
            val audJ = j.optJSONObject("audio") ?: JSONObject()
            val telJ = j.optJSONObject("telemetry") ?: JSONObject()
            val trJ = j.optJSONObject("transforms") ?: JSONObject()

            val transforms = mutableMapOf<CameraSourceId, CameraTransform>()
            for (cam in CameraSourceId.entries) {
                val cj = trJ.optJSONObject(cam.name)
                val defRot = if (cam == CameraSourceId.PHONE) 90 else 0
                transforms[cam] = CameraTransform(
                    rotationDeg = cj?.optInt("rot", defRot) ?: defRot,
                    flipH = cj?.optBoolean("flipH", false) ?: false,
                    flipV = cj?.optBoolean("flipV", false) ?: false
                )
            }

            AppStreamState(
                layout = runCatching { LayoutPreset.valueOf(j.optString("layout", "PIP_1")) }
                    .getOrDefault(LayoutPreset.PIP_1),
                scaleMode = runCatching { ScaleMode.valueOf(j.optString("scaleMode", "FILL")) }
                    .getOrDefault(ScaleMode.FILL),
                transforms = transforms,
                overlay = OverlayConfig(
                    url = ovJ.optString("url", ""),
                    visible = ovJ.optBoolean("visible", true),
                    opacity = ovJ.optDouble("opacity", 1.0).toFloat()
                ),
                audio = AudioMixConfig(
                    radioSource = runCatching {
                        RadioInputSource.valueOf(audJ.optString("radioSource", "NONE"))
                    }.getOrDefault(RadioInputSource.NONE),
                    radioGain = audJ.optDouble("radioGain", 1.0).toFloat(),
                    radioMuted = audJ.optBoolean("radioMuted", false),
                    micGain = audJ.optDouble("micGain", 0.7).toFloat(),
                    micMuted = audJ.optBoolean("micMuted", false)
                ),
                telemetry = TelemetryConfig(
                    enabled = telJ.optBoolean("enabled", false),
                    cloudflareWorkerUrl = telJ.optString("cloudflareWorkerUrl", ""),
                    deviceId = telJ.optString("deviceId", "fiero-pixel10"),
                    mcuSource = runCatching {
                        McuInputSource.valueOf(telJ.optString("mcuSource", "NONE"))
                    }.getOrDefault(McuInputSource.NONE),
                    mcuBtDeviceName = telJ.optString("mcuBtDeviceName", "ESP32-Fiero")
                ),
                config = StreamConfig(
                    rtmpUrl = cfgJ.optString("rtmpUrl", "rtmps://a.rtmps.youtube.com/live2/"),
                    streamKey = cfgJ.optString("streamKey", ""),
                    directorWsUrl = cfgJ.optString("directorWsUrl", "ws://192.168.1.191:8080/ws"),
                    directorRoom = cfgJ.optString("directorRoom", "fiero-1"),
                    directorToken = cfgJ.optString("directorToken", "")
                )
            )
        } catch (_: Exception) {
            AppStreamState()
        }
    }

    fun saveState(state: AppStreamState) {
        try {
            val trJ = JSONObject()
            state.transforms.forEach { (cam, tr) ->
                trJ.put(cam.name, JSONObject().apply {
                    put("rot", tr.rotationDeg)
                    put("flipH", tr.flipH)
                    put("flipV", tr.flipV)
                })
            }

            val root = JSONObject().apply {
                put("layout", state.layout.name)
                put("scaleMode", state.scaleMode.name)
                put("transforms", trJ)
                put("overlay", JSONObject().apply {
                    put("url", state.overlay.url)
                    put("visible", state.overlay.visible)
                    put("opacity", state.overlay.opacity.toDouble())
                })
                put("audio", JSONObject().apply {
                    put("radioSource", state.audio.radioSource.name)
                    put("radioGain", state.audio.radioGain.toDouble())
                    put("radioMuted", state.audio.radioMuted)
                    put("micGain", state.audio.micGain.toDouble())
                    put("micMuted", state.audio.micMuted)
                })
                put("telemetry", JSONObject().apply {
                    put("enabled", state.telemetry.enabled)
                    put("cloudflareWorkerUrl", state.telemetry.cloudflareWorkerUrl)
                    put("deviceId", state.telemetry.deviceId)
                    put("mcuSource", state.telemetry.mcuSource.name)
                    put("mcuBtDeviceName", state.telemetry.mcuBtDeviceName)
                })
                put("config", JSONObject().apply {
                    put("rtmpUrl", state.config.rtmpUrl)
                    put("streamKey", state.config.streamKey)
                    put("directorWsUrl", state.config.directorWsUrl)
                    put("directorRoom", state.config.directorRoom)
                    put("directorToken", state.config.directorToken)
                })
            }
            prefs.edit().putString("state_json", root.toString()).apply()
        } catch (_: Exception) {
        }
    }
}
