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
 * Composites an attached Window-hosted WebView onto the GL overlay Surface via lockHardwareCanvas().
 */
class HtmlOverlayRenderer(
    private val context: Context,
    private val width: Int = 1920,
    private val height: Int = 1080
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var webView: WebView? = null
    @Volatile private var targetSurface: Surface? = null
    private val running = AtomicBoolean(false)
    private var pendingUrl: String = ""

    fun start(surface: Surface, initialUrl: String = "") {
        targetSurface = surface
        pendingUrl = initialUrl
        running.set(true)
        mainHandler.post {
            if (initialUrl.isNotBlank()) {
                webView?.loadUrl(initialUrl)
            }
            scheduleDrawLoop()
        }
    }

    fun attachWebView(wv: WebView?) {
        webView = wv
        if (wv != null && pendingUrl.isNotBlank()) {
            mainHandler.post {
                if (wv.url != pendingUrl) {
                    wv.loadUrl(pendingUrl)
                }
            }
        }
    }

    private fun scheduleDrawLoop() {
        if (!running.get()) return
        mainHandler.postDelayed({
            if (!running.get()) return@postDelayed
            drawWebViewToSurface()
            scheduleDrawLoop()
        }, 33L)
    }

    private fun drawWebViewToSurface() {
        val surface = targetSurface ?: return
        val wv = webView ?: return
        if (!surface.isValid || wv.width <= 0 || wv.height <= 0) return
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

    fun loadUrl(url: String) {
        pendingUrl = url
        mainHandler.post {
            val wv = webView ?: return@post
            if (url.isBlank()) {
                wv.loadDataWithBaseURL(
                    null,
                    "<html><body style='margin:0;background:transparent;'></body></html>",
                    "text/html",
                    "utf-8",
                    null
                )
            } else {
                RemoteLogReporter.i("HtmlOverlayRenderer", "Loading URL: $url")
                wv.loadUrl(url)
            }
        }
    }

    fun reload() {
        mainHandler.post {
            webView?.reload()
        }
    }

    fun pushDirectorData(jsonPayload: String) {
        mainHandler.post {
            val safe = JSONObject.quote(jsonPayload)
            webView?.evaluateJavascript(
                "if (window.onDirectorData) { window.onDirectorData(JSON.parse($safe)); }",
                null
            )
        }
    }

    fun release() {
        running.set(false)
        mainHandler.post {
            webView = null
            targetSurface = null
        }
    }
}
