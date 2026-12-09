package com.fierostream.app.engine

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ingests DIY microcontroller instrument-panel telemetry (RPM, coolant temp, oil psi, volts, etc.)
 * over either USB Serial (ESP32/Arduino/Teensy CDC/CP210x/CH340/FTDI) or Bluetooth Classic SPP.
 * Expects newline-delimited JSON ({"rpm":4200,"coolant_c":88}) or key=value pairs (rpm=4200,coolant_c=88).
 */
class McuSensorIngestor(
    private val context: Context,
    private val onConnectionChanged: (Boolean) -> Unit,
    private val onPacket: (JSONObject) -> Unit
) {
    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val ACTION_USB_MCU_PERM = "com.fierostream.app.USB_MCU_PERMISSION"
    }

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var serialPort: UsbSerialPort? = null
    private var btSocket: BluetoothSocket? = null
    private var permReceiverRegistered = false

    private val usbPermReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == ACTION_USB_MCU_PERM) {
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                if (granted && running.get()) {
                    Log.i("McuSensorIngestor", "USB Serial permission granted")
                }
            }
        }
    }

    fun start(source: McuInputSource, btDeviceName: String, baudRate: Int) {
        stop()
        if (source == McuInputSource.NONE) return

        running.set(true)
        workerThread = Thread({
            when (source) {
                McuInputSource.USB_SERIAL -> runUsbSerialLoop(baudRate)
                McuInputSource.BLUETOOTH_SPP -> runBluetoothSppLoop(btDeviceName)
                McuInputSource.NONE -> {}
            }
        }, "FieroMcuIngest").apply { start() }
    }

    private fun runUsbSerialLoop(baudRate: Int) {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        if (!permReceiverRegistered) {
            val filter = IntentFilter(ACTION_USB_MCU_PERM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(usbPermReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(usbPermReceiver, filter)
            }
            permReceiverRegistered = true
        }

        while (running.get()) {
            try {
                val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
                val driver = drivers.firstOrNull()
                if (driver == null) {
                    onConnectionChanged(false)
                    Thread.sleep(2000)
                    continue
                }

                val device: UsbDevice = driver.device
                if (!usbManager.hasPermission(device)) {
                    val flags = PendingIntent.FLAG_IMMUTABLE
                    val pi = PendingIntent.getBroadcast(
                        context,
                        0,
                        Intent(ACTION_USB_MCU_PERM).setPackage(context.packageName),
                        flags
                    )
                    usbManager.requestPermission(device, pi)
                    Thread.sleep(2000)
                    continue
                }

                val conn = usbManager.openDevice(device) ?: run {
                    Thread.sleep(2000)
                    continue
                }

                val port = driver.ports.firstOrNull() ?: run {
                    conn.close()
                    Thread.sleep(2000)
                    continue
                }

                port.open(conn)
                port.setParameters(baudRate, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                serialPort = port
                onConnectionChanged(true)
                Log.i("McuSensorIngestor", "USB Serial connected: ${device.deviceName}")

                val readBuf = ByteArray(1024)
                val lineAcc = StringBuilder()
                while (running.get()) {
                    val len = port.read(readBuf, 500)
                    if (len > 0) {
                        val chunk = String(readBuf, 0, len, Charsets.UTF_8)
                        for (ch in chunk) {
                            if (ch == '\n' || ch == '\r') {
                                if (lineAcc.isNotEmpty()) {
                                    parseLine(lineAcc.toString())?.let(onPacket)
                                    lineAcc.clear()
                                }
                            } else if (lineAcc.length < 2048) {
                                lineAcc.append(ch)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("McuSensorIngestor", "USB Serial error: ${e.message}")
                onConnectionChanged(false)
                try {
                    serialPort?.close()
                } catch (_: Exception) {
                }
                serialPort = null
                if (running.get()) {
                    runCatching { Thread.sleep(2000) }
                }
            }
        }
        onConnectionChanged(false)
    }

    @SuppressLint("MissingPermission")
    private fun runBluetoothSppLoop(btDeviceName: String) {
        val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btMgr?.adapter

        while (running.get()) {
            try {
                if (adapter == null || !adapter.isEnabled) {
                    onConnectionChanged(false)
                    Thread.sleep(2000)
                    continue
                }

                val target = adapter.bondedDevices?.firstOrNull { dev ->
                    val name = dev.name ?: ""
                    name.equals(btDeviceName, ignoreCase = true) ||
                        name.contains(btDeviceName, ignoreCase = true)
                }

                if (target == null) {
                    onConnectionChanged(false)
                    Thread.sleep(2500)
                    continue
                }

                val socket = target.createRfcommSocketToServiceRecord(SPP_UUID)
                adapter.cancelDiscovery()
                socket.connect()
                btSocket = socket
                onConnectionChanged(true)
                Log.i("McuSensorIngestor", "BT SPP connected to ${target.name}")

                val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
                while (running.get()) {
                    val line = reader.readLine() ?: break
                    parseLine(line)?.let(onPacket)
                }
            } catch (e: Exception) {
                Log.w("McuSensorIngestor", "BT SPP error: ${e.message}")
                onConnectionChanged(false)
                try {
                    btSocket?.close()
                } catch (_: Exception) {
                }
                btSocket = null
                if (running.get()) {
                    runCatching { Thread.sleep(2500) }
                }
            }
        }
        onConnectionChanged(false)
    }

    private fun parseLine(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return try {
            if (trimmed.startsWith("{")) {
                JSONObject(trimmed)
            } else {
                val obj = JSONObject()
                trimmed.split(",", ";", " ").forEach { pair ->
                    val parts = pair.split("=", ":")
                    if (parts.size == 2) {
                        val k = parts[0].trim()
                        val v = parts[1].trim()
                        if (k.isNotEmpty()) {
                            val num = v.toDoubleOrNull()
                            if (num != null) obj.put(k, num) else obj.put(k, v)
                        }
                    }
                }
                if (obj.length() > 0) obj else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun stop() {
        running.set(false)
        try {
            serialPort?.close()
        } catch (_: Exception) {
        }
        serialPort = null
        try {
            btSocket?.close()
        } catch (_: Exception) {
        }
        btSocket = null
        workerThread?.interrupt()
        workerThread?.join(500)
        workerThread = null
        if (permReceiverRegistered) {
            runCatching { context.unregisterReceiver(usbPermReceiver) }
            permReceiverRegistered = false
        }
        onConnectionChanged(false)
    }
}
