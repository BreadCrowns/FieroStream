package com.fierostream.app.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Bundle
import android.util.Log
import android.view.Surface
import com.pedro.common.ConnectChecker
import com.pedro.rtmp.rtmp.RtmpClient
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware MediaCodec H.264 + AAC encoder feeding RootEncoder's RtmpClient (RTMP/RTMPS to YouTube)
 * with optional simultaneous local MP4 backup recording via MediaMuxer.
 */
class RtmpStreamer(
    private val onStatus: (status: String, bitrateKbps: Int, fps: Int) -> Unit
) {
    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    var encoderInputSurface: Surface? = null
        private set

    private var rtmpClient: RtmpClient? = null
    private val isStreaming = AtomicBoolean(false)
    private val isRecording = AtomicBoolean(false)

    private var muxer: MediaMuxer? = null
    private var muxerVideoTrack = -1
    private var muxerAudioTrack = -1
    private var muxerStarted = false

    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    private val encodersRunning = AtomicBoolean(false)

    private var currentBitrateBps = 4_500_000
    private var frameCount = 0
    private var lastFpsCheckMs = System.currentTimeMillis()
    private var measuredFps = 0

    @Volatile private var cachedSps: ByteBuffer? = null
    @Volatile private var cachedPps: ByteBuffer? = null

    fun startEncoders(width: Int, height: Int, fps: Int, bitrateKbps: Int): Surface {
        currentBitrateBps = bitrateKbps * 1000
        val vFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, currentBitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderInputSurface = createInputSurface()
            start()
        }

        val aFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            WalkieAudioMixer.SAMPLE_RATE,
            1
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }

        encodersRunning.set(true)
        startDrainLoops()
        return encoderInputSurface!!
    }

    fun startRtmp(fullUrl: String, width: Int, height: Int, fps: Int) {
        if (isStreaming.get()) return
        RemoteLogReporter.i("RtmpStreamer", "Connecting RTMP to ${fullUrl.substringBeforeLast("/")}/***")
        rtmpClient = RtmpClient(object : ConnectChecker {
            override fun onConnectionStarted(url: String) {
                RemoteLogReporter.i("RtmpStreamer", "RTMP connection started")
                onStatus("CONNECTING", currentBitrateBps / 1000, measuredFps)
            }

            override fun onConnectionSuccess() {
                RemoteLogReporter.i("RtmpStreamer", "RTMP connected! sps=${cachedSps != null} pps=${cachedPps != null}")
                val sps = cachedSps
                val pps = cachedPps
                if (sps != null && pps != null) {
                    rtmpClient?.setVideoInfo(sps.duplicate(), pps.duplicate(), null)
                }
                requestSyncFrame()
                isStreaming.set(true)
                onStatus("LIVE", currentBitrateBps / 1000, measuredFps)
            }

            override fun onConnectionFailed(reason: String) {
                RemoteLogReporter.e("RtmpStreamer", "RTMP failed: $reason")
                isStreaming.set(false)
                onStatus("FAILED: $reason", 0, measuredFps)
            }

            override fun onNewBitrate(bitrate: Long) {
                onStatus(if (isStreaming.get()) "LIVE" else "IDLE", (bitrate / 1000).toInt(), measuredFps)
            }

            override fun onDisconnect() {
                RemoteLogReporter.i("RtmpStreamer", "RTMP disconnected")
                isStreaming.set(false)
                onStatus("DISCONNECTED", 0, measuredFps)
            }

            override fun onAuthError() {
                RemoteLogReporter.e("RtmpStreamer", "RTMP auth error")
                isStreaming.set(false)
                onStatus("AUTH_ERROR", 0, measuredFps)
            }

            override fun onAuthSuccess() {
                RemoteLogReporter.i("RtmpStreamer", "RTMP auth success")
            }
        }).apply {
            setVideoResolution(width, height)
            setFps(fps)
            setAudioInfo(WalkieAudioMixer.SAMPLE_RATE, false)
            cachedSps?.let { sps ->
                cachedPps?.let { pps ->
                    setVideoInfo(sps.duplicate(), pps.duplicate(), null)
                }
            }
            connect(fullUrl)
        }
    }

    private fun requestSyncFrame() {
        runCatching {
            val b = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
            videoEncoder?.setParameters(b)
        }
    }

    fun stopRtmp() {
        isStreaming.set(false)
        try {
            rtmpClient?.disconnect()
        } catch (_: Exception) {
        }
        rtmpClient = null
        onStatus("IDLE", 0, measuredFps)
    }

    fun startRecording(outputFile: File) {
        if (isRecording.get()) return
        muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxerVideoTrack = -1
        muxerAudioTrack = -1
        muxerStarted = false
        isRecording.set(true)
    }

    fun stopRecording() {
        isRecording.set(false)
        try {
            if (muxerStarted) muxer?.stop()
            muxer?.release()
        } catch (_: Exception) {
        }
        muxer = null
        muxerStarted = false
    }

    fun feedAudioPcm(pcm: ByteArray, length: Int) {
        val enc = audioEncoder ?: return
        if (!encodersRunning.get()) return
        try {
            val idx = enc.dequeueInputBuffer(5000)
            if (idx >= 0) {
                val buf = enc.getInputBuffer(idx) ?: return
                buf.clear()
                buf.put(pcm, 0, length)
                enc.queueInputBuffer(idx, 0, length, System.nanoTime() / 1000L, 0)
            }
        } catch (_: Exception) {
        }
    }

    fun setVideoBitrateKbps(kbps: Int) {
        currentBitrateBps = kbps * 1000
        val bundle = Bundle().apply {
            putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, currentBitrateBps)
        }
        try {
            videoEncoder?.setParameters(bundle)
        } catch (_: Exception) {
        }
    }

    private fun startDrainLoops() {
        videoThread = Thread({
            val info = MediaCodec.BufferInfo()
            while (encodersRunning.get()) {
                val enc = videoEncoder ?: break
                val outIdx = enc.dequeueOutputBuffer(info, 10_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val fmt = enc.outputFormat
                    val sps = fmt.getByteBuffer("csd-0")
                    val pps = fmt.getByteBuffer("csd-1")
                    if (sps != null && pps != null) {
                        cachedSps = cloneBuffer(sps)
                        cachedPps = cloneBuffer(pps)
                        RemoteLogReporter.i("RtmpStreamer", "Cached H264 SPS=${cachedSps?.remaining()} PPS=${cachedPps?.remaining()}")
                        rtmpClient?.setVideoInfo(cachedSps!!.duplicate(), cachedPps!!.duplicate(), null)
                    }
                    if (isRecording.get() && muxer != null && muxerVideoTrack < 0) {
                        muxerVideoTrack = muxer!!.addTrack(fmt)
                        maybeStartMuxer()
                    }
                } else if (outIdx >= 0) {
                    val buf = enc.getOutputBuffer(outIdx)
                    if (buf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        frameCount++
                        val now = System.currentTimeMillis()
                        if (now - lastFpsCheckMs >= 1000L) {
                            measuredFps = frameCount
                            frameCount = 0
                            lastFpsCheckMs = now
                        }
                        if (isStreaming.get()) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            rtmpClient?.sendVideo(buf.duplicate(), info)
                        }
                        if (isRecording.get() && muxerStarted && muxerVideoTrack >= 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer?.writeSampleData(muxerVideoTrack, buf.duplicate(), info)
                        }
                    }
                    enc.releaseOutputBuffer(outIdx, false)
                }
            }
        }, "FieroVideoDrain").apply { start() }

        audioThread = Thread({
            val info = MediaCodec.BufferInfo()
            while (encodersRunning.get()) {
                val enc = audioEncoder ?: break
                val outIdx = enc.dequeueOutputBuffer(info, 10_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val fmt = enc.outputFormat
                    if (isRecording.get() && muxer != null && muxerAudioTrack < 0) {
                        muxerAudioTrack = muxer!!.addTrack(fmt)
                        maybeStartMuxer()
                    }
                } else if (outIdx >= 0) {
                    val buf = enc.getOutputBuffer(outIdx)
                    if (buf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (isStreaming.get()) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            rtmpClient?.sendAudio(buf.duplicate(), info)
                        }
                        if (isRecording.get() && muxerStarted && muxerAudioTrack >= 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer?.writeSampleData(muxerAudioTrack, buf.duplicate(), info)
                        }
                    }
                    enc.releaseOutputBuffer(outIdx, false)
                }
            }
        }, "FieroAudioDrain").apply { start() }
    }

    @Synchronized
    private fun maybeStartMuxer() {
        if (!muxerStarted && muxerVideoTrack >= 0 && muxerAudioTrack >= 0) {
            muxer?.start()
            muxerStarted = true
        }
    }

    private fun cloneBuffer(src: ByteBuffer): ByteBuffer {
        val dup = src.duplicate()
        dup.rewind()
        val copy = ByteBuffer.allocateDirect(dup.remaining())
        copy.put(dup)
        copy.flip()
        return copy
    }

    fun release() {
        stopRtmp()
        stopRecording()
        encodersRunning.set(false)
        videoThread?.join(500)
        audioThread?.join(500)
        try {
            videoEncoder?.stop()
            videoEncoder?.release()
            audioEncoder?.stop()
            audioEncoder?.release()
            encoderInputSurface?.release()
        } catch (e: Exception) {
            Log.w("RtmpStreamer", "Encoder release error", e)
        }
        videoEncoder = null
        audioEncoder = null
        encoderInputSurface = null
    }
}
