package com.fierostream.app.engine

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/**
 * Renders a hardware-accelerated transparent WebView into an offscreen VirtualDisplay -> Surface,
 * which feeds directly into the OpenGL ES compositor's overlay texture.
 */
class HtmlOverlayRenderer(
    private val context: Context,
    private val width: Int = 1920,
    private val height: Int = 1080
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: OverlayPresentation? = null
    private var currentUrl: String = ""

    fun start(targetSurface: Surface, initialUrl: String = "") {
        currentUrl = initialUrl
        mainHandler.post {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            virtualDisplay = dm.createVirtualDisplay(
                "FieroHtmlOverlay",
                width,
                height,
                320,
                targetSurface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
            val display = virtualDisplay?.display ?: return@post
            presentation = OverlayPresentation(context, display, initialUrl).apply {
                show()
            }
        }
    }

    fun loadUrl(url: String) {
        currentUrl = url
        mainHandler.post {
            presentation?.loadUrl(url)
        }
    }

    fun reload() {
        mainHandler.post {
            presentation?.reload()
        }
    }

    fun pushDirectorData(jsonPayload: String) {
        mainHandler.post {
            val safe = JSONObject.quote(jsonPayload)
            presentation?.evalJs("if (window.onDirectorData) { window.onDirectorData(JSON.parse($safe)); }")
        }
    }

    fun release() {
        mainHandler.post {
            presentation?.dismiss()
            presentation = null
            virtualDisplay?.release()
            virtualDisplay = null
        }
    }

    private class OverlayPresentation(
        outerContext: Context,
        display: android.view.Display,
        private val initialUrl: String
    ) : Presentation(outerContext, display) {

        private var webView: WebView? = null

        @SuppressLint("SetJavaScriptEnabled")
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.setBackgroundDrawableResource(android.R.color.transparent)

            webView = WebView(context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = WebViewClient()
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
            setContentView(webView!!)
        }

        fun loadUrl(url: String) {
            if (url.isBlank()) {
                webView?.loadDataWithBaseURL(
                    null,
                    "<html><body style='margin:0;background:transparent;'></body></html>",
                    "text/html",
                    "utf-8",
                    null
                )
            } else {
                webView?.loadUrl(url)
            }
        }

        fun reload() {
            webView?.reload()
        }

        fun evalJs(script: String) {
            webView?.evaluateJavascript(script, null)
        }

        override fun onStop() {
            webView?.destroy()
            webView = null
            super.onStop()
        }
    }
}
