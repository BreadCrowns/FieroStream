package com.fierostream.app.engine

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * OpenGL ES 2.0 compositor for 3 camera SurfaceTextures (Phone + 2x USB UVC)
 * plus 1 transparent WebView SurfaceTexture overlay.
 * Renders at fixed canvas size to both a MediaCodec encoder Surface and an optional local preview Surface.
 */
class GlCompositor(
    private val width: Int = 1920,
    private val height: Int = 1080,
    private val targetFps: Int = 30
) {
    private val thread = HandlerThread("FieroGlCompositor").apply { start() }
    private val handler = Handler(thread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null

    private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var pendingPreviewSurface: Surface? = null
    private var pendingEncoderSurface: Surface? = null
    private var eglInitialized = false

    private var programId = 0
    private var aPositionLoc = 0
    private var aTexCoordLoc = 0
    private var uTexMatrixLoc = 0
    private var uMvpMatrixLoc = 0
    private var uAlphaLoc = 0
    private var uTextureLoc = 0

    companion object {
        const val MAX_OVERLAYS = 3
        private const val TOTAL_TEXTURES = 3 + MAX_OVERLAYS
    }

    private val texIds = IntArray(TOTAL_TEXTURES)
    private val surfaceTextures = arrayOfNulls<SurfaceTexture>(TOTAL_TEXTURES)
    private val inputSurfaces = arrayOfNulls<Surface>(TOTAL_TEXTURES)
    private val texMatrices = Array(TOTAL_TEXTURES) { FloatArray(16).also { Matrix.setIdentityM(it, 0) } }
    private val srcWidths = intArrayOf(1280, 1280, 1280, width, width, width)
    private val srcHeights = intArrayOf(720, 720, 720, height, height, height)
    private var activeViewportW = width
    private var activeViewportH = height

    private val stateRef = AtomicReference(AppStreamState())
    private val running = AtomicBoolean(false)
    private val previewPaused = AtomicBoolean(false)
    @Volatile private var activeEncodeFps = targetFps
    private val snapshotRequested = AtomicBoolean(false)
    private var onSnapshotReady: ((ByteArray) -> Unit)? = null
    private var lastSnapshotTimeMs = 0L

    private val quadVertices: FloatBuffer = ByteBuffer
        .allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(
            floatArrayOf(
                // X, Y, U, V
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f
            )
        ).apply { position(0) }

    fun start(
        onSurfacesReady: (
            phone: SurfaceTexture,
            usb1: SurfaceTexture,
            usb2: SurfaceTexture,
            overlaySurfaces: List<Surface>
        ) -> Unit
    ) {
        handler.post {
            initEgl()
            eglInitialized = true
            pendingEncoderSurface?.let { attachEncoderSurface(it) }
            pendingPreviewSurface?.let { attachPreviewSurface(it) }
            initGlProgram()
            initTextures()
            running.set(true)
            onSurfacesReady(
                surfaceTextures[0]!!,
                surfaceTextures[1]!!,
                surfaceTextures[2]!!,
                (3 until TOTAL_TEXTURES).map { inputSurfaces[it]!! }
            )
            scheduleNextFrame()
        }
    }

    fun updateState(state: AppStreamState) {
        stateRef.set(state)
    }

    fun setPreviewSurface(surface: Surface?) {
        handler.post {
            pendingPreviewSurface = surface
            if (eglInitialized) {
                attachPreviewSurface(surface)
            }
        }
    }

    fun setEncoderSurface(surface: Surface?) {
        handler.post {
            pendingEncoderSurface = surface
            if (eglInitialized) {
                attachEncoderSurface(surface)
            }
        }
    }

    private fun attachPreviewSurface(surface: Surface?) {
        if (previewEglSurface != EGL14.EGL_NO_SURFACE && !previewPaused.get()) {
            EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
            previewEglSurface = EGL14.EGL_NO_SURFACE
        }
        if (surface != null && surface.isValid) {
            val attribs = intArrayOf(EGL14.EGL_NONE)
            previewEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, attribs, 0)
        }
    }

    private fun attachEncoderSurface(surface: Surface?) {
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            encoderEglSurface = EGL14.EGL_NO_SURFACE
        }
        if (surface != null && surface.isValid) {
            val attribs = intArrayOf(EGL14.EGL_NONE)
            encoderEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, attribs, 0)
        }
    }

    fun setSnapshotCallback(enabled: Boolean, callback: ((ByteArray) -> Unit)?) {
        snapshotRequested.set(enabled)
        onSnapshotReady = callback
    }

    fun setPreviewPaused(paused: Boolean) {
        previewPaused.set(paused)
    }

    fun setEncodeFps(fps: Int) {
        activeEncodeFps = fps.coerceIn(10, 60)
    }

    fun release() {
        running.set(false)
        handler.post {
            inputSurfaces.forEach { it?.release() }
            surfaceTextures.forEach { it?.release() }
            if (previewEglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
            if (encoderEglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            if (pbufferSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) EGL14.eglTerminate(eglDisplay)
            thread.quitSafely()
        }
    }

    private fun scheduleNextFrame() {
        if (!running.get()) return
        val frameIntervalMs = (1000L / activeEncodeFps.coerceAtLeast(10)).coerceAtLeast(16L)
        handler.postDelayed({
            if (!running.get()) return@postDelayed
            try {
                renderFrame()
            } catch (t: Throwable) {
                RemoteLogReporter.e("GlCompositor", "renderFrame error", t)
            }
            scheduleNextFrame()
        }, frameIntervalMs)
    }

    private fun renderFrame() {
        if (!EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)) return
        for (i in 0 until TOTAL_TEXTURES) {
            surfaceTextures[i]?.let { st ->
                runCatching {
                    st.updateTexImage()
                    st.getTransformMatrix(texMatrices[i])
                }
            }
        }

        val state = stateRef.get()
        val ptsNs = System.nanoTime()

        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            if (EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)) {
                activeViewportW = width
                activeViewportH = height
                GLES20.glViewport(0, 0, width, height)
                drawScene(state)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderEglSurface, ptsNs)
                EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface)
            }
        }

        if (previewEglSurface != EGL14.EGL_NO_SURFACE && !previewPaused.get()) {
            val surfValid = pendingPreviewSurface?.isValid == true
            if (!surfValid) {
                EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
                EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
                previewEglSurface = EGL14.EGL_NO_SURFACE
            } else if (EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)) {
                val wArr = IntArray(1)
                val hArr = IntArray(1)
                EGL14.eglQuerySurface(eglDisplay, previewEglSurface, EGL14.EGL_WIDTH, wArr, 0)
                EGL14.eglQuerySurface(eglDisplay, previewEglSurface, EGL14.EGL_HEIGHT, hArr, 0)
                activeViewportW = wArr[0].coerceAtLeast(1)
                activeViewportH = hArr[0].coerceAtLeast(1)
                GLES20.glViewport(0, 0, activeViewportW, activeViewportH)
                drawScene(state)
                maybeCaptureSnapshot(wArr[0], hArr[0])
                EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
            } else {
                EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
                EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
                previewEglSurface = EGL14.EGL_NO_SURFACE
            }
        }
    }

    private fun drawScene(state: AppStreamState) {
        GLES20.glClearColor(0.03f, 0.04f, 0.06f, 1.0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(programId)
        GLES20.glDisable(GLES20.GL_BLEND)

        val scene = state.activeScene

        // 1. Render all visible camera layers in scene z-order
        for (cam in scene.cameras) {
            if (!cam.visible) continue
            val left = cam.x * 2f - 1f
            val right = (cam.x + cam.w) * 2f - 1f
            val top = 1f - cam.y * 2f
            val bottom = 1f - (cam.y + cam.h) * 2f
            drawLayer(
                texSlot = camIndex(cam.source),
                rotationDeg = cam.rotationDeg,
                flipH = cam.flipH,
                flipV = cam.flipV,
                scaleMode = cam.scaleMode,
                left = left,
                bottom = bottom,
                right = right,
                top = top,
                alpha = 1f
            )
        }

        // 2. Render HTML overlay layers LAST (topmost layer)
        if (state.overlaysEnabled) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            scene.overlays.take(MAX_OVERLAYS).forEachIndexed { idx, ov ->
                if (ov.visible && ov.url.isNotBlank() && ov.opacity > 0.01f) {
                    val left = ov.x * 2f - 1f
                    val right = (ov.x + ov.w) * 2f - 1f
                    val top = 1f - ov.y * 2f
                    val bottom = 1f - (ov.y + ov.h) * 2f
                    drawLayer(
                        texSlot = 3 + idx,
                        rotationDeg = 0,
                        flipH = false,
                        flipV = false,
                        scaleMode = ScaleMode.FIT,
                        left = left,
                        bottom = bottom,
                        right = right,
                        top = top,
                        alpha = ov.opacity
                    )
                }
            }
            GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    private fun drawLayer(
        texSlot: Int,
        rotationDeg: Int,
        flipH: Boolean,
        flipV: Boolean,
        scaleMode: ScaleMode,
        left: Float,
        bottom: Float,
        right: Float,
        top: Float,
        alpha: Float
    ) {
        val rotDeg = rotationDeg
        // Phone Camera2 SurfaceTexture at Rot 90deg is upright 16:9 in landscape
        val aspectRot = if (texSlot == 0) (rotDeg - 90 + 360) % 360 else rotDeg
        val swapped = (aspectRot % 180) != 0
        val rawW = if (swapped) srcHeights[texSlot].toFloat() else srcWidths[texSlot].toFloat()
        val rawH = if (swapped) srcWidths[texSlot].toFloat() else srcHeights[texSlot].toFloat()
        val srcAspect = rawW / rawH

        val boxW = ((right - left) * 0.5f) * activeViewportW.toFloat()
        val boxH = ((top - bottom) * 0.5f) * activeViewportH.toFloat()
        val dstAspect = (boxW / boxH).coerceAtLeast(0.01f)

        var sx = (right - left) / 2f
        var sy = (top - bottom) / 2f
        val tx = (left + right) / 2f
        val ty = (bottom + top) / 2f

        val scX = (((left + 1f) * 0.5f) * activeViewportW).toInt().coerceIn(0, activeViewportW)
        val scY = (((bottom + 1f) * 0.5f) * activeViewportH).toInt().coerceIn(0, activeViewportH)
        val scW = boxW.toInt().coerceAtLeast(1)
        val scH = boxH.toInt().coerceAtLeast(1)

        if (scaleMode == ScaleMode.FIT) {
            if (srcAspect > dstAspect) {
                sy *= (dstAspect / srcAspect)
            } else {
                sx *= (srcAspect / dstAspect)
            }
        } else {
            // ScaleMode.FILL: scale quad UP cleanly and clip to box with GL_SCISSOR_TEST (zero distortion)
            if (srcAspect > dstAspect) {
                sx *= (srcAspect / dstAspect)
            } else {
                sy *= (dstAspect / srcAspect)
            }
        }

        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(scX, scY, scW, scH)

        val mvp = FloatArray(16)
        Matrix.setIdentityM(mvp, 0)
        Matrix.translateM(mvp, 0, tx, ty, 0f)
        Matrix.scaleM(mvp, 0, sx, sy, 1f)

        val finalTexMat = FloatArray(16)
        val uvOp = FloatArray(16)
        Matrix.setIdentityM(uvOp, 0)
        Matrix.translateM(uvOp, 0, 0.5f, 0.5f, 0f)
        // Exact 90-degree integer rotation + tiny inset (0.996) to prevent OES edge scanlines
        val rNorm = ((rotDeg % 360) + 360) % 360
        when (rNorm) {
            90 -> {
                uvOp[0] = 0f; uvOp[1] = -1f
                uvOp[4] = 1f; uvOp[5] = 0f
            }
            180 -> {
                uvOp[0] = -1f; uvOp[1] = 0f
                uvOp[4] = 0f; uvOp[5] = -1f
            }
            270 -> {
                uvOp[0] = 0f; uvOp[1] = 1f
                uvOp[4] = -1f; uvOp[5] = 0f
            }
        }
        val fx = (if (flipH) -1f else 1f) * 0.996f
        val fy = (if (flipV) -1f else 1f) * 0.996f
        Matrix.scaleM(uvOp, 0, fx, fy, 1f)
        Matrix.translateM(uvOp, 0, -0.5f, -0.5f, 0f)
        Matrix.multiplyMM(finalTexMat, 0, texMatrices[texSlot], 0, uvOp, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texIds[texSlot])
        GLES20.glUniform1i(uTextureLoc, 0)
        GLES20.glUniform1f(uAlphaLoc, alpha)
        GLES20.glUniformMatrix4fv(uMvpMatrixLoc, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, finalTexMat, 0)

        quadVertices.position(0)
        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 16, quadVertices)

        quadVertices.position(2)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 16, quadVertices)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    private fun maybeCaptureSnapshot(surfW: Int, surfH: Int) {
        if (!snapshotRequested.get() || onSnapshotReady == null) return
        val now = System.currentTimeMillis()
        if (now - lastSnapshotTimeMs < 1000L) return
        lastSnapshotTimeMs = now

        val w = surfW.coerceAtMost(480)
        val h = surfH.coerceAtMost(270)
        if (w <= 0 || h <= 0) return

        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)

        val flipped = Bitmap.createBitmap(
            bmp, 0, 0, w, h,
            android.graphics.Matrix().apply { preScale(1f, -1f) },
            false
        )
        bmp.recycle()
        val baos = ByteArrayOutputStream()
        flipped.compress(Bitmap.CompressFormat.JPEG, 60, baos)
        flipped.recycle()
        onSnapshotReady?.invoke(baos.toByteArray())
    }

    private fun camIndex(id: CameraSourceId): Int = when (id) {
        CameraSourceId.PHONE -> 0
        CameraSourceId.USB_1 -> 1
        CameraSourceId.USB_2 -> 2
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)
        eglConfig = configs[0]

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

        val pbufAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        pbufferSurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
    }

    private fun initTextures() {
        GLES20.glGenTextures(TOTAL_TEXTURES, texIds, 0)
        for (i in 0 until TOTAL_TEXTURES) {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texIds[i])
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val st = SurfaceTexture(texIds[i])
            if (i >= 3) {
                st.setDefaultBufferSize(width, height)
            } else {
                st.setDefaultBufferSize(1280, 720)
            }
            surfaceTextures[i] = st
            inputSurfaces[i] = Surface(st)
        }
    }

    private fun initGlProgram() {
        val vShader = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uMvpMatrix;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uMvpMatrix * aPosition;
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """.trimIndent()

        val fShader = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uTexture;
            uniform float uAlpha;
            void main() {
                vec4 c = texture2D(uTexture, vTexCoord);
                gl_FragColor = vec4(c.rgb, c.a * uAlpha);
            }
        """.trimIndent()

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vShader)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fShader)
        programId = GLES20.glCreateProgram()
        GLES20.glAttachShader(programId, vs)
        GLES20.glAttachShader(programId, fs)
        GLES20.glLinkProgram(programId)

        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uMvpMatrixLoc = GLES20.glGetUniformLocation(programId, "uMvpMatrix")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        uAlphaLoc = GLES20.glGetUniformLocation(programId, "uAlpha")
        uTextureLoc = GLES20.glGetUniformLocation(programId, "uTexture")
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }
}
