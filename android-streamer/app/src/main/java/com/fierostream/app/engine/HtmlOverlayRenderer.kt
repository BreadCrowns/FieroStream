package com.fierostream.app.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Renders a transparent WebView directly onto a Surface via lockHardwareCanvas(),
 * avoiding VirtualDisplay/Presentation BadTokenException when running inside a Service.
 */
class HtmlOverlayRenderer(
    private val context: Context,
    private val width: Int = 1920,
    private val height: Int = 1080
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var targetSurface: Surface? = null
    private val running = AtomicBoolean(false)

    @SuppressLint("SetJavaScriptEnabled")
    fun start(surface: Surface, initialUrl: String = "") {
        targetSurface = surface
        running.set(true)
        mainHandler.post {
            try {
                val wv = WebView(context).apply {
                    setBackgroundColor(Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    settings.mediaPlaybackRequiresUserGesture = false
                    webViewClient = WebViewClient()

                    val wSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
                    val hSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                    measure(wSpec, hSpec)
                    layout(0, 0, width, height)

                    if (initialUrl.isNotBlank()) {
                        loadUrl(initialUrl)
                    } else {
                        loadDataWithBaseURL(
                            null,
                            "<html><body style='margin:0;background:transparent;'></body></html>",
                            "text/html",
                            "utf-8",
                            null
                        )
                    }
                }
                webView = wv
                scheduleDrawLoop()
            } catch (_: Exception) {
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
        if (!surface.isValid) return
        try {
            val canvas = surface.lockHardwareCanvas()
            try {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                wv.draw(canvas)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
        } catch (_: Exception) {
        }
    }

    fun loadUrl(url: String) {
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
            webView?.destroy()
            webView = null
            targetSurface = null
        }
    }
}
