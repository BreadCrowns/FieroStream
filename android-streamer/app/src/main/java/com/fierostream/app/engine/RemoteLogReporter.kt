package com.fierostream.app.engine

import android.os.Build
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Buffers app logs and crash reports and publishes them to director-server (/api/logs)
 * so issues can be diagnosed remotely without ADB.
 */
object RemoteLogReporter {
    private const val DEFAULT_LOG_URL = "http://192.168.1.191:8080/api/logs"

    @Volatile
    var logEndpointUrl: String = DEFAULT_LOG_URL
    @Volatile
    var room: String = "fiero-1"

    private val queue = ConcurrentLinkedQueue<JSONObject>()
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    init {
        executor.scheduleWithFixedDelay({ flush() }, 2, 2, TimeUnit.SECONDS)
    }

    fun updateFromDirectorWs(wsUrl: String, roomId: String) {
        room = roomId.ifBlank { "fiero-1" }
        val trimmed = wsUrl.trim()
        if (trimmed.isBlank()) return
        val httpBase = trimmed
            .replaceFirst("wss://", "https://")
            .replaceFirst("ws://", "http://")
            .replace(Regex("/ws.*$"), "")
            .trimEnd('/')
        logEndpointUrl = "$httpBase/api/logs"
    }

    fun i(tag: String, msg: String) {
        Log.i(tag, msg)
        enqueue("INFO", tag, msg)
    }

    fun step(tag: String, msg: String) {
        Log.i(tag, msg)
        enqueue("STEP", tag, msg)
        val t = Thread { flush() }
        t.start()
        runCatching { t.join(800) }
    }

    fun w(tag: String, msg: String, tr: Throwable? = null) {
        Log.w(tag, msg, tr)
        val full = if (tr != null) "$msg\n${tr.stackTraceToString()}" else msg
        enqueue("WARN", tag, full)
    }

    fun e(tag: String, msg: String, tr: Throwable? = null) {
        Log.e(tag, msg, tr)
        val full = if (tr != null) "$msg\n${tr.stackTraceToString()}" else msg
        enqueue("ERROR", tag, full)
        executor.execute { flush() }
    }

    fun sendCrash(stackTrace: String) {
        enqueue("CRASH", "UncaughtException", stackTrace)
        val t = Thread { flush() }
        t.start()
        runCatching { t.join(2500) }
    }

    private fun enqueue(level: String, tag: String, msg: String) {
        if (queue.size > 300) queue.poll()
        queue.offer(JSONObject().apply {
            put("ts", System.currentTimeMillis())
            put("level", level)
            put("tag", tag)
            put("message", msg)
        })
    }

    fun flush() {
        if (queue.isEmpty()) return
        val arr = JSONArray()
        while (true) {
            val item = queue.poll() ?: break
            arr.put(item)
            if (arr.length() >= 50) break
        }
        if (arr.length() == 0) return

        val payload = JSONObject().apply {
            put("device", "${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
            put("room", room)
            put("entries", arr)
        }.toString()

        try {
            val req = Request.Builder()
                .url(logEndpointUrl)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(req).execute().close()
        } catch (_: Exception) {
            // Best-effort; drop if server unreachable
        }
    }
}
