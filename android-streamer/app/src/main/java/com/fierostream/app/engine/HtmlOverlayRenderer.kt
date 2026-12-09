package com.fierostream.app.engine

import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.webkit.WebView
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Composites up to 3 Window-hosted WebViews onto the GL overlay Surfaces via lockHardwareCanvas().
 */
class HtmlOverlayRenderer(
    private val context: Context,
    private val width: Int = 1920,
    private val height: Int = 1080
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val webViews = arrayOfNulls<WebView>(GlCompositor.MAX_OVERLAYS)
    private var targetSurfaces: List<Surface> = emptyList()
    private val running = AtomicBoolean(false)
    @Volatile private var drawIntervalMs = 33L
    @Volatile private var paused = false

    fun setDrawIntervalMs(ms: Long) {
        drawIntervalMs = ms.coerceIn(33L, 2000L)
    }

    fun setPaused(isPaused: Boolean) {
        paused = isPaused
    }

    fun start(surfaces: List<Surface>) {
        targetSurfaces = surfaces
        running.set(true)
        mainHandler.post { scheduleDrawLoop() }
    }

    fun attachWebView(slot: Int, wv: WebView?) {
        if (slot in webViews.indices) {
            webViews[slot] = wv
        }
    }

    private fun scheduleDrawLoop() {
        if (!running.get()) return
        mainHandler.postDelayed({
            if (!running.get()) return@postDelayed
            if (!paused) {
                drawAllToSurfaces()
            }
            scheduleDrawLoop()
        }, drawIntervalMs)
    }

    private fun drawAllToSurfaces() {
        for (i in 0 until GlCompositor.MAX_OVERLAYS) {
            val surface = targetSurfaces.getOrNull(i) ?: continue
            val wv = webViews[i] ?: continue
            if (!surface.isValid || wv.width <= 0 || wv.height <= 0) continue
            try {
                val canvas = surface.lockHardwareCanvas()
                try {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    val sx = width.toFloat() / wv.width.toFloat()
                    val sy = height.toFloat() / wv.height.toFloat()
                    canvas.scale(sx, sy)
                    wv.draw(canvas)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
            } catch (_: Exception) {
            }
        }
    }

    fun reloadAll() {
        mainHandler.post {
            webViews.forEach { it?.reload() }
        }
    }

    fun pushDirectorData(jsonPayload: String) {
        mainHandler.post {
            val safe = JSONObject.quote(jsonPayload)
            val script = "if (window.onDirectorData) { window.onDirectorData(JSON.parse($safe)); }"
            webViews.forEach { it?.evaluateJavascript(script, null) }
        }
    }

    fun release() {
        running.set(false)
        mainHandler.post {
            for (i in webViews.indices) webViews[i] = null
            targetSurfaces = emptyList()
        }
    }
}
