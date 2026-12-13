package com.fierostream.app.engine

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("fierostream_prefs", Context.MODE_PRIVATE)

    fun loadState(): AppStreamState {
        val raw = prefs.getString("state_json", null) ?: return AppStreamState()
        return try {
            val j = JSONObject(raw)
            val cfgJ = j.optJSONObject("config") ?: JSONObject()
            val audJ = j.optJSONObject("audio") ?: JSONObject()
            val telJ = j.optJSONObject("telemetry") ?: JSONObject()
            val adJ = j.optJSONObject("autoDirector") ?: JSONObject()
            val resJ = j.optJSONObject("resilience") ?: JSONObject()

            val scenesArr = j.optJSONArray("scenes")
            val scenes = if (scenesArr != null && scenesArr.length() > 0) {
                (0 until scenesArr.length()).mapNotNull { idx ->
                    parseScene(scenesArr.optJSONObject(idx))
                }.ifEmpty { defaultScenes() }
            } else {
                // Migrate legacy single overlay URL into default scenes if present
                val legacyUrl = j.optJSONObject("overlay")?.optString("url", "") ?: ""
                defaultScenes().map { sc ->
                    if (legacyUrl.isNotBlank() && sc.overlays.isNotEmpty()) {
                        sc.copy(overlays = listOf(sc.overlays.first().copy(url = legacyUrl)))
                    } else sc
                }
            }

            val activeId = j.optString("activeSceneId", scenes.first().id)
            val overlaysEnabled = j.optBoolean("overlaysEnabled", true)
            val phoneZoom = j.optDouble("phoneZoomRatio", 1.0).toFloat()

            AppStreamState(
                scenes = scenes,
                activeSceneId = if (scenes.any { it.id == activeId }) activeId else scenes.first().id,
                overlaysEnabled = overlaysEnabled,
                phoneZoomRatio = phoneZoom,
                audio = AudioMixConfig(
                    radioSource = runCatching {
                        RadioInputSource.valueOf(audJ.optString("radioSource", "NONE"))
                    }.getOrDefault(RadioInputSource.NONE),
                    radioGain = audJ.optDouble("radioGain", 1.0).toFloat(),
                    radioMuted = audJ.optBoolean("radioMuted", false),
                    micGain = audJ.optDouble("micGain", 0.7).toFloat(),
                    micMuted = audJ.optBoolean("micMuted", false),
                    autoDucking = audJ.optBoolean("autoDucking", true)
                ),
                autoDirector = AutoDirectorConfig(
                    enabled = adJ.optBoolean("enabled", false),
                    pitSceneId = adJ.optString("pitSceneId", "scene_full"),
                    trackSceneId = adJ.optString("trackSceneId", "scene_pip"),
                    pitSpeedMph = adJ.optDouble("pitSpeedMph", 5.0).toFloat(),
                    trackSpeedMph = adJ.optDouble("trackSpeedMph", 15.0).toFloat()
                ),
                resilience = ResilienceConfig(
                    adaptiveBitrate = resJ.optBoolean("adaptiveBitrate", true),
                    autoReconnect = resJ.optBoolean("autoReconnect", true),
                    trackCurtainEnabled = resJ.optBoolean("trackCurtainEnabled", true),
                    ringBufferMaxGb = resJ.optInt("ringBufferMaxGb", 4)
                ),
                telemetry = TelemetryConfig(
                    enabled = telJ.optBoolean("enabled", false),
                    cloudflareWorkerUrl = telJ.optString(
                        "cloudflareWorkerUrl",
                        "https://race-telemetry-worker.bazarkoj.workers.dev/"
                    ).ifBlank { "https://race-telemetry-worker.bazarkoj.workers.dev/" },
                    deviceId = telJ.optString("deviceId", "fiero-pixel10"),
                    mcuSource = runCatching {
                        McuInputSource.valueOf(telJ.optString("mcuSource", "NONE"))
                    }.getOrDefault(McuInputSource.NONE),
                    mcuBtDeviceName = telJ.optString("mcuBtDeviceName", "ESP32-Fiero"),
                    imuCalibration = telJ.optJSONObject("imuCalibration")?.let { ic ->
                        ImuCalibration(
                            calibrated = ic.optBoolean("calibrated", false),
                            upX = ic.optDouble("upX", 0.0).toFloat(),
                            upY = ic.optDouble("upY", 1.0).toFloat(),
                            upZ = ic.optDouble("upZ", 0.0).toFloat(),
                            fwdX = ic.optDouble("fwdX", 0.0).toFloat(),
                            fwdY = ic.optDouble("fwdY", 0.0).toFloat(),
                            fwdZ = ic.optDouble("fwdZ", -1.0).toFloat()
                        )
                    } ?: ImuCalibration()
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

    private fun parseScene(sj: JSONObject?): StreamScene? {
        sj ?: return null
        val camsArr = sj.optJSONArray("cameras") ?: JSONArray()
        val cams = (0 until camsArr.length()).mapNotNull { i ->
            val cj = camsArr.optJSONObject(i) ?: return@mapNotNull null
            val src = runCatching { CameraSourceId.valueOf(cj.optString("source", "PHONE")) }
                .getOrDefault(CameraSourceId.PHONE)
            SceneCameraLayer(
                id = cj.optString("id", "cam_$i"),
                source = src,
                x = cj.optDouble("x", 0.0).toFloat(),
                y = cj.optDouble("y", 0.0).toFloat(),
                w = cj.optDouble("w", 1.0).toFloat(),
                h = cj.optDouble("h", 1.0).toFloat(),
                scaleMode = runCatching { ScaleMode.valueOf(cj.optString("scaleMode", "FILL")) }
                    .getOrDefault(ScaleMode.FILL),
                rotationDeg = cj.optInt("rotationDeg", if (src == CameraSourceId.PHONE) 90 else 0),
                flipH = cj.optBoolean("flipH", false),
                flipV = cj.optBoolean("flipV", false),
                visible = cj.optBoolean("visible", true)
            )
        }

        val ovArr = sj.optJSONArray("overlays") ?: JSONArray()
        val ovs = (0 until ovArr.length()).mapNotNull { i ->
            val oj = ovArr.optJSONObject(i) ?: return@mapNotNull null
            SceneOverlayLayer(
                id = oj.optString("id", "ov_$i"),
                name = oj.optString("name", "HTML Overlay"),
                url = oj.optString("url", ""),
                x = oj.optDouble("x", 0.0).toFloat(),
                y = oj.optDouble("y", 0.0).toFloat(),
                w = oj.optDouble("w", 1.0).toFloat(),
                h = oj.optDouble("h", 1.0).toFloat(),
                opacity = oj.optDouble("opacity", 1.0).toFloat(),
                visible = oj.optBoolean("visible", true)
            )
        }

        return StreamScene(
            id = sj.optString("id", "scene"),
            name = sj.optString("name", "Scene"),
            cameras = cams,
            overlays = ovs
        )
    }

    fun saveState(state: AppStreamState) {
        try {
            val scenesArr = JSONArray()
            state.scenes.forEach { sc ->
                val camsArr = JSONArray()
                sc.cameras.forEach { c ->
                    camsArr.put(JSONObject().apply {
                        put("id", c.id)
                        put("source", c.source.name)
                        put("x", c.x.toDouble())
                        put("y", c.y.toDouble())
                        put("w", c.w.toDouble())
                        put("h", c.h.toDouble())
                        put("scaleMode", c.scaleMode.name)
                        put("rotationDeg", c.rotationDeg)
                        put("flipH", c.flipH)
                        put("flipV", c.flipV)
                        put("visible", c.visible)
                    })
                }
                val ovArr = JSONArray()
                sc.overlays.forEach { o ->
                    ovArr.put(JSONObject().apply {
                        put("id", o.id)
                        put("name", o.name)
                        put("url", o.url)
                        put("x", o.x.toDouble())
                        put("y", o.y.toDouble())
                        put("w", o.w.toDouble())
                        put("h", o.h.toDouble())
                        put("opacity", o.opacity.toDouble())
                        put("visible", o.visible)
                    })
                }
                scenesArr.put(JSONObject().apply {
                    put("id", sc.id)
                    put("name", sc.name)
                    put("cameras", camsArr)
                    put("overlays", ovArr)
                })
            }

            val root = JSONObject().apply {
                put("scenes", scenesArr)
                put("activeSceneId", state.activeSceneId)
                put("overlaysEnabled", state.overlaysEnabled)
                put("phoneZoomRatio", state.phoneZoomRatio.toDouble())
                put("audio", JSONObject().apply {
                    put("radioSource", state.audio.radioSource.name)
                    put("radioGain", state.audio.radioGain.toDouble())
                    put("radioMuted", state.audio.radioMuted)
                    put("micGain", state.audio.micGain.toDouble())
                    put("micMuted", state.audio.micMuted)
                    put("autoDucking", state.audio.autoDucking)
                })
                put("autoDirector", JSONObject().apply {
                    put("enabled", state.autoDirector.enabled)
                    put("pitSceneId", state.autoDirector.pitSceneId)
                    put("trackSceneId", state.autoDirector.trackSceneId)
                    put("pitSpeedMph", state.autoDirector.pitSpeedMph.toDouble())
                    put("trackSpeedMph", state.autoDirector.trackSpeedMph.toDouble())
                })
                put("resilience", JSONObject().apply {
                    put("adaptiveBitrate", state.resilience.adaptiveBitrate)
                    put("autoReconnect", state.resilience.autoReconnect)
                    put("trackCurtainEnabled", state.resilience.trackCurtainEnabled)
                    put("ringBufferMaxGb", state.resilience.ringBufferMaxGb)
                })
                put("telemetry", JSONObject().apply {
                    put("enabled", state.telemetry.enabled)
                    put("cloudflareWorkerUrl", state.telemetry.cloudflareWorkerUrl)
                    put("deviceId", state.telemetry.deviceId)
                    put("mcuSource", state.telemetry.mcuSource.name)
                    put("mcuBtDeviceName", state.telemetry.mcuBtDeviceName)
                    put("imuCalibration", JSONObject().apply {
                        val ic = state.telemetry.imuCalibration
                        put("calibrated", ic.calibrated)
                        put("upX", ic.upX.toDouble())
                        put("upY", ic.upY.toDouble())
                        put("upZ", ic.upZ.toDouble())
                        put("fwdX", ic.fwdX.toDouble())
                        put("fwdY", ic.fwdY.toDouble())
                        put("fwdZ", ic.fwdZ.toDouble())
                    })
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
