package com.fierostream.app.engine

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Mixes the Phone Mic + Walkie Radio (Bluetooth HFP/SCO or USB Audio / Line-In)
 * into a single 44.1 kHz 16-bit mono PCM stream for AAC encoding.
 */
class WalkieAudioMixer(private val context: Context) {
    companion object {
        const val SAMPLE_RATE = 44100
        const val FRAME_SAMPLES = 1024
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val configRef = AtomicReference(AudioMixConfig())
    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null

    private var micRecord: AudioRecord? = null
    private var radioRecord: AudioRecord? = null
    private var activeRadioSource = RadioInputSource.NONE

    @Volatile var radioVu: Float = 0f
        private set
    @Volatile var micVu: Float = 0f
        private set
    @Volatile var isRadioActive: Boolean = false
        private set

    fun updateConfig(newConfig: AudioMixConfig) {
        val old = configRef.getAndSet(newConfig)
        if (old.radioSource != newConfig.radioSource && running.get()) {
            reconfigureRadioSource(newConfig.radioSource)
        }
    }

    @SuppressLint("MissingPermission")
    fun start(onPcmFrame: (ByteArray, Int) -> Unit) {
        if (running.getAndSet(true)) return

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_SAMPLES * 4)

        micRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf
        ).apply {
            if (state == AudioRecord.STATE_INITIALIZED) startRecording()
        }

        reconfigureRadioSource(configRef.get().radioSource)

        workerThread = Thread({
            val micShorts = ShortArray(FRAME_SAMPLES)
            val radioShorts = ShortArray(FRAME_SAMPLES)
            val outBytes = ByteArray(FRAME_SAMPLES * 2)
            var lastSquelchOpenMs = 0L

            while (running.get()) {
                val cfg = configRef.get()
                val micRead = micRecord?.read(micShorts, 0, FRAME_SAMPLES) ?: 0
                val radRead = radioRecord?.read(radioShorts, 0, FRAME_SAMPLES, AudioRecord.READ_NON_BLOCKING) ?: 0

                var micPeak = 0
                var radSumSq = 0.0
                var radPeak = 0

                if (radRead > 0) {
                    for (i in 0 until radRead) {
                        val s = abs(radioShorts[i].toInt())
                        if (s > radPeak) radPeak = s
                        val norm = radioShorts[i] / 32768.0
                        radSumSq += norm * norm
                    }
                }
                val radRms = if (radRead > 0) sqrt(radSumSq / radRead).toFloat() else 0f
                val squelchOpen = radRms >= cfg.radioSquelchThreshold
                if (squelchOpen && !cfg.radioMuted) {
                    lastSquelchOpenMs = System.currentTimeMillis()
                }
                val duckActive = cfg.autoDucking && (System.currentTimeMillis() - lastSquelchOpenMs < 500L)
                val effectiveMicGain = if (duckActive) cfg.micGain * 0.35f else cfg.micGain
                radioVu = (radPeak / 32768f).coerceIn(0f, 1f)

                for (i in 0 until FRAME_SAMPLES) {
                    val mRaw = if (i < micRead && !cfg.micMuted) micShorts[i].toFloat() * effectiveMicGain else 0f
                    if (i < micRead) {
                        val a = abs(micShorts[i].toInt())
                        if (a > micPeak) micPeak = a
                    }

                    val rRaw = if (i < radRead && !cfg.radioMuted && squelchOpen) {
                        radioShorts[i].toFloat() * cfg.radioGain
                    } else 0f

                    val mixed = (mRaw + rRaw).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    outBytes[i * 2] = (mixed and 0xFF).toByte()
                    outBytes[i * 2 + 1] = ((mixed shr 8) and 0xFF).toByte()
                }
                micVu = (micPeak / 32768f).coerceIn(0f, 1f)

                onPcmFrame(outBytes, outBytes.size)
            }
        }, "FieroAudioMixer").apply { start() }
    }

    @SuppressLint("MissingPermission")
    private fun reconfigureRadioSource(source: RadioInputSource) {
        stopRadioOnly()
        activeRadioSource = source
        if (source == RadioInputSource.NONE) {
            isRadioActive = false
            return
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_SAMPLES * 4)

        val targetDevice = findAudioInputDevice(source)
        if (source == RadioInputSource.BLUETOOTH_SCO) {
            enableBluetoothSco(targetDevice)
        }

        val audioSrc = if (source == RadioInputSource.BLUETOOTH_SCO) {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            MediaRecorder.AudioSource.UNPROCESSED
        }

        val rec = AudioRecord(
            audioSrc,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf
        )
        if (targetDevice != null) {
            rec.preferredDevice = targetDevice
        }
        if (rec.state == AudioRecord.STATE_INITIALIZED) {
            rec.startRecording()
            radioRecord = rec
            isRadioActive = true
            Log.i("WalkieAudioMixer", "Radio audio active on $source (${targetDevice?.productName})")
        } else {
            rec.release()
            isRadioActive = false
            Log.w("WalkieAudioMixer", "Failed to initialize radio audio for $source")
        }
    }

    private fun findAudioInputDevice(source: RadioInputSource): AudioDeviceInfo? {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return when (source) {
            RadioInputSource.BLUETOOTH_SCO -> inputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
            RadioInputSource.USB_AUDIO -> inputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
            }
            RadioInputSource.NONE -> null
        }
    }

    private fun enableBluetoothSco(device: AudioDeviceInfo?) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device != null) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                audioManager.setCommunicationDevice(device)
            } else {
                @Suppress("DEPRECATION")
                audioManager.startBluetoothSco()
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = true
            }
        } catch (e: Exception) {
            Log.w("WalkieAudioMixer", "BT SCO enable failed", e)
        }
    }

    private fun stopRadioOnly() {
        try {
            radioRecord?.stop()
            radioRecord?.release()
        } catch (_: Exception) {
        }
        radioRecord = null
        isRadioActive = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.stopBluetoothSco()
            }
            audioManager.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {
        }
    }

    fun stop() {
        running.set(false)
        workerThread?.join(500)
        workerThread = null
        try {
            micRecord?.stop()
            micRecord?.release()
        } catch (_: Exception) {
        }
        micRecord = null
        stopRadioOnly()
    }
}
