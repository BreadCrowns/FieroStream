package com.fierostream.app.engine

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.usb.UsbDevice
import android.util.Log
import android.view.Surface
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.serenegiant.usb.UVCCamera

/**
 * Discovers and manages up to 2 simultaneous USB UVC cameras (action cams / 170deg automotive cams)
 * using UVCAndroid (com.herohan:UVCAndroid) and renders them to SurfaceTexture slots 1 and 2.
 */
class DualUsbCameraManager(
    private val context: Context,
    private val onStatusChanged: (usb1Connected: Boolean, usb2Connected: Boolean) -> Unit
) {
    private data class UsbSlot(
        val deviceId: Int,
        val helper: ICameraHelper,
        val surfaceTexture: SurfaceTexture,
        val surface: Surface
    )

    private var discoveryHelper: ICameraHelper? = null
    private val slots = arrayOfNulls<UsbSlot>(2)
    private var textures: Pair<SurfaceTexture, SurfaceTexture>? = null

    fun start(usb1Texture: SurfaceTexture, usb2Texture: SurfaceTexture) {
        textures = usb1Texture to usb2Texture
        usb1Texture.setDefaultBufferSize(1280, 720)
        usb2Texture.setDefaultBufferSize(1280, 720)

        RemoteLogReporter.i("DualUsbCameraManager", "Starting discoveryHelper")
        discoveryHelper = CameraHelper().apply {
            setStateCallback(object : ICameraHelper.StateCallback {
                override fun onAttach(device: UsbDevice) {
                    RemoteLogReporter.i("DualUsbCameraManager", "onAttach: ${device.deviceName} class=${device.deviceClass}")
                    if (isUvcDevice(device)) {
                        attachDeviceToFreeSlot(device)
                    }
                }

                override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {}
                override fun onCameraOpen(device: UsbDevice) {}
                override fun onCameraClose(device: UsbDevice) {}
                override fun onDeviceClose(device: UsbDevice) {}

                override fun onDetach(device: UsbDevice) {
                    RemoteLogReporter.i("DualUsbCameraManager", "onDetach: ${device.deviceName}")
                    releaseSlotByDevice(device.deviceId)
                }

                override fun onCancel(device: UsbDevice) {
                    RemoteLogReporter.w("DualUsbCameraManager", "USB permission denied for ${device.deviceName}")
                }
            })
        }

        // Attach any UVC devices already plugged in at startup
        val existing = discoveryHelper?.deviceList?.filter { isUvcDevice(it) } ?: emptyList()
        RemoteLogReporter.i("DualUsbCameraManager", "Existing UVC devices: ${existing.size}")
        existing.forEach { dev ->
            attachDeviceToFreeSlot(dev)
        }
    }

    private fun attachDeviceToFreeSlot(device: UsbDevice) {
        val texPair = textures ?: return
        if (slots.any { it?.deviceId == device.deviceId }) return

        val freeIdx = slots.indexOfFirst { it == null }
        if (freeIdx < 0) {
            Log.w("DualUsbCameraManager", "Both USB camera slots already occupied")
            return
        }

        val st = if (freeIdx == 0) texPair.first else texPair.second
        val surface = Surface(st)
        val helper = CameraHelper()

        helper.setStateCallback(object : ICameraHelper.StateCallback {
            override fun onAttach(dev: UsbDevice) {}

            override fun onDeviceOpen(dev: UsbDevice, isFirstOpen: Boolean) {
                RemoteLogReporter.i("DualUsbCameraManager", "Slot $freeIdx onDeviceOpen ${dev.deviceName}")
                if (dev.deviceId == device.deviceId) {
                    helper.openCamera()
                }
            }

            override fun onCameraOpen(dev: UsbDevice) {
                RemoteLogReporter.i("DualUsbCameraManager", "Slot $freeIdx onCameraOpen ${dev.deviceName}")
                if (dev.deviceId == device.deviceId) {
                    val sizes = helper.supportedSizeList ?: emptyList()
                    RemoteLogReporter.i(
                        "DualUsbCameraManager",
                        "Slot $freeIdx sizes: " + sizes.take(8).joinToString { "${it.width}x${it.height}(t=${it.type})" }
                    )
                    val mjpegSize = sizes.firstOrNull {
                        it.width == 1280 && it.height == 720 && it.type == UVCCamera.UVC_VS_FRAME_MJPEG
                    } ?: sizes.firstOrNull {
                        it.width == 640 && it.height == 480 && it.type == UVCCamera.UVC_VS_FRAME_MJPEG
                    } ?: sizes.firstOrNull {
                        it.type == UVCCamera.UVC_VS_FRAME_MJPEG
                    } ?: sizes.firstOrNull { it.width == 1280 && it.height == 720 }
                        ?: sizes.firstOrNull()

                    if (mjpegSize != null) {
                        st.setDefaultBufferSize(mjpegSize.width, mjpegSize.height)
                        helper.previewSize = mjpegSize
                        RemoteLogReporter.i(
                            "DualUsbCameraManager",
                            "Slot $freeIdx picked ${mjpegSize.width}x${mjpegSize.height} type=${mjpegSize.type}"
                        )
                    }
                    helper.addSurface(st, false)
                    helper.startPreview()
                    RemoteLogReporter.i("DualUsbCameraManager", "Slot $freeIdx startPreview called, opened=${helper.isCameraOpened}")
                    notifyStatus()
                }
            }

            override fun onCameraClose(dev: UsbDevice) {
                if (dev.deviceId == device.deviceId) {
                    releaseSlotByDevice(dev.deviceId)
                }
            }

            override fun onDeviceClose(dev: UsbDevice) {}
            override fun onDetach(dev: UsbDevice) {
                if (dev.deviceId == device.deviceId) {
                    releaseSlotByDevice(dev.deviceId)
                }
            }

            override fun onCancel(dev: UsbDevice) {
                if (dev.deviceId == device.deviceId) {
                    releaseSlotByDevice(dev.deviceId)
                }
            }
        })

        slots[freeIdx] = UsbSlot(device.deviceId, helper, st, surface)
        helper.selectDevice(device)
    }

    private fun releaseSlotByDevice(deviceId: Int) {
        val idx = slots.indexOfFirst { it?.deviceId == deviceId }
        if (idx >= 0) {
            val slot = slots[idx]
            slots[idx] = null
            try {
                slot?.helper?.removeSurface(slot.surfaceTexture)
                slot?.helper?.closeCamera()
                slot?.helper?.release()
                slot?.surface?.release()
            } catch (_: Exception) {
            }
            notifyStatus()
        }
    }

    private fun notifyStatus() {
        onStatusChanged(slots[0] != null, slots[1] != null)
    }

    private fun isUvcDevice(device: UsbDevice): Boolean {
        if (device.deviceClass == 239 && device.deviceSubclass == 2) return true
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == 14) return true
        }
        return false
    }

    fun release() {
        for (i in slots.indices) {
            val slot = slots[i]
            slots[i] = null
            try {
                slot?.helper?.removeSurface(slot.surfaceTexture)
                slot?.helper?.closeCamera()
                slot?.helper?.release()
                slot?.surface?.release()
            } catch (_: Exception) {
            }
        }
        try {
            discoveryHelper?.release()
        } catch (_: Exception) {
        }
        discoveryHelper = null
        notifyStatus()
    }
}
