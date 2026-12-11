package com.fierostream.app.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.view.Surface

class PhoneCameraSource(
    private val context: Context,
    private val onZoomRangeChanged: (min: Float, max: Float) -> Unit = { _, _ -> }
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("FieroPhoneCam").apply { start() }
    private val handler = Handler(thread.looper)

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var outputSurface: Surface? = null
    private var targetSurfaceTexture: SurfaceTexture? = null
    var currentLens: PhoneLens = PhoneLens.BACK
        private set
    private var minZoom: Float = 1.0f
    private var maxZoom: Float = 1.0f
    @Volatile private var currentZoom: Float = 1.0f

    fun start(surfaceTexture: SurfaceTexture, lens: PhoneLens = PhoneLens.BACK, initialZoom: Float = 1.0f) {
        targetSurfaceTexture = surfaceTexture
        currentZoom = initialZoom
        surfaceTexture.setDefaultBufferSize(1280, 720)
        outputSurface?.release()
        outputSurface = Surface(surfaceTexture)
        openCamera(lens)
    }

    fun setZoomRatio(ratio: Float): Float {
        val clamped = ratio.coerceIn(minZoom, maxZoom)
        currentZoom = clamped
        val cam = cameraDevice ?: return clamped
        val session = captureSession ?: return clamped
        val surface = outputSurface ?: return clamped
        try {
            val req = buildPreviewRequest(cam, surface)
            session.setRepeatingRequest(req, null, handler)
        } catch (e: Exception) {
            RemoteLogReporter.w("PhoneCameraSource", "setZoomRatio failed: ${e.message}")
        }
        return clamped
    }

    fun switchLens(lens: PhoneLens) {
        if (lens == currentLens && cameraDevice != null) return
        currentLens = lens
        closeCameraOnly()
        openCamera(lens)
    }

    fun toggleLens(): PhoneLens {
        val next = if (currentLens == PhoneLens.BACK) PhoneLens.FRONT else PhoneLens.BACK
        switchLens(next)
        return next
    }

    @SuppressLint("MissingPermission")
    private fun openCamera(lens: PhoneLens) {
        currentLens = lens
        val facingTarget = if (lens == PhoneLens.BACK) {
            CameraCharacteristics.LENS_FACING_BACK
        } else {
            CameraCharacteristics.LENS_FACING_FRONT
        }

        val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.LENS_FACING) == facingTarget
        } ?: cameraManager.cameraIdList.firstOrNull() ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val range: Range<Float>? = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            minZoom = range?.lower ?: 1.0f
            maxZoom = range?.upper ?: 1.0f
        } else {
            minZoom = 1.0f
            maxZoom = 1.0f
        }
        currentZoom = currentZoom.coerceIn(minZoom, maxZoom)
        onZoomRangeChanged(minZoom, maxZoom)

        try {
            RemoteLogReporter.i("PhoneCameraSource", "Opening cameraId=$cameraId lens=$lens")
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    RemoteLogReporter.i("PhoneCameraSource", "Camera opened: ${camera.id}")
                    cameraDevice = camera
                    createSession(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    RemoteLogReporter.w("PhoneCameraSource", "Camera disconnected")
                    camera.close()
                    if (cameraDevice == camera) cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    RemoteLogReporter.e("PhoneCameraSource", "Camera error: $error")
                    camera.close()
                    if (cameraDevice == camera) cameraDevice = null
                }
            }, handler)
        } catch (e: Exception) {
            RemoteLogReporter.e("PhoneCameraSource", "Failed to open camera", e)
        }
    }

    private fun createSession(camera: CameraDevice) {
        val surface = outputSurface ?: return
        try {
            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        RemoteLogReporter.i("PhoneCameraSource", "CaptureSession configured (zoom=$currentZoom, range=$minZoom..$maxZoom)")
                        captureSession = session
                        session.setRepeatingRequest(buildPreviewRequest(camera, surface), null, handler)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.e("PhoneCameraSource", "CaptureSession configure failed")
                    }
                },
                handler
            )
        } catch (e: Exception) {
            Log.e("PhoneCameraSource", "createSession failed", e)
        }
    }

    private fun buildPreviewRequest(camera: CameraDevice, surface: Surface): CaptureRequest {
        return camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(surface)
            set(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            )
            set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                set(CaptureRequest.CONTROL_ZOOM_RATIO, currentZoom.coerceIn(minZoom, maxZoom))
            }
        }.build()
    }

    private fun closeCameraOnly() {
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
        } catch (_: Exception) {
        }
    }

    fun release() {
        closeCameraOnly()
        outputSurface?.release()
        outputSurface = null
        thread.quitSafely()
    }
}
